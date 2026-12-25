package de.firefree.player;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What the user's own Fire Free service does for the DJ: it speaks, and it knows stories about the songs.
 * What it has no story for yet this device lets Gemini write, with the order the service gives, and hands the answer over, so that nobody
 * asks twice. Where there is no such service the device looks up Wikipedia itself (only title and artist go there) and keeps the
 * stories; the service gets them once it is there. Blocking, never on the main thread.
 */
final class DjHome {
    private static final String SEEN = "djOwnSeen"; // the service had a voice the last time: the settings offer it
    static final String ASKED = "djAsked"; // requests to Gemini the service does not know of yet
    private static final int WAIT_MS = 60_000, KEEP = 300;

    interface Writer { String write(String prompt, JSONObject schema) throws Lyrics.Refused; }

    private final Jf jf;
    private final java.io.File file;
    private static final String LAST = "djOwn", LAST_AT = "djOwnAt"; // its voice as last heard of
    private volatile Map<String, String[]> lines = new HashMap<>(); // what it can say at once, by occasion
    private String version = "", asked = ""; // of its voice ("" = none), and the address that said so
    private long until;

    DjHome(android.content.Context c, Jf jf) { this.jf = jf; file = new java.io.File(c.getFilesDir(), "dj-stories.json"); }

    static boolean seen(android.content.SharedPreferences p) { return p.getBoolean(SEEN, false); }

    /** Which voice the service has, "" for none. Asked again after ten minutes, after one when there was none. */
    synchronized String voice() {
        String at = TasteLogic.service(Jf.base, jf.prefs.getString("statusUrl", "")), v = "";
        long now = android.os.SystemClock.elapsedRealtime();
        if (at.isEmpty()) { Log.i("ffdj", "own voice: no address"); return ""; }
        if (at.equals(asked) && now < until) return version;
        try {
            if (ours(at)) {
                JSONObject o = new JSONObject(new String(call(at + "/api/stimme", null, jf.auth(), 6000, 65_536), "UTF-8"));
                if (o.optBoolean("bereit")) v = o.optString("stimme");
                JSONObject l = o.optJSONObject("saetze");
                Map<String, String[]> m = new HashMap<>();
                if (l != null) for (java.util.Iterator<String> i = l.keys(); i.hasNext(); ) { String k = i.next(); m.put(k, strings(l.optJSONArray(k)).toArray(new String[0])); }
                lines = m;
            }
            else Log.i("ffdj", "own voice: no service there");
            jf.prefs.edit().putString(LAST, v).putLong(LAST_AT, System.currentTimeMillis()).apply();
            if (seen(jf.prefs) == v.isEmpty()) jf.prefs.edit().putBoolean(SEEN, !v.isEmpty()).apply(); // not when it is only out of reach
        } catch (Exception e) {
            Log.i("ffdj", "own voice: " + what(e));
            if (what(e).equals("HTTP 403") || what(e).equals("HTTP 404")) jf.prefs.edit().remove(LAST).apply();
            else v = speaks(); // only out of reach: the listener does not hear somebody else meanwhile
        }
        asked = at; version = v; until = now + (v.isEmpty() ? 60_000 : 600_000);
        return v;
    }

    /** The voice as last heard of, without asking: "" = none, or nothing heard for a day. */
    String speaks() { return System.currentTimeMillis() - jf.prefs.getLong(LAST_AT, 0) < 86_400_000L ? jf.prefs.getString(LAST, "") : ""; }

    /** A sentence without names that it can say at once, null for none. */
    String fixed(String kind, TasteLogic.Bag bag) {
        String[] l = kind.isEmpty() ? null : lines.get(kind);
        return l == null || l.length == 0 ? null : bag.of("own " + kind, l);
    }

    /** `text` as a WAV file; "HTTP 202" while the service still speaks it, which takes longer than the sound lasts. */
    byte[] say(String text) throws Exception {
        String at = TasteLogic.service(Jf.base, jf.prefs.getString("statusUrl", ""));
        return call(at + "/api/stimme", new JSONObject().put("text", text).toString(), jf.auth(), 30_000, DjVoice.MAX_SOUND);
    }

    /**
     * What there is to tell about these songs, by id. `free`: Gemini may be asked, once for all that are open; `on`: whether that is still
     * wanted. The service looks the open ones up first, which takes a while: it is asked again for a minute.
     */
    Map<String, String> stories(List<TasteLogic.DjSong> songs, boolean free, java.util.function.BooleanSupplier on, Writer gemini, Collection<String> missing) {
        Map<String, String> r = new HashMap<>();
        String at = TasteLogic.service(Jf.base, jf.prefs.getString("statusUrl", ""));
        List<String> open = new ArrayList<>();
        for (TasteLogic.DjSong s : songs) open.add(s.id);
        if (open.isEmpty()) return r;
        try {
            if (at.isEmpty() || !ours(at)) return alone(songs, free, on, gemini, missing);
            for (long end = android.os.SystemClock.elapsedRealtime() + WAIT_MS; ; ) {
                boolean last = !free || !on.getAsBoolean() || android.os.SystemClock.elapsedRealtime() > end;
                JSONObject o = post(at, "/api/geschichten", new JSONObject().put("ids", new JSONArray(open)).put("frei", free && on.getAsBoolean()).put("jetzt", last));
                merge(r, o);
                open = strings(o.optJSONArray("offen"));
                JSONObject job = o.optJSONObject("auftrag");
                if (job != null) { merge(r, order(at, job, gemini)); return r; }
                if (open.isEmpty() || last) { missing.addAll(open); return r; }
                Thread.sleep(15_000);
            }
        } catch (InterruptedException e) { return r; }
        catch (Exception e) {
            Log.i("ffdj", "stories: " + what(e));
            if (what(e).equals("HTTP 403") || what(e).equals("HTTP 409")) return r; // switched off there; the answer came too late
            if (r.isEmpty()) try { return alone(songs, free, on, gemini, missing); } catch (Exception x) { Log.i("ffdj", "own stories: " + what(x)); }
            return r;
        }
    }

    /** Does what the service asks for; stories this device wrote before there was one go first. */
    private JSONObject order(String at, JSONObject job, Writer gemini) throws Exception {
        JSONObject back = new JSONObject().put("auftrag", job.getString("id")), kept = load();
        List<String> ids = strings(job.getJSONArray("lieder"));
        JSONArray have = new JSONArray();
        java.util.Set<Integer> own = new java.util.HashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            JSONArray f = kept.optJSONObject(ids.get(i)) == null ? null : kept.getJSONObject(ids.get(i)).optJSONArray("x");
            if (f != null && f.length() > 0) { have.put(new JSONObject().put("nr", i + 1).put("fassungen", f)); own.add(i + 1); }
        }
        try {
            if (have.length() < ids.size()) { // some are missing: written for all, but what is kept stays
                String a = gemini.write(job.getString("text"), job.getJSONObject("schema"));
                JSONArray l = a == null ? null : new JSONObject(a).optJSONArray("lieder");
                if (l == null) have = null;
                else for (int i = 0; i < l.length(); i++) {
                    JSONObject x = l.optJSONObject(i);
                    if (x != null && !own.contains(x.optInt("nr"))) have.put(x);
                }
            }
            String a = have == null ? "" : new JSONObject().put("lieder", have).toString();
            if (!a.isEmpty() && a.length() <= 40_000) back.put("antwort", a);
        } catch (Lyrics.Refused e) { back.put("verweigert", true); }
        catch (org.json.JSONException e) { Log.i("ffdj", "stories: unreadable"); }
        JSONObject o = post(at, "/api/geschichten/antwort", back);
        if (back.has("antwort") && !own.isEmpty()) { for (String i : ids) kept.remove(i); save(kept); }
        return o;
    }

    private JSONObject post(String at, String path, JSONObject body) throws Exception {
        int n = jf.prefs.getInt(ASKED, 0);
        JSONObject o = new JSONObject(new String(call(at + path, body.put("anfragen", n).toString(), jf.auth(), 30_000, 262_144), "UTF-8"));
        if (n > 0) jf.prefs.edit().putInt(ASKED, Math.max(0, jf.prefs.getInt(ASKED, 0) - n)).apply();
        return o;
    }

    private static void merge(Map<String, String> r, JSONObject o) throws Exception {
        JSONObject l = o.getJSONObject("lieder");
        for (java.util.Iterator<String> i = l.keys(); i.hasNext(); ) { String k = i.next(); r.put(k, l.getJSONObject(k).getString("text")); }
    }

    private static List<String> strings(JSONArray a) {
        List<String> r = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) r.add(a.optString(i));
        return r;
    }

    // ---- without the service. Kept per song: {"x": [{"art", "text"}], "n": how often told} or, until Gemini has written, the extracts {"s", "k", "j"}

    private Map<String, String> alone(List<TasteLogic.DjSong> songs, boolean free, java.util.function.BooleanSupplier on, Writer gemini, Collection<String> missing) throws Exception {
        JSONObject all = load();
        List<TasteLogic.DjSong> open = new ArrayList<>();
        List<StoryLogic.Song> with = new ArrayList<>();
        long end = android.os.SystemClock.elapsedRealtime() + WAIT_MS;
        if (free) for (TasteLogic.DjSong s : songs) {
            JSONObject x = all.optJSONObject(s.id);
            StoryLogic.Song q = new StoryLogic.Song(s.title, s.artist);
            if (x == null) {
                if (!on.getAsBoolean() || android.os.SystemClock.elapsedRealtime() > end || s.artist.isEmpty()) continue;
                try { look(q); } catch (IOException e) { Log.i("ffdj", "wikipedia: " + what(e)); end = 0; continue; } // busy or away: another time
                x = q.empty() ? new JSONObject().put("x", new JSONArray()) : new JSONObject().put("s", q.song).put("k", q.about).put("j", q.year);
                all.put(s.id, x);
            }
            if (x.has("x")) continue;
            q.song = x.optString("s"); q.about = x.optString("k"); q.year = x.optInt("j");
            if (with.size() < 8) { open.add(s); with.add(q); }
        }
        if (!with.isEmpty() && on.getAsBoolean()) try {
            String a = gemini.write(StoryLogic.prompt(with), schema());
            JSONArray l = a == null ? null : new JSONObject(a).optJSONArray("lieder");
            if (l != null) for (int i = 0; i < with.size(); i++) {
                List<String[]> said = new ArrayList<>();
                for (int k = 0; k < l.length(); k++) {
                    JSONArray f = l.optJSONObject(k) == null || l.getJSONObject(k).optInt("nr") != i + 1 ? null : l.getJSONObject(k).optJSONArray("fassungen");
                    for (int m = 0; f != null && m < f.length(); m++) if (f.optJSONObject(m) != null) said.add(new String[] {f.getJSONObject(m).optString("art"), f.getJSONObject(m).optString("text")});
                }
                JSONArray x = new JSONArray();
                for (String[] y : StoryLogic.keep(said, with.get(i))) x.put(new JSONObject().put("art", y[0]).put("text", y[1]));
                all.put(open.get(i).id, new JSONObject().put("x", x));
            }
        } catch (Lyrics.Refused | org.json.JSONException e) { Log.i("ffdj", "own stories: " + what(e)); }
        Map<String, String> r = new HashMap<>();
        for (TasteLogic.DjSong s : songs) {
            JSONObject x = all.optJSONObject(s.id);
            JSONArray f = x == null ? null : x.optJSONArray("x");
            if (f == null) missing.add(s.id);
            if (f == null || f.length() == 0) continue;
            int n = x.optInt("n");
            r.put(s.id, f.getJSONObject(n % f.length()).getString("text"));
            all.remove(s.id); // goes to the end
            all.put(s.id, x.put("n", n + 1));
        }
        save(all);
        return r;
    }

    private static JSONObject schema() throws Exception {
        JSONObject text = new JSONObject().put("type", "STRING"), f = new JSONObject().put("type", "OBJECT").put("required", new JSONArray().put("art").put("text"))
                .put("properties", new JSONObject().put("art", new JSONObject().put("type", "STRING").put("enum", new JSONArray(Arrays.asList(StoryLogic.FOCUS)))).put("text", text));
        JSONObject s = new JSONObject().put("type", "OBJECT").put("required", new JSONArray().put("nr").put("fassungen"))
                .put("properties", new JSONObject().put("nr", new JSONObject().put("type", "INTEGER")).put("fassungen", new JSONObject().put("type", "ARRAY").put("items", f)));
        return new JSONObject().put("type", "OBJECT").put("required", new JSONArray().put("lieder")).put("properties", new JSONObject().put("lieder", new JSONObject().put("type", "ARRAY").put("items", s)));
    }

    private static void look(StoryLogic.Song q) throws Exception {
        String title = StoryLogic.plain(q.title);
        String[] s = find(title, q.artist, "", 600), a = find("", q.artist, title, 350);
        if (s != null) { q.song = s[0]; q.year = Integer.parseInt(s[1]); }
        if (a != null) q.about = a[0];
    }

    /** {extract, year} of the article about a song or (title empty) an artist; German before English. */
    private static String[] find(String title, String artist, String also, int most) throws Exception {
        for (String lang : new String[] {"de", "en"}) {
            Thread.sleep(7000); // about ten a minute are allowed to a caller that names no contact
            JSONObject d = new JSONObject(new String(call("https://" + lang + ".wikipedia.org/w/api.php?action=query&format=json&formatversion=2&prop=extracts&explaintext=1&exintro=1&redirects=1&exlimit=8&maxlag=5"
                    + "&generator=search&gsrnamespace=0&gsrlimit=8&gsrsearch=" + java.net.URLEncoder.encode(StoryLogic.search(title, artist, also), "UTF-8"), null, null, 10_000, 524_288), "UTF-8"));
            if (d.has("error")) throw new IOException("busy");
            JSONArray p = d.optJSONObject("query") == null ? new JSONArray() : d.getJSONObject("query").optJSONArray("pages");
            for (int i = 0; p != null && i < p.length(); i++) {
                String text = p.getJSONObject(i).optString("extract");
                if (StoryLogic.fits(p.getJSONObject(i).optString("title"), text, title, artist)) return new String[] {StoryLogic.shorten(text, most), "" + StoryLogic.year(text)};
            }
        }
        return null;
    }

    private JSONObject load() {
        try { return new JSONObject(Jf.read(file)); } catch (Exception e) { return new JSONObject(); }
    }

    private void save(JSONObject o) throws Exception {
        while (o.length() > KEEP) o.remove(o.keys().next());
        Jf.write(file, o.toString());
    }

    /** Asked without the sign-in first: only our service gets it. */
    private static boolean ours(String at) throws IOException {
        try { call(at + "/api/da", null, null, 4000, 4096); return false; }
        catch (Lyrics.Refused e) { return e.getMessage().equals("HTTP 401") && e.body.contains("Anmeldung n"); }
    }

    private static String what(Exception e) { String m = String.valueOf(e.getMessage()); return m.startsWith("HTTP ") ? m : e.getClass().getSimpleName(); } // never an address

    private static byte[] call(String url, String body, String auth, int readMs, int most) throws IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(readMs);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json, audio/wav");
            c.setRequestProperty("User-Agent", "MusicLibraryNotes/1.0");
            if (auth != null) c.setRequestProperty("Authorization", auth);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                c.getOutputStream().write(body.getBytes("UTF-8"));
            }
            int code = c.getResponseCode();
            java.io.InputStream in = code == 200 ? c.getInputStream() : c.getErrorStream();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            if (in != null) for (int r; (r = in.read(buf)) > 0; ) {
                out.write(buf, 0, r);
                if (out.size() > most) throw new IOException("too big");
            }
            if (code != 200) throw new Lyrics.Refused("HTTP " + code, out.toString("UTF-8"));
            return out.toByteArray();
        } finally { c.disconnect(); }
    }
}
