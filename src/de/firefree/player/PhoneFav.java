package de.firefree.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Favourite state of tracks (Jellyfin favourites). The heart flips at once, the server call runs on a worker thread, a failure flips it
 * back. The newest state of each id is kept here, so every list that shows the same song agrees (one Track object per list row).
 * Everything except the server call runs on the main thread.
 */
final class PhoneFav {
    private PhoneFav() {}

    interface Listener { void favChanged(String id); }

    private static final long KEEP_MS = 5 * 60_000L; // after that a fresh list from the server is trusted again
    private static final Map<String, long[]> STATE = new HashMap<>(); // id -> {1 = favourite / 0 = not, time of the change}
    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-fav"); t.setDaemon(true); return t; });

    static void add(Listener l) { if (!LISTENERS.contains(l)) LISTENERS.add(l); }
    static void remove(Listener l) { LISTENERS.remove(l); }

    /** Is this track a favourite? The newest local change wins over what the list said when it was loaded. */
    static boolean is(AudioPlayer.Track t) {
        long[] b = STATE.get(t.id());
        return b != null && System.currentTimeMillis() - b[1] < KEEP_MS ? b[0] == 1 : t.it.isFav;
    }

    /** The server's own answer (a fresh item): takes over for this track unless a change of ours is newer. */
    static void learn(AudioPlayer.Track t, boolean fav) {
        long[] b = STATE.get(t.id());
        if (b != null && System.currentTimeMillis() - b[1] < KEEP_MS) return; // our own change is newer than that answer
        t.it.isFav = fav;
    }

    static void toggle(Context c, Jf jf, AudioPlayer.Track t) {
        final String id = t.id();
        final boolean want = !is(t);
        set(id, t, want);
        IO.execute(() -> {
            try { jf.setFavorite(id, want); }
            catch (Exception e) {
                MAIN.post(() -> {
                    long[] cur = STATE.get(id);
                    if (cur != null && cur[0] != (want ? 1 : 0)) return; // a newer toggle already decided the state (PH-26)
                    set(id, t, !want);
                    Toast.makeText(c, "Favorit konnte nicht gespeichert werden.", Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private static void set(String id, AudioPlayer.Track t, boolean v) {
        if (STATE.size() > 300) { long now = System.currentTimeMillis(); STATE.values().removeIf(b -> now - b[1] > KEEP_MS); }
        STATE.put(id, new long[] {v ? 1 : 0, System.currentTimeMillis()});
        t.it.isFav = v;
        for (Listener l : new ArrayList<>(LISTENERS)) l.favChanged(id);
    }
}
