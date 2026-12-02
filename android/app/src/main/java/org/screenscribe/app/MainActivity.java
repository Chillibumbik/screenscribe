package org.screenscribe.app;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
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
import android.provider.OpenableColumns;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Language.Screen {
    private static final int PICK_RECORDING = 1;
    private static final Pattern LINE = Pattern.compile("^(\\[[\\d:]+\\]) (?:([^\\d:\\[\\]][^:\\[\\]]{0,39}): )?(.*)$");

    private Ui ui;
    private Job job;
    private TextView tagline;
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
        // Rotation and a language change hand the job to the next instance; anything else ends it.
        if (!isChangingConfigurations() && job.worker != null) {
            job.cancelled = true;
            job.worker.interrupt();
        }
        super.onDestroy();
    }

    private void buildView() {
        LinearLayout page = ui.page();
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(ui.headline("ScreenScribe"), new LinearLayout.LayoutParams(0, -2, 1));
        Button language = ui.outlined(getResources().getConfiguration().getLocales().get(0)
                .getLanguage().toUpperCase(Locale.ROOT));
        language.setContentDescription(getString(R.string.language_description, currentLanguageName()));
        language.setOnClickListener(v -> chooseLanguage());
        header.addView(language);
        page.addView(header);
        tagline = ui.text(getString(R.string.tagline), 16, ui.muted);
        page.addView(tagline);

        LinearLayout actions = new LinearLayout(this);
        open = ui.filled(getString(R.string.choose_recording));
        open.setOnClickListener(v -> chooseRecording());
        actions.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
        cancel = ui.tonal(getString(R.string.stop));
        cancel.setOnClickListener(v -> {
            job.cancelled = true;
            job.worker.interrupt();
            job.message = getString(R.string.stopping);
            render();
        });
        actions.addView(cancel, ui.weight(8));
        page.addView(actions, ui.gap(-1, -2, 16));

        // One scrolling column: file, status, calendar suggestions, transcript, then the other screens.
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, ui.dp(8));
        filename = ui.text("", 16, ui.ink);
        filename.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        content.addView(filename, ui.gap(-1, -2, 4));
        status = ui.text("", 14, ui.muted);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status, ui.gap(-1, -2, 2));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        content.addView(progress, ui.gap(-1, ui.dp(8), 6));
        suggestions = new LinearLayout(this);
        suggestions.setOrientation(LinearLayout.VERTICAL);
        content.addView(suggestions);
        transcript = ui.text("", 16, ui.ink);
        transcript.setTextIsSelectable(true);
        transcript.setLineSpacing(ui.dp(4), 1);
        content.addView(transcript, ui.gap(-1, -2, 12));
        LinearLayout tools = new LinearLayout(this);
        Button history = ui.outlined(getString(R.string.history));
        history.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));
        tools.addView(history, new LinearLayout.LayoutParams(0, -2, 1));
        Button voices = ui.outlined(getString(R.string.voices));
        voices.setContentDescription(getString(R.string.voices_description));
        voices.setOnClickListener(v -> startActivity(new Intent(this, VoiceProfileActivity.class)));
        tools.addView(voices, ui.weight(8));
        content.addView(tools, ui.gap(-1, -2, 16));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        exports = new LinearLayout(this);
        Button copy = ui.tonal(getString(R.string.copy));
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("ScreenScribe", job.result));
            if (android.os.Build.VERSION.SDK_INT < 33) {
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
            }
        });
        exports.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        sync = ui.tonal(getString(R.string.save));
        sync.setContentDescription(getString(R.string.save_description));
        sync.setOnClickListener(v -> {
            if (HistoryClient.configured(this)) {
                job.publish(getApplicationContext());
            } else {
                startActivity(new Intent(this, HistoryActivity.class)); // connect first, then save
            }
        });
        exports.addView(sync, ui.weight(8));
        page.addView(exports, ui.gap(-1, -2, 8));
        setContentView(page);
    }

    private void render() {
        boolean working = job.worker != null;
        if (working) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        Ui.enable(open, !working && !job.saving);
        cancel.setVisibility(working ? View.VISIBLE : View.GONE);
        Ui.enable(cancel, !job.cancelled);
        progress.setVisibility(working ? View.VISIBLE : View.GONE);
        tagline.setVisibility(job.name.isEmpty() ? View.VISIBLE : View.GONE);
        filename.setText(job.name);
        filename.setVisibility(job.name.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(job.message);
        status.setTextColor(job.failed ? ui.error : ui.muted);
        status.setVisibility(job.message.isEmpty() ? View.GONE : View.VISIBLE);
        if (job.result.isEmpty()) {
            transcript.setBackground(null);
            transcript.setPadding(0, 0, 0, 0);
            transcript.setTextColor(ui.muted);
            transcript.setText(working ? R.string.hint_working : R.string.hint_empty);
        } else {
            transcript.setBackground(ui.shape(ui.surface, 16, ui.line));
            transcript.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(16));
            transcript.setTextColor(ui.ink);
            transcript.setText(styled(job.result));
        }
        showSuggestions(working);
        exports.setVisibility(!working && !job.result.isEmpty() ? View.VISIBLE : View.GONE);
        Ui.enable(sync, !job.saving);
    }

    /** Muted timestamps with wrapped lines indented under the text, each speaker name in its own color. */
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
            String stamp = parts.group(1) + "  ";
            out.append(stamp);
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
            int indent = Math.round(transcript.getPaint().measureText(stamp));
            // EXCLUSIVE: a paragraph flag would stretch this span over the lines appended after it.
            out.setSpan(new LeadingMarginSpan.Standard(0, indent), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    private void showSuggestions(boolean working) {
        suggestions.removeAllViews();
        if (working || job.result.isEmpty()) {
            suggestions.setVisibility(View.GONE);
            return;
        }
        suggestions.setVisibility(View.VISIBLE);
        Button date = ui.outlined(job.recorded == null ? getString(R.string.choose_recording_date)
                : getString(R.string.recording_date, job.recorded.toLocalDate()));
        date.setOnClickListener(v -> chooseRecordingDate());
        suggestions.addView(date, ui.gap(-1, -2, 8));
        if (!job.events.isEmpty()) {
            TextView heading = ui.label(getString(R.string.events_heading));
            heading.setTextColor(ui.accent);
            suggestions.addView(heading, ui.gap(-1, -2, 12));
        }
        for (Events.Event event : job.events) {
            boolean opened = job.opened.contains(event);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(12));
            ui.pressable(row, ui.tonal, ui.onTonal);
            row.setMinimumHeight(ui.dp(48));
            row.setAlpha(opened ? 0.7f : 1f);
            TextView when = ui.text(event.label(this), 14, ui.onTonal);
            when.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(when);
            row.addView(ui.text(event.title, 16, ui.onTonal));
            TextView action = ui.text(getString(opened ? R.string.opened_in_calendar : R.string.add_to_calendar),
                    14, ui.accent);
            action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.addView(action, ui.gap(-2, -2, 6));
            row.setContentDescription(getString(R.string.add_to_calendar_description, event.label(this), event.title));
            row.setOnClickListener(v -> {
                job.opened.add(event);
                addEvent(event);
                render();
            });
            suggestions.addView(row, ui.gap(-1, -2, 8));
        }
        Button other = ui.outlined(getString(job.events.isEmpty() ? R.string.create_event : R.string.another_event));
        other.setOnClickListener(v -> addEvent(null));
        suggestions.addView(other, ui.gap(-1, -2, 8));
        if (job.recorded != null && !job.modelChecked) {
            boolean ready = EventModel.ready(this);
            Button model = ui.tonal(getString(ready ? R.string.model_check : R.string.model_download));
            model.setOnClickListener(v -> {
                if (EventModel.ready(this)) {
                    job.recheck(getApplicationContext());
                } else {
                    EventModel.download(getApplicationContext());
                    job.message = getString(R.string.model_downloading);
                    render();
                }
            });
            suggestions.addView(model, ui.gap(-1, -2, 8));
        }
    }

    /** Opens the phone's calendar with the event filled in; without one, Google Calendar on the web. */
    private void addEvent(Events.Event event) {
        Intent insert = new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI);
        if (event != null) {
            insert.putExtra(CalendarContract.Events.TITLE, event.title)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.beginMillis())
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.endMillis())
                    .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.allDay);
        }
        try {
            startActivity(insert);
        } catch (ActivityNotFoundException noCalendarApp) {
            Uri web = event != null ? event.webUri() : Uri.parse("https://calendar.google.com/calendar/render")
                    .buildUpon().appendQueryParameter("action", "TEMPLATE").build();
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, web));
            } catch (ActivityNotFoundException noBrowser) {
                job.message = getString(R.string.no_calendar);
                job.failed = true;
                render();
            }
        }
    }

    private void chooseRecordingDate() {
        LocalDate initial = job.recorded == null ? LocalDate.now() : job.recorded.toLocalDate();
        DatePickerDialog dialog = new DatePickerDialog(this, (view, year, month, day) -> {
            job.recorded = LocalDate.of(year, month + 1, day).atStartOfDay();
            job.opened.clear();
            job.recheck(getApplicationContext());
        }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
        dialog.setTitle(R.string.choose_recording_date);
        dialog.show();
    }

    private String currentLanguageName() {
        int index = Arrays.asList(Language.CODES).indexOf(Language.code(this));
        return index <= 0 ? getString(R.string.language_system) : Language.NAMES[index];
    }

    private void chooseLanguage() {
        String[] names = Language.NAMES.clone();
        names[0] = getString(R.string.language_system);
        int checked = Math.max(0, Arrays.asList(Language.CODES).indexOf(Language.code(this)));
        new AlertDialog.Builder(this)
                .setTitle(R.string.language)
                .setSingleChoiceItems(names, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (which != checked) {
                        Language.set(this, Language.CODES[which]);
                        recreate(); // the retained job keeps the transcript across the restart
                    }
                })
                .show();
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
        String name = getString(R.string.default_name);
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                name = cursor.getString(0);
            }
        } catch (RuntimeException ignored) {
            // Some document providers omit metadata. The URI is still usable.
        }
        job.start(getApplicationContext(), uri, name);

    }

    private static final class Job {
        private final Handler main = new Handler(Looper.getMainLooper());
        private Runnable listener;
        private Thread worker;
        private String name = "";
        private String result = "";
        private List<Events.Event> events = new ArrayList<>();
        private final Set<Events.Event> opened = new HashSet<>();
        private String message = "";
        private boolean failed;
        private boolean cancelled;
        private boolean saving;
        private String id;
        private Context appContext;
        private LocalDateTime recorded;
        private volatile boolean modelChecked;

        void start(Context context, Uri uri, String filename) {
            appContext = context;
            recorded = null;
            name = filename;
            id = UUID.randomUUID().toString();
            result = "";
            events = new ArrayList<>();
            opened.clear();
            cancelled = false;
            failed = false;
            message = Language.text(context, R.string.loading_model);
            worker = new Thread(() -> {
                try {
                    String text = Transcriber.transcribe(context, uri, (time, sofar) -> main.post(() -> {
                        if (!cancelled) {
                            result = sofar; // the text grows on screen while the rest is transcribed
                            message = Language.text(context, R.string.transcribed_until, Transcriber.clock(time));
                            update();
                        }
                    }));
                    List<Events.Event> found = check(context, text);
                    main.post(() -> finish(text, Language.text(context,
                            text.isEmpty() ? R.string.no_speech : R.string.done), false, found));
                } catch (InterruptedException error) {
                    main.post(() -> finish(result, Language.text(context, R.string.cancelled), false, null));
                } catch (Exception | LinkageError error) {
                    Log.w("ScreenScribe", "Transcription failed", error);
                    String detail = error instanceof java.io.IOException ? error.getMessage() : null;
                    main.post(() -> finish(result,
                            detail == null ? Language.text(context, R.string.failed) : detail, true, null));
                }
            }, "screenscribe-transcription");
            worker.start();
            update();
        }

        void publish(Context context) {
            HistoryClient client = HistoryClient.load(context);
            saving = true;
            failed = false;
            message = Language.text(context, R.string.saving);
            update();
            LocalDateTime recordingDate = recorded;
            new Thread(() -> {
                try {
                    JSONObject payload = new JSONObject().put("title", name).put("transcript", result);
                    if (recordingDate != null) {
                        payload.put("recorded", recordingDate.toLocalDate().toString());
                    }
                    client.request("/api/history/" + id, payload);
                    main.post(() -> published(Language.text(context, R.string.saved), false));
                } catch (Exception error) {
                    main.post(() -> published(Language.text(context, R.string.save_failed, error.getMessage()), true));
                }
            }, "screenscribe-share").start();
        }

        private void published(String status, boolean error) {
            saving = false;
            failed = error;
            message = status;
            update();
        }

        /**
         * Meetings in the text: rules, then the on-device model when it is downloaded. Runs on a
         * worker thread; loading the model takes a few seconds and each candidate about one more.
         */
        private List<Events.Event> check(Context context, String text) {
            modelChecked = false;
            if (recorded == null || text.isEmpty() || !EventModel.ready(context)) {
                return Events.find(text, recorded);
            }
            main.post(() -> {
                message = Language.text(context, R.string.checking_meetings);
                update();
            });
            try (EventModel model = new EventModel(context)) {
                List<Events.Event> found = Events.find(text, recorded, model::ask);
                modelChecked = true;
                return found;
            } catch (Exception | LinkageError failed) {
                Log.w("ScreenScribe", "On-device model failed", failed);
                return Events.find(text, recorded);
            }
        }

        /** After the model is downloaded: check the meetings of the transcript on screen again. */
        void recheck(Context context) {
            String text = result;
            failed = false;
            worker = new Thread(() -> {
                List<Events.Event> found = check(context, text);
                int messageId = modelChecked ? R.string.model_checked
                        : EventModel.ready(context) ? R.string.model_failed : R.string.recording_date_set;
                main.post(() -> finish(text, Language.text(context, messageId), false, found));
            }, "screenscribe-meetings");
            worker.start();
            update();
        }

        /** Keeps whatever was transcribed, also after Stop or an error halfway through. */
        private void finish(String text, String finalMessage, boolean error, List<Events.Event> found) {
            worker = null;
            result = text;
            events = found != null ? found : Events.find(text, recorded);
            failed = error;
            message = finalMessage;
            update();
        }

        private void update() {
            if (listener != null) {
                listener.run();
            }
        }
    }
}
