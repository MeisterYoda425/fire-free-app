package de.firefree.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small building blocks shared by the music screens (texts, cards, buttons, accent color, progress bar). */
final class MusicUi {
    private MusicUi() {}

    static final int INK2 = 0xFFB0B0B0, INK3 = 0xFF7C7C86, PILL = 0x8C141416, PILL_LINE = 0x14FFFFFF;

    static TextView text(Context c, CharSequence s, float sizeDp, int color, int weight) {
        TextView t = Ui.text(c, s, sizeDp, color, weight);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    static int line() { return Math.max(1, Ui.dp(Dim.HAIR)); }

    /** Server-sized cover (the picture is asked for at the size it is shown at). */
    static Jf.Pic pic(Jf.Item it, int sizeDp) { return Jf.poster(it, Ui.dp(sizeDp)); }

    /** Picture tile of a card. radiusDp is Dim.R_CARD. */
    static RoundImage cover(Context c, Jf.Item it, int sizeDp, float radiusDp) {
        RoundImage r = new RoundImage(c, Ui.dp(radiusDp));
        if (it != null) Img.into(r, pic(it, sizeDp)); // null: the caller sets a picture from elsewhere
        return r;
    }

    /** Square card: focusable picture + two caption lines under it. The focus view is the picture box. */
    static Dpad.Cell card(Context c, Jf.Item it, int sizeDp, float radiusDp, String line1, String line2) {
        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);
        FrameLayout f = new FrameLayout(c);
        f.setClipChildren(false);
        f.addView(cover(c, it, sizeDp, radiusDp), new FrameLayout.LayoutParams(-1, -1));
        if (it != null && it.primaryTag == null && it.albumTag == null && it.name != null) { // no picture will come: initials instead of a blank tile
            TextView ini = text(c, initials(it.name), Dim.T_PAGE, Dim.INK3, Ui.BOLD);
            ini.setGravity(android.view.Gravity.CENTER);
            f.addView(ini, new FrameLayout.LayoutParams(-1, -1));
        }
        Focus.make(f, radiusDp);
        wrap.addView(f, new LinearLayout.LayoutParams(Ui.dp(sizeDp), Ui.dp(sizeDp)));
        if (line1 != null || line2 != null) caption(c, wrap, sizeDp, line1, line2);
        return new Dpad.Cell(wrap, f);
    }

    /** "Daft Punk" -> "DP", "$NOT" -> "N": first letters or digits of up to two words. */
    static String initials(String name) {
        StringBuilder b = new StringBuilder();
        for (String w : name.trim().split("\\s+")) {
            for (int i = 0; i < w.length(); i++) if (Character.isLetterOrDigit(w.charAt(i))) { b.append(Character.toUpperCase(w.charAt(i))); break; }
            if (b.length() == 2) break;
        }
        return b.length() == 0 ? "?" : b.toString();
    }

    static void caption(Context c, LinearLayout wrap, int widthDp, String line1, String line2) {
        TextView t = text(c, line1 == null ? "" : line1, Dim.T_META, Ui.TEXT, Ui.MEDIUM);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(Ui.dp(widthDp), -2);
        tl.topMargin = Ui.dp(Dim.S1);
        wrap.addView(t, tl);
        if (line2 != null && !line2.isEmpty()) {
            TextView s = text(c, line2, Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(Ui.dp(widthDp), -2);
            sl.topMargin = Ui.dp(Dim.NUDGE);
            wrap.addView(s, sl);
        }
    }

    /** Round button with a transport/list icon. white = filled white (the play button). */
    static Ico round(Context c, int kind, int sizeDp, float iconDp, boolean white) {
        Ico v = new Ico(c, kind, iconDp);
        v.setBackground(white ? Ui.oval(0xFFFFFFFF, 0, 0) : Glass.circle());
        v.setColor(white ? 0xFF000000 : 0xFFF0F0F2);
        Focus.make(v, sizeDp / 2f);
        return v;
    }

    /** How a playlist is shuffled, on its button: off like the others, white = shuffled, with a spark = Smart Shuffle. */
    static void shuffleLook(Ico v, int mode) {
        v.setKind(mode == 2 ? Ico.SMART : Ico.SHUFFLE);
        v.setBackground(mode > 0 ? Ui.oval(0xFFFFFFFF, 0, 0) : Glass.circle());
        v.setColor(mode > 0 ? 0xFF000000 : 0xFFF0F0F2);
        v.setContentDescription(mode == 2 ? "Smart Shuffle an" : mode == 1 ? "Zufall an" : "Zufall aus");
    }

    /** Pill with text (and optionally a trailing icon view added by the caller). */
    static TextView pill(Context c, String s, boolean on) {
        TextView t = Ui.text(c, s, Dim.T_META, on ? 0xFF000000 : 0xD9FFFFFF, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(Dim.S2), 0, Ui.dp(Dim.S2), 0);
        t.setBackground(pillBg(on));
        Focus.make(t, Dim.CTRL / 2f);
        return t;
    }

    static android.graphics.drawable.Drawable pillBg(boolean on) {
        return on ? Ui.box(0xFFFFFFFF, Dim.CTRL / 2f, 0, 0) : Glass.panel(Dim.CTRL / 2f);
    }

    static void style(TextView t, boolean on) {
        t.setBackground(pillBg(on));
        t.setTextColor(on ? 0xFF000000 : 0xD9FFFFFF);
    }

    // ---- accent color from a cover thumbnail
    /** Base color of a cover (what the preview calls --c): the saturated, bright pixels' mean, kept dark enough for a background. */
    static int accent(Bitmap b) {
        if (b == null) return 0xFF7A3A6E;
        Bitmap s = Bitmap.createScaledBitmap(b, 16, 16, true);
        float[] hsv = new float[3];
        double r = 0, g = 0, bl = 0, w = 0;
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
            int p = s.getPixel(x, y);
            Color.colorToHSV(p, hsv);
            double k = .05 + hsv[1] * hsv[2] * hsv[2];
            r += Color.red(p) * k; g += Color.green(p) * k; bl += Color.blue(p) * k; w += k;
        }
        if (s != b) s.recycle();
        Color.colorToHSV(Color.rgb((int) (r / w), (int) (g / w), (int) (bl / w)), hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.15f + .08f);
        hsv[2] = Math.max(.45f, Math.min(.85f, hsv[2]));
        return Color.HSVToColor(hsv);
    }

    /** Light version of the accent for fills (the preview's pink bar). */
    static int light(int accent) {
        return Color.rgb(Color.red(accent) + (255 - Color.red(accent)) * 55 / 100, Color.green(accent) + (255 - Color.green(accent)) * 55 / 100,
                Color.blue(accent) + (255 - Color.blue(accent)) * 55 / 100);
    }

    /** Tiny copy of a cover (e.g. 32 x 18) that a view draws scaled up: the soft background, no blur needed. */
    static Bitmap tiny(Bitmap src, int w, int h) {
        return src == null ? null : Bitmap.createScaledBitmap(src, w, h, true);
    }

    // ---- views
    /** Soft color light behind a page (the preview's .amb: two radial gradients of the cover color at 40 % opacity). */
    static final class Amb extends View {
        private final Paint a = new Paint(Paint.ANTI_ALIAS_FLAG), b = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color = 0xFF7A3A6E;
        private boolean built;

        Amb(Context c) { super(c); }

        void set(int c) { if (c != color) { color = c; built = false; invalidate(); } }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { built = false; }

        private void build() {
            int w = getWidth(), h = getHeight();
            if (w == 0) return;
            int c = color & 0xFFFFFF;
            // ellipses are circles drawn with a scaled canvas: unit circle, radius 1
            a.setDither(true); // very faint colours over a whole page: without it their steps show
            b.setDither(true);
            a.setShader(new RadialGradient(0, 0, 1, (31 << 24) | c, c, Shader.TileMode.CLAMP));
            b.setShader(new RadialGradient(0, 0, 1, (16 << 24) | c, c, Shader.TileMode.CLAMP));
            built = true;
        }

        @Override protected void onDraw(Canvas cv) {
            if (!built) build();
            int w = getWidth(), h = getHeight();
            cv.save();
            cv.translate(w * .82f, h * .14f);
            cv.scale(w * .70f * .70f, h * .62f * .70f); // 70 % x 62 % ellipse, transparent at 70 % of it
            cv.drawCircle(0, 0, 1, a);
            cv.restore();
            cv.save();
            cv.translate(w * .08f, h * 1.04f);
            cv.scale(w * .60f * .70f, h * .50f * .70f);
            cv.drawCircle(0, 0, 1, b);
            cv.restore();
        }
    }

    /** Thin rounded progress bar. Not focusable by itself. */
    static final class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;
        private int fill = 0xE6E4A0D6, track = 0x2EFFFFFF;

        Bar(Context c) { super(c); }

        void set(float f) {
            f = Math.max(0f, Math.min(1f, f));
            if (Math.abs(f - frac) < .0004f) return;
            frac = f;
            invalidate();
        }

        void color(int fillColor) { fill = fillColor; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), w = getWidth(), rad = h / 2f;
            p.setColor(track);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, rad, rad, p);
            if (frac <= 0) return;
            p.setColor(fill);
            r.set(0, 0, Math.max(h, w * frac), h);
            c.drawRoundRect(r, rad, rad, p);
        }
    }
}
