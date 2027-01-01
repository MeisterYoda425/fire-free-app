package de.firefree.player;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Free, legal music of the Internet Archive in the search of phone and TV: the app looks for it there, the Fire Free service loads it onto the server. */
final class FreeMusic {
    private FreeMusic() {}

    /** One answer. Hits are {key, titel, von, jahr, art, format, dauer, mb, album, stand, _m}; key = item or item/file, _m = the item's metadata if known. */
    static final class Res { final List<JSONObject> songs = new ArrayList<>(), albums = new ArrayList<>(); }

    private static String path(Jf jf) { return "/DisplayPreferences/firefree-musik?userId=" + jf.user() + "&client=firefree"; }

    /** No Jellyfin token goes along. */
    private static JSONObject get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("https://archive.org" + url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            InputStream in = c.getInputStream();
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return new JSONObject(b.toString("UTF-8"));
        } finally { c.disconnect(); }
    }

    private static List<JSONObject> ask(String q, boolean popular) throws Exception {
        List<JSONObject> l = new ArrayList<>();
        JSONArray a = get("/advancedsearch.php?rows=30&output=json" + (popular ? "&sort%5B%5D=downloads+desc" : "") + "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=year&fl%5B%5D=collection&fl%5B%5D=item_size&fl%5B%5D=format&q="
                + URLEncoder.encode(q, "UTF-8")).getJSONObject("response").getJSONArray("docs");
        for (int i = 0; i < a.length(); i++) {
            JSONObject d = a.getJSONObject(i);
            String kind = FreeLogic.kind(text(d, "format"));
            if (!kind.isEmpty()) l.add(new JSONObject().put("key", d.getString("identifier")).put("titel", d.optString("title")).put("von", text(d, "creator")).put("jahr", d.optString("year"))
                    .put("mb", d.optLong("item_size") / 1000000).put("art", text(d, "collection").contains("etree") ? "Konzert" : "Album").put("format", kind));
        }
        return l;
    }

    /** Songs and albums for the typed words; null when the archive does not answer. Worker thread, about 3 s. */
    static Res find(Jf jf, String typed) {
        Res r = new Res();
        String q = FreeLogic.query(typed);
        if (q == null) return r;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            r.albums.addAll(ask(q, true));
            songs(pool, r, r.albums, typed);
            String more = r.songs.isEmpty() ? FreeLogic.byArtist(typed) : null;
            if (more != null) songs(pool, r, ask(more, false), typed);
            JSONObject st = null;
            try { st = new JSONObject(jf.http("GET", path(jf), null)).optJSONObject("CustomPrefs"); } catch (Exception ignored) {}
            for (List<JSONObject> l : java.util.Arrays.asList(r.songs, r.albums)) for (JSONObject h : l) {
                String v = st == null ? "" : st.optString(h.getString("key"), "");
                if (v.contains("|")) h.put("stand", v.substring(0, v.indexOf('|')).replaceFirst(">.*", "").replace("neu", "wartet"));
            }
            return r;
        } catch (Exception e) { return null; } finally { pool.shutdown(); }
    }

    /** Looks into the first 12 items for the song itself: the archive only knows whole albums and concerts. */
    private static void songs(ExecutorService pool, Res r, List<JSONObject> items, String typed) throws Exception {
        List<Future<JSONObject>> jobs = new ArrayList<>();
        for (JSONObject h : items.subList(0, Math.min(12, items.size()))) jobs.add(pool.submit(() -> get("/metadata/" + h.getString("key"))));
        for (int i = 0; i < jobs.size(); i++) {
            try {
                JSONObject h = items.get(i).put("_m", jobs.get(i).get());
                for (JSONObject t : tracks(h)) if (r.songs.size() < 25 && FreeLogic.hit(typed, t.optString("von"), t.optString("titel"))) r.songs.add(t);
            } catch (java.util.concurrent.ExecutionException e) { /* this one is left out */ }
        }
    }

    /** The songs of an item in its best format, in order; the same choice as tracks() in freemusic.py. */
    static List<JSONObject> tracks(JSONObject h) throws JSONException {
        List<JSONObject> l = new ArrayList<>();
        JSONArray f = h.getJSONObject("_m").optJSONArray("files");
        for (int e = 0; f != null && e < FreeLogic.ENDS.length && l.isEmpty(); e++) {
            List<JSONObject> all = new ArrayList<>(), small = new ArrayList<>();
            for (int i = 0; i < f.length(); i++) {
                JSONObject o = f.getJSONObject(i);
                if (!java.util.Arrays.asList(FreeLogic.ENDS[e].split(" ")).contains(FreeLogic.ext(o.optString("name")))) continue;
                all.add(o);
                String fm = o.optString("format").toLowerCase(java.util.Locale.ROOT);
                if (!fm.startsWith("24") && !fm.startsWith("64kbps")) small.add(o);
            }
            if (!small.isEmpty()) all = small;
            Collections.sort(all, (x, y) -> x.optString("name").compareTo(y.optString("name")));
            for (JSONObject o : all) {
                String who = text(o, "creator"), name = o.getString("name");
                l.add(new JSONObject().put("key", h.getString("key") + "/" + name).put("titel", FreeLogic.title(o.optString("title"), name, h.optString("von"))).put("von", h.optString("von").isEmpty() ? who : h.optString("von"))
                        .put("album", h.optString("titel")).put("jahr", h.optString("jahr")).put("format", FreeLogic.kind(name)).put("dauer", FreeLogic.time(o.optString("length"))).put("mb", Math.max(1, o.optLong("size") / 1000000)).put("_h", h));
            }
        }
        return l;
    }

    /** The archive gives one value or a list. */
    private static String text(JSONObject d, String k) {
        JSONArray a = d.optJSONArray(k);
        if (a == null) return d.optString(k);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length(); i++) b.append(i > 0 ? ", " : "").append(a.optString(i));
        return b.toString();
    }

    static String line(JSONObject h) {
        StringBuilder b = new StringBuilder();
        int mb = h.optInt("mb");
        boolean song = h.has("dauer");
        for (String s : new String[] {h.optString("stand"), h.optString("von"), h.optString(song ? "album" : "jahr"), h.optString("dauer"), h.optString("art"), h.optString("format"),
                mb == 0 ? "" : (song ? "" : "bis ") + (mb >= 1000 ? String.format(java.util.Locale.GERMANY, "%.1f GB", mb / 1000f) : mb + " MB")})
            if (!s.isEmpty()) b.append(b.length() > 0 ? "  \u00b7  " : "").append(s);
        return b.toString();
    }

    /** Date, place, label, licence and the description of an item, one per line. */
    static String facts(JSONObject h) {
        JSONObject m = h.optJSONObject("_m") == null ? new JSONObject() : h.optJSONObject("_m").optJSONObject("metadata");
        if (m == null) return "";
        boolean concert = "Konzert".equals(h.optString("art"));
        String place = text(m, "venue") + (text(m, "coverage").isEmpty() ? "" : (text(m, "venue").isEmpty() ? "" : ", ") + text(m, "coverage"));
        String about = text(m, "description").replaceAll("(?i)<br\\s*/?>|</p>|</div>", "\n").replaceAll("<[^>]*>", "").replace("&amp;", "&").replace("&nbsp;", " ").replace("&quot;", "\"").replaceAll("\\s*\n\\s*", "\n").trim();
        StringBuilder b = new StringBuilder();
        String[][] all = {{concert ? "Aufgenommen" : "Ver\u00f6ffentlicht", FreeLogic.date(text(m, "date").isEmpty() ? h.optString("jahr") : text(m, "date"))}, {"Ort", place}, {"Label", text(m, "publisher")}, {"Stil", concert ? "" : text(m, "subject")},
                {"Freigabe", FreeLogic.licence(text(m, "licenseurl"), concert)}};
        for (String[] p : all) if (!p[1].isEmpty()) b.append(b.length() > 0 ? "\n" : "").append(p[0]).append(": ").append(p[1].length() > 90 ? p[1].substring(0, 90) + "\u2026" : p[1]);
        if (!concert && !about.isEmpty()) b.append("\n\n").append(about.length() > 220 ? about.substring(0, 220).trim() + "\u2026" : about); // of concerts it is only the set list
        return b.toString();
    }

    /** Name of the item's own big front picture, or null; the same choice as cover() in freemusic.py. */
    private static String art(JSONObject m) {
        JSONArray f = m == null ? null : m.optJSONArray("files");
        String best = null;
        long top = 0;
        for (int i = 0; f != null && i < f.length(); i++) {
            JSONObject o = f.optJSONObject(i);
            String n = o == null ? "" : o.optString("name"), l = n.toLowerCase(java.util.Locale.ROOT);
            if (!l.matches(".*\\.(jpe?g|png)") || !"original".equals(o.optString("source")) || l.contains("thumb") || l.contains("spectrogram") || o.optLong("size") > 10_000_000) continue; // derivatives are wave forms
            long s = o.optLong("size") + (l.matches(".*(cover|front|folder).*") ? 1L << 40 : 0);
            if (s > top) { top = s; best = n; }
        }
        return best;
    }

    /** Small in lists; `m` (the item's metadata) gives the big original in the details. */
    static RoundImage pic(Activity a, JSONObject h, int dp, JSONObject m) {
        RoundImage v = new RoundImage(a, Ui.dp(8));
        String k = h.optString("key"), id = k.indexOf('/') < 0 ? k : k.substring(0, k.indexOf('/')), big = art(m);
        Img.into(v, new Jf.Pic("https://archive.org/" + (big == null ? "services/img/" + id : "download/" + id + "/" + android.net.Uri.encode(big, "/")), null));
        v.setMinimumWidth(Ui.dp(dp));
        return v;
    }

    /** One hit: picture, title, second line. */
    static LinearLayout row(Activity a, JSONObject h, float big, float small) {
        LinearLayout r = new LinearLayout(a), t = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(pic(a, h, 48, null), new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48)));
        t.setOrientation(LinearLayout.VERTICAL);
        TextView n = Ui.text(a, h.optString("titel"), big, Ui.TEXT, Ui.MEDIUM), s = Ui.text(a, line(h), small, Ui.INK3, Ui.REGULAR);
        for (TextView v : new TextView[] {n, s}) { v.setSingleLine(true); v.setEllipsize(android.text.TextUtils.TruncateAt.END); t.addView(v, new LinearLayout.LayoutParams(-1, -2)); }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S1H);
        r.addView(t, tl);
        return r;
    }

    /** Head of the detail view: picture, title, facts. */
    private static View head(Activity a, JSONObject h, JSONObject item) {
        LinearLayout r = new LinearLayout(a), t = new LinearLayout(a);
        r.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H), Ui.dp(Dim.S1H));
        r.addView(pic(a, h, 120, item.optJSONObject("_m")), new LinearLayout.LayoutParams(Ui.dp(120), Ui.dp(120)));
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(Ui.text(a, h.optString("titel"), Dim.T_LEAD, Ui.TEXT, Ui.BOLD));
        t.addView(Ui.text(a, h.has("dauer") ? h.optString("von") + "\n" + h.optString("album") : h.optString("von"), Dim.T_BODY, Ui.TEXT2, Ui.MEDIUM));
        TextView f = Ui.text(a, facts(item), Dim.T_CAPTION, Ui.TEXT2, Ui.REGULAR);
        f.setPadding(0, Ui.dp(Dim.S1), 0, 0);
        t.addView(f);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S2);
        r.addView(t, tl);
        return r;
    }

    interface Show { void on(View head, List<Overlays.Row> rows); }

    /** Details of a hit: facts, "load" and all songs of the album or concert. `show` draws a list, on the phone as a sheet, on the TV as a menu. */
    static void open(Activity a, Jf jf, JSONObject h, Show show) {
        JSONObject item = h.has("_h") ? h.optJSONObject("_h") : h;
        new Thread(() -> {
            List<JSONObject> l = new ArrayList<>();
            try {
                if (!item.has("_m")) item.put("_m", get("/metadata/" + item.getString("key")));
                l.addAll(tracks(item));
            } catch (Exception e) { say(a, "Das Internet Archive antwortet nicht."); return; }
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                List<Overlays.Row> rows = new ArrayList<>();
                if (h != item) rows.add(new Overlays.Row("Dieses Lied laden", h.optString("mb") + " MB", () -> target(a, jf, h, show)));
                rows.add(new Overlays.Row("Konzert".equals(item.optString("art")) ? "Ganzes Konzert laden" : "Ganzes Album laden", l.size() + " Titel", () -> target(a, jf, item, show)));
                rows.add(Overlays.Row.head("Einzelne Titel"));
                for (JSONObject t : l) rows.add(new Overlays.Row(t.optString("titel"), t.optString("dauer"), () -> target(a, jf, t, show)));
                show.on(head(a, h, item), rows);
            });
        }, "free").start();
    }

    /** Where to: the library, or one of the user's playlists. */
    private static void target(Activity a, Jf jf, JSONObject h, Show show) {
        new Thread(() -> {
            List<JSONObject> l;
            try { l = new MusicApi(jf).playlists(300); } catch (Exception e) { say(a, "Der Server antwortet nicht."); return; }
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                List<Overlays.Row> rows = new ArrayList<>();
                rows.add(Overlays.Row.head("\u201e" + h.optString("titel") + "\u201c laden"));
                rows.add(new Overlays.Row("In die Bibliothek", null, () -> load(a, jf, h, null)));
                rows.add(Overlays.Row.head("Und in eine Playlist einf\u00fcgen"));
                for (JSONObject p : l) rows.add(new Overlays.Row(p.optString("Name"), null, () -> load(a, jf, h, p.optString("Id"))));
                show.on(null, rows);
            });
        }, "free").start();
    }

    private static void say(Activity a, String s) { a.runOnUiThread(() -> android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_LONG).show()); }

    /** Leaves the order in the user's display preferences on Jellyfin; the service on the server picks up those of administrators. */
    private static void load(Activity a, Jf jf, JSONObject h, String playlist) {
        new Thread(() -> {
            try {
                if (!AdminLogic.isAdmin(jf.http("GET", "/Users/Me", null))) { say(a, "Das darf nur ein Administrator."); return; }
                JSONObject d = new JSONObject(jf.http("GET", path(jf), null)), c = d.optJSONObject("CustomPrefs");
                if (c == null) d.put("CustomPrefs", c = new JSONObject());
                c.put(h.getString("key"), "neu" + (playlist == null ? "" : ">" + playlist.replace("-", "")) + "|" + h.optString("titel"));
                jf.http("POST", path(jf), d.toString());
                h.put("stand", "wartet");
                say(a, "Wird auf den Server geladen.");
            } catch (Exception e) { say(a, "Der Server antwortet nicht."); }
        }, "free").start();
    }
}
