package de.firefree.player;

import android.net.Uri;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/** A playlist's flowing order and the songs that fit it (rules: FitLogic). TV and phone. */
final class Fits {
    static final int LEAST = 5, SHOW = 10; // songs in a playlist before anything is proposed; how many
    private static final String FLOW = "flow_of_";
    private static final Map<String, FitLogic.Beat> BEATS = new ConcurrentHashMap<>(); // measurements of this session

    private Fits() {}

    // ------------------------------------------------------------------ flowing order: on this device only, the server keeps its own

    static boolean flows(Jf jf, String id) { return jf.prefs.getBoolean(FLOW + id, false); }

    /** A flowing order and shuffle contradict each other: choosing the flowing order turns shuffle off. */
    static void flows(Jf jf, AudioPlayer ap, String id, boolean on) {
        jf.prefs.edit().putBoolean(FLOW + id, on).apply();
        for (int i = 0; on && i < 3 && ap.listMode(id) != 0; i++) ap.cycleListMode(id, s -> {});
    }

    /** Measured tempo of a song, 0 = not known (measure() first). */
    static double bpm(String id) { FitLogic.Beat b = BEATS.get(id); return b == null ? 0 : b.bpm; }

    /** Fetches what is not known yet. Blocking. */
    static void measure(Jf jf, List<AudioPlayer.Track> l) {
        List<String> ids = new ArrayList<>();
        for (AudioPlayer.Track t : l) if (!BEATS.containsKey(t.id()) && !ids.contains(t.id())) ids.add(t.id());
        HomeNet net = HomeNet.of(jf);
        for (int i = 0; i < ids.size(); i += 100) try {
            JSONObject o = new JSONObject(new String(net.call("/api/takt?ids=" + String.join(",", ids.subList(i, Math.min(ids.size(), i + 100))), null, 8000, 2_000_000), "UTF-8")).optJSONObject("lieder");
            for (java.util.Iterator<String> k = o == null ? java.util.Collections.<String>emptyIterator() : o.keys(); k.hasNext(); ) {
                String id = k.next();
                JSONObject m = o.optJSONObject(id), key = m == null ? null : m.optJSONObject("tonart");
                if (m != null && "fertig".equals(m.optString("status"))) BEATS.put(id, new FitLogic.Beat(m.optDouble("bpm", 0), key == null ? null : key.optString("camelot")));
            }
        } catch (Exception e) { return; } // no service: what is known has to do
    }

    /** null = too few songs are measured. */
    static List<AudioPlayer.Track> flowing(List<AudioPlayer.Track> l) { return FitLogic.flowing(l, t -> BEATS.get(t.id())); }

    // ------------------------------------------------------------------ "Passt dazu"

    private static List<FitLogic.Song> songs(List<JSONObject> l) {
        List<FitLogic.Song> r = new ArrayList<>();
        List<TasteLogic.Cand> c = Taste.cands(l);
        for (int i = 0; i < l.size(); i++) r.add(new FitLogic.Song(c.get(i).id, c.get(i).artist, c.get(i).genres, l.get(i).optString("Name")));
        return r;
    }

    private static String any(String key, Collection<String> l) {
        List<String> e = new ArrayList<>();
        for (String s : l) e.add(Uri.encode(s));
        return "&" + key + "=" + String.join("%7C", e) + "&SortBy=Random&Limit=300";
    }

    /** Songs of the own library for this playlist. Blocking. */
    static List<AudioPlayer.Track> find(Jf jf, MusicApi api, List<AudioPlayer.Track> list) throws Exception {
        List<JSONObject> in = new ArrayList<>();
        for (AudioPlayer.Track t : list) if (t.raw != null && "Audio".equals(t.raw.optString("Type"))) in.add(t.raw);
        List<AudioPlayer.Track> out = new ArrayList<>();
        if (in.size() < LEAST) return out;
        List<FitLogic.Song> own = songs(in);
        Map<String, Double> aff = TasteLogic.affinity(new ArrayList<TasteLogic.Cand>(own));
        List<String> kin = jf.prefs.getBoolean(Fresh.ON, true) ? kin(jf, api, FitLogic.most(aff, "a:", 3)) : new ArrayList<>();
        List<String> artists = FitLogic.most(aff, "a:", 20), genres = FitLogic.most(aff, "g:", 4);
        artists.addAll(kin.size() > 20 ? kin.subList(0, 20) : kin);
        List<JSONObject> pool = new ArrayList<>();
        if (!artists.isEmpty()) pool.addAll(Taste.songs(api, jf, any("Artists", artists)));
        if (!genres.isEmpty()) pool.addAll(Taste.songs(api, jf, any("Genres", genres)));
        Map<String, JSONObject> by = new HashMap<>();
        for (JSONObject o : pool) by.put(o.optString("Id"), o);
        for (String id : FitLogic.fitting(own, songs(pool), kin, id -> Taste.skip(jf, id), SHOW, new Random())) out.add(AudioPlayer.Track.of(by.get(id)));
        return out;
    }

    private static final Map<String, List<String>> KIN = new ConcurrentHashMap<>();

    /** Artists of the own library that Deezer calls similar. Only names the library has: Jellyfin would create the others. */
    private static List<String> kin(Jf jf, MusicApi api, List<String> names) {
        List<String> said = new ArrayList<>();
        try {
            for (String n : names) {
                if (!KIN.containsKey(n)) {
                    long id = FitLogic.sameArtist(n, Fresh.fans(n));
                    List<String> l = new ArrayList<>();
                    JSONArray a = id == 0 ? new JSONArray() : Fresh.get("artist/" + id + "/related?limit=50");
                    for (int i = 0; i < a.length(); i++) l.add(a.getJSONObject(i).optString("name"));
                    KIN.put(n, l);
                }
                said.addAll(KIN.get(n));
            }
        } catch (Exception e) { /* Deezer is away: artists and genres of the list have to do */ }
        if (said.isEmpty()) return said;
        List<String> lib = new ArrayList<>();
        try { for (JSONObject o : api.list("/Artists?userId=" + jf.user() + "&EnableUserData=false&EnableImages=false&Limit=8000")) lib.add(o.optString("Name")); } catch (Exception e) { return lib; }
        return TasteLogic.known(said, lib);
    }
}
