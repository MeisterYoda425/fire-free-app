package de.firefree.player;

import java.text.Normalizer;
import java.util.*;

/** What the pages show instead of the server's raw values (German age ratings, one short genre list) and which search hit is the best. Pure Java. */
final class ShowLogic {
    private ShowLogic() {}

    /** "DE-12", "DE/12", "FSK-12", "FSK 12" -> "FSK 12"; any other system is neither converted nor shown (null). RatingFilter keeps reading the original. */
    static String fsk(String official) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(?:FSK[ -]?|DE[-/])(0|6|12|16|18)").matcher(official == null ? "" : official.trim());
        return m.matches() ? "FSK " + m.group(1) : null;
    }

    /** Genres of films and series as shown -> further names they may have on the server. */
    private static final Map<String, List<String>> GENRES = new LinkedHashMap<>();
    static {
        String[][] g = {{"Action", "Action & Adventure"}, {"Abenteuer", "Adventure", "Action & Adventure"}, {"Animation"}, {"Komödie", "Comedy"}, {"Krimi", "Crime"},
                {"Dokumentation", "Documentary", "Dokumentarfilm"}, {"Drama"}, {"Familie", "Family"}, {"Historie", "History"}, {"Horror"},
                {"Musik", "Music"}, {"Mystery"}, {"Romantik", "Romance", "Romanze", "Liebesfilm"}, {"Science-Fiction", "Sci-Fi", "Science Fiction", "Sci-Fi & Fantasy"}, {"Fantasy", "Sci-Fi & Fantasy"}, {"Thriller"},
                {"Krieg", "War", "Kriegsfilm", "War & Politics", "Krieg & Politik"}, {"Western"}, {"Kinder", "Kids", "Children"}, {"Reality"}, {"Anime"}, {"Sport", "Sports"}};
        for (String[] s : g) GENRES.put(s[0], Arrays.asList(s));
    }

    /** All names the shown genre may have on the server; an unknown one only itself. */
    static List<String> raw(String shown) {
        Set<String> out = new LinkedHashSet<>();
        for (String g : genres(Collections.singletonList(shown))) out.addAll(GENRES.getOrDefault(g, Collections.singletonList(g)));
        return new ArrayList<>(out);
    }

    /** Server genres as shown, in their order, each once; unknown ones only if nothing else is left. */
    static List<String> genres(List<String> server) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : server) for (Map.Entry<String, List<String>> e : GENRES.entrySet()) for (String r : e.getValue()) if (r.equalsIgnoreCase(s.trim())) out.add(e.getKey());
        return new ArrayList<>(out.isEmpty() ? new LinkedHashSet<>(server) : out);
    }

    /** The same as a sorted list to choose from. */
    static List<String> menu(List<String> server) {
        List<String> l = genres(server);
        l.sort(java.text.Collator.getInstance(Locale.GERMAN));
        return l;
    }

    // ---- best search hit
    /** 3 = the same name, 2 = begins with it, 1 = a word begins with it, 0 = else; the better of with and without a leading article. Same rules as the launcher's Best. */
    static int rank(String name, String query) {
        String n = plain(name == null ? "" : name), q = plain(query);
        return Math.max(fit(n, q), fit(bare(n), bare(q)));
    }

    private static int fit(String n, String q) { return q.isEmpty() ? 0 : n.equals(q) ? 3 : n.startsWith(q) ? 2 : n.contains(" " + q) ? 1 : 0; }

    private static String plain(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replace("ß", "ss").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static String bare(String s) { return s.replaceFirst("^(the|der|die|das) ", ""); }

    private static final List<String> KIND = Arrays.asList("MusicArtist", "Movie", "Series", "MusicAlbum", "Audio", "Playlist", "Episode");

    /** The hit to show large: the better name wins, then the kind (artist first), then the earlier one; -1 = no name is or begins with the query. */
    static int best(List<String> types, List<String> names, String query) {
        int top = -1, rank = 0;
        for (int i = 0; i < names.size(); i++) {
            int k = KIND.indexOf(types.get(i)), r = k < 0 ? 0 : rank(names.get(i), query);
            if (r >= 2 && (r > rank || r == rank && k < KIND.indexOf(types.get(top)))) { top = i; rank = r; }
        }
        return top;
    }

    static String kind(String type) {
        switch (type) {
            case "MusicArtist": return "Künstler";
            case "Movie": return "Film";
            case "Series": return "Serie";
            case "MusicAlbum": return "Album";
            case "Audio": return "Lied";
            case "Playlist": return "Playlist";
            default: return "Folge";
        }
    }

    /** Kinds of hits in the order of their rows; songs follow as a list. */
    static final String[] TILES = {"Movie", "Series", "MusicArtist", "MusicAlbum", "Playlist", "Episode"};
    static final String[] HEADS = {"Filme", "Serien", "Künstler", "Alben", "Playlists", "Folgen"};

    /**
     * Which row each kind goes to: the first one with enough room left, so few hits of several kinds share a row; what is wider than the page
     * gets a row of its own that scrolls. The first row starts with the best hit (its width, 0 = none), which is never left alone.
     */
    static int[] rows(int best, int[] widths, int gap, int room) {
        int[] out = new int[widths.length];
        List<Integer> used = new ArrayList<>();
        used.add(best);
        for (int i = 0; i < widths.length; i++) {
            int r = 0;
            while (r < used.size() && used.get(r) > 0 && used.get(r) + gap + widths[i] > room && !(i == 0 && best > 0)) r++;
            if (r == used.size()) used.add(0);
            used.set(r, used.get(r) + (used.get(r) > 0 ? gap : 0) + widths[i]);
            out[i] = r;
        }
        return out;
    }

    /** " · Sade", or nothing. */
    static String more(String s) { return s == null || s.isEmpty() ? "" : " · " + s; }

    private static List<String> l(String... s) { return Arrays.asList(s); }

    /** The server's part of the filters of a film list, without "Filters=". Same as listFilter() of the PC app. */
    static String find(boolean uhd, int decade, String audio) {
        StringBuilder q = new StringBuilder(uhd ? "&is4K=true" : "");
        for (int i = 0; decade > 0 && i < 10; i++) q.append(i == 0 ? "&years=" : ",").append(decade + i);
        return audio == null ? q.toString() : q.append("&audioLanguages=").append(audio.replace(",", "%2C")).toString();
    }

    /** {letter, place of its first title} of a list in the server's order; everything that is no letter is "#". */
    static List<int[]> letters(List<String> names) {
        List<int[]> out = new ArrayList<>();
        java.util.Set<Character> seen = new java.util.HashSet<>();
        for (int i = 0; i < names.size(); i++) { char c = AudioLogic.letter(names.get(i)); if (seen.add(c)) out.add(new int[] {c, i}); }
        return out;
    }

    public static void main(String[] a) {
        assert find(false, 0, null).isEmpty();
        assert "&is4K=true&years=1990,1991,1992,1993,1994,1995,1996,1997,1998,1999&audioLanguages=ger%2Cdeu".equals(find(true, 1990, "ger,deu")) : find(true, 1990, "ger,deu");
        StringBuilder az = new StringBuilder();
        for (int[] x : letters(l("00012 Monkeys", "alien", "Ärger", "brazil", "Zorro"))) az.append((char) x[0]).append(x[1]);
        assert "#0A1B3Z4".equals(az.toString()) : az;
        for (String s : l("FSK 12", "FSK-12", "DE-12", "DE/12", "fsk-12 ")) assert "FSK 12".equals(fsk(s)) : s;
        assert "FSK 0".equals(fsk("DE-0")) && "FSK 18".equals(fsk("FSK-18"));
        for (String s : new String[] {null, "", "PG-13", "R", "TV-14", "12+", "12", "DE-13", "FSK 120"}) assert fsk(s) == null : s;

        assert genres(l("Sci-Fi & Fantasy", "Science Fiction", "magic", "comedy", "Komödie")).equals(l("Science-Fiction", "Fantasy", "Komödie"));
        assert genres(l("Romanze", "Kriegsfilm", "War & Politics", "Krieg & Politik", "Anime", "Sports", "Harem")).equals(l("Romantik", "Krieg", "Anime", "Sport"));
        assert genres(l("Action & Adventure", "Adventure")).equals(l("Action", "Abenteuer"));
        assert genres(l("magic", "Harem")).equals(l("magic", "Harem")) && genres(l()).isEmpty();
        assert menu(l("Drama", "Adventure", "all-girls school", "Abenteuer")).equals(l("Abenteuer", "Drama"));
        assert raw("Abenteuer").equals(l("Abenteuer", "Adventure", "Action & Adventure")) && raw("Adventure").equals(raw("Abenteuer")) && raw("Harem").equals(l("Harem"));
        for (String g : GENRES.keySet()) for (String r : raw(g)) assert genres(l(r)).contains(g) : r;

        Object[][] t = {{"The Beatles", "beatles", 3}, {"Beyoncé", "BEYONCE", 3}, {"Sadeness", "sade", 2}, {"Das Boot", "boot", 3}, {"Paris, Texas", "texas", 1}, {"Der Kreuzzug", "sade", 0},
                {"Ambassade", "sade", 0}, {"Die", "die", 3}, {"The Matrix", "the", 2}, {"Matrix Reloaded", "the matrix", 2}, {"Spider-Man", "spider man", 3}, {"Egal", "!", 0}, {"", "x", 0}, {null, "x", 0}, {"Sade", " ", 0}};
        for (Object[] x : t) assert rank((String) x[0], (String) x[1]) == (Integer) x[2] : x[0] + " / " + x[1];
        assert best(l("Episode", "Audio", "MusicArtist"), l("Der Kreuzzug", "Sadeness", "Sade"), "sade") == 2;
        assert best(l("Audio", "Movie", "MusicArtist"), l("Queen", "The Queen", "Queen"), "queen") == 2;
        assert best(l("MusicArtist", "Episode"), l("Star Wars Band", "Star Wars"), "star wars") == 1;
        assert best(l("Movie", "Person"), l("Paris, Texas", "Texas"), "texas") == -1 && best(l(), l(), "x") == -1;
        assert best(l("Movie", "Movie"), l("Dune", "Dune"), "dune") == 0;
        assert Arrays.equals(rows(368, new int[] {108, 150}, 16, 810), new int[] {0, 0}); // Stargate and one album beside Sade
        assert Arrays.equals(rows(368, new int[] {1500, 316, 150, 108}, 16, 810), new int[] {0, 1, 1, 1});
        assert Arrays.equals(rows(0, new int[] {1500, 316, 1200, 150}, 16, 810), new int[] {0, 1, 2, 1});
        assert Arrays.equals(rows(368, new int[] {300, 316, 108}, 16, 810), new int[] {0, 1, 0}) && rows(0, new int[0], 16, 810).length == 0;
        System.out.println("ShowLogic ok");
    }
}
