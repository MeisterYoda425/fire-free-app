package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * Visualizer of TV and phone: the whole spectrum as one glowing wave, low notes on the left, high ones on the right, in the
 * colours of the cover; two slower echoes behind it, every beat makes it swell. Levels from VizSpec, a calm animation without them (radio).
 */
final class VizView extends View {
    private static final int BANDS = VizSpec.BANDS, POINTS = BANDS + 2;
    // One mesh for everything. Never a Path here: every frame became a new screen-wide mask texture, the graphics memory grew to 770 MB
    // within 20 s and the TV killed the app. Four strips (two echoes, front wave, white line), each of four rows: clear, edge, edge, clear.
    private static final int PER = 4, COLS = (POINTS - 1) * PER + 1, STRIPS = 4;
    private final float[] y = new float[COLS], xy = new float[STRIPS * COLS * 8];
    private final int[] rgb = new int[xy.length]; // old Android versions want as many colours as there are numbers in xy
    private final short[] tri = new short[STRIPS * (COLS - 1) * 18];
    private final Paint skin = new Paint(), glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final float[] FALL = {9, 3.2f, 1.4f}, ALPHA = {.95f, .5f, .28f}; // front wave quick, echoes behind it slow
    private final float[][] h = new float[3][BANDS];
    private final float[] live = new float[BANDS], amp = new float[POINTS];
    private final AudioLogic.Beat beat = new AudioLogic.Beat();
    private final AudioPlayer ap;
    private final VizSpec spec;
    private int accent = 0xFFB04A9A;
    private boolean on, built;
    private float pulse;
    private long last;

    VizView(Context c, AudioPlayer ap) {
        super(c);
        this.ap = ap;
        spec = new VizSpec(ap);
        int n = 0;
        for (int s = 0; s < STRIPS; s++) for (int row = 0; row < 3; row++) for (int i = 0; i < COLS - 1; i++) {
            int a = (s * 4 + row) * COLS + i, b = a + COLS;
            tri[n++] = (short) a; tri[n++] = (short) (a + 1); tri[n++] = (short) b;
            tri[n++] = (short) (a + 1); tri[n++] = (short) (b + 1); tri[n++] = (short) b;
        }
    }

    void color(int c) { accent = c; built = false; invalidate(); }

    void run(boolean go) {
        if (go == on) return;
        on = go;
        if (!go) spec.stop();
        last = 0;
        invalidate(); // onDraw keeps itself going, and stops once idle and settled
    }

    @Override protected void onSizeChanged(int w, int hh, int ow, int oh) { built = false; }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); spec.stop(); }

    /** The cover's colour, turned a little: the three waves belong together but stay apart. */
    private static int turn(int c, float deg) {
        float[] v = new float[3];
        Color.colorToHSV(c, v);
        v[0] = (v[0] + deg + 360) % 360;
        v[1] = v[1] < .08f ? v[1] : Math.max(.45f, v[1]); // a grey cover stays grey
        v[2] = Math.max(.75f, v[2]);
        return Color.HSVToColor(v);
    }

    private void build(int w, int hh) {
        built = true;
        int a = turn(accent, -40) & 0xFFFFFF, m = turn(accent, 0) & 0xFFFFFF, z = turn(accent, 45) & 0xFFFFFF; // low, middle, high notes
        for (int i = 0; i < COLS; i++) {
            float f = i / (COLS - 1f);
            int col = f < .5f ? mix(a, m, f * 2) : mix(m, z, f * 2 - 1);
            for (int st = 0; st < STRIPS; st++) {
                int full = st == 3 ? Math.round(0xCC * Math.min(1, Math.min(f, 1 - f) / .12f)) << 24 | 0xFFFFFF : Math.round(255 * ALPHA[2 - st]) << 24 | col;
                for (int row = 0; row < 4; row++) rgb[(st * 4 + row) * COLS + i] = row == 1 || row == 2 ? full : full & 0xFFFFFF;
            }
        }
        RadialGradient g = new RadialGradient(0, 0, 1, new int[] {0x70000000 | m, m}, null, Shader.TileMode.CLAMP);
        android.graphics.Matrix fit = new android.graphics.Matrix();
        fit.setScale(w / 2f, hh / 2f); // an ellipse: no hard edge above and below
        fit.postTranslate(w / 2f, hh / 2f);
        g.setLocalMatrix(fit);
        glow.setShader(g);
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), hh = getHeight();
        if (w == 0 || hh == 0) return;
        long now = SystemClock.uptimeMillis();
        if (!built) build(w, hh);
        float dt = last == 0 ? .016f : Math.min(.1f, (now - last) / 1000f);
        last = now;
        boolean real = on && spec.bands(live, ap.smoothPositionMs());
        double t = now % 3_600_000 / 1000.0, kick = Math.pow(Math.max(0, Math.sin(t * 5.2)), 6);
        boolean moving = on;
        for (int i = 0; i < BANDS; i++) {
            float f = i / (float) BANDS;
            double to = real ? live[i] : !on ? 0 : .2 + .25 * Math.abs(Math.sin(t * 1.1 + i * .3)) + .4 * kick * (1 - f);
            for (int k = 0; k < 3; k++) {
                float v = h[k][i];
                h[k][i] = v += (float) ((to - v) * (1 - Math.exp(-dt * (to > v ? 26 - 7 * k : FALL[k])))); // up fast, down slowly
                if (v > .01f) moving = true;
            }
        }
        float low = 0;
        for (int i = 0; i < 8; i++) low += h[0][i] / 8;
        if (on && beat.hit(low, now)) pulse = 1;
        pulse *= (float) Math.exp(-dt * 5);

        glow.setAlpha(Math.round(255 * Math.min(1, .25f + .45f * low + .3f * pulse)));
        c.drawRect(0, 0, w, hh, glow);
        for (int k = 2; k >= 0; k--) {
            for (int j = 1; j < POINTS - 1; j++) { // the first and last point stay on the middle line
                float a = h[k][j - 1], b = h[k][Math.max(0, j - 2)], d = h[k][Math.min(BANDS - 1, j)];
                float rim = Math.min(1, Math.min(j, POINTS - 1 - j) / 5f); // runs out softly at both ends
                amp[j] = hh * .47f * Math.min(1, (a * .5f + (b + d) * .25f) * (.9f + .15f * pulse)) * rim;
            }
            AudioLogic.smooth(amp, PER, y);
            strip(2 - k, w, hh / 2f, 0);
            if (k == 0) strip(3, w, hh / 2f, Ui.dp(1));
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) c.drawVertices(Canvas.VertexMode.TRIANGLES, xy.length, xy, 0, null, 0, rgb, 0, tri, 0, tri.length, skin);
        else for (int s = 0; s < 3; s++) for (int i = 0; i < COLS - 1; i++) { // drawVertices is not hardware accelerated there
            int v = ((s * 4 + 1) * COLS + i), u = v + COLS;
            skin.setColor(rgb[v]);
            c.drawRect(xy[2 * v], xy[2 * v + 1], xy[2 * v + 2], xy[2 * u + 1], skin);
        }
        if (moving && isShown()) postInvalidateOnAnimation(); else last = 0;
    }

    /** Rows of strip s: the wave between -y and +y, or with `thick` > 0 a line of that half width along its upper edge. Soft rim of 1.5 px. */
    private void strip(int s, int w, float mid, float thick) {
        for (int i = 0; i < COLS; i++) {
            float x = w * i / (COLS - 1f), top = mid - y[i], a = thick > 0 ? top - thick : top, b = thick > 0 ? top + thick : mid + y[i];
            for (int row = 0; row < 4; row++) {
                int v = 2 * ((s * 4 + row) * COLS + i);
                xy[v] = x;
                xy[v + 1] = row == 0 ? a - 1.5f : row == 1 ? a : row == 2 ? b : b + 1.5f;
            }
        }
    }

    private static int mix(int a, int b, float f) {
        int out = 0;
        for (int sh = 0; sh < 24; sh += 8) out |= Math.round((a >> sh & 255) + ((b >> sh & 255) - (a >> sh & 255)) * f) << sh;
        return out;
    }
}
