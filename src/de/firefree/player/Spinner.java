package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.TextView;

/**
 * Loading animation in the look of the home banner's page dots (HomeView.Dots): four dots, white at 30 %, and the active one a
 * white bar that glides from dot to dot, like the banner switching on its own. A Drawable, so it works as a View background
 * (player veil) and above a "Lädt …" text. Runs only while visible; with system animations off it stands still.
 */
final class Spinner extends Drawable implements Animatable, Runnable {
    private static final int N = 4;
    private static final float STEP_MS = 420f; // time per dot
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dot, bar, gap;
    private final boolean still;
    private boolean running = true; // all in step: the dots go on without a jump from one page to the next

    /** scale 1 = the banner dots' size (Dim.DOT / DOT_BAR / DOT_GAP). */
    Spinner(Context c, float scale) {
        dot = Ui.dp(Dim.DOT) * scale; bar = Ui.dp(Dim.DOT_BAR) * scale; gap = Ui.dp(Dim.DOT_GAP) * scale;
        float s = 1f;
        try { s = android.provider.Settings.Global.getFloat(c.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f); } catch (Exception ignored) {}
        still = s == 0f;
    }

    @Override public int getIntrinsicWidth() { return Math.round((N - 1) * (dot + gap) + bar); }
    @Override public int getIntrinsicHeight() { return Math.round(dot); }

    @Override public void draw(Canvas c) {
        float pos = still ? 0f : (SystemClock.uptimeMillis() % (long) (N * STEP_MS)) / STEP_MS % N;
        int a = (int) pos;
        float f = pos - a;
        f = f * f * (3 - 2 * f); // ease in-out: rests on a dot, then glides
        float x = getBounds().exactCenterX() - getIntrinsicWidth() / 2f, y = getBounds().exactCenterY();
        for (int i = 0; i < N; i++) {
            // weight 1 = the bar sits here; it moves from dot a to a+1 (the last wraps to the first)
            float w = i == a ? 1 - f : i == (a + 1) % N ? f : 0;
            float width = dot + (bar - dot) * w;
            p.setColor(((int) (0x4D + (0xFF - 0x4D) * w) << 24) | 0xFFFFFF);
            r.set(x, y - dot / 2, x + width, y + dot / 2);
            c.drawRoundRect(r, dot / 2, dot / 2, p);
            x += width + gap;
        }
        if (running && !still) invalidateSelf();
    }

    // Each drawn frame asks for the next one: it only runs while something actually draws it (visible, attached), and no
    // scheduled frame can get lost when the callback is not set yet (that left the dots standing still).
    @Override public void start() { running = true; invalidateSelf(); }
    @Override public void stop() { running = false; }
    @Override public boolean isRunning() { return running; }
    @Override public void run() { invalidateSelf(); }

    @Override public void setAlpha(int a) { p.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter cf) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    static Drawable onBlack(Context c) { return new android.graphics.drawable.LayerDrawable(new Drawable[] {new android.graphics.drawable.ColorDrawable(0xFF000000), new Spinner(c, 2f)}); }

    /** Replaces the text "Lädt …" (the pages' empty-state message) with the dots; any other text shows as before. */
    static void onLoadingText(TextView t) {
        Spinner s = new Spinner(t.getContext(), 1.3f);
        t.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence q, int a, int b, int c) {}
            public void onTextChanged(CharSequence q, int a, int b, int c) {}
            public void afterTextChanged(Editable e) { apply(t, s); }
        });
        apply(t, s);
    }

    private static void apply(TextView t, Spinner s) {
        String s0 = t.getText().toString();
        boolean on = s0.startsWith("Lädt") || s0.equals("Lade …");
        t.setTextColor(t.getTextColors().withAlpha(on ? 0 : 255)); // the dots say "loading"; the words stay for screen readers
        if (on == (t.getCompoundDrawables()[1] == s)) return;
        t.setCompoundDrawablesWithIntrinsicBounds(null, on ? s : null, null, null);
        if (on) s.start(); else s.stop();
    }
}
