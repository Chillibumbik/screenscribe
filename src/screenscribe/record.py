"""Record a Linux microphone and playback monitor into the local job directory."""

import shutil
import subprocess
import tempfile
from datetime import datetime
from pathlib import Path


def _pulse(*args: str) -> str:
    try:
        return subprocess.check_output(["pactl", *args], text=True).strip()
    except subprocess.CalledProcessError as error:
        raise RuntimeError("Could not query PulseAudio. Run the recorder in your desktop session.") from error


def record_call(root: Path, platform: str, mic: str | None, playback: str | None):
    if not shutil.which("ffmpeg") or not shutil.which("pactl"):
        raise RuntimeError("Desktop recording needs FFmpeg and pactl with PulseAudio or PipeWire.")
    sources = {row.split()[1] for row in _pulse("list", "short", "sources").splitlines()}
    if mic is None or mic == "default":
        mic = _pulse("get-default-source")
        if mic.endswith(".monitor"):
            inputs = [name for name in sources if not name.endswith(".monitor")]
            if len(inputs) == 1:
                mic = inputs[0]
    if playback is None:
        sink = _pulse("get-default-sink")
        playback = sink + ".monitor"
    if not mic or not playback or mic == playback or mic.endswith(".monitor"):
        raise RuntimeError("Choose a microphone and a separate playback monitor with --mic and --playback.")

    for flag, source in (("--mic", mic), ("--playback", playback)):
        if source not in sources:
            raise RuntimeError(f"Unknown audio source for {flag}: {source}. Run pactl list short sources.")

    now = datetime.now().strftime("%Y-%m-%d %H-%M-%S")
    root.mkdir(parents=True, exist_ok=True)
    folder = Path(tempfile.mkdtemp(prefix=f"{now} ", dir=root))
    recording = folder / f"{platform} {now}.mka"
    args = ["ffmpeg", "-hide_banner", "-loglevel", "warning",
            "-thread_queue_size", "512", "-f", "pulse", "-i", mic,
            "-thread_queue_size", "512", "-f", "pulse", "-i", playback,
            "-filter_complex", "[0:a][1:a]amix=inputs=2:duration=longest",
            "-ac", "1", "-c:a", "flac", "-sample_fmt", "s16", str(recording)]
    with subprocess.Popen(args, stdin=subprocess.PIPE, start_new_session=True) as process:
        try:  # a wrong source makes FFmpeg quit at once: say so before the user talks through the call
            process.wait(timeout=1.5)
            raise RuntimeError(f"FFmpeg stopped at start. Check --mic {mic} and --playback {playback}.")
        except subprocess.TimeoutExpired:
            pass
        try:
            input(f"Recording {platform}. Press Enter to stop and transcribe.\n")
        except (KeyboardInterrupt, EOFError):
            pass
        try:
            process.stdin.write(b"q\n")
            process.stdin.flush()
        except BrokenPipeError:
            pass
        try:
            status = process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.terminate()
            try:
                status = process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                status = process.wait()
    if status != 0 or not recording.is_file():
        raise RuntimeError(f"Recording failed. Check the audio sources. Output directory: {folder}")
    return recording
