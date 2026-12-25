package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Choreographer;
import android.view.Display;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewTreeObserver;

/**
 * A surface of its own for a large KiLight, in the real pixels of the screen: a 4K television shows apps enlarged from 1080p, but not this.
 * It lies above its window. Until its first picture is there, when something covers the page, and when it fails, the light is drawn the normal way.
 */
final class KiLayer extends SurfaceView implements SurfaceHolder.Callback, Choreographer.FrameCallback, ViewTreeObserver.OnPreDrawListener {
    private static HandlerThread thread; // the pictures keep coming while the main thread builds pages
    private static Handler on;
    private final KiLight light;
    private final float factor, dx, dy;
    private volatile boolean ready, broken, waiting, shown = true;
    volatile boolean live; // what is to be seen of the light is here
    private int empty = 3; // so many empty pictures first: buffers and shader take up to 80 ms to make, the light begins after that
    private boolean overdue; // took too long to come: the light goes on without it for now
    private final Object drawing = new Object();

    /** Real pixels per pixel of the app; 1 = there is nothing to gain. */
    static float factor(Context c) {
        if (Build.VERSION.SDK_INT < 29) return 1;
        Display d = ((android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
        DisplayMetrics m = new DisplayMetrics();
        d.getRealMetrics(m);
        return Math.min(2, d.getMode().getPhysicalWidth() / (float) Math.max(1, m.widthPixels));
    }

    /** `dx`, `dy`: where the corner of this view is in the coordinates of the light. */
    KiLayer(Context c, KiLight light, float factor, float dx, float dy) {
        super(c);
        this.light = light;
        this.factor = factor;
        this.dx = dx;
        this.dy = dy;
        setZOrderOnTop(true);
        getHolder().setFormat(PixelFormat.TRANSLUCENT);
        getHolder().addCallback(this);
        prepare();
        postDelayed(() -> { overdue = true; if (!live) light.redrawHost(); }, 500);
    }

    /** Starts the thread and lets it calculate a few pictures that nobody sees: Android compiles the code only when it has run for a while. */
    static void prepare() {
        if (thread != null) return;
        thread = new HandlerThread("KiLayer", android.os.Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        on = new Handler(thread.getLooper());
        on.post(() -> {
            LoopLogic l = new LoopLogic(LoopLogic.SMALL);
            for (int k = 0; k < 40; k++) {
                l.set(k < 20 ? LoopLogic.LISTEN : LoopLogic.THINK);
                l.step(.08f, 0);
                l.mesh(100, 2, .5f);
            }
        });
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        getHolder().setFixedSize(Math.round(w * factor), Math.round(h * factor));
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); getViewTreeObserver().addOnPreDrawListener(this); }
    @Override protected void onDetachedFromWindow() { getViewTreeObserver().removeOnPreDrawListener(this); stop(); super.onDetachedFromWindow(); }
    @Override public void surfaceCreated(SurfaceHolder h) {}
    @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int ht) { ready = w == Math.round(getWidth() * factor); next(); }
    @Override public void surfaceDestroyed(SurfaceHolder h) { boolean was = live; stop(); if (was) light.invalidateSelf(); }

    /** Waits for a picture that is just being drawn. */
    private void stop() { synchronized (drawing) { ready = live = false; } }

    /** Something came over the page or went: the light may be at rest and would not notice. */
    @Override public boolean onPreDraw() { if (shown == covered()) { shown = !shown; next(); } return true; }

    /** Nothing is to be drawn elsewhere yet: it will be here in a moment. */
    boolean coming() { return !overdue && !broken && shown; }

    private boolean covered() { return !isShown() || getContext() instanceof MainActivity && ((MainActivity) getContext()).covers(getRootView()); }

    /** One more picture with the next frame. */
    void next() {
        if (waiting || !ready || broken) return;
        waiting = true;
        if (Looper.myLooper() == thread.getLooper()) ask.run(); else on.post(ask);
    }
    private final Runnable ask = () -> Choreographer.getInstance().postFrameCallback(this);

    @Override public void doFrame(long time) {
        waiting = false;
        boolean show = shown && empty == 0, was = live;
        synchronized (drawing) {
            if (!ready || broken || !show && !was && empty == 0) return;
            long t0 = System.nanoTime(), t1 = t0, t2 = t0;
            Canvas c = null;
            try {
                c = getHolder().getSurface().lockHardwareCanvas();
                t1 = System.nanoTime();
                c.drawColor(0, PorterDuff.Mode.CLEAR);
                if (show) {
                    c.scale(factor, factor);
                    c.translate(-dx, -dy);
                    light.paint(c, 1 / factor);
                } else if (empty > 0) light.warm(c);
                t2 = System.nanoTime();
            } catch (RuntimeException e) {
                broken = true;
            }
            try { if (c != null) getHolder().getSurface().unlockCanvasAndPost(c); } catch (RuntimeException e) { broken = true; }
            live = show && !broken;
            if (empty > 0) { empty--; next(); }
            if (LOG && show) measure(time, t1 - t0, t2 - t1, System.nanoTime() - t2);
        }
        if (live != was || broken) post(() -> { if (broken) light.lower(); else light.redrawHost(); });
    }

    /** `adb shell setprop log.tag.KiLayer DEBUG` and a restart of the app: how even the pictures come, once per second and state. */
    private static final boolean LOG = Log.isLoggable("KiLayer", Log.DEBUG);
    private long before, worst;
    private int pictures, late, was = -1;
    private final long[] sum = new long[3], max = new long[3];
    private void measure(long time, long... parts) {
        int state = light.state();
        if (pictures >= 60 || state != was) {
            if (pictures > 0) Log.d("KiLayer", "state " + was + ": " + pictures + " pictures, " + late + " late, longest gap " + worst / 1000000 + " ms; lock/paint/post mean " + sum[0] / pictures / 1000 + "/" + sum[1] / pictures / 1000 + "/" + sum[2] / pictures / 1000 + " max " + max[0] / 1000 + "/" + max[1] / 1000 + "/" + max[2] / 1000 + " us");
            pictures = late = 0;
            worst = 0;
            java.util.Arrays.fill(sum, 0);
            java.util.Arrays.fill(max, 0);
            was = state;
        }
        long gap = before == 0 ? 0 : time - before;
        before = time;
        if (gap > 25000000L && gap < 1000000000L) late += Math.round(gap / 16666667f) - 1;
        if (gap < 1000000000L) worst = Math.max(worst, gap);
        pictures++;
        for (int k = 0; k < 3; k++) { sum[k] += parts[k]; max[k] = Math.max(max[k], parts[k]); }
    }
}
