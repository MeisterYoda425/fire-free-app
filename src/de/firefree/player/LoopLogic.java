package de.firefree.player;

import java.util.Arrays;

/**
 * The loop that shows the AI at work: threads of light on a band with one full twist. While it thinks the threads fall apart into sparks on
 * the same paths, and those stream into the line of text. Pure maths, no Android; KiLight draws it. Lengths are parts of the radius, times
 * are seconds. The desktop app has the same in loop.js: change both.
 * Threads and sparks are the same patches of one mesh: stretched each meets the next one (a thread), drawn together it is a dot.
 * The TINY one is a sign of its own: one line lying like an 8, on which only the light moves.
 */
final class LoopLogic {
    static final int DONE = 0, LISTEN = 1, THINK = 2, ANSWER = 3, ERROR = 4, SIGN = 5, FLY = 6;
    static final int TINY = 0, SMALL = 1, BIG = 2;
    /** Seconds from the start of the flight until every letter is written, and until nothing is left to see. */
    static final float WRITTEN = .78f, FLIGHT = 1.2f;
    private static final float TAU = 6.2831855f;
    private static final int THREADS = 12, CELLS = 120, NODES = CELLS + 1, DOTS = CELLS / 2, FINE = 5, SIDES = 16, RAYS = 24;
    /** Corners before the threads (the point of light). */
    private static final int LINES = 1 + 2 * RAYS;
    private static final float[] ROUNDX = new float[SIDES], ROUNDY = new float[SIDES];
    static { for (int k = 0; k < SIDES; k++) { ROUNDX[k] = (float) Math.cos(TAU * k / SIDES); ROUNDY[k] = (float) Math.sin(TAU * k / SIDES); } }
    private static final int ORANGE = 0xFF6A2B, WHITE = 0xF0F0F2;

    final int size;
    int state = DONE;
    float since; // in this state
    private float t, age, power, near1, flow, twist, spin, shift, loose; // phases are summed up, never time multiplied by a speed that changes; loose 0..1: how far the threads have become sparks
    private float ended = 1; // state DONE and ERROR: how much of the fading out is over
    private float toX, toY, toW;

    /** One mesh for drawVertices: x y per corner, a colour per corner (old Android versions want as many as there are numbers in xy), three corners per triangle.
     *  A full core and a rim that ends within one pixel of the screen. Sparks come last, only as many as there are: `corners` and `used` say how much counts. */
    final float[] xy;
    final int[] rgb;
    short[] tri; // one of these: threads and sparks, or sparks alone
    private final short[] both, dots;
    private int fine; // pieces per cell, so that each is only a few pixels long
    int corners, used; // of rgb and of tri
    /** The same as single lines (x0 y0 x1 y1) for where there is no drawVertices. */
    final float[] lines;
    private final float[] x = new float[NODES], y = new float[NODES], show = new float[NODES], light = new float[NODES], white = new float[NODES], thick = new float[NODES], fat = new float[NODES];
    // per place along the band, for the even and the odd threads (they lie half a patch apart, like bricks)
    private final float[][] bx = new float[2][NODES], by = new float[2][NODES], bz = new float[2][NODES], cx = new float[2][NODES], cy = new float[2][NODES], cz = new float[2][NODES],
            breathe = new float[2][NODES], rs = new float[2][NODES], rc = new float[2][NODES], ps = new float[2][NODES], pc = new float[2][NODES], melt = new float[2][NODES],
            way = new float[2][NODES], wx = new float[2][NODES], wy = new float[2][NODES], hx = new float[2][NODES], hy = new float[2][NODES];
    private final float[] q = new float[4], hash = new float[THREADS * DOTS];

    LoopLogic(int size) {
        this.size = size;
        int threads = size == TINY ? 0 : THREADS, all = threads == 0 ? 0 : LINES + threads * ((CELLS * FINE + 1) * 4 + DOTS * 2 * SIDES);
        xy = new float[2 * all];
        rgb = new int[2 * all];
        both = new short[threads == 0 ? 0 : 3 * (3 * RAYS + threads * (CELLS * FINE * 6 + DOTS * (3 * SIDES - 2)))];
        dots = new short[threads == 0 ? 0 : 3 * (3 * RAYS + threads * DOTS * (3 * SIDES - 2))];
        lines = new float[4 * threads * CELLS];
        if (threads > 0) index(dots, 0);
        tri = both;
        java.util.Random rnd = new java.util.Random(7);
        for (int k = 0; k < DOTS * THREADS; k++) hash[k] = rnd.nextFloat();
    }

    /** Which corners make a triangle: the point of light, the threads in `rows` pieces each, the sparks. */
    private void index(short[] to, int rows) {
        tri = to;
        int n = 0, first = LINES + (rows == 0 ? 0 : THREADS * (rows + 1) * 4);
        for (int k = 0; k < RAYS; k++) {
            int a = 1 + k, b = 1 + (k + 1) % RAYS;
            tri[n++] = 0; tri[n++] = (short) a; tri[n++] = (short) b;
            n = quad(n, a, b, a + RAYS, b + RAYS);
        }
        for (int j = 0; j < THREADS; j++) for (int c = 0; c < rows; c++) for (int k = 0; k < 3; k++) {
            int a = LINES + (j * (rows + 1) + c) * 4 + k;
            n = quad(n, a, a + 1, a + 4, a + 5);
        }
        for (int c = 0; c < THREADS * DOTS; c++) {
            int a = first + c * 2 * SIDES;
            for (int k = 2; k < SIDES; k++) { tri[n++] = (short) a; tri[n++] = (short) (a + k - 1); tri[n++] = (short) (a + k); }
            for (int k = 0; k < SIDES; k++) n = quad(n, a + k, a + (k + 1) % SIDES, a + k + SIDES, a + (k + 1) % SIDES + SIDES);
        }
    }

    private int quad(int n, int a, int b, int c, int d) {
        tri[n++] = (short) a; tri[n++] = (short) b; tri[n++] = (short) c;
        tri[n++] = (short) b; tri[n++] = (short) d; tri[n++] = (short) c;
        return n;
    }

    // ---------------------------------------------------------------- plain functions

    static float clamp(float x) { return x < 0 ? 0 : x > 1 ? 1 : x; }
    static float mix(float a, float b, float f) { return a + (b - a) * f; }
    private static float ease(float x) { x = clamp(x); return x * x * (3 - 2 * x); }
    private static float out(float x) { x = 1 - clamp(x); return 1 - x * x * x; }
    private static float inOut(float x) { x = clamp(x); return x < .5f ? 4 * x * x * x : 1 - 4 * (1 - x) * (1 - x) * (1 - x); }
    private static float sin(float a) { return (float) Math.sin(a); }
    private static float cos(float a) { return (float) Math.cos(a); }
    /** Part of the way to a target that is covered in dt, whatever the frame rate. */
    private static float near(float dt, float speed) { return 1 - (float) Math.exp(-dt * speed); }

    /** Orange turning white with `w`, `a` = how strong. */
    private static int ink(float w, float a) {
        int c = 0;
        for (int s = 0; s < 24; s += 8) c |= (int) (mix(ORANGE >> s & 255, WHITE >> s & 255, w) + .5f) << s;
        return (int) (clamp(a) * 255 + .5f) << 24 | c;
    }

    // ---- the small sign, in parts of half its box

    /** A point of the 8, `f` 0..1 once round. It begins behind the crossing. */
    static float signX(float f) { return .80f * sin(TAU * f + TAU / 2); }
    static float signY(float f) { return -.40f * sin(2 * TAU * f); }
    /** The line leaves out this much at its beginning and its end, where it passes under itself. */
    static final float GAP = .062f;
    /** Half the width of the line; the light is narrower, so that the line goes on beside it on a white button too. */
    static final float LINE = .09f, LIGHT = .062f;

    // ---------------------------------------------------------------- one light

    /** The next state. Out of nothing it draws itself. */
    void set(int s) {
        if (s == state) return;
        if (gone()) { age = power = near1 = flow = twist = spin = shift = 0; loose = s == THINK ? 1 : 0; if (s == SIGN) age = 9; }
        if (!(state == ERROR && s == DONE)) ended = 0;
        state = s;
        since = 0;
    }

    /** Pours itself into a line of text: the line begins at (x, y), seen from the middle, and is w long. */
    void fly(float x, float y, float w) {
        if (state == FLY) return;
        set(FLY);
        toX = x;
        toY = y;
        toW = w;
    }

    /** How much of the line of text is written, 0..1. */
    float written() { return state == FLY ? clamp(way(1) - 1) : 0; }

    boolean gone() { return state == FLY ? since >= FLIGHT : (state == DONE || state == ERROR) && ended >= 1; }

    boolean moving() { return !gone() && !(size == TINY && state == SIGN && since > .3f); }

    /** How much of it is to be seen, 0..1. */
    float shown() { return gone() ? 0 : (1 - ended) * (state == FLY ? 1 - ease((since - .9f) / .3f) : size == TINY ? ease(age / .2f) : 1); }

    /** Where the light on the small sign is and how bright. */
    float lightAt() { return ((GAP + .08f + shift) % 1 + 1) % 1; }
    float lightShown() { return size != TINY ? 0 : shown() * (state == SIGN ? 1 - ease(since / .3f) : state == ERROR || state == DONE ? 0 : 1); }
    /** The line passes under itself there. */
    static float under(float f) { return ease((Math.min(f, 1 - f) - GAP) / .03f); }

    float power() { return power; }

    /** `level` 0..1, may come in steps of any size at any time; only its smoothed course is shown. */
    void step(float dt, float level) {
        t += dt;
        since += dt;
        age += dt;
        near1 += (level - near1) * near(dt, level > near1 ? 14 : 3.2f);
        power += (near1 - power) * near(dt, 12);
        if (state == DONE || state == ERROR) ended = clamp(ended + dt / (state == DONE ? .3f : 1.1f));
        boolean sparks = state == THINK || state == FLY;
        loose = clamp(loose + dt / (state == FLY ? .25f : .9f) * (sparks ? 1 : -1));
        float k = ease(loose);
        flow += dt * (mix(.17f, .40f, k) + .16f * power);
        twist += dt * TAU * (mix(.136f, .56f, k) + .12f * power);
        spin += dt * mix(.34f, 1.4f, k);
        shift += size == TINY ? dt * (state == THINK ? .75f : .5f) : dt * .20f * k;
    }

    /** The finished shape of this state at once (animations are switched off). */
    void still() {
        if (state == FLY || state == DONE || state == ERROR) { ended = 1; since = 9; return; }
        age = since = 9;
        loose = state == THINK ? 1 : 0;
    }

    /** How far the place `s` of the opened band has come: 0 the loop, 1 the line begins, 2 its end. The end of the band leads. */
    private float way(float s) { return (1 + s) * inOut((since - (1 - s) * .20f) / WRITTEN); }

    /** Fills q: point and direction of the way into the line, a wide curve that arrives in the direction of the writing. */
    private void path(float w) {
        if (w >= 1) { q[0] = toX + (w - 1) * toW; q[1] = toY; q[2] = 1; q[3] = 0; return; }
        float d = (float) Math.sqrt(toX * toX + toY * toY), x1 = -.27f * d, y1 = .36f * d, x2 = toX - Math.min(1.3f, .29f * d), y2 = toY + .02f * d, a = 1 - w;
        q[0] = 3 * a * a * w * x1 + 3 * a * w * w * x2 + w * w * w * toX;
        q[1] = 3 * a * a * w * y1 + 3 * a * w * w * y2 + w * w * w * toY;
        float dx = a * a * x1 + 2 * a * w * (x2 - x1) + w * w * (toX - x2), dy = a * a * y1 + 2 * a * w * (y2 - y1) + w * w * (toY - y2), l = (float) Math.sqrt(dx * dx + dy * dy) + 1e-5f;
        q[2] = dx / l;
        q[3] = dy / l;
    }

    /** What all threads share at each place along the band: its middle line, the direction across, the waves, the way of the flight. */
    private void band() {
        float k = ease(loose), curl = size == BIG ? inOut((age + .25f) / 1.3f) : inOut((age - .12f) / 1.15f), c = Math.max(.02f, curl), turn = TAU * c;
        float radius = mix(1.16f, .86f, k), len = mix((size == BIG ? 3.9f : 5.4f) * out(age / .4f), TAU * radius, c), rho = len / turn, wide = mix(1, size == BIG ? 1 : 1.38f, c);
        float f = TAU * flow, tilt = mix(size == BIG ? .92f + .12f * sin(.7f * t) : .60f + .17f * sin(.7f * t), 1 + .12f * sin(1.3f * t), k) * c, lean = .10f * sin(.5f * t + .4f) * (1 - .4f * k);
        float ct = cos(tilt), st = sin(tilt), cl = cos(lean), sl = sin(lean), scale = size == BIG ? .48f : .91f;
        for (int p = 0; p < 2; p++) for (int n = 0; n < NODES; n++) {
            float s = (n + p * .5f) / CELLS, g = TAU * (s + shift), a = (s + shift - .5f) * turn + spin * c * c, w1 = sin(g - f), w2 = sin(2 * g + .7f * f);
            float h = mix((size == BIG ? .40f : .44f) + .07f * w2 + power * (.13f + .05f * w1), .44f + .04f * w1, k), tw = g + twist + mix(.55f * w1 + .25f * w2, .35f * w2, k);
            float sa = sin(a), ca = cos(a), hc = h * cos(tw), hs = h * sin(tw), up = (.10f + .16f * power) * w2 * (1 - k) * c;
            // middle and half width in space, already turned towards the viewer
            float mx = rho * sa * wide, mz = -rho * ca + rho * (1 - c), dx = hc * sa * wide, dz = -hc * ca, flat = ease(c * 1.4f);
            mz *= flat;
            dz *= flat;
            float my = up * ct - mz * st, qy = hs * ct - dz * st;
            bz[p][n] = up * st + mz * ct;
            cz[p][n] = hs * st + dz * ct;
            bx[p][n] = (mx * cl - my * sl) * scale;
            by[p][n] = -(mx * sl + my * cl) * scale;
            cx[p][n] = (dx * cl - qy * sl) * scale;
            cy[p][n] = -(dx * sl + qy * cl) * scale;
            breathe[p][n] = 1 + .20f * sin(2 * g - f + 1.2f);
            float r = 3 * g + f, z = g - 1.7f * f;
            rs[p][n] = sin(r); rc[p][n] = cos(r);
            ps[p][n] = sin(z); pc[p][n] = cos(z);
            melt[p][n] = .5f - .5f * cos(g - .6f * f); // a wave in which the threads fall apart and join again
            if (state != FLY) continue;
            float w = way[p][n] = way(Math.min(1, s)), e = s * TAU * 1.25f + since * 5;
            path(w);
            wx[p][n] = q[0]; wy[p][n] = q[1];
            float half = .34f * (1 - ease((w - .45f) / .5f)) * cos(e) * mix(1, ease(s * 5), ease(w * 2)) * scale;
            hx[p][n] = -q[3] * half; hy[p][n] = q[2] * half;
        }
    }

    /** Fills the mesh and the lines for a light of radius r; `u`: one dp, `pix`: one pixel of the screen, both in the units of r. */
    void mesh(float r, float u, float pix) {
        corners = used = 0;
        if (size == TINY || gone()) return;
        band();
        float k = ease(loose), fade = shown(), grow = clamp(age * 4), closed = ease((age - 1.1f) / .4f);
        float dp = size == BIG ? 1.25f * Math.max(.4f * u, Math.min(u, r / 194)) : Math.max(.4f * u, Math.min(u, r / 80)); // in step with the size, otherwise the sparks run into each other
        glow(r, u, fade);
        boolean threads = loose < 1;
        int parts = Math.max(1, Math.min(FINE, (int) Math.ceil((size == BIG ? 3.5f : 9.1f) * r / CELLS / (5 * pix)))), rows = threads ? CELLS * parts : 0;
        if (threads && fine != parts) index(both, rows);
        if (threads) fine = parts;
        tri = threads ? both : dots;
        int first = LINES + (threads ? THREADS * (rows + 1) * 4 : 0), sparks = first;
        boolean round = age > 1.6f && state != FLY; // its ends have met
        for (int j = 0; j < THREADS; j++) {
            int p = j & 1;
            float v0 = j * 2f / (THREADS - 1) - 1, open = out((age - .35f - .3f * Math.abs(v0)) / 1.1f), js = sin(1.7f * j), jc = cos(1.7f * j), os = sin(v0 * open), oc = cos(v0 * open);
            float rim = v0 * v0 * Math.abs(v0), pale = j % 5 == 2 ? .5f : 0, off = .04f * sin(2.4f * j);
            for (int n = 0; n < NODES; n++) {
                float a = (v0 * 1.06f * breathe[p][n] + .06f * (rs[p][n] * jc + rc[p][n] * js)) * open;
                float z = bz[p][n] + a * cz[p][n], s = 1 / (1 - .17f * z), px = (bx[p][n] * (1 + off) + a * cx[p][n]) * s, py = (by[p][n] * (1 + off) + a * cy[p][n]) * s, w = 0;
                if (state == FLY) {
                    w = way[p][n];
                    float e = ease(w / .55f);
                    px = mix(px, wx[p][n] + v0 * hx[p][n], e);
                    py = mix(py, wy[p][n] + v0 * hy[p][n], e);
                }
                x[n] = px * r;
                y[n] = py * r;
                float d = clamp(.5f + .42f * z), run = .5f + .5f * (pc[p][n] * oc + ps[p][n] * os), line = ease((w - .5f) / .5f);
                run *= run; run *= run; run *= run; // the shine that runs through
                float tail = state == FLY ? mix(1, .35f + .65f * n / CELLS, ease(w * 2) * (1 - line)) : 1;
                light[n] = mix(mix(.30f + .50f * d + .16f * rim + .9f * run, .30f + .85f * d + .5f * run, k), .55f, line) * tail * fade * grow;
                white[n] = mix(clamp(1.35f * run * mix(.35f, 1, d) + pale * (1 - k) * d), .2f, line);
                thick[n] = Math.max(.7f * pix, mix(.45f, .72f, d) * (1 + .3f * run) * u); // half the core of a thread
                fat[n] = mix(mix(.95f, 2.2f, d) * (1 + .3f * run) * dp, 1.1f * u, line); // the radius of a spark
            }
            for (int n = 0; n < NODES; n++) {
                float m = ease(loose * 2 - melt[p][n]);
                show[n] = light[n] * (1 - m) * mix(clamp(Math.min(n, CELLS - n) / 6f), 1, closed);
                if (m > .01f && n % 2 == 1) sparks = spark(sparks, n, hash[j * DOTS + (n >> 1)], m, pix);
            }
            if (threads) for (int n = 0; n < CELLS; n++) thread(n, round, parts, closed, pix, 4 * (j * CELLS + n));
        }
        corners = sparks;
        used = 3 * (3 * RAYS + THREADS * rows * 6 + (sparks - first) / (2 * SIDES) * (3 * SIDES - 2));
    }

    /** One cell of a thread as a smooth curve (Catmull-Rom) of `parts` pieces. */
    private void thread(int n, boolean round, int parts, float closed, float pix, int i) {
        int a = n > 0 ? n - 1 : round ? CELLS - 1 : 0, d = n < CELLS - 1 ? n + 2 : round ? 1 : CELLS;
        float x1 = x[n], y1 = y[n], x2 = x[n + 1], y2 = y[n + 1], vx = (x2 - x[a]) / 2, vy = (y2 - y[a]) / 2, wx = (x[d] - x1) / 2, wy = (y[d] - y1) / 2;
        float ax = 2 * (x1 - x2) + vx + wx, ay = 2 * (y1 - y2) + vy + wy, bx = 3 * (x2 - x1) - 2 * vx - wx, by = 3 * (y2 - y1) - 2 * vy - wy;
        lines[i] = x1; lines[i + 1] = y1; lines[i + 2] = x2; lines[i + 3] = y2;
        for (int k = 0; k < (n == CELLS - 1 ? parts + 1 : parts); k++) {
            float f = k / (float) parts, px = ((ax * f + bx) * f + vx) * f + x1, py = ((ay * f + by) * f + vy) * f + y1, dx = (3 * ax * f + 2 * bx) * f + vx, dy = (3 * ay * f + 2 * by) * f + vy;
            float l = (float) Math.sqrt(dx * dx + dy * dy) + 1e-4f, tip = mix(clamp(Math.min(n + f, CELLS - n - f) / 6), 1, closed), core = Math.max(0, mix(thick[n], thick[n + 1], f) * tip - pix / 2), edge = core + pix;
            int c = ink(mix(white[n], white[n + 1], f), mix(show[n], show[n + 1], f));
            dx /= l;
            dy /= l;
            corner(px + edge * dy, py - edge * dx, c & 0xFFFFFF);
            corner(px + core * dy, py - core * dx, c);
            corner(px - core * dy, py + core * dx, c);
            corner(px - edge * dy, py + edge * dx, c & 0xFFFFFF);
        }
    }

    /** One spark on a thread; `m` 0..1: grows out of it. Returns where the next one begins. */
    private int spark(int at, int n, float own, float m, float pix) {
        float radius = mix(thick[n], fat[n] * (.7f + .6f * own), m), core = Math.max(0, radius - pix / 2), edge = core + pix;
        int c = ink(clamp(white[n] + (own > .86f ? .5f * m : 0)), light[n] * clamp(m * 3));
        for (int k = 0; k < SIDES; k++) {
            int a = at + k, b = a + SIDES;
            xy[2 * a] = x[n] + core * ROUNDX[k]; xy[2 * a + 1] = y[n] + core * ROUNDY[k]; rgb[a] = c;
            xy[2 * b] = x[n] + edge * ROUNDX[k]; xy[2 * b + 1] = y[n] + edge * ROUNDY[k]; rgb[b] = c & 0xFFFFFF;
        }
        return at + 2 * SIDES;
    }

    private void corner(float px, float py, int c) { xy[2 * corners] = px; xy[2 * corners + 1] = py; rgb[corners++] = c; }

    /** The point of light it all begins with, and the one that leads the flight and writes. */
    private void glow(float r, float u, float fade) {
        float px = 0, py = 0, a = size == BIG ? 0 : clamp(age * 12) * (1 - ease((age - .25f) / .45f));
        if (state == FLY) {
            float w = way(1);
            path(w);
            px = q[0] * r;
            py = q[1] * r;
            a = ease((w - .3f) * 3) * fade;
        }
        float core = 7 * u, wide = 24 * u;
        corner(px, py, ink(1, a));
        for (int k = 0; k < RAYS; k++) corner(px + core * cos(TAU * k / RAYS), py + core * sin(TAU * k / RAYS), ink(0, .5f * a));
        for (int k = 0; k < RAYS; k++) corner(px + wide * cos(TAU * k / RAYS), py + wide * sin(TAU * k / RAYS), ink(0, 0));
    }

    // ---------------------------------------------------------------- self-test

    private void go(float seconds, float level) { for (int i = 0; i < Math.round(seconds * 60); i++) step(1 / 60f, level); }

    public static void main(String[] a) {
        float dp = 100 / 87f, max = 0;
        for (int size = SMALL; size <= BIG; size++) {
            LoopLogic l = new LoopLogic(size);
            assert l.gone() && !l.moving();
            l.set(LISTEN);
            for (int i = 0; i < 100; i++) { // the first line stays inside as well
                l.step(1 / 60f, 0);
                l.mesh(100, dp, .5f);
                for (int k = 0; k < l.corners; k++) assert Math.abs(l.xy[2 * k]) < (size == BIG ? 111 : 290) : size + " begins " + l.xy[2 * k] + " at " + i;
            }
            l.go(300, .2f); // changes stay calm however long it has been running
            java.util.Random rnd = new java.util.Random(4);
            float next = 0, time = 0, in = 0;
            for (int s : new int[] {LISTEN, THINK, ANSWER, THINK, LISTEN, ANSWER, FLY}) { // a level that jumps anyhow, changes at any moment: nothing jumps
                if (s == FLY) l.fly(-4.3f, -1.9f, 2.7f); else l.set(s);
                float[] was = null;
                int[] tone = null;
                for (int i = 0; i < (s == FLY ? 80 : 100 + 37 * s); i++) {
                    float dt = i % 7 == 0 ? .034f : 1 / 60f;
                    for (float z = 0; z < dt; z += .004f) if ((time += .004f) > next) { next += .040f; in = rnd.nextInt(3) == 0 ? 0 : rnd.nextFloat(); }
                    l.step(dt, s == ANSWER ? in : 0);
                    l.mesh(100, dp, .5f);
                    if (l.gone()) { assert s == FLY; break; }
                    int end = l.loose < 1 ? LINES + THREADS * (CELLS * l.fine + 1) * 4 : LINES;
                    assert l.corners >= end && l.used <= l.tri.length && (l.tri[l.used - 1] & 0xFFFF) < l.corners;
                    for (int k = 0; k < l.corners; k++) {
                        float px = l.xy[2 * k], py = l.xy[2 * k + 1];
                        assert Math.abs(px) < (s == FLY ? 700 : size == BIG ? 111 : 290) && py < (s == FLY ? 260 : size == BIG ? 111 : s == ANSWER ? 176 : 159) && py > (s == FLY ? -240 : size == BIG ? -111 : -160) : size + " " + s + " outside " + px + " " + py;
                        if (was == null || was.length == 0 || l.age < 1.6f || k < LINES || k >= end || (k - LINES) % 4 != 1) continue; // the threads: the sparks sit on them
                        float d = Math.max(Math.abs(px - was[2 * k]), Math.abs(py - was[2 * k + 1])) / dt;
                        if (s != FLY) { max = Math.max(max, d); assert d < 700 : size + " " + s + " jumps " + d + " at " + i; }
                        assert Math.abs((l.rgb[k] >>> 24) - (tone[k] >>> 24)) < 5200 * dt : "flickers " + s + " " + i;
                    }
                    was = l.xy.clone();
                    tone = l.rgb.clone();
                }
            }
            assert l.gone() && l.written() == 1;
            for (short k : l.tri) assert (k & 0xFFFF) * 2 < l.xy.length;
        }
        LoopLogic l = new LoopLogic(SMALL); // the threads are closed, whole, and become dots in the same places
        l.set(LISTEN);
        l.go(3, 0);
        l.mesh(100, dp, .5f);
        int row = CELLS * l.fine + 1;
        assert l.corners == LINES + THREADS * row * 4 : "sparks without a reason";
        for (int j = 0; j < THREADS; j++) {
            int b = 2 * (LINES + j * row * 4 + 1), e = b + 2 * (row - 1) * 4;
            assert Math.abs(l.xy[e] - l.xy[b]) + Math.abs(l.xy[e + 1] - l.xy[b + 1]) < .05f : "a thread is torn: " + j;
        }
        l.set(THINK);
        l.go(1.2f, 0);
        l.mesh(100, dp, .5f);
        assert l.corners == LINES + THREADS * DOTS * 2 * SIDES : "sparks stand alone";
        for (int k = LINES; k < l.corners; k += 2 * SIDES) assert l.rgb[k] >>> 24 > 30;
        for (float big : new float[] {174, 389, 622}) { // on a phone and on a 4K television no piece is long enough to show as a corner
            LoopLogic h = new LoopLogic(big == 174 ? SMALL : BIG);
            float px = big == 622 ? 1 : .5f, longest = 0, off = 0;
            h.set(ANSWER);
            for (int t = 0; t < 20; t++) {
                h.go(t == 0 ? 3 : .3f, t % 2);
                h.mesh(big, big == 622 ? 3.75f : 2, px);
                for (int j = 0; j < THREADS; j++) for (int k = 0; k < CELLS * h.fine - 1; k++) {
                    int b = 2 * (LINES + (j * (CELLS * h.fine + 1) + k) * 4 + 1);
                    float dx = h.xy[b + 8] - h.xy[b], dy = h.xy[b + 9] - h.xy[b + 1], ex = h.xy[b + 16] - h.xy[b + 8], ey = h.xy[b + 17] - h.xy[b + 9], len = (float) Math.hypot(dx, dy);
                    longest = Math.max(longest, len / px);
                    off = Math.max(off, Math.abs(dx * ey - dy * ex) / (len + 1e-3f) / 8 / px); // between the piece and the true curve
                }
            }
            assert longest < 16 && off < .6f : big + " pieces of " + longest + " pixels, " + off + " beside the curve";
            System.out.println(big + ": pieces up to " + longest + " pixels, " + off + " beside the curve");
        }
        LoopLogic s60 = new LoopLogic(SMALL), s30 = new LoopLogic(SMALL); // the same at 60 and at 30 pictures a second
        s60.set(ANSWER); s30.set(ANSWER);
        for (int i = 0; i < 120; i++) { float w = i / 20 % 2 * .8f; s60.step(1 / 60f, w); s60.step(1 / 60f, w); s30.step(1 / 30f, w); assert Math.abs(s60.power - s30.power) < .09f; }
        LoopLogic f = new LoopLogic(SMALL); // the line is written from left to right, then it fades
        f.set(LISTEN);
        f.go(2, 0);
        f.fly(-4, -2, 3);
        for (float w = 0, i = 0; i < 80; i++) { f.step(1 / 60f, 0); assert f.written() >= w; w = f.written(); assert i / 60 < WRITTEN + .03f || w == 1; }
        assert f.gone();
        LoopLogic m = new LoopLogic(TINY); // the small sign: rests as a sign, fades in and out, its line is one piece with a gap under the crossing
        m.set(SIGN);
        assert !m.moving() || m.since < .31f;
        m.go(.4f, 0);
        assert !m.moving() && m.lightShown() == 0 && m.shown() == 1;
        m.set(THINK);
        m.go(1, 0);
        assert m.moving() && m.lightShown() == 1;
        m.set(ERROR);
        m.go(1.2f, 0);
        assert m.gone() && m.shown() == 0;
        assert Math.abs(signX(0)) < 1e-3f && Math.abs(signX(.5f)) < 1e-3f && Math.hypot(signX(GAP), signY(GAP)) > 2.2f * LINE : "gap";
        System.out.println("LoopLogic ok, fastest " + Math.round(max));
    }
}
