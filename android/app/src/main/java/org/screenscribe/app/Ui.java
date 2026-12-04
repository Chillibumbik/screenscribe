package org.screenscribe.app;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One palette and one set of controls for every screen, in light and dark. */
final class Ui {
    final Activity activity;
    final boolean dark;
    final int background;
    final int surface;
    final int ink;
    final int muted;
    final int accent;
    final int onAccent;
    final int tonal;
    final int onTonal;
    final int line;
    final int outline;
    final int error;
    final int[] voices;

    Ui(Activity activity) {
        this.activity = activity;
        dark = (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = dark ? Color.rgb(15, 21, 19) : Color.rgb(244, 246, 243);
        surface = dark ? Color.rgb(24, 32, 29) : Color.WHITE;
        ink = dark ? Color.rgb(227, 235, 231) : Color.rgb(23, 41, 35);
        muted = dark ? Color.rgb(165, 181, 173) : Color.rgb(69, 90, 81);
        accent = dark ? Color.rgb(143, 211, 188) : Color.rgb(32, 86, 74);
        onAccent = dark ? Color.rgb(0, 56, 45) : Color.WHITE;
        tonal = dark ? Color.rgb(35, 51, 45) : Color.rgb(220, 232, 226);
        onTonal = dark ? Color.rgb(205, 232, 221) : Color.rgb(18, 55, 47);
        line = dark ? Color.rgb(44, 58, 53) : Color.rgb(213, 222, 217);
        // Edges of controls need 3:1 against the surface; dividers and cards can stay quieter.
        outline = dark ? Color.rgb(116, 138, 128) : Color.rgb(112, 132, 123);
        error = dark ? Color.rgb(242, 184, 181) : Color.rgb(179, 38, 30);
        voices = dark
                ? new int[]{Color.rgb(143, 211, 188), Color.rgb(230, 184, 106), Color.rgb(155, 184, 240), Color.rgb(240, 155, 196)}
                : new int[]{Color.rgb(32, 86, 74), Color.rgb(122, 75, 15), Color.rgb(43, 79, 138), Color.rgb(138, 43, 90)};
    }

    int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    /** Vertical page that keeps its content clear of the system bars and the keyboard. */
    LinearLayout page() {
        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(background);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(dp(20) + insets.getSystemWindowInsetLeft(), dp(16) + insets.getSystemWindowInsetTop(),
                    dp(20) + insets.getSystemWindowInsetRight(), dp(12) + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        return page;
    }

    TextView text(String value, int sp, int color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setLineSpacing(0, 1.15f);
        return view;
    }

    TextView headline(String value) {
        TextView view = text(value, 26, ink);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading(view);
        return view;
    }

    TextView label(String value) {
        TextView view = text(value, 14, muted);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading(view);
        return view;
    }

    private static void heading(View view) {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            view.setAccessibilityHeading(true);
        }
    }

    /** A tappable surface with the same press ripple as the buttons. */
    void pressable(View view, int fill, int color) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, Color.red(color),
                Color.green(color), Color.blue(color))), shape(fill, 12, 0), null));
        view.setClickable(true);
        view.setFocusable(true);
    }

    GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (stroke != 0) {
            shape.setStroke(dp(1), stroke);
        }
        return shape;
    }

    View card(View content) {
        content.setBackground(shape(surface, 16, line));
        return content;
    }

    Button filled(String label) {
        return button(label, accent, onAccent, 0);
    }

    Button tonal(String label) {
        return button(label, tonal, onTonal, 0);
    }

    Button outlined(String label) {
        return button(label, surface, accent, outline);
    }

    private Button button(String label, int fill, int text, int stroke) {
        Button button = new Button(activity, null, 0, 0);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextColor(text);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(12), dp(10), dp(12), dp(10));
        button.setSingleLine(true);
        button.setEllipsize(android.text.TextUtils.TruncateAt.END);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, Color.red(text),
                Color.green(text), Color.blue(text))), shape(fill, 24, stroke), null));
        return button;
    }

    /** Disabled controls fade instead of vanishing, so the layout does not jump. */
    static void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.4f);
    }

    EditText field(String hint, boolean password) {
        EditText field = new EditText(activity);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setTextSize(16);
        field.setTextColor(ink);
        field.setHintTextColor(muted);
        field.setMinHeight(dp(52));
        field.setPadding(dp(16), dp(12), dp(16), dp(12));
        field.setBackground(shape(surface, 12, outline));
        if (password) {
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            field.setTypeface(Typeface.DEFAULT); // the password type switches the hint to monospace
        }
        return field;
    }

    LinearLayout.LayoutParams gap(int width, int height, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.topMargin = dp(top);
        return params;
    }

    LinearLayout.LayoutParams weight(int left) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.leftMargin = dp(left);
        return params;
    }
}
