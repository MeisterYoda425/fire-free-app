package de.firefree.player;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** What is asked for at the Internet Archive and how its answers are read; plain Java so it is tested in the build. The service checks the licence again. */
final class FreeLogic {
    private FreeLogic() {}

    private static final String[][] KINDS = {{"flac", "FLAC"}, {"wav", "WAV"}, {"aiff", "AIFF"}, {"lossless", "M4A"}, {"m4a", "M4A"}, {"opus", "Opus"}, {"ogg", "OGG"}, {"mp3", "MP3"}, {"aac", "AAC"}, {"wma", "WMA"}}; // best first
    /** File endings, best first; the same order as KINDS in freemusic.py. */
    static final String[] ENDS = {"flac", "wav", "aif aiff", "m4a", "opus", "ogg", "mp3", "aac", "wma"};
    private static final String FREE = " AND (collection:etree OR (collection:netlabels AND licenseurl:*creativecommons*)) AND NOT collection:stream_only AND NOT access-restricted-item:true";

    static String plain(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("['\u2019`]", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim(); } // also keeps operators out

    static List<String> words(String s) { return Arrays.asList(plain(s).split(" ")); }

    /** Everything that fits all words; null when nothing is left to look for. */
    static String query(String typed) {
        String w = plain(typed);
        return w.isEmpty() ? null : "(" + w + ")" + FREE;
    }

    /** Song names are often missing in the archive's index: the first or last words may be the artist. */
    static String byArtist(String typed) {
        String[] w = plain(typed).split(" ");
        StringBuilder b = new StringBuilder();
        for (int n = Math.min(3, w.length - 1); n > 0; n--)
            for (int from : new int[] {0, w.length - n})
                b.append(b.length() > 0 ? " OR " : "").append("creator:\"").append(String.join(" ", Arrays.copyOfRange(w, from, from + n))).append("\"^").append(n * n * 10);
        return b.length() == 0 ? null : "(" + b + ")" + FREE;
    }

    /** Is this the song that was typed? All words fit artist or title, and what the artist does not explain stands in the title. */
    static boolean hit(String typed, String artist, String title) {
        List<String> a = words(artist), t = words(title);
        boolean song = false;
        for (String w : words(typed)) {
            if (a.contains(w)) continue;
            if (!t.contains(w)) return false;
            song = true;
        }
        return song;
    }

    /** Best format in the archive's list ("VBR MP3, Ogg Vorbis"), "" without music. */
    static String kind(String formats) {
        String f = formats.toLowerCase(Locale.ROOT);
        for (String[] k : KINDS) if (f.contains(k[0])) return k[1];
        return "";
    }

    static String ext(String file) { return file.substring(file.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT); }

    /** Song name; without one the file name, freed of artist and number ("A_-_01_-_Song.ogg" -> "Song"). */
    static String title(String title, String file, String artist) {
        if (!title.isEmpty()) return title;
        String s = file.substring(file.lastIndexOf('/') + 1).replaceAll("\\.[^.]*$", "").replace('_', ' ').replaceAll(" +", " ").trim();
        if (!artist.isEmpty() && s.toLowerCase(Locale.ROOT).startsWith(artist.toLowerCase(Locale.ROOT) + " - ")) s = s.substring(artist.length() + 3);
        String t = s.replaceFirst("^\\d{1,3}( - |\\. ?| )", "").trim();
        return t.isEmpty() ? s : t;
    }

    /** "255.96" or "4:15" -> "4:15". */
    static String time(String length) {
        if (length.contains(":")) return length.replaceFirst("^0(?=\\d:)", "");
        try { int s = Math.round(Float.parseFloat(length)); return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60; } catch (NumberFormatException e) { return ""; }
    }

    static String licence(String url, boolean concert) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("creativecommons\\.org/licenses/([a-z-]+)").matcher(url);
        return m.find() ? "Creative Commons " + m.group(1).toUpperCase(Locale.ROOT) : url.contains("creativecommons") ? "Creative Commons" : concert ? "Vom K\u00fcnstler freigegebenes Konzert" : "";
    }

    static String date(String d) { return d.matches("\\d{4}-\\d\\d-\\d\\d.*") ? d.substring(8, 10) + "." + d.substring(5, 7) + "." + d.substring(0, 4) : d; }

    public static void main(String[] x) {
        assert query("Jazz OR \"x\") b\u00e4r").startsWith("(jazz or x b\u00e4r) AND (") && query(" ?! ") == null;
        assert byArtist("ProleteR April Showers").startsWith("(creator:\"proleter april\"^40 OR creator:\"april showers\"^40 OR creator:\"proleter\"^10 OR creator:\"showers\"^10) AND") && byArtist("jazz") == null;
        assert hit("Jack Johnson Banana Pancakes", "Jack Johnson", "Banana Pancakes >") && hit("dont stop", "X", "Don't Stop") && !hit("Jack Johnson", "Jack Johnson", "Jack") && !hit("Jack Johnson Banana", "Jack Johnson", "Better Together");
        assert "FLAC".equals(kind("VBR MP3, 24bit Flac")) && "MP3".equals(kind("Text, VBR MP3")) && kind("Text, JPEG").isEmpty();
        assert "4:16".equals(time("255.96")) && "4:05".equals(time("04:05")) && time("").isEmpty() && "14.06.2008".equals(date("2008-06-14")) && "2012".equals(date("2012"));
        assert "Song".equals(title("", "d/A_-_01_-_Song.ogg", "a")) && "99 Luft".equals(title("99 Luft", "x.ogg", "")) && "B - 1".equals(title("", "B - 1.ogg", "")) && "Creative Commons BY-NC".equals(licence("http://creativecommons.org/licenses/by-nc/3.0/", false));
        System.out.println("FreeLogic OK");
    }
}
