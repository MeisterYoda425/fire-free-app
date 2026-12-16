package de.firefree.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import java.util.List;

/** Starts playback of an item: films and episodes directly, a series with its next episode. Network off the UI thread. */
final class Play {
    private Play() {}

    private static long lastNext;

    /** Plays `it` from its resume position (Item.posTicks). */
    static void item(Activity a, Jf jf, Nav nav, Jf.Item it) {
        if ("Book".equals(it.type)) { BookReader.open(a, it.id); return; }
        if (!"Series".equals(it.type)) { PlayerActivity.play(a, it.id, it.posTicks); return; }
        next(a, jf, nav, it.id);
    }

    /** Next unwatched (or resumable) episode of a series; the title page when there is none to find. */
    static void next(Activity a, Jf jf, Nav nav, String seriesId) {
        long now = SystemClock.uptimeMillis();
        if (now - lastNext < 2500) return; // a second tap while the episode is being looked up would start the player twice
        lastNext = now;
        Toast.makeText(a, "Wird gestartet …", Toast.LENGTH_SHORT).show();
        Handler ui = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            Jf.Item ep = null;
            try {
                List<Jf.Item> n = Jf.parse(jf.nextUp(seriesId));
                if (!n.isEmpty()) ep = n.get(0);
            } catch (Exception ignored) {}
            final Jf.Item e = ep;
            ui.post(() -> { if (e != null) PlayerActivity.play(a, e.id, e.posTicks); else nav.openDetail(seriesId); });
        }, "ff-play");
        t.setDaemon(true);
        t.start();
    }
}
