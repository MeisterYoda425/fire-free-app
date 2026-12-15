package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Choreographer;
import android.view.View;

/**
 * Synced lyrics (after the launcher's LyricsView): the current line sits near the middle and glides up when the next one starts,
 * the others are smaller (0.78) and fade by distance (1 / .5 / .3 / .18); the top and bottom 22 % fade out by alpha per line
 * (no mask layer). The running word is filled by clip.
 *
 * Smoothness: with a `clock` set the view drives itself on Choreographer frames (vsync) and asks the clock for an interpolated
 * position every frame, so scroll, size and brightness ease per frame (frame-rate independent exponential ease, interrupt-free when
 * lines change fast). No layout pass and no object creation per frame: the StaticLayouts are built once per text and width. The loop
 * stops by itself when nothing moves and the clock is not live (paused); kick() restarts it.
 */
final class LyricsView extends View {
    /** Position source of the frame loop: ms() = song position in ms (interpolated), live() = it is advancing (playing). */
    interface Clock { long ms(); boolean live(); }

    private static final float[] LADDER = {1f, .38f, .22f, .12f}; // the active line stands out clearly
    private static final float SMALL = .78f, FADE = .22f;

    private final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private float gap;
    private Lyrics lyrics;
    private StaticLayout[] lay = new StaticLayout[0];
    private float[] top = new float[0], sc = new float[0], al = new float[0], wide = new float[0];
    private float scroll, target;
    private int cur = -2, laidW;
    private float lit = -1;
    private long lastNs;
    private boolean snap = true, running, looping;
    /** Running word fills smoothly; false: a word lights whole as it starts. */
    boolean smooth = true;
    /** false: word timing is ignored, lines light whole. */
    boolean words = true;
    private Clock clock;

    LyricsView(Context c, float sizeDp) {
        super(c);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setSize(sizeDp);
    }

    void setSize(float dp) {
        paint.setTextSize(Ui.dp(dp));
        gap = Ui.dp(dp * .55f);
        laidW = 0;
        snap = true;
        requestLayout();
        invalidate();
    }

    /** Lets the view follow `c` on its own frame loop (instead of update() calls from a timer). */
    void setClock(Clock c) { clock = c; kick(); }

    /** Something changed (play, pause, seek, new lines, shown again): run the frame loop until it settles. */
    void kick() {
        if (looping || clock == null || !seen()) return;
        looping = true;
        lastNs = 0;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    private final Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
        @Override public void doFrame(long ns) {
            looping = false;
            if (clock == null || !seen()) return;
            float dt = lastNs == 0 ? 16f : Math.max(0f, Math.min(100f, (ns - lastNs) / 1e6f));
            lastNs = ns;
            boolean moved = step(clock.ms() * Lyrics.MS, dt);
            if (moved || clock.live()) { looping = true; Choreographer.getInstance().postFrameCallback(this); }
        }
    };

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); snap = true; kick(); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); Choreographer.getInstance().removeFrameCallback(frame); looping = false; }
    @Override protected void onVisibilityChanged(View v, int vis) { super.onVisibilityChanged(v, vis); if (isShown()) { snap = true; kick(); } }
    @Override protected void onWindowVisibilityChanged(int vis) { super.onWindowVisibilityChanged(vis); if (vis == VISIBLE) { snap = true; kick(); } }

    /** On screen: attached, this view and all parents visible (a hidden pane stops the loop), window not hidden (app in background). */
    private boolean seen() { return isAttachedToWindow() && isShown() && getWindowVisibility() == VISIBLE; }

    void set(Lyrics l) {
        lyrics = l;
        lay = new StaticLayout[0];
        laidW = 0;
        cur = -2;
        lit = -1;
        snap = true;
        build();
        invalidate();
        kick();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) { build(); kick(); }

    private void build() {
        int w = getWidth();
        if (lyrics == null || w <= 0) return;
        laidW = w;
        // the current (full size) line wraps inside the view; a few px spare for glyph overhang of the last letter
        int lw = Math.max(1, w - Ui.dp(6));
        lay = new StaticLayout[lyrics.size()];
        top = new float[lay.length];
        sc = new float[lay.length];
        al = new float[lay.length];
        wide = new float[lay.length];
        float y = 0;
        for (int i = 0; i < lay.length; i++) {
            sc[i] = SMALL;
            // non-breaking spaces would keep a line in one piece: plain spaces (same length, so the word positions stay valid)
            String t = lyrics.text[i].isEmpty() ? " " : lyrics.text[i].replace(' ', ' ').replace(' ', ' ').replace(' ', ' ');
            lay[i] = StaticLayout.Builder.obtain(t, 0, t.length(), paint, lw).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
            float m = 0;
            for (int k = 0; k < lay[i].getLineCount(); k++) m = Math.max(m, lay[i].getLineRight(k));
            wide[i] = m;
            top[i] = y;
            y += lay[i].getHeight() * SMALL + gap;
        }
        snap = true;
    }

    /** A word of the current line is running. */
    boolean sweeping() { return running && smooth && words; }

    /** Same lines, new word timing (arrived later): keeps layout and position. */
    void swap(Lyrics l) {
        if (lyrics == null || l == null || l.size() != lyrics.size()) return;
        lyrics = l;
        lit = -1;
        invalidate();
        kick();
    }

    /** Index of the line shown as current, -1 before the first. */
    int line() { return cur; }

    /** Line under the view coordinate y (a tap), -1 when none. */
    int lineAtY(float y) {
        for (int i = 0; i < lay.length; i++) {
            float t = top[i] - scroll, b = t + lay[i].getHeight() * sc[i];
            if (y >= t - gap / 2 && y < b + gap / 2) return lyrics != null && !lyrics.text[i].isEmpty() ? i : -1;
        }
        return -1;
    }

    /** Start of line i in ms (for a tap that jumps there), -1 when unknown. */
    long lineStartMs(int i) { return lyrics == null || i < 0 || i >= lyrics.size() ? -1 : lyrics.start[i] / Lyrics.MS; }

    /** Without a clock: one step from the owner's timer (kept for callers that drive the view themselves). */
    void update(long ticks) {
        if (clock != null) { kick(); return; }
        long now = android.os.SystemClock.uptimeMillis();
        float dt = lastNs == 0 ? 16f : Math.max(0, Math.min(200, now - lastNs));
        lastNs = now;
        step(ticks, dt);
    }

    /** One frame: eases sizes, brightness and scroll toward the state of `ticks`; true while something still moves. */
    private boolean step(long ticks, float dt) {
        if (lyrics == null || getHeight() == 0) return false;
        if (laidW != getWidth()) build();
        if (lay.length == 0) return false;
        int c = lyrics.lineAt(ticks);
        float l = words ? lyrics.litPos(c, ticks, smooth) : (c >= 0 && c < lay.length ? lyrics.text[c].length() : 0);
        running = words && lyrics.running(c, ticks);
        boolean moved = c != cur || l != lit || snap;
        if (c != cur) lineAt = android.os.SystemClock.uptimeMillis();
        long since = android.os.SystemClock.uptimeMillis() - lineAt;
        if (since < FILL_MS + 100) moved = true; // the fill and the pop keep moving
        cur = c;
        lit = l;
        // about 90 % of the way in 300 ms, the rest settles softly (decelerate); frame-rate independent
        float k = snap ? 1f : 1f - (float) Math.pow(.46f, dt / 40f);
        float y = 0;
        for (int i = 0; i < lay.length; i++) {
            float goal = i == cur ? (since < POP_MS ? 1.045f : 1f) : SMALL;
            float d = goal - sc[i];
            if (Math.abs(d) > .001f) { sc[i] += d * k; moved = true; } else sc[i] = goal;
            int dist = cur < 0 ? i + 1 : Math.abs(i - cur);
            float ag = LADDER[Math.min(dist, 3)];
            float da = ag - al[i];
            if (snap) al[i] = ag;
            else if (Math.abs(da) > .004f) { al[i] += da * k; moved = true; } else al[i] = ag;
            top[i] = y;
            y += lay[i].getHeight() * sc[i] + gap;
        }
        int ref = Math.max(0, Math.min(cur, lay.length - 1));
        target = top[ref] + lay[ref].getHeight() * sc[ref] / 2f - getHeight() * .45f;
        float d = target - scroll;
        if (snap) { scroll = target; snap = false; moved = true; }
        else if (Math.abs(d) > .3f) { scroll += d * k; moved = true; }
        else if (d != 0) { scroll = target; moved = true; }
        if (moved) invalidate();
        return moved;
    }

    // ---- active line: a soft karaoke fill (word timing: at the singing edge; line timing: one quick fill when the line starts)
    private static final long FILL_MS = 700, POP_MS = 220;
    private long lineAt;

    /** Draws layout l dim with everything before character position `pos` bright; the edge fades over about one letter. */
    private void softDraw(Canvas c, StaticLayout l, float pos, float a) {
        paint.setColor(Color.argb((int) (255 * a * .4f), 255, 255, 255));
        l.draw(c);
        if (pos <= 0) return;
        int n = l.getLineCount(), cut = (int) pos, li = 0;
        while (li < n - 1 && l.getLineEnd(li) <= cut) li++;
        paint.setColor(Color.argb((int) (255 * a), 255, 255, 255));
        if (li > 0) {
            c.save();
            c.clipRect(0, 0, l.getWidth(), l.getLineTop(li));
            l.draw(c);
            c.restore();
        }
        int st = l.getLineStart(li), e = l.getLineEnd(li);
        float right;
        if (pos >= e) right = l.getWidth() * 2f; // line done: all bright
        else {
            float x0 = l.getPrimaryHorizontal(Math.max(st, cut)), x1 = l.getPrimaryHorizontal(Math.min(e, cut + 1));
            right = x0 + (x1 - x0) * (pos - cut);
        }
        float fw = (l.getLineBottom(li) - l.getLineTop(li)) * .8f; // fade width
        paint.setShader(new android.graphics.LinearGradient(right - fw, 0, right, 0, 0xFFFFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
        c.save();
        c.clipRect(0, l.getLineTop(li), Math.min(l.getWidth(), right), l.getLineBottom(li));
        l.draw(c);
        c.restore();
        paint.setShader(null);
    }

    @Override
    protected void onDraw(Canvas c) {
        int h = getHeight(), w = getWidth();
        if (lyrics == null) return;
        for (int i = 0; i < lay.length; i++) {
            boolean on = i == cur;
            float s = sc[i];
            if (wide[i] * s > w) s = w / wide[i]; // never wider than the view (no cut at the right edge)
            float lh = lay[i].getHeight() * s;
            float y = top[i] - scroll;
            if (y + lh < 0 || y > h) continue;
            float mid = (y + lh / 2f) / h; // 0..1 down the view
            float edge = Math.min(1f, Math.min(mid / FADE, (1f - mid) / FADE));
            float a = al[i] * Math.max(0f, edge);
            if (a <= .02f || lyrics.text[i].isEmpty()) continue;
            c.save();
            c.translate(0, y);
            if (s != 1f) c.scale(s, s, 0, 0);
            paint.setColor(Color.argb((int) (255 * a), 255, 255, 255));
            if (on) {
                boolean split = words && lyrics.hasWords(i);
                float since = android.os.SystemClock.uptimeMillis() - lineAt;
                int len = lyrics.text[i].length();
                softDraw(c, lay[i], split ? lit : since < FILL_MS ? since / FILL_MS * (len + 1) : len + 1, a);
            } else lay[i].draw(c);
            c.restore();
        }
    }
}
