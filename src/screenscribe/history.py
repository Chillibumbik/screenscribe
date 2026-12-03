"""Authenticated transcript history. Run on loopback behind HTTPS for remote access."""

import base64
import hashlib
import hmac
import html
import json
import re
import sqlite3
from contextlib import closing
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler
from pathlib import Path
from urllib.parse import urlsplit

from .loopback import LoopbackHTTPServer

UPLOAD_ID = re.compile(r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
MAX_TRANSCRIPT = 8 * 1024 * 1024


def _clock(seconds: float) -> str:
    minutes, seconds = divmod(int(seconds), 60)
    return f"{minutes:02d}:{seconds:02d}"


def _desktop_entries(root: Path):
    # The desktop pipeline writes one report per job. Only select its transcript fields.
    for path in root.glob("*/*.json"):
        if path.is_symlink() or path.parent.is_symlink():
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
                lines.append(f"[{_clock(item['start'])}] {label}: {item['text']}")
            key = hashlib.sha256(path.relative_to(root).as_posix().encode()).hexdigest()
            yield key, title, "\n".join(lines), int(path.stat().st_mtime)
        except (OSError, ValueError, TypeError, KeyError, OverflowError):
            continue


def _connect(root: Path):
    return sqlite3.connect(root / ".history.sqlite3")


def _entries(root: Path):
    with closing(_connect(root)) as db:
        stored = db.execute("SELECT id, title, transcript, created FROM history").fetchall()
    return sorted([*_desktop_entries(root), *stored], key=lambda row: (row[3], row[0]), reverse=True)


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
    with closing(_connect(root)) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS history (
            id TEXT PRIMARY KEY, title TEXT NOT NULL, transcript TEXT NOT NULL,
            created INTEGER NOT NULL DEFAULT (strftime('%s', 'now')))""")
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
            self.send_header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'")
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
            entries = _entries(root)
            if path == "/api/history":
                self.reply(200, json.dumps([{"id": k, "title": t, "created": c} for k, t, _, c in entries]).encode())
                return
            if path == "/":
                links = "".join(
                    f'<li><a href="/history/{k}">{html.escape(title)}</a> <time>{_date(created)}</time></li>'
                    for k, title, _, created in entries
                )
                self.reply(200, _page("ScreenScribe history", "<ul>" + links + "</ul>" if links
                                      else "<p>No transcripts yet.</p>"), "text/html; charset=utf-8")
                return
            for key, title, transcript, _ in entries:
                if path == f"/api/history/{key}":
                    self.reply(200, json.dumps({"title": title, "transcript": transcript}).encode())
                    return
                if path == f"/history/{key}":
                    content = '<p><a href="/">All transcripts</a></p><pre>' + html.escape(transcript) + "</pre>"
                    self.reply(200, _page(title, content), "text/html; charset=utf-8")
                    return
            self.reply(404)

        def do_PUT(self):
            if not self.allowed():
                return
            prefix = "/api/history/"
            path = urlsplit(self.path).path
            key = path.removeprefix(prefix)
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
                if (not isinstance(title, str) or not title.strip() or len(title) > 1024
                        or not isinstance(transcript, str) or not transcript.strip()):
                    raise ValueError
                title.encode("utf-8")
                transcript.encode("utf-8")
            except (KeyError, TypeError, ValueError):
                self.reply(400)
                return
            with closing(_connect(root)) as db, db:
                db.execute("INSERT INTO history (id, title, transcript) VALUES (?, ?, ?) "
                           "ON CONFLICT(id) DO UPDATE SET title=excluded.title, transcript=excluded.transcript",
                           (key, title, transcript))
            self.reply(204)

    with LoopbackHTTPServer(("127.0.0.1", port), Handler) as server:
        print(f"ScreenScribe history is listening on http://127.0.0.1:{server.server_port}/", flush=True)
        server.serve_forever()


def _date(secs: int) -> str:
    return datetime.fromtimestamp(secs, timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
