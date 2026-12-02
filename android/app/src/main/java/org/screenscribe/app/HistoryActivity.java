package org.screenscribe.app;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

public final class HistoryActivity extends Language.Screen {
    private Ui ui;
    private LinearLayout content;
    private EditText address;
    private EditText password;
    private TextView status;
    private Button refresh;
    private HistoryClient client;
    private Button change;
    private boolean showingDetail;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        LinearLayout page = ui.page();
        page.addView(ui.headline(getString(R.string.shared_history)));
        page.addView(ui.text(getString(R.string.history_intro), 16, ui.muted));
        address = ui.field(getString(R.string.server_hint), false);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        page.addView(address, ui.gap(-1, -2, 16));
        password = ui.field(getString(R.string.password_hint), true);
        page.addView(password, ui.gap(-1, -2, 8));
        refresh = ui.filled(getString(R.string.connect));
        refresh.setOnClickListener(view -> connect());
        change = ui.outlined(getString(R.string.change_server));
        change.setOnClickListener(view -> showForm(true));
        LinearLayout buttons = new LinearLayout(this);
        buttons.addView(refresh, new LinearLayout.LayoutParams(0, -2, 1));
        buttons.addView(change, ui.weight(8));
        page.addView(buttons, ui.gap(-1, -2, 12));
        status = ui.text("", 14, ui.muted);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status, ui.gap(-1, -2, 8));
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        LinearLayout.LayoutParams scrollLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        scrollLayout.topMargin = ui.dp(8);
        page.addView(scroll, scrollLayout);
        setContentView(page);
        try {
            client = HistoryClient.load(this);
            address.setText(client.address());
            showForm(false);
            list();
        } catch (IllegalArgumentException missing) {
            showForm(true);
            status.setText(R.string.history_setup);
        }
    }

    /** Once connected, the address and password step aside for the list. */
    private void showForm(boolean visible) {
        int form = visible ? View.VISIBLE : View.GONE;
        address.setVisibility(form);
        password.setVisibility(form);
        change.setVisibility(visible ? View.GONE : View.VISIBLE);
        refresh.setText(visible ? R.string.connect : R.string.refresh);
    }

    @Override
    public void onBackPressed() {
        if (showingDetail) {
            list(); // Back from a transcript returns to the list, like the in-page button
        } else {
            super.onBackPressed();
        }
    }

    private void connect() {
        try {
            if (password.length() > 0 || client == null || !client.address().equals(address.getText().toString().trim())) {
                client = HistoryClient.configure(this, address.getText().toString(), password.getText().toString());
                password.setText("");
            }
            showForm(false);
            list();
        } catch (IllegalArgumentException error) {
            status.setText(error.getMessage());
        }
    }

    private void list() {
        showingDetail = false;
        fetch("/api/history", res -> {
            JSONArray entries = new JSONArray(res);
            content.removeAllViews();
            status.setText(entries.length() == 0 ? getString(R.string.history_empty)
                    : getString(R.string.history_count, entries.length()));
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.getJSONObject(i);
                String id = item.getString("id");
                if (!id.matches("[a-f0-9-]{32,64}")) {
                    continue;
                }
                Button row = ui.outlined(item.getString("title"));
                row.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
                row.setOnClickListener(v -> detail(id));
                content.addView(row, ui.gap(-1, -2, 8));
            }
        });
    }

    private void detail(String id) {
        fetch("/api/history/" + id, res -> {
            showingDetail = true;
            JSONObject entry = new JSONObject(res);
            content.removeAllViews();
            status.setText("");
            Button back = ui.tonal(getString(R.string.all_transcripts));
            back.setOnClickListener(v -> list());
            content.addView(back, ui.gap(-2, -2, 0));
            TextView title = ui.text(entry.getString("title"), 18, ui.ink);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            content.addView(title, ui.gap(-1, -2, 12));
            String transcript = entry.getString("transcript");
            String[] lines = transcript.split("\\n", -1);
            JSONArray summary = entry.optJSONArray("summary"), tasks = entry.optJSONArray("tasks");
            JSONArray prefixes = entry.optJSONArray("prefixes");
            if (summary != null && tasks != null) {
                showNotes(summary, tasks);
                if (prefixes != null && !transcript.trim().isEmpty()) {
                    Button edit = ui.outlined(getString(R.string.history_edit));
                    edit.setOnClickListener(v -> chooseLine(id, lines, prefixes));
                    content.addView(edit, ui.gap(-1, -2, 12));
                }
            }
            TextView text = ui.text(transcript, 16, ui.ink);
            text.setTextIsSelectable(true);
            text.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(16));
            text.setLineSpacing(ui.dp(4), 1);
            ui.card(text);
            content.addView(text, ui.gap(-1, -2, 8));
        });
    }

    private void showNotes(JSONArray summary, JSONArray tasks) throws Exception {
        content.addView(ui.text(getString(R.string.history_summary), 18, ui.ink), ui.gap(-1, -2, 12));
        for (int i = 0; i < summary.length(); i++) {
            content.addView(ui.text("• " + summary.getJSONObject(i).getString("text"), 15, ui.ink), ui.gap(-1, -2, 4));
        }
        content.addView(ui.text(getString(R.string.history_tasks), 18, ui.ink), ui.gap(-1, -2, 12));
        if (tasks.length() == 0) {
            content.addView(ui.text(getString(R.string.history_no_tasks), 15, ui.muted), ui.gap(-1, -2, 4));
        }
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject task = tasks.getJSONObject(i);
            content.addView(ui.text(task.getString("text"), 15, ui.ink), ui.gap(-1, -2, 8));
            String unknown = getString(R.string.history_unspecified);
            String who = task.isNull("assignee") ? unknown : task.getString("assignee");
            String due = task.isNull("due") ? unknown : task.getString("due");
            content.addView(ui.text(getString(R.string.history_task_details, who, due), 14, ui.muted));
        }
    }

    private void chooseLine(String id, String[] lines, JSONArray prefixes) {
        ArrayList<Integer> indexes = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].substring(prefixes.optString(i, "").length()).trim().isEmpty()) {
                indexes.add(i);
                labels.add(lines[i].length() > 160 ? lines[i].substring(0, 159) + "…" : lines[i]);
            }
        }
        new AlertDialog.Builder(this).setTitle(R.string.history_choose_line)
                .setItems(labels.toArray(new String[0]), (dialog, position) -> {
                    int index = indexes.get(position);
                    editLine(id, index, lines[index], prefixes.optString(index, ""));
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void editLine(String id, int index, String line, String prefix) {
        EditText field = ui.field(prefix.trim(), false);
        field.setSingleLine(true);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4000)});
        field.setText(line.substring(prefix.length()));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.history_edit).setView(field)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.save, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> saveLine(dialog, field, id, index, line)));
        dialog.show();
    }

    private void saveLine(AlertDialog dialog, EditText field, String id, int index, String line) {
        String text = field.getText().toString().trim();
        if (text.isEmpty()) {
            field.setError(getString(R.string.history_edit_empty));
            return;
        }
        HistoryClient selected = client;
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        dialog.setCancelable(false);
        Ui.enable(cancel, false);
        Ui.enable(save, false);
        new Thread(() -> {
            try {
                selected.request("/api/history/" + id + "/line",
                        new JSONObject().put("line", index).put("expected", line).put("text", text));
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed() && dialog.isShowing()) {
                        dialog.dismiss();
                        detail(id);
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed() && dialog.isShowing()) {
                        dialog.setCancelable(true);
                        Ui.enable(cancel, true);
                        Ui.enable(save, true);
                        field.setError(error.getMessage());
                    }
                });
            }
        }, "screenscribe-edit").start();
    }

    private interface Receiver {
        void receive(String value) throws Exception;
    }

    private void fetch(String path, Receiver receive) {
        HistoryClient selected = client;
        Ui.enable(refresh, false);
        content.removeAllViews();
        status.setText(R.string.loading);
        status.setTextColor(ui.muted);
        new Thread(() -> {
            try {
                String result = selected.request(path, null);
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) {
                        return;
                    }
                    Ui.enable(refresh, true);
                    try {
                        receive.receive(result);
                    } catch (Exception invalid) {
                        status.setText(R.string.history_invalid);
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && !isFinishing()) {
                        Ui.enable(refresh, true);
                        status.setTextColor(ui.error);
                        status.setText(error.getMessage());
                    }
                });
            }
        }, "screenscribe-history").start();
    }
}
