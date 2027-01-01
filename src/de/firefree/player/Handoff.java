package de.firefree.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hand-off between phone and TV through Jellyfin sessions: "Auf Fernseher weiter" (what plays here, at the same position, starts on the
 * other device and pauses here) and "Vom Fernseher übernehmen" (reads the other device's playing item + position, stops it there and
 * continues here). Only the Jellyfin server is contacted; the token travels only in Jf's Authorization header.
 */
final class Handoff {
    private Handoff() {}

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-handoff"); t.setDaemon(true); return t; });

    // The TV session this phone last handed something to: the remote page opens for it, a small entry reopens it later.
    private static volatile PhoneRemote.Dev last;
    private static volatile long lastAt;
    private static boolean pending; // main thread: PhoneActivity opens the remote page for `last` when it is in front

    static void remember(PhoneRemote.Dev d) { last = d; lastAt = android.os.SystemClock.elapsedRealtime(); }
    static PhoneRemote.Dev last() { return last; }
    static void forget() { last = null; pending = false; }
    static long sinceHandoff() { return android.os.SystemClock.elapsedRealtime() - lastAt; }

    /** PhoneActivity (in front, built): opens the remote page once after a hand-off from the player. */
    static void openPending(PhoneActivity a) {
        PhoneRemote.Dev d = last;
        if (!pending) return;
        pending = false;
        if (d != null) a.openRemote(d);
    }

    /** Music (Läuft gerade): this track and the next ones go to the other device at the same position, the phone pauses. */
    static void musicToTv(PhoneActivity a, AudioPlayer ap) {
        AudioPlayer.Track cur = ap.current();
        if (cur == null) return;
        List<String> ids = new ArrayList<>();
        ids.add(cur.id());
        for (AudioPlayer.Track t : ap.upcoming()) { if (ids.size() >= 50) break; ids.add(t.id()); }
        PhoneRemote.cast(a, ids, ap.positionMs() * 10_000L, ap::pause, true);
    }

    /** Video (player menu): the film / episode starts on the other device at posMs; pauseLocal runs once it was sent. */
    static void videoToTv(Activity a, Jf jf, String itemId, long posMs, Runnable pauseLocal) {
        if (itemId == null) return;
        Toast.makeText(a, "Lädt …", Toast.LENGTH_SHORT).show();
        IO.execute(() -> {
            try {
                List<PhoneRemote.Dev> devs = PhoneRemote.devices(jf);
                MAIN.post(() -> {
                    if (a.isDestroyed()) return;
                    if (devs.isEmpty()) { Toast.makeText(a, PhoneRemote.NO_TV, Toast.LENGTH_LONG).show(); return; }
                    if (devs.size() == 1) { send(a, jf, devs.get(0), itemId, posMs, pauseLocal); return; }
                    String[] names = new String[devs.size()];
                    for (int i = 0; i < names.length; i++) names[i] = devs.get(i).name;
                    new AlertDialog.Builder(a, R.style.PlayerDialog).setTitle("Weiter auf …")
                            .setItems(names, (d, i) -> send(a, jf, devs.get(i), itemId, posMs, pauseLocal)).setNegativeButton("Abbrechen", null).show();
                });
            } catch (Exception e) {
                MAIN.post(() -> Toast.makeText(a, "Geräte nicht abrufbar", Toast.LENGTH_LONG).show());
            }
        });
    }

    private static void send(Activity a, Jf jf, PhoneRemote.Dev d, String id, long posMs, Runnable pauseLocal) {
        IO.execute(() -> {
            try {
                jf.http("POST", "/Sessions/" + d.id + "/Playing?playCommand=PlayNow&itemIds=" + id + "&startPositionTicks=" + Math.max(0, posMs) * 10_000L, null, 8000);
                MAIN.post(() -> {
                    if (pauseLocal != null) pauseLocal.run();
                    Toast.makeText(a, "Läuft jetzt auf " + d.name, Toast.LENGTH_SHORT).show();
                    if (PhoneActivity.isTv(a)) return; // the phone remote is for phones; the TV sends to the phone without one
                    remember(d);
                    pending = true;
                    a.startActivity(new android.content.Intent(a, PhoneActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
                });
            } catch (Exception e) {
                MAIN.post(() -> Toast.makeText(a, "Starten fehlgeschlagen", Toast.LENGTH_LONG).show());
            }
        });
    }

    /** Takes over what plays on the other session: video continues in PlayerActivity, music in AudioPlayer, both at its position. */
    static void pull(PhoneActivity a, String sessionId, String deviceName) { pull(a, a.jf, sessionId, deviceName, m -> PhoneTrackMenu.say(a, m)); }

    static void pull(Activity a, Jf jf, String sessionId, String deviceName, java.util.function.Consumer<String> say) {
        say.accept("Lädt …");
        IO.execute(() -> {
            try {
                JSONArray arr = new JSONArray(jf.http("GET", "/Sessions?ControllableByUserId=" + jf.user(), null, 6000));
                JSONObject se = null;
                for (int i = 0; i < arr.length() && se == null; i++) if (sessionId.equals(arr.getJSONObject(i).optString("Id"))) se = arr.getJSONObject(i);
                JSONObject np = se == null ? null : se.optJSONObject("NowPlayingItem");
                if (np == null) { MAIN.post(() -> say.accept("Auf " + deviceName + " läuft nichts")); return; }
                if ("TvChannel".equals(np.optString("Type"))) { MAIN.post(() -> say.accept("Live-TV lässt sich nicht übernehmen")); return; }
                JSONObject ps = se.optJSONObject("PlayState");
                boolean paused = ps != null && ps.optBoolean("IsPaused");
                long ms = (ps == null ? 0 : ps.optLong("PositionTicks")) / 10_000L
                        + (paused ? 0 : Math.min(15_000L, Jf.ageMs(se.optString("LastPlaybackCheckIn", ""), System.currentTimeMillis() + Jf.serverSkew))); // a frozen TV must not push us minutes ahead
                final String id = np.optString("Id");
                final boolean video = "Video".equals(np.optString("MediaType"));
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                if (!video) {
                    JSONArray items = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&Ids=" + id + "&Fields=MediaSources,Genres,Chapters" + MusicApi.ART, null)).optJSONArray("Items");
                    if (items != null && items.length() > 0) tracks.add(AudioPlayer.Track.of(items.getJSONObject(0)));
                    if (tracks.isEmpty()) { MAIN.post(() -> say.accept("Titel nicht gefunden")); return; }
                }
                try { jf.http("POST", "/Sessions/" + sessionId + "/Playing/Stop", null, 6000); } catch (Exception ignored) { /* still take over here */ }
                final long fms = ms;
                MAIN.post(() -> {
                    if (video) PlayerActivity.play(a, id, fms * 10_000L);
                    else AudioPlayer.get(a, jf).playList(tracks, 0, false, fms);
                });
            } catch (Exception e) {
                MAIN.post(() -> say.accept("Übernehmen fehlgeschlagen"));
            }
        });
    }

    // ------------------------------------------------------------------ TV side (Activity + Nav instead of PhoneActivity)

    /** TV: asks for the other device (one = taken directly), runs `then` on it. needPlaying: only devices that play something. */
    private static void pickDevice(Activity a, Nav nav, Jf jf, boolean needPlaying, String title, java.util.function.Consumer<PhoneRemote.Dev> then) {
        Toast.makeText(a, "Lädt …", Toast.LENGTH_SHORT).show();
        IO.execute(() -> {
            try {
                List<PhoneRemote.Dev> all = PhoneRemote.devices(jf), devs = new ArrayList<>();
                for (PhoneRemote.Dev d : all) if (!needPlaying || (d.playing != null && !d.playing.isEmpty())) devs.add(d);
                MAIN.post(() -> {
                    if (a.isDestroyed()) return;
                    if (devs.isEmpty()) { Toast.makeText(a, needPlaying ? "Auf keinem Gerät läuft etwas." : "Kein Gerät gefunden. Fire Free muss dort geöffnet sein.", Toast.LENGTH_LONG).show(); return; }
                    if (devs.size() == 1) { then.accept(devs.get(0)); return; }
                    List<Overlays.Row> rows = new ArrayList<>();
                    rows.add(Overlays.Row.head(title));
                    for (PhoneRemote.Dev d : devs) rows.add(new Overlays.Row(d.name, needPlaying ? d.playing : null, () -> then.accept(d)));
                    nav.showOverlay(Overlays.menu(a, nav, rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
                });
            } catch (Exception e) { MAIN.post(() -> Toast.makeText(a, "Geräte nicht abrufbar", Toast.LENGTH_LONG).show()); }
        });
    }

    /** TV "Auf Handy weiter": this track and the next ones start on the other device at the same position, the TV pauses. */
    static void musicToPhone(Activity a, Nav nav, Jf jf, AudioPlayer ap) {
        AudioPlayer.Track cur = ap.current();
        if (cur == null) return;
        List<String> ids = new ArrayList<>();
        ids.add(cur.id());
        for (AudioPlayer.Track t : ap.upcoming()) { if (ids.size() >= 50) break; ids.add(t.id()); }
        final long ticks = ap.positionMs() * 10_000L;
        pickDevice(a, nav, jf, false, "Weiter auf …", d -> IO.execute(() -> {
            try {
                jf.http("POST", "/Sessions/" + d.id + "/Playing?playCommand=PlayNow&itemIds=" + android.text.TextUtils.join(",", ids) + "&startPositionTicks=" + Math.max(0, ticks), null, 8000);
                MAIN.post(() -> { ap.pause(); Toast.makeText(a, "Läuft jetzt auf " + d.name, Toast.LENGTH_SHORT).show(); });
            } catch (Exception e) { MAIN.post(() -> Toast.makeText(a, "Starten fehlgeschlagen", Toast.LENGTH_LONG).show()); }
        }));
    }

    /** TV "Vom Handy übernehmen": what plays on another device continues here at its position (video or music). */
    static void pullToTv(Activity a, Nav nav, Jf jf) {
        pickDevice(a, nav, jf, true, "Übernehmen von …", d -> pull(a, jf, d.id, d.name, m -> Toast.makeText(a, m, Toast.LENGTH_SHORT).show()));
    }
}
