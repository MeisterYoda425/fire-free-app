package de.firefree.player;

import java.util.ArrayList;
import java.util.List;

/**
 * Time-synced lyrics (Jellyfin /Audio/{id}/Lyrics). Starts are in ticks (100 ns). Optional per-word cues: each cue is a time
 * window [ws, we) and the characters [cs, ce) of the line it lights. Cues come from Jellyfin itself or, per line, from the
 * word-timing service (withWords). The JSON readers are the only parts that need org.json; the rest runs on the JVM (java -ea Lyrics).
 */
final class Lyrics {
    static final long MS = 10_000L; // ticks per millisecond
    static final int MAX_LINES = 5000, MAX_WORDS = 400, MAX_TOTAL = 60_000, MAX_BYTES = 2 << 20;
    static final double MAX_SEC = 86_400;
    static final long TOL = 3_500_000L; // 0.35 s: how far a service line may sit from the Jellyfin line

    final long[] start;
    final String[] text;
    final long[][] ws, we;  // per line: window of each cue (ticks), or null
    final int[][] cs, ce;   // per line: characters each cue lights [cs, ce)

    Lyrics(long[] start, String[] text, long[][] ws, long[][] we, int[][] cs, int[][] ce) {
        this.start = start;
        this.text = text;
        this.ws = ws;
        this.we = we;
        this.cs = cs;
        this.ce = ce;
        from = hold(start, ws, we);
    }

    private final long[] from; // when a line takes over on screen

    /**
     * Many files start a line a moment before the last word of the line above is over; the words left then flashed by.
     * The line above stays until it is sung, at most to the first word of the new line, 1.5 s or the line after that.
     */
    static long[] hold(long[] start, long[][] ws, long[][] we) {
        long[] f = start.clone();
        for (int i = 1; i < f.length; i++) {
            if (we[i - 1] == null || we[i - 1].length == 0) continue;
            long end = Math.min(we[i - 1][we[i - 1].length - 1], start[i] + 1500 * MS);
            if (ws[i] != null && ws[i].length > 0) end = Math.min(end, ws[i][0]);
            if (i + 1 < f.length) end = Math.min(end, start[i + 1]);
            f[i] = Math.max(f[i], end);
        }
        return f;
    }

    int size() { return start.length; }

    boolean hasWords(int line) { return line >= 0 && line < ws.length && ws[line] != null; }

    boolean hasCues() {
        for (long[] c : ws) if (c != null && c.length > 0) return true;
        return false;
    }

    /** Index of the line that is sung at `ticks` (the last one that has started), -1 before the first line. */
    int lineAt(long ticks) {
        int lo = 0, hi = from.length - 1, r = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (from[mid] <= ticks) { r = mid; lo = mid + 1; } else hi = mid - 1;
        }
        return r;
    }

    /**
     * Sung part of the line at `ticks` as a character position: finished words whole (also across gaps), the running word
     * partly (smooth) or whole as soon as it starts (!smooth), later words not at all. The whole line when it has no cues.
     */
    float litPos(int line, long ticks, boolean smooth) {
        if (line < 0 || line >= start.length) return 0;
        long[] s = ws[line];
        if (s == null) return text[line].length();
        if (ticks < s[0]) return 0;
        int i = 0;
        while (i + 1 < s.length && s[i + 1] <= ticks) i++;
        long e = we[line][i];
        int a = cs[line][i], b = ce[line][i];
        if (ticks >= e || !smooth || e <= s[i]) return b;
        return a + (b - a) * ((ticks - s[i]) / (float) (e - s[i]));
    }

    /** A cue of this line is running (or about to, 100 ms ahead): the view then wants frames faster than the 10 fps clock. */
    boolean running(int line, long ticks) {
        if (!hasWords(line)) return false;
        long[] s = ws[line];
        return ticks >= s[0] - 100 * MS && ticks < we[line][s.length - 1];
    }

    /** Checks and normalises one line's cues: in range, in order, windows not overlapping (end clipped to the next start). */
    private static boolean cuesOk(long[] s, long[] e, int[] a, int[] b, int len) {
        if (s.length == 0 || s.length > MAX_WORDS || s[0] < 0) return false;
        for (int i = 0; i < s.length; i++) {
            if (e[i] < s[i] || a[i] < 0 || b[i] < a[i] || b[i] > len) return false;
            if (i > 0 && (s[i] < s[i - 1] || a[i] < b[i - 1])) return false;
            if (i + 1 < s.length && e[i] > s[i + 1]) e[i] = s[i + 1];
        }
        return true;
    }

    private static int[] alnum(String t) { // code points of the letters and digits, lower case
        int[] r = new int[t.length()];
        int n = 0;
        for (int i = 0; i < t.length(); ) {
            int cp = t.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) r[n++] = Character.toLowerCase(cp);
        }
        return java.util.Arrays.copyOf(r, n);
    }

    /**
     * Attaches word timing from the service to the lines that have none: line `k` of the service (time lt[k] in seconds, text,
     * words w/s/e in seconds) goes to the Jellyfin line within 0.35 s that has the same letters and digits; else it is ignored.
     * Returns a new Lyrics (this one is not touched, it may be on screen), or null when the data is malformed or nothing matched.
     */
    Lyrics withWords(double[] lt, String[] lx, String[][] w, double[][] s, double[][] e) {
        int n = lt.length, total = 0;
        if (n == 0 || n > MAX_LINES || lx.length != n || w.length != n || s.length != n || e.length != n) return null;
        for (int k = 0; k < n; k++) {
            if (!(lt[k] >= 0 && lt[k] <= MAX_SEC) || (k > 0 && lt[k] < lt[k - 1])) return null;
            if (w[k] == null) continue;
            int m = w[k].length;
            total += m;
            if (m == 0 || m > MAX_WORDS || total > MAX_TOTAL || s[k] == null || e[k] == null || s[k].length != m || e[k].length != m) return null;
            for (int j = 0; j < m; j++) {
                if (w[k][j] == null || w[k][j].length() > 200) return null;
                if (!(s[k][j] >= 0 && e[k][j] >= s[k][j] && e[k][j] <= MAX_SEC) || (j > 0 && s[k][j] < s[k][j - 1])) return null;
            }
        }
        long[][] nws = ws.clone(), nwe = we.clone();
        int[][] ncs = cs.clone(), nce = ce.clone();
        boolean[] used = new boolean[start.length];
        boolean any = false;
        for (int k = 0; k < n; k++) {
            if (w[k] == null) continue;
            long tk = Math.round(lt[k] * 1e7);
            int[] want = alnum(lx[k]), got = null;
            int best = -1;
            for (int i = Math.max(0, lineAt(tk - TOL - 1)); i < start.length && start[i] <= tk + TOL; i++) {
                if (used[i] || ws[i] != null || Math.abs(start[i] - tk) > TOL) continue;
                if (!java.util.Arrays.equals(alnum(text[i]), want)) continue;
                if (best < 0 || Math.abs(start[i] - tk) < Math.abs(start[best] - tk)) best = i;
            }
            if (best < 0) continue;
            String t = text[best];
            int m = w[k].length, kept = 0;
            long[] ps = new long[m], pe = new long[m];
            int[] pa = new int[m], pb = new int[m];
            int pos = 0, prev = 0;
            for (int j = 0; j < m; j++) {
                int c = alnum(w[k][j]).length;
                if (c == 0) continue; // punctuation alone: no cue
                for (int left = c; left > 0 && pos < t.length(); ) { // walk over c letters/digits of the line
                    int cp = t.codePointAt(pos);
                    pos += Character.charCount(cp);
                    if (Character.isLetterOrDigit(cp)) left--;
                }
                ps[kept] = Math.round(s[k][j] * 1e7);
                pe[kept] = Math.round(e[k][j] * 1e7);
                pa[kept] = prev;
                pb[kept] = pos;
                prev = pos;
                kept++;
            }
            if (kept == 0) continue;
            pb[kept - 1] = t.length(); // trailing punctuation belongs to the last word
            long[] fs = java.util.Arrays.copyOf(ps, kept), fe = java.util.Arrays.copyOf(pe, kept);
            int[] fa = java.util.Arrays.copyOf(pa, kept), fb = java.util.Arrays.copyOf(pb, kept);
            if (!cuesOk(fs, fe, fa, fb, t.length())) continue;
            nws[best] = fs; nwe[best] = fe; ncs[best] = fa; nce[best] = fb;
            used[best] = true;
            any = true;
        }
        return any ? new Lyrics(start, text, nws, nwe, ncs, nce) : null;
    }

    /** Word-timing service answer {"lines":[{"t":sec,"text":"..","words":[{"w":"..","s":sec,"e":sec}]|null}]}; null when unusable. */
    Lyrics withWordsJson(String json) {
        try {
            org.json.JSONArray a = new org.json.JSONObject(json).getJSONArray("lines");
            int n = a.length();
            if (n == 0 || n > MAX_LINES) return null;
            double[] lt = new double[n];
            String[] lx = new String[n];
            String[][] w = new String[n][];
            double[][] s = new double[n][], e = new double[n][];
            for (int i = 0; i < n; i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                lt[i] = o.getDouble("t");
                lx[i] = o.getString("text");
                org.json.JSONArray ww = o.optJSONArray("words");
                if (ww == null) continue;
                int m = ww.length();
                if (m > MAX_WORDS) return null;
                w[i] = new String[m];
                s[i] = new double[m];
                e[i] = new double[m];
                for (int j = 0; j < m; j++) {
                    org.json.JSONObject x = ww.getJSONObject(j);
                    w[i][j] = x.getString("w");
                    s[i][j] = x.getDouble("s");
                    e[i][j] = x.getDouble("e");
                }
            }
            return withWords(lt, lx, w, s, e);
        } catch (Exception x) {
            return null;
        }
    }

    /** <origin of statusUrl>/words/<id>, or null when the address or the id is not usable. */
    static String wordsUrl(String statusUrl, String id) {
        try {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) return null;
            java.net.URI u = new java.net.URI(statusUrl);
            if (u.getHost() == null || !("http".equals(u.getScheme()) || "https".equals(u.getScheme()))) return null;
            return u.getScheme() + "://" + u.getRawAuthority() + "/words/" + id;
        } catch (Exception e) {
            return null;
        }
    }

    /** GET without token, 4 s in all, at most 2 MB, no redirects. null = 404 or too big (remember it); IOException = try again later. */
    static String fetchWords(String statusUrl, String id) throws java.io.IOException {
        String url = wordsUrl(statusUrl, id);
        if (url == null) return null;
        String local = Downloads.wordsLocal(id); // stored with the download
        if (local != null) return local;
        long dead = System.nanoTime() + 4_000_000_000L;
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code != 200) throw new java.io.IOException("HTTP " + code);
            if (c.getContentLengthLong() > MAX_BYTES) return null;
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try (java.io.InputStream in = c.getInputStream()) {
                for (int r; (r = in.read(buf)) > 0; ) {
                    out.write(buf, 0, r);
                    if (out.size() > MAX_BYTES) return null;
                    if (System.nanoTime() > dead) throw new java.io.IOException("timeout");
                }
            }
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /** Same timing, new text per non-empty line (in order), one sweep per line instead of the original's word cues. null = count differs. */
    Lyrics withText(String[] t) {
        int n = text.length, k = 0;
        String[] r = new String[n];
        for (int i = 0; i < n; i++) r[i] = text[i].isEmpty() ? "" : k < t.length ? t[k++].trim() : null;
        if (k != t.length || java.util.Arrays.asList(r).contains(null)) return null;
        // one cue per line over the whole new text: the translation sweeps in the time the original line is sung
        // (its first to last word when word timing exists, else until the next line, at most 8 s)
        long[][] nws = new long[n][], nwe = new long[n][];
        int[][] ncs = new int[n][], nce = new int[n][];
        for (int i = 0; i < n; i++) {
            if (r[i].isEmpty()) continue;
            long a = ws[i] != null && ws[i].length > 0 ? ws[i][0] : start[i];
            long b = we[i] != null && we[i].length > 0 ? we[i][we[i].length - 1] : Math.min(i + 1 < n ? start[i + 1] : Long.MAX_VALUE, start[i] + 8000 * MS);
            if (b <= a) continue;
            nws[i] = new long[] {a};
            nwe[i] = new long[] {b};
            ncs[i] = new int[] {0};
            nce[i] = new int[] {r[i].length()};
        }
        return new Lyrics(start, r, nws, nwe, ncs, nce);
    }

    /** Arabic written in Latin letters ("3cha9tek"): Latin letters and no Arabic script. Google only translates it after transliteration. */
    static boolean arabizi(String s) {
        boolean latin = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0600' && c <= '\u06FF') return false;
            latin |= c < 128 && Character.isLetter(c);
        }
        return latin;
    }

    /** POST a form, 6 s connect, at most 2 MB back, no redirects. */
    private static String post(String url, String form) throws java.io.IOException {
        return post(url, form, "application/x-www-form-urlencoded; charset=UTF-8", null, 8000, MAX_BYTES);
    }

    /** Another answer than 200, with what the server wrote about it (for TasteLogic.Quota; never to be logged as a whole). */
    static final class Refused extends java.io.IOException {
        final String body;
        Refused(String message, String body) { super(message); this.body = body; }
    }

    /** POST `body`; `key` (may be null) goes in the x-goog-api-key header, never into the URL or a log. */
    private static String post(String url, String body, String type, String key, int readMs) throws java.io.IOException { return post(url, body, type, key, readMs, MAX_BYTES); }

    private static String post(String url, String body, String type, String key, int readMs, int most) throws java.io.IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(readMs);
            c.setInstanceFollowRedirects(false);
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0"); // the default "Dalvik/…" agent gets HTTP 429 there
            c.setRequestProperty("Content-Type", type);
            if (key != null) c.setRequestProperty("x-goog-api-key", key);
            c.getOutputStream().write(body.getBytes("UTF-8"));
            if (c.getResponseCode() != 200) {
                String why = "", error = "";
                if (key != null && c.getErrorStream() != null) try (java.util.Scanner e = new java.util.Scanner(c.getErrorStream(), "UTF-8").useDelimiter("\\A")) { if (e.hasNext()) error = e.next(); if (error.contains("API_KEY_INVALID")) why = " key"; }
                throw new Refused("HTTP " + c.getResponseCode() + why, error);
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try (java.io.InputStream in = c.getInputStream()) {
                for (int r; (r = in.read(buf)) > 0; ) {
                    out.write(buf, 0, r);
                    if (out.size() > most) throw new java.io.IOException("too big");
                }
            }
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /** One request with one q per line; the answer as [text, detected language] per line (lang "" when not given). */
    private static String[][] gtx(List<String> lines, String sl, String tl) throws Exception {
        StringBuilder q = new StringBuilder();
        for (String t : lines) q.append(q.length() == 0 ? "q=" : "&q=").append(java.net.URLEncoder.encode(t, "UTF-8"));
        if (q.length() > 40_000) throw new java.io.IOException("too long");
        org.json.JSONArray d = new org.json.JSONArray(post("https://translate.googleapis.com/translate_a/t?client=gtx&sl=" + sl + "&tl=" + tl, q.toString()));
        if (lines.size() == 1 && !(d.opt(0) instanceof org.json.JSONArray)) d = new org.json.JSONArray().put(d.length() > 1 ? d : d.opt(0)); // one text: ["…","fr"] or "…"
        if (d.length() != lines.size()) throw new java.io.IOException("lines");
        String[][] r = new String[d.length()][];
        for (int i = 0; i < r.length; i++) {
            org.json.JSONArray e = d.optJSONArray(i);
            r[i] = e != null ? new String[] {e.optString(0, ""), e.optString(1, "")} : new String[] {d.optString(i, ""), ""};
        }
        return r;
    }

    static final String GEMINI_KEY = "geminiKey";

    static String geminiKey(android.content.SharedPreferences p) { return p.getString(GEMINI_KEY, "").trim(); }

    /** Why the last Gemini attempt failed (shown once, then Google translated), or null. */
    static volatile String geminiNote;

    /**
     * Google Gemini (the user's own free key, chosen 2026-12-17): a language model, so it also understands Algerian Darja in
     * Arabic or Latin letters with digits, which no classic translator does. The whole song goes in one request so the lines
     * are read in context; the answer must be a JSON array with one string per line. The lyric lines, title and artist are sent.
     */
    private static String[] gemini(List<String> lines, String lang, String key, String song, String model, boolean web) throws Exception {
        List<String> uniq = new ArrayList<>(new java.util.LinkedHashSet<>(lines)); // a chorus is sent once
        org.json.JSONArray in = new org.json.JSONArray();
        for (int i = 0; i < uniq.size(); i++) in.put(new org.json.JSONObject().put("n", i).put("t", uniq.get(i)));
        String prompt = "Übersetze den Liedtext" + (song.isEmpty() ? "" : " von " + song) + " originalgetreu in die Sprache mit dem Code \"" + lang + "\". "
                + (web ? "Suche zuerst im Internet, worum es in dem Lied geht und was Slang, Redewendungen, Namen und Anspielungen darin bedeuten. " : "")
                + "Lies dann das ganze Lied, bevor du übersetzt: wer spricht zu wem, in welchem Ton. "
                + "Gib die gemeinte Bedeutung wieder: Slang, Umgangssprache, Schimpfwörter und Redewendungen so, wie man sie in der Zielsprache wirklich sagt, nicht Wort für Wort, "
                + "nichts beschönigen, nichts erklären, nichts dazuerfinden. Geht ein Satz über mehrere Zeilen, übersetze ihn als einen Satz und verteile ihn wieder auf dieselben Zeilen. "
                + "Sprachbilder müssen in der Zielsprache einen Sinn ergeben. Prüfe zum Schluss jede Zeile: Würde ein Muttersprachler das so sagen oder singen? Wenn nicht, formuliere sie neu, ohne den Sinn zu ändern. "
                + "Gleiche Wörter und Anreden bleiben im ganzen Lied gleich. Die Zeilen können Dialekt sein, auch algerisches Arabisch (Darja) in arabischer Schrift oder in "
                + "lateinischen Buchstaben mit Ziffern (3 = ع, 7 = ح, 9 = ق), gemischt mit Französisch. Zeilen, die schon in der Zielsprache sind, bleiben unverändert. "
                + "Antworte nur mit einem JSON-Array: für jede Eingabezeile ein Objekt mit derselben Nummer n und der Übersetzung t.\n\n" + in;
        org.json.JSONObject str = new org.json.JSONObject().put("type", "STRING"), num = new org.json.JSONObject().put("type", "INTEGER");
        org.json.JSONObject item = new org.json.JSONObject().put("type", "OBJECT").put("properties", new org.json.JSONObject().put("n", num).put("t", str))
                .put("required", new org.json.JSONArray().put("n").put("t"));
        org.json.JSONArray a = new org.json.JSONArray(geminiAsk(prompt, new org.json.JSONObject().put("type", "ARRAY").put("items", item), key, model, web, 40_000));
        java.util.Map<Integer, String> got = new java.util.HashMap<>();
        for (int i = 0; i < a.length(); i++) { org.json.JSONObject o = a.optJSONObject(i); if (o != null) got.put(o.optInt("n", -1), o.optString("t")); }
        return fill(lines, uniq, got);
    }

    /** One Gemini request that must answer in JSON of `schema`; returns that JSON text. The key goes in a header, never in the address. */
    static String geminiAsk(String prompt, org.json.JSONObject schema, String key, String model, boolean web, int readMs) throws Exception {
        // the big model thinks for a minute by default, "low" answers in seconds; the small one gets the time instead
        return geminiAsk(prompt, schema, key, model, web, readMs, model.contains("lite") ? "high" : "low");
    }

    /** For someone who waits for the answer: hardly any thinking, the fastest model first, the next one joins in after a moment. */
    static String geminiQuick(String prompt, org.json.JSONObject schema, String key, int maxMs) throws Exception {
        List<java.util.concurrent.Callable<String>> tries = new ArrayList<>();
        for (String m : new String[] {"gemini-3.1-flash-lite", "gemini-3.6-flash", "gemini-flash-latest"}) tries.add(() -> {
            long t = System.currentTimeMillis();
            try {
                String a = geminiAsk(prompt, schema, key, m, false, maxMs, m.endsWith("-latest") ? "low" : "minimal"); // the newest one knows no "minimal"
                android.util.Log.i("ffai", m + " " + (System.currentTimeMillis() - t) + " ms");
                return a;
            } catch (Exception e) {
                String w = String.valueOf(e.getMessage());
                android.util.Log.i("ffai", m + " " + (System.currentTimeMillis() - t) + " ms " + (w.startsWith("HTTP ") ? w : e.getClass().getSimpleName()));
                throw e;
            }
        });
        return first(tries, 2000, maxMs);
    }

    private static String geminiAsk(String prompt, org.json.JSONObject schema, String key, String model, boolean web, int readMs, String think) throws Exception {
        org.json.JSONObject req = new org.json.JSONObject()
                .put("contents", new org.json.JSONArray().put(new org.json.JSONObject().put("parts", new org.json.JSONArray().put(new org.json.JSONObject().put("text", prompt)))))
                .put("generationConfig", new org.json.JSONObject()
                        .put("thinkingConfig", new org.json.JSONObject().put("thinkingLevel", think))
                        .put("responseMimeType", "application/json").put("responseSchema", schema));
        if (web) req.put("tools", new org.json.JSONArray().put(new org.json.JSONObject().put("google_search", new org.json.JSONObject())));
        String body = post("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent", req.toString(),
                "application/json; charset=UTF-8", key, readMs);
        org.json.JSONArray parts = new org.json.JSONObject(body).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) sb.append(parts.getJSONObject(i).optString("text"));
        return sb.toString();
    }

    /** Asks with web search and returns the first candidate with its groundingMetadata. Plain text: 2.5 has no schema beside a tool. */
    static org.json.JSONObject geminiWeb(String prompt, String key, String model, int readMs) throws Exception {
        org.json.JSONObject req = new org.json.JSONObject()
                .put("contents", new org.json.JSONArray().put(new org.json.JSONObject().put("parts", new org.json.JSONArray().put(new org.json.JSONObject().put("text", prompt)))))
                .put("tools", new org.json.JSONArray().put(new org.json.JSONObject().put("google_search", new org.json.JSONObject())));
        return new org.json.JSONObject(post("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent", req.toString(),
                "application/json; charset=UTF-8", key, readMs)).getJSONArray("candidates").getJSONObject(0);
    }

    /** `text` spoken by a Gemini speech model: a WAV file (24 kHz, mono, 16 bit). `text` is read word for word, `style` says how. */
    static byte[] geminiSpeech(String text, String style, String voice, String key, String model, int readMs) throws Exception {
        org.json.JSONObject part = new org.json.JSONObject().put("text", text).put("speech_metadata", new org.json.JSONObject().put("style", style));
        org.json.JSONObject req = new org.json.JSONObject()
                .put("contents", new org.json.JSONArray().put(new org.json.JSONObject().put("role", "user").put("parts", new org.json.JSONArray().put(part))))
                .put("generationConfig", new org.json.JSONObject().put("responseModalities", new org.json.JSONArray().put("AUDIO"))
                        .put("speechConfig", new org.json.JSONObject().put("voiceConfig", new org.json.JSONObject().put("voice", voice))));
        String body = post("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent", req.toString(), "application/json; charset=UTF-8", key, readMs, 16 << 20); // 64 KB per second of speech: MAX_BYTES ends after 32 s, a block has about 60
        return android.util.Base64.decode(new org.json.JSONObject(body).getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("data"), android.util.Base64.DEFAULT);
    }

    /** The answers (by number in `uniq`) for every line; a few missing ones stay as sung, null when more than a fifth is missing. */
    static String[] fill(List<String> lines, List<String> uniq, java.util.Map<Integer, String> got) {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        for (int i = 0; i < uniq.size(); i++) { String t = got.get(i); if (t != null && !t.trim().isEmpty()) m.put(uniq.get(i), t); }
        if (m.size() * 5 < uniq.size() * 4) return null;
        String[] r = new String[lines.size()];
        for (int i = 0; i < r.length; i++) r[i] = m.getOrDefault(lines.get(i), lines.get(i));
        return r;
    }

    /** Best first; "+web" may search the web, which free keys are refused at once. The big model is often overloaded, so the others join in. */
    static final String[] GEMINI = {"gemini-flash-latest+web", "gemini-flash-latest", "gemini-3.6-flash", "gemini-flash-lite-latest", "gemini-3.1-flash-lite"};

    private static void checkFirst() throws Exception {
        java.util.concurrent.Callable<String> slow = () -> { Thread.sleep(5000); return "slow"; }, bad = () -> { throw new java.io.IOException("HTTP 503"); }, good = () -> "good",
                key = () -> { throw new java.io.IOException("HTTP 400 key"); };
        assert first(java.util.Arrays.asList(bad, slow, good), 50, 2000).equals("good"); // failed and slow ones are overtaken
        for (List<java.util.concurrent.Callable<String>> c : java.util.Arrays.asList(java.util.Arrays.asList(bad, bad), java.util.Arrays.asList(key, good), java.util.Arrays.asList(slow)))
            try { first(c, 50, 200); assert false; } catch (java.io.IOException x) { assert c.get(0) != key || x.getMessage().endsWith(" key"); }
    }

    /** The first good answer: the next try starts when one fails or after `wait` ms without an answer, the earlier ones keep running. A wrong key ends it. */
    static <T> T first(List<java.util.concurrent.Callable<T>> tries, long wait, long max) throws Exception {
        java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "ff-gemini"); t.setDaemon(true); return t; });
        java.util.concurrent.CompletionService<T> done = new java.util.concurrent.ExecutorCompletionService<>(ex);
        long end = System.currentTimeMillis() + max, left;
        Exception last = new java.net.SocketTimeoutException();
        int next = 0, open = 0;
        try {
            while ((next < tries.size() || open > 0) && (left = end - System.currentTimeMillis()) > 0) {
                if (next < tries.size()) { done.submit(tries.get(next++)); open++; }
                java.util.concurrent.Future<T> f = done.poll(next < tries.size() ? Math.min(wait, left) : left, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (f == null) continue;
                open--;
                try { return f.get(); }
                catch (java.util.concurrent.ExecutionException e) {
                    last = e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
                    if (String.valueOf(last.getMessage()).endsWith(" key")) throw last;
                }
            }
        } finally { ex.shutdownNow(); }
        throw last;
    }

    /** With a Gemini key: Gemini, and Google Translate only if Gemini fails (geminiNote says why). */
    Lyrics translated(String lang, String geminiKey, String song) throws Exception {
        geminiNote = null;
        if (!geminiKey.isEmpty()) {
            String tl = lang.matches("[a-z]{2,3}") ? lang : "de";
            List<String> lines = new ArrayList<>();
            for (String t : text) if (!t.isEmpty()) lines.add(t);
            List<java.util.concurrent.Callable<Lyrics>> tries = new ArrayList<>();
            for (String m : GEMINI) tries.add(() -> {
                long t0 = System.currentTimeMillis();
                String how = "ok";
                try {
                    String[] t = gemini(lines, tl, geminiKey, song, m.replace("+web", ""), m.endsWith("+web"));
                    Lyrics r = t == null ? null : withText(t);
                    if (r == null) throw new java.io.IOException("few");
                    return r;
                } catch (Exception e) { how = e.getClass().getSimpleName() + (e instanceof java.io.IOException ? " " + e.getMessage() : ""); throw e; }
                finally { android.util.Log.i("fflyrics", m + " " + how + " " + (System.currentTimeMillis() - t0) + " ms"); }
            });
            try { return first(tries, 5000, 45_000); }
            catch (java.io.IOException e) {
                String m = String.valueOf(e.getMessage());
                geminiNote = m.endsWith(" key") || m.contains("HTTP 403") ? "Gemini-Schlüssel ungültig" : m.contains("HTTP 429") ? "Gemini-Kontingent aufgebraucht"
                        : m.equals("few") ? "Gemini lieferte nicht alle Zeilen" : m.contains("HTTP 5") || e instanceof java.net.SocketTimeoutException ? "Gemini ist gerade überlastet" : "Gemini nicht erreichbar";
            } catch (Exception e) { geminiNote = "Gemini hat diesen Text abgelehnt"; }
        }
        return translated(lang);
    }

    /**
     * Google's keyless translate endpoint (the user chose it on 2026-12-17). Each line goes as its own text, so Google detects
     * the language per line (songs mix French and Arabic). Arabic written in Latin letters is first turned into Arabic script by
     * Google Input Tools (one request for all those lines), then translated from Arabic: far better than the raw spelling. Only
     * the lyric lines leave the device: no title, no token. null = already all in that language; Exception = no network or lines lost.
     */
    Lyrics translated(String lang) throws Exception {

        if (!lang.matches("[a-z]{2,3}")) lang = "de";
        List<String> lines = new ArrayList<>();
        for (String t : text) if (!t.isEmpty()) lines.add(t);
        if (lines.isEmpty()) throw new java.io.IOException("empty");
        String[][] d = gtx(lines, "auto", lang);
        String[] t = new String[d.length];
        boolean any = false;
        List<Integer> latinAr = new ArrayList<>();
        for (int i = 0; i < t.length; i++) {
            boolean same = lang.equals(d[i][1]); // already in the target language: keep the line as sung
            t[i] = same ? lines.get(i) : d[i][0];
            any |= !same;
            if ("ar".equals(d[i][1]) && arabizi(lines.get(i))) latinAr.add(i);
        }
        if (!any) return null;
        // Input Tools drops what goes beyond a short text (43 lines in, 8 back), so the lines go in batches of five
        List<Integer> conv = new ArrayList<>();
        List<String> arab = new ArrayList<>();
        for (int from = 0; from < latinAr.size(); from += 5) {
            List<Integer> part = latinAr.subList(from, Math.min(from + 5, latinAr.size()));
            try {
                StringBuilder src = new StringBuilder();
                for (int i : part) src.append(src.length() == 0 ? "" : "\n").append(lines.get(i));
                org.json.JSONArray r = new org.json.JSONArray(post("https://inputtools.google.com/request?itc=ar-t-i0-und&num=1&cp=0&cs=1&ie=utf-8&oe=utf-8&app=demopage",
                        "text=" + java.net.URLEncoder.encode(src.toString(), "UTF-8")));
                String[] ar = r.getJSONArray(1).getJSONArray(0).getJSONArray(1).getString(0).split("\n", -1);
                if ("SUCCESS".equals(r.optString(0)) && ar.length == part.size()) { conv.addAll(part); arab.addAll(java.util.Arrays.asList(ar)); }
            } catch (Exception ignored) {} // optional: the plain translation of these lines stays
        }
        if (!arab.isEmpty()) try {
            String[][] d2 = gtx(arab, "ar", lang);
            for (int k = 0; k < d2.length; k++) if (!d2[k][0].isEmpty()) t[conv.get(k)] = d2[k][0];
        } catch (Exception ignored) {}
        Lyrics r = withText(t);
        if (r == null) throw new java.io.IOException("lines");
        return r;
    }

    /** Tolerant: lines without a start (unsynced lyrics) make the whole thing unusable, so it returns null. */
    static Lyrics fromJson(String json) {
        try {
            org.json.JSONArray a = new org.json.JSONObject(json).optJSONArray("Lyrics");
            if (a == null || a.length() == 0) return null;
            int n = a.length();
            long[] s = new long[n];
            String[] tx = new String[n];
            long[][] ws = new long[n][], we = new long[n][];
            int[][] cs = new int[n][], ce = new int[n][];
            for (int i = 0; i < n; i++) {
                org.json.JSONObject l = a.getJSONObject(i);
                if (!l.has("Start") || l.isNull("Start")) return null;
                s[i] = l.getLong("Start");
                tx[i] = l.optString("Text", "").trim();
                if (i > 0 && s[i] < s[i - 1]) return null; // not in order: not trustworthy
            }
            for (int i = 0; i < n; i++) {
                org.json.JSONArray c = a.getJSONObject(i).optJSONArray("Cues");
                if (c == null || c.length() == 0 || c.length() > MAX_WORDS) continue;
                String t = tx[i];
                int m = c.length();
                long[] cws = new long[m], cwe = new long[m];
                int[] cca = new int[m], ccb = new int[m];
                int prev = 0;
                for (int j = 0; j < m; j++) {
                    org.json.JSONObject o = c.getJSONObject(j);
                    cws[j] = o.optLong("Start", s[i]);
                    int end = o.optInt("EndPosition", 0);
                    if (end <= 0) end = j + 1 < m ? c.getJSONObject(j + 1).optInt("Position", t.length()) : t.length();
                    long next = j + 1 < m ? c.getJSONObject(j + 1).optLong("Start", cws[j]) : i + 1 < n ? s[i + 1] : cws[j] + 3000 * MS;
                    long en = o.optLong("End", 0);
                    cwe[j] = en > cws[j] ? en : Math.max(cws[j], next);
                    cca[j] = prev;
                    ccb[j] = end;
                    prev = end;
                }
                if (cuesOk(cws, cwe, cca, ccb, t.length())) { ws[i] = cws; we[i] = cwe; cs[i] = cca; ce[i] = ccb; }
            }
            return new Lyrics(s, tx, ws, we, cs, ce);
        } catch (Exception e) {
            return null;
        }
    }

    public static void main(String[] x) throws Exception {
        long[] held = hold(new long[] {0, 2000 * MS, 4000 * MS, 6000 * MS, 6100 * MS}, new long[][] {{0}, {2300 * MS}, null, {6050 * MS}, null}, new long[][] {{2500 * MS}, {4400 * MS}, null, {9000 * MS}, null});
        assert held[1] == 2300 * MS && held[2] == 4400 * MS && held[3] == 6000 * MS && held[4] == 7600 * MS;
        // Jellyfin-style cues: "eins zwei" lit 5.0-6.0 s ("eins "), 6.0-7.0 s ("zwei")
        long[][] ws = {{5000 * MS, 6000 * MS}, null, null}, we = {{6000 * MS, 7000 * MS}, null, null};
        int[][] cs = {{0, 5}, null, null}, ce = {{5, 9}, null, null};
        Lyrics l = new Lyrics(new long[] {5000 * MS, 9000 * MS, 12000 * MS}, new String[] {"eins zwei", "drei", ""}, ws, we, cs, ce);
        assert l.lineAt(0) == -1 && l.lineAt(4999 * MS) == -1 && l.lineAt(5000 * MS) == 0;
        assert l.lineAt(8999 * MS) == 0 && l.lineAt(9000 * MS) == 1 && l.lineAt(99999 * MS) == 2;
        assert l.litPos(0, 4000 * MS, true) == 0;
        assert l.litPos(0, 5500 * MS, true) == 2.5f;        // half of the first word
        assert l.litPos(0, 5500 * MS, false) == 5;          // no sweep: whole word as it starts
        assert l.litPos(0, 6000 * MS, true) == 5;
        assert l.litPos(0, 6500 * MS, true) == 7;
        assert l.litPos(0, 8000 * MS, true) == 9;           // after the last word: all
        assert l.litPos(1, 9500 * MS, true) == 4;           // no cues: whole line
        assert l.hasCues() && l.litPos(7, 0, true) == 0;
        assert l.running(0, 5500 * MS) && l.running(0, 4950 * MS) && !l.running(0, 4000 * MS) && !l.running(0, 7000 * MS) && !l.running(1, 9500 * MS);

        // service words: gap between words keeps the earlier word lit, the later one dark
        Lyrics b = new Lyrics(new long[] {10_000 * MS, 20_000 * MS, 30_000 * MS}, new String[] {"Hello, World!", "Same", "x"},
                new long[3][], new long[3][], new int[3][], new int[3][]);
        double[] lt = {10.2, 20.0, 40.0};
        String[] lx = {"hello world", "Different", "x"};
        String[][] w = {{"Hello,", "World!"}, {"Different"}, {"x"}};
        double[][] s = {{10.3, 11.5}, {20.0}, {40.0}}, e = {{11.0, 12.0}, {21.0}, {41.0}};
        Lyrics r = b.withWords(lt, lx, w, s, e);
        assert r != null && r.ws[0] != null && r.ws[1] == null && r.ws[2] == null; // 2: text same but 10 s away; 1: other text
        assert r.start == b.start && b.ws[0] == null;                                  // original untouched
        assert r.cs[0][0] == 0 && r.ce[0][0] == 5 && r.cs[0][1] == 5 && r.ce[0][1] == 13; // "Hello" | ", World!"
        assert r.litPos(0, 10_100 * MS, true) == 0;
        assert r.litPos(0, 10_650 * MS, true) == 2.5f;
        assert r.litPos(0, 11_200 * MS, true) == 5;          // gap: first word stays lit
        assert r.litPos(0, 11_750 * MS, true) == 9;
        assert r.litPos(0, 13_000 * MS, true) == 13;
        assert r.litPos(0, 11_200 * MS, false) == 5 && r.litPos(0, 11_500 * MS, false) == 13;
        // tolerance 0.35 s
        assert b.withWords(new double[] {10.34}, new String[] {"hello world"}, new String[][] {{"hello", "world"}}, new double[][] {{10.4, 11}}, new double[][] {{10.9, 12}}) != null;
        assert b.withWords(new double[] {10.37}, new String[] {"hello world"}, new String[][] {{"hello", "world"}}, new double[][] {{10.4, 11}}, new double[][] {{10.9, 12}}) == null;
        // malformed: non-monotonic words, negative, e < s, huge counts, NaN, lines out of order
        String[][] hw = {{"hello", "world"}};
        String[] hx = {"hello world"};
        double[] h0 = {10};
        assert b.withWords(h0, hx, hw, new double[][] {{11, 10.5}}, new double[][] {{11.5, 12}}) == null;
        assert b.withWords(h0, hx, hw, new double[][] {{-1, 11}}, new double[][] {{1, 12}}) == null;
        assert b.withWords(h0, hx, hw, new double[][] {{11, 12}}, new double[][] {{10, 13}}) == null;
        assert b.withWords(h0, hx, hw, new double[][] {{Double.NaN, 12}}, new double[][] {{13, 14}}) == null;
        assert b.withWords(new double[] {20, 10}, new String[] {"a", "b"}, new String[][] {null, null}, new double[2][], new double[2][]) == null;
        String[] many = new String[MAX_WORDS + 1];
        java.util.Arrays.fill(many, "a");
        assert b.withWords(h0, hx, new String[][] {many}, new double[][] {new double[many.length]}, new double[][] {new double[many.length]}) == null;
        // overlapping windows are clipped, not rejected; punctuation-only words are dropped
        Lyrics o = b.withWords(h0, hx, new String[][] {{"hello", "-", "world"}}, new double[][] {{10, 10.5, 10.8}}, new double[][] {{11, 10.9, 12}});
        assert o != null && o.ws[0].length == 2 && o.we[0][0] == o.ws[0][1];
        assert wordsUrl("http://10.0.0.5:8095/status.json", "ab-12").equals("http://10.0.0.5:8095/words/ab-12");
        assert wordsUrl("http://10.0.0.5:8095/status.json", "../x") == null && wordsUrl("ftp://h/s", "a") == null && wordsUrl("", "a") == null;
        // translation: same starts, no cues, empty lines stay empty and are not sent, a lost or extra line is rejected
        Lyrics tr = l.withText(new String[] {"one two", "three"});
        assert tr != null && tr.start == l.start && tr.text[0].equals("one two") && tr.text[1].equals("three") && tr.text[2].isEmpty() && tr.ws[2] == null;
        assert tr.litPos(0, 6000 * MS, true) == 3.5f && tr.litPos(0, 5500 * MS, true) == 1.75f;          // line 0 had words 5.0-7.0 s: "one two" sweeps in that window
        assert tr.litPos(1, 10_500 * MS, true) == 2.5f;        // line 1 no words: until the next line (9-12 s), half of "three"
        assert tr.litPos(1, 13_000 * MS, true) == 5;
        assert l.withText(new String[] {"one two"}) == null && l.withText(new String[] {"a", "b", "c"}) == null;
        assert arabizi("Ana li 3cha9tek") && !arabizi("أنا") && !arabizi("123 !") && arabizi("Hello");
        java.util.Map<Integer, String> got = new java.util.HashMap<>();
        got.put(0, "eins"); got.put(1, "zwei"); got.put(2, "drei"); got.put(3, "vier");
        List<String> u = java.util.Arrays.asList("a", "b", "c", "d", "e");
        assert java.util.Arrays.equals(fill(java.util.Arrays.asList("a", "b", "a", "c", "d", "e"), u, got), new String[] {"eins", "zwei", "eins", "drei", "vier", "e"}) : "chorus and one missing line";
        got.remove(3);
        assert fill(u, u, got) == null : "too many missing";
        checkFirst();
        System.out.println("Lyrics OK");
    }
}
