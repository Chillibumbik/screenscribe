"""Command line: `screenscribe FILE...` transcribes, `screenscribe serve` opens the local web page."""

import argparse
import signal
import sys
from datetime import date, datetime, time
from pathlib import Path


def main() -> None:
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if command == "voice":
        parser = argparse.ArgumentParser(prog="screenscribe voice")
        actions = parser.add_subparsers(dest="action", required=True)
        add = actions.add_parser("add")
        add.add_argument("name")
        add.add_argument("sample", type=Path)
        actions.add_parser("list")
        actions.add_parser("remove").add_argument("name")
        args = parser.parse_args(sys.argv[2:])
        from . import voice
        try:
            if args.action == "add":
                voice.enroll(args.name, args.sample)
                print("Voice profile saved.")
            elif args.action == "remove":
                voice.remove(args.name)
            else:
                print("\n".join(sorted(voice.profiles())))
        except (ValueError, OSError) as error:
            parser.error(str(error))
        return
    if command in {"history", "record-call"}:
        parser = argparse.ArgumentParser(prog=f"screenscribe {command}")
        parser.add_argument("--dir", type=Path, default=Path.home() / "screenscribe")
        if command == "history":
            parser.add_argument("--port", type=int, default=8766)
            args = parser.parse_args(sys.argv[2:])
            import os

            from .history import serve as history
            try:
                history(args.dir, os.environ.get("SCREENSCRIBE_HISTORY_PASSWORD", ""), args.port)
            except ValueError as error:
                parser.error(str(error))
        else:
            parser.add_argument("platform", choices=["Telegram", "Telemost", "Zoom", "Teams"])
            parser.add_argument("--mic", help="PulseAudio source name")
            parser.add_argument("--playback", help="PulseAudio playback monitor source name")
            args = parser.parse_args(sys.argv[2:])
            from .record import record_call

            try:
                began = datetime.now()
                recording = record_call(args.dir, args.platform, args.mic, args.playback)
            except (RuntimeError, OSError) as error:
                parser.error(str(error))
            print(f"Recording saved at {recording}", file=sys.stderr)
            from .pipeline import process

            for path in process(recording, screen=False, progress=lambda msg: print(msg, file=sys.stderr), recorded=began).values():
                print(path)
        return

    if sys.argv[1:2] == ["serve"]:
        parser = argparse.ArgumentParser(prog="screenscribe serve", description="Local web page: drop a file or record the screen.")
        parser.add_argument("--port", type=int, default=8765)
        parser.add_argument("--dir", type=Path, default=Path.home() / "screenscribe", help="where recordings and transcripts are kept")
        parser.add_argument("--no-browser", action="store_true", help="do not open the page automatically")
        args = parser.parse_args(sys.argv[2:])
        from .server import serve

        def stop_server(_signal, _frame):
            raise KeyboardInterrupt

        signal.signal(signal.SIGTERM, stop_server)
        serve(args.dir, args.port, not args.no_browser)
        return

    parser = argparse.ArgumentParser(
        prog="screenscribe",
        description="Local transcriber: speech, speakers and on-screen text in one timeline.",
        epilog="Other commands: serve (local web app), record-call (Linux), history (shared transcripts), voice (voice profiles).")
    parser.add_argument("files", nargs="+", type=Path, help="video or audio recordings")
    parser.add_argument("-o", "--out", type=Path, help="output directory (default: next to each file)")
    parser.add_argument("--threads", type=int, default=0, help="CPU threads (default: half of the cores, at most 4)")
    parser.add_argument("--no-screen", action="store_true", help="skip on-screen text (speech only, faster)")
    parser.add_argument("--recorded-date", type=date.fromisoformat, metavar="YYYY-MM-DD",
                        help="actual recording date for calendar suggestions")
    args = parser.parse_args()
    recorded = datetime.combine(args.recorded_date, time.min) if args.recorded_date else None
    from .pipeline import process

    for file in args.files:
        if not file.is_file():
            sys.exit(f"screenscribe: no such file: {file}")
        print(f"== {file}", file=sys.stderr)
        paths = process(file, args.out, args.threads, not args.no_screen,
                        lambda message: print(f"   {message}", file=sys.stderr), recorded=recorded)
        for path in paths.values():
            print(path)
