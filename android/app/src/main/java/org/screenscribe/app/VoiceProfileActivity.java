package org.screenscribe.app;

import android.app.Activity;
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

public final class VoiceProfileActivity extends Activity {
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
        page.addView(ui.headline("Голоса"));
        page.addView(ui.text("Запишите на диктофон 10-30 секунд своей речи в тишине и выберите файл."
                + " Потом в расшифровках вместо номера появится ваше имя. Профиль хранится только на этом телефоне.",
                15, ui.muted));
        name = ui.field("Ваше имя", false);
        page.addView(name, ui.gap(-1, -2, 16));
        choose = ui.filled("Выбрать образец голоса");
        choose.setOnClickListener(view -> pick());
        page.addView(choose, ui.gap(-1, -2, 12));
        status = ui.text("", 14, ui.muted);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status, ui.gap(-1, -2, 8));
        page.addView(ui.label("Сохраненные голоса"), ui.gap(-1, -2, 20));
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
        Ui.enable(choose, false);
        status.setText("Проверяю образец голоса…");
        new Thread(() -> {
            try {
                VoiceProfiles.enroll(context, sample, label);
                completed("Голос сохранен.");
            } catch (Exception | LinkageError error) {
                String message = error.getMessage();
                completed(message == null ? "Не удалось создать профиль голоса." : message);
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
            profiles.addView(ui.text("Пока ни одного. Добавьте свой голос, чтобы в расшифровке было видно, где говорите вы.",
                    15, ui.muted), ui.gap(-1, -2, 8));
        }
        for (String label : names) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(16), ui.dp(4), ui.dp(4), ui.dp(4));
            row.setBackground(ui.shape(ui.surface, 12, ui.line));
            TextView text = ui.text(label, 16, ui.ink);
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            Button remove = ui.tonal("Удалить");
            remove.setContentDescription("Удалить голос " + label);
            remove.setOnClickListener(view -> {
                VoiceProfiles.remove(this, label);
                status.setText("Голос удален. Старые расшифровки не меняются.");
                showProfiles();
            });
            row.addView(remove);
            profiles.addView(row, ui.gap(-1, -2, 8));
        }
    }
}
