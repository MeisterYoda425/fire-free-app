package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.os.SystemClock;

/** Real spectrum of the playing music (Android Visualizer on the player's audio session); needs RECORD_AUDIO, asked once. */
final class VizTap {
    private static boolean asked;
    private Visualizer v;
    private volatile byte[] fft;
    private volatile long at;

    /** Starts capturing; false (the caller keeps its soft animation) without permission or session. */
    boolean start(Context c, int session) {
        if (v != null) return true;
        if (session <= 0 || !(c instanceof Activity)) return false;
        Activity a = (Activity) c;
        if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!asked) { asked = true; a.requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, 4712); }
            return false;
        }
        try {
            v = new Visualizer(session);
            v.setEnabled(false);
            v.setCaptureSize(Math.min(1024, Visualizer.getCaptureSizeRange()[1]));
            v.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override public void onWaveFormDataCapture(Visualizer vis, byte[] w, int rate) {}
                @Override public void onFftDataCapture(Visualizer vis, byte[] f, int rate) { fft = f.clone(); at = SystemClock.uptimeMillis(); }
            }, Visualizer.getMaxCaptureRate(), false, true);
            v.setEnabled(true);
            return true;
        } catch (Throwable e) { stop(); return false; }
    }

    void stop() {
        if (v != null) { try { v.setEnabled(false); v.release(); } catch (Throwable ignored) {} v = null; }
        fft = null;
    }

    boolean running() { return v != null; }

    /** Fills `out` with fresh band levels 0..1; false when no recent capture. */
    boolean bands(float[] out) {
        byte[] f = fft;
        if (f == null || SystemClock.uptimeMillis() - at > 500) return false;
        AudioLogic.bands(f, out);
        return true;
    }
}
