"""The whole job for one recording: speech, speakers, screen text, merged outputs."""

import json
import os
import sys
from datetime import datetime
from pathlib import Path

from . import timeline
from .media import SAMPLE_RATE, duration, load_audio


def default_threads() -> int:
    # measured: 3-4 threads are as fast as it gets for these models, 6 are slower than 2
    return min(4, max(1, (os.cpu_count() or 2) // 2))


def process(source, out_dir=None, threads: int = 0, screen: bool = True,
            progress=lambda message: None, *, recorded: datetime | None = None,
            media_dir: Path | None = None) -> dict[str, Path]:
    """Transcribe `source` and write <name>.md/.html/.json into `out_dir` (default: next to it)."""
    from .screen import read_screens  # heavy imports: keep `--help` and the web page fast
    from .speech import transcribe

    source = Path(source)
    out_dir = Path(out_dir) if out_dir else source.parent
    out_dir.mkdir(parents=True, exist_ok=True)
    threads = threads or default_threads()
    progress("Loading audio")
    audio = load_audio(source)
    length = max(len(audio) / SAMPLE_RATE, duration(source))  # a silent video has no audio to measure
    segments = transcribe(audio, threads, progress)
    del audio  # hundreds of MB for a long call; OCR needs the memory next
    screens = read_screens(source, threads, progress) if screen else []
    from . import llm

    ask = None
    if recorded is not None and llm.available():  # the `llm` extra is installed: let the model check each meeting in context
        progress("Checking meetings and deadlines")
        ask = llm.asker(threads)
    progress("Writing the transcript")
    return timeline.write(out_dir / source.stem, source, segments, screens, length, recorded=recorded, ask=ask, media_dir=media_dir)


if __name__ == "__main__":
    # The local web server gives each analysis its own process so native models can be stopped.
    source, staging, screen, recorded = sys.argv[1:]
    try:
        process(source, staging, screen=screen == "1",
                progress=lambda message: print(json.dumps({"progress": message}), flush=True),
                recorded=datetime.fromisoformat(recorded) if recorded else None,
                media_dir=Path(source).parent)
    except Exception as error:
        print(json.dumps({"error": str(error)}), flush=True)
        raise
