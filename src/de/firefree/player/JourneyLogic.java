package de.firefree.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * "Klang-Reise": picks tracks of a candidate pool for a mood / energy / length and orders them as a gentle energy arc.
 * Pure logic (no Android, no JSON), self-test in main().
 * shortcut: Jellyfin has no BPM / energy per track, so "energy" is a guess from the genre names plus a small year nudge;
 * tracks without a genre count as medium. Upgrade when the server analysis (mixfind) delivers real BPM values.
 */
final class JourneyLogic {
    static final String[] MOODS = {"Ruhig", "Fokus", "Gute Laune", "Party", "Melancholie", "Workout"};
    /** Energy (0..1) a mood starts with; the slider then moves the peak of the journey. */
    static final double[] BASE = {.2, .3, .65, .85, .3, .9};
    static final int[] LENGTHS = {30, 60, 120};
    /** Decade pills: label and first year. */
    static final String[] DECADES = {"60er", "70er", "80er", "90er", "2000er", "2010er", "2020er"};
    static final int[] DECADE_START = {1960, 1970, 1980, 1990, 2000, 2010, 2020};

    private static final String[] LOW = {"ambient", "klass", "classic", "piano", "new age", "chill", "lounge", "folk", "acoustic", "akust", "soundtrack", "score", "singer", "jazz", "blues", "instrumental"};
    private static final String[] MID = {"pop", "soul", "funk", "disco", "reggae", "indie", "r&b", "country", "schlager", "latin", "world", "ska"};
    private static final String[] HIGH = {"rock", "hip", "rap", "dance", "electro", "house", "techno", "punk", "metal", "edm", "trance", "drum", "hard"};
    private static final String[][] LIKE = {
            {"ambient", "klass", "classic", "piano", "chill", "lounge", "folk", "acoustic", "akust", "new age", "jazz", "instrumental", "soundtrack"},
            {"ambient", "klass", "classic", "instrumental", "electro", "jazz", "piano", "soundtrack", "post", "chill", "lofi", "lo-fi"},
            {"pop", "funk", "disco", "reggae", "soul", "dance", "latin", "schlager", "ska", "country"},
            {"dance", "hip", "rap", "pop", "electro", "house", "disco", "techno", "r&b", "latin"},
            {"blues", "folk", "indie", "singer", "soul", "alternative", "acoustic", "akust", "klass", "piano", "goth"},
            {"rock", "metal", "hip", "rap", "dance", "electro", "punk", "house", "techno", "drum"}};

    static final class Cand {
        final String id, artist, genre;
        final int year;
        final long runMs;
        final double energy;
        Cand(String id, String artist, String genre, int year, long runMs) {
            this.id = id; this.artist = artist == null ? "" : artist; this.genre = genre == null ? "" : genre; this.year = year; this.runMs = runMs;
            this.energy = energy(this.genre, year);
        }
    }

    private static boolean has(String g, String[] keys) {
        for (String k : keys) if (g.contains(k)) return true;
        return false;
    }

    /** Guessed energy 0..1 of a track from its genre names (all genres of the track, joined) and year. */
    static double energy(String genre, int year) {
        String g = genre == null ? "" : genre.toLowerCase(Locale.ROOT);
        double sum = 0;
        int n = 0;
        if (has(g, LOW)) { sum += .2; n++; }
        if (has(g, MID)) { sum += .55; n++; }
        if (has(g, HIGH)) { sum += .85; n++; }
        double e = n == 0 ? .5 : sum / n;
        if (year > 0 && year < 1970) e -= .08;
        else if (year >= 2010) e += .04;
        return Math.max(0, Math.min(1, e));
    }

    /** The quiet part of `l`; with too few quiet songs also the middle ones, loud ones only when there is nothing else (few genres on the server). */
    static <T> List<T> calm(List<T> l, java.util.function.ToDoubleFunction<T> energy) {
        List<T> r = new ArrayList<>();
        for (double max : new double[] {.4, .6, 1}) {
            r.clear();
            for (T t : l) if (energy.applyAsDouble(t) <= max) r.add(t);
            if (r.size() >= 15 || max > .5 && !r.isEmpty()) break;
        }
        return r;
    }

    /** Wanted energy at position f (0..1) of the journey: starts a little below the peak, climbs to it, eases off at the very end. */
    static double target(double peak, double f) {
        double t = peak - .2 * (1 - Math.min(1, f / .6)) - .1 * Math.max(0, (f - .8) / .2);
        return Math.max(0, Math.min(1, t));
    }

    /** Jellyfin "&Years=..." filter of the chosen decades ("" = every year). */
    static String yearsQuery(boolean[] on) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < DECADE_START.length && i < on.length; i++) if (on[i]) for (int y = 0; y < 10; y++) b.append(b.length() == 0 ? "" : ",").append(DECADE_START[i] + y);
        return b.length() == 0 ? "" : "&Years=" + b;
    }

    static String title(int mood, int minutes) { return "Klang-Reise · " + MOODS[mood] + " · " + minutes + " Min."; }

    /** The journey: tracks of `pool` for the mood and the energy peak (slider 0..100), about `minutes` long, ordered as an energy arc, never the same artist twice in a row (if avoidable). */
    static List<Cand> build(List<Cand> pool, int mood, int slider, int minutes, Random rnd) {
        double peak = Math.max(0, Math.min(100, slider)) / 100.0;
        List<Cand> ok = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Cand c : pool) if (c.runMs >= 30_000 && c.runMs <= 15 * 60_000L && ids.add(c.id)) ok.add(c);
        final List<Cand> sorted = new ArrayList<>(ok);
        java.util.IdentityHashMap<Cand, Double> score = new java.util.IdentityHashMap<>();
        for (Cand c : ok) score.put(c, (has(c.genre.toLowerCase(Locale.ROOT), LIKE[mood]) ? .6 : 0) + 1 - 1.5 * Math.abs(c.energy - peak) + .25 * rnd.nextDouble());
        Collections.sort(sorted, (x, y) -> Double.compare(score.get(y), score.get(x)));
        long want = minutes * 60_000L, total = 0;
        List<Cand> pick = new ArrayList<>();
        java.util.Map<String, Integer> per = new java.util.HashMap<>();
        int cap = Math.max(2, minutes / 12);
        for (int pass = 0; pass < 2 && total < want; pass++) // second pass: a small library may need more of one artist
            for (Cand c : sorted) {
                if (total >= want) break;
                if (pick.contains(c)) continue;
                int n = per.containsKey(c.artist) ? per.get(c.artist) : 0;
                if (pass == 0 && n >= cap) continue;
                per.put(c.artist, n + 1);
                pick.add(c);
                total += c.runMs;
            }
        // order: next track = closest to the arc, small jumps preferred, other artist than the one before
        List<Cand> out = new ArrayList<>();
        List<Cand> left = new ArrayList<>(pick);
        double prev = Double.NaN;
        String prevArtist = null;
        for (int i = 0; i < pick.size(); i++) {
            double t = target(peak, pick.size() < 2 ? 1 : i / (double) (pick.size() - 1));
            Cand best = null;
            double bc = 1e9;
            for (Cand c : left) {
                double cost = Math.abs(c.energy - t) + (Double.isNaN(prev) ? 0 : .5 * Math.abs(c.energy - prev)) + (c.artist.equals(prevArtist) ? 10 : 0);
                if (cost < bc) { bc = cost; best = c; }
            }
            left.remove(best);
            out.add(best);
            prev = best.energy;
            prevArtist = best.artist;
        }
        // the greedy walk can strand two tracks of one artist at the end: move such a track to a place where it does not clash
        for (int i = 1; i < out.size(); i++) {
            if (!out.get(i).artist.equals(out.get(i - 1).artist)) continue;
            int before = clashes(out);
            Cand x = out.remove(i);
            boolean moved = false;
            for (int k = 0; k <= out.size() && !moved; k++) {
                out.add(k, x);
                if (clashes(out) < before) moved = true; else out.remove(k);
            }
            if (!moved) out.add(i, x);
        }
        return out;
    }

    private static int clashes(List<Cand> l) {
        int n = 0;
        for (int i = 1; i < l.size(); i++) if (l.get(i).artist.equals(l.get(i - 1).artist)) n++;
        return n;
    }

    public static void main(String[] args) {
        // energy guesses
        assert energy("Ambient", 2001) < .25 && energy("Heavy Metal", 1985) > .8 && energy("", 0) == .5 && energy("Indie Rock", 2015) > .6;
        assert energy("Classical", 1950) < .15;
        List<String> songs = new ArrayList<>(java.util.Collections.nCopies(15, "Ambient"));
        songs.add("Heavy Metal"); songs.add("");
        assert calm(songs, g -> energy(g, 0)).size() == 15;
        songs.subList(0, 10).clear();
        assert calm(songs, g -> energy(g, 0)).size() == 6 : "few quiet ones: unknown genres too, no metal";
        assert calm(java.util.Arrays.asList("Metal"), g -> energy(g, 0)).size() == 1 && calm(new ArrayList<String>(), g -> 0).isEmpty();
        // arc
        assert target(.8, 0) < target(.8, .6) && target(.8, 1) < target(.8, .6) && Math.abs(target(.8, .6) - .8) < 1e-9;
        // years / title
        assert yearsQuery(new boolean[7]).isEmpty();
        assert yearsQuery(new boolean[] {false, false, true, false, false, false, false}).equals("&Years=1980,1981,1982,1983,1984,1985,1986,1987,1988,1989");
        assert title(2, 60).equals("Klang-Reise · Gute Laune · 60 Min.");
        // pool
        String[] gen = {"Rock", "Pop", "Ambient", "Hip Hop", "Jazz", "Electronic", "Folk", "Metal", "Soul", "", "Dance", "Classical"};
        List<Cand> pool = new ArrayList<>();
        Random r = new Random(7);
        for (int i = 0; i < 400; i++) pool.add(new Cand("id" + i, "Artist" + (i % 60), gen[i % gen.length], 1960 + r.nextInt(66), 120_000 + r.nextInt(240_000)));
        pool.add(new Cand("short", "X", "Rock", 2000, 5_000)); // too short: never picked
        pool.add(new Cand("id0", "Dup", "Rock", 2000, 200_000)); // duplicate id: ignored
        for (int mood = 0; mood < MOODS.length; mood++)
            for (int len : LENGTHS) {
                List<Cand> j = build(pool, mood, (int) Math.round(BASE[mood] * 100), len, new Random(mood * 10 + len));
                long ms = 0;
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < j.size(); i++) {
                    ms += j.get(i).runMs;
                    assert seen.add(j.get(i).id) && !j.get(i).id.equals("short");
                    assert i == 0 || !j.get(i).artist.equals(j.get(i - 1).artist) : "artist twice in a row";
                }
                assert ms >= len * 60_000L && ms < len * 60_000L + 6 * 60_000L : "length " + ms + " for " + len;
            }
        // energy follows the slider and the arc rises: a calm journey is calmer than a hard one, the first third calmer than the middle
        double lo = avg(build(pool, 0, 15, 60, new Random(1))), hi = avg(build(pool, 5, 90, 60, new Random(1)));
        assert lo + .2 < hi : lo + " vs " + hi;
        List<Cand> w = build(pool, 5, 90, 120, new Random(2));
        int n = w.size();
        assert avg(w.subList(0, n / 4)) < avg(w.subList(n / 3, 2 * n / 3));
        // few tracks: everything is used, no crash; empty pool gives an empty journey
        assert build(pool.subList(0, 3), 1, 30, 30, new Random(3)).size() == 3;
        assert build(new ArrayList<>(), 1, 30, 30, new Random(3)).isEmpty();
        // one artist only: still ends (artist rule cannot hold)
        List<Cand> one = new ArrayList<>();
        for (int i = 0; i < 20; i++) one.add(new Cand("o" + i, "Solo", "Pop", 2000, 200_000));
        assert build(one, 2, 60, 30, new Random(4)).size() >= 9;
        System.out.println("JourneyLogic OK");
    }

    private static double avg(List<Cand> l) {
        double s = 0;
        for (Cand c : l) s += c.energy;
        return l.isEmpty() ? 0 : s / l.size();
    }
}
