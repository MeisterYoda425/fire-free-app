package de.firefree.player;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Server actions and extra start-page rows of the browsing screens, shared by TV and phone: take a title out of "Weiterschauen",
 * "Später ansehen" (the Jellyfin "Likes" flag: unlike the playlist it works for series, needs no entry ids and does not clutter the
 * Playlists tab) and the rows "later" and "newEps" ("Neu in deinen Serien"). Network calls: call from a worker thread.
 */
final class Browse {
    private Browse() {}

    static final String LATER = "later", NEW_EPS = "newEps", STALE = "stale";

    /** A home row with too little in it is hidden (one lone card looks broken); the personal rows show even a single item. */
    static boolean sparse(String key, int n) { return n == 0 || n < 3 && !("resume".equals(key) || LATER.equals(key) || STALE.equals(key) || "fav".equals(key)); }

    /** True for the keys fetch() serves. */
    static boolean isExtra(String key) { return LATER.equals(key) || NEW_EPS.equals(key) || STALE.equals(key); }

    /** Row JSON of an extra key (also written to the row cache so cachedRow() works), or null for any other key. */
    static String fetch(Jf jf, String key) throws Exception {
        String json;
        if (STALE.equals(key)) return PhoneNextUp.stale(jf);
        if (LATER.equals(key)) {
            json = jf.http("GET", "/Items?userId=" + jf.user() + "&Filters=Likes&IncludeItemTypes=Movie,Series&Recursive=true&SortBy=DateCreated&SortOrder=Descending&Limit=30" + Jf.FIELDS, null);
        } else if (NEW_EPS.equals(key)) {
            json = newEpisodes(jf, played(jf));
        } else return null;
        try { JSONObject o = new JSONObject(json); if (o.optJSONArray("Items") != null) Jf.write(jf.cacheFile(key), json); } catch (Exception ignored) {}
        return json;
    }

    static final int PLAYED = 150;

    /** The episodes watched last, newest first. */
    static JSONArray played(Jf jf) throws Exception {
        return new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&IncludeItemTypes=Episode&Recursive=true&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Descending&Limit=" + PLAYED + "&EnableImages=false", null)).optJSONArray("Items");
    }

    /** Newest unwatched episode of each series the user has watched something of (newest first, one per series, at most 16). */
    static String newEpisodes(Jf jf, JSONArray played) throws Exception {
        Set<String> started = new LinkedHashSet<>();
        for (int i = 0; played != null && i < played.length(); i++) {
            String sid = played.getJSONObject(i).optString("SeriesId");
            if (!sid.isEmpty()) started.add(sid);
        }
        JSONArray out = new JSONArray();
        if (started.isEmpty()) return new JSONObject().put("Items", out).toString();
        JSONArray fresh = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&IncludeItemTypes=Episode&Recursive=true&Filters=IsUnplayed&SortBy=DateCreated&SortOrder=Descending&Limit=120" + Jf.FIELDS.replace("&Fields=", "&Fields=DateCreated,"), null)).optJSONArray("Items");
        Set<String> done = new HashSet<>();
        for (int i = 0; fresh != null && i < fresh.length() && out.length() < 16; i++) {
            JSONObject e = fresh.getJSONObject(i);
            String sid = e.optString("SeriesId");
            if (!started.contains(sid) || !done.add(sid)) continue;
            JSONObject ud = e.optJSONObject("UserData");
            if (ud != null && ud.optLong("PlaybackPositionTicks") > 0) continue; // already in "Weiterschauen"
            out.put(e);
        }
        return new JSONObject().put("Items", out).toString();
    }

    // ---- Weiterschauen

    /** Takes a title out of "Weiterschauen" (resume position 0). */
    static void clearProgress(Jf jf, String id) throws Exception {
        String body = "{\"PlaybackPositionTicks\":0}";
        try { jf.http("POST", "/UserItems/" + id + "/UserData?userId=" + jf.user(), body); }
        catch (Exception first) { jf.http("POST", "/Users/" + jf.user() + "/Items/" + id + "/UserData", body); }
        PhoneNextUp.changed();
    }

    // ---- Später ansehen

    /** The item that carries the flag: a series for an episode. */
    static String laterId(Jf.Item it) { return it.isEpisode() && it.seriesId != null ? it.seriesId : it.id; }

    /** True if `id` is in the cached "Später ansehen" row (the row is refreshed after every change). */
    static boolean isLater(Jf jf, String id) {
        try {
            JSONArray a = new JSONObject(Jf.read(jf.cacheFile(LATER))).optJSONArray("Items");
            for (int i = 0; a != null && i < a.length(); i++) if (id.equals(a.getJSONObject(i).optString("Id"))) return true;
        } catch (Exception ignored) {}
        return false;
    }

    /** Sets or clears the flag, then refreshes the cached row. */
    static void setLater(Jf jf, String id, boolean on) throws Exception {
        String q = "/" + "UserItems/" + id + "/Rating?userId=" + jf.user();
        String m = on ? "POST" : "DELETE";
        try { jf.http(m, q + (on ? "&likes=true" : ""), null); }
        catch (Exception first) { jf.http(m, "/Users/" + jf.user() + "/Items/" + id + "/Rating" + (on ? "?likes=true" : ""), null); }
        // the cached row may be empty (Jf's cacheable rule is not used here): write what the server says now
        try { fetch(jf, LATER); } catch (Exception ignored) {}
    }

    // ---- whole-season / series watched

    /** Marks every episode of a season as watched (or not): the flag on the season item covers its episodes. */
    static void setSeasonPlayed(Jf jf, String seasonId, boolean on) throws Exception { jf.setPlayed(seasonId, on); }

    /** True if the list holds an item with this id. */
    static boolean has(List<Jf.Item> l, String id) {
        for (Jf.Item i : l) if (i.id.equals(id)) return true;
        return false;
    }
}
