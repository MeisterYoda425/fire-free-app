package de.firefree.player;

import android.app.Activity;
import android.util.Log;
import android.view.FrameMetrics;

/** Time marks for measuring page changes: `adb shell setprop log.tag.fftab DEBUG`, start the app anew, `adb logcat -s fftab`. Otherwise off. */
final class Marks {
    private Marks() {}

    static final boolean ON = Log.isLoggable("fftab", Log.DEBUG);

    static long now() { return ON ? System.nanoTime() : 0; }

    static void say(String s) { if (ON) Log.d("fftab", s); }

    /** How long a step on the main thread took. */
    static void step(String what, long since) { if (ON) say(what + " " + (System.nanoTime() - since) / 100_000 / 10f + " ms"); }

    /** Every frame over 20 ms with its parts, in ms. */
    static void frames(Activity a) {
        if (!ON) return;
        a.getWindow().addOnFrameMetricsAvailableListener((w, m, dropped) -> {
            long all = m.getMetric(FrameMetrics.TOTAL_DURATION);
            if (all < 20_000_000) return;
            int[] id = {FrameMetrics.UNKNOWN_DELAY_DURATION, FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION, FrameMetrics.LAYOUT_MEASURE_DURATION,
                    FrameMetrics.DRAW_DURATION, FrameMetrics.SYNC_DURATION, FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION};
            String[] n = {"wait", "input", "anim", "layout", "draw", "sync", "gpu", "swap"};
            StringBuilder s = new StringBuilder("frame ").append(all / 1_000_000);
            for (int i = 0; i < id.length; i++) s.append(' ').append(n[i]).append(' ').append(m.getMetric(id[i]) / 1_000_000);
            say(s.toString());
        }, new android.os.Handler(android.os.Looper.getMainLooper()));
    }
}
