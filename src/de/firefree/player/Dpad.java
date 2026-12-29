package de.firefree.player;

import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.List;

/**
 * D-pad navigation of the music screens: a page is a vertical list of Blocks (header line, hero buttons, rows, a lazy grid, the
 * mini player). Arrow keys move inside a block; UP/DOWN that a block does not consume go to the neighbour block.
 * Android's own focus search is never used (it picks neighbours by geometry and scrolls by itself).
 */
final class Dpad {
    private Dpad() {}

    static final int UP = KeyEvent.KEYCODE_DPAD_UP, DOWN = KeyEvent.KEYCODE_DPAD_DOWN, LEFT = KeyEvent.KEYCODE_DPAD_LEFT, RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT;

    static boolean isArrow(int k) { return k == UP || k == DOWN || k == LEFT || k == RIGHT; }

    abstract static class Block {
        /** Called when this block gets focus by a vertical move (scroll the page, etc.). */
        Runnable onEnter;
        abstract boolean owns(View v);
        /** An arrow key while a view of this block has focus: true = handled here (also when nothing moved). */
        abstract boolean key(int dir, View f);
        /** Focuses a view; col = column to keep (grids). false when the block is empty/hidden. */
        abstract boolean enter(boolean fromTop, int col);
        int col(View f) { return 0; }
        boolean usable() { return true; }
    }

    /** One horizontal line of views (nav bar, tab pills, hero buttons, mini player). LEFT/RIGHT move, UP/DOWN leave. */
    static final class Line extends Block {
        final List<View> v = new ArrayList<>();
        int last;
        Line add(View x) { v.add(x); return this; }
        @Override boolean owns(View x) { return v.contains(x); }
        @Override boolean usable() { for (View x : v) if (x.isShown()) return true; return false; }
        @Override boolean key(int dir, View f) {
            int i = v.indexOf(f);
            if (dir == LEFT || dir == RIGHT) {
                for (int n = i + (dir == LEFT ? -1 : 1); n >= 0 && n < v.size(); n += dir == LEFT ? -1 : 1)
                    if (v.get(n).isShown()) { last = n; v.get(n).requestFocus(); return true; }
                return true;
            }
            last = i;
            return false;
        }
        @Override boolean enter(boolean fromTop, int col) {
            int n = Math.max(0, Math.min(last, v.size() - 1));
            for (int k = 0; k < v.size(); k++) {
                View x = v.get((n + k) % v.size());
                if (x.isShown()) { last = v.indexOf(x); x.requestFocus(); if (onEnter != null) onEnter.run(); return true; }
            }
            return false;
        }
    }

    /** Vertical stack of horizontal rows inside the Page; each row scrolls under its focused card. */
    static final class Rows extends Block {
        static final class R {
            View section;
            FocusRow scroller;
            final List<View> wraps = new ArrayList<>(), foc = new ArrayList<>();
            final List<RoundImage> pics = new ArrayList<>();
            int last;
        }
        final List<R> rows = new ArrayList<>();
        final Page page;
        final int anchor, margin;
        Runnable moved; // a row scrolled (picture window)

        Rows(Page page, int anchorPx, int marginPx) { this.page = page; anchor = anchorPx; margin = marginPx; }

        private R rowOf(View f) { for (R r : rows) if (r.foc.contains(f)) return r; return null; }
        @Override boolean owns(View v) { return rowOf(v) != null; }
        @Override boolean usable() { return !rows.isEmpty(); }

        @Override boolean key(int dir, View f) {
            R r = rowOf(f);
            if (r == null) return false;
            int i = r.foc.indexOf(f);
            if (dir == LEFT || dir == RIGHT) {
                int n = i + (dir == LEFT ? -1 : 1);
                if (n >= 0 && n < r.foc.size()) focusAt(r, n, false);
                return true;
            }
            r.last = i;
            int k = rows.indexOf(r) + (dir == UP ? -1 : 1);
            while (k >= 0 && k < rows.size() && rows.get(k).foc.isEmpty()) k += dir == UP ? -1 : 1; // rows still loading are skipped (TV-8)
            if (k < 0 || k >= rows.size()) return false;
            R t = rows.get(k);
            focusAt(t, Math.min(t.last, t.foc.size() - 1), true);
            return true;
        }

        void focusAt(R r, int idx, boolean vertical) {
            if (r.foc.isEmpty()) return;
            idx = Math.max(0, Math.min(idx, r.foc.size() - 1));
            r.foc.get(idx).requestFocus();
            r.last = idx;
            if (vertical) page.scrollToSection(r.section, anchor);
            r.scroller.scrollToCard(r.wraps.get(idx), margin);
        }

        @Override boolean enter(boolean fromTop, int col) {
            if (rows.isEmpty()) return false;
            R r = rows.get(fromTop ? 0 : rows.size() - 1);
            focusAt(r, Math.min(r.last, r.foc.size() - 1), true);
            return true;
        }
    }

    /** Builds one cell of a lazy list: the wrapper that goes into the row and the view that takes focus. */
    interface Maker { Cell make(int index); }

    static final class Cell {
        final View wrap, foc;
        Cell(View wrap, View foc) { this.wrap = wrap; this.foc = foc; }
    }

    /**
     * Grid or list of many items inside the Page. Rows are fixed-height containers; the cells of a row are only built while the
     * row is near the screen (so a library of thousands of albums costs a few dozen views).
     */
    static final class Lazy extends Block {
        final Page page;
        final LinearLayout host;
        final int count, per, rowH, gapPx, padLeft;
        final Maker maker;
        final LinearLayout[] rows;
        final Cell[] cells;
        final int topMargin, bottomPad;
        int last;
        Runnable onRight; // RIGHT at the end of a row (the A-Z bar)
        Runnable onFocus; // focus moved to another cell (A-Z highlight)

        Lazy(Context c, Page page, int count, int per, int rowHpx, int gapPx, int padLeftPx, int topMarginPx, int bottomPadPx, Maker maker) {
            this.page = page; this.count = count; this.per = per; this.rowH = rowHpx; this.gapPx = gapPx; this.padLeft = padLeftPx;
            this.maker = maker; this.topMargin = topMarginPx; this.bottomPad = bottomPadPx;
            host = new LinearLayout(c);
            host.setOrientation(LinearLayout.VERTICAL);
            host.setClipChildren(false);
            host.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> window());
            int n = (count + per - 1) / per;
            rows = new LinearLayout[n];
            cells = new Cell[count];
            for (int r = 0; r < n; r++) {
                LinearLayout row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                row.setPadding(padLeftPx, 0, 0, 0);
                host.addView(row, new LinearLayout.LayoutParams(-1, rowHpx));
                rows[r] = row;
            }
        }

        int rowCount() { return rows.length; }
        private int top(int r) { return host.getTop() + rows[r].getTop(); }

        private void bind(int r) {
            LinearLayout row = rows[r];
            if (row.getChildCount() > 0) return;
            for (int i = r * per; i < Math.min(count, (r + 1) * per); i++) {
                Cell c = maker.make(i);
                cells[i] = c;
                final int idx = i;
                c.foc.setOnFocusChangeListener(chain(c.foc.getOnFocusChangeListener(), (v, has) -> { if (has) { last = idx; if (onFocus != null) onFocus.run(); } }));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                if (i % per > 0) lp.leftMargin = gapPx;
                row.addView(c.wrap, lp);
            }
        }

        private static View.OnFocusChangeListener chain(View.OnFocusChangeListener a, View.OnFocusChangeListener b) {
            return (v, has) -> { if (a != null) a.onFocusChange(v, has); b.onFocusChange(v, has); };
        }

        private void unbind(int r) {
            LinearLayout row = rows[r];
            if (row.getChildCount() == 0) return;
            row.removeAllViews();
            for (int i = r * per; i < Math.min(count, (r + 1) * per); i++) cells[i] = null;
        }

        /** Builds rows near the screen, drops those far away. */
        void window() {
            int h = page.getHeight(), y = page.getScrollY();
            if (h == 0) return;
            for (int r = 0; r < rows.length; r++) {
                int t = top(r) - y, b = t + rowH;
                if (b > -h && t < 2 * h) bind(r);
                else if (b < -2 * h || t > 3 * h) { if (!hasFocusIn(r)) unbind(r); }
            }
        }

        /** The data of row `from` and its neighbour `to` changed places: draws both again and keeps the focus on the moved one. */
        void moved(int from, int to) {
            unbind(to); bind(to);
            cells[to].foc.requestFocus();
            if (from != to) { unbind(from); bind(from); }
        }

        private boolean hasFocusIn(int r) {
            View f = rows[r].findFocus();
            return f != null;
        }

        @Override boolean owns(View v) {
            for (int i = 0; i < cells.length; i++) if (cells[i] != null && cells[i].foc == v) return true;
            return false;
        }

        private int indexOf(View f) {
            for (int i = 0; i < cells.length; i++) if (cells[i] != null && cells[i].foc == f) return i;
            return -1;
        }

        @Override int col(View f) { int i = indexOf(f); return i < 0 ? 0 : i % per; }
        @Override boolean usable() { return count > 0; }

        /** Focuses item `i` (builds its row first) and scrolls it into view. */
        void focusIndex(int i) {
            if (count == 0) return;
            i = Math.max(0, Math.min(i, count - 1));
            int r = i / per;
            bind(r);
            last = i;
            Cell c = cells[i];
            if (c != null) c.foc.requestFocus();
            reveal(r);
        }

        /** Scrolls so that the row of item `i` sits at the top (the A-Z bar scrubbing), without moving focus. */
        void scrollToIndex(int i) {
            int r = Math.max(0, Math.min(i, count - 1)) / per;
            glide(top(r) - topMargin);
        }

        private void reveal(int r) {
            int y = Glide.endY(page), h = page.getHeight(), t = top(r), b = t + rowH;
            int to = y;
            if (t - y < topMargin) to = Math.max(0, t - topMargin);
            else if (b - y > h - bottomPad) to = b - (h - bottomPad);
            if (to != y) glide(to);
        }

        private void glide(int y) {
            Glide.y(page, Math.max(0, Math.min(y, page.getChildAt(0).getHeight() + page.getPaddingTop() + page.getPaddingBottom() - page.getHeight())));
        }

        @Override boolean key(int dir, View f) {
            int i = indexOf(f);
            if (i < 0) return false;
            int r = i / per, c = i % per;
            if (dir == LEFT) { if (c > 0) focusIndex(i - 1); return true; }
            if (dir == RIGHT) {
                if (c + 1 < per && i + 1 < count) focusIndex(i + 1); else if (onRight != null) onRight.run();
                return true;
            }
            int nr = r + (dir == UP ? -1 : 1);
            if (nr < 0 || nr >= rows.length) return false;
            focusIndex(Math.min(count - 1, nr * per + Math.min(c, per - 1)));
            return true;
        }

        @Override boolean enter(boolean fromTop, int col) {
            if (count == 0) return false;
            int r = fromTop ? Math.min(page.getScrollY() > 0 ? Math.max(0, firstVisibleRow()) : 0, rows.length - 1) : rows.length - 1;
            focusIndex(Math.min(count - 1, r * per + Math.min(col, per - 1)));
            if (onEnter != null) onEnter.run();
            return true;
        }

        private int firstVisibleRow() {
            int y = page.getScrollY();
            for (int r = 0; r < rows.length; r++) if (top(r) + rowH > y + topMargin / 2) return r;
            return 0;
        }
    }

    /** Page level: which block has focus, and the move between blocks. Returns true when the key was consumed. */
    static boolean dispatch(List<Block> blocks, int dir, View f) {
        int bi = -1;
        for (int i = 0; i < blocks.size(); i++) if (blocks.get(i).owns(f)) { bi = i; break; }
        if (bi < 0) return false;
        Block b = blocks.get(bi);
        if (b.key(dir, f)) return true;
        if (dir != UP && dir != DOWN) return true;
        int step = dir == UP ? -1 : 1, col = b.col(f);
        for (int k = bi + step; k >= 0 && k < blocks.size(); k += step) {
            Block t = blocks.get(k);
            if (t.usable() && t.enter(dir == DOWN, col)) return true;
        }
        return true; // nothing further: the key is consumed (focus never leaves through Android's search)
    }
}
