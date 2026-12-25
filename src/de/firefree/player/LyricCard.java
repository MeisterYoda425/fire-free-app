package de.firefree.player;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

/** One line of a song as a picture to share: the words large, cover, title and artist below, in the colour of the cover. */
final class LyricCard {
    private static final int W = 1080, H = 1350, EDGE = 96, COVER = 168;

    private LyricCard() {}

    static Bitmap draw(String line, String title, String artist, Bitmap cover, int accent) {
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        hsv[2] = Math.min(.62f, Math.max(.4f, hsv[2])); // white text stays readable on every cover colour
        int top = Color.HSVToColor(hsv);
        hsv[2] *= .35f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setShader(new LinearGradient(0, 0, W * .4f, H, top, Color.HSVToColor(hsv), Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, p);

        int w = W - 2 * EDGE, room = H - 3 * EDGE - COVER;
        TextPaint big = text(108, true, 0xFFFFFFFF);
        StaticLayout l = layout(line, big, w);
        while ((l.getHeight() > room || wide(l, w)) && big.getTextSize() > 36) { big.setTextSize(big.getTextSize() - 6); l = layout(line, big, w); }
        c.save();
        c.translate(EDGE, EDGE);
        l.draw(c);
        c.restore();

        float y = H - EDGE - COVER, x = EDGE;
        if (cover != null && !cover.isRecycled()) {
            float s = COVER / (float) Math.min(cover.getWidth(), cover.getHeight());
            Matrix m = new Matrix();
            m.setScale(s, s);
            m.postTranslate(x - (cover.getWidth() * s - COVER) / 2, y - (cover.getHeight() * s - COVER) / 2);
            BitmapShader b = new BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            b.setLocalMatrix(m);
            p.setShader(b);
            c.drawRoundRect(x, y, x + COVER, y + COVER, 24, 24, p);
            x += COVER + 36;
        }
        TextPaint t = text(46, true, 0xFFFFFFFF), a = text(38, false, 0xC8FFFFFF);
        float left = W - EDGE - x;
        c.drawText(TextUtils.ellipsize(title, t, left, TextUtils.TruncateAt.END).toString(), x, y + 76, t);
        c.drawText(TextUtils.ellipsize(artist, a, left, TextUtils.TruncateAt.END).toString(), x, y + 130, a);
        return out;
    }

    /** A long word that had to be broken inside: the text is still too large. */
    private static boolean wide(StaticLayout l, int w) {
        CharSequence s = l.getText();
        for (int i = 1; i < l.getLineCount(); i++) { int at = l.getLineStart(i); if (at > 0 && !Character.isWhitespace(s.charAt(at - 1)) && s.charAt(at - 1) != '-') return true; }
        return false;
    }

    private static StaticLayout layout(String s, TextPaint p, int w) {
        return StaticLayout.Builder.obtain(s, 0, s.length(), p, w).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0, 1.08f).build();
    }

    private static TextPaint text(float size, boolean bold, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        p.setTextSize(size);
        p.setColor(color);
        return p;
    }
}
