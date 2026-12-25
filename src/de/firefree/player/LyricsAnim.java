package de.firefree.player;

/** Pure timing math of the lyrics animation (no Android classes, self-tested on the plain JVM). */
final class LyricsAnim {
    private LyricsAnim() {}

    /** A gap shows the breathing dots from this length (ms). */
    static final long GAP_MIN_MS = 4000;
    /** A word held longer than this (ms) swells slowly and glows more. */
    static final long LONG_WORD_MS = 1000;

    static float clamp01(float t) { return t < 0f ? 0f : t > 1f ? 1f : t; }

    static float easeOut(float t) { t = 1f - clamp01(t); return 1f - t * t * t; }

    static float easeInOut(float t) { t = clamp01(t); return t * t * (3f - 2f * t); }

    /**
     * Exponential ease that never gets slower than `min` px/ms: text moves in whole pixels, so the endless slow tail of a plain ease looks like stutter.
     */
    static float glide(float x, float goal, float dtMs, float rate, float min) {
        float d = goal - x, step = Math.max(Math.abs(d) * (1f - (float) Math.exp(-dtMs * rate)), dtMs * min);
        return step >= Math.abs(d) ? goal : x + Math.signum(d) * step;
    }

    /** Lift (0..1) of a word that has been sung to `frac` (0..1): rises with a short ease-out. */
    static float lift(float frac) { return easeOut(frac); }

    /** Blur step (0 = sharp .. 3) from a line's animated brightness (the ladder falls with distance, so blur follows it smoothly); browsing = sharp. */
    static int blurLevel(float alpha, boolean browsing) { return browsing || alpha >= .4f ? 0 : alpha >= .3f ? 1 : alpha >= .27f ? 2 : 3; }

    /** Stagger (ms) before a line `dist` lines from the new active one starts to move. */
    static long stagger(int dist, long perLine, int maxLines) { return perLine * Math.min(Math.max(dist, 0), maxLines); }

    /**
     * One step of a damped spring (omega in 1/ms, zeta damping ratio); position returned, velocity kept in v[i].
     * Sub-stepped (semi-implicit Euler, 8 ms) so a long frame stays stable.
     */
    static float spring(float x, float goal, float[] v, int i, float dtMs, float omega, float zeta) {
        float vel = v[i];
        float left = dtMs;
        while (left > 0f) {
            float h = Math.min(8f, left);
            left -= h;
            vel += ((goal - x) * omega * omega - 2f * zeta * omega * vel) * h;
            x += vel * h;
        }
        v[i] = vel;
        return x;
    }

    /**
     * Instrumental gap while line `c` is the current one (-1 = before the first): fills out[0..1] with start and end (ticks) and
     * returns true when it is at least GAP_MIN_MS long. A line is "sung" until its last word ends (without word stamps: a generous
     * estimate of its length); an empty line counts as the gap itself. Nothing after the last line.
     */
    static boolean gap(Lyrics l, int c, long[] out) {
        int n = l.size();
        if (n == 0 || c >= n - 1) return false;
        long ge = l.start[c + 1], gs;
        if (c < 0) {
            if (l.text[0].isEmpty()) return false;
            gs = 0;
        } else if (l.text[c].isEmpty()) gs = l.start[c];
        else {
            if (l.text[c + 1].isEmpty()) return false; // the empty line carries the dots itself
            if (l.hasWords(c)) gs = l.we[c][l.we[c].length - 1];
            else gs = l.start[c] + Math.max(3500L, l.text[c].length() * 220L) * Lyrics.MS;
        }
        if (ge - gs < GAP_MIN_MS * Lyrics.MS) return false;
        out[0] = gs;
        out[1] = ge;
        return true;
    }

    /** 0..1 progress through the gap. */
    static float gapFrac(long ticks, long gs, long ge) { return ge <= gs ? 0f : clamp01((ticks - gs) / (float) (ge - gs)); }

    /** Dots opacity: fade in over 350 ms after the line ended, fade out over the last 450 ms before the next line. */
    static float gapAlpha(long ticks, long gs, long ge) {
        float in = clamp01((ticks - gs) / (350f * Lyrics.MS)), out = clamp01((ge - ticks) / (450f * Lyrics.MS));
        return Math.min(in, out);
    }

    /** Fill (0..1) of dot k of n while the gap is at `frac`. */
    static float dotFill(float frac, int k, int n) { return clamp01(frac * n - k); }

    /** Slow glow breathing of a long word (0..1), phase from the clock in ms. */
    static float breathe(long nowMs) { return .5f + .5f * (float) Math.sin(nowMs * (2 * Math.PI / 2400.0)); }

    static void test() {
        assert easeOut(0) == 0f && easeOut(1) == 1f && easeOut(.5f) > .5f && easeOut(2) == 1f && easeOut(-1) == 0f;
        assert easeInOut(.5f) == .5f && easeInOut(0) == 0f && easeInOut(1) == 1f;
        assert blurLevel(1f, false) == 0 && blurLevel(.5f, false) == 0 && blurLevel(.34f, false) == 1 && blurLevel(.26f, false) == 3 && blurLevel(.05f, true) == 0;
        assert stagger(0, 30, 5) == 0 && stagger(3, 30, 5) == 90 && stagger(50, 30, 5) == 150;
        // glide: arrives exactly, within 0.6 s, and at least one pixel per frame until then (both directions)
        for (float from : new float[] {-120f, 120f}) {
            float g = from; int n = 0;
            while (g != 0f) { float b = g; g = glide(g, 0f, 16f, .006f, .07f); n++; assert g == 0f || Math.abs(b - g) >= 1f && Math.abs(g) < Math.abs(b); }
            assert n * 16 < 600 : n;
        }
        // spring: converges, stays finite even with a 100 ms frame, small overshoot only
        float[] v = {0};
        float x = 0, peak = 0;
        for (int i = 0; i < 400; i++) { x = spring(x, 1f, v, 0, i % 7 == 0 ? 100f : 16f, .018f, .65f); peak = Math.max(peak, x); }
        assert Math.abs(x - 1f) < .001f && peak < 1.2f && !Float.isNaN(x);
        // gap: words end at 3 s, next line at 10 s -> gap; short one -> none; empty line = gap itself; intro; outro
        long M = Lyrics.MS;
        long[][] ws = {{1000 * M}, null, null, null}, we = {{3000 * M}, null, null, null};
        int[][] cs = {{0}, null, null, null}, ce = {{4}, null, null, null};
        Lyrics a = new Lyrics(new long[] {1000 * M, 10_000 * M, 12_000 * M, 30_000 * M}, new String[] {"eins", "zwei", "", "drei"}, ws, we, cs, ce);
        long[] o = new long[2];
        assert gap(a, 0, o) && o[0] == 3000 * M && o[1] == 10_000 * M;
        assert !gap(a, 1, o); // 12 s - estimate: too short, and the next line is empty
        assert gap(a, 2, o) && o[0] == 12_000 * M && o[1] == 30_000 * M;
        assert !gap(a, 3, o); // last line: no gap after it
        Lyrics b = new Lyrics(new long[] {8000 * M, 9000 * M}, new String[] {"x", "y"}, new long[2][], new long[2][], new int[2][], new int[2][]);
        assert gap(b, -1, o) && o[0] == 0 && o[1] == 8000 * M;
        assert !gap(b, 0, o);
        assert gapFrac(5000 * M, 0, 10_000 * M) == .5f && gapFrac(0, 5, 5) == 0f;
        assert gapAlpha(0, 0, 10_000 * M) == 0f && gapAlpha(5000 * M, 0, 10_000 * M) == 1f && gapAlpha(10_000 * M, 0, 10_000 * M) == 0f;
        assert dotFill(.5f, 0, 3) == 1f && dotFill(.5f, 1, 3) == .5f && dotFill(.5f, 2, 3) == 0f;
        assert breathe(0) >= 0f && breathe(600) <= 1f;
    }

    public static void main(String[] args) {
        test();
        System.out.println("LyricsAnim OK");
    }
}
