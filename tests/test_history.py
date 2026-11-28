import base64
import json
import os
import subprocess
import sys
import threading
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import pytest


def test_history_sync(tmp_path):
    job = tmp_path / "desktop"
    job.mkdir()
    (job / "call.json").write_text(json.dumps({
        "file": "<desk>",
        "segments": [{"start": 61, "speaker": 2, "speaker_name": "Voice profile", "text": "Привет"}],
        "screens": [{"new": ["PRIVATE SCREEN TEXT"]}],
    }), encoding="utf-8")
    password = "history-test-password"
    command = (
        "from screenscribe.history import serve; "
        "from pathlib import Path; import sys; serve(Path(sys.argv[1]), sys.argv[2], 0)"
    )
    with subprocess.Popen([sys.executable, "-c", command, str(tmp_path), password],
                          env=os.environ, stdout=subprocess.PIPE, text=True) as process:
        timer = threading.Timer(10, process.terminate)
        timer.start()
        try:
            origin = process.stdout.readline().strip().split()[-1].rstrip("/")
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
            assert report == {"title": "<desk>", "transcript": "[01:01] Voice profile: Привет"}
            assert b"&lt;desk&gt;" in request("/").read()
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
        finally:
            process.terminate()
