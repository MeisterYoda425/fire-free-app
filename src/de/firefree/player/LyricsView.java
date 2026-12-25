package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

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

    private static final float[] LADDER = {1f, .5f, .34f, .26f}; // the active line stands out clearly
    private static final float[] LADDER_TV = {1f, .4f, .4f, .4f}; // like the PC app, a bit dimmer for the contrast of an LCD
    private static final float FADE = .22f;
    private static final long IDLE_MS = 3000; // free scrolling / line cursor hands back to the song after this
    private float small = .78f, unsung = .58f;
    private float[] ladder = LADDER;
    private boolean tv;
    /** Called with the song position (ms, lyric time) of a tapped / confirmed line. */
    interface Seek { void to(long ms); }
    Seek onSeek;
    /** A line held for half a second (its index). */
    java.util.function.IntConsumer onHold;
    private boolean held;
    private final Runnable hold = this::holdLine;

    private void holdLine() {
        int i = lineAtY(downY);
        if (!touching || dragging || i < 0 || onHold == null) return;
        held = true;
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        onHold.accept(i);
    }
    private float vel, downX, downY, lastY;
    private boolean touching, dragging;
    private long browseAt;
    private int sel = -1;
    private VelocityTracker vt;
    private final int slop;
    private final android.graphics.RectF pill = new android.graphics.RectF();
    private final android.graphics.Paint pillBg = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    private final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private float gap, baseSize;
    private Lyrics lyrics;
    private StaticLayout[] lay = new StaticLayout[0];
    private float[] top = new float[0], sc = new float[0], al = new float[0], wide = new float[0];
    private float scroll, target;
    // springs (per line scale, scroll), goals that a stagger can hold back, per-line start of the move
    private float[] scv = new float[0], goalS = new float[0], goalA = new float[0];
    private long[] pend = new long[0];
    private final float[] sv = new float[1];
    private float pop = 1.045f; // the active line grows a little beyond full size (TV: less)
    private boolean reduce; // system animations off: static highlighting only
    private long nowTicks;
    private int sungR = 255, sungG = 255, sungB = 255;
    private boolean gapOn;
    private final long[] gapT = new long[2];
    private final android.graphics.Paint dotPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private Object fx; // LineFx on Android 12+ (blur of the lines far from the active one)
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
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setSize(sizeDp);
    }

    /** TV look, the same as in the PC app: bold, the sung part pure white, the rest dim; no shadow and no blur, so every frame is cheap. */
    void setTv(boolean on) {
        tv = on;
        small = on ? .95f : .78f; // TV: hardly any jump between the lines and the sung one
        unsung = on ? .4f : .58f;
        ladder = on ? LADDER_TV : LADDER;
        paint.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pop = on ? 1f : 1.045f;
        laidW = 0;
        snap = true;
        requestLayout();
        invalidate();
    }

    /** Colour of the sung part (e.g. the cover's light accent, mixed half into white for contrast); 0 = plain white. */
    void setAccent(int argb) {
        sungR = argb == 0 ? 255 : (255 + Color.red(argb)) / 2;
        sungG = argb == 0 ? 255 : (255 + Color.green(argb)) / 2;
        sungB = argb == 0 ? 255 : (255 + Color.blue(argb)) / 2;
        invalidate();
    }

    private void readMotion() {
        reduce = android.provider.Settings.Global.getFloat(getContext().getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    private boolean browsing(long now) { return touching || (browseAt != 0 && now - browseAt < IDLE_MS); }

    /** True while the user scrolls or moves the line cursor (the owner uses it for BACK). */
    boolean browsing() { return browsing(android.os.SystemClock.uptimeMillis()); }

    /** Back to following the song. */
    void follow() { browseAt = 0; sel = -1; vel = 0; kick(); }

    private void touch() { browseAt = android.os.SystemClock.uptimeMillis(); kick(); }

    /** D-pad: UP/DOWN moves a line cursor (auto-follow pauses), OK seeks to it, BACK returns to following. True when consumed. */
    boolean key(int code) {
        if (lyrics == null || lay.length == 0) return false;
        boolean up = code == KeyEvent.KEYCODE_DPAD_UP, down = code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (up || down) {
            int i = sel >= 0 ? sel : Math.max(0, cur), d = up ? -1 : 1;
            do i += d; while (i >= 0 && i < lay.length && lyrics.text[i].isEmpty());
            if (i < 0 || i >= lay.length) return true;
            sel = i;
            touch();
            return true;
        }
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && sel >= 0) {
            long ms = lineStartMs(sel);
            follow();
            if (onSeek != null && ms >= 0) onSeek.to(ms);
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK && browsing()) { follow(); return true; }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touching = true; dragging = false; held = false; vel = 0; sel = -1;
                removeCallbacks(hold);
                postDelayed(hold, 500);
                downX = e.getX(); downY = lastY = e.getY();
                vt = VelocityTracker.obtain();
                vt.addMovement(e);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                kick();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (vt != null) vt.addMovement(e);
                if (!dragging && Math.abs(e.getY() - downY) > slop) dragging = true;
                if (dragging) { scroll += lastY - e.getY(); clampScroll(); touch(); invalidate(); }
                lastY = e.getY();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                touching = false;
                removeCallbacks(hold);
                browseAt = android.os.SystemClock.uptimeMillis();
                if (vt != null) {
                    vt.addMovement(e);
                    vt.computeCurrentVelocity(1);
                    vel = dragging ? -vt.getYVelocity() : 0;
                    vt.recycle();
                    vt = null;
                }
                if (e.getActionMasked() == MotionEvent.ACTION_UP && !dragging && !held && Math.abs(e.getX() - downX) < slop) {
                    if (pill.contains(e.getX(), e.getY()) && pill.width() > 0) follow();
                    else {
                        int i = lineAtY(e.getY());
                        if (i >= 0 && i != cur && onSeek != null) {
                            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                            follow();
                            onSeek.to(lineStartMs(i));
                        } else if (i < 0 && !browsing(browseAt)) follow();
                    }
                }
                kick();
                return true;
        }
        return super.onTouchEvent(e);
    }

    /** True when the line cursor is on the first line with text (or not active): UP leaves the lyrics. */
    /** The text is scrolled to its very start (a swipe down may close the page). */
    boolean scrolledTop() { return scroll <= Ui.dp(8); }

    boolean atTop() {
        if (sel < 0 || lyrics == null) return true;
        for (int i = 0; i < sel; i++) if (!lyrics.text[i].isEmpty()) return false;
        return true;
    }

    private void clampScroll() {
        if (lay.length == 0) return;
        int n = lay.length - 1;
        float lo = top[0] + hgt(0) / 2f - getHeight() * .45f, hi = top[n] + hgt(n) / 2f - getHeight() * .45f;
        scroll = Math.max(lo, Math.min(hi, scroll));
    }

    void setSize(float dp) {
        paint.setTextSize(baseSize = Ui.dp(dp));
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

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); readMotion(); snap = true; kick(); }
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
        gapOn = false;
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
        int lw = Math.max(1, (int) ((w - Ui.dp(6)) / pop)); // room for the active line's growth, so it does not wrap differently
        lay = new StaticLayout[lyrics.size()];
        top = new float[lay.length];
        sc = new float[lay.length];
        al = new float[lay.length];
        wide = new float[lay.length];
        scv = new float[lay.length];
        goalS = new float[lay.length];
        goalA = new float[lay.length];
        pend = new long[lay.length];
        fx = null;
        float y = 0;
        for (int i = 0; i < lay.length; i++) {
            sc[i] = goalS[i] = small;
            // non-breaking spaces would keep a line in one piece: plain spaces (same length, so the word positions stay valid)
            String t = lyrics.text[i].isEmpty() ? " " : lyrics.text[i].replace(' ', ' ').replace(' ', ' ').replace(' ', ' ');
            lay[i] = StaticLayout.Builder.obtain(t, 0, t.length(), paint, lw).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
            float m = 0;
            for (int k = 0; k < lay[i].getLineCount(); k++) m = Math.max(m, lay[i].getLineRight(k));
            wide[i] = m;
            top[i] = y;
            y += lay[i].getHeight() * small + gap;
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
        gapOn = cur >= -1 && LyricsAnim.gap(l, cur, gapT);
        invalidate();
        kick();
    }

    /** The line under the TV's cursor, -1 = none. */
    int selected() { return sel; }

    /** Index of the line shown as current, -1 before the first. */
    int line() { return cur; }

    /** Line under the view coordinate y (a tap), -1 when none. */
    int lineAtY(float y) {
        for (int i = 0; i < lay.length; i++) {
            float t = top[i] - scroll, b = t + hgt(i);
            if (y >= t - gap / 2 && y < b + gap / 2) return lyrics != null && !lyrics.text[i].isEmpty() ? i : -1;
        }
        return -1;
    }

    String lineText(int i) { return lyrics == null || i < 0 || i >= lyrics.size() ? "" : lyrics.text[i].trim(); }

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

    private static final float W_S = .02f, Z_S = .62f, W_SC = .013f, Z_SC = .82f; // spring: scale of a line, scroll (omega per ms, damping ratio)
    private static final long STAGGER_MS = 28;
    private static final float TV_S = .011f; // TV: critically damped, no bounce
    private static final long TV_LEAD = 150 * Lyrics.MS; // TV: the line changes a touch early, like on the PC

    /** Room a line takes. On the TV it is fixed, so a growing line never pushes the ones below it around. */
    private float hgt(int i) { return lay[i].getHeight() * (tv ? 1f : sc[i]); }


    /** One frame: springs sizes and scroll toward the state of `ticks`, eases brightness; true while something still moves. */
    private boolean step(long ticks, float dt) {
        if (lyrics == null || getHeight() == 0) return false;
        if (laidW != getWidth()) build();
        if (lay.length == 0) return false;
        nowTicks = ticks;
        int c = lyrics.lineAt(tv ? ticks + TV_LEAD : ticks);
        float l = words ? lyrics.litPos(c, ticks, smooth && !reduce) : (c >= 0 && c < lay.length ? lyrics.text[c].length() : 0);
        running = words && lyrics.running(c, ticks);
        long now = android.os.SystemClock.uptimeMillis();
        boolean br = browsing(now);
        if (!br && sel >= 0) sel = -1;
        boolean moved = c != cur || l != lit || snap || br;
        if (c != cur) {
            lineAt = now;
            gapOn = LyricsAnim.gap(lyrics, c, gapT);
            for (int i = 0; i < lay.length; i++) pend[i] = reduce || snap || tv ? 0 : now + LyricsAnim.stagger(c < 0 ? i + 1 : Math.abs(i - c), STAGGER_MS, 5);
        }
        long since = now - lineAt;
        if (since < FILL_MS + 100) moved = true; // the fill keeps moving
        if (gapOn && ticks >= gapT[0] && ticks < gapT[1] && clock != null && clock.live()) moved = true; // the dots breathe
        cur = c;
        lit = l;
        boolean still = snap || reduce;
        float k = still ? 1f : 1f - (float) Math.pow(tv ? .68f : .46f, dt / 40f); // brightness: about 90 % in 300 ms, on the TV with the glide
        float y = 0;
        for (int i = 0; i < lay.length; i++) {
            if (still || br || now >= pend[i]) {
                goalS[i] = i == cur ? pop : i == sel ? 1f : small;
                int dist = cur < 0 ? i + 1 : Math.abs(i - cur);
                goalA[i] = br ? (i == cur || i == sel ? 1f : .6f) : ladder[Math.min(dist, 3)];
            } else moved = true; // this line still waits for its turn
            if (still) { sc[i] = goalS[i]; scv[i] = 0; al[i] = goalA[i]; }
            else {
                float ns = LyricsAnim.spring(sc[i], goalS[i], scv, i, dt, tv ? TV_S : W_S, tv ? 1f : Z_S);
                if (Math.abs(ns - goalS[i]) < .0006f && Math.abs(scv[i]) < .00002f) { ns = goalS[i]; scv[i] = 0; } else moved = true;
                sc[i] = ns;
                float da = goalA[i] - al[i];
                if (Math.abs(da) > .004f) { al[i] += da * k; moved = true; } else al[i] = goalA[i];
            }
            top[i] = y;
            y += hgt(i) + gap;
        }
        int ref = Math.max(0, Math.min(cur, lay.length - 1));
        target = top[ref] + hgt(ref) / 2f - getHeight() * (tv ? .4f : .45f);
        float d = target - scroll;
        if (br) {
            sv[0] = 0;
            if (!touching) {
                if (sel >= 0) scroll += (top[sel] + hgt(sel) / 2f - getHeight() * (tv ? .4f : .45f) - scroll) * (still ? 1f : 1f - (float) Math.pow(.46f, dt / 40f));
                else if (Math.abs(vel) > .02f) { scroll += vel * dt; vel *= (float) Math.pow(.994f, dt); } else vel = 0;
            }
            clampScroll();
            snap = false;
        } else if (still) { scroll = target; sv[0] = 0; if (snap || d != 0) moved = true; snap = false; }
        else {
            float ns = tv ? LyricsAnim.glide(scroll, target, dt, .006f, Ui.dp(1) * .035f) : LyricsAnim.spring(scroll, target, sv, 0, dt, W_SC, Z_SC); // TV: the glide of the PC app; //
            if (Math.abs(ns - target) < .3f && Math.abs(sv[0]) < .0004f) { if (d != 0) moved = true; scroll = target; sv[0] = 0; }
            else { scroll = ns; moved = true; }
        }
        if (moved) invalidate();
        return moved;
    }

    // ---- active line: a soft karaoke fill (word timing: at the singing edge; line timing: one quick fill when the line starts)
    private static final long FILL_MS = 700;
    private long lineAt;

    private static int rgba(int r, int g, int b, float a) { return Color.argb((int) (255 * Math.max(0f, Math.min(1f, a))), r, g, b); }

    // The fill is computed in reading direction: for a right-to-left line (Arabic) x counts from the right edge, clip() and fadeAt() mirror it back.
    /** Arabic and Latin words in one line run in two directions: no word sweep there, the line fills as a whole. */
    private boolean mixed(int i) {
        if (mixText != lyrics.text[i]) { mixText = lyrics.text[i]; mix = new java.text.Bidi(mixText, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).isMixed(); }
        return mix;
    }

    private String mixText; // line `mix` was worked out for (once per line, not per frame)
    private boolean mix;

    private static boolean rtl(StaticLayout l) { return l.getParagraphDirection(0) == android.text.Layout.DIR_RIGHT_TO_LEFT; }

    private static float hor(StaticLayout l, int off) { float x = l.getPrimaryHorizontal(off); return rtl(l) ? l.getWidth() - x : x; }

    /** x of char offset `off` in row li (the row's end when the offset lies beyond it). */
    private static float edge(StaticLayout l, int off, int li) {
        return off < l.getLineEnd(li) ? hor(l, Math.max(0, off)) : rtl(l) ? l.getWidth() - l.getLineLeft(li) : l.getLineRight(li);
    }

    private static void clip(Canvas c, StaticLayout l, float from, float top, float to, float bottom) {
        if (rtl(l)) c.clipRect(l.getWidth() - to, top, l.getWidth() - from, bottom); else c.clipRect(from, top, to, bottom);
    }

    /** Fade-out shader (sung colour to transparent), rebuilt only when the width or the colour changes; moved with a matrix. */
    private void fadeAt(StaticLayout l, float fw, float right) {
        int col = 0xFFFFFFFF;
        if (fadeShader == null || fadeW != fw || fadeCol != col) {
            fadeShader = new android.graphics.LinearGradient(0, 0, fw, 0, col, col & 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP);
            fadeW = fw;
            fadeCol = col;
        }
        fadeMat.setTranslate(right - fw, 0);
        if (rtl(l)) { fadeMat.postScale(-1, 1); fadeMat.postTranslate(l.getWidth(), 0); }
        fadeShader.setLocalMatrix(fadeMat);
    }

    /** Dark soft shadow under all lyric text (separates it from bright covers), always on. */
    private void shade() { if (!tv) paint.setShadowLayer(Ui.dp(7), 0, Ui.dp(1), 0x8C000000); }

    /** Draws layout l dim with everything before character position `pos` bright; the edge fades over about one letter (line timing, no per-word lift). */
    private void softDraw(Canvas c, StaticLayout l, float pos, float a) {
        paint.setColor(rgba(255, 255, 255, a * unsung));
        shade();
        l.draw(c);
        if (pos <= 0) { paint.clearShadowLayer(); return; }
        int n = l.getLineCount(), cut = (int) pos, li = 0;
        while (li < n - 1 && l.getLineEnd(li) <= cut) li++;
        paint.setColor(rgba(255, 255, 255, a));
        shade();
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
            float x0 = hor(l, Math.max(st, cut)), x1 = edge(l, Math.min(e, cut + 1), li);
            right = x0 + (x1 - x0) * (pos - cut);
        }
        float fw = (l.getLineBottom(li) - l.getLineTop(li)) * .8f; // fade width
        fadeAt(l, fw, right);
        paint.setShader(fadeShader);
        paint.clearShadowLayer(); // see drawWords
        paint.setAlpha((int) (255 * a));
        c.save();
        clip(c, l, 0, l.getLineTop(li), Math.min(l.getWidth(), right), l.getLineBottom(li));
        l.draw(c);
        c.restore();
        paint.setShader(null);
        paint.clearShadowLayer();
    }

    /**
     * Active line with word stamps: finished words as one block lifted by L (soft glow), the running word on its own (lifts with an
     * ease while it is sung, so a long word rises slowly; held words > 1 s also breathe their glow), unsung rest dim and low.
     */
    private void drawWords(Canvas c, StaticLayout l, int line, float pos, float a) {
        int len = l.getText().length(), W = l.getWidth();
        long[] s = lyrics.ws[line], e = lyrics.we[line];
        int[] cs = lyrics.cs[line], ce = lyrics.ce[line];
        int k = -1;
        while (k + 1 < s.length && s[k + 1] <= nowTicks) k++;
        boolean run = false;
        float frac = 0;
        if (k >= 0 && smooth && !reduce && nowTicks < e[k] && e[k] > s[k] && ce[k] <= len && cs[k] < ce[k]
                && l.getLineForOffset(cs[k]) == l.getLineForOffset(ce[k] - 1)) {
            run = true;
            frac = LyricsAnim.clamp01((nowTicks - s[k]) / (float) (e[k] - s[k]));
        }
        boolean longW = run && (e[k] - s[k]) >= LyricsAnim.LONG_WORD_MS * Lyrics.MS;
        int bnd = run ? cs[k] : Math.min(len, (int) Math.ceil(pos));
        boolean done = !run && bnd >= len;
        int li = l.getLineForOffset(Math.min(bnd, len));
        float pad = Ui.dp(10), lift = reduce || tv ? 0f : baseSize * .07f;
        float rt = l.getLineTop(li), rb = l.getLineBottom(li);
        float xs = done ? W + pad : edge(l, bnd, li);
        float xe = run ? edge(l, ce[k], li) : xs;
        // 1. unsung rest, dim (the running word has its own dim base)
        if (!done) {
            paint.setColor(rgba(255, 255, 255, a * unsung));
            shade();
            c.save();
            clip(c, l, xe, rt, W + pad, rb);
            l.draw(c);
            c.restore();
            if (li < l.getLineCount() - 1) {
                c.save();
                c.clipRect(-pad, rb, W + pad, l.getHeight() + pad);
                l.draw(c);
                c.restore();
            }
        }
        // 2. finished words: one block, lifted, soft glow
        paint.setColor(rgba(255, 255, 255, a));
        shade();
        c.save();
        c.translate(0, -lift);
        if (li > 0) {
            c.save();
            c.clipRect(-pad, -pad, W + pad, rt);
            l.draw(c);
            c.restore();
        }
        if (xs > 0) {
            c.save();
            clip(c, l, -pad, rt, xs, rb);
            l.draw(c);
            c.restore();
        }
        c.restore();
        // 3. the running word: dim base, bright fill with a soft edge, rising
        if (run) {
            float lf = LyricsAnim.lift(frac) * lift * (longW ? 1.5f : 1f);
            shade();
            paint.setColor(rgba(255, 255, 255, a * unsung));
            c.save();
            c.translate(0, -lf);
            clip(c, l, xs, rt, xe, rb);
            l.draw(c);
            c.restore();
            int cut = Math.max(cs[k], Math.min(ce[k] - 1, (int) pos));
            float x0 = hor(l, cut), x1 = edge(l, Math.min(ce[k], cut + 1), li);
            float right = Math.max(xs, Math.min(xe, x0 + (x1 - x0) * Math.max(0f, pos - cut)));
            float fw = (rb - rt) * .8f;
            fadeAt(l, fw, right);
            paint.setShader(fadeShader);
            paint.setAlpha((int) (255 * a));
            paint.clearShadowLayer(); // a shadow takes the colour of the shader: it would flash white around the word
            c.save();
            c.translate(0, -lf);
            clip(c, l, xs, rt, right, rb);
            l.draw(c);
            c.restore();
            paint.setShader(null);
        }
        paint.clearShadowLayer();
    }

    private android.graphics.LinearGradient fadeShader;
    private float fadeW;
    private int fadeCol;
    private final android.graphics.Matrix fadeMat = new android.graphics.Matrix();

    /** Blur of the lines far from the active one (Android 12+): each line is recorded once as a RenderNode, the blur is a shared effect per step. */
    @android.annotation.TargetApi(31)
    private static final class LineFx {
        final android.graphics.RenderNode[] node;
        final int[] lvl;
        final android.graphics.RenderEffect[] eff = new android.graphics.RenderEffect[4];
        final int pad;

        LineFx(int n, float unit) {
            node = new android.graphics.RenderNode[n];
            lvl = new int[n];
            pad = Math.max((int) Math.ceil(unit * 9), Ui.dp(10));
            for (int k = 1; k < 4; k++) eff[k] = android.graphics.RenderEffect.createBlurEffect(unit * k, unit * k, android.graphics.Shader.TileMode.DECAL);
        }

        /** Draws line i (white, recorded on first use) blurred by `level`, faded by `alpha`; false when the canvas is not hardware accelerated. */
        boolean draw(Canvas c, int i, StaticLayout l, TextPaint p, float alpha, int level) {
            if (!c.isHardwareAccelerated()) return false;
            android.graphics.RenderNode n = node[i];
            if (n == null) {
                n = new android.graphics.RenderNode("lyr");
                n.setPosition(0, 0, l.getWidth() + 2 * pad, l.getHeight() + 2 * pad);
                Canvas rc = n.beginRecording();
                rc.translate(pad, pad);
                p.setColor(0xFFFFFFFF);
                p.setShadowLayer(Ui.dp(7), 0, Ui.dp(1), 0x8C000000);
                l.draw(rc);
                p.clearShadowLayer();
                n.endRecording();
                node[i] = n;
            }
            if (lvl[i] != level) { n.setRenderEffect(eff[level]); lvl[i] = level; }
            n.setAlpha(alpha);
            c.translate(-pad, -pad);
            c.drawRenderNode(n);
            return true;
        }
    }

    /** The light in the corner while these lines are being translated. */
    KiLight light() {
        KiLight k = new KiLight(getContext(), LoopLogic.TINY, () -> 0);
        k.set(LoopLogic.THINK);
        getOverlay().clear();
        post(() -> { // the page of the lyrics may just be opening: it has no width yet
            int s = Ui.dp(30), x = getWidth() - s - Ui.dp(20), y = Ui.dp(12);
            k.setBounds(x, y, x + s, y + s);
            getOverlay().add(k);
        });
        return k;
    }

    @Override
    protected void onDraw(Canvas c) {
        int h = getHeight(), w = getWidth();
        if (lyrics == null) return;
        boolean br = browsing();
        boolean blur = !tv && !reduce && android.os.Build.VERSION.SDK_INT >= 31;
        for (int i = 0; i < lay.length; i++) {
            boolean on = i == cur;
            float s = sc[i];
            if (wide[i] * s > w) s = w / wide[i]; // never wider than the view (no cut at the right edge)
            float lh = lay[i].getHeight() * s;
            float y = top[i] - scroll + (hgt(i) - lh) / 2f;
            if (y + lh < 0 || y > h) continue;
            float mid = (y + lh / 2f) / h; // 0..1 down the view
            float edge = Math.min(1f, Math.min(mid / FADE, (1f - mid) / FADE));
            float a = al[i] * Math.max(0f, edge);
            if (a <= .02f || lyrics.text[i].isEmpty()) continue;
            c.save();
            float dx = rtl(lay[i]) ? w - lay[i].getWidth() * s : 0; // right-to-left: grows from the right edge
            c.translate(dx, y);
            if (s != 1f) c.scale(s, s, 0, 0);
            paint.setColor(rgba(255, 255, 255, a));
            if (i == sel) {
                pillBg.setColor(0x33FFFFFF);
                c.drawRoundRect(-Ui.dp(10) - dx / s, -gap / 3, (w - dx) / s, lay[i].getHeight() + gap / 3, Ui.dp(10), Ui.dp(10), pillBg);
            }
            if (on) {
                if (words && lyrics.hasWords(i) && !mixed(i)) drawWords(c, lay[i], i, lit, a);
                else {
                    float since = android.os.SystemClock.uptimeMillis() - lineAt;
                    int len = lyrics.text[i].length();
                    softDraw(c, lay[i], reduce || since >= FILL_MS ? len + 1 : since / FILL_MS * (len + 1), a);
                }
            } else {
                int lvl = blur ? LyricsAnim.blurLevel(al[i], br) : 0;
                boolean done = false;
                if (lvl > 0) {
                    if (fx == null) fx = new LineFx(lay.length, Ui.dp(.5f));
                    done = ((LineFx) fx).draw(c, i, lay[i], paint, a, lvl);
                    paint.setColor(rgba(255, 255, 255, a));
                }
                if (!done) { shade(); lay[i].draw(c); paint.clearShadowLayer(); }
            }
            c.restore();
        }
        drawGap(c);
        pill.setEmpty();
        if (!tv && cur >= 0 && browsing() && Math.abs(scroll - target) > h * .25f) { // "back to the current line"
            String t = (scroll > target ? "↑ " : "↓ ") + "Zur aktuellen Zeile";
            paint.setTextSize(Ui.dp(14));
            float tw = paint.measureText(t), ph = Ui.dp(36), pw = tw + Ui.dp(28);
            pill.set((w - pw) / 2f, h - ph - Ui.dp(8), (w + pw) / 2f, h - Ui.dp(8));
            pillBg.setColor(0xCC000000);
            c.drawRoundRect(pill, ph / 2f, ph / 2f, pillBg);
            paint.setColor(0xFFFFFFFF);
            c.drawText(t, pill.left + Ui.dp(14), pill.centerY() + Ui.dp(5), paint);
            paint.setTextSize(baseSize);
        }
    }

    /** Instrumental gap: three dots fill over its duration and breathe slowly, then fade out into the next line. */
    private void drawGap(Canvas c) {
        if (!gapOn || cur < -1 || cur >= lay.length) return;
        float ga = LyricsAnim.gapAlpha(nowTicks, gapT[0], gapT[1]);
        if (ga <= .01f) return;
        float cy;
        if (cur >= 0 && lyrics.text[cur].isEmpty()) cy = top[cur] - scroll + hgt(cur) / 2f;
        else if (cur + 1 < lay.length) cy = top[cur + 1] - scroll - gap / 2f; // in the space between the two lines
        else return;
        float frac = LyricsAnim.gapFrac(nowTicks, gapT[0], gapT[1]);
        float r = Math.min(Ui.dp(4), gap * .28f);
        float breath = reduce ? 1f : 1f + .12f * LyricsAnim.breathe(android.os.SystemClock.uptimeMillis());
        for (int k = 0; k < 3; k++) {
            float f = LyricsAnim.dotFill(frac, k, 3);
            dotPaint.setColor(rgba(255, 255, 255, ga * (.28f + .72f * f)));
            c.drawCircle(r * 1.3f + k * r * 3.2f, cy, r * (.8f + .2f * f) * breath, dotPaint);
        }
    }
}
