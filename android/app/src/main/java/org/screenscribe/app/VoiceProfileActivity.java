package org.screenscribe.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class VoiceProfileActivity extends Activity {
    private static final int PICK_SAMPLE = 1;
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
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            int pad = (int) (16 * getResources().getDisplayMetrics().density);
            view.setPadding(pad + insets.getSystemWindowInsetLeft(), pad + insets.getSystemWindowInsetTop(),
                    pad + insets.getSystemWindowInsetRight(), pad + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        TextView heading = new TextView(this);
        heading.setText("Voice profiles");
        heading.setTextSize(26);
        page.addView(heading);
        TextView guidance = new TextView(this);
        guidance.setText("Record yourself speaking alone for 10–30 seconds, then choose the file. Saving the same name replaces that profile.");
        page.addView(guidance);
        name = new EditText(this);
        name.setHint("Your name");
        name.setSingleLine(true);
        page.addView(name);
        choose = new Button(this);
        choose.setAllCaps(false);
        choose.setText("Choose my voice sample");
        choose.setOnClickListener(view -> pick());
        page.addView(choose);
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status);
        profiles = new LinearLayout(this);
        profiles.setOrientation(LinearLayout.VERTICAL);
        page.addView(profiles);
        scroll.addView(page);
        setContentView(scroll);
        showProfiles();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("sampleName", pendingName);
    }

    private void pick() {
        try {
            pendingName = VoiceProfiles.validName(name.getText().toString());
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
        choose.setEnabled(false);
        status.setText("Checking your voice sample…");
        new Thread(() -> {
            try {
                VoiceProfiles.enroll(context, sample, label);
                completed("Voice profile saved.");
            } catch (Exception | LinkageError error) {
                String message = error.getMessage();
                completed(message == null ? "Could not create a voice profile." : message);
            }
        }, "screenscribe-voice-enrollment").start();
    }

    private void completed(String message) {
        runOnUiThread(() -> {
            if (!isDestroyed() && !isFinishing()) {
                status.setText(message);
                choose.setEnabled(true);
                showProfiles();
            }
        });
    }

    private void showProfiles() {
        profiles.removeAllViews();
        VoiceProfiles.load(this).keySet().stream().sorted().forEach(label -> {
            LinearLayout row = new LinearLayout(this);
            TextView text = new TextView(this);
            text.setText(label);
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            Button remove = new Button(this);
            remove.setAllCaps(false);
            remove.setText("Remove");
            remove.setContentDescription("Remove voice profile for " + label);
            remove.setOnClickListener(view -> {
                VoiceProfiles.remove(this, label);
                status.setText("Voice profile removed.");
                showProfiles();
            });
            row.addView(remove);
            profiles.addView(row);
        });
    }
}
