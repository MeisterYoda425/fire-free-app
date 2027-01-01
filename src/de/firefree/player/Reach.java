package de.firefree.player;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.AbsListView;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/** Phone: a small control answers to a finger on at least 44 x 44 dp without looking any bigger. One TouchDelegate
 *  per ancestor serves all its small controls; their places are read at touch time, so relayout and scrolling are fine. */
final class Reach extends TouchDelegate {
    private final ViewGroup host;
    private final List<View> views = new ArrayList<>();
    private final Rect r = new Rect();
    private View target;

    private Reach(ViewGroup host) {
        super(new Rect(), host);
        this.host = host;
    }

    private static final View.OnLayoutChangeListener LAID = (x, a, b, c, d, e, f, g, h) -> add(x);

    static void of(View v) {
        v.addOnLayoutChangeListener(LAID); // one instance: Android keeps it once, however often a row is bound
    }

    private static void add(View v) {
        int min = Ui.dp(44), w = v.getWidth(), h = v.getHeight();
        if (w <= 0 || h <= 0 || (w >= min && h >= min)) return;
        // the first ancestor the bigger area fits into; scrolling views never ask a TouchDelegate, so they are passed over
        for (ViewParent p = v.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ViewGroup g = (ViewGroup) p;
            if (g instanceof ScrollView || g instanceof HorizontalScrollView || g instanceof AbsListView) continue;
            if (g.getWidth() < Math.max(w, min) || g.getHeight() < Math.max(h, min)) continue;
            TouchDelegate old = g.getTouchDelegate();
            if (old != null && !(old instanceof Reach)) return;
            Reach reach = old == null ? new Reach(g) : (Reach) old;
            if (old == null) g.setTouchDelegate(reach);
            if (!reach.views.contains(v)) reach.views.add(v);
            return;
        }
    }

    /** The view's area in the host, grown to 44 dp; false when it is gone from the host. */
    private boolean area(View v) {
        for (ViewParent p = v.getParent(); p != host; p = p.getParent()) if (p == null) return false;
        r.set(0, 0, v.getWidth(), v.getHeight());
        host.offsetDescendantRectToMyCoords(v, r);
        int min = Ui.dp(44);
        r.inset(-Math.max(0, min - r.width() + 1) / 2, -Math.max(0, min - r.height() + 1) / 2);
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int x = (int) e.getX(), y = (int) e.getY();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            target = null;
            long best = Long.MAX_VALUE;
            for (int i = views.size() - 1; i >= 0; i--) {
                View v = views.get(i);
                if (!v.isAttachedToWindow()) { views.remove(i); continue; }
                if (!v.isShown() || !area(v) || !r.contains(x, y)) continue;
                long dx = x - r.centerX(), dy = y - r.centerY(), d = dx * dx + dy * dy; // two neighbours: the nearer one
                if (d < best) { best = d; target = v; }
            }
        }
        if (target == null || !area(target)) return false;
        MotionEvent c = MotionEvent.obtain(e);
        // inside the area = the middle of the control, outside = far away, so sliding off still cancels
        if (r.contains(x, y)) c.setLocation(target.getWidth() / 2f, target.getHeight() / 2f);
        else c.setLocation(-10_000, -10_000);
        boolean used = target.dispatchTouchEvent(c);
        c.recycle();
        return used;
    }
}
