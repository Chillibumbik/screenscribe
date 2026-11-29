from datetime import datetime

from screenscribe import events

RECORDED = datetime(2026, 11, 29, 12, 0)  # a Sunday


def whens(text):
    return [event["when"] for event in events.find([{"start": 5, "end": 6, "speaker": 1, "text": text}], RECORDED)]


def test_rules():
    assert whens("Давайте созвонимся завтра в 10:30.") == ["2026-11-30T10:30"]
    assert whens("Дедлайн в пятницу.") == ["2026-12-04"]
    assert whens("Встреча 5 декабря в 15 часов") == ["2026-12-05T15:00"]
    assert whens("Это в 2 раза быстрее") == []
    assert whens("Обсудим в 7 вечера") == ["2026-11-29T19:00"]


def test_google_url():
    event = events.find([{"start": 65, "end": 70, "speaker": 1, "text": "Встреча завтра в 10:30"}], RECORDED)[0]
    url = events.google_url(event, "a.wav")
    assert "action=TEMPLATE" in url and "dates=20261130T103000%2F20261130T113000" in url or "dates=20261130T103000/20261130T113000" in url
    assert "01%3A05" in url


def test_day_of_month_is_not_a_time():
    found = events.find([{"start": 0, "text": "Демо к 5 декабря."}], datetime(2026, 11, 29, 12, 0))
    assert [event["when"] for event in found] == ["2026-12-05"]


def test_review_cases():
    assert whens("Созвон в 5 часов вечера.") == ["2026-11-29T17:00"]
    assert whens("Созвон на 15 минут завтра.") == ["2026-11-30"]
    assert whens("Обсудим это за завтраком.") == []
    assert whens("Дедлайн 5.12, не забудь.") == []  # dd.mm dates are not read; at least no fake 05:12
