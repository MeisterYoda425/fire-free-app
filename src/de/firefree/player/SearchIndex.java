package de.firefree.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Local, spelling-forgiving search: an index of all songs, albums, artists and playlists (name, album, artist, type) and of films and series.
 * The scoring is plain Strings (JVM self-test in main()); the network/disk/Android side lives in {@link Net}.
 * Words are folded one by one with AudioLogic.fold ("Don't" -> "dont", "Beyoncé" -> "beyonce").
 */
final class SearchIndex {
    /** One entry. json = compact item JSON (what Track.of / Jf.item / PhoneAlbum need), kept as text. */
    static final class E {
        final String id, name, album, artist, type, json;
        final int plays;
        final String[] nw, aw, alw;
        final String nameFold, nj, aj; // nj/aj: name and artist as one search word ("Spider-Man" -> "spiderman")

        E(String id, String name, String album, String artist, String type, int plays, String json) {
            this.id = id; this.name = name == null ? "" : name; this.album = album == null ? "" : album; this.artist = artist == null ? "" : artist;
            this.type = type; this.plays = plays; this.json = json;
            nw = words(this.name); aw = words(this.artist); alw = words(this.album);
            nameFold = AudioLogic.fold(this.name);
            nj = key(this.name); aj = key(this.artist);
        }
    }

    final List<E> all = new ArrayList<>();

    void add(E e) { all.add(e); }

    /** Folded for searching: ß = ss and ä/ae, ö/oe, ü/ue are the same (both sides go through here). */
    static String key(String s) {
        return AudioLogic.fold((s == null ? "" : s).replace("ß", "ss")).replace("ae", "a").replace("oe", "o").replace("ue", "u");
    }

    static String[] words(String s) {
        List<String> l = new ArrayList<>();
        for (String p : (s == null ? "" : s).split("[^\\p{L}\\p{N}'’\\p{M}]+")) {
            String f = key(p);
            if (!f.isEmpty()) l.add(f);
        }
        return l.toArray(new String[0]);
    }

    /** Damerau-Levenshtein (adjacent swap = 1); cap + 1 when larger than cap. */
    static int dist(String a, String b, int cap) {
        if (Math.abs(a.length() - b.length()) > cap) return cap + 1;
        int[] p2 = null, p = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] c = new int[b.length() + 1];
            c[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                c[j] = Math.min(Math.min(p[j] + 1, c[j - 1] + 1), p[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) c[j] = Math.min(c[j], p2[j - 2] + 1);
            }
            p2 = p; p = c;
        }
        return Math.min(p[b.length()], cap + 1);
    }

    /** How well one query word fits one of the words: exact 100, prefix 80, inside 50, typo 40/30 (1/2 edits; 1 from 4 letters, 2 from 8), typo in a word still being typed 20. 0 = no. */
    static int wordQ(String q, String[] ws) {
        int best = 0, cap = q.length() >= 8 ? 2 : q.length() >= 4 ? 1 : 0;
        for (String w : ws) {
            int s;
            if (w.equals(q)) return 100;
            else if (w.startsWith(q)) s = 80;
            else if (q.length() >= 3 && w.contains(q)) s = 50;
            else if (cap > 0 && w.length() >= 3) { int d = dist(q, w, cap); s = d <= cap ? 50 - 10 * d : q.length() >= 5 && w.length() > q.length() && dist(q, w.substring(0, q.length()), 1) <= 1 ? 20 : 0; }
            else s = 0;
            if (s > best) best = s;
        }
        return best;
    }

    /** 0 = no hit; else higher is better. Every query word must fit; name beats artist beats album; exact/prefix beat typos; plays break ties. */
    static int score(String[] qw, E e) { return score(qw, e, 0); }

    /** `miss`: how many query words may fit nowhere. */
    private static int score(String[] qw, E e, int miss) {
        if (qw.length == 0) return 0;
        String qf = String.join("", qw);
        int sum = 0;
        for (String q : qw) {
            int s = Math.max(wordQ(q, e.nw) * 10, Math.max(wordQ(q, e.aw) * 7, wordQ(q, e.alw) * 5));
            if (s == 0 && --miss < 0) return joined(qf, e);
            sum += s;
        }
        int sc = sum / qw.length;
        if (e.nj.equals(qf)) sc += 600;
        else if (e.nj.startsWith(qf)) sc += 200;
        return sc + Math.min(e.plays, 50);
    }

    /** Words written together or apart ("spiderman" for "Spider-Man", "acdc" for "AC/DC"). */
    private static int joined(String qf, E e) {
        if (qf.length() < 4) return 0;
        int s = e.nj.equals(qf) ? 1500 : e.nj.startsWith(qf) ? 950 : e.aj.equals(qf) ? 700 : qf.length() >= 6 && e.nj.contains(qf) ? 480 : 0;
        return s == 0 ? 0 : s + Math.min(e.plays, 50);
    }

    static boolean video(String type) { return "Movie".equals(type) || "Series".equals(type); }

    /** Ids of the films and series that fit, best first. Mere typo matches are left out when something fits much better. */
    List<String> films(String query, int limit) {
        List<String> ids = new ArrayList<>();
        String[] qw = words(query);
        int best = 0;
        for (E e : search(query, VIDEO, limit * 2)) { // an original title is a second entry with the same id
            int s = score(qw, e, qw.length);
            if (best == 0) best = s;
            if (s * 2 >= best && !ids.contains(e.id) && ids.size() < limit) ids.add(e.id);
        }
        return ids;
    }

    static final String VIDEO = "video";

    /** Best hits of one type (null = all music, VIDEO = films and series), best first. If nothing fits all of three or more words, one may be wrong. */
    List<E> search(String query, String type, int limit) {
        String[] qw = words(query);
        final List<int[]> hit = new ArrayList<>();
        for (int miss = 0; miss <= (qw.length >= 3 ? 1 : 0) && hit.isEmpty(); miss++) for (int i = 0; i < all.size(); i++) {
            E e = all.get(i);
            if (type == null || type == VIDEO ? video(e.type) != (type == VIDEO) : !type.equals(e.type)) continue;
            int s = score(qw, e, miss);
            if (s > 0) hit.add(new int[] {i, s});
        }
        Collections.sort(hit, (x, y) -> x[1] != y[1] ? y[1] - x[1] : x[0] - y[0]);
        List<E> out = new ArrayList<>();
        for (int i = 0; i < hit.size() && i < limit; i++) out.add(all.get(hit.get(i)[0]));
        return out;
    }

    /** "X von Y": songs (or albums) called like `title` by an artist called or sounding like `artist`. */
    List<E> titleBy(String title, String artist, String type, int limit) {
        List<E> out = new ArrayList<>();
        for (E e : heard(title, type, 200)) if (out.size() < limit && by(artist, e.artist)) out.add(e);
        return out;
    }

    /** "den Ärzten" -> "Ärzten". */
    private static String bare(String s) { return s.replaceFirst("(?i)^(?:die|der|das|den|dem|the) ", ""); }

    private static boolean by(String said, String artist) {
        String a = key(said), b = key(artist);
        if (a.isEmpty() || b.isEmpty()) return false;
        if (b.contains(a) || a.contains(b) && b.length() >= 4) return true;
        String s = sounds(said);
        if (s.length() >= 3 && s.equals(sounds(artist))) return true;
        String[] ws = words(artist);
        for (String w : words(bare(said))) if (wordQ(w, ws) < 30) return false;
        return true;
    }

    /** search(), and if nothing is spelled like it: what sounds the same to German ears ("Billy Eilisch"). */
    List<E> heard(String query, String type, int limit) {
        List<E> l = search(query, type, limit);
        if (l.isEmpty()) l = search(bare(query), type, limit);
        String s = sounds(query);
        if (!l.isEmpty() || s.length() < 3) return l;
        for (E e : all) if (l.size() < limit && (type == null ? !video(e.type) : type.equals(e.type)) && s.equals(sounds(e.name))) l.add(e);
        return l;
    }

    /** Kölner Phonetik of the whole phrase as one word. */
    static String sounds(String text) {
        String w = key(text).replaceAll("[^a-z]", "");
        StringBuilder o = new StringBuilder();
        char last = '-';
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i), p = i > 0 ? w.charAt(i - 1) : '-', n = i + 1 < w.length() ? w.charAt(i + 1) : '-';
            String k;
            if (c == 'h') continue;
            if ("aeiouyj".indexOf(c) >= 0) k = "0";
            else if (c == 'b' || c == 'p') k = c == 'p' && n == 'h' ? "3" : "1";
            else if (c == 'd' || c == 't') k = "csz".indexOf(n) >= 0 ? "8" : "2";
            else if ("fvw".indexOf(c) >= 0) k = "3";
            else if ("gkq".indexOf(c) >= 0) k = "4";
            else if (c == 'c') k = "sz".indexOf(p) < 0 && "ahkoqux".indexOf(n) >= 0 || i == 0 && "lr".indexOf(n) >= 0 ? "4" : "8";
            else if (c == 'x') k = "ckq".indexOf(p) >= 0 ? "8" : "48";
            else k = c == 'l' ? "5" : c == 'm' || c == 'n' ? "6" : c == 'r' ? "7" : "8";
            for (char d : k.toCharArray()) { if (d != last && (d != '0' || o.length() == 0)) o.append(d); last = d; }
        }
        return o.toString();
    }

    /** Best of the hits for a spoken name: called exactly like it in the order playlist, artist, album, others; else the first. */
    private static E first(List<E> hits, String name) {
        String k = key(name);
        E best = null;
        int top = 0;
        for (E e : hits) {
            int r = !e.nj.equals(k) ? 0 : "Playlist".equals(e.type) ? 4 : "MusicArtist".equals(e.type) ? 3 : "MusicAlbum".equals(e.type) ? 2 : 1;
            if (r > top) { top = r; best = e; }
        }
        return best != null ? best : hits.isEmpty() ? null : hits.get(0);
    }

    /** Music called exactly like this. */
    private E named(String name) {
        String k = key(name);
        List<E> l = new ArrayList<>();
        if (!k.isEmpty()) for (E e : all) if (e.nj.equals(k) && !video(e.type)) l.add(e);
        l.sort((x, y) -> y.plays - x.plays);
        return first(l, name);
    }

    /** What a voice request means in this library, null = nothing fits. */
    E best(AutoIds.Ask a) {
        if (a.whole.isEmpty()) return null;
        for (String s : new String[] {a.raw, a.whole}) { E e = named(s); if (e != null) return e; } // really called like the whole phrase ("Radio Ga Ga")
        if (a.artist != null) {
            for (String t : "MusicAlbum".equals(a.type) ? new String[] {"MusicAlbum", "Audio"} : new String[] {"Audio", "MusicAlbum"}) {
                List<E> l = titleBy(a.title, a.artist, t, 20);
                if (!l.isEmpty()) return first(l, a.title);
            }
        } else if (a.type != null) {
            E e = first(heard(a.title, a.type, 20), a.title);
            if (e != null) return e;
        }
        E e = first(heard(a.whole, null, 40), a.whole);
        if (e == null && a.artist != null) e = first(heard(a.artist, "MusicArtist", 5), a.artist);
        if (e == null && a.type != null) e = first(heard(a.title, null, 40), a.title);
        return e;
    }

    /** The song for a lyrics hit: same title and artist (folded), else the only song with that title, else "title - artist" file names in either order. */
    E match(String artist, String title, String file) {
        String ft = AudioLogic.fold(title), fa = AudioLogic.fold(artist), ff = AudioLogic.fold(file);
        E byTitle = null;
        int n = 0;
        for (E e : all) {
            if (!"Audio".equals(e.type)) continue;
            if (!ft.isEmpty() && e.nameFold.equals(ft)) {
                String ea = AudioLogic.fold(e.artist);
                if (!fa.isEmpty() && (ea.equals(fa) || ea.contains(fa) || fa.contains(ea))) return e;
                if (byTitle == null || e.plays > byTitle.plays) byTitle = e;
                n++;
            }
        }
        if (n == 1 || n > 1 && fa.isEmpty()) return byTitle;
        if (!ff.isEmpty()) for (E e : all) {
            if (!"Audio".equals(e.type)) continue;
            String ea = AudioLogic.fold(e.artist);
            if (ff.equals(e.nameFold + ea) || ff.equals(ea + e.nameFold)) return e;
        }
        return null;
    }

    // ------------------------------------------------------------------ network, disk cache, Android (only touched on the device)
    static final class Net {
        static volatile SearchIndex CUR;
        private static volatile long loaded;
        private static volatile boolean busy;
        static final long MAX_AGE = 6L * 3600_000L;

        private static volatile Runnable waiting;

        /** For a search page that opens: asks the server again after two minutes, so a song just loaded is found. `ready` runs (background thread) with the stored and again with the new index, so a search typed meanwhile can be repeated. */
        static void ensure(Jf jf, Runnable ready) {
            boolean old = System.currentTimeMillis() - loaded > 120_000L;
            waiting = old ? ready : null;
            ensure(jf, old);
        }

        /** Background thread: gives an index that is just being loaded a moment, so its hits do not come after the others. */
        static void await(long ms) {
            for (long end = System.currentTimeMillis() + ms; CUR == null && busy && System.currentTimeMillis() < end; ) try { Thread.sleep(40); } catch (InterruptedException e) { return; }
        }

        static boolean ready() { return CUR != null && !CUR.all.isEmpty(); }

        /** Loads the stored index at once and asks the server again when it is older than 6 h (force = pull-to-refresh). Background thread, returns at once. */
        static void ensure(Jf jf, boolean force) {
            if (busy || !force && CUR != null && System.currentTimeMillis() - loaded < MAX_AGE) return;
            busy = true;
            Thread t = new Thread(() -> {
                try {
                    final String key = DataCache.key(jf.user(), "searchindex", "v4");
                    DataCache.of(jf.ctx.getFilesDir()).swr(key, "searchindex", force ? 0 : MAX_AGE, () -> build(jf), new DataCache.Sink() {
                        @Override public void data(String json, boolean cached) {
                            try { CUR = parse(json); loaded = System.currentTimeMillis(); } catch (Exception ignored) { return; }
                            Runnable r = waiting;
                            if (r != null) r.run();
                        }
                        @Override public void fail(boolean hadCache) {}
                    });
                } catch (Throwable ignored) {
                } finally { busy = false; waiting = null; }
            }, "ff-searchindex");
            t.setDaemon(true);
            t.start();
        }

        private static final String[] KEEP = {"Id", "Name", "Type", "Album", "AlbumId", "AlbumArtist", "AlbumPrimaryImageTag", "ImageTags", "RunTimeTicks", "ChildCount", "ProductionYear", "OriginalTitle"};

        private static void page(Jf jf, String path, org.json.JSONArray out) throws Exception {
            int total = Integer.MAX_VALUE;
            for (int start = 0; start < total; start += 500) {
                org.json.JSONObject o = new org.json.JSONObject(jf.http("GET", path + "&StartIndex=" + start + "&Limit=500", null));
                org.json.JSONArray a = o.optJSONArray("Items");
                if (a == null || a.length() == 0) break;
                for (int i = 0; i < a.length(); i++) {
                    org.json.JSONObject s = a.getJSONObject(i), k = new org.json.JSONObject();
                    for (String key : KEEP) if (s.has(key)) k.put(key, s.get(key));
                    org.json.JSONArray ar = s.optJSONArray("Artists");
                    if (ar != null && ar.length() > 0) k.put("Artists", new org.json.JSONArray().put(ar.optString(0)));
                    org.json.JSONObject ud = s.optJSONObject("UserData");
                    if (ud != null && ud.optInt("PlayCount") > 0) k.put("UserData", new org.json.JSONObject().put("PlayCount", ud.optInt("PlayCount")));
                    out.put(k);
                }
                total = o.optInt("TotalRecordCount", out.length());
                if (a.length() < 500) break;
            }
        }

        static String songKey(org.json.JSONObject o) {
            org.json.JSONArray ar = o.optJSONArray("Artists");
            return o.optString("Type") + "|" + o.optString("Name").toLowerCase(java.util.Locale.ROOT) + "|" + (ar == null || ar.length() == 0 ? o.optString("AlbumArtist") : ar.optString(0)).toLowerCase(java.util.Locale.ROOT); // 400 songs only have an album artist
        }

        /** Songs, artists (all of them), albums (music scope) and playlists as one JSON array. Throws when the server cannot be reached. */
        static String build(Jf jf) throws Exception {
            org.json.JSONArray out = new org.json.JSONArray();
            String u = "userId=" + jf.user();
            MusicApi api = new MusicApi(jf);
            String[] docs = {api.allAlbumsJson(), api.artistsJson("")}, types = {"MusicAlbum", "MusicArtist"};
            for (int d = 0; d < 2; d++) {
                String doc = docs[d];
                org.json.JSONArray a = new org.json.JSONObject(doc).optJSONArray("Items");
                for (int i = 0; a != null && i < a.length(); i++) {
                    org.json.JSONObject s = a.getJSONObject(i), k = new org.json.JSONObject();
                    for (String key : KEEP) if (s.has(key)) k.put(key, s.get(key));
                    k.put("Type", types[d]);
                    out.put(k);
                }
            }
            page(jf, "/Items?" + u + "&IncludeItemTypes=Audio&Recursive=true&SortBy=SortName" + jf.musicScope() + MusicApi.ART, out);
            if (!jf.musicScope().isEmpty()) { // songs that only live in a playlist store; a song that is in both counts once
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (int i = 0; i < out.length(); i++) seen.add(songKey(out.getJSONObject(i)));
                org.json.JSONArray more = new org.json.JSONArray();
                for (String id : jf.playlistStores()) page(jf, "/Items?" + u + "&IncludeItemTypes=Audio&Recursive=true&SortBy=SortName&ParentId=" + id + MusicApi.ART, more);
                for (int i = 0; i < more.length(); i++) if (seen.add(songKey(more.getJSONObject(i)))) out.put(more.getJSONObject(i));
            }
            try { page(jf, "/Items?" + u + "&IncludeItemTypes=Playlist&Recursive=true&SortBy=SortName" + MusicApi.ART, out); } catch (Exception ignored) {}
            try { page(jf, "/Items?" + u + "&IncludeItemTypes=Movie,Series&Recursive=true&CollapseBoxSetItems=false&SortBy=SortName&Fields=OriginalTitle&EnableImages=false", out); } catch (Exception ignored) {}
            return out.toString();
        }

        static SearchIndex parse(String json) throws Exception {
            SearchIndex ix = new SearchIndex();
            org.json.JSONArray a = new org.json.JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String type = o.optString("Type"), orig = o.isNull("OriginalTitle") ? "" : o.optString("OriginalTitle");
                if (video(type) && !orig.isEmpty() && !orig.equals(o.optString("Name"))) ix.add(new E(o.optString("Id"), orig, "", "", type, 0, ""));
                org.json.JSONArray ar = o.optJSONArray("Artists");
                String artist = "Audio".equals(type) && ar != null && ar.length() > 0 ? ar.optString(0) : o.optString("AlbumArtist", "");
                org.json.JSONObject ud = o.optJSONObject("UserData");
                ix.add(new E(o.optString("Id"), o.optString("Name"), "Audio".equals(type) ? o.optString("Album", "") : "", artist, type, ud == null ? 0 : ud.optInt("PlayCount"), o.toString()));
            }
            return ix;
        }

        /** Index of the downloaded songs (works without the server). */
        static SearchIndex downloaded(android.content.Context c) {
            SearchIndex ix = new SearchIndex();
            for (DownloadLogic.Entry d : Downloads.done(c)) {
                if (!d.isAudio()) continue;
                String json = d.raw;
                try {
                    if (json == null || json.isEmpty()) {
                        org.json.JSONObject o = new org.json.JSONObject().put("Id", d.id).put("Name", d.title).put("Album", d.album == null ? "" : d.album)
                                .put("AlbumArtist", d.albumArtist == null ? "" : d.albumArtist).put("AlbumId", d.albumId).put("Type", "Audio")
                                .put("Artists", new org.json.JSONArray().put(d.artist == null ? "" : d.artist)).put("RunTimeTicks", d.runMs * 10_000L);
                        json = o.toString();
                    }
                } catch (Exception ex) { continue; }
                ix.add(new E(d.id, d.title, d.album, d.artist, "Audio", 0, json));
            }
            return ix;
        }

        /** The track with its media sources (the index only holds names and ids): fetched unless it is downloaded; `then` runs on the main thread. */
        static void full(android.content.Context c, Jf jf, AudioPlayer.Track t, java.util.function.Consumer<AudioPlayer.Track> then) {
            final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
            if (t.raw == null || t.raw.has("MediaSources") || Downloads.isDone(c, t.id())) { then.accept(t); return; }
            Thread th = new Thread(() -> {
                AudioPlayer.Track f = t;
                try {
                    List<org.json.JSONObject> l = new MusicApi(jf).list("/Items?userId=" + jf.user() + "&Ids=" + t.id() + "&Fields=MediaSources,Genres" + MusicApi.ART);
                    if (!l.isEmpty()) f = AudioPlayer.Track.of(l.get(0));
                } catch (Exception ignored) {}
                final AudioPlayer.Track r = f;
                ui.post(() -> then.accept(r));
            }, "ff-full");
            th.setDaemon(true);
            th.start();
        }

        /** statusUrl pref, else http://<jellyfin host>:8095/status.json (same rule as the now-playing screen). */
        static String statusUrl(Jf jf) {
            String s = jf.prefs.getString("statusUrl", "");
            if (!s.isEmpty()) return s;
            try {
                java.net.URI u = new java.net.URI(Jf.base);
                return u.getHost() == null ? null : "http://" + u.getHost() + ":8095/status.json";
            } catch (Exception e) { return null; }
        }

        private static volatile boolean noLyricSearch; // the server answered 404 once: no more asking this session

        /** GET <server origin>/lyrics/search; no token, 4 s, no redirects. null = not available (404 / unreachable); the array otherwise. */
        static org.json.JSONArray lyrics(Jf jf, String q) {
            if (noLyricSearch) return null;
            try {
                String w = Lyrics.wordsUrl(statusUrl(jf), "a");
                if (w == null) return null;
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(w.substring(0, w.length() - "/words/a".length()) + "/lyrics/search?limit=20&q="
                        + java.net.URLEncoder.encode(q, "UTF-8")).openConnection();
                try {
                    c.setConnectTimeout(3000);
                    c.setReadTimeout(4000);
                    c.setInstanceFollowRedirects(false);
                    int code = c.getResponseCode();
                    if (code == 404) { noLyricSearch = true; return null; }
                    if (code != 200) return null;
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    try (java.io.InputStream in = c.getInputStream()) { for (int r; (r = in.read(buf)) > 0 && bo.size() < (1 << 20); ) bo.write(buf, 0, r); }
                    return new org.json.JSONArray(bo.toString("UTF-8"));
                } finally { c.disconnect(); }
            } catch (Exception e) { return null; }
        }
    }

    public static void main(String[] x) {
        SearchIndex ix = new SearchIndex();
        ix.add(new E("1", "Don't Stop Me Now", "Jazz", "Queen", "Audio", 5, "{}"));
        ix.add(new E("2", "Linkin Park", "", "", "MusicArtist", 0, "{}"));
        ix.add(new E("3", "Halo", "I Am... Sasha Fierce", "Beyoncé", "Audio", 0, "{}"));
        ix.add(new E("4", "Beyoncé", "", "", "MusicArtist", 0, "{}"));
        ix.add(new E("5", "Numb", "Meteora", "Linkin Park", "Audio", 0, "{}"));
        ix.add(new E("6", "Stop", "", "Spice Girls", "Audio", 0, "{}"));
        ix.add(new E("7", "Bohemian Rhapsody", "A Night at the Opera", "Queen", "Audio", 0, "{}"));
        assert ix.search("dont stop", null, 5).get(0).id.equals("1") : "apostrophe";
        assert ix.search("Don't Stop", "Audio", 5).get(0).id.equals("1");
        assert ix.search("linkn park", "MusicArtist", 5).get(0).id.equals("2") : "typo";
        assert ix.search("linkn park", null, 5).get(0).id.equals("2") : "artist exact beats song by artist";
        assert ix.search("beyonce", null, 5).get(0).id.equals("4") && ix.search("beyonce", "Audio", 5).get(0).id.equals("3") : "accents";
        assert ix.search("bohemain rapsody", null, 5).get(0).id.equals("7") : "two typos, swap";
        assert ix.search("stop", "Audio", 5).get(0).id.equals("6") : "exact name beats prefix/inside";
        assert ix.search("queen bohem", null, 5).get(0).id.equals("7") : "artist + name prefix";
        assert ix.search("zzzz", null, 5).isEmpty() && ix.search("", null, 5).isEmpty();
        assert ix.search("sto", null, 5).size() >= 2 : "prefix";
        assert dist("linkn", "linkin", 2) == 1 && dist("teh", "the", 2) == 1 && dist("abc", "xyz", 2) == 3;
        assert ix.match("queen", "Don't stop me now", "").id.equals("1") && ix.match("", "numb", "").id.equals("5") && ix.match("x", "nothing", "") == null;
        assert ix.match("", "x", "Stop - Spice Girls").id.equals("6") : "file name 'title - artist'";
        // films and series: typos, original title, joined words, umlauts, one wrong word; they never turn up among the music
        String[][] f = {{"v1", "Star Trek - Raumschiff Voyager"}, {"v1", "Star Trek: Voyager"}, {"v2", "Spider-Man: No Way Home"}, {"v3", "Interstellar"},
                {"v4", "Raumschiff Enterprise - Das nächste Jahrhundert"}, {"v5", "Die Straße"}, {"v6", "Stop"}, {"v7", "Star Wars"}};
        for (String[] v : f) ix.add(new E(v[0], v[1], "", "", "Movie", 0, ""));
        ix.add(new E("8", "Thunderstruck", "", "AC/DC", "Audio", 0, "{}"));
        String[][] q = {{"Voyger", "v1"}, {"raumschif voyager", "v1"}, {"star trek voyager", "v1"}, {"spiderman", "v2"}, {"spider man", "v2"}, {"Interstelar", "v3"}, {"intrest", "v3"},
                {"naechste jahrhundert", "v4"}, {"strasse", "v5"}, {"star wars", "v7"}, {"star trek voyager serie", "v1"}};
        for (String[] t : q) assert !ix.films(t[0], 5).isEmpty() && ix.films(t[0], 5).get(0).equals(t[1]) : t[0] + " " + ix.films(t[0], 5);
        assert ix.films("star trek", 5).size() == 1 && ix.films("zzzz", 5).isEmpty() && ix.films("", 5).isEmpty();
        assert ix.search("stop", null, 9).stream().noneMatch(e -> video(e.type)) && ix.match("", "Stop", "").id.equals("6") : "films stay out of the music";
        assert ix.search("acdc", "Audio", 5).get(0).id.equals("8") : "joined artist";
        assert ix.titleBy("bohemian rhapsody", "queen", "Audio", 5).get(0).id.equals("7") && ix.titleBy("bohemian rhapsody", "beyonce", "Audio", 5).isEmpty() : "song by artist";
        ix.add(new E("20", "Metallica", "", "Metallica", "MusicAlbum", 0, "{}"));
        ix.add(new E("21", "Metallica", "", "", "MusicArtist", 0, "{}"));
        ix.add(new E("22", "Queen", "", "Irgendwer", "Audio", 40, "{}"));
        ix.add(new E("23", "Queen", "", "", "MusicArtist", 0, "{}"));
        ix.add(new E("24", "Radio Ga Ga", "The Works", "Queen", "Audio", 0, "{}"));
        ix.add(new E("25", "Billie Eilish", "", "", "MusicArtist", 0, "{}"));
        ix.add(new E("26", "Bad Guy", "", "Billie Eilish", "Audio", 0, "{}"));
        ix.add(new E("27", "Autofahrt", "", "", "Playlist", 0, "{}"));
        ix.add(new E("28", "Die Ärzte", "", "", "MusicArtist", 0, "{}"));
        ix.add(new E("29", "Jazz", "", "Queen", "MusicAlbum", 0, "{}"));
        ix.add(new E("30", "Start Me Up", "", "The Rolling Stones", "Audio", 0, "{}"));
        ix.add(new E("31", "Band on the Run", "", "Wings", "Audio", 0, "{}"));
        ix.add(new E("32", "Song 2", "", "Blur", "Audio", 0, "{}"));
        String[][] v = {{"start me up", "30"}, {"spiel Start Me Up", "30"}, {"Band on the Run", "31"}, {"spiele Song 2 auf Fire Free", "32"}, {"spiel Metallica auf Fire Free", "21"}, {"spiel das Album Metallica", "20"}, {"Queen", "23"}, {"Musik von Queen", "23"}, {"Radio Ga Ga", "24"}, {"spiel Radio Gaga von Quin", "24"},
                {"Billy Eilisch", "25"}, {"Bad Guy von Billy Eilisch", "26"}, {"Album Jazz von Queen", "29"}, {"Playlist Auto Fahrt", "27"}, {"Lieder von den Ärzten", "28"}, {"die Erzte", "28"}, {"Radio Ga Ga von der Queen", "24"},
                {"Blume von Queen", "23"}, {"Halo von Beyonce", "3"}, {"spiel Linking Park", "2"}, {"Nichts dergleichen", null}, {"", null}};
        for (String[] t : v) { E e = ix.best(AutoIds.ask(t[0], null, null, null, null, null, null)); assert java.util.Objects.equals(t[1], e == null ? null : e.id) : t[0] + " -> " + (e == null ? null : e.type + " " + e.name); }
        assert ix.best(AutoIds.ask("bad guy billie eilish", "x/audio", "Bad Guy", null, null, "Billie Eilish", null)).id.equals("26") : "the Assistant's fields";
        assert sounds("Wikipedia").equals("3412") && sounds("Müller-Lüdenscheidt").equals("65752682");
        System.out.println("SearchIndex OK");
    }
}
