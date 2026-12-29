package de.firefree.player;

/** Plain arithmetic for press timing and edge-safe placement (no Android; self-test: java -ea -cp ... de.firefree.player.Geom). */
final class Geom {
    private Geom() {}

    /** Milliseconds of a press dip (`ms` long, started at `downAt`) still to go at `now`; 0 = done or never started; never above `max`. */
    static long pressLeft(long downAt, long now, int ms, int max) {
        return downAt <= 0 ? 0 : Math.max(0, Math.min(max, ms - (now - downAt)));
    }

    /**
     * Where the card's info panel goes: right of the enlarged card, else left of it, never past `margin` from either screen
     * edge. `sl` = screen x of the enlarged card's left edge, `cw` its width. Returns {1 = left | 0 = right, width of the
     * panel}; the width shrinks to the room that is there when neither side has the full `info`.
     */
    static int[] unfoldSide(float sl, float cw, int info, float screenW, float margin) {
        float right = screenW - margin - (sl + cw), left = sl - margin;
        if (info <= right) return new int[] {0, info};
        if (info <= left) return new int[] {1, info};
        boolean l = left > right;
        return new int[] {l ? 1 : 0, Math.max(0, (int) Math.floor(l ? left : right))};
    }

    /** {left, top, right, bottom} of what can be seen of a picture with alpha (a logo with an empty border); all of it when nothing can. */
    static int[] ink(int[] px, int w, int h) {
        int l = w, t = h, r = 0, b = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) if (px[y * w + x] >>> 24 > 24) { l = Math.min(l, x); r = Math.max(r, x + 1); t = Math.min(t, y); b = Math.max(b, y + 1); }
        return r == 0 ? new int[] {0, 0, w, h} : new int[] {l, t, r, b};
    }

    public static void main(String[] a) {
        int[] px = new int[12]; // 4 x 3
        assert java.util.Arrays.equals(ink(px, 4, 3), new int[] {0, 0, 4, 3});
        px[5] = 0xFF000000; px[6] = 0x80FFFFFF; px[11] = 0x10FFFFFF; // the last one is only a breath
        assert java.util.Arrays.equals(ink(px, 4, 3), new int[] {1, 1, 3, 2});
        assert pressLeft(0, 500, 110, 140) == 0;
        assert pressLeft(1000, 1030, 110, 140) == 80;
        assert pressLeft(1000, 1200, 110, 140) == 0;
        assert pressLeft(1000, 1000, 110, 140) == 110;
        assert pressLeft(1000, 1000, 110, 100) == 100; // never above max
        // 1920 x 1080 px = 960 x 540 dp: all in dp, margin 48
        float W = 960, m = 48;
        // app tile 128 dp wide at the left slot (56): the panel (154) fits on the right
        int[] s = unfoldSide(56 - 6.4f, 128 * 1.1f, 154, W, m);
        assert s[0] == 0 && s[1] == 154;
        // last app tile, right end of the row: 960 - 72 - 128 = 760 -> panel left of it
        s = unfoldSide(760 - 6.4f, 128 * 1.1f, 154, W, m);
        assert s[0] == 1 && s[1] == 154 && 753.6f - s[1] >= m;
        // old rule (viewport - 24 dp) let a panel end 20 dp from the edge: now 48 dp
        s = unfoldSide(600, 140.8f, 154, W, m); // right end 600 + 140.8 + 154 = 894.8 <= 912
        assert s[0] == 0;
        s = unfoldSide(640, 140.8f, 154, W, m); // 934.8 > 912 -> left
        assert s[0] == 1;
        // wide "now" bar (416 dp, panel 499 dp) at the left slot: neither side has room, the panel shrinks, never leaves the screen
        s = unfoldSide(56, 457.6f, 499, W, m);
        assert s[0] == 0 && 56 + 457.6f + s[1] <= W - m;
        // nothing fits at all
        s = unfoldSide(500, 400, 300, W, m);
        assert s[1] >= 0 && (s[0] == 1 ? 500 - s[1] >= m : 900 + s[1] <= W - m);
        System.out.println("Geom OK");
    }
}
