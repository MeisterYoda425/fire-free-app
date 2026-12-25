package de.firefree.player;

import android.view.View;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Plays one line of the lyrics again and again, for singing along or learning. Ends by hand, with another song or when the view goes. */
final class LineLoop implements Runnable {
    private final AudioPlayer ap;
    private final LyricsView lyr;
    private final LongSupplier offset;
    private final Consumer<String> say;
    private long from, to = -1;
    private String id;

    LineLoop(AudioPlayer ap, LyricsView lyr, LongSupplier offset, Consumer<String> say) {
        this.ap = ap; this.lyr = lyr; this.offset = offset; this.say = say;
    }

    void stop() { to = -1; }

    boolean on() { return to >= 0; }

    /** Starts with line i; while one is repeated it ends that instead. */
    void toggle(int i, String how) {
        AudioPlayer.Track t = ap.current();
        if (t == null) return;
        if (to >= 0) { stop(); say.accept("Wiederholung beendet"); return; }
        long a = lyr.lineStartMs(i), b = -1;
        for (int k = i + 1; b <= a && (b = lyr.lineStartMs(k)) >= 0; k++) { }
        if (a < 0) return;
        from = Math.max(0, a - offset.getAsLong());
        to = b > a ? b - offset.getAsLong() : from + 6000;
        id = t.id();
        say.accept("Zeile wird wiederholt. " + how);
        ap.seekTo(from);
        ((View) lyr).removeCallbacks(this);
        lyr.postDelayed(this, 600);
    }

    @Override public void run() {
        AudioPlayer.Track t = ap.current();
        if (to < 0 || t == null || !t.id().equals(id) || !lyr.isAttachedToWindow()) { to = -1; return; }
        boolean back = ap.positionMs() >= to;
        if (back) ap.seekTo(from);
        lyr.postDelayed(this, back ? 600 : 80);
    }
}
