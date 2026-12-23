package de.firefree.player;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/** "Dein Jahr": pure aggregation of played items (movies, episodes, songs) into the numbers of the year review. Self-test: java -ea YearLogic. */
final class YearLogic {
    private YearLogic() {}

    /** Jellyfin PlayCount grows with tests, restarts and trailers: each item counts once, rewatches only up to these caps. */
    static final int CAP_MOVIE = 3, CAP_EPISODE = 2, CAP_SONG = 200;

    static int cap(String type) { return "Movie".equals(type) ? CAP_MOVIE : "Episode".equals(type) ? CAP_EPISODE : CAP_SONG; }

    static final String[] MONTHS = {"Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"};

    /** One played item as Jellyfin reports it (UserData.PlayCount / LastPlayedDate, RunTimeTicks). */
    static final class Rec {
        String type;                      // Movie | Episode | Audio
        String id, name, series, seriesId, artist, album, albumId;
        final List<String> genres = new ArrayList<>();
        long runMin;                      // runtime in minutes
        int plays = 1;                    // PlayCount (at least 1: it is played)
        long lastMs;                      // LastPlayedDate, UTC ms
        int prodYear;                     // ProductionYear (0 = unknown)
        String picId, picType, picTag;    // artwork to show for it (rebuilt to a URL by the UI)
    }

    /** One line of a ranking. */
    static final class Stat {
        String key, name, sub;
        double value;                     // minutes (artists, genres) or plays
        int count;                        // plays / episodes
        int percent;                      // genres: share of all genre minutes
        String picId, picType, picTag;
    }

    static final class Result {
        int year;
        long movieMin, seriesMin, audioMin;
        int movies, episodes, songs;      // distinct items played
        Stat topMovie, topSong, topAlbum;
        List<Stat> topSeries = new ArrayList<>(), topArtists = new ArrayList<>(), genres = new ArrayList<>();
        int[] months = new int[12];
        int bestMonth = -1;
        boolean monthsFromLog;
        Stat firstSong, binge, oldest, newest;
        final Stat[] faces = new Stat[12]; // what each month belonged to
        long firstSongMs, bingeMs;
        int bingeCount;                   // episodes of one series on one day
        int[] hours = new int[24];        // played items per hour of the day (local time)
        int artistCount, topArtistShare;  // distinct artists; share (%) of the plays that belong to the top artist
        List<Stat> decades = new ArrayList<>(); // songs per release decade, oldest first (name "1990er", count)
        long videoMin() { return movieMin + seriesMin; }
        boolean empty() { return movies + episodes + songs == 0; }
    }

    /** "2026-12-10T18:00:00.0000000Z" -> UTC ms, 0 when it cannot be read. */
    static long ms(String iso) {
        if (iso == null || iso.length() < 19) return 0;
        try {
            Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            c.clear();
            c.set(Integer.parseInt(iso.substring(0, 4)), Integer.parseInt(iso.substring(5, 7)) - 1, Integer.parseInt(iso.substring(8, 10)),
                    Integer.parseInt(iso.substring(11, 13)), Integer.parseInt(iso.substring(14, 16)), Integer.parseInt(iso.substring(17, 19)));
            return c.getTimeInMillis();
        } catch (Exception e) { return 0; }
    }

    static long yearStart(int year, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.clear();
        c.set(year, 0, 1);
        return c.getTimeInMillis();
    }

    /** The year to review: in January the year that just ended. */
    static int showYear(Calendar now) { return now.get(Calendar.MONTH) == Calendar.JANUARY ? now.get(Calendar.YEAR) - 1 : now.get(Calendar.YEAR); }

    /** The review is promoted on the start page only around the turn of the year. */
    static boolean season(Calendar now) { return now.get(Calendar.MONTH) == Calendar.DECEMBER || now.get(Calendar.MONTH) == Calendar.JANUARY; }

    /** "ca. 128 Std." / "ca. 45 Min." */
    static String duration(long min) { return min >= 90 ? "ca. " + Math.round(min / 60.0) + " Std." : "ca. " + min + " Min."; }

    static int monthOf(long ms, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(ms);
        return c.get(Calendar.MONTH);
    }

    private static Stat stat(String key, String name, String sub, String id, String type, String tag) {
        Stat s = new Stat();
        s.key = key; s.name = name; s.sub = sub; s.picId = id; s.picType = type; s.picTag = tag;
        return s;
    }

    /** The title a record stands for: the series of an episode, the album of a song; sub = its year. */
    private static Stat face(Rec r) {
        return stat(r.picId, "Episode".equals(r.type) && r.series != null ? r.series : "Audio".equals(r.type) && r.album != null ? r.album : r.name, String.valueOf(r.prodYear), r.picId, r.picType, r.picTag);
    }

    /** Records of a year kept on the device plus the live ones: a title played again next year vanishes from the server's list. The live one wins. */
    static List<Rec> merge(List<Rec> live, List<Rec> kept) {
        Map<String, Rec> m = new java.util.LinkedHashMap<>();
        for (Rec r : live) m.put(r.id, r);
        for (Rec r : kept) m.putIfAbsent(r.id, r);
        return new ArrayList<>(m.values());
    }

    private static void sort(List<Stat> l) {
        Collections.sort(l, (a, b) -> { int c = Double.compare(b.value, a.value); return c != 0 ? c : a.name.compareToIgnoreCase(b.name); });
    }

    private static List<Stat> top(Map<String, Stat> m, int n) {
        List<Stat> l = new ArrayList<>(m.values());
        sort(l);
        return new ArrayList<>(l.subList(0, Math.min(n, l.size())));
    }

    /** Most played item (ties: the one played last). */
    private static Stat best(List<Rec> l) {
        Rec b = null;
        for (Rec r : l) if (b == null || r.plays > b.plays || (r.plays == b.plays && r.lastMs > b.lastMs)) b = r;
        if (b == null) return null;
        Stat s = stat(b.id, b.name, b.artist != null ? b.artist : b.album, b.picId, b.picType, b.picTag);
        s.count = b.plays;
        s.value = b.plays;
        return s;
    }

    /**
     * Aggregates what was played in `year` (local time `tz`). `logMonths`: playbacks per month from the server's activity log,
     * or null; used instead of the last-played dates when it holds at least 10 entries.
     */
    static Result compute(List<Rec> all, int year, TimeZone tz, int[] logMonths) {
        Result res = new Result();
        res.year = year;
        long from = yearStart(year, tz), to = yearStart(year + 1, tz);
        List<Rec> movies = new ArrayList<>(), eps = new ArrayList<>(), songs = new ArrayList<>();
        for (Rec r : all) {
            if (r.lastMs < from || r.lastMs >= to) continue;
            r.plays = Math.max(1, Math.min(r.plays, cap(r.type)));
            if ("Movie".equals(r.type)) movies.add(r); else if ("Episode".equals(r.type)) eps.add(r); else if ("Audio".equals(r.type)) songs.add(r); else continue;
            res.months[monthOf(r.lastMs, tz)]++;
        }
        res.movies = movies.size(); res.episodes = eps.size(); res.songs = songs.size();
        for (Rec r : movies) res.movieMin += r.runMin * r.plays;
        for (Rec r : eps) res.seriesMin += r.runMin * r.plays;
        for (Rec r : songs) res.audioMin += r.runMin * r.plays;
        res.topMovie = best(movies);
        res.topSong = best(songs);

        Map<String, Stat> series = new LinkedHashMap<>(), artists = new LinkedHashMap<>(), albums = new LinkedHashMap<>(), genres = new HashMap<>();
        for (Rec r : eps) {
            String k = r.seriesId != null ? r.seriesId : r.series;
            if (k == null) continue;
            Stat s = series.get(k);
            if (s == null) { s = stat(k, r.series != null ? r.series : r.name, null, r.picId, r.picType, r.picTag); series.put(k, s); }
            s.count += r.plays;
            s.value += r.plays;
        }
        for (Rec r : songs) {
            if (r.artist != null && !r.artist.isEmpty()) {
                Stat s = artists.get(r.artist);
                if (s == null) { s = stat(r.artist, r.artist, null, r.picId, r.picType, r.picTag); artists.put(r.artist, s); }
                s.count += r.plays;
                s.value += r.runMin * r.plays;
            }
            String ak = r.albumId != null ? r.albumId : r.album;
            if (ak != null && r.album != null) {
                Stat s = albums.get(ak);
                if (s == null) { s = stat(ak, r.album, r.artist, r.picId, r.picType, r.picTag); albums.put(ak, s); }
                s.count += r.plays;
                s.value += r.plays;
            }
        }
        double sum = 0;
        for (Rec r : all) {
            if (r.lastMs < from || r.lastMs >= to) continue;
            for (String g : r.genres) {
                if (g == null || g.isEmpty()) continue;
                Stat s = genres.get(g);
                if (s == null) { s = stat(g, g, null, null, null, null); genres.put(g, s); }
                double w = Math.max(1, r.runMin) * r.plays;
                s.value += w;
                sum += w;
            }
        }
        res.topSeries = top(series, 5);
        res.topArtists = top(artists, 5);
        List<Stat> al = top(albums, 1);
        res.topAlbum = al.isEmpty() ? null : al.get(0);
        res.genres = top(genres, 3);
        for (Stat g : res.genres) g.percent = sum <= 0 ? 0 : (int) Math.round(g.value * 100 / sum);

        for (Rec r : all) if (r.lastMs >= from && r.lastMs < to) res.hours[hourOf(r.lastMs, tz)]++;
        Rec fs = null;
        for (Rec r : songs) if (r.plays == 1 && (fs == null || r.lastMs < fs.lastMs)) fs = r; // heard again later: the server only knows the last time
        if (fs != null) { res.firstSong = stat(fs.id, fs.name, fs.artist, fs.picId, fs.picType, fs.picTag); res.firstSongMs = fs.lastMs; }
        Map<String, int[]> day = new HashMap<>();
        Map<String, Rec> dayRec = new HashMap<>();
        for (Rec r : eps) {
            String k = (r.seriesId != null ? r.seriesId : r.series) + "|" + dayKey(r.lastMs, tz);
            int[] c = day.get(k);
            if (c == null) { c = new int[2]; day.put(k, c); }
            c[0]++;
            c[1] += r.runMin;
            Rec p = dayRec.get(k);
            if (p == null || r.lastMs > p.lastMs) dayRec.put(k, r);
        }
        for (Map.Entry<String, int[]> en : day.entrySet()) {
            Rec r = dayRec.get(en.getKey());
            int n = en.getValue()[0];
            if (en.getValue()[1] > 20 * 60) continue; // marked as watched all at once, nobody saw that in a day
            if (n > res.bingeCount || (n == res.bingeCount && r.lastMs > res.bingeMs)) {
                res.bingeCount = n; res.bingeMs = r.lastMs;
                res.binge = stat(r.seriesId, r.series != null ? r.series : r.name, null, r.picId, r.picType, r.picTag);
            }
        }
        res.artistCount = artists.size();
        Rec old = null, young = null;
        for (Rec r : all) {
            if (r.lastMs < from || r.lastMs >= to || "Audio".equals(r.type) || r.prodYear < 1900) continue;
            if (old == null || r.prodYear < old.prodYear) old = r;
            if (young == null || r.prodYear > young.prodYear) young = r;
        }
        if (old != null && young.prodYear - old.prodYear >= 10) { res.oldest = face(old); res.newest = face(young); }
        List<Map<String, Stat>> per = new ArrayList<>();
        for (int i = 0; i < 12; i++) per.add(new HashMap<>());
        for (Rec r : all) {
            if (r.lastMs < from || r.lastMs >= to || r.picId == null) continue;
            Stat f = per.get(monthOf(r.lastMs, tz)).computeIfAbsent(r.picId, k -> face(r));
            f.value += Math.max(1, r.runMin);
        }
        for (int i = 0; i < 12; i++) for (Stat f : per.get(i).values()) if (res.faces[i] == null || f.value > res.faces[i].value) res.faces[i] = f;
        int audioPlays = 0;
        for (Rec r : songs) audioPlays += r.plays;
        if (!res.topArtists.isEmpty() && audioPlays > 0) res.topArtistShare = res.topArtists.get(0).count * 100 / audioPlays;
        Map<Integer, Integer> dc = new HashMap<>();
        for (Rec r : songs) if (r.prodYear >= 1900 && r.prodYear <= year) { int d = r.prodYear / 10 * 10; Integer o = dc.get(d); dc.put(d, o == null ? 1 : o + 1); }
        List<Stat> dl = new ArrayList<>();
        for (Map.Entry<Integer, Integer> en : dc.entrySet()) {
            Stat d = stat(String.valueOf(en.getKey()), decadeName(en.getKey()), null, null, null, null);
            d.count = en.getValue(); d.value = en.getValue(); d.percent = en.getKey();
            dl.add(d);
        }
        sort(dl);
        if (dl.size() > 7) dl = new ArrayList<>(dl.subList(0, 7));
        Collections.sort(dl, (x, y) -> Integer.compare(x.percent, y.percent)); // oldest decade first (percent holds the decade here)
        res.decades = dl;

        int logSum = 0;
        if (logMonths != null) for (int v : logMonths) logSum += v;
        if (logMonths != null && logMonths.length == 12 && logSum >= 10) { res.months = logMonths.clone(); res.monthsFromLog = true; }
        int bi = -1, bv = 0;
        for (int i = 0; i < 12; i++) if (res.months[i] > bv) { bv = res.months[i]; bi = i; }
        res.bestMonth = bi;
        return res;
    }

    static int hourOf(long ms, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(ms);
        return c.get(Calendar.HOUR_OF_DAY);
    }

    private static String dayKey(long ms, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(ms);
        return c.get(Calendar.YEAR) + "-" + c.get(Calendar.DAY_OF_YEAR);
    }

    /** "3. Januar" */
    static String dayLabel(long ms, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(ms);
        return c.get(Calendar.DAY_OF_MONTH) + ". " + MONTHS[c.get(Calendar.MONTH)];
    }

    static String decadeName(int decade) { return decade + "er"; }

    /** "Nachteule" / "Frühaufsteher" / "Tagmensch" from the hour histogram; null with fewer than 10 plays. */
    static String chrono(int[] h) {
        int total = 0;
        for (int v : h) total += v;
        if (total < 10) return null;
        if (shareOf(h, true) >= 30) return "Nachteule";
        if (shareOf(h, false) >= 30) return "Frühaufsteher";
        return "Tagmensch";
    }

    /** Percent of the plays at night (22-5 h) or in the early morning (5-10 h). */
    static int shareOf(int[] h, boolean night) {
        int total = 0, part = 0;
        for (int i = 0; i < 24; i++) {
            total += h[i];
            if (night ? (i >= 22 || i < 5) : (i >= 5 && i < 10)) part += h[i];
        }
        return total == 0 ? 0 : part * 100 / total;
    }

    /** Fun label for the music taste; null when there is too little to say. */
    static String listenerType(int topArtistSharePct, int artists, int songs) {
        if (songs < 10 || artists < 3) return null;
        if (topArtistSharePct >= 30) return "Der Treue";
        if (artists >= 40) return "Der Entdecker";
        return "Der Allrounder";
    }

    static String typeLine(String type) {
        if ("Der Treue".equals(type)) return "Ein Künstler hat bei dir den Ton angegeben.";
        if ("Der Entdecker".equals(type)) return "Du hast dich durch viele verschiedene Künstler gehört.";
        return "Eine gute Mischung aus Lieblingen und Neuem.";
    }

    /** A witty yardstick for the minutes of film and series. */
    static String compareVideo(long min) {
        long h = min / 60;
        if (h >= 160) return "Mehr als " + (h / 160 == 1 ? "ein Arbeitsmonat" : (h / 160) + " Arbeitsmonate") + " vor dem Bildschirm.";
        if (h >= 48) return "So lang wie ca. " + (h / 8) + " Flüge nach New York.";
        if (min >= 200) return "Das reicht für ca. " + (min / 100) + " Kinoabende.";
        return "Ein ruhiges Filmjahr.";
    }

    /** A witty yardstick for the minutes of music. */
    static String compareMusic(long min) {
        long h = min / 60;
        if (h >= 48) return "Ca. " + (h / 24) + " Tage Dauerbeschallung.";
        if (h >= 8) return "Genug Musik für ca. " + (h / 8) + " Flüge nach New York.";
        return "Ein entspannter Soundtrack.";
    }

    // ---------------------------------------------------------------- self-test
    private static Rec rec(String type, String id, String name, String series, String artist, String album, int runMin, int plays, String iso, String... genres) {
        Rec r = new Rec();
        r.type = type; r.id = id; r.name = name; r.series = series; r.seriesId = series; r.artist = artist; r.album = album; r.albumId = album;
        r.runMin = runMin; r.plays = plays; r.lastMs = ms(iso);
        for (String g : genres) r.genres.add(g);
        return r;
    }

    public static void main(String[] args) {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        assert ms("2026-12-10T18:00:00.0000000Z") > ms("2026-01-01T00:00:00Z");
        assert monthOf(ms("2026-12-10T18:00:00.0000000Z"), utc) == 11;
        assert yearStart(2026, utc) == ms("2026-01-01T00:00:00Z");
        Calendar jan = Calendar.getInstance(); jan.clear(); jan.set(2027, 0, 5);
        Calendar dec = Calendar.getInstance(); dec.clear(); dec.set(2026, 11, 5);
        Calendar jun = Calendar.getInstance(); jun.clear(); jun.set(2026, 5, 5);
        assert showYear(jan) == 2026 && showYear(dec) == 2026 && season(jan) && season(dec) && !season(jun);
        Rec inflated = rec("Movie", "z", "Ad Astra", null, null, null, 120, 46, "2026-05-01T20:00:00Z");
        Rec sg = rec("Audio", "s", "Loop", null, "X", "Y", 3, 5000, "2026-05-01T20:00:00Z");
        Rec ep = rec("Episode", "q", "E", "S", null, null, 40, 30, "2026-05-01T20:00:00Z");
        List<Rec> inf = new ArrayList<>(); inf.add(inflated); inf.add(sg); inf.add(ep);
        Result ri = compute(inf, 2026, utc, null);
        assert ri.movieMin == 120 * CAP_MOVIE && ri.topMovie.count == CAP_MOVIE && ri.audioMin == 3 * CAP_SONG && ri.seriesMin == 40 * CAP_EPISODE;
        assert duration(45).equals("ca. 45 Min.") && duration(7680).equals("ca. 128 Std.");

        List<Rec> l = new ArrayList<>();
        l.add(rec("Movie", "m1", "Oppenheimer", null, null, null, 180, 2, "2026-07-02T20:00:00Z", "Drama", "Geschichte"));
        l.add(rec("Movie", "m2", "Tenet", null, null, null, 150, 1, "2026-03-02T20:00:00Z", "Action"));
        l.add(rec("Movie", "mOld", "Alt", null, null, null, 100, 9, "2025-12-31T23:00:00Z", "Komödie")); // other year: ignored
        for (int i = 0; i < 6; i++) l.add(rec("Episode", "e" + i, "Folge " + i, "Dark", null, null, 50, 1, "2026-03-1" + i + "T20:00:00Z"));
        for (int i = 0; i < 3; i++) l.add(rec("Episode", "f" + i, "F" + i, "Lost", null, null, 40, 1, "2026-04-1" + i + "T20:00:00Z"));
        l.add(rec("Audio", "a1", "Song A", null, "Falco", "Album X", 4, 10, "2026-12-01T10:00:00Z", "Pop"));
        l.add(rec("Audio", "a2", "Song B", null, "Falco", "Album X", 3, 5, "2026-12-02T10:00:00Z", "Pop"));
        l.add(rec("Audio", "a3", "Song C", null, "Utada", "Album Y", 5, 6, "2026-12-03T10:00:00Z", "Pop", "J-Pop"));
        Result r = compute(l, 2026, utc, null);
        assert r.movies == 2 && r.episodes == 9 && r.songs == 3 : r.movies + "/" + r.episodes + "/" + r.songs;
        assert r.movieMin == 180 * 2 + 150 && r.seriesMin == 6 * 50 + 3 * 40 && r.audioMin == 40 + 15 + 30;
        assert r.videoMin() == 510 + 420;
        assert r.topMovie.name.equals("Oppenheimer") && r.topMovie.count == 2;
        assert r.topSong.name.equals("Song A");
        assert r.topSeries.size() == 2 && r.topSeries.get(0).name.equals("Dark") && r.topSeries.get(0).count == 6;
        assert r.topArtists.get(0).name.equals("Falco") && r.topArtists.get(0).count == 15;
        assert r.topAlbum.name.equals("Album X") && r.topAlbum.count == 15;
        assert r.genres.get(0).name.equals("Drama") && r.genres.get(2).name.equals("Action") && r.genres.size() == 3;
        int pct = 0; for (Stat g : r.genres) pct += g.percent;
        assert pct <= 101 && r.genres.get(0).percent >= r.genres.get(2).percent;
        assert r.bestMonth == 2 && r.months[2] == 7 && r.months[11] == 3 : "month " + r.bestMonth;
        assert !r.monthsFromLog;
        // log months win once there are enough entries
        int[] log = new int[12]; log[0] = 20; log[5] = 3;
        Result r2 = compute(l, 2026, utc, log);
        assert r2.monthsFromLog && r2.bestMonth == 0;
        int[] few = new int[12]; few[0] = 2;
        assert !compute(l, 2026, utc, few).monthsFromLog;
        // empty year
        Result e = compute(l, 2020, utc, null);
        assert e.empty() && e.bestMonth == -1 && e.topMovie == null && e.topAlbum == null && e.genres.isEmpty();
        // tie: last played wins
        List<Rec> t = new ArrayList<>();
        t.add(rec("Movie", "x", "Erster", null, null, null, 90, 1, "2026-02-01T20:00:00Z"));
        t.add(rec("Movie", "y", "Letzter", null, null, null, 90, 1, "2026-09-01T20:00:00Z"));
        assert compute(t, 2026, utc, null).topMovie.name.equals("Letzter");
        // new stats
        List<Rec> n = new ArrayList<>();
        for (int i = 0; i < 4; i++) { Rec x = rec("Episode", "b" + i, "B" + i, "Dark", null, null, 40, 1, "2026-05-02T2" + i + ":00:00Z"); n.add(x); }
        n.add(rec("Episode", "b9", "B9", "Dark", null, null, 40, 1, "2026-05-09T10:00:00Z"));
        Rec s1 = rec("Audio", "s1", "Alt", null, "A", "AA", 3, 1, "2026-01-05T08:00:00Z"); s1.prodYear = 1994;
        Rec s2 = rec("Audio", "s2", "Neu", null, "B", "BB", 3, 1, "2026-06-05T23:00:00Z"); s2.prodYear = 2019;
        Rec s3 = rec("Audio", "s3", "Auch alt", null, "A", "AA", 3, 1, "2026-06-06T23:30:00Z"); s3.prodYear = 1991;
        n.add(s1); n.add(s2); n.add(s3);
        Result rn = compute(n, 2026, utc, null);
        assert rn.bingeCount == 4 && rn.binge.name.equals("Dark") : "binge " + rn.bingeCount;
        assert rn.firstSong.name.equals("Alt") && rn.firstSongMs == ms("2026-01-05T08:00:00Z");
        assert rn.decades.size() == 2 && rn.decades.get(0).name.equals("1990er") && rn.decades.get(0).count == 2 && rn.decades.get(1).name.equals("2010er");
        assert rn.hours[23] == 3 && rn.hours[8] == 1 && rn.artistCount == 2 && rn.topArtistShare == 66 : rn.topArtistShare;
        assert dayLabel(ms("2026-03-03T12:00:00Z"), utc).equals("3. März");
        assert "Nachteule".equals(chrono(new int[] {5,5,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,5})) && "Tagmensch".equals(chrono(new int[] {0,0,0,0,0,0,0,0,0,0,0,0,10,10,0,0,0,0,0,0,0,0,0,0}));
        assert "Frühaufsteher".equals(chrono(new int[] {0,0,0,0,0,0,6,6,0,0,0,0,2,0,0,0,0,0,0,0,0,0,0,0})) && chrono(new int[24]) == null;
        assert "Der Treue".equals(listenerType(40, 5, 50)) && "Der Entdecker".equals(listenerType(5, 60, 200)) && "Der Allrounder".equals(listenerType(10, 10, 50)) && listenerType(50, 2, 50) == null && listenerType(50, 9, 3) == null;
        assert compareVideo(60 * 170).startsWith("Mehr als ein Arbeitsmonat") && compareVideo(60 * 330).contains("2 Arbeitsmonate") && compareVideo(60 * 80).contains("10 Flüge") && compareVideo(300).contains("Kinoabende") && compareVideo(30).length() > 0;
        assert compareMusic(60 * 100).contains("4 Tage") && compareMusic(60 * 16).contains("2 Flüge") && compareMusic(10).length() > 0;
        System.out.println("YearLogic OK");
    }
}
