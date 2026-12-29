package de.firefree.player;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Vertical page (hero + rows). Android's own scroll-to-focus is switched off; HomeView scrolls to row anchors. */
final class Page extends ScrollView {
    final LinearLayout content;
    boolean viewport; // clips its content at its own visible edges (grid under a fixed title row, as `.lib-vp` in the preview)

    @Override
    protected void dispatchDraw(android.graphics.Canvas c) {
        if (!viewport) { super.dispatchDraw(c); return; }
        int s = c.save();
        c.clipRect(getScrollX(), getScrollY(), getScrollX() + getWidth(), getScrollY() + getHeight()); // clipChildren cannot do this: it clips each child to its own bounds
        super.dispatchDraw(c);
        c.restoreToCount(s);
    }

    Page(Context c) {
        super(c);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setClipChildren(false);
        setClipToPadding(false);
        setFillViewport(true);
        content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        addView(content, new LayoutParams(-1, -2));
    }

    Near[] parts; // rows of a long page (in a box inside `content`): those far from the screen are not drawn

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) { super.onLayout(changed, l, t, r, b); near(getScrollY()); }

    @Override
    protected void onScrollChanged(int l, int t, int ol, int ot) { super.onScrollChanged(l, t, ol, ot); near(t); }

    private void near(int y) {
        int h = getHeight();
        if (parts != null && h > 0) for (Near p : parts) {
            int top = y - ((View) p.getParent()).getTop();
            p.window(top - h / 4, top + h + h / 4);
        }
    }

    @Override
    protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) { return 0; }

    void glideTo(int y) { Glide.y(this, Math.max(0, Math.min(y, content.getHeight() - getHeight()))); }

    /** Glides so that the top of `section` (a direct child of `content`) is `anchorPx` below the screen top. */
    void scrollToSection(View section, int anchorPx) { glideTo(section.getTop() - anchorPx); }
}
