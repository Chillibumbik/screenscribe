package org.screenscribe.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    private static final int PICK_RECORDING = 1;
    private static final Pattern LINE = Pattern.compile("^(\\[[\\d:]+\\]) (?:([^\\d:\\[\\]]{1,40}): )?(.*)$");

    private Ui ui;
    private Job job;
    private TextView filename;
    private TextView status;
    private TextView transcript;
    private LinearLayout suggestions;
    private Button open;
    private Button cancel;
    private LinearLayout exports;
    private Button sync;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Object retained = getLastNonConfigurationInstance();
        job = retained instanceof Job ? (Job) retained : new Job();
        ui = new Ui(this);
        buildView();
        job.listener = this::render;
        render();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return job;
    }

    @Override
    protected void onDestroy() {
        job.listener = null;
        if (isFinishing() && job.worker != null) {
            job.cancelled = true;
            job.worker.interrupt();
        }
        super.onDestroy();
    }

    private void buildView() {
        LinearLayout page = ui.page();
        page.addView(ui.headline("ScreenScribe"));
        page.addView(ui.text("Расшифровка встреч на телефоне. Работает без интернета.", 15, ui.muted));

        LinearLayout actions = new LinearLayout(this);
        open = ui.filled("Выбрать запись");
        open.setOnClickListener(v -> chooseRecording());
        actions.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
        cancel = ui.tonal("Остановить");
        cancel.setOnClickListener(v -> {
            job.cancelled = true;
            job.worker.interrupt();
            job.message = "Останавливаю…";
            render();
        });
        actions.addView(cancel, ui.weight(8));
        page.addView(actions, ui.gap(-1, -2, 16));

        filename = ui.text("", 16, ui.ink);
        filename.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        page.addView(filename, ui.gap(-1, -2, 16));
        status = ui.text("", 14, ui.muted);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status, ui.gap(-1, -2, 2));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        page.addView(progress, ui.gap(-1, ui.dp(8), 6));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(16));
        suggestions = new LinearLayout(this);
        suggestions.setOrientation(LinearLayout.VERTICAL);
        content.addView(suggestions);
        transcript = ui.text("", 16, ui.ink);
        transcript.setTextIsSelectable(true);
        transcript.setLineSpacing(ui.dp(4), 1);
        content.addView(transcript);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        ui.card(scroll);
        LinearLayout.LayoutParams scrollLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        scrollLayout.topMargin = ui.dp(12);
        page.addView(scroll, scrollLayout);

        exports = new LinearLayout(this);
        Button copy = ui.tonal("Копировать");
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("ScreenScribe", job.result));
            if (android.os.Build.VERSION.SDK_INT < 33) {
                Toast.makeText(this, "Текст скопирован", Toast.LENGTH_SHORT).show();
            }
        });
        exports.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        sync = ui.tonal("В историю");
        sync.setOnClickListener(v -> job.publish(getApplicationContext()));
        exports.addView(sync, ui.weight(8));
        Button calendar = ui.tonal("Событие");
        calendar.setContentDescription("Добавить событие в календарь");
        calendar.setOnClickListener(v -> addEvent(null));
        exports.addView(calendar, ui.weight(8));
        page.addView(exports, ui.gap(-1, -2, 12));

        LinearLayout tools = new LinearLayout(this);
        Button history = ui.outlined("Общая история");
        history.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));
        tools.addView(history, new LinearLayout.LayoutParams(0, -2, 1));
        Button voices = ui.outlined("Голоса");
        voices.setContentDescription("Голосовые профили");
        voices.setOnClickListener(v -> startActivity(new Intent(this, VoiceProfileActivity.class)));
        tools.addView(voices, ui.weight(8));
        page.addView(tools, ui.gap(-1, -2, 8));
        setContentView(page);
    }

    private void render() {
        boolean working = job.worker != null;
        Ui.enable(open, !working && !job.saving);
        cancel.setVisibility(working ? View.VISIBLE : View.GONE);
        Ui.enable(cancel, !job.cancelled);
        progress.setVisibility(working ? View.VISIBLE : View.INVISIBLE);
        filename.setText(job.name);
        filename.setVisibility(job.name.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(job.message);
        status.setVisibility(job.message.isEmpty() ? View.GONE : View.VISIBLE);
        if (job.result.isEmpty()) {
            transcript.setTextColor(ui.muted);
            transcript.setText(working ? "Текст появится здесь по мере расшифровки."
                    : "Выберите аудио или видео с речью: WAV, MP3, M4A, MP4. Здесь появится текст с таймкодами,"
                    + " а голоса из профилей будут подписаны именами. Если в разговоре договорились о встрече,"
                    + " приложение предложит добавить ее в календарь.");
        } else {
            transcript.setTextColor(ui.ink);
            transcript.setText(styled(job.result));
        }
        showSuggestions();
        exports.setVisibility(job.result.isEmpty() ? View.GONE : View.VISIBLE);
        Ui.enable(sync, !job.saving);
    }

    /** Timestamps in a quiet monospace, each speaker name in its own color. */
    private CharSequence styled(String text) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        Map<String, Integer> colors = new HashMap<>();
        for (String line : text.split("\n")) {
            Matcher parts = LINE.matcher(line);
            if (!parts.matches()) {
                out.append(line).append('\n');
                continue;
            }
            int start = out.length();
            out.append(parts.group(1)).append("  ");
            out.setSpan(new TypefaceSpan("monospace"), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new ForegroundColorSpan(ui.muted), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (parts.group(2) != null) {
                String name = parts.group(2);
                Integer color = colors.get(name);
                if (color == null) {
                    color = ui.voices[colors.size() % ui.voices.length];
                    colors.put(name, color);
                }
                int nameStart = out.length();
                out.append(name).append(": ");
                out.setSpan(new StyleSpan(Typeface.BOLD), nameStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new ForegroundColorSpan(color), nameStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            out.append(parts.group(3)).append('\n');
        }
        return out;
    }

    private void showSuggestions() {
        suggestions.removeAllViews();
        if (job.events.isEmpty()) {
            suggestions.setVisibility(View.GONE);
            return;
        }
        suggestions.setVisibility(View.VISIBLE);
        TextView heading = ui.label(job.events.size() == 1 ? "В разговоре упомянута встреча"
                : "В разговоре упомянуты встречи");
        heading.setTextColor(ui.accent);
        suggestions.addView(heading);
        for (Events.Event event : job.events) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(12));
            row.setBackground(ui.shape(ui.tonal, 12, 0));
            row.setMinimumHeight(ui.dp(48));
            TextView when = ui.text(event.label(), 14, ui.onTonal);
            when.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(when);
            row.addView(ui.text(event.title, 15, ui.onTonal));
            TextView action = ui.text("Добавить в календарь", 14, ui.accent);
            action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(action, ui.gap(-2, -2, 6));
            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription("Добавить в календарь: " + event.label() + ", " + event.title);
            row.setOnClickListener(v -> addEvent(event));
            suggestions.addView(row, ui.gap(-1, -2, 8));
        }
        View rule = new View(this);
        rule.setBackgroundColor(ui.line);
        suggestions.addView(rule, ui.gap(-1, ui.dp(1), 14));
        suggestions.addView(new View(this), ui.gap(-1, ui.dp(10), 0));
    }

    /** Opens the phone's calendar with the event filled in; without one, Google Calendar on the web. */
    private void addEvent(Events.Event event) {
        Intent insert = new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI);
        if (event == null) {
            insert.putExtra(CalendarContract.Events.TITLE, job.name.replaceFirst("\\.[^.]+$", ""))
                    .putExtra(CalendarContract.Events.DESCRIPTION, job.result);
        } else {
            insert.putExtra(CalendarContract.Events.TITLE, event.title)
                    .putExtra(CalendarContract.Events.DESCRIPTION, event.details(job.name))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.beginMillis())
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.endMillis())
                    .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.allDay);
        }
        try {
            startActivity(insert);
        } catch (ActivityNotFoundException noCalendarApp) {
            Uri web = event != null ? event.webUri(job.name) : Uri.parse("https://calendar.google.com/calendar/render")
                    .buildUpon().appendQueryParameter("action", "TEMPLATE")
                    .appendQueryParameter("text", job.name).build();
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, web));
            } catch (ActivityNotFoundException noBrowser) {
                job.message = "На телефоне нет ни календаря, ни браузера.";
                render();
            }
        }
    }

    private void chooseRecording() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.setType("*/*");
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
        startActivityForResult(picker, PICK_RECORDING);
    }

    @Override
    protected void onActivityResult(int request, int resultCode, Intent data) {
        super.onActivityResult(request, resultCode, data);
        if (request != PICK_RECORDING || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        String name = "Запись";
        LocalDateTime recorded = LocalDateTime.now();
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                if (!cursor.isNull(0)) {
                    name = cursor.getString(0);
                }
                if (!cursor.isNull(1) && cursor.getLong(1) > 0) {
                    // "Tomorrow" in a recording means the day after it was made, not after today.
                    recorded = LocalDateTime.ofInstant(Instant.ofEpochMilli(cursor.getLong(1)), ZoneId.systemDefault());
                }
            }
        } catch (RuntimeException ignored) {
            // Some document providers omit metadata. The URI is still usable.
        }
        job.start(getApplicationContext(), uri, name, recorded);
    }

    private static final class Job {
        private final Handler main = new Handler(Looper.getMainLooper());
        private Runnable listener;
        private Thread worker;
        private String name = "";
        private String result = "";
        private List<Events.Event> events = new ArrayList<>();
        private String message = "";
        private boolean cancelled;
        private boolean saving;
        private String id;

        void start(Context context, Uri uri, String filename, LocalDateTime recorded) {
            name = filename;
            id = UUID.randomUUID().toString();
            result = "";
            events = new ArrayList<>();
            cancelled = false;
            message = "Загружаю модель речи…";
            worker = new Thread(() -> {
                try {
                    String text = Transcriber.transcribe(context, uri, time -> main.post(() -> {
                        if (!cancelled) {
                            message = "Расшифровано до " + Transcriber.clock(time);
                            update();
                        }
                    }));
                    List<Events.Event> found = Events.find(text, recorded);
                    main.post(() -> {
                        events = found;
                        finish(text, text.isEmpty() ? "Речь не найдена." : "Готово.");
                    });
                } catch (InterruptedException error) {
                    main.post(() -> finish("", "Расшифровка остановлена."));
                } catch (Exception | LinkageError error) {
                    Log.w("ScreenScribe", "Transcription failed", error);
                    String detail = error instanceof java.io.IOException ? error.getMessage() : null;
                    main.post(() -> finish("", detail == null
                            ? "Не удалось расшифровать файл. Попробуйте другой аудио- или видеофайл." : detail));
                }
            }, "screenscribe-transcription");
            worker.start();
            update();
        }

        void publish(Context context) {
            HistoryClient client;
            try {
                client = HistoryClient.load(context);
            } catch (IllegalArgumentException missing) {
                message = "Сначала подключитесь к серверу в разделе \"Общая история\".";
                update();
                return;
            }
            saving = true;
            message = "Сохраняю в историю…";
            update();
            new Thread(() -> {
                try {
                    JSONObject payload = new JSONObject().put("title", name).put("transcript", result);
                    client.request("/api/history/" + id, payload);
                    main.post(() -> published("Сохранено в общую историю."));
                } catch (Exception error) {
                    main.post(() -> published("Не удалось сохранить. " + error.getMessage()));
                }
            }, "screenscribe-share").start();
        }

        private void published(String status) {
            saving = false;
            message = status;
            update();
        }

        private void finish(String text, String finalMessage) {
            worker = null;
            result = cancelled ? "" : text;
            if (cancelled) {
                events = new ArrayList<>();
            }
            message = cancelled ? "Расшифровка остановлена." : finalMessage;
            update();
        }

        private void update() {
            if (listener != null) {
                listener.run();
            }
        }
    }
}
