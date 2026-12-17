"""Local web page: drop a recording or record the screen, get the transcript.

Standard library only. Listens on 127.0.0.1 and refuses requests that did not come
from its own page, because recordings and transcripts are private.

Each job is a folder in the data directory: the recording plus its .md/.html/.json.
"""

import json
import mimetypes
import queue
import re
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import traceback
import webbrowser
from dataclasses import dataclass
from datetime import date, datetime, time as day_time
from http.server import BaseHTTPRequestHandler
from importlib import resources
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlsplit

from . import history
from .loopback import LoopbackHTTPServer

OUTPUTS = (".md", ".html", ".json")


@dataclass
class Analysis:
    run_id: str
    process: subprocess.Popen | None = None
    stopped: bool = False

SAFE = re.compile(r"[\w][\w.\- ]*")  # one path segment: no slashes, no leading dot


def analysis_options(folder: Path, query: dict) -> tuple[bool, datetime | None]:
    settings = folder / ".settings.json"
    retry = query.get("retry") == ["1"]
    if retry:
        saved = json.loads(settings.read_text("utf-8"))
        value, screen = saved["recorded"], saved["screen"]
    else:
        value = query.get("recorded", [""])[0]
        screen = query.get("screen", ["1"])[0] != "0"
    recorded = datetime.combine(date.fromisoformat(value), day_time.min) if value else None
    if not retry:
        temp = settings.with_name(".settings-new.json")
        temp.write_text(json.dumps({"recorded": value, "screen": screen}), "utf-8")
        temp.replace(settings)
    return screen, recorded


def serve(root: Path, port: int, open_browser: bool) -> None:
    root.mkdir(parents=True, exist_ok=True)
    history.init_db(root)
    pending: queue.Queue = queue.Queue()
    status: dict[str, str] = {}
    active: dict[str, Analysis] = {}
    lock = threading.Lock()

    def source_of(folder: Path) -> Path | None:
        return next((p for p in sorted(folder.iterdir()) if p.is_file() and p.suffix not in OUTPUTS), None)

    def stop(job: str) -> None:
        # The caller holds lock; an old queue entry cannot cancel a later retry.
        analysis = active.get(job)
        if analysis is None or analysis.stopped:
            return
        analysis.stopped = True
        if analysis.process is None:
            del active[job]
            status[job] = "Analysis stopped"
        else:
            status[job] = "Stopping analysis…"
            analysis.process.terminate()

    def work() -> None:
        while (item := pending.get()) is not None:
            job, screen, recorded, analysis = item
            folder = root / job
            try:
                with tempfile.TemporaryDirectory(prefix=".analysis-", dir=folder) as staging:
                    with lock:
                        if active.get(job) is not analysis:
                            continue
                        source = source_of(folder)
                        if source is None:
                            raise FileNotFoundError("The recording is missing.")
                        child = subprocess.Popen(
                            [sys.executable, "-m", "screenscribe.pipeline", str(source), staging,
                             "1" if screen else "0", recorded.isoformat() if recorded else ""],
                            stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace",
                        )
                        analysis.process = child
                        status[job] = "Loading audio"

                    error = ""
                    with child:
                        for line in child.stdout:
                            try:
                                update = json.loads(line)
                            except ValueError:
                                continue
                            if not isinstance(update, dict):
                                continue
                            if message := update.get("progress"):
                                with lock:
                                    if not analysis.stopped:
                                        status[job] = message
                            if message := update.get("error"):
                                error = message
                        result = child.wait()

                    with lock:
                        if analysis.stopped:
                            status[job] = "Analysis stopped"
                        elif result:
                            status[job] = f"error: {error or f'Analysis exited with code {result}'}"
                        else:
                            # Publish only a complete result. The JSON is written last for shared history.
                            files = [Path(staging) / (source.stem + suffix) for suffix in OUTPUTS]
                            if not all(path.is_file() for path in files):
                                raise RuntimeError("The analysis did not produce all output files.")
                            for path in files:
                                path.replace(folder / path.name)
                            status.pop(job, None)
                        del active[job]
            except Exception as error:
                traceback.print_exc()
                with lock:
                    if active.get(job) is analysis:
                        status[job] = "Analysis stopped" if analysis.stopped else f"error: {error}"
                        del active[job]

    def jobs() -> list[dict]:
        found = []
        for folder in sorted((p for p in root.iterdir() if p.is_dir()), reverse=True):
            source = source_of(folder)
            if not source:
                continue
            done = folder / (source.stem + ".html")
            with lock:
                message = status.get(folder.name, "")
                analysis = active.get(folder.name)
            state = {
                "queued": "queued",
                "Stopping analysis…": "stopping",
                "Analysis stopped": "stopped",
            }.get(message)
            if state is None:
                state = ("error" if message.startswith("error") else "working" if message
                         else "done" if done.exists() else "idle")
            row = {"id": folder.name, "name": source.name, "state": state, "message": message}
            if analysis:
                row["run"] = analysis.run_id
            elif state != "done":
                row["retry"] = (folder / ".settings.json").is_file()
            report = done.with_suffix(".json")
            if state == "done" and report.is_file():
                row["review"] = history.desktop_id(root, report)
            found.append(row)
        return found

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *args) -> None:  # quiet console
            pass

        def reply(self, code: int, body: bytes = b"", kind: str = "application/json", extra: dict | None = None) -> None:
            self.send_response(code)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            for name, value in (extra or {}).items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

        def allowed(self) -> bool:
            # The Host check stops DNS rebinding; the custom header on writes stops other
            # sites from posting here (a cross-site request cannot set it without CORS).
            host_ok = self.headers.get("Host") in (f"127.0.0.1:{port}", f"localhost:{port}")
            write_ok = self.command == "GET" or self.headers.get("X-Screenscribe") == "1"
            if not (host_ok and write_ok):
                self.close_connection = True  # the request body was not read
                self.reply(403, b'{"error": "forbidden"}')
            return host_ok and write_ok

        def folder(self, job: str) -> Path | None:
            return root / job if SAFE.fullmatch(job) and (root / job).is_dir() else None

        def do_GET(self) -> None:
            if not self.allowed():
                return
            parts = [unquote(part) for part in urlsplit(self.path).path.split("/") if part]
            if not parts:
                page = resources.files(__package__).joinpath("index.html").read_bytes()
                self.reply(200, page, "text/html; charset=utf-8")
            elif parts == ["jobs"]:
                self.reply(200, json.dumps({"dir": str(root), "jobs": jobs()}).encode())
            elif parts == ["review.js"]:
                self.reply(200, history.review_asset("review.js"), "text/javascript; charset=utf-8")
            elif len(parts) == 2 and parts[0] == "history" and history.DESKTOP_ID.fullmatch(parts[1]) and history.find(root, parts[1]):
                self.reply(200, history.review_asset("review.html"), "text/html; charset=utf-8")
            elif parts[:2] == ["api", "history"] and len(parts) == 3 and history.DESKTOP_ID.fullmatch(parts[2]):
                entry = history.find(root, parts[2])
                if entry is None:
                    return self.reply(404)
                self.reply(200, json.dumps(history.details(root, entry), ensure_ascii=False).encode(),
                           "application/json; charset=utf-8", {"Cache-Control": "no-store"})
            elif parts == ["voice-profiles"]:
                from .voice import profiles

                self.reply(200, json.dumps(sorted(profiles())).encode())
            elif len(parts) == 3 and parts[0] == "files" and self.folder(parts[1]) and SAFE.fullmatch(parts[2]):
                self.send_file(self.folder(parts[1]) / parts[2])
            else:
                self.reply(404, b'{"error": "not found"}')

        def do_PUT(self) -> None:
            if not self.allowed():
                return
            parts = urlsplit(self.path).path.strip("/").split("/")
            if parts[:2] == ["api", "history"] and len(parts) == 4 and parts[3] == "line" and history.DESKTOP_ID.fullmatch(parts[2]):
                return history.handle_edit(self, root, parts[2])
            self.close_connection = True
            self.reply(404)

        def send_file(self, path: Path) -> None:
            if not path.is_file():
                return self.reply(404, b'{"error": "not found"}')
            size = path.stat().st_size
            start, end = 0, size - 1
            ranged = re.fullmatch(r"bytes=(\d*)-(\d*)", self.headers.get("Range", ""))
            if ranged and (ranged[1] or ranged[2]):  # the video player seeks with Range requests
                if ranged[1]:
                    start, end = int(ranged[1]), min(int(ranged[2] or end), end)
                else:
                    start = max(0, size - int(ranged[2]))
                if start > end:
                    return self.reply(416, extra={"Content-Range": f"bytes */{size}"})
            self.send_response(206 if ranged else 200)
            kind = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
            self.send_header("Content-Type", kind + ("; charset=utf-8" if kind.startswith("text/") else ""))
            self.send_header("Content-Length", str(end - start + 1))
            self.send_header("Accept-Ranges", "bytes")
            if ranged:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.end_headers()
            with open(path, "rb") as file:
                file.seek(start)
                left = end - start + 1
                while left > 0:
                    chunk = file.read(min(1 << 20, left))
                    if not chunk:
                        break
                    left -= len(chunk)
                    try:
                        self.wfile.write(chunk)
                    except OSError:  # the player dropped the connection after a seek
                        return

        def do_POST(self) -> None:
            if not self.allowed():
                return
            url = urlsplit(self.path)
            parts = [unquote(part) for part in url.path.split("/") if part]
            query = parse_qs(url.query)
            try:
                length = int(self.headers.get("Content-Length") or 0)
                if length < 0:
                    raise ValueError
            except ValueError:
                self.close_connection = True
                return self.reply(400, b'{"error": "Invalid content length."}')
            if parts == ["voice-profiles"]:
                return self.voice_profile(query, length)
            if parts == ["jobs"]:  # new job: make its folder and an empty recording file
                name = Path(query.get("name", [""])[0]).name
                name = re.sub(r"[^\w.\- ]", "_", name).lstrip(". ") or "recording.webm"
                if Path(name).suffix.lower() in OUTPUTS:  # would be mistaken for a transcript
                    return self.reply(400, b'{"error": "not a recording"}')
                job = time.strftime("%Y%m%d-%H%M%S-") + Path(name).stem[:60]
                while (root / job).exists():
                    job += "_"
                (root / job).mkdir()
                (root / job / name).touch()
                self.reply(200, json.dumps({"id": job}).encode())
            elif len(parts) == 3 and parts[0] == "jobs" and self.folder(parts[1]) and parts[2] == "data":
                with open(source_of(self.folder(parts[1])), "ab") as file:  # append: recordings arrive in pieces
                    while length > 0:
                        chunk = self.rfile.read(min(1 << 20, length))
                        if not chunk:
                            break
                        file.write(chunk)
                        length -= len(chunk)
                self.reply(200, b"{}")
            elif len(parts) == 3 and parts[0] == "jobs" and self.folder(parts[1]) and parts[2] == "start":
                with lock:
                    if parts[1] not in active:
                        try:
                            screen, recorded = analysis_options(root / parts[1], query)
                        except (ValueError, KeyError, TypeError):
                            return self.reply(400, b'{"error": "Invalid analysis settings."}')
                        except OSError:
                            return self.reply(500, b'{"error": "Cannot access analysis settings."}')
                        analysis = active[parts[1]] = Analysis(secrets.token_hex(16))
                        status[parts[1]] = "queued"
                        pending.put((parts[1], screen, recorded, analysis))
                self.reply(200, b"{}")
            elif len(parts) == 3 and parts[0] == "jobs" and self.folder(parts[1]) and parts[2] == "stop":
                if length:
                    self.close_connection = True
                    return self.reply(400, b'{"error": "Stop requests cannot include a body."}')
                with lock:
                    analysis = active.get(parts[1])
                    if analysis and query.get("run") != [analysis.run_id]:
                        return self.reply(409, b'{"error": "Analysis has changed. Refresh the page."}')
                    stop(parts[1])
                self.reply(200, b"{}")
            else:
                self.rfile.read(length)
                self.reply(404, b'{"error": "not found"}')

        def voice_profile(self, query, length):
            from . import voice

            name = query.get("name", [""])[0]
            if length > 24 * 1024 * 1024:
                self.close_connection = True
                return self.reply(413, b'{"error": "The voice sample is too large."}')
            try:
                if length == 0 and query.get("action") == ["remove"]:
                    voice.remove(name)
                elif length:
                    with tempfile.TemporaryDirectory() as folder:
                        path = Path(folder) / "sample"
                        with path.open("wb") as sample:
                            remaining = length
                            while remaining:
                                chunk = self.rfile.read(min(remaining, 1 << 20))
                                if not chunk:
                                    raise ValueError("The voice sample upload was interrupted.")
                                sample.write(chunk)
                                remaining -= len(chunk)
                        voice.enroll(name, path)
                else:
                    raise ValueError("Choose or record a voice sample.")
            except (ValueError, OSError) as error:
                self.close_connection = True
                return self.reply(400, json.dumps({"error": str(error)}).encode())
            self.reply(200, b"{}")

    with LoopbackHTTPServer(("127.0.0.1", port), Handler) as server:
        port = server.server_port
        worker = threading.Thread(target=work, daemon=True)
        worker.start()
        url = f"http://127.0.0.1:{port}/"
        print(f"screenscribe is running at {url}  (recordings and transcripts: {root})\nPress Ctrl+C to stop.",
              flush=True)
        try:
            if open_browser:
                webbrowser.open(url)
            server.serve_forever()
        except KeyboardInterrupt:
            print("\nStopped.")
        finally:
            with lock:
                for job in list(active):
                    stop(job)
                pending.put(None)
            worker.join()
