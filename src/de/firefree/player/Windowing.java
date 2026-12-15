package de.firefree.player;

import android.view.View;
import java.util.List;

/** Picture window for pages whose cards are not in one known structure: only pictures near the screen are loaded. */
final class Windowing {
    private Windowing() {}

    /** All RoundImages in a view tree. */
    static void collect(View v, List<RoundImage> out) {
        if (v instanceof RoundImage) out.add((RoundImage) v);
        else if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    /** Drops every picture in the tree (trim FULL); Windowing.run brings the near ones back. */
    static void releaseAll(View v) {
        List<RoundImage> l = new java.util.ArrayList<>();
        collect(v, l);
        for (RoundImage p : l) p.release();
    }

    /** Window over every picture in the tree. */
    static void runTree(View tree, View screenArea) {
        List<RoundImage> l = new java.util.ArrayList<>();
        collect(tree, l);
        run(l, screenArea);
    }

    static void run(List<RoundImage> pics, View screenArea) {
        if (Img.hidden || !screenArea.isShown()) return; // a covered or hidden screen must not queue pictures
        int h = screenArea.getHeight(), w = screenArea.getWidth();
        if (h == 0) return;
        int[] loc = new int[2];
        for (RoundImage p : pics) {
            if (!p.isAttachedToWindow()) continue;
            p.getLocationOnScreen(loc);
            int x = loc[0], y = loc[1], pw = p.getWidth(), ph = p.getHeight();
            if (y < 2 * h && y + ph > -h && x < w * 1.5f && x + pw > -w / 2) Img.reload(p);
            else if (y > 3 * h || y + ph < -2 * h || x > w * 2.5f || x + pw < -w * 1.5f) p.release();
        }
    }
}
