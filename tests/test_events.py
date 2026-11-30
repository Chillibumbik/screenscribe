from datetime import datetime
import json
from urllib.parse import parse_qs, urlsplit

from screenscribe import events, timeline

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
    query = parse_qs(urlsplit(events.google_url(event)).query)
    assert query == {"action": ["TEMPLATE"], "text": ["Встреча"], "dates": ["20261130T103000/20261130T113000"]}


def test_day_of_month_is_not_a_time():
    found = events.find([{"start": 0, "text": "Демо к 5 декабря."}], datetime(2026, 11, 29, 12, 0))
    assert [event["when"] for event in found] == ["2026-12-05"]


def test_review_cases():
    assert whens("Созвон в 5 часов вечера.") == ["2026-11-29T17:00"]
    assert whens("Созвон на 15 минут завтра.") == ["2026-11-30"]
    assert whens("Обсудим это за завтраком.") == []
    assert whens("Дедлайн 5.12, не забудь.") == []  # dd.mm dates are not read; at least no fake 05:12


def call(*texts):
    return [{"start": 5.0 * number, "end": 5.0 * number + 4, "speaker": 1 + number % 2, "text": text}
            for number, text in enumerate(texts)]


def test_model_keeps_only_agreed_events():
    segments = call("Давай созвонимся завтра в 10:00.", "Нет, в 10 не могу, давай в 11:00.", "Ок, завтра в 11:00.")
    asked = []

    def ask(prompt):
        asked.append(prompt)
        return {"status": "changed", "title": "x"} if "10:00." in prompt.split(">>> ")[1].split("\n")[0] \
            else {"status": "agreed", "title": "  Созвон  по проекту "}

    found = events.find(segments, RECORDED, ask)
    assert [(event["when"], event["title"], event["checked"]) for event in found] == \
        [("2026-11-30T11:00", "Созвон", True)]  # 10:00 was moved; two 11:00 lines are one; an ungrounded title is not used
    assert "Дата записи: 29 ноября 2026, воскресенье." in asked[0]
    assert "30 ноября 2026, понедельник, 10:00" in asked[0] and "[00:05] Speaker 2:" in asked[0]


def test_model_failure_keeps_the_rule_suggestion():
    def broken(prompt):
        raise RuntimeError("model crashed")

    found = events.find(call("Дедлайн в пятницу."), RECORDED, broken)
    assert [(event["when"], event["checked"]) for event in found] == [("2026-12-04", False)]


def test_cancelled_meeting_is_not_offered():
    found = events.find(call("Встречу с заказчиком в четверг в 15:00 отменяем.", "Да, отменяем."), RECORDED)
    assert found == []
    assert events.find(call("Встреча в четверг в 15:00.", "Отлично."), RECORDED) != []


def test_cancelling_another_meeting_keeps_this_one():
    found = events.find(call("Давай созвонимся завтра в 10:00?", "В 10 не могу, давай лучше в 12:00.",
                             "Хорошо, тогда завтра в 12:00.",
                             "А встречу с заказчиком в четверг в 15:00 отменяем.", "Да, отменяем."), RECORDED)
    assert "2026-11-30T12:00" in [event["when"] for event in found]
    assert "2026-12-03T15:00" not in [event["when"] for event in found]


def test_distinct_agreed_meetings_keep_their_times():
    def agreed(_prompt):
        return {"status": "agreed", "title": ""}

    for second in ("10:00", "15:00"):
        segments = call("Демо по оплате завтра в 10:00.", f"Ревью макета завтра в {second}.")
        found = events.find(segments, RECORDED, agreed)
        assert [(event["title"], event["when"]) for event in found] == [
            ("Демо по оплате", "2026-11-30T10:00"), ("Ревью: макета", f"2026-11-30T{second}")
        ]


def test_cancellation_only_suppresses_the_matching_meeting():
    demo = "Демо по оплате завтра в 10:00."
    assert events.find(call(demo, "А ревью макета отменяем."), RECORDED)
    assert events.find(call(demo, "Демо по рекламе отменяем."), RECORDED)
    assert events.find(call(demo, "Демо по оплате завтра в 10:00 отменяем."), RECORDED) == []
    assert events.find(call(demo, "Да, отменяем."), RECORDED) == []


def test_import_date_is_explicit_and_surrounding_text_stays_local(tmp_path):
    source = tmp_path / "private file.wav"
    source.touch()
    segments = call("Приватная фраза.", "Демо по оплате завтра в 10:00.")
    target = tmp_path / "report"
    paths = timeline.write(target, source, segments, [], 10)
    assert json.loads(paths["json"].read_text())["events"] == []

    paths = timeline.write(target, source, segments, [], 10, recorded=RECORDED)
    event, = json.loads(paths["json"].read_text())["events"]
    assert event["when"] == "2026-11-30T10:00"
    assert parse_qs(urlsplit(event["url"]).query) == {
        "action": ["TEMPLATE"], "text": ["Демо по оплате"], "dates": ["20261130T100000/20261130T110000"]
    }
