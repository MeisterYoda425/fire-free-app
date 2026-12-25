package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Draws the loop (LoopLogic) wherever the app listens, thinks or answers: beside a text, inside another view's onDraw, or as a background.
 * Asks for the next frame only while it moves and is really drawn, so a hidden or finished one costs nothing.
 */
final class KiLight extends Drawable {
    interface Level { float get(); }

    private static final int ORANGE = 0xFF6A2B, WHITE = 0xF0F0F2;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG), skin = new Paint();
    private final Path sign = new Path(); // the small one, for the radius `drawn`
    private final Context ctx;
    private LoopLogic l;
    private final Level level;
    private float cx, cy, r, drawn;
    private long last;
    private volatile KiLayer layer; // draws on a thread of its own, hence `synchronized`
    private boolean asked; // for a layer
    private boolean settle, rest, still; // still: animations are switched off, each state is one picture

    KiLight(Context c, int size, Level level) {
        ctx = c;
        l = new LoopLogic(size);
        this.level = level;
        skin.setColor(0xFFFFFFFF);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
    }

    /** A small one in front of the text (or above it); the caller keeps it to tell it what happens. */
    static KiLight beside(TextView t, int dp, int state, boolean above) {
        KiLight k = new KiLight(t.getContext(), LoopLogic.TINY, () -> 0);
        k.setBounds(0, 0, Ui.dp(dp), Ui.dp(dp));
        k.to(t, above);
        k.set(state);
        return k;
    }

    /** Moves on to another text and keeps its shape. */
    void to(TextView t, boolean above) {
        t.setCompoundDrawables(above ? null : this, above ? this : null, null, null);
        t.setCompoundDrawablePadding(Ui.dp(8));
    }

    synchronized void set(int state) {
        settle = false;
        if (l.state == state) return;
        l.set(state);
        freeze();
        invalidateSelf();
    }

    private void freeze() {
        still = Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0;
        if (still) l.still();
    }

    /** The answer is there: one swing, then it lies still as the sign. */
    synchronized void answered() { set(LoopLogic.ANSWER); settle = true; }

    /** Middle and radius in the coordinates of what it is drawn on. */
    synchronized void place(float x, float y, float radius) {
        int b = Math.round(radius * 2.6f);
        setBounds(Math.round(x) - b, Math.round(y) - b, Math.round(x) + b, Math.round(y) + b);
        cx = x;
        cy = y;
        r = radius;
    }

    @Override protected void onBoundsChange(Rect b) { cx = b.exactCenterX(); cy = b.exactCenterY(); r = Math.min(b.width(), b.height()) * .45f; }

    /** Holds still (as soon as the change of state is through) while nothing plays. */
    synchronized void rest(boolean on) { if (rest == on) return; rest = on; last = 0; invalidateSelf(); }

    /** 1 = in full view, 0 = nothing to see. */
    synchronized float shown() { return l.shown(); }

    /** How much of the line of text is written, 0..1. */
    synchronized float written() { return l.written(); }

    /** From now on on a surface in the real pixels of the screen, if that has more than the app; `at`: where in `page`, `dx dy`: that corner in the coordinates of the light. */
    void raise(ViewGroup page, FrameLayout.LayoutParams at, float dx, float dy) {
        asked = true;
        if (layer != null) { layer.setLayoutParams(at); return; }
        float f = KiLayer.factor(ctx);
        if (f > 1.01f) page.addView(layer = new KiLayer(ctx, this, f, dx, dy), at);
        redrawHost();
    }

    boolean raised() { return asked; }

    void lower() {
        KiLayer was = layer;
        layer = null;
        if (was != null && was.getParent() != null) ((ViewGroup) was.getParent()).removeView(was);
        invalidateSelf();
    }

    int state() { return l.state; }
    boolean flying() { return l.state == LoopLogic.FLY; }

    @Override public void invalidateSelf() {
        KiLayer k = layer;
        if (k != null) k.next();
        if (k != null && k.live) return;
        if (Looper.myLooper() == Looper.getMainLooper()) super.invalidateSelf(); // the layer asks for itself, from its own thread
    }

    /** The view it belongs to draws once more, with it or without. */
    void redrawHost() { super.invalidateSelf(); }

    /** Leaves its view and pours itself over `page` into a line of text that it writes (`line`: just below the letters, page coordinates), then it is gone. */
    synchronized void fly(View page, float left, float line, float width) {
        float x = cx, y = cy, radius = r;
        if (l.size == LoopLogic.TINY) { // the small sign flies as sparks too
            l = new LoopLogic(LoopLogic.SMALL);
            l.set(LoopLogic.THINK);
            l.still();
        }
        boolean stays = layer != null && layer.live && layer.getParent() == page;
        if (!stays) { lower(); page.getOverlay().add(this); }
        setBounds(0, 0, page.getWidth(), page.getHeight());
        cx = x;
        cy = y;
        r = radius;
        l.fly((left - x) / r, (line - y) / r, width / r);
        freeze();
        page.postDelayed(() -> { if (stays) lower(); else page.getOverlay().remove(this); }, FLIGHT + 100);
        invalidateSelf();
    }

    /** Milliseconds until nothing of the flight is left. */
    static final int FLIGHT = Math.round(LoopLogic.FLIGHT * 1000);

    @Override public void draw(Canvas c) { if (layer == null || !layer.live && !layer.coming()) paint(c, 1); }

    /** Draws nothing, but the way the light is drawn, so that the GPU has its program ready. */
    void warm(Canvas c) { c.drawVertices(Canvas.VertexMode.TRIANGLES, 6, new float[] {0, 0, 9, 0, 0, 9}, 0, null, 0, new int[6], 0, new short[] {0, 1, 2}, 0, 3, skin); }

    private float loud() { try { return level.get(); } catch (RuntimeException e) { return 0; } } // the voice may end in the main thread meanwhile

    /** `pix`: one pixel of the screen on this canvas. */
    synchronized void paint(Canvas c, float pix) {
        long now = AnimationUtils.currentAnimationTimeMillis();
        if (!still) l.step(last == 0 || now - last > 400 ? .016f : Math.max(0, Math.min(.1f, (now - last) / 1000f)), loud());
        last = now;
        if (settle && l.since > 1.6f) set(LoopLogic.SIGN);
        if (!l.gone() && r > 0) {
            c.save();
            c.translate(cx, cy);
            if (l.size == LoopLogic.TINY) small(c);
            else {
                l.mesh(r, Ui.dp(10) / 10f, pix);
                // one call for all; older ones do not draw it on the GPU
                if (Build.VERSION.SDK_INT >= 29) c.drawVertices(Canvas.VertexMode.TRIANGLES, 2 * l.corners, l.xy, 0, null, 0, l.rgb, 0, l.tri, 0, l.used, skin);
                else {
                    line.setStrokeWidth(Ui.dp(10) * .12f);
                    line.setColor(Math.round(200 * l.shown()) << 24 | ORANGE);
                    c.drawLines(l.lines, line);
                }
            }
            c.restore();
        }
        if (!still && l.moving() && !(rest && l.since > 1.2f)) invalidateSelf();
    }

    /** One line that crosses itself, and the light that runs on it while something happens. */
    private void small(Canvas c) {
        float half = r / .9f;
        if (drawn != half) {
            drawn = half;
            sign.rewind();
            for (int k = 0; k <= 72; k++) {
                float f = LoopLogic.GAP + (1 - 2 * LoopLogic.GAP) * k / 72, x = LoopLogic.signX(f) * half, y = LoopLogic.signY(f) * half;
                if (k == 0) sign.moveTo(x, y); else sign.lineTo(x, y);
            }
            line.setStrokeWidth(2 * LoopLogic.LINE * half);
        }
        line.setColor(Math.round(255 * l.shown()) << 24 | ORANGE);
        c.drawPath(sign, line);
        float f = l.lightAt(), a = l.lightShown() * LoopLogic.under(f);
        if (a <= .01f) return;
        dot.setColor(Math.round(255 * a) << 24 | WHITE);
        c.drawCircle(LoopLogic.signX(f) * half, LoopLogic.signY(f) * half, LoopLogic.LIGHT * (1 + .45f * l.power()) * half, dot); // a louder voice: a larger light; never another shape of the path, each one costs a texture
    }

    @Override public void setAlpha(int a) {}
    @Override public void setColorFilter(ColorFilter f) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
