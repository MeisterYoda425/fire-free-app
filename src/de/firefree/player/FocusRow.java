package de.firefree.player;

import android.content.Context;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

/**
 * Horizontal row: the focused card stays at the left margin and the row glides underneath, so a scaled card is never cut
 * off at the screen edge. Scrolling is done by us (HomeView), never by Android's focus handling.
 */
final class FocusRow extends HorizontalScrollView {
    final Near items;
    Runnable onMove; // picture window: called while the row scrolls

    FocusRow(Context c, int padLeftPx, int padRightPx) {
        super(c);
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setClipChildren(false);
        setClipToPadding(false);
        setFillViewport(false);
        items = new Near(c, LinearLayout.HORIZONTAL);
        items.setPadding(padLeftPx, Ui.dp(Dim.U14), padRightPx, Ui.dp(Dim.U24)); // >= 8 dp on every side: scale 1.06 + ring never clip // room for the scaled card + ring above/below
        addView(items, new LayoutParams(-2, -2));
    }

    @Override
    protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) { return 0; }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) { super.onLayout(changed, l, t, r, b); near(); }

    private void near() { int w = getWidth(); if (w > 0) items.window(getScrollX() - w / 4, getScrollX() + w + w / 4); }

    /** Glides so `card` (a direct child of `items`) sits at the left margin. */
    void scrollToCard(View card, int marginPx) {
        Glide.x(this, Math.max(0, Math.min(card.getLeft() - marginPx, items.getWidth() - getWidth())));
    }

    @Override
    protected void onScrollChanged(int l, int t, int ol, int ot) {
        super.onScrollChanged(l, t, ol, ot);
        near();
        if (onMove != null) onMove.run();
    }
}
