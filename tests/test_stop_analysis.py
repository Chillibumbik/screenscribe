import json
import signal
import subprocess
import sys
import time
from urllib.request import Request, urlopen


def test_stopping_analysis_preserves_sources_and_allows_retry(tmp_path):
    fake = tmp_path / "fake_pipeline.py"
    fake.write_text(
        """import json, sys, time
from pathlib import Path
source, staging = map(Path, sys.argv[1:3])
print(json.dumps({"progress": "Analyzing test recording"}), flush=True)
if source.name == "slow.wav":
    (staging / "slow.md").write_text("unfinished", encoding="utf-8")
    time.sleep(30)
for ext in (".md", ".html"):
    (staging / (source.stem + ext)).write_text("complete", encoding="utf-8")
(staging / (source.stem + ".json")).write_text(json.dumps({
    "file": source.name,
    "segments": [{"start": 2, "speaker": 1, "text": "Проверка результата из веб приложения."}],
}), encoding="utf-8")
""", encoding="utf-8")
    root = tmp_path / "jobs"
    command = """
import subprocess, sys
from pathlib import Path
from screenscribe.server import serve
spawn = subprocess.Popen
subprocess.Popen = lambda args, **kwargs: spawn([args[0], sys.argv[2], *args[3:]], **kwargs)
serve(Path(sys.argv[1]), 0, False)
"""
    with subprocess.Popen([sys.executable, "-c", command, str(root), str(fake)],
                          stdout=subprocess.PIPE, text=True) as server:
        try:
            origin = server.stdout.readline().split()[4].rstrip("/")

            def post(path, body=b""):
                req = Request(origin + path, data=body, headers={"X-Screenscribe": "1"})
                with urlopen(req, timeout=5) as response:
                    return json.load(response)

            def state(job, expected):
                for _ in range(100):
                    with urlopen(origin + "/jobs", timeout=5) as response:
                        row = next(item for item in json.load(response)["jobs"] if item["id"] == job)
                    if row["state"] == expected:
                        return row
                    time.sleep(0.02)
                assert row["state"] == expected, row

            def create(name):
                job = post("/jobs?name=" + name)["id"]
                post(f"/jobs/{job}/data", b"test recording")
                return job

            slow, quick = create("slow.wav"), create("quick.wav")
            post(f"/jobs/{slow}/start")
            state(slow, "working")
            # Wait for the partial result so the test exercises cancellation during analysis.
            for _ in range(100):
                if list((root / slow).glob(".analysis-*/slow.md")):
                    break
                time.sleep(0.02)
            else:
                raise AssertionError("The test analysis did not start")

            post(f"/jobs/{quick}/start")
            state(quick, "queued")
            post(f"/jobs/{quick}/stop")
            state(quick, "stopped")
            post(f"/jobs/{quick}/start")
            state(quick, "queued")

            post(f"/jobs/{slow}/stop")
            state(slow, "stopped")
            output = state(quick, "done")
            entry = "/api/history/" + output["review"]
            with urlopen(origin + entry, timeout=5) as response:
                before = json.load(response)["transcript"]
            with urlopen(origin + "/history/" + output["review"], timeout=5) as response:
                assert "Краткая сводка" in response.read().decode()
            payload = json.dumps({"line": 0, "expected": before, "text": "Я проверю тест завтра."}).encode()
            request = Request(origin + entry + "/line", data=payload, method="PUT",
                              headers={"X-Screenscribe": "1", "Content-Type": "application/json"})
            with urlopen(request, timeout=5) as response:
                assert response.status == 204
            with urlopen(origin + entry, timeout=5) as response:
                assert json.load(response)["tasks"][0]["text"] == "Проверю тест"
            assert (root / slow / "slow.wav").read_bytes() == b"test recording"
            assert not (root / slow / "slow.md").exists()
            assert not list((root / slow).glob(".analysis-*"))
            assert (root / quick / "quick.html").read_text() == "complete"
            post(f"/jobs/{slow}/start")
            state(slow, "working")
            post(f"/jobs/{slow}/stop")
            state(slow, "stopped")
        finally:
            # SIGINT lets serve clean up any active child if an assertion fails.
            if sys.platform != "win32":
                server.send_signal(signal.SIGINT)
            else:
                server.terminate()
