package org.screenscribe.app;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class VoiceProfileActivity extends Language.Screen {
    private static final int PICK_SAMPLE = 1;
    private Ui ui;
    private EditText name;
    private Button choose;
    private TextView status;
    private LinearLayout profiles;
    private String pendingName;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            pendingName = state.getString("sampleName");
        }
        ui = new Ui(this);
        LinearLayout page = ui.page();
        page.addView(ui.headline(getString(R.string.voices)));
        page.addView(ui.text(getString(R.string.voices_intro), 16, ui.muted));
        name = ui.field(getString(R.string.your_name), false);
        page.addView(name, ui.gap(-1, -2, 16));
        choose = ui.filled(getString(R.string.choose_sample));
        choose.setOnClickListener(view -> pick());
        page.addView(choose, ui.gap(-1, -2, 12));
        status = ui.text("", 14, ui.muted);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status, ui.gap(-1, -2, 8));
        page.addView(ui.label(getString(R.string.saved_voices)), ui.gap(-1, -2, 20));
        profiles = new LinearLayout(this);
        profiles.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(profiles);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
        showProfiles();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("sampleName", pendingName);
    }

    private void pick() {
        try {
            pendingName = VoiceProfiles.validName(this, name.getText().toString());
        } catch (IllegalArgumentException error) {
            status.setText(error.getMessage());
            return;
        }
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
        startActivityForResult(picker, PICK_SAMPLE);
    }

    @Override
    protected void onActivityResult(int request, int resultCode, Intent data) {
        super.onActivityResult(request, resultCode, data);
        if (request != PICK_SAMPLE || resultCode != RESULT_OK || data == null
                || data.getData() == null || pendingName == null) {
            return;
        }
        Uri sample = data.getData();
        String label = pendingName;
        Context context = getApplicationContext();
        Ui.enable(choose, false);
        status.setText(R.string.checking_sample);
        new Thread(() -> {
            try {
                VoiceProfiles.enroll(context, sample, label);
                completed(Language.text(context, R.string.voice_saved));
            } catch (Exception | LinkageError error) {
                String message = error.getMessage();
                completed(message == null ? Language.text(context, R.string.voice_failed) : message);
            }
        }, "screenscribe-voice-enrollment").start();
    }

    private void completed(String message) {
        runOnUiThread(() -> {
            if (!isDestroyed() && !isFinishing()) {
                status.setText(message);
                Ui.enable(choose, true);
                showProfiles();
            }
        });
    }

    private void showProfiles() {
        profiles.removeAllViews();
        var names = VoiceProfiles.load(this).keySet().stream().sorted().toArray(String[]::new);
        if (names.length == 0) {
            profiles.addView(ui.text(getString(R.string.no_voices), 15, ui.muted), ui.gap(-1, -2, 8));
        }
        for (String label : names) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(16), ui.dp(4), ui.dp(4), ui.dp(4));
            row.setBackground(ui.shape(ui.surface, 12, ui.line));
            TextView text = ui.text(label, 16, ui.ink);
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            Button remove = ui.tonal(getString(R.string.remove));
            remove.setContentDescription(getString(R.string.remove_description, label));
            remove.setOnClickListener(view -> new android.app.AlertDialog.Builder(this)
                    .setMessage(getString(R.string.remove_confirm, label))
                    .setPositiveButton(R.string.remove, (dialog, which) -> {
                        VoiceProfiles.remove(this, label);
                        status.setText(R.string.voice_removed);
                        showProfiles();
                    })
                    .setNegativeButton(R.string.cancel_action, null)
                    .show());
            row.addView(remove);
            profiles.addView(row, ui.gap(-1, -2, 8));
        }
    }
}
