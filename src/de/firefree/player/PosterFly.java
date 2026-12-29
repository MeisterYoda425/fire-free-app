package de.firefree.player;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.Rect;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

/**
 * Phone: the way to a film's page and back. The page fades over the old one; a tapped poster travels to its place on the page.
 * Timed by hand, not by an Animator: with the system's animations switched off the pages still fade, only the poster stays.
 */
final class PosterFly {
    private static final int THERE = 320, BACK = 240, SHADOW = 12;
    private static final PathInterpolator EASE = new PathInterpolator(.2f, .8f, .2f, 1f);

    private final FrameLayout root;
    private FrameLayout layer; // over everything, takes the taps meanwhile; null = nothing moves
    private RoundImage fly;
    private View page;
    private RoundImage card, place;
    private Runnable done;
    private boolean there;
    private long start;
    private ViewTreeObserver.OnPreDrawListener first;
    private final Runnable tick = this::step;
    private final int[] p = new int[2], r = new int[2];
    private final float[] a = new float[4], b = new float[4];

    PosterFly(FrameLayout root) { this.root = root; }

    /** The poster of that title in the card just tapped, when its picture is there and in sight; else null. */
    static RoundImage tapped(String id) {
        if (PhoneLogin.tapped == null || id == null || still(PhoneLogin.tapped.getContext())) return null;
        java.util.List<RoundImage> l = new java.util.ArrayList<>();
        Windowing.collect(PhoneLogin.tapped, l);
        for (RoundImage v : l) {
            Jf.Item f = v.film;
            if (f != null && id.equals(f.id) && f.primaryTag != null && ("Movie".equals(f.type) || "Series".equals(f.type)) && !v.released && v.cur != null && inSight(v)) return v;
        }
        return null;
    }

    private static boolean still(Context c) { return Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0; }

    private static boolean inSight(View v) {
        Rect s = new Rect();
        return v.isAttachedToWindow() && v.isShown() && v.getAlpha() > .9f && v.getGlobalVisibleRect(s) && s.width() * 2 >= v.getWidth() && s.height() * 2 >= v.getHeight();
    }

    /** A soft shadow around a rounded picture. */
    static void shadow(RoundImage v) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), v.radius); }
        });
        v.setElevation(Ui.dp(SHADOW));
    }

    /** `page` is the film's page, already on top of the other one. `card` / `place` null: only the fade. `done` runs exactly once. */
    void go(boolean there, View page, RoundImage card, RoundImage place, Runnable done) {
        finish();
        this.there = there;
        this.page = page;
        this.card = card;
        this.place = place;
        this.done = done;
        page.animate().cancel(); // the usual fade of a new page
        page.setAlpha(there ? 0f : 1f);
        layer = new FrameLayout(root.getContext());
        layer.setClickable(true);
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(layer, new FrameLayout.LayoutParams(-1, -1));
        first = () -> { // both pages are laid out now, nothing of it is drawn yet
            unhook();
            begin();
            return true;
        };
        root.getViewTreeObserver().addOnPreDrawListener(first);
    }

    private void unhook() {
        if (first != null) root.getViewTreeObserver().removeOnPreDrawListener(first);
        first = null;
    }

    private void begin() {
        if (card == null || place == null || place.cur == null || !there && place.released || !there && (still(root.getContext()) || !inSight(card) || !inSight(place))) card = place = null;
        if (card != null) {
            if (card.released) card.set(place.cur, false); // else its preview would show for a moment at the end
            int w = place.getWidth(), h = place.getHeight();
            fly = new RoundImage(root.getContext(), place.radius);
            fly.set(place.cur, false);
            shadow(fly);
            fly.setPivotX(0);
            fly.setPivotY(0);
            layer.addView(fly, new FrameLayout.LayoutParams(w, h));
            // added right before drawing: its size has to be there now, not after the next layout
            fly.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            fly.layout(0, 0, w, h);
            ((View) card.getParent()).setVisibility(View.INVISIBLE); // with its labels
            place.setVisibility(View.INVISIBLE);
        }
        start = SystemClock.uptimeMillis();
        step();
    }

    private void step() {
        if (layer == null) return;
        float t = Math.min(1f, (SystemClock.uptimeMillis() - start) / (float) (there ? THERE : BACK));
        if (t >= 1f) { finish(); return; }
        if (card != null && (!card.isAttachedToWindow() || !place.isAttachedToWindow())) land(); // the list was built anew meanwhile: only the fade goes on
        float e = EASE.getInterpolation(t), k = there ? e : 1f - e; // 0 = in the list, 1 = on the page
        page.setAlpha(k);
        if (card != null) {
            at(card, a);
            at(place, b);
            float sx = (a[2] + (b[2] - a[2]) * k) / Math.max(1, fly.getWidth());
            fly.setTranslationX(a[0] + (b[0] - a[0]) * k);
            fly.setTranslationY(a[1] + (b[1] - a[1]) * k);
            fly.setScaleX(sx);
            fly.setScaleY((a[3] + (b[3] - a[3]) * k) / Math.max(1, fly.getHeight()));
            fly.setRadius((card.radius + (place.radius - card.radius) * k) / Math.max(.01f, sx));
            fly.setElevation(Ui.dp(SHADOW) * k);
        }
        layer.postOnAnimation(tick);
    }

    /** x, y, width, height on the screen, with the dip of a pressed card. */
    private void at(View v, float[] o) {
        root.getLocationInWindow(r);
        v.getLocationInWindow(p);
        float sx = v.getScaleX(), sy = v.getScaleY();
        for (android.view.ViewParent q = v.getParent(); q instanceof View && q != root; q = q.getParent()) { sx *= ((View) q).getScaleX(); sy *= ((View) q).getScaleY(); }
        o[0] = p[0] - r[0];
        o[1] = p[1] - r[1];
        o[2] = v.getWidth() * sx;
        o[3] = v.getHeight() * sy;
    }

    /** The travelling picture goes, card and page show theirs again. */
    private void land() {
        if (fly == null) return;
        if (card.getParent() != null) ((View) card.getParent()).setVisibility(View.VISIBLE);
        place.setVisibility(View.VISIBLE);
        layer.removeView(fly);
        fly = null;
        card = place = null;
    }

    /** Everything at its end at once: before another page comes or goes. */
    void finish() {
        if (layer == null) return;
        unhook();
        layer.removeCallbacks(tick);
        land();
        if (there) page.setAlpha(1f);
        Runnable d = done;
        FrameLayout l = layer;
        layer = null; page = null; card = place = null; done = null;
        d.run();
        root.removeView(l);
    }
}
