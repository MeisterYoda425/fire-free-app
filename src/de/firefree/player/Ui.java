package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Colors, dp conversion and small view helpers shared by all screens. */
final class Ui {
    static final int BG = 0xFF000000, CARD = 0xFF1C1C1E, LINE = 0xFF2A2A2C, TEXT = 0xFFFFFFFF, TEXT2 = 0xFFB0B0B0;
    static final int TILE = 0xFF1C1C1E;      // empty picture tile
    static final int BAR = 0xFF141414, BAR_LINE = 0xFF2A2A2A; // pill bars (segments) and their border
    static final int INK3 = 0xFF7C7C86, META = 0xFFD0D0D6;

    static final int REGULAR = 0, MEDIUM = 1, BOLD = 2;

    /** One global size factor: every dp() goes through it, so the whole UI can be made bigger or smaller here. */
    static float SCALE = 1.06f; // PhoneActivity sets 1 before building anything (phone layouts are in plain dp)
    /** Usable layout space in design dp (the TV is 960 x 540 real dp). */
    static final int W = Math.round(960 / SCALE), H = Math.round(540 / SCALE);

    private static float density = 2f;
    private Ui() {}

    static void init(Context c) { density = c.getResources().getDisplayMetrics().density; }
    /** A page that was switched to: everything but its bar at the top (which stays in place) fades in. */
    static void fadeIn(android.view.ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) {
            android.view.View c = g.getChildAt(i);
            if (c instanceof Header || c.getVisibility() != android.view.View.VISIBLE || c.getAlpha() != 1f) continue;
            c.setAlpha(0f);
            c.animate().alpha(1f).setDuration(180).start();
        }
    }

    static int dp(float v) { return Math.round(v * density * SCALE); }

    private static final Typeface SANS = Typeface.create("sans-serif", Typeface.NORMAL),
            MED = Typeface.create("sans-serif-medium", Typeface.NORMAL),
            BLD = Typeface.create("sans-serif", Typeface.BOLD);

    /** Single-style text. Size in dp (ignores the system font scale on purpose: the TV layout is fixed at 960 x 540 dp). */
    static TextView text(Context c, CharSequence s, float sizeDp, int color, int weight) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(sizeDp));
        t.setTextColor(color);
        t.setTypeface(weight == BOLD ? BLD : weight == MEDIUM ? MED : SANS);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.START);
        return t;
    }

    /** Switches child clipping off in the whole tree so scaled focus rings and cards are never cut at container edges. */
    static void noClip(android.view.View v) {
        if (!(v instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup g = (android.view.ViewGroup) v;
        g.setClipChildren(false);
        g.setClipToPadding(false);
        for (int i = 0; i < g.getChildCount(); i++) noClip(g.getChildAt(i));
    }

    /** A fade over a large area; dithered, otherwise its steps show as stripes. */
    static GradientDrawable fade(GradientDrawable.Orientation o, int... colors) {
        GradientDrawable g = new GradientDrawable(o, colors);
        g.setDither(true);
        return g;
    }

    /** Flat rounded rectangle, optional border (borderPx 0 = none). */
    static GradientDrawable box(int fill, float radiusDp, int border, int borderPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (borderPx > 0) g.setStroke(borderPx, border);
        return g;
    }

    static GradientDrawable oval(int fill, int border, int borderPx) {
        GradientDrawable g = box(fill, 0, border, borderPx);
        g.setShape(GradientDrawable.OVAL);
        return g;
    }

    /** "FSK 12" from a Jellyfin rating ("12", "DE-12", "FSK-16"); anything else (e.g. "PG-13") as is; null = none. */
    static String fskLabel(String official) {
        if (official == null) return null;
        String r = official.trim();
        if (r.isEmpty()) return null;
        Matcher m = Pattern.compile("(?i)^(?:de|fsk)?[-: ]*(\\d{1,2})$").matcher(r);
        return m.matches() ? "FSK " + m.group(1) : r;
    }

    /** Outlined label inside running text (the FSK box of the meta line): 1 dp outline all around, radius 3, padding 4/1. */
    static final class BoxSpan extends ReplacementSpan {
        private final float textPx, padX, padY, strokePx, rPx;
        BoxSpan(float textDp, float padXDp, float padYDp) {
            textPx = dp(textDp); padX = dp(padXDp); padY = dp(padYDp); strokePx = Math.max(1, dp(1)); rPx = dp(3);
        }
        @Override public int getSize(Paint p, CharSequence t, int s, int e, Paint.FontMetricsInt fm) {
            float old = p.getTextSize();
            Typeface of = p.getTypeface();
            p.setTextSize(textPx);
            p.setTypeface(MED);
            int w = Math.round(p.measureText(t, s, e) + 2 * padX + 2 * strokePx);
            if (fm != null) { // reserve the box height in the line: else the line clips the box's bottom edge
                Paint.FontMetrics bm = p.getFontMetrics();
                float cy = (bm.ascent + bm.descent) / 2f, h = (bm.descent - bm.ascent) * .82f + 2 * padY + 2 * strokePx;
                p.setTextSize(old);
                p.setTypeface(of);
                p.getFontMetricsInt(fm);
                int up = (int) Math.floor(cy - h / 2f) - 1, down = (int) Math.ceil(cy + h / 2f) + 1;
                fm.ascent = Math.min(fm.ascent, up); fm.top = Math.min(fm.top, up);
                fm.descent = Math.max(fm.descent, down); fm.bottom = Math.max(fm.bottom, down);
            }
            p.setTextSize(old);
            p.setTypeface(of);
            return w;
        }
        @Override public void draw(Canvas c, CharSequence t, int s, int e, float x, int top, int y, int bottom, Paint p) {
            float oldSize = p.getTextSize();
            int oldColor = p.getColor();
            Typeface oldFace = p.getTypeface();
            Paint.Style oldStyle = p.getStyle();
            p.setTextSize(textPx);
            p.setTypeface(MED);
            Paint.FontMetrics fm = p.getFontMetrics();
            float textH = fm.descent - fm.ascent;
            float cy = y + (fm.ascent + fm.descent) / 2f;      // middle of the glyphs, on the real baseline
            float h = textH * .82f + 2 * padY + 2 * strokePx;    // cap height + padding: fits inside the line
            float w = p.measureText(t, s, e) + 2 * padX + 2 * strokePx;
            RectF r = new RectF(x + strokePx / 2f, cy - h / 2f, x + w - strokePx / 2f, cy + h / 2f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(strokePx);
            p.setColor(0xCCFFFFFF);
            c.drawRoundRect(r, rPx, rPx, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);
            c.drawText(t, s, e, x + strokePx + padX, y, p);
            p.setTextSize(oldSize);
            p.setColor(oldColor);
            p.setTypeface(oldFace);
            p.setStyle(oldStyle);
        }
    }

    /** Parts joined with " · "; a part starting with '\u0001' is drawn as an outlined box (FSK). */
    static CharSequence joinMeta(List<String> parts) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) b.append(" · ");
            String p = parts.get(i);
            if (p.startsWith("\u0001")) {
                int a = b.length();
                b.append(p.substring(1));
                b.setSpan(new BoxSpan(12, 4, 1), a, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else b.append(p);
        }
        return b;
    }

    static String stars(double v) { return "★ " + String.format(Locale.GERMANY, "%.1f", v); }

    static String duration(long min) { return min >= 60 ? (min / 60) + " Std. " + (min % 60) + " Min." : min + " Min."; }
}
