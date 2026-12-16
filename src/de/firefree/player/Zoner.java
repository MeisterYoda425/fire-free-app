package de.firefree.player;

import android.view.KeyEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * Our own D-pad navigation for a screen: the screen is a list of zones (header, hero buttons, one per row, a list of episodes,
 * a poster grid). Left/right move inside a zone, up/down inside a zone with several lines or on to the next zone. Android's
 * geometric focus search never runs, so focus cannot jump somewhere odd.
 */
final class Zoner {
    /** A group of focusable views. cols = views per line (lines wrap); a plain row has cols = size. */
    static final class Zone {
        final List<View> v = new ArrayList<>();
        int cols = Integer.MAX_VALUE, last;
        boolean skipDown; // moving down into this zone continues to the next one (a row's "Alle anzeigen": down goes to the cards)
        boolean first;   // entering from above/below always lands on the first view (hero buttons) instead of `last`
        Object tag;      // owner data (the row, the section)
        Zone(Object tag) { this.tag = tag; }
        Zone cols(int c) { cols = c; return this; }
        Zone first() { first = true; return this; }
        Zone skipDown() { skipDown = true; return this; }
    }

    interface Host {
        List<Zone> zones();
        /** Focus was put on view idx of zone z; scroll the screen/row as needed. vertical = the move changed lines/zones. */
        void reveal(Zone z, int idx, boolean vertical);
    }

    private final Host host;
    private Zone lastZone; // zone that last held focus: fallback when focus sits on a view of no zone (TV-6)
    Zoner(Host h) { host = h; }

    /** Zone that holds `f`, or null. */
    Zone zoneOf(View f, List<Zone> zs) {
        for (Zone z : zs) if (z.v.contains(f)) return z;
        return null;
    }

    void focus(Zone z, int idx, boolean vertical) {
        if (z.v.isEmpty()) return;
        idx = Math.max(0, Math.min(idx, z.v.size() - 1));
        z.last = idx; lastZone = z;
        z.v.get(idx).requestFocus();
        host.reveal(z, idx, vertical);
    }

    /** Focus the first view of the first non-empty zone at or after `from`. */
    void focusFirst(int from) {
        List<Zone> zs = host.zones();
        for (int i = Math.max(0, from); i < zs.size(); i++) if (!zs.get(i).v.isEmpty()) { focus(zs.get(i), zs.get(i).first ? 0 : zs.get(i).last, true); return; }
    }

    private static boolean shown(Zone z) {
        for (View v : z.v) if (v.getVisibility() == View.VISIBLE) return true;
        return false;
    }

    /** True = the key was a D-pad key and is consumed. */
    boolean handleKey(KeyEvent e, View f) {
        int k = e.getKeyCode();
        if (k != KeyEvent.KEYCODE_DPAD_UP && k != KeyEvent.KEYCODE_DPAD_DOWN && k != KeyEvent.KEYCODE_DPAD_LEFT && k != KeyEvent.KEYCODE_DPAD_RIGHT)
            return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        List<Zone> zs = new ArrayList<>();
        for (Zone z : host.zones()) if (shown(z)) zs.add(z); // hidden zones (hidden header) are skipped, TV-7
        if (zs.isEmpty()) return true;
        Zone z = f == null ? null : zoneOf(f, zs);
        if (z == null) { Zone b = zs.contains(lastZone) ? lastZone : zs.get(0); focus(b, b.first ? 0 : b.last, true); return true; }
        int idx = z.v.indexOf(f);
        if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int d = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1, n = idx + d;
            boolean sameLine = z.cols == Integer.MAX_VALUE || n / z.cols == idx / z.cols;
            if (n >= 0 && n < z.v.size() && sameLine) focus(z, n, false);
            return true;
        }
        int dir = k == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
        if (z.cols != Integer.MAX_VALUE) { // several lines: move inside first
            int n = idx + dir * z.cols;
            if (n >= 0 && n < z.v.size()) { focus(z, n, true); return true; }
            if (dir > 0 && idx / z.cols < (z.v.size() - 1) / z.cols) { focus(z, z.v.size() - 1, true); return true; } // short last line
        }
        int zi = zs.indexOf(z) + dir;
        if (zi < 0 || zi >= zs.size()) return true;
        if (dir > 0 && zs.get(zi).skipDown && zi + 1 < zs.size()) zi++;
        Zone t = zs.get(zi);
        int target = t.first ? 0 : Math.min(t.last, t.v.size() - 1);
        if (t.cols != Integer.MAX_VALUE && dir < 0) { // coming from below into a multi-line zone: its last line, same column
            int col = idx % Math.max(1, z.cols == Integer.MAX_VALUE ? 1 : z.cols);
            int lastLine = (t.v.size() - 1) / t.cols;
            target = Math.min(t.v.size() - 1, lastLine * t.cols + col % t.cols);
        } else if (t.cols != Integer.MAX_VALUE) target = Math.min(t.last, t.v.size() - 1);
        focus(t, target, true);
        return true;
    }
}
