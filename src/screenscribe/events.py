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
PAST = r"(?<!\w)(?:вчера|позавчера|прошл\w*)(?!\w)"  # "вчера на созвоне в 11" is history, not a plan
CONTEXT = 3  # sentences on each side of a candidate that the model reads
# Cancelled in the sentence itself or right after it; the 0.5B phone model misses this, so it is a rule.
CANCELLED = r"(?<!\w)(?:отмен\w*|не будет|не состоится|не получится|снимаем)(?!\w)"
DATED = r"\d|(?<!\w)(?:сегодня|завтра|послезавтра)(?!\w)"  # a calendar title has no date or time in it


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


# Event kind by the first meeting word in the sentence, for titles made without the model.
KINDS = (("созвон", "Созвон"), ("звонок", "Созвон"), ("звонк", "Созвон"), ("встреч", "Встреча"),
         ("встретимся", "Встреча"), ("дейлик", "Дейлик"), ("планерк", "Планерка"), ("митинг", "Митинг"),
         ("совещани", "Совещание"), ("демо", "Демо"), ("дедлайн", "Дедлайн"), ("ревью", "Ревью"),
         ("собеседовани", "Собеседование"), ("презентаци", "Презентация"), ("синк", "Синк"),
         ("стендап", "Стендап"), ("ретро", "Ретро"), ("обсудим", "Обсуждение"))
FILLER = (r"(?<!\w)(?:тогда|хорошо|ок|окей|ладно|отлично|договорились|значит|кстати|ну|так|еще|ещ\w|"
          r"давай\w*|не забудь\w*|напомин\w*|и|а|но|у нас|будет|будем|сегодня|завтра|послезавтра|"
          r"утра|вечера|дня|часов|часа)(?!\w)")
PREPOSITIONS = ("по ", "с ", "со ", "для ", "о ", "об ", "про ", "на ")


def title(text: str) -> str:
    """"Хорошо, и не забудь дедлайн по отчету в пятницу." -> "Дедлайн по отчету"."""
    lower = text.lower()
    found = [(lower.find(stem), stem, kind) for stem, kind in KINDS if stem in lower]
    if not found:
        return text[:60]
    _, stem, kind = min(found)
    rest = re.sub(rf"\w*{stem}\w*", " ", lower, count=1)
    for pattern in (WEEKDAY, DAY_MONTH, AFTER_PREPOSITION, CLOCK, FILLER):
        rest = re.sub(pattern, " ", rest)
    rest = " ".join(re.sub(r"[^\w\s-]", " ", rest).split())
    if not rest or rest == kind.lower():
        return kind
    return (f"{kind} {rest}" if rest.startswith(PREPOSITIONS) else f"{kind}: {rest}")[:60]


def kind_of(text: str) -> str | None:
    lower = text.lower()
    found = [(lower.find(stem), kind) for stem, kind in KINDS if stem in lower]
    return min(found)[1] if found else None


def grounded(name: str, sentence: str) -> bool:
    """A model title is used only if its words come from the sentence; small models
    otherwise borrow a neighbour's topic or the prompt's example."""
    words = [word for word in re.findall(r"\w{4,}", name.lower()) if not any(stem in word for stem, _ in KINDS)]
    return all(word[:4] in sentence.lower() for word in words)


def context(segments: list[dict], index: int, around: int = 1) -> str:
    """The sentence with its neighbours, for the calendar event's description."""
    lines = []
    for segment in segments[max(0, index - around):index + around + 1]:
        seconds = int(segment["start"])
        who = segment.get("speaker_name") or (f"Speaker {segment['speaker']}" if segment.get("speaker") else "Speaker ?")
        lines.append(f"[{seconds // 60:02}:{seconds % 60:02}] {who}: {segment['text']}")
    return "\n".join(lines)


def candidates(segments: list[dict], recorded: datetime) -> list[dict]:
    """Sentences that name a date or time together with a meeting word; the date math is done here."""
    events, seen = [], set()
    for index, segment in enumerate(segments):
        text = segment["text"].lower()
        day, clock = find_date(text, recorded.date()), find_time(text)
        trigger = any(stem in text for stem in TRIGGERS)
        if not ((day and (clock or trigger)) or (clock and trigger)) or re.search(PAST, text):
            continue
        day = day or recorded.date()
        when = datetime.combine(day, datetime.min.time()).replace(hour=clock[0], minute=clock[1]) if clock else None
        name = title(segment["text"])
        if kind_of(segment["text"]) is None:  # "Ок, тогда завтра в 12:00": the kind was said just before
            name = next((kind_of(segments[back]["text"]) for back in range(index - 1, max(-1, index - CONTEXT - 1), -1)
                         if kind_of(segments[back]["text"])), name)
        event = {"index": index, "start": segment["start"], "text": segment["text"], "title": name,
                 "context": context(segments, index),
                 "when": when.strftime("%Y-%m-%dT%H:%M") if when else day.isoformat(), "all_day": clock is None,
                 "checked": False}
        if (event["when"], event["title"]) not in seen:
            seen.add((event["when"], event["title"]))
            events.append(event)
    return events[:MAX_EVENTS]


def cancelled(segments: list[dict], index: int, recorded: datetime) -> bool:
    """"Отменяем" in the sentence or in the next replies, until a reply names a date or time of its own
    (then it is about another meeting)."""
    for number in range(index, min(len(segments), index + 3)):
        text = segments[number]["text"].lower()
        if number > index and (find_date(text, recorded.date()) or find_time(text)):
            return False
        if re.search(CANCELLED, text):
            return True
    return False


def find(segments: list[dict], recorded: datetime, ask=None) -> list[dict]:
    """Events agreed in the talk. Rules find candidates; `ask` (a local language model, see llm.py),
    when given, reads each one in context and keeps only what was actually agreed."""
    events = []
    for event in candidates(segments, recorded):
        index = event.pop("index")
        if cancelled(segments, index, recorded):
            continue
        if ask is not None:
            try:
                answer = ask(prompt(segments, index, event, recorded))
            except Exception:  # a model failure must not lose the rule's suggestion
                answer = None
            if answer is not None:
                if answer.get("status") != "agreed":
                    continue  # moved, cancelled, or not a plan at all
                name = " ".join(str(answer.get("title", "")).split())[:60]
                good = name and grounded(name, event["text"]) and not re.search(DATED, name, re.IGNORECASE)
                event.update(title=name if good else event["title"], checked=True)
        event["index"] = index
        if not any(other["checked"] and other["when"] == event["when"] for other in events):
            events.append(event)  # the same meeting confirmed twice ("в 10?" "да, в 10") is one event
    # "В 10?" ... "давай лучше в 12": of two agreed times for one day said close together, the last one stands.
    kept = [event for number, event in enumerate(events)
            if not any(later["checked"] and event["checked"] and later["when"][:10] == event["when"][:10]
                       and 0 < later["index"] - event["index"] <= CONTEXT for later in events[number + 1:])]
    for event in kept:
        del event["index"]
    return kept


DAYS = "понедельник вторник среда четверг пятница суббота воскресенье".split()


def spoken(moment: datetime | date, with_time: bool = False) -> str:
    day = f"{moment.day} {MONTHS[moment.month - 1]} {moment.year}, {DAYS[moment.weekday()]}"
    return day + (f", {moment:%H:%M}" if with_time else "")


def prompt(segments: list[dict], index: int, event: dict, recorded: datetime) -> str:
    """The closed question for the model: the candidate line marked >>> among its neighbours.
    Keep in sync with android/.../Events.java."""
    lines = []
    for number in range(max(0, index - CONTEXT), min(len(segments), index + CONTEXT + 1)):
        segment = segments[number]
        who = segment.get("speaker_name") or (f"Speaker {segment['speaker']}" if segment.get("speaker") else "Speaker ?")
        seconds = int(segment["start"])
        lines.append(f"{'>>> ' if number == index else ''}[{seconds // 60:02}:{seconds % 60:02}] {who}: {segment['text']}")
    when = date.fromisoformat(event["when"]) if event["all_day"] else datetime.fromisoformat(event["when"])
    return (f"Дата записи: {spoken(recorded)}.\n\nФрагмент разговора:\n" + "\n".join(lines)
            + f"\n\nВ строке >>> упомянуто событие на {spoken(when, not event['all_day'])}.\n"
            + "status - что это за упоминание:\n"
            + '"agreed" - участники договорились или назначили встречу, созвон или срок на это время;\n'
            + '"changed" - дальше во фрагменте время или дату поменяли;\n'
            + '"cancelled" - событие отменили или от него отказались;\n'
            + '"no" - это не план: прошлое, пример, предположение или вопрос без согласия.\n'
            + "title - название для календаря по-русски только для события из строки >>>: что это и о чем, 2-6 слов, с большой буквы. "
            + 'Без даты и времени, без слов из разговора вроде "тогда", "хорошо", "давай", "не забудь", "созвонимся". '
            + 'Примеры: "Созвон по запуску рекламы", "Дедлайн по смете", "Встреча с юристами".\n'
            + 'Ответ в формате {"status": "...", "title": "..."}')


def google_url(event: dict, file_name: str) -> str:
    """Link that opens Google Calendar with the event filled in (1 hour, or the whole day)."""
    if event["all_day"]:
        day = date.fromisoformat(event["when"])
        dates = f"{day:%Y%m%d}/{day + timedelta(days=1):%Y%m%d}"
    else:
        start = datetime.fromisoformat(event["when"])
        dates = f"{start:%Y%m%dT%H%M%S}/{start + timedelta(hours=1):%Y%m%dT%H%M%S}"
    seconds = int(event["start"])
    details = f"{file_name}, {seconds // 60:02}:{seconds % 60:02}\n\n{event.get('context') or event['text']}"
    query = urlencode({"action": "TEMPLATE", "text": event["title"], "dates": dates, "details": details},
                      safe="/")
    return "https://calendar.google.com/calendar/render?" + query
