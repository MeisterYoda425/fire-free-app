package de.firefree.player;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.View;

/** What HomePage needs of this app. The launcher has its own. */
final class HomeUi {
    private HomeUi() {}

    static int u(float v) { return Ui.dp(v); }
    static float unit() { return Ui.dp(1000) / 1000f; }
    static HomeDraw draw() { return new HomeDraw(unit(), Typeface.create("sans-serif", Typeface.NORMAL), Typeface.create("sans-serif-medium", Typeface.NORMAL), Typeface.create("sans-serif", Typeface.BOLD)); }
    static Drawable box(int color, float radius) { return Ui.box(color, radius, 0, 0); }
    static void glideY(View v, int to) { Glide.y(v, to); }
    static int endY(View v) { return Glide.endY(v); }
    /** The page opens or closes: the trailer under it is silent meanwhile. */
    static void cover(boolean on) { TrailerBg.hush(on); }
    static boolean metered(Activity a) { return !Line.free(a); }
    static Drawable fade() { return Glass.fade(true); }

    static View back(Activity a, Runnable go) {
        View v = PhoneRows.roundButton(a, IconView.BACK, 0);
        v.setContentDescription("Zurück");
        PhoneRows.tap(v, go, null);
        return v;
    }

    private static final java.util.Set<View> doors = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()); // main thread

    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());

    private static void doors() { for (View d : doors) d.setVisibility(HomeNet.on ? View.VISIBLE : View.GONE); }

    /** The house at the top of a phone page: only there while something of the house is released for this user. */
    static View door(PhoneActivity a) {
        View v = PhoneRows.roundButton(a, IconView.HOUSE, 0);
        v.setContentDescription("Zuhause");
        PhoneRows.tap(v, () -> HomePage.open(a, a.jf, true), null);
        doors.add(v);
        v.setVisibility(HomeNet.on ? View.VISIBLE : View.GONE);
        HomeNet.seen = () -> MAIN.post(HomeUi::doors);
        Runnable look = () -> { doors(); HomeNet.check(a.jf, () -> {}); };
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            private final android.view.ViewTreeObserver.OnWindowFocusChangeListener back = on -> { if (on) look.run(); };
            @Override public void onViewAttachedToWindow(View x) { look.run(); x.getViewTreeObserver().addOnWindowFocusChangeListener(back); }
            @Override public void onViewDetachedFromWindow(View x) { x.getViewTreeObserver().removeOnWindowFocusChangeListener(back); }
        });
        return v;
    }

    /** false = over a film: that goes on, so only single pictures. */
    static boolean live(Activity a, String camera) {
        if (a instanceof PlayerActivity) return false;
        a.startActivity(new Intent(a, LiveActivity.class).putExtra(LiveActivity.CAMERA, camera));
        return true;
    }
}
