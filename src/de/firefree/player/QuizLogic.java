package de.firefree.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Music quiz, pure part: questions with believable wrong answers (never two right ones), points, ranking. */
final class QuizLogic {
    private QuizLogic() {}

    static final int TITLE = 0, ARTIST = 1, YEAR = 2, ROUNDS = 10, LIMIT_MS = 15_000;

    static final class Song {
        final String id, title;
        final List<String> artists, genres;
        final int year;
        Song(String id, String title, List<String> artists, int year, List<String> genres) {
            this.id = id; this.title = title; this.artists = artists; this.year = year; this.genres = genres;
        }
        String artist() { return String.join(", ", artists); }
    }

    static final class Question {
        final Song song;
        final int kind, right;
        final String[] answers;
        Question(Song song, int kind, String[] answers, int right) { this.song = song; this.kind = kind; this.answers = answers; this.right = right; }
    }

    /** "Song (Remastered 2011)", "Song - Radio Edit" and "song" are the same answer. */
    static String norm(String s) {
        String t = s.toLowerCase(Locale.ROOT).replaceAll("\\(.*?\\)|\\[.*?]", " ").replaceAll("\\s-\\s.*(remaster|edit|version|mix|live|mono|stereo).*$", " ")
                .replaceAll("\\s(feat\\.?|ft\\.)\\s.*$", " ").replaceAll("[^\\p{L}\\p{N}]+", "");
        return t.isEmpty() ? s.toLowerCase(Locale.ROOT).trim() : t;
    }

    private static final Pattern FEAT = Pattern.compile("(?i)\\b(?:feat\\.?|ft\\.|featuring)\\s+([^)\\]]+)");

    /** Every single name in the artist fields and behind "feat." in the title, so nobody who sings is ever a wrong answer. */
    private static Set<String> names(Song s) {
        Set<String> n = new HashSet<>();
        List<String> all = new ArrayList<>(s.artists);
        Matcher m = FEAT.matcher(s.title);
        if (m.find()) all.add(m.group(1));
        for (String a : all) for (String p : a.split("(?i)\\s*(,|;|&|/| feat\\.? | ft\\.? | x | und | and | vs\\.? )\\s*")) if (!p.trim().isEmpty()) n.add(norm(p));
        return n;
    }

    private static int distance(Song a, Song b) {
        int d = a.year > 0 && b.year > 0 ? Math.abs(a.year - b.year) : 12;
        return Collections.disjoint(a.genres, b.genres) ? d + 15 : d;
    }

    /** null: this song has no such question (no year, no artist, too few different answers). */
    static Question question(Song s, List<Song> others, int kind, int thisYear, Random r) {
        List<String> wrong = new ArrayList<>();
        String correct;
        if (kind == YEAR) {
            if (s.year < 1900 || s.year > thisYear) return null;
            correct = String.valueOf(s.year);
            List<Integer> near = new ArrayList<>();
            for (int y = s.year - 7; y <= Math.min(thisYear, s.year + 7); y++) if (y != s.year) near.add(y);
            Collections.shuffle(near, r);
            for (int y : near) if (wrong.size() < 3) wrong.add(String.valueOf(y));
        } else {
            if (kind == ARTIST && (s.artists.isEmpty() || norm(s.artist()).startsWith("various"))) return null;
            correct = kind == ARTIST ? s.artist() : s.title;
            List<Song> close = new ArrayList<>(others);
            Collections.shuffle(close, r);
            Collections.sort(close, (a, b) -> distance(s, a) - distance(s, b));
            Set<String> taken = new HashSet<>(), own = names(s);
            taken.add(norm(correct));
            List<String> near = new ArrayList<>();
            for (Song o : close) {
                if (near.size() >= 12) break;
                if (kind == ARTIST && (o.artists.isEmpty() || norm(o.artist()).startsWith("various") || !Collections.disjoint(own, names(o)))) continue;
                String a = kind == ARTIST ? o.artist() : o.title;
                if (!taken.add(norm(a))) continue;
                near.add(a);
                if (kind == ARTIST) own.addAll(names(o)); // "A" and "A, B" side by side would give both away as wrong
            }
            Collections.shuffle(near, r);
            for (String a : near) if (wrong.size() < 3) wrong.add(a);
        }
        if (wrong.size() < 3) return null;
        int right = r.nextInt(4);
        wrong.add(right, correct);
        return new Question(s, kind, wrong.toArray(new String[0]), right);
    }

    /** Up to `count` questions on different songs (and titles); the kinds take turns. */
    static List<Question> questions(List<Song> pool, List<Song> others, int count, int thisYear, Random r) {
        List<Song> p = new ArrayList<>(pool);
        Collections.shuffle(p, r);
        List<Question> out = new ArrayList<>();
        Set<String> asked = new HashSet<>();
        int kind = r.nextInt(3);
        for (Song s : p) {
            if (out.size() >= count) break;
            if (!asked.add(norm(s.title))) continue;
            for (int k = 0; k < 3; k++) {
                Question q = question(s, others, (kind + k) % 3, thisYear, r);
                if (q != null) { out.add(q); kind = (kind + k + 1) % 3; break; }
            }
        }
        return out;
    }

    /** Right: 100, plus up to 900 for speed. */
    static int points(boolean right, long ms) { return !right ? 0 : 100 + (int) (900 * Math.max(0, LIMIT_MS - Math.max(0, ms)) / LIMIT_MS); }

    /** Player numbers (0-based), best first; equal points keep their order. */
    static List<Integer> ranking(int[] score) {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < score.length; i++) l.add(i);
        Collections.sort(l, (a, b) -> score[b] - score[a]);
        return l;
    }

    public static void main(String[] args) {
        Random r = new Random(1);
        List<Song> pool = new ArrayList<>();
        for (int i = 0; i < 60; i++) pool.add(new Song("id" + i, "Lied " + i, Collections.singletonList("Band " + (i % 9)), 1990 + i % 20, Collections.singletonList(i % 2 == 0 ? "Pop" : "Rock")));
        pool.add(new Song("x", "Lied 1 (Remastered 2011)", Collections.singletonList("Band 1 feat. Band 2"), 1991, Collections.singletonList("Rock")));
        assert norm("Lied 1 (Remastered 2011)").equals(norm("lied 1")) && norm("Song - Radio Edit").equals("song") && norm("???").equals("???");
        for (int n = 0; n < 300; n++) {
            Song s = pool.get(r.nextInt(pool.size()));
            for (int kind = 0; kind < 3; kind++) {
                Question q = question(s, pool, kind, 2027, r);
                assert q != null && q.answers.length == 4;
                Set<String> d = new HashSet<>();
                for (String a : q.answers) assert d.add(norm(a)) : "two equal answers";
                assert q.answers[q.right].equals(kind == TITLE ? s.title : kind == ARTIST ? s.artist() : String.valueOf(s.year));
                if (kind == ARTIST) for (int i = 0; i < 4; i++) assert i == q.right || Collections.disjoint(names(s), names(new Song("", "", Collections.singletonList(q.answers[i]), 0, s.genres)));
                if (kind == YEAR) for (String a : q.answers) assert Integer.parseInt(a) <= 2027;
            }
        }
        Song duet = new Song("d", "Zu zweit (feat. Gast Eins)", Collections.singletonList("Band 1"), 1995, Collections.singletonList("Pop"));
        List<Song> with = new ArrayList<>(pool);
        with.add(new Song("g", "Solo", Collections.singletonList("Gast Eins"), 1995, Collections.singletonList("Pop")));
        with.add(new Song("h", "Noch eins ft. Band 1", Collections.singletonList("Fremde"), 1995, Collections.singletonList("Pop")));
        for (int n = 0; n < 200; n++) for (String a : question(duet, with, ARTIST, 2027, r).answers) assert !a.equals("Gast Eins") && !a.equals("Fremde") : "two right artists";
        for (int n = 0; n < 200; n++) {
            Set<String> seen = new HashSet<>();
            for (String a : question(pool.get(5), pool, ARTIST, 2027, r).answers) for (String one : names(new Song("", "", Collections.singletonList(a), 0, Collections.emptyList()))) assert seen.add(one) : "the same artist in two answers";
        }
        List<Question> qs = questions(pool, pool, 40, 2027, r);
        Set<String> t = new HashSet<>();
        for (Question q : qs) assert t.add(norm(q.song.title)) : "song asked twice";
        assert qs.size() == 40 && questions(pool.subList(0, 3), pool.subList(0, 3), 10, 2027, r).size() <= 3;
        assert points(true, 0) == 1000 && points(true, LIMIT_MS) == 100 && points(true, 99_999) == 100 && points(false, 0) == 0;
        assert ranking(new int[] {5, 9, 5}).toString().equals("[1, 0, 2]");
        System.out.println("QuizLogic OK");
    }
}
