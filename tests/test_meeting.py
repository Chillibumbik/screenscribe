from datetime import date

from screenscribe.meeting import notes


def test_meeting_notes_keep_source_and_resolve_explicit_deadlines():
    lines = [
        ("Speaker 1", "Решили выпустить обновление после проверки резервного копирования."),
        ("Speaker 1", "Анна, подготовь смету к пятнице."),
        ("Борис", "Я обновлю инструкцию завтра к 15:30."),
        ("Анна", "Нужно проверить расписание."),
        ("Анна", "Я подготовила смету вчера. Я отправлю её завтра?"),
        ("Анна", "Alice will submit the report by 5.12.2026."),
        ("Speaker 1", "Опубликуй материал к 17:00."),
        ("Speaker 1", "Иван, обнови версию 2.3."),
    ]
    report = notes(lines, date(2026, 12, 2))
    assert report["summary"][0] == {"text": lines[0][1], "line": 0}
    assert [(task["line"], task["assignee"], task["due"]) for task in report["tasks"]] == [
        (1, "Анна", "2026-12-04"),
        (2, "Борис", "2026-12-03 к 15:30"),
        (3, None, None),
        (5, "Alice", "2026-12-05"),
        (6, None, "17:00"),
        (7, "Иван", None),
    ]
    assert notes(lines, None)["tasks"][0]["due"] == "к пятнице"


def test_summary_and_tasks_include_end_of_long_recording():
    lines = [("Speaker 1", "Обсудили результаты тестов в тестовой среде.")] * 2000
    lines.extend([
        ("Speaker 2", "Утвердили план выпуска новой версии."),
        ("Михаил", "Я подготовлю список изменений завтра."),
    ])
    report = notes(lines, date(2026, 12, 2))
    assert [point["line"] for point in report["summary"]] == [0, 2000]
    assert report["tasks"] == [{"line": 2001, "text": "Подготовлю список изменений", "assignee": "Михаил",
                               "due": "2026-12-03"}]
