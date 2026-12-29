package de.firefree.player;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** "Nächster Film": the film after this one in its collection. Jellyfin cannot say which collections hold a film, so all of them are read once a day. */
final class FilmSeries {
    private FilmSeries() {}

    private static final long KEEP_MS = 86_400_000L;

    /** The next film (see PlayerLogic.filmAfter), or null; above the age limit of child mode = null. Worker thread. */
    static Jf.Item after(Jf jf, String filmId) {
        try {
            String next = PlayerLogic.filmAfter(sets(jf), filmId);
            if (next == null) return null;
            List<Jf.Item> l = Jf.parse(jf.detail(next));
            return l.isEmpty() ? null : l.get(0);
        } catch (Exception e) {
            android.util.Log.i(Playback.TAG, "film series: " + e.getMessage());
            return null;
        }
    }

    // shortcut: a collection made today is known tomorrow; ask per film if Jellyfin ever learns to answer that
    private static List<List<PlayerLogic.Member>> sets(Jf jf) throws Exception {
        File f = jf.cacheFile("filmsets");
        String who = jf.server() + "|" + jf.user();
        JSONObject o = null;
        try { o = new JSONObject(Jf.read(f)); } catch (Exception ignored) {}
        long age = o == null ? -1 : System.currentTimeMillis() - o.optLong("at");
        if (o == null || !who.equals(o.optString("who")) || age < 0 || age > KEEP_MS) {
            JSONArray all = new JSONArray(), sets = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&IncludeItemTypes=BoxSet&Recursive=true&EnableImages=false&EnableUserData=false", null)).getJSONArray("Items");
            for (int i = 0; i < sets.length(); i++) {
                JSONArray kids = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&ParentId=" + sets.getJSONObject(i).getString("Id") + "&SortBy=PremiereDate,SortName&EnableImages=false&EnableUserData=false&Fields=PremiereDate", null)).getJSONArray("Items");
                JSONArray set = new JSONArray();
                for (int k = 0; k < kids.length(); k++) {
                    JSONObject m = kids.getJSONObject(k);
                    set.put(new JSONArray().put(m.optString("Id")).put("Movie".equals(m.optString("Type"))).put(m.optString("PremiereDate")));
                }
                if (set.length() > 1) all.put(set);
            }
            o = new JSONObject().put("who", who).put("at", System.currentTimeMillis()).put("sets", all);
            Jf.write(f, o.toString());
        }
        List<List<PlayerLogic.Member>> out = new ArrayList<>();
        JSONArray all = o.getJSONArray("sets");
        for (int i = 0; i < all.length(); i++) {
            List<PlayerLogic.Member> l = new ArrayList<>();
            for (int k = 0; k < all.getJSONArray(i).length(); k++) {
                JSONArray m = all.getJSONArray(i).getJSONArray(k);
                l.add(new PlayerLogic.Member(m.getString(0), m.getBoolean(1), m.optString(2)));
            }
            out.add(l);
        }
        return out;
    }
}
