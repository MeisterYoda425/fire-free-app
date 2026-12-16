package de.firefree.player;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure logic of the audiobook player screens (no Android, no org.json): one flat chapter list over all files of a book, chapter at a
 * position, remaining time, bookmarks as JSON. Positions are "book time" (ms from the start of the whole book). Self-test: java -ea BookPlayerLogic.
 */
final class BookPlayerLogic {
    private BookPlayerLogic() {}

    /** One chapter: a chapter of a file, or (file without chapters) the file itself. */
    static final class Ch {
        final String name;
        final int file;
        final long fileMs, bookMs;
        Ch(String name, int file, long fileMs, long bookMs) { this.name = name; this.file = file; this.fileMs = fileMs; this.bookMs = bookMs; }
    }

    /** chapMs/names per file (empty = no chapters), file titles and the start of each file in the book. */
    static List<Ch> chapters(long[][] chapMs, String[][] names, String[] titles, long[] offsets) {
        List<Ch> l = new ArrayList<>();
        for (int f = 0; f < offsets.length; f++) {
            if (f < chapMs.length && chapMs[f] != null && chapMs[f].length > 0) {
                for (int i = 0; i < chapMs[f].length; i++)
                    l.add(new Ch(f < names.length && names[f] != null && i < names[f].length ? names[f][i] : "", f, chapMs[f][i], offsets[f] + chapMs[f][i]));
            } else l.add(new Ch(f < titles.length ? titles[f] : "", f, 0, offsets[f]));
        }
        return l;
    }

    /** Index of the chapter that holds `bookMs` (the last one that started); 0 before the first, -1 for an empty list. */
    static int chapterAt(List<Ch> l, long bookMs) {
        int r = l.isEmpty() ? -1 : 0;
        for (int i = 0; i < l.size(); i++) if (l.get(i).bookMs <= bookMs) r = i; else break;
        return r;
    }

    /** End of chapter i in book time (start of the next one, else the end of the book). */
    static long chapterEnd(List<Ch> l, int i, long totalMs) { return i + 1 < l.size() ? l.get(i + 1).bookMs : Math.max(totalMs, l.get(i).bookMs); }

    /** 0..1 inside chapter i. */
    static float chapterFrac(List<Ch> l, int i, long totalMs, long bookMs) {
        if (i < 0) return 0f;
        long a = l.get(i).bookMs, len = chapterEnd(l, i, totalMs) - a;
        return len <= 0 ? 0f : Math.max(0f, Math.min(1f, (float) (bookMs - a) / len));
    }

    /** Index of the file that holds `bookMs` (offsets ascending). */
    static int fileAt(long[] offsets, long bookMs) {
        int r = 0;
        for (int i = 0; i < offsets.length; i++) if (offsets[i] <= bookMs) r = i; else break;
        return r;
    }

    /** "noch 3 Std 12 Min", "noch 40 Min", "noch 1 Min" (rounded up to the minute; "" when nothing is left). */
    static String left(long ms) {
        if (ms <= 0) return "";
        long min = (ms + 59_999) / 60_000, h = min / 60;
        return "noch " + (h > 0 ? h + " Std" + (min % 60 > 0 ? " " + min % 60 + " Min" : "") : min + " Min");
    }

    /** Chapter heading: its own name, else "Kapitel N". */
    static String chapterName(List<Ch> l, int i) {
        if (i < 0 || i >= l.size()) return "";
        String n = l.get(i).name;
        return n == null || n.trim().isEmpty() ? "Kapitel " + (i + 1) : n;
    }

    /** Title of the book: a book made of files is named by its album (the file titles are the chapters), a single file by its title. */
    static String bookTitle(boolean multi, String title, String album) {
        return multi && album != null && !album.isEmpty() ? album : title == null ? "" : title;
    }

    // ---- bookmarks: [{"p":book ms,"l":"Kapitel 3 · 1:02"}]
    static final class Mark {
        final long bookMs;
        final String label;
        Mark(long bookMs, String label) { this.bookMs = bookMs; this.label = label; }
    }

    /** "Kapitel 3 · 1:02" (position inside the chapter). */
    static String markLabel(List<Ch> l, int ch, long bookMs) {
        return ch < 0 ? AudioLogic.clock(bookMs) : chapterName(l, ch) + " · " + AudioLogic.clock(bookMs - l.get(ch).bookMs);
    }

    /** New list with the mark added in time order; a mark within 2 s of an existing one is not added again (same list returned). */
    static List<Mark> add(List<Mark> l, Mark m) {
        for (Mark x : l) if (Math.abs(x.bookMs - m.bookMs) < 2000) return l;
        List<Mark> r = new ArrayList<>(l);
        int at = r.size();
        for (int i = 0; i < r.size(); i++) if (r.get(i).bookMs > m.bookMs) { at = i; break; }
        r.add(at, m);
        return r;
    }

    static String toJson(List<Mark> l) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) b.append(',');
            b.append("{\"p\":").append(l.get(i).bookMs).append(",\"l\":\"");
            for (char c : l.get(i).label.toCharArray()) {
                if (c == '"' || c == '\\') b.append('\\').append(c);
                else if (c < 32) b.append(' ');
                else b.append(c);
            }
            b.append("\"}");
        }
        return b.append(']').toString();
    }

    /** Reads what toJson wrote; anything unreadable gives the marks found so far (never throws). */
    static List<Mark> fromJson(String s) {
        List<Mark> r = new ArrayList<>();
        if (s == null) return r;
        long p = -1;
        String lab = "";
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '{') { p = -1; lab = ""; i++; }
            else if (c == '}') { if (p >= 0) r.add(new Mark(p, lab)); p = -1; i++; }
            else if (c == '"') {
                int[] at = {i + 1};
                String key = str(s, at);
                i = at[0];
                while (i < n && (s.charAt(i) == ' ' || s.charAt(i) == ':')) i++;
                if (key.equals("l") && i < n && s.charAt(i) == '"') { at[0] = i + 1; lab = str(s, at); i = at[0]; }
                else if (key.equals("p")) {
                    int e = i;
                    while (e < n && Character.isDigit(s.charAt(e))) e++;
                    try { p = Long.parseLong(s.substring(i, e)); } catch (NumberFormatException x) { p = -1; }
                    i = Math.max(e, i);
                }
            } else i++;
        }
        return r;
    }

    /** Reads a string body starting at at[0] (after the opening quote); at[0] ends behind the closing quote. */
    private static String str(String s, int[] at) {
        StringBuilder b = new StringBuilder();
        int i = at[0];
        while (i < s.length() && s.charAt(i) != '"') {
            if (s.charAt(i) == '\\' && i + 1 < s.length()) i++;
            b.append(s.charAt(i++));
        }
        at[0] = Math.min(s.length(), i + 1);
        return b.toString();
    }

    public static void main(String[] a) {
        long[][] cm = {{0, 60_000, 150_000}, {}};
        String[][] nm = {{"Prolog", "", "Zwei"}, {}};
        List<Ch> l = chapters(cm, nm, new String[] {"x", "Datei zwei"}, new long[] {0, 200_000});
        assert l.size() == 4 && l.get(3).file == 1 && l.get(3).bookMs == 200_000 && l.get(2).bookMs == 150_000 && l.get(1).fileMs == 60_000;
        assert chapterAt(l, 0) == 0 && chapterAt(l, 59_999) == 0 && chapterAt(l, 60_000) == 1 && chapterAt(l, 199_999) == 2 && chapterAt(l, 9_999_999) == 3;
        assert chapterAt(new ArrayList<Ch>(), 5) == -1;
        assert chapterName(l, 0).equals("Prolog") && chapterName(l, 1).equals("Kapitel 2") && chapterName(l, 3).equals("Datei zwei") && chapterName(l, 9).isEmpty();
        assert chapterEnd(l, 1, 500_000) == 150_000 && chapterEnd(l, 3, 500_000) == 500_000 && chapterEnd(l, 3, 0) == 200_000;
        assert Math.abs(chapterFrac(l, 1, 500_000, 105_000) - .5f) < .001f && chapterFrac(l, 3, 500_000, 100) == 0f && chapterFrac(l, -1, 5, 5) == 0f;
        assert fileAt(new long[] {0, 200_000}, 199_999) == 0 && fileAt(new long[] {0, 200_000}, 200_000) == 1 && fileAt(new long[] {0}, 5) == 0;
        assert left(0).isEmpty() && left(1).equals("noch 1 Min") && left(40 * 60_000L).equals("noch 40 Min") && left(3 * 3_600_000L + 12 * 60_000L).equals("noch 3 Std 12 Min");
        assert left(2 * 3_600_000L).equals("noch 2 Std") && left(3 * 3_600_000L + 12 * 60_000L + 1).equals("noch 3 Std 13 Min");
        assert bookTitle(true, "Teil 1", "Der Hobbit").equals("Der Hobbit") && bookTitle(false, "Faust", "Faust").equals("Faust") && bookTitle(true, "T", "").equals("T");
        List<Mark> m = new ArrayList<>();
        m = add(m, new Mark(90_000, markLabel(l, 1, 90_000)));
        assert m.get(0).label.equals("Kapitel 2 · 0:30");
        m = add(m, new Mark(10_000, "Kapitel \"Eins\" \\ Ärger"));
        assert add(m, new Mark(10_500, "dup")) == m && m.size() == 2 && m.get(0).bookMs == 10_000;
        List<Mark> back = fromJson(toJson(m));
        assert back.size() == 2 && back.get(0).bookMs == 10_000 && back.get(0).label.equals("Kapitel \"Eins\" \\ Ärger") && back.get(1).bookMs == 90_000;
        assert fromJson(null).isEmpty() && fromJson("").isEmpty() && fromJson("[]").isEmpty() && fromJson("müll{").isEmpty() && fromJson("[{\"p\":x}]").isEmpty();
        assert toJson(new ArrayList<Mark>()).equals("[]") && markLabel(l, -1, 61_000).equals("1:01");
        System.out.println("BookPlayerLogic OK");
    }
}
