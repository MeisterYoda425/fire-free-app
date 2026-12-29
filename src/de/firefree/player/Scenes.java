package de.firefree.player;

import android.net.Uri;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** "Szenen" in the search: places in films and episodes where the typed words are said (GET /api/zitat of our service). TV and phone. */
final class Scenes {
    private static final String NONE = "Keine Treffer.";
    static final String PARTIAL = "Es sind noch nicht alle Titel eingelesen.";

    static final class Hit {
        Jf.Item item;
        String text;
        long startMs; // a little before the words
        String title() { return (item.isEpisode() && item.series != null ? item.series + " · " + item.episodeLabel(" · ") : item.name) + " · " + AudioLogic.clock(startMs); }
        String quote() { return "„" + text + "“"; }
    }

    final String term;
    final List<Hit> hits = new ArrayList<>();
    boolean partial; // the service is still reading subtitles

    private Scenes(String term) { this.term = term; }

    static boolean asks(String term) { return term.trim().split("\\s+").length >= 3; }

    /** null = switched off, refused or no service: the search then shows nothing about it. Blocking. */
    static Scenes find(Jf jf, String term) {
        try {
            JSONObject o = new JSONObject(new String(HomeNet.of(jf).call("/api/zitat?limit=12&q=" + Uri.encode(term), null, 8000, 500_000), "UTF-8"));
            Scenes s = new Scenes(term);
            s.partial = o.optInt("gesamt") == 0 || o.optInt("gelesen") < o.optInt("gesamt");
            JSONArray l = o.optJSONArray("treffer");
            List<String> ids = new ArrayList<>();
            for (int i = 0; l != null && i < l.length(); i++) {
                String id = l.getJSONObject(i).optString("id");
                if (id.matches("[0-9a-fA-F]{32}") && !ids.contains(id)) ids.add(id);
            }
            if (ids.isEmpty()) return s;
            Map<String, Jf.Item> by = new HashMap<>();
            for (Jf.Item it : Jf.parse(jf.http("GET", "/Items?userId=" + jf.user() + "&Ids=" + String.join(",", ids) + Jf.FIELDS, null))) by.put(it.id, it);
            for (int i = 0; i < l.length(); i++) {
                JSONObject t = l.getJSONObject(i);
                Hit h = new Hit();
                h.item = by.get(t.optString("id"));
                h.text = t.optString("text");
                h.startMs = Math.max(0, (long) (t.optDouble("stelle", 0) * 1000) - 2000);
                if (h.item != null) s.hits.add(h);
            }
            return s;
        } catch (Exception e) { return null; }
    }

    /** What the filter "Alle" (0), "Filme" (1) or "Serien" (2) shows. */
    List<Hit> of(int filter) {
        List<Hit> r = new ArrayList<>();
        for (Hit h : hits) if (filter == 0 || filter == 1 && "Movie".equals(h.item.type) || filter == 2 && h.item.isEpisode()) r.add(h);
        return r;
    }

    /** "Keine Treffer." is wrong once there are scenes, and too much while subtitles are still being read. */
    void correct(ViewGroup box, boolean found) {
        for (int i = 0; i < box.getChildCount(); i++) {
            if (!(box.getChildAt(i) instanceof TextView) || !NONE.contentEquals(((TextView) box.getChildAt(i)).getText())) continue;
            if (found) box.getChildAt(i).setVisibility(android.view.View.GONE);
            else if (partial) ((TextView) box.getChildAt(i)).setText(NONE + " Bei den Szenen sind noch nicht alle Titel eingelesen.");
        }
    }
}
