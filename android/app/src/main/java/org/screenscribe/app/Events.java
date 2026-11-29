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
import java.util.Arrays;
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
        final String context;
        String title;
        final LocalDateTime when;
        final boolean allDay;
        boolean checked; // the on-device model confirmed it was agreed
        int line;

        Event(String clock, String text, String context, String title, LocalDateTime when, boolean allDay) {
            this.clock = clock;
            this.text = text;
            this.context = context;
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
            return fileName + ", " + clock + "\n\n" + this.context; // the talk around it, not just one sentence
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
    private static final Pattern LINE = Pattern.compile("^\\[([\\d:]+)\\]\\s*(?:[^\\d:\\[\\]][^:\\[\\]]{0,39}: )?(.*)$");
    private static final Pattern PAST = Pattern.compile("(?<!\\w)(?:вчера|позавчера|прошл\\w*)(?!\\w)", FLAGS);
    private static final String[][] DAY_WORDS = {{"послезавтра", "2"}, {"завтра", "1"}, {"сегодня", "0"}};

    private Events() {}

    /** Suggestions from transcript lines "[mm:ss] text"; `recorded` is when the recording was made. */
    /** The language model's answer to {@link #prompt}: {status, title}, or null if unreadable. */
    interface Asker {
        String[] ask(String prompt) throws Exception;
    }

    static final String SYSTEM = "Ты разбираешь расшифровку рабочего разговора. Отвечай только JSON.";
    private static final int CONTEXT = 3; // lines on each side of a candidate that the model reads
    // Cancelled in the sentence itself or right after it; the 0.5B phone model misses this, so it is a rule.
    private static final Pattern CANCELLED = Pattern.compile(
            "(?<!\\w)(?:отмен\\w*|не будет|не состоится|не получится|снимаем)(?!\\w)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    // A calendar title carries no date or time: those are separate fields of the event.
    private static final Pattern DATED = Pattern.compile("\\d|(?<!\\w)(?:сегодня|завтра|послезавтра)(?!\\w)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static List<Event> find(String transcript, LocalDateTime recorded) {
        return find(transcript, recorded, null);
    }

    /**
     * Rules find candidates and compute the date; `ask` (the on-device model, may be null) reads each
     * one in context and keeps only what was agreed. Same steps as find() in events.py.
     */
    static List<Event> find(String transcript, LocalDateTime recorded, Asker ask) {
        String[] lines = transcript.split("\n");
        List<Event> events = new ArrayList<>();
        for (Event event : candidates(lines, recorded)) {
            if (cancelled(lines, event.line, recorded)) {
                continue;
            }
            if (ask != null) {
                String[] answer;
                try {
                    answer = ask.ask(prompt(lines, event, recorded));
                } catch (Exception | LinkageError failed) {
                    answer = null; // a model failure must not lose the rule's suggestion
                }
                if (answer != null) {
                    if (!"agreed".equals(answer[0])) {
                        continue; // moved, cancelled, or not a plan at all
                    }
                    String name = answer[1].trim().replaceAll("\\s+", " ");
                    if (!name.isEmpty() && grounded(name, event.text) && !DATED.matcher(name).find()) {
                        event.title = name.length() <= 60 ? name : name.substring(0, 60);
                    }
                    event.checked = true;
                }
            }
            boolean repeated = false;
            for (Event other : events) {
                repeated |= other.checked && other.when.equals(event.when);
            }
            if (!repeated) {
                events.add(event); // the same meeting confirmed twice ("в 10?" "да, в 10") is one event
            }
        }
        // "В 10?" ... "давай лучше в 12": of two agreed times for one day said close together, the last one stands.
        List<Event> kept = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            Event event = events.get(i);
            boolean replaced = false;
            for (int j = i + 1; j < events.size(); j++) {
                Event later = events.get(j);
                replaced |= event.checked && later.checked && later.when.toLocalDate().equals(event.when.toLocalDate())
                        && later.line - event.line > 0 && later.line - event.line <= CONTEXT;
            }
            if (!replaced) {
                kept.add(event);
            }
        }
        return kept;
    }

    /**
     * "Отменяем" in the sentence or in the next replies, until a reply names a date or time of its
     * own (then it is about another meeting). Same as cancelled() in events.py.
     */
    private static boolean cancelled(String[] lines, int index, LocalDateTime recorded) {
        for (int i = index; i < Math.min(lines.length, index + 3); i++) {
            String text = lines[i].replaceFirst("^\\[[\\d:]+\\]\\s*", "").toLowerCase(new Locale("ru"));
            if (i > index && (date(text, recorded.toLocalDate()) != null || time(text) != null)) {
                return false;
            }
            if (CANCELLED.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    /** A model title is used only if its words come from the sentence (small models borrow topics). */
    static boolean grounded(String name, String sentence) {
        Locale russian = new Locale("ru");
        String lower = sentence.toLowerCase(russian);
        Matcher word = Pattern.compile("\\w{4,}").matcher(name.toLowerCase(russian));
        while (word.find()) {
            String found = word.group();
            boolean kindWord = false;
            for (String[] kind : KINDS) {
                kindWord |= found.contains(kind[0]);
            }
            if (!kindWord && !lower.contains(found.substring(0, 4))) {
                return false;
            }
        }
        return true;
    }

    /** The closed question about one candidate; keep in sync with prompt() in events.py. */
    static String prompt(String[] lines, Event event, LocalDateTime recorded) {
        Locale russian = new Locale("ru");
        DateTimeFormatter day = DateTimeFormatter.ofPattern("d MMMM yyyy, EEEE", russian);
        StringBuilder fragment = new StringBuilder();
        for (int i = Math.max(0, event.line - CONTEXT); i < Math.min(lines.length, event.line + CONTEXT + 1); i++) {
            fragment.append(i == event.line ? ">>> " : "").append(lines[i]).append('\n');
        }
        String when = event.when.format(day) + (event.allDay ? "" : ", " + event.when.format(DateTimeFormatter.ofPattern("HH:mm")));
        return "Дата записи: " + recorded.format(day) + ".\n\nФрагмент разговора:\n" + fragment
                + "\nВ строке >>> упомянуто событие на " + when + ".\n"
                + "status - что это за упоминание:\n"
                + "\"agreed\" - участники договорились или назначили встречу, созвон или срок на это время;\n"
                + "\"changed\" - дальше во фрагменте время или дату поменяли;\n"
                + "\"cancelled\" - событие отменили или от него отказались;\n"
                + "\"no\" - это не план: прошлое, пример, предположение или вопрос без согласия.\n"
                + "title - название для календаря по-русски только для события из строки >>>: что это и о чем, "
                + "2-6 слов, с большой буквы. Без даты и времени, без слов из разговора вроде \"тогда\", \"хорошо\", "
                + "\"давай\", \"не забудь\", \"созвонимся\". Примеры: \"Созвон по запуску рекламы\", "
                + "\"Дедлайн по смете\", \"Встреча с юристами\".\n"
                + "Ответ в формате {\"status\": \"...\", \"title\": \"...\"}";
    }

    private static List<Event> candidates(String[] lines, LocalDateTime recorded) {
        List<Event> events = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < lines.length; index++) {
            Matcher parts = LINE.matcher(lines[index]);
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
            if (!((day != null && (time != null || trigger)) || (time != null && trigger))
                    || PAST.matcher(lower).find()) { // "вчера на созвоне в 11" is history, not a plan
                continue;
            }
            LocalDate on = day != null ? day : recorded.toLocalDate();
            LocalDateTime when = time != null ? on.atTime(time[0], time[1]) : on.atStartOfDay();
            String around = String.join("\n", Arrays.copyOfRange(lines, Math.max(0, index - 1),
                    Math.min(lines.length, index + 2)));
            String name = title(text);
            for (int back = index - 1; name.equals(text.length() <= 60 ? text : text.substring(0, 60))
                    && back >= Math.max(0, index - 3); back--) { // "Ок, тогда завтра в 12:00": kind said before
                Matcher previous = LINE.matcher(lines[back]);
                String earlier = previous.matches() ? title(previous.group(2).trim()) : "";
                for (String[] candidate : KINDS) {
                    if (earlier.startsWith(candidate[1])) {
                        name = candidate[1];
                        break;
                    }
                }
            }
            Event event = new Event(parts.group(1), text, around, name, when, time == null);
            event.line = index;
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

    // Event kind by the first meeting word in the sentence. Same as KINDS in events.py.
    private static final String[][] KINDS = {{"созвон", "Созвон"}, {"звонок", "Созвон"}, {"звонк", "Созвон"},
            {"встреч", "Встреча"}, {"встретимся", "Встреча"}, {"дейлик", "Дейлик"}, {"планерк", "Планерка"},
            {"митинг", "Митинг"}, {"совещани", "Совещание"}, {"демо", "Демо"}, {"дедлайн", "Дедлайн"},
            {"ревью", "Ревью"}, {"собеседовани", "Собеседование"}, {"презентаци", "Презентация"},
            {"синк", "Синк"}, {"стендап", "Стендап"}, {"ретро", "Ретро"}, {"обсудим", "Обсуждение"}};
    private static final Pattern FILLER = Pattern.compile("(?<!\\w)(?:тогда|хорошо|ок|окей|ладно|отлично|договорились"
            + "|значит|кстати|ну|так|еще|ещ\\w|давай\\w*|не забудь\\w*|напомин\\w*|и|а|но|у нас|будет|будем|сегодня"
            + "|завтра|послезавтра|утра|вечера|дня|часов|часа)(?!\\w)", FLAGS);

    /** "Хорошо, и не забудь дедлайн по отчету в пятницу." -> "Дедлайн по отчету". */
    static String title(String text) {
        Locale russian = new Locale("ru");
        String lower = text.toLowerCase(russian);
        int first = Integer.MAX_VALUE;
        String stem = null;
        String kind = null;
        for (String[] candidate : KINDS) {
            int at = lower.indexOf(candidate[0]);
            if (at >= 0 && at < first) {
                first = at;
                stem = candidate[0];
                kind = candidate[1];
            }
        }
        if (stem == null) {
            return text.length() <= 60 ? text : text.substring(0, 60);
        }
        String rest = lower.replaceFirst("\\w*" + stem + "\\w*", " ");
        for (Pattern pattern : new Pattern[]{WEEKDAY, DAY_MONTH, AFTER_PREPOSITION, CLOCK, FILLER}) {
            rest = pattern.matcher(rest).replaceAll(" ");
        }
        rest = rest.replaceAll("[^\\w\\s-]", " ").trim().replaceAll("\\s+", " ");
        if (rest.isEmpty() || rest.equals(kind.toLowerCase(russian))) {
            return kind;
        }
        String named = rest.matches("(по|с|со|для|о|об|про|на) .*") ? kind + " " + rest : kind + ": " + rest;
        return named.length() <= 60 ? named : named.substring(0, 60);
    }
}
