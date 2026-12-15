package de.firefree.player;

import java.util.Locale;

/** Spotify-like "Musikvideo" button: does a library music video belong to the playing song? Pure logic, self-tested. */
final class MusicVideoMatch {
    private MusicVideoMatch() {}

    /** Lower case, brackets ("(Official Video)", "[Remastered]") and punctuation removed, single spaces. */
    static String norm(String s) {
        if (s == null) return "";
        String t = s.toLowerCase(Locale.ROOT).replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " ");
        t = t.replace("&", " and ").replaceAll("['\u2019`\u00b4]", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim(); // don't = dont
        return t.replaceAll(" +", " ");
    }

    /** Letters and digits only, lower case: "I Don't Want" and "i dont want" both give "idontwant" (search without apostrophes). */
    static String compact(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    /** The longest word of a typed search (the server is asked for it when the whole phrase finds nothing). */
    static String longestWord(String s) {
        String best = "";
        for (String w : norm(s).split(" ")) if (w.length() >= best.length()) best = w; // ties: the later word ("dont" in "i dont want to be a hero" would find nothing)
        return best;
    }

    /** Search term for the server: the title without bracket parts. */
    static String term(String title) { return norm(songTitle(title)); }

    /** Song title without a version suffix: "I Don't Want To Be A Hero - 2008 Remaster" -> "I Don't Want To Be A Hero". */
    static String songTitle(String title) {
        if (title == null) return "";
        int i = title.indexOf(" - ");
        if (i < 0) i = title.indexOf(" – ");
        return i > 1 ? title.substring(0, i) : title;
    }

    /** videoName e.g. "Tarkan - Şımarık (Official Video)", videoArtists the video's artists joined; title/artist of the song. */
    static boolean matches(String videoName, String videoArtists, String title, String artist) {
        String t = term(title);
        if (t.length() < 2) return false;
        String v = " " + norm(videoName) + " ";
        if (!v.contains(" " + t + " ")) return false; // whole words: "Love" must not match "Lovely"
        String a = norm(artist);
        if (a.isEmpty()) return true;
        String all = v + norm(videoArtists) + " ";
        return all.contains(" " + a + " ") || norm(videoArtists).isEmpty() && v.trim().equals(t);
    }

    public static void main(String[] x) {
        assert matches("Tarkan - Şımarık (Official Video)", "", "Şımarık", "Tarkan");
        assert matches("Gangnam Style", "PSY", "Gangnam Style (강남스타일)", "PSY");
        assert matches("Gangnam Style", "", "Gangnam Style", "PSY") : "video without artist info, exact title";
        assert !matches("Lovely", "Billie Eilish", "Love", "Billie Eilish") : "whole words only";
        assert !matches("Hello", "Lionel Richie", "Hello", "Adele") : "same title, other artist";
        assert !matches("Hello - Live", "", "Hello", "Adele") : "no artist info and not the exact title";
        assert !matches("Anything", "", "", "X");
        assert matches("Johnny Hates Jazz - I Don\u2019t Want to Be a Hero", "", "I Don't Want To Be A Hero", "Johnny Hates Jazz") : "apostrophes";
        assert matches("Johnny Hates Jazz - I Don't Want To Be A Hero", "", "I Don't Want To Be A Hero - 2008 Remaster", "Johnny Hates Jazz") : "version suffix";
        assert compact("I Don't Want To Be A Hero").contains(compact("i dont want to be"));
        assert longestWord("i dont want to be a hero").equals("hero");
        assert term("Danza Kuduro (feat. Lucenzo)").equals("danza kuduro");
        System.out.println("MusicVideoMatch OK");
    }
}
