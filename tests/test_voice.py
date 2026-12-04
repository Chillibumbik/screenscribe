from types import SimpleNamespace

import numpy as np

from screenscribe import timeline, voice
from screenscribe.media import SAMPLE_RATE


def test_voice_match_requires_a_clear_winner_and_enough_similarity():
    vector = np.array([1.0, 0.0])
    other = np.array([0.0, 1.0])
    assert voice.pick(vector, {"Me": vector, "Other": other}) == "Me"
    assert voice.pick(vector, {"Other": other}) is None
    assert voice.pick(vector, {"Me": vector, "Almost me": np.array([0.95, 0.312])}) is None
    assert voice.pick(vector, {"Different model": np.array([1.0])}) is None


def test_voice_match_uses_solo_speech():
    clip = np.ones(10 * SAMPLE_RATE, dtype=np.float32)
    turns = [SimpleNamespace(start=0, end=4, speaker=1),
             SimpleNamespace(start=3, end=5, speaker=2),
             SimpleNamespace(start=6, end=10, speaker=1)]
    assert len(voice.speech_samples(clip, turns)[1]) == 4 * SAMPLE_RATE
    assert 2 not in voice.speech_samples(clip, turns)


def test_named_speaker_is_escaped_in_exports():
    segments = [{"start": 0, "end": 1, "speaker": 1, "speaker_name": "Alex <&>*", "text": "Привет"}]
    chapters = timeline.build(segments, [])
    markdown = timeline.markdown("sample.wav", chapters, [], 1)
    page = timeline.page("sample.wav", chapters, [], 1, "sample.wav")
    assert r"Alex &lt;&amp;&gt;\*" in markdown
    assert "Alex &lt;&amp;&gt;*</button>" in page
    assert "Alex <&>*" not in page
