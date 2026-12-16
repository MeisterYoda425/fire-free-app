package de.firefree.player;

/** Pure rules for external tracks (radio, podcasts) played inside AudioPlayer. Self-test: java -ea ExtLogic. */
final class ExtLogic {
    private ExtLogic() {}

    /** Only http(s) streams are played (a feed must not make the player open content:// or file:// addresses). */
    static boolean isHttp(String u) {
        if (u == null) return false;
        String l = u.trim().toLowerCase(java.util.Locale.ROOT);
        return l.startsWith("http://") || l.startsWith("https://");
    }

    /** Song title from the stream's ICY metadata; the station name while it is empty, "null", a dash or just the station again. */
    static String song(String raw, String station) {
        String s = raw == null ? "" : raw.replace(' ', ' ').trim();
        if (s.startsWith("StreamTitle='")) { int e = s.indexOf("';"); s = s.substring(13, e < 0 ? s.length() : e); }
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) s = s.substring(1, s.length() - 1).trim();
        if (s.isEmpty() || s.equalsIgnoreCase("null") || s.equals("-") || s.equalsIgnoreCase(station)) return station == null ? "" : station;
        return s;
    }

    public static void main(String[] a) {
        assert song("  Queen - Bohemian Rhapsody ", "Radio X").equals("Queen - Bohemian Rhapsody");
        assert song(null, "Radio X").equals("Radio X") && song("", "Radio X").equals("Radio X") && song("null", "Radio X").equals("Radio X");
        assert song(" - ", "Radio X").equals("Radio X") && song("-", "Radio X").equals("Radio X") && song("radio x", "Radio X").equals("Radio X");
        assert song("StreamTitle='Abba - Waterloo';StreamUrl='';", "R").equals("Abba - Waterloo");
        assert song("\"Song\"", "R").equals("Song");
        assert isHttp("https://a/b") && isHttp(" HTTP://a") && !isHttp("content://x") && !isHttp("file:///x") && !isHttp(null) && !isHttp("");
    }
}
