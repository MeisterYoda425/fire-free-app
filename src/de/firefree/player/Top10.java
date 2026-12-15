package de.firefree.player;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Top 10 dieser Woche" from TMDB trending, reduced to what the own Jellyfin library has (matched by TMDB id). No UI, shared by TV and phone.
 * Key: pref `pref_tmdb_key` (Einstellungen) else Local.TMDB_KEY; none = no row. A key longer than 40 characters is a v4 read token
 * (Bearer header), else a v3 key (query parameter). The key and TMDB URLs are never logged. All calls block: off the UI thread.
 */
final class Top10 {
    private Top10() {}

    static final String PREF_KEY = "pref_tmdb_key";
    static final int MIN_HITS = 3, MAX = 10, PAGES = 3;
    static final long INDEX_TTL = 24L * 3600_000, ROW_TTL = 6L * 3600_000;

    /** Row cache key (Jf.cacheFile): movies / series. */
    static String rowKey(boolean movie) { return movie ? "top10m" : "top10s"; }

    static String key(Jf jf) {
        String k = jf.prefs.getString(PREF_KEY, "");
        k = k == null ? "" : k.trim();
        if (k.isEmpty() && Local.TMDB_KEY != null) k = Local.TMDB_KEY.trim();
        return k;
    }

    /** key() after syncing with the account (network: background threads only). */
    static String syncedKey(Jf jf) {
        String k = jf.prefs.getString(PREF_KEY, "");
        k = k == null ? "" : k.trim();
        try { k = syncKey(jf, k); } catch (Exception e) { android.util.Log.w("fftop10", "key sync failed"); } // never the key
        return k.isEmpty() ? key(jf) : k;
    }

    /** The key entered on one device is kept in the user's Jellyfin display preferences, so the TV gets the phone's key without typing.
     *  Upload when the local key differs from what was synced last; download when none is set here (at most every 6 h). Blocking. */
    private static String syncKey(Jf jf, String local) throws Exception {
        String path = "/DisplayPreferences/firefree?userId=" + jf.user() + "&client=firefree";
        String synced = jf.prefs.getString("pref_tmdb_synced", "");
        String mark = Integer.toHexString(local.hashCode());
        if (!local.isEmpty() && mark.equals(synced)) return local;
        if (local.isEmpty() && System.currentTimeMillis() - jf.prefs.getLong("pref_tmdb_pulled", 0) < ROW_TTL) return local;
        JSONObject dp;
        try { dp = new JSONObject(jf.http("GET", path, null)); } catch (Exception e) { dp = new JSONObject().put("Id", "firefree").put("Client", "firefree"); }
        JSONObject cp = dp.optJSONObject("CustomPrefs");
        if (cp == null) { cp = new JSONObject(); dp.put("CustomPrefs", cp); }
        if (local.isEmpty()) {
            jf.prefs.edit().putLong("pref_tmdb_pulled", System.currentTimeMillis()).apply();
            String remote = cp.optString("tmdbKey", "").trim();
            if (remote.isEmpty()) return local;
            jf.prefs.edit().putString(PREF_KEY, remote).putString("pref_tmdb_synced", Integer.toHexString(remote.hashCode())).apply();
            android.util.Log.i("fftop10", "key taken from account");
            return remote;
        }
        cp.put("tmdbKey", local);
        if (!dp.has("Id")) dp.put("Id", "firefree");
        if (!dp.has("Client")) dp.put("Client", "firefree");
        jf.http("POST", path, dp.toString());
        jf.prefs.edit().putString("pref_tmdb_synced", mark).apply();
        android.util.Log.i("fftop10", "key saved to account");
        return local;
    }

    // ---------------------------------------------------------------- pure logic

    /** TMDB ranking order -> library items: keeps the TMDB order, drops ids the library lacks and repeats, at most `max`. */
    static <T> List<T> match(List<String> tmdbOrder, Map<String, T> library, int max) {
        List<T> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String id : tmdbOrder) {
            T t = library.get(id);
            if (t == null || !seen.add(id)) continue;
            out.add(t);
            if (out.size() >= max) break;
        }
        return out;
    }

    // ---------------------------------------------------------------- network

    /**
     * The row as Jellyfin-style JSON ({"Items":[...]}), at most 10 titles in TMDB order; {"Items":[]} when there is no key or fewer
     * than 3 titles are in the library. Served from the cache file for 6 h.
     */
    static String row(Jf jf, boolean movie) throws Exception {
        File cache = jf.cacheFile(rowKey(movie));
        String tk = syncedKey(jf);
        if (tk.isEmpty()) return empty();
        try {
            JSONObject c = new JSONObject(Jf.read(cache));
            if (System.currentTimeMillis() - c.optLong("FfTs") < ROW_TTL && c.optString("FfKey").equals(Integer.toHexString(tk.hashCode()))) return c.toString();
        } catch (Exception ignored) {}
        Map<String, String> lib = index(jf, movie);
        List<String> ids = new ArrayList<>();
        List<String> found = new ArrayList<>();
        for (int page = 1; page <= PAGES && found.size() < MAX; page++) {
            ids.clear();
            JSONArray rs = new JSONObject(tmdb(tk, "/trending/" + (movie ? "movie" : "tv") + "/week?language=de-DE&page=" + page)).optJSONArray("results");
            for (int i = 0; rs != null && i < rs.length(); i++) ids.add(String.valueOf(rs.getJSONObject(i).optLong("id")));
            for (String id : match(ids, lib, MAX)) if (!found.contains(lib.get(id))) found.add(lib.get(id));
            if (rs == null || rs.length() == 0) break;
        }
        // match() ran per page, so the page order is kept: pages are consecutive ranks
        if (found.size() > MAX) found = found.subList(0, MAX);
        int trending = found.size();
        if (found.size() < MAX) { // a home library rarely has this week's new releases: fill up with its own titles by today's TMDB popularity
            Map<String, Double> pop = popularity(jf, tk, movie, lib.keySet());
            Map<String, Double> byJf = new HashMap<>();
            for (Map.Entry<String, Double> e : pop.entrySet()) if (lib.containsKey(e.getKey())) byJf.put(lib.get(e.getKey()), e.getValue());
            found = rank(found, byJf, MAX);
        }
        android.util.Log.i("fftop10", (movie ? "movie" : "tv") + ": library " + lib.size() + " with TMDB id, trending " + trending + ", row " + found.size()); // counts only, never the key
        if (found.size() < MIN_HITS) return empty();
        JSONArray all = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&Ids=" + join(found) + Jf.FIELDS, null)).optJSONArray("Items");
        Map<String, JSONObject> byId = new HashMap<>();
        for (int i = 0; all != null && i < all.length(); i++) byId.put(all.getJSONObject(i).optString("Id"), all.getJSONObject(i));
        JSONArray items = new JSONArray();
        for (String id : found) if (byId.containsKey(id)) items.put(byId.get(id));
        if (items.length() < MIN_HITS) return empty();
        JSONObject out = new JSONObject().put("Items", items).put("FfTs", System.currentTimeMillis()).put("FfKey", Integer.toHexString(tk.hashCode()));
        Jf.write(cache, out.toString());
        return out.toString();
    }

    /** Trending hits first (their order), then the rest of the library by TMDB popularity, highest first; no repeats, at most `max`. */
    static List<String> rank(List<String> trendingHits, Map<String, Double> popularity, int max) {
        List<String> out = new ArrayList<>();
        for (String id : trendingHits) if (out.size() < max && !out.contains(id)) out.add(id);
        List<Map.Entry<String, Double>> rest = new ArrayList<>(popularity.entrySet());
        rest.sort((x, y) -> Double.compare(y.getValue(), x.getValue()));
        for (Map.Entry<String, Double> e : rest) if (out.size() < max && !out.contains(e.getKey())) out.add(e.getKey());
        return out;
    }

    /** TMDB id -> today's TMDB popularity for the library's titles; cached 24 h, only missing ids are asked (6 at a time, 25 s overall). */
    private static Map<String, Double> popularity(Jf jf, String tk, boolean movie, Set<String> ids) throws Exception {
        File f = jf.cacheFile("top10pop_" + (movie ? "m" : "s"));
        Map<String, Double> m = new java.util.concurrent.ConcurrentHashMap<>();
        try {
            JSONObject c = new JSONObject(Jf.read(f));
            if (System.currentTimeMillis() - c.optLong("FfTs") < INDEX_TTL) {
                JSONObject map = c.getJSONObject("p");
                java.util.Iterator<String> it = map.keys();
                while (it.hasNext()) { String k = it.next(); m.put(k, map.getDouble(k)); }
            }
        } catch (Exception ignored) {}
        List<String> missing = new ArrayList<>();
        for (String id : ids) if (!m.containsKey(id)) missing.add(id);
        if (!missing.isEmpty()) {
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(6);
            for (String id : missing) pool.execute(() -> {
                try { m.put(id, new JSONObject(tmdb(tk, "/" + (movie ? "movie" : "tv") + "/" + id + "?language=de-DE")).optDouble("popularity", 0)); }
                catch (Exception ignored) {} // a removed TMDB entry just has no rank
            });
            pool.shutdown();
            pool.awaitTermination(25, java.util.concurrent.TimeUnit.SECONDS);
            pool.shutdownNow();
            JSONObject map = new JSONObject();
            for (Map.Entry<String, Double> e : m.entrySet()) map.put(e.getKey(), e.getValue());
            Jf.write(f, new JSONObject().put("FfTs", System.currentTimeMillis()).put("p", map).toString());
        }
        return m;
    }

    private static String empty() { return "{\"Items\":[]}"; }

    private static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) { if (b.length() > 0) b.append(','); b.append(s); }
        return b.toString();
    }

    /** TMDB id -> Jellyfin id of every title of the library that has a TMDB id (cached 24 h, light query without pictures). */
    private static Map<String, String> index(Jf jf, boolean movie) throws Exception {
        File f = jf.cacheFile("top10idx_" + (movie ? "m" : "s"));
        Map<String, String> m = new HashMap<>();
        try {
            JSONObject c = new JSONObject(Jf.read(f));
            if (System.currentTimeMillis() - c.optLong("FfTs") < INDEX_TTL) {
                JSONObject map = c.getJSONObject("m");
                java.util.Iterator<String> it = map.keys();
                while (it.hasNext()) { String k = it.next(); m.put(k, map.getString(k)); }
                return m;
            }
        } catch (Exception ignored) {}
        JSONArray a = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&IncludeItemTypes=" + (movie ? "Movie" : "Series")
                + "&Recursive=true&Fields=ProviderIds&HasTmdbId=true&EnableImages=false&EnableUserData=false", null, 30000)).optJSONArray("Items");
        JSONObject map = new JSONObject();
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i), p = o.optJSONObject("ProviderIds");
            String t = p == null ? "" : p.optString("Tmdb", "");
            if (!t.isEmpty()) { m.put(t, o.optString("Id")); map.put(t, o.optString("Id")); }
        }
        Jf.write(f, new JSONObject().put("FfTs", System.currentTimeMillis()).put("m", map).toString());
        return m;
    }

    private static String tmdb(String key, String path) throws Exception {
        boolean bearer = key.length() > 40;
        String url = "https://api.themoviedb.org/3" + path + (bearer ? "" : "&api_key=" + java.net.URLEncoder.encode(key, "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(10000);
        c.setRequestProperty("Accept", "application/json");
        if (bearer) c.setRequestProperty("Authorization", "Bearer " + key);
        int code = c.getResponseCode();
        if (code != 200) throw new Exception("TMDB " + code); // no URL in the message: it may carry the key
        try (java.io.InputStream in = c.getInputStream()) { return new String(Jf.readAll(in), StandardCharsets.UTF_8); }
    }

    // ---------------------------------------------------------------- self-test (java -ea)

    public static void main(String[] args) {
        Map<String, String> lib = new HashMap<>();
        lib.put("11", "A"); lib.put("22", "B"); lib.put("33", "C"); lib.put("44", "D");
        List<String> tm = new ArrayList<>(java.util.Arrays.asList("99", "33", "11", "33", "55", "44", "22"));
        List<String> r = match(tm, lib, 10);
        assert r.equals(java.util.Arrays.asList("C", "A", "D", "B")) : r; // TMDB order, no duplicates, unknown dropped
        assert match(tm, lib, 2).equals(java.util.Arrays.asList("C", "A"));
        assert match(new ArrayList<String>(), lib, 10).isEmpty();
        Map<String, Double> pop = new HashMap<>();
        pop.put("A", 5.0); pop.put("B", 50.0); pop.put("C", 20.0); pop.put("D", 1.0);
        assert rank(java.util.Arrays.asList("D"), pop, 10).equals(java.util.Arrays.asList("D", "B", "C", "A")) : "trending first, then by popularity";
        assert rank(new ArrayList<String>(), pop, 2).equals(java.util.Arrays.asList("B", "C"));
        System.out.println("Top10 OK");
    }
}
