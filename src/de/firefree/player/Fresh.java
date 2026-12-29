package de.firefree.player;

import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** "Neu von deinen Künstlern": releases of the last 60 days by the artists heard most, once a week from Deezer. Only the artist's name goes there. */
final class Fresh {
    static final String ON = "freshMusic";
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static boolean busy;
    private static long tried;

    private Fresh() {}

    static JSONArray get(String path) throws Exception {
        JSONArray a = new JSONObject(Podcasts.get("https://api.deezer.com/" + path)).optJSONArray("data");
        if (a == null) throw new java.io.IOException("deezer"); // errors come as a normal answer, also "too many questions"
        return a;
    }

    static List<FitLogic.Fan> fans(String name) throws Exception {
        List<FitLogic.Fan> l = new ArrayList<>();
        JSONArray a = get("search/artist?limit=10&q=" + Uri.encode(name));
        for (int i = 0; i < a.length(); i++) l.add(new FitLogic.Fan(a.getJSONObject(i).optLong("id"), a.getJSONObject(i).optString("name"), a.getJSONObject(i).optLong("nb_fan")));
        return l;
    }

    private static String key(String user) { return "fresh_" + user; }

    private static JSONObject stored(Jf jf, String user) {
        try { return new JSONObject(jf.prefs.getString(key(user), "{}")); } catch (Exception e) { return new JSONObject(); }
    }

    /** `show` gets the stored list, and the new one when a week is over. On the main thread; an empty list = no row. */
    static void load(Jf jf, MusicApi api, java.util.function.Consumer<List<FitLogic.Release>> show) {
        if (!jf.prefs.getBoolean(ON, true) || !jf.connected()) { show.accept(new ArrayList<>()); return; }
        String user = jf.user();
        Thread t = new Thread(() -> {
            list(jf, api, user, show);
            if (refresh(jf, api, user, show)) list(jf, api, user, show);
        }, "ff-fresh");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void list(Jf jf, MusicApi api, String user, java.util.function.Consumer<List<FitLogic.Release>> show) {
        try {
            JSONArray a = stored(jf, user).optJSONArray("list");
            List<FitLogic.Release> l = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            Set<String> names = new LinkedHashSet<>();
            String from = FitLogic.isoDay(Taste.today() - 60);
            for (int i = 0; a != null && i < a.length(); i++) {
                FitLogic.Release r = read(a.getJSONObject(i), a.getJSONObject(i).optString("artist"));
                if (r.date.compareTo(from) > 0 && seen.add(r.id)) { l.add(r); names.add(Uri.encode(r.artist)); }
            }
            if (l.isEmpty()) return;
            l.sort((x, y) -> y.date.compareTo(x.date));
            List<JSONObject> own = new ArrayList<>();
            try { own = api.list("/Items?userId=" + user + "&Recursive=true&EnableImages=false&EnableUserData=false&IncludeItemTypes=MusicAlbum,Audio&Artists=" + String.join("%7C", names)); } catch (Exception e) { /* then nothing is marked as owned */ }
            for (FitLogic.Release r : l) r.mine = own(r, own);
            UI.post(() -> { if (user.equals(jf.user())) show.accept(l); });
        } catch (Exception e) { android.util.Log.w("FireFree", "fresh: " + e.getClass().getSimpleName()); }
    }

    /** The album of the own library that holds this release, or "". A single may be a song of an album. */
    private static String own(FitLogic.Release r, List<JSONObject> own) {
        String t = FitLogic.title(r.name), a = FitLogic.plain(r.artist), song = "";
        if (t.isEmpty()) return "";
        for (JSONObject o : own) {
            if (!FitLogic.title(o.optString("Name")).equals(t)) continue;
            boolean by = FitLogic.plain(o.optString("AlbumArtist")).equals(a);
            JSONArray l = o.optJSONArray("Artists");
            for (int i = 0; l != null && i < l.length(); i++) by |= FitLogic.plain(l.optString(i)).equals(a);
            if (!by) continue;
            if ("MusicAlbum".equals(o.optString("Type"))) return o.optString("Id");
            if (song.isEmpty() && !r.kind.equals("album")) song = o.optString("AlbumId");
        }
        return song;
    }

    private static FitLogic.Release read(JSONObject o, String artist) {
        FitLogic.Release r = FitLogic.Release.of(o.optLong("id"), o.optString("title"), o.optString("release_date"), o.optString("record_type"));
        r.artist = artist;
        r.pic = FitLogic.picture(o.optString("cover_medium"));
        return r;
    }

    private static JSONObject write(FitLogic.Release r) throws Exception {
        return new JSONObject().put("id", r.id).put("title", r.name).put("release_date", r.date).put("record_type", r.kind).put("cover_medium", r.pic).put("artist", r.artist);
    }

    /** True = there is a new list. */
    private static boolean refresh(Jf jf, MusicApi api, String user, java.util.function.Consumer<List<FitLogic.Release>> show) {
        JSONObject old = stored(jf, user);
        long week = FitLogic.friday(Taste.today());
        synchronized (Fresh.class) {
            long now = System.currentTimeMillis();
            if (busy || old.optLong("week") == week || Math.abs(now - tried) < 3_600_000) return false;
            busy = true;
            tried = now;
        }
        try {
            Map<String, Integer> plays = new HashMap<>();
            for (JSONObject o : api.list("/Items?userId=" + user + "&IncludeItemTypes=Audio&Recursive=true&Filters=IsPlayed&SortBy=PlayCount&SortOrder=Descending&Limit=500&EnableImages=false")) {
                JSONObject u = o.optJSONObject("UserData");
                if (!Taste.artist(o).isEmpty()) plays.merge(Taste.artist(o), u == null ? 0 : u.optInt("PlayCount"), Integer::sum);
            }
            List<String> top = new ArrayList<>(plays.keySet());
            top.sort((a, b) -> plays.get(b) - plays.get(a));
            JSONObject had = old.optJSONObject("ids"), ids = new JSONObject();
            JSONArray list = new JSONArray(), before = old.optJSONArray("list");
            int bad = 0;
            for (String name : top.subList(0, Math.min(30, top.size()))) {
                if (!user.equals(jf.user()) || !jf.prefs.getBoolean(ON, true)) return false;
                try {
                    long id = had != null && had.has(name) ? had.optLong(name) : FitLogic.sameArtist(name, fans(name));
                    List<FitLogic.Release> all = new ArrayList<>();
                    JSONArray a = id == 0 ? new JSONArray() : get("artist/" + id + "/albums?limit=1000");
                    for (int i = 0; i < a.length(); i++) all.add(read(a.getJSONObject(i), name));
                    for (FitLogic.Release r : FitLogic.releases(all, Taste.today())) list.put(write(r));
                    ids.put(name, id);
                } catch (Exception e) {
                    if (++bad > 2) return false; // Deezer is away: the old list stays, next try in an hour
                    for (int i = 0; before != null && i < before.length(); i++) if (name.equals(before.optJSONObject(i).optString("artist"))) list.put(before.opt(i));
                }
                if (before == null && ids.length() % 8 == 0 && list.length() > 0) { // the very first time: show what is there instead of nothing for a minute
                    jf.prefs.edit().putString(key(user), new JSONObject().put("ids", ids).put("list", list).toString()).apply();
                    list(jf, api, user, show);
                }
                Thread.sleep(500);
            }
            jf.prefs.edit().putString(key(user), new JSONObject().put("week", week).put("ids", ids).put("list", list).toString()).apply();
            return true;
        } catch (Exception e) { return false; } finally { synchronized (Fresh.class) { busy = false; } }
    }

    static boolean same(List<FitLogic.Release> a, List<FitLogic.Release> b) {
        boolean s = a.size() == b.size();
        for (int i = 0; s && i < a.size(); i++) s = a.get(i).id == b.get(i).id && a.get(i).mine.equals(b.get(i).mine);
        return s;
    }

    /** The album of the own library, as the album page wants it. */
    static JSONObject album(FitLogic.Release r) {
        try { return new JSONObject().put("Id", r.mine).put("Type", "MusicAlbum").put("Name", r.name).put("AlbumArtist", r.artist); } catch (org.json.JSONException e) { return new JSONObject(); }
    }

    static String line(FitLogic.Release r) {
        if (!r.mine.isEmpty()) return "In deiner Sammlung";
        String[] m = {"Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"};
        return (r.kind.equals("album") ? "Album" : r.kind.equals("ep") ? "EP" : "Single") + " · " + Integer.parseInt(r.date.substring(8, 10)) + ". " + m[Integer.parseInt(r.date.substring(5, 7)) - 1];
    }

    // ------------------------------------------------------------------ 30 seconds of a release; the music waits and goes on afterwards

    private static MediaPlayer mp;
    private static AudioPlayer waits; // paused by us
    private static long playing;      // id, 0 = none
    private static int turn;
    private static TextView note;
    private static CharSequence was;
    private static AudioPlayer heard;
    private static final AudioPlayer.Listener OTHER = what -> { if (heard != null && heard.playing()) stop(false); };

    /** On the main thread. OK / tap on the one that plays ends it. */
    static void sample(FitLogic.Release r, AudioPlayer ap, TextView state) {
        boolean same = playing == r.id;
        AudioPlayer held = waits;
        stop(same);
        if (same) return;
        waits = held; // from one to the next the music stays still
        playing = r.id;
        note = state;
        was = state.getText();
        state.setText("Hörprobe lädt …");
        int me = ++turn;
        new Thread(() -> {
            String url = null;
            try { // asked each time: these addresses run out
                JSONArray a = get("album/" + r.id + "/tracks?limit=10");
                for (int i = 0; i < a.length() && url == null; i++) if (a.getJSONObject(i).optString("preview").startsWith("https://")) url = a.getJSONObject(i).optString("preview");
            } catch (Exception e) { url = null; }
            String u = url;
            UI.post(() -> { if (me == turn) start(u, ap, me); });
        }, "ff-sample").start();
    }

    private static void start(String url, AudioPlayer ap, int me) {
        if (url == null) { none(); return; }
        MediaPlayer p = mp = new MediaPlayer();
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            p.setDataSource(url);
            p.setOnPreparedListener(x -> {
                if (me != turn) return;
                if (ap.playing()) { waits = ap; ap.pause(); }
                heard = ap;
                ap.addListener(OTHER);
                x.start();
                note.setText("Hörprobe läuft");
            });
            p.setOnCompletionListener(x -> { if (me == turn) stop(true); });
            p.setOnErrorListener((x, a, b) -> { if (me == turn) none(); return true; });
            p.prepareAsync();
        } catch (Exception e) { none(); }
    }

    private static void none() {
        TextView n = note;
        stop(true);
        if (n != null) android.widget.Toast.makeText(n.getContext(), "Keine Hörprobe verfügbar.", android.widget.Toast.LENGTH_SHORT).show();
    }

    /** `back`: the music that was interrupted goes on. */
    static void stop(boolean back) {
        turn++;
        playing = 0;
        if (heard != null) heard.removeListener(OTHER);
        heard = null;
        if (mp != null) mp.release();
        mp = null;
        if (note != null) note.setText(was);
        note = null;
        AudioPlayer w = waits;
        waits = null;
        if (back && w != null && w.hasTrack() && !w.playing()) w.play();
    }
}
