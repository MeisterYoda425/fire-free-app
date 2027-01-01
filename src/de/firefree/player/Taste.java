package de.firefree.player;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TimeZone;

/** Android side of TasteLogic: the history file of the signed-in user, the weekly and time-of-day mix, the playlist rules. */
final class Taste {
    private Taste() {}

    private static TasteLogic.History hist;
    private static String histUser;
    private static final java.util.concurrent.ExecutorService IO = java.util.concurrent.Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-taste"); t.setDaemon(true); return t; });

    static long today() {
        long now = System.currentTimeMillis();
        return Math.floorDiv(now + TimeZone.getDefault().getOffset(now), 86_400_000L);
    }

    static int part() { return TasteLogic.part(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)); }

    private static File file(Jf jf, String user) { return new File(jf.ctx.getFilesDir(), "taste_" + user.replaceAll("[^A-Za-z0-9]", "") + ".tsv"); }

    static synchronized TasteLogic.History history(Jf jf) {
        String user = jf.user();
        if (hist != null && user.equals(histUser)) return hist;
        String s = "";
        try { s = Jf.read(file(jf, user)); } catch (Exception ignored) {}
        histUser = user;
        return hist = TasteLogic.History.parse(s);
    }

    /** A song left the player: `skipped` = pushed away within the first 30 s, else heard for a while. */
    static synchronized void note(Jf jf, String id, boolean skipped) {
        TasteLogic.History h = history(jf);
        if (skipped) h.skipped(id, today()); else h.played(id, today(), part());
        final String text = h.format();
        final File f = file(jf, histUser);
        IO.execute(() -> {
            File tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(text.getBytes("UTF-8")); }
            catch (Exception e) { return; }
            tmp.renameTo(f);
        });
    }

    static synchronized double skip(Jf jf, String id) { return history(jf).skip(id, today()); }

    static synchronized boolean holdBack(Jf jf, String id) { return TasteLogic.holdBack(id, history(jf).skip(id, today()), today()); }

    static synchronized double keep(Jf jf, String id) { return TasteLogic.keep(history(jf).skip(id, today())); }

    static synchronized List<String> top(Jf jf, int part, int n) { return history(jf).top(part, n); }

    static synchronized int plays(Jf jf, String id) { return history(jf).plays(id); }

    static synchronized long last(Jf jf, String id) { return history(jf).last(id); }

    // ------------------------------------------------------------------ library queries (blocking)

    /** From every music library: songs that exist only for the playlists count too (musicScope() is for the album lists). */
    static List<JSONObject> songs(MusicApi api, Jf jf, String query) throws Exception { // to choose from, without MediaSources: those cost the server most of its time; full() fetches them for the chosen few
        return once(api.list("/Items?userId=" + jf.user() + "&IncludeItemTypes=Audio&Recursive=true" + query + MusicApi.TRACKS));
    }

    /** The same song in two libraries has two ids: the first one stays. */
    static List<JSONObject> once(List<JSONObject> l) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<JSONObject> r = new ArrayList<>();
        for (JSONObject o : l) if (seen.add(SearchIndex.Net.songKey(o))) r.add(o);
        return r;
    }

    static List<JSONObject> byIds(MusicApi api, Jf jf, List<String> ids) throws Exception {
        Map<String, JSONObject> got = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 80)
            for (JSONObject o : api.list("/Items?userId=" + jf.user() + "&Ids=" + String.join(",", ids.subList(i, Math.min(ids.size(), i + 80))) + MusicApi.DETAILS)) got.put(o.optString("Id"), o);
        List<JSONObject> r = new ArrayList<>();
        for (String id : ids) if (got.containsKey(id)) r.add(got.get(id));
        return r;
    }

    /** The chosen songs with everything the player shows (quality, size). */
    static List<JSONObject> full(MusicApi api, Jf jf, List<JSONObject> l) throws Exception {
        List<String> ids = new ArrayList<>();
        for (JSONObject o : l) ids.add(o.optString("Id"));
        return byIds(api, jf, ids);
    }

    static String artist(JSONObject o) {
        String a = o.optString("AlbumArtist");
        JSONArray l = o.optJSONArray("Artists");
        return l != null && l.length() > 0 ? l.optString(0) : a;
    }

    static List<TasteLogic.Cand> cands(List<JSONObject> l) {
        List<TasteLogic.Cand> r = new ArrayList<>();
        for (JSONObject o : l) {
            List<String> g = new ArrayList<>();
            JSONArray a = o.optJSONArray("Genres");
            for (int i = 0; a != null && i < a.length(); i++) g.add(a.optString(i));
            r.add(new TasteLogic.Cand(o.optString("Id"), artist(o), g));
        }
        return r;
    }

    /** Favourites and the most played songs: what this user likes. */
    static List<JSONObject> liked(MusicApi api, Jf jf) throws Exception {
        List<JSONObject> l = songs(api, jf, "&Filters=IsFavorite&SortBy=Random&Limit=200");
        l.addAll(songs(api, jf, "&Filters=IsPlayed&SortBy=PlayCount&SortOrder=Descending&Limit=200"));
        return l;
    }

    static List<JSONObject> pick(List<JSONObject> from, java.util.function.ToDoubleFunction<TasteLogic.Cand> weight, int n, int perArtist, long seed) {
        from = once(from);
        Map<String, JSONObject> byId = new HashMap<>();
        for (JSONObject o : from) byId.put(o.optString("Id"), o);
        List<JSONObject> r = new ArrayList<>();
        for (String id : TasteLogic.pick(cands(from), weight, n, perArtist, new Random(seed))) r.add(byId.get(id));
        return r;
    }

    // ------------------------------------------------------------------ Mix der Woche, Mix zur Tageszeit

    /** kind "week", "day" or "calm": built once per week / time of day, then the same list. */
    static List<JSONObject> mix(MusicApi api, Jf jf, String kind) throws Exception {
        boolean week = "week".equals(kind);
        int part = part();
        long day = today();
        if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) < 5) day--; // the night belongs to the evening before
        String stamp = week ? String.valueOf(TasteLogic.week(today())) : day + ":" + part, key = "mix_" + kind + "_" + jf.user();
        String[] saved = jf.prefs.getString(key, "").split("\\|", 2);
        if (saved.length == 2 && saved[0].equals(stamp)) {
            List<JSONObject> l = byIds(api, jf, java.util.Arrays.asList(saved[1].split(",")));
            if (!l.isEmpty()) return l;
        }
        List<JSONObject> out = week ? weekly(api, jf, stamp.hashCode()) : "calm".equals(kind) ? quiet(api, jf, stamp.hashCode()) : daytime(api, jf, part, stamp.hashCode());
        StringBuilder ids = new StringBuilder();
        for (JSONObject o : out) ids.append(ids.length() == 0 ? "" : ",").append(o.optString("Id"));
        if (ids.length() > 0) jf.prefs.edit().putString(key, stamp + "|" + ids).apply();
        return full(api, jf, out);
    }

    /** Songs the user hardly knows (played once at most) by artists and genres they like. */
    private static List<JSONObject> weekly(MusicApi api, Jf jf, long seed) throws Exception {
        Map<String, Double> aff = TasteLogic.affinity(cands(liked(api, jf)));
        List<Map.Entry<String, Double>> artists = new ArrayList<>(aff.entrySet());
        artists.removeIf(e -> !e.getKey().startsWith("a:") || e.getKey().length() < 3);
        artists.sort((x, y) -> Double.compare(y.getValue(), x.getValue()));
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < Math.min(12, artists.size()); i++) names.append(names.length() == 0 ? "" : "%7C").append(TasteLogic.enc(artists.get(i).getKey().substring(2)));
        List<JSONObject> from = songs(api, jf, "&SortBy=Random&Limit=600");
        if (names.length() > 0) from.addAll(songs(api, jf, "&Artists=" + names + "&SortBy=Random&Limit=300"));
        from.removeIf(o -> { JSONObject u = o.optJSONObject("UserData"); return u != null && (u.optInt("PlayCount") > 1 || u.optBoolean("IsFavorite")); });
        return pick(from, c -> (.05 + Math.pow(TasteLogic.taste(aff, c), 2)) * keep(jf, c.id), 40, 3, seed);
    }

    /** What this device usually hears now, filled up with songs that fit; without a history the usual favourites lead. */
    private static List<JSONObject> daytime(MusicApi api, Jf jf, int part, long seed) throws Exception {
        List<JSONObject> own = byIds(api, jf, top(jf, part, 60));
        List<JSONObject> base = own.size() >= 5 ? own : liked(api, jf);
        Map<String, Double> aff = TasteLogic.affinity(cands(base));
        java.util.Set<String> known = new java.util.HashSet<>();
        for (JSONObject o : base) known.add(o.optString("Id"));
        List<JSONObject> from = new ArrayList<>(base);
        from.addAll(songs(api, jf, "&SortBy=Random&Limit=500"));
        return pick(from, c -> ((known.contains(c.id) ? 6 : .05) + Math.pow(TasteLogic.taste(aff, c), 2)) * keep(jf, c.id), 40, 4, seed);
    }

    /** Quiet songs, the liked ones first (the launcher's "Sonntagmorgen"). */
    private static List<JSONObject> quiet(MusicApi api, Jf jf, long seed) throws Exception {
        List<JSONObject> base = liked(api, jf), from = new ArrayList<>(base);
        Map<String, Double> aff = TasteLogic.affinity(cands(base));
        from.addAll(songs(api, jf, "&SortBy=Random&Limit=800"));
        from = JourneyLogic.calm(from, o -> JourneyLogic.energy(o.optString("Genres"), o.optInt("ProductionYear"))); // the list as text: only words in it are looked for
        return pick(from, c -> (.05 + Math.pow(TasteLogic.taste(aff, c), 2)) * keep(jf, c.id), 40, 4, seed);
    }

    // ------------------------------------------------------------------ automatic playlists (rules stay on this device)

    static List<TasteLogic.Rule> rules(Jf jf) { return TasteLogic.Rule.parse(jf.prefs.getString("smartlists_" + jf.user(), "")); }

    /** Adds the rule, replaces the one with its id, or with `delete` removes it. */
    static void saveRule(Jf jf, TasteLogic.Rule r, boolean delete) {
        List<TasteLogic.Rule> l = rules(jf);
        int at = l.size();
        for (int i = 0; i < l.size(); i++) if (l.get(i).id.equals(r.id)) at = i;
        if (at < l.size()) l.remove(at);
        if (!delete) l.add(at, r);
        StringBuilder b = new StringBuilder();
        for (TasteLogic.Rule x : l) b.append(x.line()).append('\n');
        jf.prefs.edit().putString("smartlists_" + jf.user(), b.toString()).apply();
    }

    /** The item that opens a rule like a mix page (id = "mix:" + query, MusicApi.pageJson). */
    static JSONObject ruleItem(TasteLogic.Rule r) {
        try {
            return new JSONObject().put("Id", "mix:" + r.query()).put("Name", r.name).put("Type", "Playlist").put("Mix", Math.floorMod(r.id.hashCode(), 12))
                    .put("Rule", r.id).put("Sub", r.describe());
        } catch (Exception e) { return new JSONObject(); }
    }
}
