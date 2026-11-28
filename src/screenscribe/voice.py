"""Local, opt-in voice profiles using the desktop diarizer's TitaNet model."""

import hashlib
import json
import os
import tempfile
from pathlib import Path

import numpy as np
import sherpa_onnx

from . import models
from .media import SAMPLE_RATE, load_audio

SAMPLE_LIMIT = 45
ENROLL_SECONDS = 8
MATCH_SECONDS = 3
MATCH_SCORE = 0.75
MATCH_MARGIN = 0.10


def _folder() -> Path:
    return Path(os.environ.get("SCREENSCRIBE_VOICE_PROFILES")
                or Path.home() / ".local/share/screenscribe/voice-profiles")


def _name(value: str) -> str:
    name = value.strip()
    if not 1 <= len(name) <= 64 or not name.isprintable():
        raise ValueError("Enter a name of up to 64 printable characters.")
    return name


def _path(name: str) -> Path:
    return _folder() / (hashlib.sha256(_name(name).encode()).hexdigest() + ".json")


def _unit(values):
    vector = np.asarray(values, dtype=np.float32)
    if vector.ndim == 1 and vector.size and np.isfinite(vector).all():
        norm = np.linalg.norm(vector)
        if norm > 0 and np.isfinite(norm):
            return vector / norm
    return None


def profiles() -> dict[str, np.ndarray]:
    found = {}
    for path in _folder().glob("*.json"):
        try:
            data = json.loads(path.read_text("utf-8"))
            vector = _unit(data["embedding"])
            if data["model"] == models.EMBEDDING and vector is not None:
                found[_name(data["name"])] = vector
        except (OSError, ValueError, TypeError, KeyError, AttributeError):
            continue
    return found


def remove(name: str) -> None:
    _path(name).unlink(missing_ok=True)


def embedder(threads: int):
    config = sherpa_onnx.SpeakerEmbeddingExtractorConfig(
        model=str(models.fetch(models.EMBEDDING)), num_threads=threads)
    return sherpa_onnx.SpeakerEmbeddingExtractor(config)


def _embedding(extractor, audio):
    stream = extractor.create_stream()
    stream.accept_waveform(SAMPLE_RATE, audio)
    stream.input_finished()
    return _unit(extractor.compute(stream)) if extractor.is_ready(stream) else None


def speech_samples(audio: np.ndarray, turns) -> dict[int, np.ndarray]:
    """Keep up to 20 seconds of clean, non-overlapping speech for each voice."""
    clean = {}
    totals = {}
    ordered = sorted(turns, key=lambda turn: turn.start)
    overlaps = set()
    active = []
    for index, turn in enumerate(ordered):
        active = [i for i in active if ordered[i].end > turn.start]
        for earlier in active:
            if ordered[earlier].speaker != turn.speaker:
                overlaps.update((earlier, index))
        active.append(index)
    for index, turn in enumerate(ordered):
        start = max(0, int(turn.start * SAMPLE_RATE))
        end = min(len(audio), int(turn.end * SAMPLE_RATE))
        remaining = 20 * SAMPLE_RATE - totals.get(turn.speaker, 0)
        if index in overlaps or end - start < SAMPLE_RATE or remaining < SAMPLE_RATE:
            continue
        chunk = audio[start:min(end, start + remaining)]
        clean.setdefault(turn.speaker, []).append(chunk)
        totals[turn.speaker] = totals.get(turn.speaker, 0) + len(chunk)
    return {speaker: np.concatenate(chunks) for speaker, chunks in clean.items()}


def pick(embedding: np.ndarray, enrolled: dict[str, np.ndarray]) -> str | None:
    scores = sorted(((float(embedding @ sample), name) for name, sample in enrolled.items()
                     if sample.shape == embedding.shape), reverse=True)
    if not scores or scores[0][0] < MATCH_SCORE:
        return None
    if len(scores) > 1 and scores[0][0] - scores[1][0] < MATCH_MARGIN:
        return None
    return scores[0][1]


def identify(audio, turns, threads: int) -> dict[int, str]:
    enrolled = profiles()
    if not enrolled:
        return {}
    samples = speech_samples(audio, turns)
    if not any(len(clip) >= MATCH_SECONDS * SAMPLE_RATE for clip in samples.values()):
        return {}
    extractor = embedder(threads)
    names = {}
    for speaker, clip in samples.items():
        if len(clip) >= MATCH_SECONDS * SAMPLE_RATE:
            embedding = _embedding(extractor, clip)
            name = pick(embedding, enrolled) if embedding is not None else None
            if name:
                names[speaker] = name
    return names


def enroll(name: str, path: Path, threads: int = 2) -> None:
    from .speech import make_diarizer

    name = _name(name)
    audio = load_audio(path, max_seconds=SAMPLE_LIMIT)
    if len(audio) < ENROLL_SECONDS * SAMPLE_RATE:
        raise ValueError("Use a sample with at least eight seconds of your own speech.")
    turns = make_diarizer(threads).process(audio).sort_by_start_time()
    samples = sorted(speech_samples(audio, turns).values(), key=len, reverse=True)
    if not samples or len(samples[0]) < ENROLL_SECONDS * SAMPLE_RATE:
        raise ValueError("The sample needs at least eight seconds of clear speech from one person.")
    talk = {}
    for turn in turns:
        talk[turn.speaker] = talk.get(turn.speaker, 0) + turn.end - turn.start
    if sum(seconds >= 2 for seconds in talk.values()) > 1:
        raise ValueError("More than one voice was detected. Try a sample of just your voice.")
    vector = _embedding(embedder(threads), samples[0])
    if vector is None:
        raise ValueError("Could not make a voice profile from this sample.")
    folder = _folder()
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    target = _path(name)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=folder, delete=False) as file:
        temporary = Path(file.name)
        try:
            json.dump({"name": name, "model": models.EMBEDDING, "embedding": vector.tolist()}, file)
            file.close()
            temporary.replace(target)
        finally:
            temporary.unlink(missing_ok=True)
