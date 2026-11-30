import pytest

from screenscribe import record


@pytest.mark.parametrize(("mic", "playback", "flag"), [
    ("unknown", "speaker.monitor", "--mic"),
    ("microphone", "unknown", "--playback"),
])
def test_missing_source_fails_before_recording(monkeypatch, tmp_path, mic, playback, flag):
    monkeypatch.setattr(record.shutil, "which", lambda name: name)
    monkeypatch.setattr(record, "_pulse", lambda *args: "1 microphone\n2 speaker.monitor")
    with pytest.raises(RuntimeError, match=f"Unknown audio source for {flag}: unknown"):
        record.record_call(tmp_path, "Telegram", mic, playback)
    assert not list(tmp_path.iterdir())
