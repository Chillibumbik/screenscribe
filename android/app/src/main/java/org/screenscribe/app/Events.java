package org.screenscribe.app;

import android.content.Context;
import android.net.Uri;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Calendar events mentioned in Russian speech. Same rules as src/screenscribe/events.py. */
final class Events {
    static final class Event {
        final String clock;
        final String text;
        final String title;
        final LocalDateTime when;
        final boolean allDay;

        Event(String clock, String text, String title, LocalDateTime when, boolean allDay) {
            this.clock = clock;
            this.text = text;
            this.title = title;
            this.when = when;
            this.allDay = allDay;
        }

        long beginMillis() {
            // Calendar providers store all-day events at UTC midnight.
            return allDay ? when.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                    : when.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }

        long endMillis() {
            return allDay ? beginMillis() + 24 * 3600_000L : beginMillis() + 3600_000L;
        }

        String label(Context context) {
            Locale locale = context.getResources().getConfiguration().getLocales().get(0);
            String day = when.format(DateTimeFormatter.ofPattern("d MMMM, EEEE", locale));
            return allDay ? day : day + ", " + when.format(DateTimeFormatter.ofPattern("HH:mm"));
        }

        Uri webUri(Context context, String fileName) {
            DateTimeFormatter stamp = DateTimeFormatter.ofPattern(allDay ? "yyyyMMdd" : "yyyyMMdd'T'HHmmss");
            LocalDateTime end = allDay ? when.plusDays(1) : when.plusHours(1);
            return Uri.parse("https://calendar.google.com/calendar/render").buildUpon()
                    .appendQueryParameter("action", "TEMPLATE")
                    .appendQueryParameter("text", title)
                    .appendQueryParameter("dates", when.format(stamp) + "/" + end.format(stamp))
                    .appendQueryParameter("details", details(context, fileName))
                    .build();
        }

        String details(Context context, String fileName) {
            return context.getString(R.string.event_details, fileName, clock, text);
        }
    }

    // Android's ICU regex treats \w as Unicode already and rejects UNICODE_CHARACTER_CLASS.
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final String[] WEEKDAY_NAMES = {"понедельник", "вторник", "среду", "среда", "четверг",
            "пятницу", "пятница", "субботу", "суббота", "воскресенье"};
    private static final DayOfWeek[] WEEKDAY_VALUES = {DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY,
            DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY};
    private static final List<String> MONTHS = List.of("января", "февраля", "марта", "апреля", "мая",
            "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря");
    private static final String[] TRIGGERS = {"встреч", "созвон", "звонок", "звонк", "дейлик", "планерк",
            "митинг", "совещани", "демо", "дедлайн", "ревью", "собеседовани", "презентаци", "синк",
            "стендап", "ретро", "встретимся", "обсудим"};
    // "в 2 раза", "на 50%", "на 15 минут", "к 5 декабря": a number, not a time
    private static final String NOT_TIME = "(?!\\d)(?!\\s*(?:раз|%|процент|человек|штук|тыс|млн|руб|лет|год|минут|сек|дней|недел|месяц"
            + "|январ|феврал|март|апрел|ма[яй]|июн|июл|август|сентябр|октябр|ноябр|декабр))";
    private static final Pattern AFTER_PREPOSITION = Pattern.compile(
            "(?<!\\w)(?:в|к|на|до|с)\\s+(\\d{1,2})(?:[:.](\\d\\d))?" + NOT_TIME, FLAGS);
    // "5.12" is a date, so a bare time needs a colon
    private static final Pattern CLOCK = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d\\d)" + NOT_TIME, FLAGS);
    private static final Pattern WEEKDAY = Pattern.compile(
            "(?<!\\w)(?:в|во|на|к|до)\\s+(" + String.join("|", WEEKDAY_NAMES) + ")(?!\\w)", FLAGS);
    private static final Pattern DAY_MONTH = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\s+(" + String.join("|", MONTHS) + ")(?!\\w)", FLAGS);
    private static final Pattern EVENING = Pattern.compile("^\\s*(?:час\\w*\\s+)?(вечера|дня)", FLAGS);
    // The speaker name, when there is one, is not part of the sentence.
    private static final Pattern LINE = Pattern.compile("^\\[([\\d:]+)\\]\\s*(?:[^\\d:\\[\\]]{1,40}: )?(.*)$");
    private static final String[][] DAY_WORDS = {{"послезавтра", "2"}, {"завтра", "1"}, {"сегодня", "0"}};

    private Events() {}

    /** Suggestions from transcript lines "[mm:ss] text"; `recorded` is when the recording was made. */
    static List<Event> find(String transcript, LocalDateTime recorded) {
        List<Event> events = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String line : transcript.split("\n")) {
            Matcher parts = LINE.matcher(line);
            if (!parts.matches()) {
                continue;
            }
            String text = parts.group(2).trim();
            String lower = text.toLowerCase(new Locale("ru"));
            LocalDate day = date(lower, recorded.toLocalDate());
            int[] time = time(lower);
            boolean trigger = false;
            for (String stem : TRIGGERS) {
                trigger |= lower.contains(stem);
            }
            if (!((day != null && (time != null || trigger)) || (time != null && trigger))) {
                continue;
            }
            LocalDate on = day != null ? day : recorded.toLocalDate();
            LocalDateTime when = time != null ? on.atTime(time[0], time[1]) : on.atStartOfDay();
            Event event = new Event(parts.group(1), text, title(text), when, time == null);
            if (seen.add(when + "|" + event.title) && events.size() < 10) {
                events.add(event);
            }
        }
        return events;
    }

    static LocalDate date(String text, LocalDate today) {
        for (String[] word : DAY_WORDS) {
            if (Pattern.compile("(?<!\\w)" + word[0] + "(?!\\w)").matcher(text).find()) { // not "завтрак"
                return today.plusDays(Integer.parseInt(word[1]));
            }
        }
        Matcher weekday = WEEKDAY.matcher(text);
        if (weekday.find()) {
            for (int i = 0; i < WEEKDAY_NAMES.length; i++) {
                if (WEEKDAY_NAMES[i].equals(weekday.group(1))) {
                    return today.with(TemporalAdjusters.next(WEEKDAY_VALUES[i]));
                }
            }
        }
        Matcher dayMonth = DAY_MONTH.matcher(text);
        if (dayMonth.find()) {
            int month = MONTHS.indexOf(dayMonth.group(2)) + 1;
            int number = Integer.parseInt(dayMonth.group(1));
            try {
                LocalDate found = LocalDate.of(today.getYear(), month, number);
                return found.isBefore(today) ? found.plusYears(1) : found;
            } catch (java.time.DateTimeException invalid) {
                return null; // 31 of a short month
            }
        }
        return null;
    }

    static int[] time(String text) {
        for (Pattern pattern : new Pattern[]{AFTER_PREPOSITION, CLOCK}) {
            Matcher match = pattern.matcher(text);
            while (match.find()) {
                int hour = Integer.parseInt(match.group(1));
                int minute = match.group(2) == null ? 0 : Integer.parseInt(match.group(2));
                if (hour > 23 || minute > 59) {
                    continue;
                }
                if (hour < 12 && EVENING.matcher(text.substring(match.end())).find()) {
                    hour += 12;
                }
                return new int[]{hour, minute};
            }
        }
        return null;
    }

    static String title(String text) {
        if (text.length() <= 60) {
            return text;
        }
        String cut = text.substring(0, 60);
        if (text.charAt(60) != ' ' && cut.contains(" ")) {
            cut = cut.substring(0, cut.lastIndexOf(' '));
        }
        return cut.replaceAll("[ ,.;:]+$", "") + "…";
    }
}
