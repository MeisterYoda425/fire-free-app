package de.firefree.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure rules behind the Gemini features (film advisor, spoiler-free questions, translated subtitles): no Android, no JSON. */
public final class AiLogic {
    private AiLogic() {}

    /** What a wish asks for; 0 = no limit. */
    static final class Wish {
        final List<String> genres = new ArrayList<>(), words = new ArrayList<>();
        int minMin, maxMin, yearFrom, yearTo, type; // type: 0 any, 1 films, 2 series
        boolean unseen;
    }

    /** Everyday words -> genre names (German and English libraries). */
    private static final String[][] ALIASES = {
            {"lustig|witzig|zum lachen|komisch", "Komödie", "Comedy"}, {"spannend|nervenkitzel", "Thriller"},
            {"gruselig|gruslig|unheimlich|grusel", "Horror"}, {"romantisch|romanze|liebesfilm", "Liebesfilm", "Romance", "Romanze"},
            {"zeichentrick|animiert|anime", "Animation", "Anime"}, {"traurig|zum weinen|bewegend", "Drama"},
            {"doku", "Dokumentarfilm", "Documentary", "Doku"}, {"krimi", "Krimi", "Crime"}, {"sci-fi|scifi|weltraum", "Science Fiction", "Sci-Fi"},
            {"action", "Action", "Action & Adventure"}, {"abenteuer", "Abenteuer", "Adventure"}, {"kinder|familie", "Familie", "Family", "Kids"}};

    /** The fallback without a key: genre names, "unter N Minuten", "90er", "ab 2010", "ungesehen", film / Serie. */
    static Wish rules(String text, List<String> genres) {
        Wish w = new Wish();
        String s = text == null ? "" : text.toLowerCase(Locale.ROOT);
        for (String g : genres) if (has(s, Pattern.quote(g.toLowerCase(Locale.ROOT)))) w.genres.add(g);
        for (String[] a : ALIASES)
            if (Pattern.compile("\\b(" + a[0] + ")").matcher(s).find())
                for (String g : genres) for (int i = 1; i < a.length; i++) if (g.equalsIgnoreCase(a[i]) && !w.genres.contains(g)) w.genres.add(g);
        Matcher m = Pattern.compile("(unter|weniger als|höchstens|maximal|max\\.?|bis( zu)?|über|mindestens|mehr als|länger als)\\s*(\\d{1,3}|einer|eineinhalb|anderthalb|zwei)\\s*(minuten|min\\b|stunden?|std\\b|h\\b)").matcher(s);
        while (m.find()) {
            String n = m.group(3);
            double v = n.equals("einer") ? 1 : n.equals("zwei") ? 2 : n.matches("\\d+") ? Integer.parseInt(n) : 1.5;
            int min = (int) Math.round(m.group(4).startsWith("min") ? v : v * 60);
            if (m.group(1).matches("über|mindestens|mehr als|länger als")) w.minMin = min; else w.maxMin = min;
        }
        m = Pattern.compile("\\b(19|20)?(\\d0)er").matcher(s);
        if (m.find()) {
            int d = Integer.parseInt(m.group(2));
            w.yearFrom = (m.group(1) != null ? Integer.parseInt(m.group(1)) * 100 : d >= 30 ? 1900 : 2000) + d;
            w.yearTo = w.yearFrom + 9;
        }
        m = Pattern.compile("\\b(ab|seit|nach|vor)\\s+((19|20)\\d\\d)\\b").matcher(s);
        if (m.find()) {
            int y = Integer.parseInt(m.group(2));
            if (m.group(1).equals("vor")) w.yearTo = y - 1; else w.yearFrom = m.group(1).equals("nach") ? y + 1 : y;
        }
        w.unseen = s.contains("ungesehen") || Pattern.compile("(nicht|nie)\\b.{0,20}(gesehen|geschaut)|noch nicht kenn").matcher(s).find();
        boolean series = has(s, "serie|serien"), film = has(s, "film|filme");
        w.type = series == film ? 0 : film ? 1 : 2;
        return w;
    }

    private static boolean has(String text, String alternatives) {
        return Pattern.compile("(?<![\\p{L}])(" + alternatives + ")(?![\\p{L}])").matcher(text).find();
    }

    /** Whether a title satisfies the wish. A series' length is one episode, so a length limit alone means films. */
    static boolean fits(Wish w, boolean series, long minutes, int year, boolean played, List<String> genres) {
        if (w.type == 1 && series || w.type == 2 && !series) return false;
        if (w.maxMin > 0 || w.minMin > 0) {
            if (series && w.type != 2 || minutes <= 0) return false;
            if (w.maxMin > 0 && minutes > w.maxMin || minutes < w.minMin) return false;
        }
        if ((w.yearFrom > 0 || w.yearTo > 0) && (year <= 0 || year < w.yearFrom || w.yearTo > 0 && year > w.yearTo)) return false;
        if (w.unseen && played) return false;
        if (w.genres.isEmpty()) return true;
        for (String g : genres) for (String want : w.genres) if (g.equalsIgnoreCase(want)) return true;
        return false;
    }

    /** How many of the wish's keywords and genres a title carries; the best ones become candidates. */
    static int score(Wish w, String name, String overview, List<String> genres) {
        String s = (name + " " + overview).toLowerCase(Locale.ROOT);
        int n = 0;
        for (String k : w.words) if (k.length() > 2 && s.contains(k.toLowerCase(Locale.ROOT))) n += 2;
        for (String g : genres) for (String want : w.genres) if (g.equalsIgnoreCase(want)) n++;
        return n;
    }

    /** Positions in `picked` that point at a candidate (0..count-1), each candidate once, at most `max`. */
    static List<Integer> valid(List<Integer> picked, int count, int max) {
        List<Integer> out = new ArrayList<>(), seen = new ArrayList<>();
        for (int i = 0; i < picked.size() && out.size() < max; i++) {
            int n = picked.get(i);
            if (n < 0 || n >= count || seen.contains(n)) continue;
            seen.add(n);
            out.add(i);
        }
        return out;
    }

    /** The subtitle lines that started until `pos`, the newest up to `maxChars`, oldest first. Nothing after `pos`. */
    static List<String> upTo(List<PlayerLogic.Cue> cues, long pos, int maxChars) {
        List<String> out = new ArrayList<>();
        int chars = 0;
        for (int i = cues.size() - 1; i >= 0; i--) {
            PlayerLogic.Cue c = cues.get(i);
            if (c.start > pos) continue;
            if ((chars += c.text.length() + 1) > maxChars) break;
            out.add(c.text);
        }
        Collections.reverse(out);
        return out;
    }

    /** The next block still to translate: the one playing at `pos` first, then those after it, then the earlier ones; -1 = all done. */
    static int nextBlock(List<PlayerLogic.Cue> cues, boolean[] done, long pos, int size) {
        int at = 0;
        while (at < cues.size() - 1 && cues.get(at).end < pos) at++;
        for (int i = 0; i < done.length; i++) {
            int b = (at / size + i) % done.length;
            if (!done[b]) return b;
        }
        return -1;
    }

    /** The answers in line order; null unless every line 0..count-1 came exactly once with text. */
    static String[] map(int count, List<Integer> n, List<String> t) {
        if (n.size() != count || t.size() != count) return null;
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            int k = n.get(i);
            if (k < 0 || k >= count || out[k] != null || t.get(i) == null || t.get(i).trim().isEmpty()) return null;
            out[k] = t.get(i).trim();
        }
        return out;
    }

    static boolean german(String lang) { return lang != null && lang.toLowerCase(Locale.ROOT).matches("(ger|deu|de)([-_].*)?"); }

    /** The track to translate from (position in the lists, English preferred); -1 = there is German already, or no text track. */
    static int sourceSub(List<String> langs, List<Boolean> forced, List<Boolean> text) {
        int pick = -1;
        for (int i = 0; i < langs.size(); i++) {
            if (!forced.get(i) && german(langs.get(i))) return -1; // a forced-only German track is not "German available"
            if (!text.get(i) || forced.get(i)) continue;
            String l = langs.get(i) == null ? "" : langs.get(i).toLowerCase(Locale.ROOT);
            if (pick < 0 || l.startsWith("en") && !String.valueOf(langs.get(pick)).toLowerCase(Locale.ROOT).startsWith("en")) pick = i;
        }
        return pick;
    }

    public static void main(String[] args) {
        List<String> g = Arrays.asList("Komödie", "Drama", "Horror", "Science Fiction");
        Wish w = rules("etwas Lustiges unter 90 Minuten", g);
        assert w.genres.equals(Arrays.asList("Komödie")) && w.maxMin == 90 && w.type == 0 && !w.unseen;
        w = rules("Horror Film aus den 90ern, noch nicht gesehen, unter 2 Stunden", g);
        assert w.genres.equals(Arrays.asList("Horror")) && w.yearFrom == 1990 && w.yearTo == 1999 && w.unseen && w.maxMin == 120 && w.type == 1;
        assert rules("ungesehene Science Fiction Serie ab 2010", g).yearFrom == 2010 && rules("Serie", g).type == 2 && rules("2000er", g).yearFrom == 2000;

        Wish c = rules("Komödie unter 90 Minuten ungesehen", g);
        assert fits(c, false, 85, 2001, false, Arrays.asList("Komödie"));
        assert !fits(c, false, 95, 2001, false, Arrays.asList("Komödie")) && !fits(c, true, 25, 2001, false, Arrays.asList("Komödie"));
        assert !fits(c, false, 85, 2001, true, Arrays.asList("Komödie")) && !fits(c, false, 85, 2001, false, Arrays.asList("Drama")) && !fits(c, false, 0, 2001, false, Arrays.asList("Komödie"));

        // picks: only candidates, each once, at most max
        assert valid(Arrays.asList(2, 9, -1, 2, 0, 1), 3, 6).equals(Arrays.asList(0, 4, 5));
        assert valid(Arrays.asList(0, 1, 2), 3, 2).size() == 2 && valid(Arrays.asList(0), 0, 6).isEmpty();

        // subtitle cut: nothing that starts after the position; the newest lines win the space
        List<PlayerLogic.Cue> q = new ArrayList<>();
        for (int i = 0; i < 10; i++) q.add(new PlayerLogic.Cue(i * 1000, i * 1000 + 900, "z" + i));
        assert upTo(q, 3500, 1000).equals(Arrays.asList("z0", "z1", "z2", "z3"));
        assert upTo(q, 3500, 6).equals(Arrays.asList("z2", "z3")) && upTo(q, -1, 100).isEmpty();

        // blocks of 3 over 10 cues: the current one first, then forward, then wrap
        boolean[] done = new boolean[4];
        List<Integer> order = new ArrayList<>();
        for (int b; (b = nextBlock(q, done, 4000, 3)) >= 0; done[b] = true) order.add(b);
        assert order.equals(Arrays.asList(1, 2, 3, 0));
        assert Arrays.equals(map(2, Arrays.asList(1, 0), Arrays.asList("b", "a")), new String[] {"a", "b"});
        assert map(2, Arrays.asList(0), Arrays.asList("a")) == null && map(2, Arrays.asList(0, 0), Arrays.asList("a", "b")) == null
                && map(2, Arrays.asList(0, 2), Arrays.asList("a", "b")) == null && map(1, Arrays.asList(0), Arrays.asList(" ")) == null;

        assert sourceSub(Arrays.asList("fre", "eng"), Arrays.asList(false, false), Arrays.asList(true, true)) == 1;
        assert sourceSub(Arrays.asList("eng", "ger"), Arrays.asList(false, false), Arrays.asList(true, false)) == -1;
        assert sourceSub(Arrays.asList("ger", "eng"), Arrays.asList(true, false), Arrays.asList(true, true)) == 1;
        assert sourceSub(Arrays.asList("eng"), Arrays.asList(false), Arrays.asList(false)) == -1;
        System.out.println("AiLogic ok");
    }
}
