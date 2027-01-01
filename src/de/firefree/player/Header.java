package de.firefree.player;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Top bar of every page (preview .nav): wordmark or round back button on the left, pill tabs in the middle, search and avatar
 * buttons on the right. A black shade under it fades in once the page is scrolled.
 */
final class Header extends FrameLayout {
    static final String[] TABS = {"Start", "Filme", "Serien", "Musik", "Bibliothek"};

    interface Cb {
        void tab(int i); void search(); void avatar(); void back();
        /** Focus rests on tab i (after a short pause): show that page now. Return true if handled (then the white pill follows the focus). */
        default boolean tabFocus(int i) { return false; }
    }

    final List<View> focusables = new ArrayList<>();
    final View avatar;
    private final List<TextView> tabs = new ArrayList<>();
    private final View brand;
    private int active;
    private int pendingWas = -1; // tab that was active before a focus-driven change that has not landed yet
    private boolean scrolled;
    private final Cb cb;
    private final View pillBg;
    private final LinearLayout pill;
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private android.animation.ValueAnimator slide;
    private float pillX = -1, pillW;

    Header(Activity a, boolean back, int active, Cb cb) {
        super(a);
        this.active = active;
        this.cb = cb;
        setClipChildren(false);
        FrameLayout bar = new FrameLayout(a);
        bar.setClipChildren(false);
        LayoutParams bl = new LayoutParams(-1, Ui.dp(Dim.BAR), Gravity.TOP); // room for the round buttons' focus scale + ring
        bl.leftMargin = Ui.dp(Dim.EDGE);
        bl.rightMargin = Ui.dp(Dim.EDGE);
        bl.topMargin = Ui.dp(Dim.BAR_TOP);
        addView(bar, bl);

        if (back) {
            IconView b = new IconView(a, IconView.BACK, Dim.ICON);
            b.setBackground(Glass.circle());
            Focus.make(b, Dim.CTRL / 2f);
            Press.click(b, Focus.SCALE, .94f, cb::back);
            bar.addView(b, new LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL), Gravity.START | Gravity.CENTER_VERTICAL));
            brand = b;
            focusables.add(b);
        } else {
            Logo w = new Logo(a, 20);
            bar.addView(w, new LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
            brand = w;
        }

        FrameLayout pillBox = new FrameLayout(a);
        pillBox.setClipChildren(false);
        pillBg = new View(a);
        pillBg.setBackground(Ui.box(0xFFFFFFFF, (Dim.CTRL - 6) / 2f, 0, 0));
        pillBg.setVisibility(INVISIBLE);
        pill = new LinearLayout(a);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setClipChildren(false);
        pill.setPadding(Ui.dp(Dim.U3), Ui.dp(Dim.U3), Ui.dp(Dim.U3), Ui.dp(Dim.U3));
        // dark glass as the box's own background: drawn under the white pill, and the box still wraps the tabs
        pillBox.setBackground(Glass.pill(Dim.CTRL));
        LayoutParams pbl = new LayoutParams(Ui.dp(Dim.U10), Ui.dp(Dim.CTRL - 6));
        pbl.topMargin = Ui.dp(Dim.S0);
        pillBox.addView(pillBg, pbl);
        pillBox.addView(pill, new LayoutParams(-2, Ui.dp(Dim.CTRL)));
        bar.addView(pillBox, new LayoutParams(-2, Ui.dp(Dim.CTRL), Gravity.CENTER));
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            TextView t = Ui.text(a, TABS[i], Dim.T_TAB, 0xCCFFFFFF, Ui.MEDIUM);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S2), 0, Ui.dp(Dim.S2), 0);
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnFocusChangeListener((v, f) -> {
                h.removeCallbacksAndMessages(null);
                if (!f && pendingWas >= 0) { setActive(pendingWas); pendingWas = -1; } // focus left before the page followed: the pill goes back
                if (f && Focus.kb && idx != Header.this.active) {
                    // the page follows the focus once it rests ~250 ms (passing through loads nothing)
                    final int was = Header.this.active;
                    pendingWas = was;
                    setActive(idx); // the pill moves at once; it used to wait for the 120 ms pause plus the page build
                    h.postDelayed(() -> { pendingWas = -1; if (v.isFocused() && !cb.tabFocus(idx)) setActive(was); }, 250);
                }
                paint();
            });
            Press.click(t, 1f, 1f, () -> cb.tab(idx)); // tabs: no scale, the sliding white pill is the focus signal
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL - 6));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.RING); // gap between tabs inside the pill
            pill.addView(t, lp);
            tabs.add(t);
            focusables.add(t);
        }

        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.setClipChildren(false);
        bar.addView(right, new LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL));
        np = new LinearLayout(a); // "now playing": cover + equalizer bars, OK opens the player (MENU does too)
        np.setOrientation(LinearLayout.HORIZONTAL);
        np.setGravity(Gravity.CENTER);
        np.setBackground(Glass.pill(Dim.CTRL));
        np.setContentDescription("Läuft gerade");
        np.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        npCover = new android.widget.ImageView(a);
        npCover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        npCover.setBackground(Ui.oval(0x26FFFFFF, 0, 0));
        npCover.setClipToOutline(true);
        npCover.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        np.addView(npCover, new LinearLayout.LayoutParams(Ui.dp(Dim.U26), Ui.dp(Dim.U26)));
        eq = new Eq(a);
        LinearLayout.LayoutParams eqp = new LinearLayout.LayoutParams(Ui.dp(Dim.S2), Ui.dp(Dim.S2));
        eqp.leftMargin = Ui.dp(Dim.S1H);
        np.addView(eq, eqp);
        Focus.make(np, Dim.CTRL / 2f);
        lit(np, eq::dark);
        Press.click(np, Focus.SCALE, .94f, () -> { if (a instanceof MainActivity) ((MainActivity) a).openNowPlaying(); });
        np.setVisibility(GONE);
        LinearLayout.LayoutParams npp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
        npp.rightMargin = Ui.dp(Dim.S1);
        right.addView(np, npp);
        IconView hb = new IconView(a, IconView.HOUSE, Dim.ICON);
        house = hb;
        hb.setContentDescription("Zuhause");
        hb.setBackground(Glass.circle());
        Focus.make(hb, Dim.CTRL / 2f);
        lit(hb, on -> hb.setColor(on ? 0xFF000000 : 0xFFFFFFFF));
        Press.click(hb, Focus.SCALE, .94f, () -> HomeSheet.open(a, new Jf(a), false));
        hb.setVisibility(GONE);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
        hp.rightMargin = Ui.dp(Dim.S1);
        right.addView(hb, hp);
        {
            IconView b = new IconView(a, IconView.SEARCH, Dim.ICON);
            b.setBackground(Glass.circle());
            Focus.make(b, Dim.CTRL / 2f);
            lit(b, on -> b.setColor(on ? 0xFF000000 : 0xFFFFFFFF));
            Press.click(b, Focus.SCALE, .94f, cb::search);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
            right.addView(b, rp);
            searchView = b;
            focusables.add(b);
        }
        avatar = PhoneSettings.avatar(a, new Jf(a), Dim.CTRL); // user picture from Jellyfin, else the initial, on glass
        avatar.setContentDescription("Profil und Einstellungen");
        Focus.make(avatar, Dim.CTRL / 2f);
        lit(avatar, on -> {
            int in = on ? Ui.dp(Dim.U3) : 0; // the picture leaves a white rim
            avatar.setPadding(in, in, in, in);
            View v = ((FrameLayout) avatar).getChildAt(0); // the initial or the person icon (a user picture lies on top of it)
            if (v instanceof TextView) ((TextView) v).setTextColor(on ? 0xFF000000 : Ui.TEXT); else if (v instanceof IconView) ((IconView) v).setColor(on ? 0xFF000000 : 0xFFFFFFFF);
        });
        Press.click(avatar, Focus.SCALE, .94f, cb::avatar);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
        ap.leftMargin = Ui.dp(Dim.S1);
        right.addView(avatar, ap);
        focusables.add(avatar);
        paint();
    }

    /** Search, music and profile speak the tabs' language: a white surface with a dark symbol while focused. */
    private static void lit(View v, java.util.function.Consumer<Boolean> ink) {
        final android.graphics.drawable.Drawable calm = v.getBackground();
        final View.OnFocusChangeListener look = v.getOnFocusChangeListener();
        v.setOnFocusChangeListener((x, has) -> {
            look.onFocusChange(x, has);
            boolean on = has && Focus.kb;
            v.setBackground(on ? Ui.box(0xFFFFFFFF, Dim.CTRL / 2f, 0, 0) : calm);
            ink.accept(on);
        });
    }

    private final View house; // only while the service has devices for this user
    private final LinearLayout np;
    private final android.widget.ImageView npCover;
    private final Eq eq;
    private View searchView;
    private boolean npShown;
    private android.graphics.Bitmap npBm;
    private final List<List<View>> mirrors = new ArrayList<>();

    /** Equalizer bars (three, bouncing while music plays, low and still while paused). */
    private static final class Eq extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        boolean on;
        Eq(android.content.Context c) { super(c); p.setColor(0xFFFFFFFF); }
        void set(boolean playing) { if (playing == on) return; on = playing; invalidate(); }
        void dark(boolean d) { p.setColor(d ? 0xFF000000 : 0xFFFFFFFF); invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth() / 5f, h = getHeight(), t = android.os.SystemClock.uptimeMillis();
            for (int i = 0; i < 3; i++) {
                float f = on ? .3f + .7f * Math.abs((float) Math.sin(t / (260.0 + i * 110))) : .3f;
                c.drawRoundRect(i * 2 * w, h * (1 - f), i * 2 * w + w, h, w / 2, w / 2, p);
            }
            if (on) postInvalidateDelayed(66); // 15 pictures a second are enough for three small bars
        }
    }

    /** Lists that mirror `focusables` (a screen's header zone): refilled whenever the now-playing button appears or goes. */
    void bind(List<View> zone) { mirrors.add(zone); zone.clear(); zone.addAll(focusables); }

    private final Runnable npPoll = new Runnable() {
        @Override public void run() { if (isShown()) syncNp(); postDelayed(this, 1000); } // the View's own queue: h is cleared on every tab focus
    };

    private void syncNp() {
        boolean home = HomeNet.on;
        if (home != (house.getVisibility() == VISIBLE)) {
            if (!home && house.hasFocus()) searchView.requestFocus();
            house.setVisibility(home ? VISIBLE : GONE);
            if (home) focusables.add(focusables.indexOf(searchView), house); else focusables.remove(house);
            for (List<View> m : mirrors) { m.clear(); m.addAll(focusables); }
        }
        AudioPlayer ap = AudioPlayer.peek();
        boolean has = ap != null && ap.hasTrack();
        if (has != npShown) {
            npShown = has;
            if (!has && np.hasFocus() && searchView != null) searchView.requestFocus();
            np.setVisibility(has ? VISIBLE : GONE);
            if (has) focusables.add(focusables.indexOf(house.getVisibility() == VISIBLE ? house : searchView), np); else focusables.remove(np);
            for (List<View> m : mirrors) { m.clear(); m.addAll(focusables); }
        }
        if (!has) return;
        android.graphics.Bitmap b = ap.cover();
        if (b != npBm) { npBm = b; npCover.setImageBitmap(b); }
        eq.set(ap.playing());
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); npPoll.run(); }
    @Override protected void onDetachedFromWindow() { removeCallbacks(npPoll); super.onDetachedFromWindow(); }

    @Override public void onVisibilityAggregated(boolean v) { super.onVisibilityAggregated(v); if (v) syncNp(); }

    /** Focus on tab i. */
    void focusTab(int i) {
        if (i < 0 || i >= tabs.size()) return;
        h.removeCallbacksAndMessages(null);
        pendingWas = -1;
        setActive(i); // a kept page still had the tab the user left it by
        tabs.get(i).requestFocus();
    }

    /** Index in `focusables` of the tab `i`. */
    int tabView(int i) { return i < 0 || i >= tabs.size() ? focusables.indexOf(tabs.get(0)) : focusables.indexOf(tabs.get(i)); }

    void setActive(int i) {
        if (i == active && pillX >= 0) return;
        active = i;
        paint();
        moveBg(true);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed || pillX < 0) post(() -> moveBg(false));
    }

    /** The single white pill slides to the active tab (translation + width, 180 ms). */
    private void moveBg(boolean animate) {
        if (active < 0 || active >= tabs.size()) { pillBg.setVisibility(INVISIBLE); return; }
        TextView t = tabs.get(active);
        if (t.getWidth() == 0) return;
        float x = t.getLeft() + pill.getLeft(), w = t.getWidth();
        pillBg.setVisibility(VISIBLE);
        if (slide != null) { slide.removeAllListeners(); slide.cancel(); } // fast presses: go on from where the pill is now, no snap to the old target
        if (!animate || pillX < 0) { applyBg(x, w); return; }
        final float x0 = pillX, w0 = pillW;
        slide = android.animation.ValueAnimator.ofFloat(0f, 1f).setDuration(180);
        slide.setInterpolator(new android.view.animation.DecelerateInterpolator());
        slide.addUpdateListener(an -> { float f = (float) an.getAnimatedValue(); applyBg(x0 + (x - x0) * f, w0 + (w - w0) * f); });
        slide.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { applyBg(x, w); } // settles the real layout width once
        });
        slide.start();
    }

    private void applyBg(float x, float w) {
        pillX = x; pillW = w;
        pillBg.setTranslationX(x - pillBg.getLeft());
        pillBg.setRight(pillBg.getLeft() + Math.round(w)); // width without a layout pass per frame (that made the slide stutter)
        android.view.ViewGroup.LayoutParams lp = pillBg.getLayoutParams();
        if (lp.width != Math.round(w) && (slide == null || !slide.isRunning())) { lp.width = Math.round(w); pillBg.setLayoutParams(lp); }
    }

    /** Page scrolled by y px: the wordmark follows continuously (no snapping). */
    public void setScrollY(int y) {
        float f = Math.max(0f, Math.min(1f, y / (float) Ui.dp(Dim.S4 + Dim.S3)));
        if (!(brand instanceof IconView)) brand.setAlpha(1f - f);
    }

    private boolean hidden;

    /** Slides the bar up and fades it out (focus went down into the rows) or brings it back; 200 ms. Focus never lands in it while hidden: the Zoner decides. */
    void setHidden(boolean h) {
        if (h == hidden) return;
        hidden = h;
        animate().cancel();
        animate().translationY(h ? -Math.max(getHeight(), Ui.dp(Dim.HEADER)) : 0f).alpha(h ? 0f : 1f).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    void setScrolled(boolean s) {
        if (s == scrolled) return;
        scrolled = s;
        if (!(brand instanceof IconView)) brand.animate().alpha(s ? 0f : 1f).setDuration(200).start(); // the wordmark fades, a back button stays
    }

    private void paint() {
        boolean bar = !Focus.kb; // D-pad: the active tab has its white surface only while the focus is in the tab bar; else just brighter letters
        for (TextView t : tabs) bar |= t.isFocused();
        if (bar != barLit) { barLit = bar; pillBg.setBackground(bar ? Ui.box(0xFFFFFFFF, (Dim.CTRL - 6) / 2f, 0, 0) : null); }
        for (int i = 0; i < tabs.size(); i++) {
            TextView t = tabs.get(i);
            boolean on = i == active, f = t.isFocused() && Focus.kb;
            t.setBackground(!on && f ? Ui.box(0x38FFFFFF, (Dim.CTRL - 6) / 2f, 0, 0) : null);
            t.setTextColor(on ? (bar ? 0xFF000000 : 0xFFFFFFFF) : f ? 0xFFFFFFFF : 0xCCFFFFFF);
        }
    }

    private boolean barLit = true; // pillBg starts white (constructor)

    /** Re-paints after the keyboard look switched on. */
    void refresh() { paint(); }
}
