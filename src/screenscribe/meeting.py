"""Extract short meeting notes and explicit commitments from timestamped speech."""

import math
import re
from collections import Counter
from datetime import date, timedelta

from . import events

STAMP = re.compile(r"^(\[\d+:\d\d(?::\d\d)?\] )(.*)$")
WORD = re.compile(r"[^\W\d_]{4,}")
FILLER = {"понятно", "хорошо", "отлично", "спасибо", "привет", "ладно", "окей", "hello", "thanks"}
ACTION = (r"(?:отправ|подготов|сдела|провер|обнов|соглас|исправ|добав|собер|загруз|опублику|пришл|"
          r"законч|переда|доработ|покаж|напиш|назнач|прикреп|свер|выгруз|собра|приш|опублико|напис|показа)\w*")
ASSIGNMENT = re.compile(rf"^(?:(?P<owner>[\w-]+(?: [\w-]+)?),\s*(?:пожалуйста,\s*)?|(?P<subject>[\w-]+)\s+)(?P<action>{ACTION}\b.*)", re.I)
SELF = re.compile(rf"^(?:я\s+|мы\s+)(?P<action>{ACTION}\b.*)", re.I)
EN_TASK = re.compile(r"^(?P<owner>[\w-]+)\s+will\s+(?P<action>(?:send|prepare|check|update|fix|add|publish|finish|write|review|share|submit|schedule|deliver)\b.*)", re.I)
UNASSIGNED = re.compile(rf"^(?:(?:нужно|надо|необходимо|давайте)\s+)(?P<action>{ACTION}\b.*)", re.I)
WEEKDAYS = {**events.WEEKDAYS, **dict(zip("понедельнику вторнику среде четвергу пятнице субботе воскресенью".split(), range(7))),
            **dict(zip("monday tuesday wednesday thursday friday saturday sunday".split(), range(7)))}
RELATIVE = {"сегодня": 0, "завтра": 1, "послезавтра": 2, "today": 0, "tomorrow": 1}
NUMERIC = re.compile(r"(\d{1,2})[./](\d{1,2})(?:[./](\d{2}|\d{4}))?")
DATE_WORD = rf"(?:{'|'.join(RELATIVE)}|{'|'.join(WEEKDAYS)}|\d{{1,2}}\s+(?:{'|'.join(events.MONTHS)})|\d{{4}}-\d\d-\d\d|{NUMERIC.pattern})"
DEADLINE = re.compile(rf"(?<!\w)(?:(?P<marker>к|до|в|во|by|on)\s+)?(?P<day>{DATE_WORD})(?![\w/])"
                      r"(?P<clock>\s+(?:в|к|до|at)\s+(?:[01]?\d|2[0-3])(?::[0-5]\d)?(?![\d:]))?", re.I)
TIME_ONLY = re.compile(r"(?<!\w)(?:к|до|by)\s+([01]?\d|2[0-3]):([0-5]\d)(?!\d)", re.I)
FUTURE = ("у", "ю", "ем", "им", "ет", "ёт", "ит", "ут", "ют", "ат", "ят")
IMPERATIVE = ("ь", "й", "и", "ьте", "йте", "ите")


def prefix_of(line: str) -> tuple[str, str]:
    """Return the immutable prefix and speaker label."""
    match = STAMP.fullmatch(line)
    if not match:
        return "", ""
    stamp, tail = match.groups()
    label, separator, _ = tail.partition(": ")
    if separator and len(label) <= 64:
        return stamp + label + separator, label
    return stamp, ""


def _due(phrase: str, recorded: date | None) -> str:
    try:
        return date.fromisoformat(phrase).isoformat()
    except ValueError:
        pass
    numeric = NUMERIC.fullmatch(phrase)
    if numeric and (numeric[3] or recorded):
        year = int(numeric[3]) if numeric[3] else recorded.year
        year += 2000 if year < 100 and numeric[3] else 0
        try:
            day = date(year, int(numeric[2]), int(numeric[1]))
            if not numeric[3] and day < recorded:
                day = day.replace(year=year + 1)
            return day.isoformat()
        except ValueError:
            return phrase
    if recorded is None:
        return phrase
    days = RELATIVE.get(phrase)
    if phrase in WEEKDAYS:
        days = (WEEKDAYS[phrase] - recorded.weekday()) % 7
    if days is not None:
        try:
            return (recorded + timedelta(days=days)).isoformat()
        except OverflowError:
            return phrase
    day = events.find_date(phrase, recorded)
    return day.isoformat() if day else phrase


def _task(sentence: str, speaker: str, recorded: date | None) -> dict | None:
    if sentence.endswith("?"):
        return None
    sentence = re.sub(r"^(?:договорились|решили)\s*,?\s*что\s+", "", sentence, flags=re.I)
    match = SELF.fullmatch(sentence)
    if match:
        if not match["action"].split()[0].lower().endswith(FUTURE):
            return None
        owner = speaker if sentence.lower().startswith("я ") else ""
    elif match := EN_TASK.fullmatch(sentence):
        owner = speaker if match["owner"].lower() == "i" else match["owner"]
        if owner.lower() in {"we", "they", "you", "he", "she", "it"}:
            owner = ""
    elif match := UNASSIGNED.fullmatch(sentence):
        owner = ""
    elif match := re.fullmatch(rf"(?P<action>{ACTION}\b.*)", sentence, re.I):
        if not match["action"].split()[0].lower().endswith(IMPERATIVE):
            return None
        owner = ""
    elif match := ASSIGNMENT.fullmatch(sentence):
        owner = match["owner"] or match["subject"]
        if not owner[0].isupper() or owner.lower() in {"можно", "тогда", "это", "он", "она", "они", "ты", "вы"}:
            return None
        verb = match["action"].split()[0].lower()
        if not verb.endswith(IMPERATIVE if match["owner"] else FUTURE):
            return None
    else:
        return None
    action = match["action"]
    deadlines = [match for match in DEADLINE.finditer(action)
                 if match["marker"] or not NUMERIC.fullmatch(match["day"])]
    deadline = next((match for match in reversed(deadlines) if (match["marker"] or "").lower() in {"к", "до", "by"}),
                    deadlines[-1] if deadlines else None)
    due = ""
    if deadline:
        phrase = deadline["day"].lower()
        due = _due(phrase, recorded)
        if due == phrase and deadline["marker"] and not re.fullmatch(r"\d{4}-\d\d-\d\d", due):
            due = deadline["marker"].lower() + " " + due
        if deadline["clock"]:
            due += deadline["clock"]
    elif deadline := TIME_ONLY.search(action):
        due = f"{int(deadline[1]):02}:{deadline[2]}"
    if deadline and not action[deadline.end():].strip(" .!,"):
        action = action[:deadline.start()].rstrip(" ,")
    action = action.rstrip(" .!")
    if len(action.split()) < 2:
        return None
    return {"text": action[0].upper() + action[1:], "assignee": owner or None, "due": due or None}


def notes(lines: list[tuple[str, str]], recorded: date | None) -> dict:
    candidates, tasks, seen, used_tasks = [], [], set(), set()
    counts = Counter()
    for index, (speaker, text) in enumerate(lines):
        for sentence in re.split(r"(?<=[.!?…])\s+", text.strip()):
            sentence = " ".join(sentence.split())
            key = sentence.casefold().rstrip(".!")
            if not key or key in seen:
                continue
            words = set(WORD.findall(key)) - FILLER
            task = _task(sentence, speaker, recorded)
            if task:
                task_key = (task["text"].casefold(), task["assignee"], task["due"])
                if task_key not in used_tasks:
                    tasks.append({**task, "line": index})
                    used_tasks.add(task_key)
            if not task and len(words) >= 3 and not sentence.endswith("?"):
                candidates.append((index, sentence, words))
                counts.update(words)
            # The same promise may be made by a different speaker later.
            if not task:
                seen.add(key)

    def score(candidate):
        _, sentence, words = candidate
        decision = bool(re.search(r"\b(?:решили|согласовали|договорились|утвердили|decided|agreed|approved)\b", sentence, re.I))
        return sum(math.log1p(counts[word]) for word in sorted(words)) / math.sqrt(len(words)) + 2 * decision

    if not candidates:
        candidates = [(index, sentence, {sentence}) for index, (_, text) in enumerate(lines)
                      if (sentence := text.strip())][:5]
    # Reserve room for discussion near the end of long calls, where decisions are often made.
    buckets = {}
    for candidate in candidates:
        bucket = 5 * candidate[0] // max(len(lines), 1)
        if bucket not in buckets or score(candidate) > score(buckets[bucket]):
            buckets[bucket] = candidate
    return {"summary": [{"text": sentence if len(sentence) <= 420 else sentence[:419] + "…", "line": index}
                        for index, sentence, _ in buckets.values()], "tasks": tasks}
