package de.firefree.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/** Songs that fit a playlist, the flowing order, new releases: the rules of desktop/app/logic.js. Pure (java -ea FitLogic). */
final class FitLogic {
    private FitLogic() {}

    // ------------------------------------------------------------------ "Passt dazu"

    static final class Song extends TasteLogic.Cand {
        final String key; // same song in another library
        Song(String id, String artist, List<String> genres, String name) {
            super(id, artist, genres);
            key = (name + "|" + artist).toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** Ids of up to n songs of `pool` that are not in `list` but share an artist or genre with it, or are by one of `kin`. At most two per artist, nothing that is skipped often. */
    static List<String> fitting(List<Song> list, List<Song> pool, Collection<String> kin, ToDoubleFunction<String> skip, int n, Random rnd) {
        Map<String, Double> aff = TasteLogic.affinity(new ArrayList<TasteLogic.Cand>(list));
        Set<String> in = new HashSet<>(), names = new HashSet<>(), near = new HashSet<>(kin);
        for (Song s : list) { in.add(s.id); names.add(s.key); }
        ToDoubleFunction<TasteLogic.Cand> fit = c -> TasteLogic.taste(aff, c) + (near.contains(c.artist) ? 1.5 : 0);
        Map<String, Song> by = new HashMap<>();
        List<Song> l = new ArrayList<>();
        for (Song s : pool) if (!in.contains(s.id) && names.add(s.key) && TasteLogic.keep(skip.applyAsDouble(s.id)) == 1 && fit.applyAsDouble(s) > 0) { l.add(s); by.put(s.id, s); }
        Map<String, Integer> per = new HashMap<>();
        List<String> out = new ArrayList<>();
        for (String id : TasteLogic.pick(l, c -> Math.pow(.05 + fit.applyAsDouble(c), 2), l.size(), 2, rnd))
            if (out.size() < n && per.merge(by.get(id).artist, 1, Integer::sum) <= 2) out.add(id);
        return out;
    }

    /** The n most frequent artists ("a:") or genres ("g:") of an affinity. */
    static List<String> most(Map<String, Double> aff, String kind, int n) {
        List<String> l = new ArrayList<>();
        for (String k : aff.keySet()) if (k.startsWith(kind) && k.length() > 2) l.add(k.substring(2));
        l.sort((a, b) -> { int c = Double.compare(aff.get(kind + b), aff.get(kind + a)); return c != 0 ? c : a.compareTo(b); });
        return l.size() > n ? new ArrayList<>(l.subList(0, n)) : l;
    }

    // ------------------------------------------------------------------ "Fließend"

    /** A measurement of /api/takt. */
    static final class Beat {
        final double bpm;
        int step; // on the circle of fifths, 0 = no key
        char side;
        Beat(double bpm, String camelot) {
            this.bpm = bpm;
            if (camelot != null && camelot.matches("\\d{1,2}[AB]")) {
                step = Integer.parseInt(camelot.substring(0, camelot.length() - 1));
                side = camelot.charAt(camelot.length() - 1);
            }
        }
    }

    /** How badly b follows a: about 1 per 6 % of tempo, .5 per step on the circle of fifths. Half and double tempo go together, but the same tempo is better. */
    static double jump(Beat a, Beat b) {
        double r = Math.abs(Math.log(b.bpm / a.bpm) / Math.log(2));
        boolean half = Math.abs(r - 1) < r;
        int steps = Math.abs(a.step - b.step);
        return 12 * (half ? Math.abs(r - 1) : r) + (half ? .5 : 0) + (a.step > 0 && b.step > 0 ? .5 * (Math.min(steps, 12 - steps) + (a.side != b.side ? 1 : 0)) : 1.5);
    }

    /** From the first song on always the one that follows best; songs without a tempo go to the end in their old order. null when more than half are not measured. */
    static <T> List<T> flowing(List<T> list, Function<T, Beat> beat) {
        List<T> left = new ArrayList<>(), rest = new ArrayList<>(), out = new ArrayList<>();
        for (T t : list) { Beat b = beat.apply(t); (b != null && b.bpm > 0 ? left : rest).add(t); }
        if (left.isEmpty() || left.size() * 2 < list.size()) return null;
        out.add(left.remove(0));
        while (!left.isEmpty()) {
            Beat from = beat.apply(out.get(out.size() - 1));
            int best = 0;
            double least = Double.MAX_VALUE;
            for (int i = 0; i < left.size(); i++) { double c = jump(from, beat.apply(left.get(i))); if (c < least) { least = c; best = i; } }
            out.add(left.remove(best));
        }
        out.addAll(rest);
        return out;
    }

    // ------------------------------------------------------------------ "Neu von deinen Künstlern"

    /** No accents, only letters and digits; unlike TasteLogic.fold the article counts ("Ärzte" is not "Die Ärzte"). */
    static String plain(String s) { return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", ""); }

    static final class Fan {
        final long id, fans;
        final String name;
        Fan(long id, String name, long fans) { this.id = id; this.name = name; this.fans = fans; }
    }

    /** Deezer's artist of exactly this name. Several of that name: only one with ten times the fans of the next, else none. 0 = none. */
    static long sameArtist(String name, List<Fan> hits) {
        String k = plain(name);
        List<Fan> l = new ArrayList<>();
        for (Fan f : hits) if (!k.isEmpty() && plain(f.name).equals(k)) l.add(f);
        l.sort((a, b) -> Long.compare(b.fans, a.fans));
        return l.isEmpty() || l.size() > 1 && l.get(0).fans < 10 * l.get(1).fans ? 0 : l.get(0).id;
    }

    /** Number of the week that begins on Friday, when new music comes out (local day 0 = Thursday 1.1.1970). */
    static long friday(long day) { return Math.floorDiv(day - 1, 7L); }

    static String isoDay(long day) { // java.time is missing before Android 8
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date(day * 86_400_000L));
    }

    static final class Release {
        long id;
        String name = "", artist = "", date = "", kind = "", pic = "";
        String mine = ""; // the album of the own library
        static Release of(long id, String name, String date, String kind) { Release r = new Release(); r.id = id; r.name = name; r.date = date; r.kind = kind; return r; }
    }

    /** One artist's albums, EPs and singles of the last 60 days, the three newest. */
    static List<Release> releases(List<Release> l, long day) {
        List<Release> r = new ArrayList<>();
        for (Release x : l) if (x.kind.matches("album|ep|single") && x.date.matches("\\d{4}-\\d\\d-\\d\\d") && x.date.compareTo(isoDay(day - 60)) > 0 && x.date.compareTo(isoDay(day)) <= 0) r.add(x);
        r.sort((a, b) -> b.date.compareTo(a.date));
        return r.size() > 3 ? new ArrayList<>(r.subList(0, 3)) : r;
    }

    /** The address of a cover, "" when there is none (a missing one arrives as "null"). */
    static String picture(String url) { return url != null && url.startsWith("https://") ? url : ""; }

    static String title(String s) { return plain(s.replaceAll("(?i)[(\\[](?:feat|ft)\\b[^)\\]]*[)\\]]", "")); }

    // ------------------------------------------------------------------ self-test

    private static void eq(Object a, Object b) { if (!String.valueOf(a).equals(String.valueOf(b))) throw new AssertionError(a + " statt " + b); }

    public static void main(String[] x) {
        List<String> rock = Collections.singletonList("Rock"), none = Collections.emptyList();
        List<Song> in = Arrays.asList(new Song("1", "A", rock, "eins"), new Song("2", "B", rock, "zwei"));
        List<Song> pool = new ArrayList<>(in);
        for (int i = 0; i < 6; i++) pool.add(new Song("a" + i, "A", none, "a" + i));
        pool.add(new Song("twin", "A", rock, "EINS"));
        pool.add(new Song("k", "Kin", none, "k"));
        pool.add(new Song("no", "Z", none, "z"));
        for (int seed = 0; seed < 50; seed++) {
            List<String> r = fitting(in, pool, Collections.singletonList("Kin"), id -> id.equals("a0") ? 3 : 0, 10, new Random(seed));
            if (r.size() != 3 || !r.contains("k") || r.contains("a0") || r.contains("twin") || r.contains("no") || r.contains("1")) throw new AssertionError(r);
        }
        eq(fitting(in, pool, none, id -> 0, 1, new Random(1)).size(), 1);
        eq(most(TasteLogic.affinity(new ArrayList<TasteLogic.Cand>(pool)), "a:", 1), "[A]");

        Map<String, Beat> t = new HashMap<>();
        t.put("a", new Beat(100, "8A")); t.put("b", new Beat(140, "2B")); t.put("c", new Beat(102, "8B")); t.put("d", new Beat(204, "8B")); t.put("e", new Beat(102, "3A")); t.put("f", new Beat(141, null)); t.put("x", new Beat(0, null));
        String[][] flow = {{"abcxdef", "acdebfx"}, {"xbaz", "baxz"}, {"xbz", "null"}, {"", "null"}, {"aba", "aab"}};
        for (String[] f : flow) { List<String> r = flowing(f[0].isEmpty() ? none : Arrays.asList(f[0].split("")), t::get); eq(r == null ? "null" : String.join("", r), f[1]); }

        eq(sameArtist("Beyonce", Arrays.asList(new Fan(1, "Beyoncé", 9), new Fan(2, "Beyoncé Tribute", 99))), 1);
        eq(sameArtist("Lena", Arrays.asList(new Fan(1, "Léna", 4387), new Fan(2, "Lena", 239929))), 2);
        eq(sameArtist("Sam", Arrays.asList(new Fan(1, "Sam", 900), new Fan(2, "SAM", 100))) + sameArtist("!!!", Arrays.asList(new Fan(1, "???", 1))) + sameArtist("Ärzte", Arrays.asList(new Fan(1, "Die Ärzte", 1))), 0);
        eq(friday(7) + 1 == friday(8) && friday(8) == friday(14), true);
        long day = java.time.LocalDate.of(2026, 12, 29).toEpochDay();
        StringBuilder s = new StringBuilder();
        for (Release r : releases(Arrays.asList(Release.of(1, "", "2026-10-30", "album"), Release.of(2, "", "2026-10-31", "album"), Release.of(3, "", "2027-01-08", "album"), Release.of(4, "", "2026-12-20", "compile"),
                Release.of(5, "", "2026-12-24", "single"), Release.of(6, "", "2026-12-01", "ep"), Release.of(7, "", "2026-12-02", "single"), Release.of(8, "", "2026-12", "single"), Release.of(9, "", "null", "single"), Release.of(10, "", "", "ep")), day)) s.append(r.id);
        eq(s, "576");
        eq(picture("null") + picture("") + picture(null) + picture("https://x/y.jpg"), "https://x/y.jpg");
        eq(title("Neu (feat. B)") + title("Platte [ft. X]"), "neuplatte");
        System.out.println("FitLogic OK");
    }
}
