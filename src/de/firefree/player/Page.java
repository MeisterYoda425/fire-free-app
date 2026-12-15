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

    @Override
    protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) { return 0; }

    private android.animation.ValueAnimator glide;
    private int glideTarget = -1;

    /** One calm scroll to y (220 ms, decelerating); a new target restarts from where the page is now. */
    void glideTo(int y) {
        int max = Math.max(0, content.getHeight() - getHeight());
        y = Math.max(0, Math.min(y, max));
        if (y == glideTarget && glide != null && glide.isRunning()) return;
        if (glide != null) glide.cancel();
        int from = getScrollY();
        glideTarget = y;
        if (from == y) return;
        final int to = y;
        glide = android.animation.ValueAnimator.ofInt(from, to).setDuration(220);
        glide.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
        glide.addUpdateListener(an -> scrollTo(0, (int) an.getAnimatedValue()));
        glide.start();
    }

    /** Glides so that the top of `section` (a direct child of `content`) is `anchorPx` below the screen top. */
    void scrollToSection(View section, int anchorPx) { glideTo(section.getTop() - anchorPx); }
}
