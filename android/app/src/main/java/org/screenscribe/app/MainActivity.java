package org.screenscribe.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.UUID;

public final class MainActivity extends Activity {
    private static final int PICK_RECORDING = 1;
    private static final int INK = Color.rgb(23, 41, 35);
    private static final int MUTED = Color.rgb(69, 90, 81);
    private static final int GREEN = Color.rgb(32, 86, 74);

    private Job job;
    private TextView filename;
    private TextView status;
    private TextView transcript;
    private Button open;
    private Button cancel;
    private Button copy;
    private Button sync;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Object retained = getLastNonConfigurationInstance();
        job = retained instanceof Job ? (Job) retained : new Job();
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
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.rgb(244, 246, 243));
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(dp(22) + insets.getSystemWindowInsetLeft(),
                    dp(20) + insets.getSystemWindowInsetTop(),
                    dp(22) + insets.getSystemWindowInsetRight(),
                    dp(16) + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });

        TextView title = text("ScreenScribe", 32, INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        page.addView(title);
        page.addView(text("Offline transcription for Russian recordings", 15, MUTED));

        LinearLayout actions = new LinearLayout(this);
        open = button("Choose recording", true);
        open.setOnClickListener(v -> chooseRecording());
        actions.addView(open);
        cancel = button("Cancel", false);
        cancel.setOnClickListener(v -> {
            job.cancelled = true;
            job.worker.interrupt();
            job.message = "Cancelling…";
            render();
        });
        actions.addView(cancel);
        LinearLayout.LayoutParams actionLayout = new LinearLayout.LayoutParams(-1, -2);
        actionLayout.topMargin = dp(14);
        page.addView(actions, actionLayout);

        filename = text("", 16, INK);
        filename.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        page.addView(filename);
        status = text("", 14, MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        page.addView(progress, new LinearLayout.LayoutParams(-1, dp(12)));

        ScrollView scroll = new ScrollView(this);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(Color.WHITE);
        surface.setCornerRadius(dp(16));
        scroll.setBackground(surface);
        scroll.setFillViewport(true);
        transcript = text("", 17, INK);
        transcript.setTextIsSelectable(true);
        transcript.setPadding(dp(16), dp(14), dp(16), dp(14));
        transcript.setLineSpacing(dp(5), 1);
        scroll.addView(transcript);
        LinearLayout.LayoutParams scrollLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        scrollLayout.topMargin = dp(14);
        page.addView(scroll, scrollLayout);

        copy = button("Copy transcript", false);
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("ScreenScribe transcript", job.result));
            if (android.os.Build.VERSION.SDK_INT < 33) {
                Toast.makeText(this, "Transcript copied", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout exports = new LinearLayout(this);
        exports.addView(copy);
        sync = button("Save to history", false);
        sync.setOnClickListener(v -> job.publish(getApplicationContext()));
        exports.addView(sync);
        page.addView(exports);
        Button history = button("Shared history", false);
        history.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));
        Button voices = button("Voice profiles", false);
        voices.setOnClickListener(v -> startActivity(new Intent(this, VoiceProfileActivity.class)));
        LinearLayout tools = new LinearLayout(this);
        tools.addView(history, new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(voices, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(tools);
        setContentView(page);
    }

    private void render() {
        boolean working = job.worker != null;
        open.setEnabled(!working && !job.saving);
        cancel.setVisibility(working ? View.VISIBLE : View.GONE);
        cancel.setEnabled(!job.cancelled);
        progress.setVisibility(working ? View.VISIBLE : View.GONE);
        filename.setText(job.name);
        filename.setVisibility(job.name.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(job.message);
        transcript.setText(job.result);
        copy.setVisibility(job.result.isEmpty() ? View.GONE : View.VISIBLE);
        sync.setVisibility(job.result.isEmpty() ? View.GONE : View.VISIBLE);
        sync.setEnabled(!job.saving);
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
        String name = "Selected recording";
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                name = cursor.getString(0);
            }
        } catch (RuntimeException ignored) {
            // Some document providers omit metadata. The URI is still usable.
        }
        job.start(getApplicationContext(), uri, name);
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this, null, primary ? android.R.attr.buttonStyle
                : android.R.attr.borderlessButtonStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.WHITE : GREEN);
        if (primary) {
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(GREEN));
        }
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class Job {
        private final Handler main = new Handler(Looper.getMainLooper());
        private Runnable listener;
        private Thread worker;
        private String name = "";
        private String result = "";
        private String message = "Choose an audio or video file to get started.";
        private boolean cancelled;
        private boolean saving;
        private String id;

        void start(Context context, Uri uri, String filename) {
            name = filename;
            id = UUID.randomUUID().toString();
            result = "";
            cancelled = false;
            message = "Loading the speech model…";
            worker = new Thread(() -> {
                try {
                    String text = Transcriber.transcribe(context, uri, time -> main.post(() -> {
                        if (!cancelled) {
                            message = "Transcribed through " + Transcriber.clock(time);
                            update();
                        }
                    }));
                    main.post(() -> finish(text, text.isEmpty() ? "No speech found." : "Transcription complete."));
                } catch (InterruptedException error) {
                    main.post(() -> finish("", "Transcription cancelled."));
                } catch (Exception | LinkageError error) {
                    Log.w("ScreenScribe", "Transcription failed", error);
                    String detail = error instanceof java.io.IOException ? error.getMessage() : null;
                    main.post(() -> finish("", detail == null
                            ? "Could not transcribe this file. Try another audio or video file." : detail));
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
                message = "Connect to your server in Shared history first.";
                update();
                return;
            }
            saving = true;
            message = "Saving transcript…";
            update();
            new Thread(() -> {
                try {
                    JSONObject payload = new JSONObject().put("title", name).put("transcript", result);
                    client.request("/api/history/" + id, payload);
                    main.post(() -> published("Saved to shared history."));
                } catch (Exception error) {
                    main.post(() -> published("Could not save transcript. " + error.getMessage()));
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
            message = cancelled ? "Transcription cancelled." : finalMessage;
            update();
        }

        private void update() {
            if (listener != null) {
                listener.run();
            }
        }
    }
}
