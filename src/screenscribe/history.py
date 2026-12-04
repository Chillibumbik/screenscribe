"""Authenticated transcript history. Run on loopback behind HTTPS for remote access."""

import base64
import hashlib
import hmac
import html
import json
import re
import sqlite3
from contextlib import closing
from dataclasses import dataclass
from datetime import date, datetime, timezone
from http.server import BaseHTTPRequestHandler
from importlib import resources
from pathlib import Path
from urllib.parse import urlsplit

from . import meeting
from .loopback import LoopbackHTTPServer

UPLOAD_ID = re.compile(r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
DESKTOP_ID = re.compile(r"[a-f0-9]{64}")
MAX_TRANSCRIPT = 8 * 1024 * 1024


@dataclass(frozen=True)
class Entry:
    key: str
    title: str
    transcript: str
    created: int
    recorded: str | None


class EditConflict(ValueError):
    pass


def _clock(seconds: float) -> str:
    minutes, seconds = divmod(int(seconds), 60)
    return f"{minutes:02d}:{seconds:02d}"


def desktop_id(root: Path, path: Path) -> str:
    return hashlib.sha256(path.relative_to(root).as_posix().encode()).hexdigest()


def _desktop_entries(root: Path, wanted: str = ""):
    # The desktop pipeline writes one report per job. Only select its transcript fields.
    for path in root.glob("*/*.json"):
        if path.is_symlink() or path.parent.is_symlink():
            continue
        key = desktop_id(root, path)
        if wanted and key != wanted:
            continue
        try:
            report = json.loads(path.read_text("utf-8"))
            title, segments = report["file"], report["segments"]
            if not isinstance(title, str) or not isinstance(segments, list):
                continue
            lines = []
            for item in segments:
                speaker = item["speaker"] or "?"
                label = item.get("speaker_name") or f"Speaker {speaker}"
                text = " ".join(str(item["text"]).splitlines())
                lines.append(f"[{_clock(item['start'])}] {label}: {text}")
            yield Entry(key, title, "\n".join(lines), int(path.stat().st_mtime), report.get("recorded"))
        except (OSError, ValueError, TypeError, KeyError, OverflowError):
            continue


def _connect(root: Path):
    return sqlite3.connect(root / ".history.sqlite3")


def init_db(root: Path):
    with closing(_connect(root)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("""CREATE TABLE IF NOT EXISTS history (
            id TEXT PRIMARY KEY, title TEXT NOT NULL, transcript TEXT NOT NULL,
            created INTEGER NOT NULL DEFAULT (strftime('%s', 'now')), recorded TEXT)""")
        if "recorded" not in {row[1] for row in db.execute("PRAGMA table_info(history)")}:
            db.execute("ALTER TABLE history ADD COLUMN recorded TEXT")
        db.execute("""CREATE TABLE IF NOT EXISTS transcript_edits (
            id TEXT NOT NULL, source TEXT NOT NULL, line INTEGER NOT NULL, replacement TEXT NOT NULL,
            PRIMARY KEY (id, source, line))""")


def entries(root: Path):
    with closing(_connect(root)) as db:
        stored = db.execute("SELECT id, title, transcript, created, recorded FROM history").fetchall()
    return sorted([*_desktop_entries(root), *(Entry(*row) for row in stored)],
                  key=lambda entry: (entry.created, entry.key), reverse=True)


def find(root: Path, key: str) -> Entry | None:
    if DESKTOP_ID.fullmatch(key):
        return next(_desktop_entries(root, key), None)
    if UPLOAD_ID.fullmatch(key):
        with closing(_connect(root)) as db:
            row = db.execute("SELECT id, title, transcript, created, recorded FROM history WHERE id = ?", (key,)).fetchone()
        if row:
            return Entry(*row)
    return None


def _lines(db, entry: Entry) -> tuple[str, list[str], list[str]]:
    source = hashlib.sha256(entry.transcript.encode()).hexdigest()
    original = entry.transcript.replace("\r\n", "\n").split("\n")
    lines = original.copy()
    for index, replacement in db.execute("SELECT line, replacement FROM transcript_edits WHERE id = ? AND source = ?",
                                         (entry.key, source)):
        lines[index] = replacement
    return source, original, lines


def details(root: Path, entry: Entry) -> dict:
    with closing(_connect(root)) as db:
        _, original, lines = _lines(db, entry)
    try:
        recorded = date.fromisoformat(entry.recorded) if entry.recorded else None
    except (ValueError, TypeError):
        recorded = None
    prefixes, speech = [], []
    for before, after in zip(original, lines):
        prefix, speaker = meeting.prefix_of(before)
        prefixes.append(prefix)
        speech.append((speaker, after[len(prefix):]))
    return {"title": entry.title, "transcript": "\n".join(lines), "prefixes": prefixes, **meeting.notes(speech, recorded)}


def edit(root: Path, key: str, data):
    index, expected, text = data["line"], data["expected"], data["text"]
    if (type(index) is not int or index < 0 or not isinstance(expected, str) or not isinstance(text, str)
            or not text.strip() or len(text) > 4000 or len(text.splitlines()) != 1
            or text.endswith(("\r", "\n")) or "\x00" in text):
        raise ValueError("Enter one non-empty line of up to 4000 characters.")
    text = text.strip()
    text.encode("utf-8")
    with closing(_connect(root)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        entry = find(root, key)
        if entry is None:
            raise FileNotFoundError
        source, original, lines = _lines(db, entry)
        if index >= len(lines):
            raise EditConflict
        prefix, _ = meeting.prefix_of(original[index])
        if not original[index][len(prefix):].strip():
            raise ValueError("Only speech lines can be edited.")
        replacement = prefix + text
        if lines[index] == replacement:
            return
        if lines[index] != expected:
            raise EditConflict
        db.execute("""INSERT INTO transcript_edits VALUES (?, ?, ?, ?)
            ON CONFLICT(id, source, line) DO UPDATE SET replacement=excluded.replacement""",
                   (entry.key, source, index, replacement))


def review_asset(name: str) -> bytes:
    return resources.files(__package__).joinpath(name).read_bytes()


def read_json(handler, limit: int):
    size = int(handler.headers.get("Content-Length", "0"))
    if not 0 < size <= limit:
        raise OverflowError
    if handler.headers.get_content_type() != "application/json":
        raise ValueError("Use JSON.")
    body = handler.rfile.read(size)
    if len(body) != size:
        raise ValueError("Incomplete request.")
    return json.loads(body)


def handle_edit(handler, root: Path, key: str):
    if handler.headers.get("X-Screenscribe") != "1":
        handler.close_connection = True
        return handler.reply(403)
    try:
        edit(root, key, read_json(handler, 64 * 1024))
    except OverflowError:
        handler.close_connection = True
        return handler.reply(413)
    except FileNotFoundError:
        return handler.reply(404)
    except EditConflict:
        return handler.reply(409)
    except (KeyError, TypeError, ValueError):
        handler.close_connection = True
        return handler.reply(400)
    handler.reply(204)


def _page(title: str, content: str) -> bytes:
    return (f"""<!doctype html><html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>{html.escape(title)}</title>
<style>
:root {{ color-scheme: light dark; font: 16px/1.6 system-ui; }}
body {{ max-width: 64rem; margin: 3rem auto; padding: 0 1.25rem; }}
li {{ padding: .4rem 0; }}
pre {{ white-space: pre-wrap; overflow-wrap: anywhere; font: inherit; }}
</style><main><h1>{html.escape(title)}</h1>{content}</main></html>""").encode()


def serve(root: Path, password: str, port: int = 8766) -> None:
    if not password.isascii() or len(password) < 16:
        raise ValueError("Set SCREENSCRIBE_HISTORY_PASSWORD to an ASCII password at least 16 characters long.")
    root.mkdir(parents=True, exist_ok=True)
    init_db(root)
    credentials = b"Basic " + base64.b64encode(("screenscribe:" + password).encode())

    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            self.request.settimeout(15)
            super().setup()

        def reply(self, code, body=b"", kind="application/json; charset=utf-8"):
            self.send_response(code)
            if code == 401:
                self.send_header("WWW-Authenticate", 'Basic realm="ScreenScribe"')
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Content-Security-Policy", "default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'")
            self.end_headers()
            self.wfile.write(body)

        def allowed(self):
            if hmac.compare_digest(self.headers.get("Authorization", "").encode(), credentials):
                return True
            self.reply(401)
            return False

        def do_GET(self):
            if not self.allowed():
                return
            path = urlsplit(self.path).path
            if path == "/api/history":
                self.reply(200, json.dumps([{"id": entry.key, "title": entry.title, "created": entry.created}
                                            for entry in entries(root)]).encode())
                return
            if path == "/":
                links = "".join(
                    f'<li><a href="/history/{entry.key}">{html.escape(entry.title)}</a> <time>{_date(entry.created)}</time></li>'
                    for entry in entries(root)
                )
                self.reply(200, _page("ScreenScribe history", "<ul>" + links + "</ul>" if links
                                      else "<p>No transcripts yet.</p>"), "text/html; charset=utf-8")
                return
            if path == "/review.js":
                return self.reply(200, review_asset("review.js"), "text/javascript; charset=utf-8")
            for prefix in ("/api/history/", "/history/"):
                if path.startswith(prefix) and (entry := find(root, path.removeprefix(prefix))):
                    if prefix == "/api/history/":
                        return self.reply(200, json.dumps(details(root, entry), ensure_ascii=False).encode())
                    return self.reply(200, review_asset("review.html"), "text/html; charset=utf-8")
            self.reply(404)

        def do_PUT(self):
            if not self.allowed():
                return
            prefix = "/api/history/"
            path = urlsplit(self.path).path
            key = path.removeprefix(prefix)
            if path.startswith(prefix) and key.endswith("/line"):
                return handle_edit(self, root, key.removesuffix("/line"))
            if not path.startswith(prefix) or not UPLOAD_ID.fullmatch(key):
                self.reply(404)
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= MAX_TRANSCRIPT:
                    self.reply(413)
                    return
                if self.headers.get_content_type() != "application/json":
                    self.reply(415)
                    return
                body = self.rfile.read(size)
                if len(body) != size:
                    raise ValueError
                data = json.loads(body)
                title, transcript = data["title"], data["transcript"]
                recorded = data.get("recorded")
                if recorded is not None:
                    recorded = date.fromisoformat(recorded).isoformat()
                if (not isinstance(title, str) or not title.strip() or len(title) > 1024
                        or not isinstance(transcript, str) or not transcript.strip()):
                    raise ValueError
                title.encode("utf-8")
                transcript.encode("utf-8")
            except (KeyError, TypeError, ValueError):
                self.reply(400)
                return
            with closing(_connect(root)) as db, db:
                db.execute("INSERT INTO history (id, title, transcript, recorded) VALUES (?, ?, ?, ?) "
                           "ON CONFLICT(id) DO UPDATE SET title=excluded.title, transcript=excluded.transcript, "
                           "recorded=coalesce(excluded.recorded, history.recorded)",
                           (key, title, transcript, recorded))
            self.reply(204)

    with LoopbackHTTPServer(("127.0.0.1", port), Handler) as server:
        print(f"ScreenScribe history is listening on http://127.0.0.1:{server.server_port}/", flush=True)
        server.serve_forever()


def _date(secs: int) -> str:
    return datetime.fromtimestamp(secs, timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
