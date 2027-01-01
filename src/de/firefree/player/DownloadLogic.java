package de.firefree.player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure logic of the offline downloads (no Android, self-test in main): the index of downloaded and queued items, file names, the
 * decision after a Range request (resume or start over), quality parameters, the network policy, sort order and grouping of the lists.
 * Downloads (Android: files, HTTP, JSON) builds on it.
 */
final class DownloadLogic {
    private DownloadLogic() {}

    /** State of one item (or, for a group, of all of it). */
    static final int NONE = 0, QUEUED = 1, ACTIVE = 2, DONE = 3;
    /** What to do with a half-finished .part file after the server answered the Range request. */
    static final int RESUME_APPEND = 0, RESUME_RESTART = 1, RESUME_DONE = 2;
    /** Video quality (pref_dl_quality): 1 = original file, else the maximum height of the transcode. */
    static final int ORIGINAL = 1, Q1080 = 1080, Q720 = 720;

    /** One downloaded or queued item. Everything here ends up in index.json (never a token or a URL). */
    /** An unreadable index is kept as index.bad; while that exists nothing is swept: its files are the user's downloads. */
    static boolean setAside(java.io.File dir, boolean unreadable) {
        java.io.File bad = new java.io.File(dir, "index.bad");
        if (unreadable && !bad.exists() && !new java.io.File(dir, "index.json").renameTo(bad))
            try { bad.createNewFile(); } catch (java.io.IOException ignored) {} // an empty marker still stops the sweep at later starts
        return unreadable || bad.exists();
    }

    static final class Entry {
        String id, type, title, file, container, userId, coverId, raw;
        /** Music: album, albumId, artist (track), albumArtist; video: series, seriesId, seasonId. */
        String album, albumId, artist, albumArtist, series, seriesId, seasonId;
        int disc, track, season, episode, year, quality;
        long size, runMs, date;
        boolean done;
        /** Set when the user removed the item while it was running: the worker stops and deletes its .part file. */
        volatile boolean cancelled;

        boolean isAudio() { return "Audio".equals(type); }
        boolean isEpisode() { return "Episode".equals(type); }
        boolean isMovie() { return "Movie".equals(type); }
    }

    /** All entries in queue order (insertion order; done and queued ones share the map). */
    /** Belongs to this account (entries without a user are from before accounts were kept). */
    static boolean mine(Entry e, String user) { return e.userId == null || e.userId.isEmpty() || e.userId.equals(user); }

    /** The server itself is away (no answer, or 5xx of the server or its proxy): that is never the fault of one download. */
    static boolean serverDown(boolean io, String msg) { return io || msg != null && msg.startsWith("HTTP 5"); }

    static final class Index {
        private final LinkedHashMap<String, Entry> m = new LinkedHashMap<>();

        Entry get(String id) { return id == null ? null : m.get(id); }
        void put(Entry e) { m.put(e.id, e); }
        Entry remove(String id) { return m.remove(id); }
        int size() { return m.size(); }
        boolean has(String id) { return m.containsKey(id); }

        /** First queued entry of this user (the one to download next), or null: another account's queue waits until it signs in again. */
        Entry next(String user) {
            for (Entry e : m.values()) if (!e.done && mine(e, user)) return e;
            return null;
        }

        List<Entry> queued(String user) {
            List<Entry> l = new ArrayList<>();
            for (Entry e : m.values()) if (!e.done && mine(e, user)) l.add(e);
            return l;
        }

        List<Entry> queued() {
            List<Entry> l = new ArrayList<>();
            for (Entry e : m.values()) if (!e.done) l.add(e);
            return l;
        }

        List<Entry> done() {
            List<Entry> l = new ArrayList<>();
            for (Entry e : m.values()) if (e.done) l.add(e);
            return l;
        }

        long doneBytes() {
            long n = 0;
            for (Entry e : m.values()) if (e.done) n += e.size;
            return n;
        }

        /** True if an entry other than `exceptId` still uses this cover picture. */
        boolean coverUsed(String coverId, String exceptId) {
            if (coverId == null) return false;
            for (Entry e : m.values()) if (!e.id.equals(exceptId) && coverId.equals(e.coverId)) return true;
            return false;
        }

        /** Done / total of the given ids (ids that are not in the index count to the total only). */
        int[] count(Iterable<String> ids) {
            int done = 0, total = 0;
            for (String id : ids) {
                total++;
                Entry e = m.get(id);
                if (e != null && e.done) done++;
            }
            return new int[] {done, total};
        }

        /** Entries not yet finished among `ids`. */
        int pending(Iterable<String> ids) {
            int n = 0;
            for (String id : ids) { Entry e = m.get(id); if (e != null && !e.done) n++; }
            return n;
        }
    }

    // ------------------------------------------------------------------ names

    /** An item id is safe as a file name part: letters, digits, minus, underscore. */
    static boolean safeId(String id) { return id != null && id.matches("[A-Za-z0-9_-]{1,64}"); }

    /**
     * File extension for a Jellyfin container string ("mov,mp4,m4a,3gp,3g2,mj2", "matroska,webm", "flac", ...).
     * `fallback` when it says nothing usable.
     */
    static String ext(String container, String fallback) {
        if (container == null || container.trim().isEmpty()) return fallback;
        String c = container.toLowerCase(Locale.ROOT);
        String[] parts = c.split(",");
        for (String p : parts) {
            p = p.trim();
            if (p.equals("matroska")) return "mkv";
            if (p.equals("mp4")) return "mp4";
        }
        String f = parts[0].trim();
        if (f.equals("mov")) return "mp4";
        return f.matches("[a-z0-9]{1,5}") ? f : fallback;
    }

    /** `<id>.<ext>`, or null for an unsafe id. */
    static String fileName(String id, String ext) {
        if (!safeId(id) || ext == null || !ext.matches("[a-z0-9]{1,5}")) return null;
        return id + "." + ext;
    }

    static String partName(String fileName) { return fileName + ".part"; }

    /** `<id>.<lang>.srt` with the three-letter language code (terminology form), "und" if unknown. */
    static String subName(String id, String lang) {
        String k = langKey(lang);
        return id + "." + (k.matches("[a-z]{2,3}") ? k : "und") + ".srt";
    }

    /** The language of a subtitle file name `<id>.<lang>.srt`, or null if the name does not fit. */
    static String subLang(String id, String fileName) {
        String pre = id + ".", post = ".srt";
        if (fileName == null || !fileName.startsWith(pre) || !fileName.endsWith(post) || fileName.length() <= pre.length() + post.length()) return null;
        String l = fileName.substring(pre.length(), fileName.length() - post.length());
        return l.matches("[a-z]{2,3}") ? l : null;
    }

    private static final String[][] LANG_PAIRS = {
        {"ger", "deu"}, {"fre", "fra"}, {"dut", "nld"}, {"chi", "zho"}, {"cze", "ces"}, {"gre", "ell"}, {"ice", "isl"}, {"rum", "ron"},
        {"slo", "slk"}, {"per", "fas"}, {"may", "msa"}, {"baq", "eus"}, {"arm", "hye"}, {"geo", "kat"}, {"mac", "mkd"}, {"alb", "sqi"},
        {"bur", "mya"}, {"wel", "cym"}, {"tib", "bod"}
    };

    /** Lower case, bibliographic ("ger") to terminology ("deu") three-letter code; Jellyfin sends either. */
    static String langKey(String l) {
        if (l == null) return "";
        String k = l.trim().toLowerCase(Locale.ROOT);
        for (String[] p : LANG_PAIRS) if (p[0].equals(k)) return p[1];
        return k;
    }

    static boolean sameLang(String a, String b) {
        String x = langKey(a), y = langKey(b);
        return !x.isEmpty() && x.equals(y);
    }

    /** The subtitle language to fetch: the one in the settings (ISO 639-2), else the phone's own language. */
    static String subLangWanted(String pref, String deviceIso3) {
        String p = pref == null ? "" : pref.trim();
        return langKey(p.isEmpty() ? deviceIso3 : p);
    }

    // ------------------------------------------------------------------ Range / resume

    /**
     * After "Range: bytes=partLen-" was sent for a .part file of `partLen` bytes: 206 with a Content-Range that starts exactly there =
     * append; 200 (range ignored) or anything else = start over; 416 with "bytes *\/partLen" = the file was already complete.
     */
    static int resume(long partLen, int code, String contentRange) {
        if (partLen <= 0) return RESUME_RESTART;
        if (code == 206) {
            long[] r = range(contentRange);
            return r != null && r[0] == partLen ? RESUME_APPEND : RESUME_RESTART;
        }
        if (code == 416) {
            long[] r = range(contentRange);
            return r != null && r[0] < 0 && r[2] == partLen ? RESUME_DONE : RESUME_RESTART;
        }
        return RESUME_RESTART;
    }

    /** "bytes a-b/total" -> {a, b, total}; "bytes *\/total" -> {-1, -1, total}; total -1 if "*"; null if it does not parse. */
    static long[] range(String h) {
        if (h == null) return null;
        String s = h.trim();
        if (!s.regionMatches(true, 0, "bytes", 0, 5)) return null;
        s = s.substring(5).trim();
        int slash = s.indexOf('/');
        if (slash < 0) return null;
        try {
            String span = s.substring(0, slash).trim(), tot = s.substring(slash + 1).trim();
            long total = tot.equals("*") ? -1 : Long.parseLong(tot);
            if (span.equals("*")) return new long[] {-1, -1, total};
            int dash = span.indexOf('-');
            if (dash < 0) return null;
            return new long[] {Long.parseLong(span.substring(0, dash)), Long.parseLong(span.substring(dash + 1)), total};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Final size of the file the server is sending, -1 if unknown (a transcode streams without a length).
     * `have` = bytes already in the .part file that stay (0 when starting over).
     */
    static long totalSize(int code, String contentRange, long contentLength, long have) {
        if (code == 206) {
            long[] r = range(contentRange);
            if (r != null && r[2] > 0) return r[2];
            return contentLength >= 0 ? have + contentLength : -1;
        }
        return contentLength >= 0 ? contentLength : -1;
    }

    // ------------------------------------------------------------------ quality

    /** pref_dl_quality (an Int in the settings, default 720) to one of ORIGINAL / Q1080 / Q720. */
    static int quality(int pref) { return pref == ORIGINAL ? ORIGINAL : pref == Q1080 ? Q1080 : Q720; }

    static String qualityName(int q) { return q == ORIGINAL ? "Original" : q == Q1080 ? "1080p" : "720p"; }

    static int videoBitrate(int q) { return q == Q1080 ? 8_000_000 : 3_500_000; }

    static int maxWidth(int q) { return q == Q1080 ? 1920 : 1280; }

    /** Query string of the transcoded download (without a token: that goes in the header), null for the original. */
    static String transcodeQuery(int q, String mediaSourceId, String deviceId) {
        if (q == ORIGINAL) return null;
        StringBuilder b = new StringBuilder("VideoCodec=h264&AudioCodec=aac&MaxAudioChannels=2&AudioBitRate=128000");
        b.append("&VideoBitRate=").append(videoBitrate(q)).append("&MaxWidth=").append(maxWidth(q));
        if (mediaSourceId != null && mediaSourceId.matches("[A-Za-z0-9_-]{1,64}")) b.append("&MediaSourceId=").append(mediaSourceId);
        if (deviceId != null && deviceId.matches("[A-Za-z0-9_-]{1,80}")) b.append("&DeviceId=").append(deviceId);
        return b.toString();
    }

    /** Size of a transcode before it is done (progress bar of a stream without a length): bitrate times runtime. */
    static long estimateBytes(int q, long runMs) {
        if (q == ORIGINAL || runMs <= 0) return 0;
        return (videoBitrate(q) + 128_000L) / 8 * (runMs / 1000);
    }

    /** 0..1, never above .99 while the size is only an estimate; -1 = unknown. */
    static float fraction(long have, long total, boolean estimate) {
        if (total <= 0) return -1f;
        float f = Math.min(1f, have / (float) total);
        return estimate ? Math.min(.99f, f) : f;
    }

    // ------------------------------------------------------------------ network

    /** Downloads run only while there is a connection and (with "nur WLAN") the connection is not metered. */
    static boolean mayRun(boolean wifiOnly, boolean connected, boolean metered) { return connected && (!wifiOnly || !metered); }

    // ------------------------------------------------------------------ display

    /** "812 MB", "1,4 GB", "35 KB" (German decimal comma). */
    static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return Math.round(bytes / 1024.0) + " KB";
        if (bytes < 1024L * 1024 * 1024) return Math.round(bytes / (1024.0 * 1024)) + " MB";
        return String.format(Locale.GERMANY, "%.1f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private static int cmp(String a, String b) {
        return (a == null ? "" : a).toLowerCase(Locale.ROOT).compareTo((b == null ? "" : b).toLowerCase(Locale.ROOT));
    }

    /** Music: album artist, album, disc, track number, title. */
    static final Comparator<Entry> MUSIC = (a, b) -> {
        int c = cmp(a.albumArtist, b.albumArtist);
        if (c == 0) c = cmp(a.album, b.album);
        if (c == 0) c = cmp(a.albumId, b.albumId);
        if (c == 0) c = Integer.compare(a.disc, b.disc);
        if (c == 0) c = Integer.compare(a.track, b.track);
        if (c == 0) c = cmp(a.title, b.title);
        return c;
    };

    /** Films by title; episodes by series, season, episode. */
    static final Comparator<Entry> VIDEO = (a, b) -> {
        int c = cmp(a.isEpisode() ? a.series : a.title, b.isEpisode() ? b.series : b.title);
        if (c == 0) c = Integer.compare(a.season, b.season);
        if (c == 0) c = Integer.compare(a.episode, b.episode);
        if (c == 0) c = cmp(a.title, b.title);
        return c;
    };

    /** Tracks grouped by album (key = album id, else the album name), in MUSIC order. */
    static Map<String, List<Entry>> byAlbum(List<Entry> tracks) {
        List<Entry> s = new ArrayList<>(tracks);
        s.sort(MUSIC);
        Map<String, List<Entry>> out = new LinkedHashMap<>();
        for (Entry e : s) {
            String k = e.albumId != null && !e.albumId.isEmpty() ? e.albumId : "t:" + (e.album == null ? "" : e.album);
            out.computeIfAbsent(k, x -> new ArrayList<>()).add(e);
        }
        return out;
    }

    /** Episodes grouped by series id, in VIDEO order. */
    static Map<String, List<Entry>> bySeries(List<Entry> eps) {
        List<Entry> s = new ArrayList<>(eps);
        s.sort(VIDEO);
        Map<String, List<Entry>> out = new LinkedHashMap<>();
        for (Entry e : s) out.computeIfAbsent(e.seriesId == null ? "" : e.seriesId, x -> new ArrayList<>()).add(e);
        return out;
    }

    // ------------------------------------------------------------------ extras (pictures, lyrics) stored next to a download

    private static final java.util.regex.Pattern IMG_URL = java.util.regex.Pattern.compile("/Items/([A-Za-z0-9_-]{1,64})/Images/(Primary|Backdrop)(?:[/?]|$)");

    /** `img-<id>-<Primary|Backdrop>`, or null. */
    static String imgName(String id, String type) {
        return safeId(id) && ("Primary".equals(type) || "Backdrop".equals(type)) ? "img-" + id + "-" + type : null;
    }

    /** The local picture name for a Jellyfin image URL (any size parameters), or null if it is not a stored kind. */
    static String imgNameForUrl(String url) {
        if (url == null) return null;
        java.util.regex.Matcher m = IMG_URL.matcher(url);
        return m.find() ? imgName(m.group(1), m.group(2)) : null;
    }

    /** {id, type} of an `img-` name, or null. */
    static String[] imgParts(String name) {
        if (name == null || !name.startsWith("img-")) return null;
        int d = name.lastIndexOf('-');
        if (d <= 4) return null;
        String id = name.substring(4, d), type = name.substring(d + 1);
        return imgName(id, type) != null ? new String[] {id, type} : null;
    }

    /** A genre that marks an audiobook ("Hörbuch", "Hörbücher", "Audiobook(s)", any case). */
    static boolean isBookGenre(String g) {
        if (g == null) return false;
        String x = g.trim().toLowerCase(Locale.ROOT);
        return x.startsWith("hörb") || x.startsWith("hoerb") || x.startsWith("audiobook");
    }

    static String lyrName(String id) { return safeId(id) ? "lyr-" + id + ".json" : null; }

    static String wrdName(String id) { return safeId(id) ? "wrd-" + id + ".json" : null; }

    static boolean isExtra(String n) { return n != null && (n.startsWith("img-") || n.startsWith("lyr-") || n.startsWith("wrd-")); }

    /**
     * All extra files an entry should have: music = track, album and artist pictures + lyrics + word timing; film = poster and backdrop;
     * episode = still, series poster and backdrop, season poster. `artistIds` come from the track's JSON (Downloads reads them).
     */
    static List<String> extras(Entry e, List<String> artistIds) {
        Set<String> s = new LinkedHashSet<>();
        if (e.isAudio()) {
            s.add(imgName(e.id, "Primary"));
            s.add(imgName(e.albumId, "Primary"));
            if (artistIds != null) for (String a : artistIds) { s.add(imgName(a, "Primary")); s.add(imgName(a, "Backdrop")); }
            s.add(lyrName(e.id));
            s.add(wrdName(e.id)); // after the lyrics: no lyrics = no word timing
        } else {
            s.add(imgName(e.id, "Primary"));
            s.add(imgName(e.id, "Backdrop"));
            if (e.isEpisode()) {
                s.add(imgName(e.seriesId, "Primary"));
                s.add(imgName(e.seriesId, "Backdrop"));
                s.add(imgName(e.seasonId, "Primary"));
            }
        }
        s.remove(null);
        return new ArrayList<>(s);
    }

    /** What of `wanted` is not in `have` (a zero-byte file counts as "asked, the server has none"). */
    static List<String> missing(List<String> wanted, Set<String> have) {
        List<String> l = new ArrayList<>();
        for (String n : wanted) if (!have.contains(n)) l.add(n);
        return l;
    }

    // ------------------------------------------------------------------ smart downloads (series: keep the next N unwatched episodes)

    /** Choices of "Automatisch laden" (0 = off). */
    static final int[] SMART_N = {0, 2, 3, 5};

    /**
     * What to download and what to delete for one series. `eps` = the episodes in watch order (specials already left out), `played` =
     * their watched flags, `have` = ids already downloaded or queued, `auto` = ids this feature downloaded earlier. Wanted: the first
     * `n` unwatched ones that are not there yet. Deleted (only with deleteWatched): watched ones that `auto` downloaded and `have` holds.
     * Result: [0] = ids to download, [1] = ids to delete.
     */
    static List<List<String>> smartPlan(List<String> eps, Set<String> played, int n, boolean deleteWatched, Set<String> have, Set<String> auto) {
        List<String> get = new ArrayList<>(), drop = new ArrayList<>();
        int taken = 0;
        for (String id : eps) {
            if (played.contains(id)) {
                if (deleteWatched && auto.contains(id) && have.contains(id)) drop.add(id);
            } else if (taken < n) {
                taken++;
                if (!have.contains(id)) get.add(id);
            }
        }
        List<List<String>> out = new ArrayList<>();
        out.add(get);
        out.add(drop);
        return out;
    }

    // ------------------------------------------------------------------ self-test

    private static Entry e(String id, String type, String title) {
        Entry x = new Entry();
        x.id = id;
        x.type = type;
        x.title = title;
        return x;
    }

    static final long RETRY_AFTER_MS = 24L * 3600_000L;

    /** `failed` holds "id|time" entries of downloads that failed: such an id is not planned again for 24 h. */
    static boolean failedRecently(Set<String> failed, String id, long now) {
        for (String f : failed) {
            int k = f.lastIndexOf('|');
            if (k > 0 && f.substring(0, k).equals(id)) { try { long t = Long.parseLong(f.substring(k + 1)); return now - t < RETRY_AFTER_MS && now >= t; } catch (NumberFormatException ignored) {} }
        }
        return false;
    }

    public static void main(String[] args) {
        try {
            java.io.File d = java.io.File.createTempFile("ffidx", "");
            d.delete(); d.mkdirs();
            java.io.File index = new java.io.File(d, "index.json"), bad = new java.io.File(d, "index.bad");
            assert !setAside(d, false);
            new java.io.FileOutputStream(index).close();
            assert setAside(d, true) && bad.isFile() && !index.exists();
            assert setAside(d, false); // still there at the next start
            bad.delete(); d.delete();
        } catch (java.io.IOException e) { throw new AssertionError(e); }
        { Set<String> f = new java.util.HashSet<>(); f.add("a|1000"); assert failedRecently(f, "a", 2000) && !failedRecently(f, "b", 2000) && !failedRecently(f, "a", 1000 + RETRY_AFTER_MS) && !failedRecently(f, "a", 500); }
        // smart downloads
        {
            List<String> eps = java.util.Arrays.asList("e1", "e2", "e3", "e4", "e5", "e6");
            Set<String> pl = new LinkedHashSet<>(java.util.Arrays.asList("e1", "e2"));
            Set<String> have = new LinkedHashSet<>(java.util.Arrays.asList("e1", "e3", "x9"));
            Set<String> auto = new LinkedHashSet<>(java.util.Arrays.asList("e1", "e3"));
            List<List<String>> r = smartPlan(eps, pl, 3, true, have, auto);
            assert r.get(0).equals(java.util.Arrays.asList("e4", "e5")) : r.get(0); // e3 counts, e3 is there, e4 e5 missing
            assert r.get(1).equals(java.util.Arrays.asList("e1")) : r.get(1);        // e2 was not auto, x9 is not of this series
            r = smartPlan(eps, pl, 3, false, have, auto);
            assert r.get(1).isEmpty();
            r = smartPlan(eps, pl, 0, true, have, auto);
            assert r.get(0).isEmpty() && r.get(1).equals(java.util.Arrays.asList("e1"));
            assert smartPlan(eps, new LinkedHashSet<>(eps), 5, true, new LinkedHashSet<>(), new LinkedHashSet<>()).get(0).isEmpty();
        }

        // names
        assert ext("mov,mp4,m4a,3gp,3g2,mj2", "bin").equals("mp4");
        assert ext("matroska,webm", "bin").equals("mkv");
        assert ext("flac", "mp3").equals("flac");
        assert ext("", "mp3").equals("mp3");
        assert ext("../x", "mp3").equals("mp3");
        assert fileName("0a1b-2c", "flac").equals("0a1b-2c.flac");
        assert fileName("../evil", "flac") == null;
        assert fileName("abc", "a/b") == null;
        assert partName("a.mkv").equals("a.mkv.part");
        assert subName("abc", "ger").equals("abc.deu.srt");
        assert subName("abc", "").equals("abc.und.srt");
        assert subLang("abc", "abc.deu.srt").equals("deu");
        assert subLang("abc", "abd.deu.srt") == null;
        assert subLang("abc", "abc.mkv") == null;
        assert sameLang("ger", "DEU") && !sameLang("eng", "deu") && !sameLang("", "");
        assert subLangWanted("", "deu").equals("deu") && subLangWanted("fre", "deu").equals("fra");

        // Range / resume decision
        assert resume(0, 200, null) == RESUME_RESTART;
        assert resume(1000, 206, "bytes 1000-4999/5000") == RESUME_APPEND;
        assert resume(1000, 206, "bytes 0-4999/5000") == RESUME_RESTART;
        assert resume(1000, 206, null) == RESUME_RESTART;
        assert resume(1000, 200, null) == RESUME_RESTART;
        assert resume(5000, 416, "bytes */5000") == RESUME_DONE;
        assert resume(6000, 416, "bytes */5000") == RESUME_RESTART;
        assert resume(5000, 416, null) == RESUME_RESTART;
        assert range("bytes 5-9/10")[2] == 10 && range("bytes */10")[0] == -1 && range("bytes 5-9/*")[2] == -1 && range("junk") == null;
        assert totalSize(206, "bytes 1000-4999/5000", 4000, 1000) == 5000;
        assert totalSize(206, null, 4000, 1000) == 5000;
        assert totalSize(200, null, 5000, 0) == 5000;
        assert totalSize(200, null, -1, 0) == -1;

        // quality
        assert quality(0) == Q720 && quality(480) == Q720 && quality(1) == ORIGINAL && quality(1080) == Q1080;
        assert transcodeQuery(ORIGINAL, "x", "d") == null;
        String q = transcodeQuery(Q720, "ab12", "firefree-1");
        assert q.contains("MaxWidth=1280") && q.contains("VideoBitRate=3500000") && q.contains("MediaSourceId=ab12") && !q.contains("api_key") && !q.contains("Token");
        assert !transcodeQuery(Q1080, "a&b", null).contains("MediaSourceId");
        assert estimateBytes(Q720, 3_600_000L) == (3_500_000L + 128_000L) / 8 * 3600;
        assert estimateBytes(ORIGINAL, 1000) == 0;
        assert fraction(50, 100, false) == .5f && fraction(200, 100, true) == .99f && fraction(1, 0, false) < 0;

        // network policy
        assert mayRun(true, true, false) && !mayRun(true, true, true) && mayRun(false, true, true) && !mayRun(false, false, false);

        // display
        assert size(500).equals("500 B") && size(2048).equals("2 KB") && size(5L * 1024 * 1024).equals("5 MB");
        assert size(1536L * 1024 * 1024).equals("1,5 GB");

        // extras
        assert isBookGenre("Hörbuch") && isBookGenre(" Audiobooks") && !isBookGenre("Rock") && !isBookGenre(null);
        assert imgNameForUrl("http://h:8096/Items/ab12/Images/Primary?maxHeight=300&quality=80&tag=x").equals("img-ab12-Primary");
        assert imgNameForUrl("http://h/Items/ab12/Images/Backdrop/0?maxWidth=9").equals("img-ab12-Backdrop");
        assert imgNameForUrl("http://h/Items/ab12/Images/Logo?x") == null && imgNameForUrl("http://h/Items/a/b") == null && imgNameForUrl(null) == null;
        assert imgParts("img-ab-12-Backdrop")[0].equals("ab-12") && imgParts("img-ab-12-Backdrop")[1].equals("Backdrop") && imgParts("img-x-Logo") == null;
        assert lyrName("a1").equals("lyr-a1.json") && wrdName("../x") == null && isExtra("img-a-Primary") && !isExtra("a1.mp3");
        Entry xa = e("t1", "Audio", "Song");
        xa.albumId = "al";
        List<String> ex = extras(xa, java.util.Arrays.asList("ar1"));
        assert ex.equals(java.util.Arrays.asList("img-t1-Primary", "img-al-Primary", "img-ar1-Primary", "img-ar1-Backdrop", "lyr-t1.json", "wrd-t1.json"));
        Entry xe = e("ep", "Episode", "Folge");
        xe.seriesId = "se";
        assert extras(xe, null).equals(java.util.Arrays.asList("img-ep-Primary", "img-ep-Backdrop", "img-se-Primary", "img-se-Backdrop"));
        assert extras(e("m", "Movie", "F"), null).size() == 2;
        assert missing(ex, new java.util.HashSet<>(java.util.Arrays.asList("img-t1-Primary", "lyr-t1.json"))).size() == 4;

        // index
        Index ix = new Index();
        Entry a = e("a", "Audio", "Alpha"), b = e("b", "Audio", "Beta"), c = e("c", "Movie", "Film");
        a.done = true;
        a.size = 100;
        a.coverId = "cv";
        b.coverId = "cv";
        ix.put(a);
        ix.put(b);
        ix.put(c);
        assert ix.next("u") == b;
        b.userId = "other"; // another account's song waits, the queue goes on with the next one
        assert ix.next("u") == c && ix.next("other") == b && ix.queued("u").size() == 1 && ix.queued().size() == 2;
        b.userId = null;
        assert serverDown(true, "timeout") && serverDown(false, "HTTP 502") && !serverDown(false, "HTTP 404") && !serverDown(false, null);
        assert ix.queued().size() == 2 && ix.done().size() == 1 && ix.doneBytes() == 100;
        assert ix.coverUsed("cv", "a") && ix.coverUsed("cv", "b") && ix.coverUsed("cv", "x");
        ix.remove("b");
        assert !ix.coverUsed("cv", "a") && ix.next("u") == c;
        int[] n = ix.count(java.util.Arrays.asList("a", "c", "zzz"));
        assert n[0] == 1 && n[1] == 3;
        assert ix.pending(java.util.Arrays.asList("a", "c", "zzz")) == 1;
        c.done = true;
        assert ix.next("u") == null;

        // sorting and grouping
        Entry t1 = e("1", "Audio", "B-Side"), t2 = e("2", "Audio", "A-Side"), t3 = e("3", "Audio", "Solo");
        t1.albumId = t2.albumId = "al1";
        t1.album = t2.album = "Album Eins";
        t1.albumArtist = t2.albumArtist = "Zebra";
        t1.track = 2;
        t2.track = 1;
        t3.album = "Single";
        t3.albumArtist = "Adam";
        Map<String, List<Entry>> g = byAlbum(java.util.Arrays.asList(t1, t3, t2));
        assert g.size() == 2;
        assert g.keySet().iterator().next().equals("t:Single"); // Adam comes before Zebra
        assert g.get("al1").get(0) == t2 && g.get("al1").get(1) == t1;
        Entry s1 = e("e1", "Episode", "Pilot"), s2 = e("e2", "Episode", "Zwei");
        s1.series = s2.series = "Serie";
        s1.seriesId = s2.seriesId = "s";
        s1.season = s2.season = 1;
        s1.episode = 2;
        s2.episode = 1;
        List<Entry> ep = bySeries(java.util.Arrays.asList(s1, s2)).get("s");
        assert ep.get(0) == s2 && ep.get(1) == s1;
        System.out.println("DownloadLogic OK");
    }
}
