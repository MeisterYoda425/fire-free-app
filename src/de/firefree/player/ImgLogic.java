package de.firefree.player;

/** Pure logic of the picture disk cache (self-test: java -ea ImgLogic). */
final class ImgLogic {
    private ImgLogic() {}

    /** Which files to delete so the total is within capBytes: least recently used first (lastModified is touched on every hit). */
    static int[] evict(long[] len, long[] used, long capBytes) {
        long total = 0;
        for (long l : len) total += l;
        if (total <= capBytes) return new int[0];
        Integer[] order = new Integer[len.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> Long.compare(used[a], used[b]));
        int[] out = new int[len.length];
        int n = 0;
        for (int i = 0; i < order.length && total > capBytes; i++) { out[n++] = order[i]; total -= len[order[i]]; }
        return java.util.Arrays.copyOf(out, n);
    }


    // ---- trickplay sheet cache (pure parts)

    /** Number of tile sheets for `count` thumbnails in tileW x tileH cells. */
    static int sheets(int count, int tileW, int tileH) {
        int per = tileW * tileH;
        return per <= 0 || count <= 0 ? 0 : (count + per - 1) / per;
    }

    /** All sheets nearest first: cur, cur+1, cur-1, cur+2, ... (the one after the position first: skipping forward is the common case). */
    static int[] sheetOrder(int cur, int sheets) {
        int[] out = new int[Math.max(0, sheets)];
        if (sheets <= 0) return out;
        cur = Math.max(0, Math.min(sheets - 1, cur));
        int n = 0;
        out[n++] = cur;
        for (int d = 1; n < sheets; d++) {
            if (cur + d < sheets) out[n++] = cur + d;
            if (cur - d >= 0) out[n++] = cur - d;
        }
        return out;
    }

    /** How many sheets either side of the position count as "near" (about `ms` of film each way, at least one sheet). */
    static int nearSheets(long ms, int intervalMs, int per) {
        long span = (long) Math.max(1, intervalMs) * Math.max(1, per);
        return (int) Math.max(1, (ms + span - 1) / span);
    }

    /** Thumbnail to show while sheet of `n` is not here yet: the closest picture inside a sheet that is (have[sheet]); -1 if none. */
    static int nearestThumb(int n, int per, int count, boolean[] have) {
        if (per <= 0 || count <= 0) return -1;
        int sn = n / per, best = -1;
        for (int s = 0; s < have.length; s++) {
            if (!have[s]) continue;
            int c = s < sn ? Math.min(count - 1, (s + 1) * per - 1) : s > sn ? s * per : n;
            if (c < 0 || c >= count) continue;
            if (best < 0 || Math.abs(c - n) < Math.abs(best - n)) best = c;
        }
        return best;
    }

    /** File name of a cached sheet; ids are reduced to [A-Za-z0-9_-] so nothing can leave the cache directory. */
    static String safe(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; s != null && i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_' ? c : '_');
        }
        return b.toString();
    }

    static String sheetFile(String sourceId, int width, int idx) { return safe(sourceId) + "_" + width + "_" + idx + ".jpg"; }

    /** Disk cap of the trickplay cache: 150 MB, but only 30 MB when the device is short on space (< 300 MB free). */
    static long trickCap(long usableBytes) { return usableBytes < (300L << 20) ? 30L << 20 : 150L << 20; }

    /** Power of two that brings a picture of this width down to 320..639 px. */
    static int shrink(int width) { int k = 1; while (width / (k * 2) >= 320) k *= 2; return k; }

    /** Power of two by which a picture from a foreign server (station logo, podcast cover) is decoded smaller; its short side stays at least `min` px. */
    static int sample(int w, int h, int min) { int k = 1; while (min > 0 && Math.min(w, h) / (k * 2) >= min) k *= 2; return k; }

    /** Memory-cache decision: bytes of sheets to keep (24 MB). */
    static final long MEM_SHEETS = 24L << 20;

    /** How strongly a hero shade is darkened (0 = as designed, 1 = strongest) for the brightness samples (0..255) under the text: a bright picture, or a bright patch in a dark one (a face). */
    static float shade(int[] lum) {
        int[] v = lum.clone();
        java.util.Arrays.sort(v);
        float all = 0, top = 0;
        int q = v.length / 4;
        for (int i = 0; i < v.length; i++) { all += v[i]; if (i >= v.length - q) top += v[i]; }
        return Math.max(0f, Math.min(1f, Math.max((all / v.length / 255f - .18f) / .30f, (top / q / 255f - .35f) / .30f)));
    }

    public static void main(String[] a) {
        assert sample(3000, 3000, 540) == 4 && sample(1400, 1400, 540) == 2 && sample(3000, 3000, 1440) == 2 && sample(1400, 1400, 1440) == 1 && sample(3000, 600, 540) == 1 && sample(-1, -1, 540) == 1 && sample(48, 48, 0) == 1;
        assert evict(new long[] {10, 10}, new long[] {1, 2}, 100).length == 0;
        int[] e = evict(new long[] {40, 40, 40}, new long[] {30, 10, 20}, 80); // oldest (index 1) goes first, one is enough
        assert e.length == 1 && e[0] == 1;
        e = evict(new long[] {40, 40, 40}, new long[] {30, 10, 20}, 30);
        assert e.length == 3 && e[0] == 1 && e[1] == 2 && e[2] == 0;
        assert evict(new long[0], new long[0], 0).length == 0;
        assert sheets(250, 10, 10) == 3 && sheets(100, 10, 10) == 1 && sheets(101, 10, 10) == 2 && sheets(0, 10, 10) == 0 && sheets(5, 0, 10) == 0;
        assert java.util.Arrays.equals(sheetOrder(2, 6), new int[] {2, 3, 1, 4, 0, 5});
        assert java.util.Arrays.equals(sheetOrder(9, 3), new int[] {2, 1, 0}) && sheetOrder(0, 0).length == 0;
        assert nearSheets(600_000, 10_000, 100) == 1 && nearSheets(1_800_000, 10_000, 100) == 2 && nearSheets(1, 0, 0) == 1;
        assert nearestThumb(250, 100, 450, new boolean[] {true, false, false, false, false}) == 99;
        assert nearestThumb(250, 100, 450, new boolean[] {true, false, false, false, true}) == 400; // 150 away vs 151
        assert nearestThumb(250, 100, 450, new boolean[] {false, false, true, false, false}) == 250 && nearestThumb(5, 100, 450, new boolean[5]) == -1;
        assert nearestThumb(449, 100, 450, new boolean[] {false, true, false, false, false}) == 199 && nearestThumb(1, 0, 5, new boolean[1]) == -1;
        assert safe("a/../b c").equals("a____b_c") && sheetFile("ab1", 320, 3).equals("ab1_320_3.jpg");
        assert shrink(1280) == 4 && shrink(640) == 2 && shrink(320) == 1 && shrink(480) == 1 && shrink(160) == 1;
        assert trickCap(1L << 30) == 150L << 20 && trickCap(10L << 20) == 30L << 20;
        assert shade(new int[] {20, 30, 30, 40, 20, 30, 30, 60}) == 0f && shade(new int[] {200, 210, 220, 230}) == 1f;
        assert shade(new int[] {10, 10, 10, 10, 10, 10, 200, 200}) == 1f; // dark picture, a face under the text
        System.out.println("ImgLogic OK");
    }
}
