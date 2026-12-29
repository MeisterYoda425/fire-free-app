package de.firefree.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/**
 * Center-cropped image with rounded corners drawn as ONE shaded round-rect. Replaces
 * ImageView + setClipToOutline, whose per-card clip mask cost the Fire TV GPU ~8 ms per frame
 * when two rows of posters were on screen. Crossfades from the previous image (e.g. BlurHash preview).
 */
final class RoundImage extends View {
    float radius;
    Jf.Item film; // whose poster this card shows, for the way to its page (PosterFly)

    void setRadius(float r) { if (r != radius) { radius = r; invalidate(); } }
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    final Matrix m = new Matrix();
    Bitmap cur, prev;
    BitmapShader curShader, prevShader;
    float t = 1f;
    boolean trim; // cut baked-in black bars (4:3 video stills in 16:9 cards) with Img.content, like the hero
    android.graphics.Rect cutCur, cutPrev;
    ValueAnimator fade;

    RoundImage(Context c, float radiusPx) {
        super(c);
        radius = radiusPx;
    }

    /** Turns on black-bar cutting, also for a picture that is already set (from the memory cache). */
    void cutBars() {
        trim = true;
        if (cur != null && cur.getWidth() > 64) { cutCur = Img.content(cur); invalidate(); }
    }

    void set(Bitmap b, boolean crossfade) {
        released = false;
        if (b == cur) return;
        if (fade != null) fade.cancel();
        prev = crossfade ? cur : null;
        prevShader = crossfade ? curShader : null;
        cutPrev = crossfade ? cutCur : null;
        cutCur = trim && b != null && b.getWidth() > 64 ? Img.content(b) : null; // > 64: not the tiny BlurHash preview
        cur = b;
        paint.setShader(null); // the paint kept the last shader, and with it the released bitmap (18 MB over all cards)
        curShader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        t = 1f;
        if (prev != null && cur != null) {
            final ValueAnimator f = ValueAnimator.ofFloat(0f, 1f).setDuration(260);
            fade = f;
            f.addUpdateListener(a -> { t = (float) a.getAnimatedValue(); invalidate(); });
            f.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator a) {
                    if (fade != f) return;
                    prev = null; // the faded-out picture and its shader must not stay alive behind the current one
                    prevShader = null;
                    cutPrev = null;
                    invalidate();
                }
            });
            f.start();
        }
        invalidate();
    }

    boolean loading;
    boolean released; // no full picture: not loaded yet or dropped; the tag names the url, Img.reload brings it
    String hash;      // BlurHash of the tagged picture: what a released tile shows (2.5 KB instead of ~140)

    /** Drops the picture (keeps the tag, shows the BlurHash preview). Only url pictures: anything else could not be reloaded. */
    boolean release() {
        if (released || !(getTag() instanceof String) || cur == null && prev == null) return false;
        Bitmap blur = hash == null ? null : Img.BLURS.get(hash);
        set(blur, false);
        released = true;
        return true;
    }

    final Paint empty = new Paint(Paint.ANTI_ALIAS_FLAG);
    { empty.setColor(Ui.TILE); }

    @Override
    protected void onDraw(Canvas c) {
        // no picture (yet, or none at all): a dark tile, so the card stays visible; with a picture nothing extra is drawn
        if (cur == null && prev == null) c.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, empty);
        if (prev != null && t < 1f) draw(c, prev, prevShader, cutPrev, 255);
        if (cur != null) draw(c, cur, curShader, cutCur, (int) (255 * t));
    }

    void draw(Canvas c, Bitmap b, BitmapShader s, android.graphics.Rect cut, int alpha) {
        float w = getWidth(), h = getHeight();
        float bl = cut == null ? 0 : cut.left, bt = cut == null ? 0 : cut.top;
        float bw = cut == null ? b.getWidth() : cut.width(), bh = cut == null ? b.getHeight() : cut.height();
        float scale = Math.max(w / bw, h / bh);
        m.setScale(scale, scale);
        m.postTranslate((w - bw * scale) / 2f - bl * scale, (h - bh * scale) / 2f - bt * scale);
        s.setLocalMatrix(m);
        paint.setShader(s);
        paint.setAlpha(alpha);
        c.drawRoundRect(0, 0, w, h, radius, radius, paint);
    }
}
