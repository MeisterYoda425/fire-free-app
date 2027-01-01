package de.firefree.player;

/** Pure logic of the Android Auto extras (subtitles, repeat cycle, lyric line throttle); self-tested on the plain JVM. */
final class AutoLogic {
    private AutoLogic() {}

    static final String ACT_SHUFFLE = "ff_shuffle", ACT_REPEAT = "ff_repeat", ACT_FAV = "ff_fav", ACT_BACK = "ff_back", ACT_FWD = "ff_fwd";
    static final long BACK_MS = 15_000, FWD_MS = 30_000;
    static final int SINGLE_MAX = 4; // an album with at most this many tracks is listed under "Singles & EPs"

    /** 225000 ms -> "3:45", 3 725 000 -> "1:02:05", none -> "". */
    static String dur(long ms) {
        if (ms <= 0) return "";
        long s = ms / 1000, h = s / 3600, m = s / 60 % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s % 60) : String.format("%d:%02d", m, s % 60);
    }

    /** "3 · Künstler · 3:45" (parts that are missing are left out). ticks = Jellyfin RunTimeTicks. */
    static String trackSub(int number, String artist, long ticks) {
        return join(number > 0 ? String.valueOf(number) : null, artist, dur(ticks / 10_000L));
    }

    /** "Künstler · 2019" */
    static String albumSub(String artist, int year) { return join(artist, year > 0 ? String.valueOf(year) : null); }

    /** "12 Titel" */
    static String count(int n) { return n <= 0 ? "" : n + " Titel"; }

    /** First letter for the A-Z lists: "Ärzte" -> "A", "2Pac" -> "#". */
    static String initial(String name) {
        String k = AudioLogic.fold(name);
        return !k.isEmpty() && k.charAt(0) >= 'a' && k.charAt(0) <= 'z' ? k.substring(0, 1).toUpperCase(java.util.Locale.ROOT) : "#";
    }

    static boolean single(int childCount) { return childCount > 0 && childCount <= SINGLE_MAX; }

    private static String join(String... p) {
        StringBuilder b = new StringBuilder();
        for (String s : p) if (s != null && !s.isEmpty()) b.append(b.length() > 0 ? " · " : "").append(s);
        return b.toString();
    }

    /** off -> all -> one -> off (AudioLogic.REPEAT_*). */
    static int nextRepeat(int r) { return (r + 1) % 3; }

    static String repeatName(int r) { return r == AudioLogic.REPEAT_ALL ? "Alle wiederholen" : r == AudioLogic.REPEAT_ONE ? "Titel wiederholen" : "Wiederholen"; }

    /**
     * Which lyric line the car shows: at most one change per MIN_MS (a new line waits for the next call), but going back to
     * the normal artist line ("" = no line) is immediate. offer() returns the new text, or null when nothing changes.
     */
    static final class LineThrottle {
        static final long MIN_MS = 700;
        private String shown = "";
        private long at = -MIN_MS;

        String offer(String line, long now) {
            if (line == null) line = "";
            if (line.equals(shown)) return null;
            if (!line.isEmpty() && now - at < MIN_MS) return null;
            shown = line;
            at = now;
            return line;
        }

        void reset() { shown = ""; at = -MIN_MS; }
    }

    public static void main(String[] a) {
        assert dur(225_000).equals("3:45") && dur(3_725_000).equals("1:02:05") && dur(0).isEmpty() && dur(-5).isEmpty() && dur(59_999).equals("0:59");
        assert trackSub(3, "Ado", 2_250_000_000L).equals("3 · Ado · 3:45");
        assert trackSub(0, "Ado", 0).equals("Ado") && trackSub(0, null, 600_000_000L).equals("1:00") && trackSub(0, "", 0).isEmpty();
        assert albumSub("Ado", 2019).equals("Ado · 2019") && albumSub("", 2019).equals("2019") && albumSub("Ado", 0).equals("Ado");
        assert count(12).equals("12 Titel") && count(0).isEmpty();
        assert initial("Ärzte").equals("A") && initial("(die) Band").equals("D") && initial("2Pac").equals("#") && initial("").equals("#") && initial("東京").equals("#");
        assert single(1) && single(4) && !single(5) && !single(0);
        assert nextRepeat(AudioLogic.REPEAT_OFF) == AudioLogic.REPEAT_ALL && nextRepeat(AudioLogic.REPEAT_ALL) == AudioLogic.REPEAT_ONE
                && nextRepeat(AudioLogic.REPEAT_ONE) == AudioLogic.REPEAT_OFF;
        LineThrottle t = new LineThrottle();
        assert "A".equals(t.offer("A", 0)) && t.offer("A", 100) == null;
        assert t.offer("B", 300) == null && "B".equals(t.offer("B", 800)); // too early, then allowed
        assert t.offer("C", 900) == null;
        assert "".equals(t.offer("", 900)) && t.offer("", 1000) == null; // restore is immediate
        assert "C".equals(t.offer("C", 1700));
        t.reset();
        assert t.offer("", 0) == null && "X".equals(t.offer("X", 1));
        System.out.println("AutoLogic OK");
    }
}
