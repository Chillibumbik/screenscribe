import base64
import json
import os
import sqlite3
import subprocess
import sys
import threading
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import pytest


def test_loopback_server_starts_without_hostname_resolution(monkeypatch):
    from http.server import BaseHTTPRequestHandler

    from screenscribe.loopback import LoopbackHTTPServer

    def resolve(host):
        pytest.fail(f"Loopback startup unexpectedly resolves {host}")

    monkeypatch.setattr("socket.getfqdn", resolve)
    with LoopbackHTTPServer(("127.0.0.1", 0), BaseHTTPRequestHandler) as server:
        assert (server.server_name, server.server_port) == server.server_address
        assert server.server_port > 0


def test_history_sync(tmp_path):
    with sqlite3.connect(tmp_path / ".history.sqlite3") as db:
        db.execute("""CREATE TABLE history (id TEXT PRIMARY KEY, title TEXT NOT NULL, transcript TEXT NOT NULL,
                    created INTEGER NOT NULL DEFAULT (strftime('%s', 'now')))""")
    job = tmp_path / "desktop"
    job.mkdir()
    (job / "call.json").write_text(json.dumps({
        "file": "<desk>",
        "recorded": "2026-12-02",
        "segments": [{"start": 61, "speaker": 2, "speaker_name": "Voice profile", "text": "Привет"}],
        "screens": [{"new": ["PRIVATE SCREEN TEXT"]}],
    }), encoding="utf-8")
    password = "history-test-password"
    command = (
        "import faulthandler; faulthandler.dump_traceback_later(8); "
        "from screenscribe.history import serve; "
        "from pathlib import Path; import sys; serve(Path(sys.argv[1]), sys.argv[2], 0)"
    )
    with subprocess.Popen([sys.executable, "-c", command, str(tmp_path), password],
                          env=os.environ, stdout=subprocess.PIPE, text=True) as process:
        timer = threading.Timer(10, process.terminate)
        timer.start()
        try:
            startup = process.stdout.readline().strip()
            assert startup.startswith("ScreenScribe history is listening on "), "History server did not start"
            origin = startup.rsplit(" ", 1)[1].rstrip("/")
        finally:
            timer.cancel()

        def request(path, *, authenticated=True, **kwargs):
            req = Request(origin + path, **kwargs)
            if authenticated:
                req.add_header("Authorization", "Basic " + base64.b64encode(
                    ("screenscribe:" + password).encode()).decode())
            return urlopen(req, timeout=5)

        try:
            with pytest.raises(HTTPError) as denied:
                request("/api/history", authenticated=False)
            assert denied.value.code == 401
            desktop, = json.load(request("/api/history"))
            report = json.load(request("/api/history/" + desktop["id"]))
            assert report["title"] == "<desk>"
            assert report["transcript"] == "[01:01] Voice profile: Привет"
            assert b"&lt;desk&gt;" in request("/").read()
            review = request("/history/" + desktop["id"]).read().decode()
            assert "Краткая сводка" in review
            assert request("/review.js").status == 200
            with pytest.raises(HTTPError) as hidden:
                request("/files/desktop/call.json")
            assert hidden.value.code == 404

            path = "/api/history/12345678-1234-1234-1234-123456789abc"
            body = json.dumps({"title": "Phone", "transcript": "[00:00] Привет"}).encode()
            for _ in range(2):
                assert request(path, data=body, method="PUT",
                               headers={"Content-Type": "application/json"}).status == 204
            assert len(json.load(request("/api/history"))) == 2
            assert json.load(request(path))["title"] == "Phone"

            desktop_path = "/api/history/" + desktop["id"]
            modification = json.dumps({
                "line": 0, "expected": report["transcript"],
                "text": "Анна, подготовь смету к пятнице.",
            }).encode()
            headers = {"Content-Type": "application/json", "X-Screenscribe": "1"}
            with pytest.raises(HTTPError) as forbidden:
                request(desktop_path + "/line", data=modification, method="PUT",
                        headers={"Content-Type": "application/json"})
            assert forbidden.value.code == 403
            for _ in range(2):
                assert request(desktop_path + "/line", data=modification, method="PUT", headers=headers).status == 204
            unrelated = json.dumps({"line": 0, "expected": report["transcript"], "text": "Другая правка"}).encode()
            with pytest.raises(HTTPError) as stale:
                request(desktop_path + "/line", data=unrelated, method="PUT", headers=headers)
            assert stale.value.code == 409
            corrected = json.load(request(desktop_path))
            assert corrected["transcript"] == "[01:01] Voice profile: Анна, подготовь смету к пятнице."
            assert corrected["tasks"] == [{"text": "Подготовь смету", "assignee": "Анна", "due": "2026-12-04", "line": 0}]
            assert json.loads((job / "call.json").read_text())["segments"][0]["text"] == "Привет"

            phone_edit = json.dumps({"line": 0, "expected": "[00:00] Привет", "text": "Исправлено"}).encode()
            assert request(path + "/line", data=phone_edit, method="PUT", headers=headers).status == 204
            # Retrying the same Android upload must preserve edits.
            request(path, data=body, method="PUT", headers={"Content-Type": "application/json"}).close()
            assert json.load(request(path))["transcript"] == "[00:00] Исправлено"
        finally:
            process.terminate()
