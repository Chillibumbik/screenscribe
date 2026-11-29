package org.screenscribe.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.Locale;

/** The interface language picked in the app; empty means "follow the system". */
final class Language {
    static final String[] CODES = {"", "ru", "en"};
    static final String[] NAMES = {null, "Русский", "English"}; // null: the localized "System default"

    private Language() {}

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static String code(Context context) {
        return preferences(context).getString("language", "");
    }

    static void set(Context context, String code) {
        preferences(context).edit().putString("language", code).commit();
    }

    /** A context whose resources use the picked language. */
    static Context wrap(Context base) {
        String code = code(base);
        if (code.isEmpty()) {
            return base;
        }
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(new Locale(code));
        return base.createConfigurationContext(config);
    }

    /** A string in the picked language, for code that runs outside an Activity. */
    static String text(Context context, int id, Object... args) {
        return wrap(context).getString(id, args);
    }

    /** Every screen extends this, so all of them follow the picked language. */
    abstract static class Screen extends Activity {
        @Override
        protected void attachBaseContext(Context base) {
            super.attachBaseContext(wrap(base));
        }
    }
}
