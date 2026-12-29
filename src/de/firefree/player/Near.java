package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import android.widget.LinearLayout;

/**
 * Cards of a row, or the rows of a page. Nothing clips here (focused cards stick out), so Android would record every card of every row
 * whenever a page comes on screen; this one only draws the children near the visible part.
 */
final class Near extends LinearLayout {
    private int from = Integer.MIN_VALUE, to = Integer.MAX_VALUE;

    Near(Context c, int orientation) {
        super(c);
        setOrientation(orientation);
        setClipChildren(false);
    }

    /** Visible part along the orientation, margin included; draws again only when another child comes in or goes out. */
    void window(int a, int b) {
        boolean other = false;
        for (int i = 0; i < getChildCount() && !other; i++) { View v = getChildAt(i); other = in(v, from, to) != in(v, a, b); }
        from = a;
        to = b;
        if (other) invalidate();
    }

    private boolean in(View v, int a, int b) {
        return getOrientation() == VERTICAL ? v.getBottom() >= a && v.getTop() <= b : v.getRight() >= a && v.getLeft() <= b;
    }

    @Override protected boolean drawChild(Canvas c, View v, long time) { return in(v, from, to) && super.drawChild(c, v, time); }
    @Override public boolean hasOverlappingRendering() { return false; } // fades without an extra buffer of the whole page
}
