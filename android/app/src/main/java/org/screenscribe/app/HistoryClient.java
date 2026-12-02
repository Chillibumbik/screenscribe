package org.screenscribe.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.util.Base64;

import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

final class HistoryClient {
    private final Context context;
    private final URI base;
    private final String password;

    private HistoryClient(Context context, URI base, String password) {
        this.context = context;
        this.base = base;
        this.password = password;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("shared_history", Context.MODE_PRIVATE);
    }

    static boolean configured(Context context) {
        try {
            load(context);
            return true;
        } catch (IllegalArgumentException missing) {
            return false;
        }
    }

    static HistoryClient load(Context context) {
        SharedPreferences prefs = preferences(context);
        return parse(context, prefs.getString("url", ""), prefs.getString("password", ""));
    }

    static HistoryClient configure(Context context, String url, String password) {
        HistoryClient client = parse(context, url, password);
        preferences(context).edit().putString("url", client.address()).putString("password", password).apply();
        return client;
    }

    private static HistoryClient parse(Context context, String url, String password) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(Language.text(context, R.string.error_server_address));
        }
        boolean debug = (context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        boolean localTest = debug && "http".equals(uri.getScheme())
                && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()));
        String path = uri.getPath();
        if ((!localTest && !"https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(path.isEmpty() || "/".equals(path))) {
            throw new IllegalArgumentException(Language.text(context, R.string.error_server_address));
        }
        if (password.length() < 16) {
            throw new IllegalArgumentException(Language.text(context, R.string.error_password_short));
        }
        return new HistoryClient(context.getApplicationContext(), uri, password);
    }

    String address() {
        return base.toString();
    }

    String request(String path, JSONObject payload) throws IOException {
        try {
            return send(path, payload);
        } catch (java.net.UnknownHostException | java.net.ConnectException | java.net.SocketTimeoutException offline) {
            // The raw messages ("Unable to resolve host ...") mean nothing to the user.
            throw new IOException(Language.text(context, R.string.error_offline), offline);
        }
    }

    private String send(String path, JSONObject payload) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) base.resolve(path).toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(15000);
            String user = "screenscribe:" + password;
            connection.setRequestProperty("Authorization", "Basic "
                    + Base64.encodeToString(user.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            if (payload != null) {
                byte[] data = payload.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("PUT");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setRequestProperty("X-Screenscribe", "1");
                connection.setFixedLengthStreamingMode(data.length);
                try (var output = connection.getOutputStream()) {
                    output.write(data);
                }
            }
            int status = connection.getResponseCode();
            if (status == 401) {
                throw new IOException(Language.text(context, R.string.error_password_rejected));
            }
            if (status == 204) {
                return "";
            }
            if (status == 409) {
                throw new IOException(Language.text(context, R.string.history_edit_conflict));
            }
            if (status != 200) {
                throw new IOException(Language.text(context, R.string.error_http, status));
            }
            try (var stream = connection.getInputStream();
                 var output = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (output.size() + count > 16 * 1024 * 1024) {
                        throw new IOException(Language.text(context, R.string.error_too_large));
                    }
                    output.write(buffer, 0, count);
                }
                return new String(output.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }
}
