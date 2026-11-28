package org.screenscribe.app;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

public final class HistoryActivity extends Activity {
    private LinearLayout content;
    private EditText address;
    private EditText password;
    private TextView status;
    private Button refresh;
    private HistoryClient client;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page = vertical();
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            int pad = (int) (16 * getResources().getDisplayMetrics().density);
            view.setPadding(pad + insets.getSystemWindowInsetLeft(), pad + insets.getSystemWindowInsetTop(),
                    pad + insets.getSystemWindowInsetRight(), pad + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        TextView title = new TextView(this);
        title.setText("Shared history");
        title.setTextSize(26);
        page.addView(title);
        address = new EditText(this);
        address.setHint("Server HTTPS address");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setSingleLine(true);
        page.addView(address);
        password = new EditText(this);
        password.setHint("Password");
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSingleLine(true);
        page.addView(password);
        refresh = button("Connect / Refresh");
        refresh.setOnClickListener(view -> connect());
        page.addView(refresh);
        status = new TextView(this);
        page.addView(status);
        ScrollView scroll = new ScrollView(this);
        content = vertical();
        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
        try {
            client = HistoryClient.load(this);
            address.setText(client.address());
            list();
        } catch (IllegalArgumentException missing) {
            status.setText("Enter your server address and password.");
        }
    }

    private void connect() {
        try {
            if (password.length() > 0 || client == null || !client.address().equals(address.getText().toString().trim())) {
                client = HistoryClient.configure(this, address.getText().toString(), password.getText().toString());
                password.setText("");
            }
            list();
        } catch (IllegalArgumentException error) {
            status.setText(error.getMessage());
        }
    }

    private void list() {
        fetch("/api/history", res -> {
            JSONArray entries = new JSONArray(res);
            content.removeAllViews();
            status.setText(entries.length() == 0 ? "No transcripts yet." : "");
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.getJSONObject(i);
                String id = item.getString("id");
                if (!id.matches("[a-f0-9-]{32,64}")) {
                    continue;
                }
                Button row = button(item.getString("title"));
                row.setOnClickListener(v -> detail(id));
                content.addView(row);
            }
        });
    }

    private void detail(String id) {
        fetch("/api/history/" + id, res -> {
            JSONObject entry = new JSONObject(res);
            content.removeAllViews();
            status.setText(entry.getString("title"));
            Button back = button("All transcripts");
            back.setOnClickListener(v -> list());
            content.addView(back);
            TextView text = new TextView(this);
            text.setText(entry.getString("transcript"));
            text.setTextSize(16);
            text.setTextIsSelectable(true);
            content.addView(text);
        });
    }

    private interface Receiver {
        void receive(String value) throws Exception;
    }

    private void fetch(String path, Receiver receive) {
        HistoryClient selected = client;
        refresh.setEnabled(false);
        content.removeAllViews();
        status.setText("Loading…");
        new Thread(() -> {
            try {
                String result = selected.request(path, null);
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) {
                        return;
                    }
                    refresh.setEnabled(true);
                    try {
                        receive.receive(result);
                    } catch (Exception invalid) {
                        status.setText("The history server sent an invalid response.");
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && !isFinishing()) {
                        refresh.setEnabled(true);
                        status.setText(error.getMessage());
                    }
                });
            }
        }, "screenscribe-history").start();
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        return button;
    }
}
