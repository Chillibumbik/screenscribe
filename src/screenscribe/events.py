"""Calendar events mentioned in Russian speech: simple rules, no language model.

The same rules are implemented in the Android app, so keep them simple.
"""

import re
from datetime import date, datetime, timedelta
from urllib.parse import urlencode

WEEKDAYS = {"понедельник": 0, "вторник": 1, "среду": 2, "среда": 2, "четверг": 3, "пятницу": 4,
            "пятница": 4, "субботу": 5, "суббота": 5, "воскресенье": 6}
MONTHS = "января февраля марта апреля мая июня июля августа сентября октября ноября декабря".split()
TRIGGERS = ("встреч", "созвон", "звонок", "звонк", "дейлик", "планерк", "митинг", "совещани", "демо", "дедлайн",
            "ревью", "собеседовани", "презентаци", "синк", "стендап", "ретро", "встретимся", "обсудим")
# "в 2 раза", "на 50%", "на 15 минут", "к 5 декабря": a number, not a time
NOT_TIME = (r"(?!\d)(?!\s*(?:раз|%|процент|человек|штук|тыс|млн|руб|лет|год|минут|сек|дней|недел|месяц"
            r"|январ|феврал|март|апрел|ма[яй]|июн|июл|август|сентябр|октябр|ноябр|декабр))")
CLOCK = rf"(?<!\d)(\d{{1,2}}):(\d\d){NOT_TIME}"  # "5.12" is a date, so a bare time needs a colon
AFTER_PREPOSITION = rf"(?<!\w)(?:в|к|на|до|с)\s+(\d{{1,2}})(?:[:.](\d\d))?{NOT_TIME}"
WEEKDAY = rf"(?<!\w)(?:в|во|на|к|до)\s+({'|'.join(WEEKDAYS)})(?!\w)"
DAY_MONTH = rf"(?<!\d)(\d{{1,2}})\s+({'|'.join(MONTHS)})(?!\w)"
MAX_EVENTS = 10


def find_date(text: str, today: date) -> date | None:
    for word, days in (("послезавтра", 2), ("завтра", 1), ("сегодня", 0)):
        if re.search(rf"(?<!\w){word}(?!\w)", text):  # not "завтрак"
            return today + timedelta(days=days)
    if match := re.search(WEEKDAY, text):
        return today + timedelta(days=(WEEKDAYS[match[1]] - today.weekday() - 1) % 7 + 1)
    if match := re.search(DAY_MONTH, text):
        month = MONTHS.index(match[2]) + 1
        try:
            found = date(today.year, month, int(match[1]))
            return found if found >= today else date(today.year + 1, month, int(match[1]))
        except ValueError:  # 31 of a short month, 29 February
            return None
    return None


def find_time(text: str) -> tuple[int, int] | None:
    for pattern in (AFTER_PREPOSITION, CLOCK):
        for match in re.finditer(pattern, text):
            hour, minute = int(match[1]), int(match[2] or 0)
            if hour > 23 or minute > 59:
                continue
            if hour < 12 and re.match(r"\s*(?:час\w*\s+)?(вечера|дня)", text[match.end():]):
                hour += 12
            return hour, minute
    return None


def title(text: str) -> str:
    if len(text) <= 60:
        return text
    cut = text[:60]
    if text[60] != " " and " " in cut:
        cut = cut.rsplit(" ", 1)[0]
    return cut.rstrip(" ,.;:") + "…"


def find(segments: list[dict], recorded: datetime) -> list[dict]:
    """Events suggested by the segments; `recorded` is the local naive time of the recording."""
    events, seen = [], set()
    for segment in segments:
        text = segment["text"].lower()
        day, clock = find_date(text, recorded.date()), find_time(text)
        trigger = any(stem in text for stem in TRIGGERS)
        if not ((day and (clock or trigger)) or (clock and trigger)):
            continue
        day = day or recorded.date()
        when = datetime.combine(day, datetime.min.time()).replace(hour=clock[0], minute=clock[1]) if clock else None
        event = {"start": segment["start"], "text": segment["text"], "title": title(segment["text"]),
                 "when": when.strftime("%Y-%m-%dT%H:%M") if when else day.isoformat(), "all_day": clock is None}
        if (event["when"], event["title"]) not in seen:
            seen.add((event["when"], event["title"]))
            events.append(event)
    return events[:MAX_EVENTS]


def google_url(event: dict, file_name: str) -> str:
    """Link that opens Google Calendar with the event filled in (1 hour, or the whole day)."""
    if event["all_day"]:
        day = date.fromisoformat(event["when"])
        dates = f"{day:%Y%m%d}/{day + timedelta(days=1):%Y%m%d}"
    else:
        start = datetime.fromisoformat(event["when"])
        dates = f"{start:%Y%m%dT%H%M%S}/{start + timedelta(hours=1):%Y%m%dT%H%M%S}"
    seconds = int(event["start"])
    details = f"From the transcript of {file_name} at {seconds // 60:02}:{seconds % 60:02}: {event['text']}"
    query = urlencode({"action": "TEMPLATE", "text": event["title"], "dates": dates, "details": details},
                      safe="/")
    return "https://calendar.google.com/calendar/render?" + query
