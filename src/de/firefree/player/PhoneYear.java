package de.firefree.player;

import android.animation.ValueAnimator;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Dein Jahr": full-screen story pages (like a year-end wrap-up) built from what the signed-in user played this year.
 * Tap right / left = next / back, hold = pause, swipe down = close, ~7 s per page. The numbers come from YearLogic.
 */
final class PhoneYear extends Screen {
    private static final int PAGE_MS = 7000;
    private static final long CACHE_MS = 24L * 3600_000L;
    private static final int ORANGE = 0xFFFF6A2B;

    private final PhoneActivity a;
    private final Jf jf;
    private final int year;
    private final TimeZone tz = TimeZone.getDefault();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-year"); t.setDaemon(true); return t; });
    private final FrameLayout stage;
    private final LinearLayout bars;
    private final TextView close, loading;
    private final List<View> fills = new ArrayList<>();
    private YearLogic.Result res;
    private final List<Integer> pages = new ArrayList<>();
    private int idx = -1;
    private View cur, shareBtn;
    private FrameLayout shareCard;
    private ValueAnimator timer;
    private boolean destroyed, drag, hold;
    private float x0, y0;
    private final Runnable holdRun = () -> { hold = true; setPaused(true); };

    // page ids
    private static final int INTRO = 0, HOURS = 1, FILM = 2, SERIES = 3, CHRONO = 4, BINGE = 5, MUSIC = 6, FIRST = 7, ARTISTS = 8, DECADES = 9, GENRES = 10, MONTH = 11, TYPE = 12, SUMMARY = 13, NOTHING = 14;

    // ------------------------------------------------------------------ entry points
    static void open(PhoneActivity a) { a.push(new PhoneYear(a)); }

    /** The card on the start page / the line in Musik and Bibliothek. */
    static View card(PhoneActivity a, boolean big) {
        int y = YearLogic.showYear(Calendar.getInstance());
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(big ? 20 : 16), Ui.dp(big ? 20 : 14), Ui.dp(big ? 20 : 16), Ui.dp(big ? 20 : 14));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {0xFF3A1708, 0xFF161616});
        g.setCornerRadius(Ui.dp(P.R_PANEL));
        g.setStroke(Math.max(1, Ui.dp(1) / 2), 0xFF2A2A2C);
        row.setBackground(g);
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView k = Ui.text(a, "FIRE FREE", 11, ORANGE, Ui.BOLD);
        k.setLetterSpacing(.2f);
        tx.addView(k, new LinearLayout.LayoutParams(-2, -2));
        TextView t = Ui.text(a, "Dein Jahr " + y, big ? 24 : P.T_BODY + 2, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = Ui.dp(4);
        tx.addView(t, tl);
        TextView s = Ui.text(a, "Dein Rückblick auf Filme, Serien und Musik", P.T_META, Ui.TEXT2, Ui.REGULAR);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.topMargin = Ui.dp(2);
        tx.addView(s, sl);
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(Ui.text(a, "›", 30, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        PhoneNowPlaying.tap(row, () -> open(a));
        return row;
    }

    /** True around the turn of the year (start page card). */
    static boolean season() { return YearLogic.season(Calendar.getInstance()); }

    // ------------------------------------------------------------------ build
    PhoneYear(PhoneActivity a) {
        super(a);
        this.a = a;
        this.jf = a.jf;
        this.year = YearLogic.showYear(Calendar.getInstance());
        setBackgroundColor(Ui.BG);
        stage = new FrameLayout(a);
        addView(stage, new LayoutParams(-1, -1));

        loading = Ui.text(a, "Dein Jahr " + year + " wird zusammengestellt", P.T_BODY + 1, Ui.TEXT2, Ui.REGULAR);
        loading.setGravity(Gravity.CENTER);
        addView(loading, new LayoutParams(-1, -2, Gravity.CENTER));
        ValueAnimator pulse = ValueAnimator.ofFloat(.35f, 1f).setDuration(1100);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(v -> loading.setAlpha((float) v.getAnimatedValue()));
        pulse.start();
        loading.setTag(pulse);

        bars = new LinearLayout(a);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        LayoutParams bl = new LayoutParams(-1, Ui.dp(3), Gravity.TOP);
        bl.topMargin = P.top + Ui.dp(10);
        bl.leftMargin = bl.rightMargin = Ui.dp(12);
        addView(bars, bl);

        close = Ui.text(a, "×", 30, Ui.TEXT, Ui.REGULAR);
        close.setGravity(Gravity.CENTER);
        LayoutParams cl = new LayoutParams(Ui.dp(44), Ui.dp(44), Gravity.TOP | Gravity.END);
        cl.topMargin = P.top + Ui.dp(18);
        cl.rightMargin = Ui.dp(8);
        addView(close, cl);

        io.execute(() -> {
            YearLogic.Result r = null;
            try { r = load(); } catch (Throwable ignored) {}
            final YearLogic.Result fr = r;
            ui.post(() -> { if (!destroyed) loaded(fr); });
        });
    }

    private void loaded(YearLogic.Result r) {
        ((ValueAnimator) loading.getTag()).cancel();
        removeView(loading);
        if (r == null) {
            TextView t = Ui.text(a, "Dein Jahr lässt sich gerade nicht laden.", P.T_BODY + 1, Ui.TEXT2, Ui.REGULAR);
            t.setGravity(Gravity.CENTER);
            addView(t, new LayoutParams(-1, -2, Gravity.CENTER));
            return;
        }
        res = r;
        pages.add(INTRO);
        if (r.empty()) pages.add(NOTHING);
        else {
            pages.add(HOURS);
            if (r.topMovie != null) pages.add(FILM);
            if (!r.topSeries.isEmpty()) pages.add(SERIES);
            if (r.binge != null && r.bingeCount >= 3) pages.add(BINGE);
            if (YearLogic.chrono(r.hours) != null) pages.add(CHRONO);
            if (r.songs > 0) pages.add(MUSIC);
            if (r.firstSong != null && r.songs >= 3) pages.add(FIRST);
            if (!r.topArtists.isEmpty()) pages.add(ARTISTS);
            int dn = 0;
            for (YearLogic.Stat d : r.decades) dn += d.count;
            if (r.decades.size() >= 2 && dn >= 5) pages.add(DECADES);
            if (!r.genres.isEmpty()) pages.add(GENRES);
            if (r.bestMonth >= 0) pages.add(MONTH);
            if (YearLogic.listenerType(r.topArtistShare, r.artistCount, r.songs) != null) pages.add(TYPE);
            pages.add(SUMMARY);
        }
        for (int i = 0; i < pages.size(); i++) {
            FrameLayout slot = new FrameLayout(a);
            slot.setBackground(Ui.box(0x33FFFFFF, 2, 0, 0));
            View f = new View(a);
            f.setBackground(Ui.box(0xFFFFFFFF, 2, 0, 0));
            f.setPivotX(0);
            f.setScaleX(0);
            slot.addView(f, new FrameLayout.LayoutParams(-1, -1));
            fills.add(f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
            if (i > 0) lp.leftMargin = Ui.dp(4);
            bars.addView(slot, lp);
        }
        show(0, true);
    }

    // ------------------------------------------------------------------ pages
    private void show(int i, boolean first) {
        if (i < 0 || i >= pages.size()) return;
        if (timer != null) { timer.removeAllUpdateListeners(); timer.cancel(); timer = null; }
        idx = i;
        for (int k = 0; k < fills.size(); k++) fills.get(k).setScaleX(k < i ? 1f : 0f);
        final View old = cur;
        shareBtn = null;
        shareCard = null;
        cur = build(pages.get(i));
        stage.addView(cur, new FrameLayout.LayoutParams(-1, -1));
        cur.setAlpha(0f);
        cur.setScaleX(1.05f); cur.setScaleY(1.05f); // the new page settles in while the old one recedes
        cur.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(first ? 800 : 650).setInterpolator(Press.EASE).start();
        if (old != null) old.animate().alpha(0f).scaleX(.95f).scaleY(.95f).setDuration(380).withEndAction(() -> stage.removeView(old)).start();
        reveal(cur);
        close.bringToFront();
        bars.bringToFront();
        if (i < pages.size() - 1) {
            final View f = fills.get(i);
            timer = ValueAnimator.ofFloat(0f, 1f).setDuration(PAGE_MS);
            timer.setInterpolator(new LinearInterpolator());
            timer.addUpdateListener(v -> f.setScaleX((float) v.getAnimatedValue()));
            final ValueAnimator mine = timer;
            timer.addListener(new android.animation.AnimatorListenerAdapter() {
                boolean cancelled;
                @Override public void onAnimationCancel(android.animation.Animator an) { cancelled = true; }
                @Override public void onAnimationEnd(android.animation.Animator an) { if (!cancelled && timer == mine && !destroyed) next(); }
            });
            timer.start();
            if (hold || drag) timer.pause();
        } else fills.get(i).setScaleX(1f);
    }

    private void next() { if (idx < pages.size() - 1) show(idx + 1, false); }

    private void prev() { if (idx > 0) show(idx - 1, false); else show(0, false); }

    private void setPaused(boolean p) {
        if (timer == null) return;
        if (p && timer.isRunning()) timer.pause();
        else if (!p && timer.isPaused()) timer.resume();
    }

    /** Children fade and rise one after the other. */
    private void reveal(View page) {
        ViewGroup pg = (ViewGroup) page;
        ViewGroup g = (ViewGroup) pg.getChildAt(pg.getChildCount() - 1); // the content column is the top layer
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            c.setAlpha(0f);
            c.setTranslationY(Ui.dp(22));
            c.animate().alpha(1f).translationY(0).setStartDelay(180 + i * 120L).setDuration(600).setInterpolator(Press.EASE).start();
        }
    }

    private LinearLayout col(int gravity) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(gravity);
        c.setPadding(Ui.dp(28), P.top + Ui.dp(76), Ui.dp(28), Ui.dp(52));
        return c;
    }

    private TextView kicker(String s) {
        TextView t = Ui.text(a, s.toUpperCase(Locale.GERMANY), 12, Ui.TEXT2, Ui.BOLD);
        t.setLetterSpacing(.18f);
        return t;
    }

    private LinearLayout.LayoutParams lp(int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2);
        l.topMargin = Ui.dp(top);
        return l;
    }

    private static String num(long n) { return String.format(Locale.GERMANY, "%,d", n); }

    private TextView big(String s, float size) {
        TextView t = Ui.text(a, s, size, Ui.TEXT, Ui.BOLD);
        t.setLetterSpacing(-.02f);
        return t;
    }

    private void countUp(TextView t, long target, String suffix) {
        if (target <= 0) { t.setText("0" + suffix); return; }
        ValueAnimator v = ValueAnimator.ofFloat(0f, 1f).setDuration(1400);
        v.setStartDelay(260);
        v.setInterpolator(new android.view.animation.DecelerateInterpolator(2f));
        v.addUpdateListener(an -> t.setText(num(Math.round(target * (float) an.getAnimatedValue())) + suffix));
        t.setText("0" + suffix);
        v.start();
    }

    private View build(int id) {
        FrameLayout page = new FrameLayout(a);
        YearLogic.Stat art = null;
        int mood = ORANGE;
        List<YearLogic.Stat> mosaic = null;
        switch (id) {
            case INTRO: art = res.topMovie != null ? res.topMovie : res.topAlbum; mosaic = covers(); break;
            case HOURS: art = res.topMovie != null ? res.topMovie : !res.topSeries.isEmpty() ? res.topSeries.get(0) : null; break;
            case FILM: art = res.topMovie; break;
            case SERIES: art = res.topSeries.isEmpty() ? null : res.topSeries.get(0); break;
            case BINGE: art = res.binge; break;
            case MUSIC: art = res.topAlbum != null ? res.topAlbum : res.topSong; mosaic = covers(); break;
            case FIRST: art = res.firstSong; break;
            case ARTISTS: art = res.topArtists.isEmpty() ? null : res.topArtists.get(0); break;
            case SUMMARY: art = res.topMovie != null ? res.topMovie : res.topAlbum; break;
            case CHRONO: mood = 0xFF3B5CFF; break;
            case DECADES: mood = 0xFF16A89A; break;
            case GENRES: mood = 0xFFC02E8A; break;
            case TYPE: mood = 0xFF7A4DFF; break;
            default: break;
        }
        Veil veil = new Veil(a, mood);
        page.addView(veil, new FrameLayout.LayoutParams(-1, -1));
        if (art != null && art.picId != null) veil.load(pic(art, 400).url);
        if (mosaic != null && mosaic.size() >= 3 && id != SUMMARY) {
            page.addView(new Mosaic(a, mosaic), new FrameLayout.LayoutParams(-1, -1));
            View scrim = new View(a);
            scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x00000000, 0xCC000000, 0xFF000000}));
            page.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        }
        LinearLayout c;
        switch (id) {
            case INTRO: c = intro(); break;
            case HOURS: c = hours(); break;
            case FILM: c = film(); break;
            case SERIES: c = series(); break;
            case CHRONO: c = chrono(); break;
            case BINGE: c = binge(); break;
            case MUSIC: c = music(); break;
            case FIRST: c = first(); break;
            case ARTISTS: c = artists(); break;
            case DECADES: c = decades(); break;
            case GENRES: c = genres(); break;
            case MONTH: c = month(); break;
            case TYPE: c = type(); break;
            case SUMMARY: c = summary(); break;
            default: c = nothing(); break;
        }
        page.addView(c, new FrameLayout.LayoutParams(-1, -1));
        return page;
    }

    /** Distinct artwork of the review, for the drifting mosaics. */
    private List<YearLogic.Stat> covers() {
        List<YearLogic.Stat> all = new ArrayList<>(), out = new ArrayList<>();
        if (res.topMovie != null) all.add(res.topMovie);
        all.addAll(res.topSeries);
        if (res.topAlbum != null) all.add(res.topAlbum);
        if (res.topSong != null) all.add(res.topSong);
        all.addAll(res.topArtists);
        if (res.firstSong != null) all.add(res.firstSong);
        if (res.binge != null) all.add(res.binge);
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (YearLogic.Stat s : all) if (s.picId != null && seen.add(s.picId)) out.add(s);
        return out;
    }

    private static Jf.Pic pic(YearLogic.Stat s, int h) { return Jf.img(new Jf.Item(), s.picId, s.picType == null ? "Primary" : s.picType, s.picTag, "maxHeight=" + h); }

    private RoundImage cover(YearLogic.Stat s, float radiusDp) {
        RoundImage r = new RoundImage(a, Ui.dp(radiusDp));
        if (s != null && s.picId != null) Img.into(r, pic(s, 400));
        return r;
    }

    /** Soft shadow under a picture. */
    private void lift(View v, float radiusDp, float elevDp) {
        final float r = Ui.dp(radiusDp);
        v.setElevation(Ui.dp(elevDp));
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, android.graphics.Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), r); }
        });
    }

    // ---- pages
    private LinearLayout intro() {
        LinearLayout c = col(Gravity.BOTTOM);
        TextView k = kicker("Fire Free");
        k.setTextColor(ORANGE);
        c.addView(k);
        c.addView(Ui.text(a, "Dein Jahr", 40, Ui.TEXT, Ui.MEDIUM), lp(14));
        c.addView(big(String.valueOf(year), 128), lp(0));
        c.addView(Ui.text(a, "Was du gesehen und gehört hast.", 18, Ui.TEXT2, Ui.REGULAR), lp(18));
        return c;
    }

    private LinearLayout nothing() {
        LinearLayout c = col(Gravity.CENTER_VERTICAL);
        c.addView(kicker("Dein Jahr " + year));
        c.addView(big("Noch ruhig.", 44), lp(14));
        c.addView(Ui.text(a, "In diesem Jahr gibt es noch keine abgeschlossenen Wiedergaben.", 18, Ui.TEXT2, Ui.REGULAR), lp(16));
        return c;
    }

    private LinearLayout hours() {
        LinearLayout c = col(Gravity.BOTTOM);
        long min = res.videoMin();
        boolean hrs = min >= 60;
        c.addView(kicker("Du hast geschaut"));
        TextView n = big("0", 140);
        c.addView(n, lp(6));
        countUp(n, hrs ? Math.round(min / 60.0) : min, "");
        c.addView(Ui.text(a, hrs ? "Stunden Filme und Serien" : "Minuten Filme und Serien", 24, Ui.TEXT, Ui.MEDIUM), lp(0));
        c.addView(Ui.text(a, YearLogic.compareVideo(min), 17, 0xFFFFB38F, Ui.REGULAR), lp(16));
        c.addView(Ui.text(a, "Geschätzt  ·  " + num(res.movies) + (res.movies == 1 ? " Film" : " Filme") + "  ·  " + num(res.episodes) + (res.episodes == 1 ? " Folge" : " Folgen"), 14, Ui.TEXT2, Ui.REGULAR), lp(10));
        return c;
    }

    private LinearLayout film() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Dein Top-Film"));
        RoundImage p = cover(res.topMovie, 10);
        lift(p, 10, 16);
        c.addView(p, new LinearLayout.LayoutParams(Ui.dp(176), Ui.dp(264)) {{ topMargin = Ui.dp(18); }});
        p.setScaleX(.92f); p.setScaleY(.92f);
        p.animate().scaleX(1f).scaleY(1f).setStartDelay(250).setDuration(1400).setInterpolator(Press.EASE).start();
        TextView nm = big(res.topMovie.name, 34);
        nm.setMaxLines(3);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(nm, lp(24));
        c.addView(Ui.text(a, res.topMovie.count > 1 ? "Du hast ihn mehrfach gesehen." : "Dein meistgesehener Film.", 16, Ui.TEXT2, Ui.REGULAR), lp(10));
        return c;
    }

    private LinearLayout series() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Deine Top-Serien"));
        int n = res.topSeries.size();
        FrameLayout fan = new FrameLayout(a);
        fan.setClipChildren(false);
        int pw = Ui.dp(96), ph = Ui.dp(144), step = Ui.dp(58);
        for (int i = n - 1; i >= 0; i--) { // rank 1 last = in front
            RoundImage p = cover(res.topSeries.get(i), 8);
            lift(p, 8, 10 - i);
            FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(pw, ph);
            l.leftMargin = i * step;
            fan.addView(p, l);
            float rot = (i - (n - 1) / 2f) * 3.5f;
            p.setRotation(rot);
            p.setTranslationY(Ui.dp(70));
            p.setAlpha(0f);
            p.animate().translationY(Math.abs(i - (n - 1) / 2f) * Ui.dp(5)).alpha(1f).setStartDelay(260 + i * 120L).setDuration(900).setInterpolator(Press.EASE).start();
        }
        c.addView(fan, new LinearLayout.LayoutParams(-1, ph + Ui.dp(14)) {{ topMargin = Ui.dp(22); }});
        double max = res.topSeries.get(0).value;
        for (int i = 0; i < n; i++) {
            YearLogic.Stat s = res.topSeries.get(i);
            c.addView(rankRow(i + 1, s.name, s.count + (s.count == 1 ? " Folge" : " Folgen"), s.value / max), new LinearLayout.LayoutParams(-1, -2));
        }
        return c;
    }

    /** "1  Name ........ 34 Folgen" with a thin bar below that grows to `frac`. */
    private View rankRow(int rank, String name, String right, double frac) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(0, Ui.dp(10), 0, 0);
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(Ui.text(a, String.valueOf(rank), 15, Ui.INK3, Ui.BOLD), new LinearLayout.LayoutParams(Ui.dp(26), -2));
        TextView nm = Ui.text(a, name, 17, Ui.TEXT, Ui.MEDIUM);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));
        top.addView(Ui.text(a, right, 13, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        v.addView(top, new LinearLayout.LayoutParams(-1, -2));
        v.addView(bar(rank == 1 ? ORANGE : 0xFFFFFFFF, frac, 3, 500 + rank * 110L), new LinearLayout.LayoutParams(-1, Ui.dp(3)) {{ topMargin = Ui.dp(8); leftMargin = Ui.dp(26); }});
        return v;
    }

    /** A track with a bar that grows to `frac` (0..1). */
    private View bar(int color, double frac, float radiusDp, long delay) {
        FrameLayout track = new FrameLayout(a);
        track.setBackground(Ui.box(0x22FFFFFF, radiusDp, 0, 0));
        View fill = new View(a);
        fill.setBackground(Ui.box(color, radiusDp, 0, 0));
        fill.setPivotX(0);
        fill.setScaleX(0);
        track.addView(fill, new FrameLayout.LayoutParams(-1, -1));
        fill.animate().scaleX((float) Math.max(.04, Math.min(1, frac))).setStartDelay(delay).setDuration(1000).setInterpolator(Press.EASE).start();
        return track;
    }

    private LinearLayout chrono() {
        String type = YearLogic.chrono(res.hours);
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Wann du schaust und hörst"));
        c.addView(big(type, 60), lp(10));
        String line = "Nachteule".equals(type) ? YearLogic.shareOf(res.hours, true) + " % deiner Wiedergaben liefen zwischen 22 und 5 Uhr."
                : "Frühaufsteher".equals(type) ? YearLogic.shareOf(res.hours, false) + " % deiner Wiedergaben liefen zwischen 5 und 10 Uhr."
                : "Du bist vor allem tagsüber und am Abend unterwegs.";
        c.addView(Ui.text(a, line, 16, Ui.TEXT2, Ui.REGULAR), lp(12));
        LinearLayout chart = new LinearLayout(a);
        chart.setGravity(Gravity.BOTTOM);
        int max = 1, peak = 0;
        for (int i = 0; i < 24; i++) if (res.hours[i] > max) { max = res.hours[i]; peak = i; }
        for (int i = 0; i < 24; i++) {
            View b = new View(a);
            b.setBackground(Ui.box(i == peak ? 0xFFFFFFFF : 0x40FFFFFF, 2, 0, 0));
            int h = Math.max(Ui.dp(3), Math.round(Ui.dp(120) * res.hours[i] / (float) max));
            b.setPivotY(h);
            b.setScaleY(0);
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, h, 1f);
            if (i > 0) l.leftMargin = Ui.dp(3);
            chart.addView(b, l);
            b.animate().scaleY(1f).setStartDelay(450 + i * 30L).setDuration(700).setInterpolator(Press.EASE).start();
        }
        c.addView(chart, new LinearLayout.LayoutParams(-1, Ui.dp(120)) {{ topMargin = Ui.dp(34); }});
        LinearLayout ax = new LinearLayout(a);
        String[] lab = {"0 Uhr", "6", "12", "18", "24"};
        for (int i = 0; i < lab.length; i++) {
            TextView t = Ui.text(a, lab[i], 11, Ui.INK3, Ui.BOLD);
            t.setGravity(i == 0 ? Gravity.START : i == lab.length - 1 ? Gravity.END : Gravity.CENTER);
            ax.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        c.addView(ax, new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(8); }});
        return c;
    }

    private LinearLayout binge() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Dein Binge"));
        TextView n = big("0", 140);
        c.addView(n, lp(6));
        countUp(n, res.bingeCount, "");
        c.addView(Ui.text(a, "Folgen an einem Tag", 24, Ui.TEXT, Ui.MEDIUM), lp(0));
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        RoundImage p = cover(res.binge, 6);
        lift(p, 6, 8);
        row.addView(p, new LinearLayout.LayoutParams(Ui.dp(62), Ui.dp(93)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView nm = Ui.text(a, res.binge.name, 20, Ui.TEXT, Ui.BOLD);
        nm.setMaxLines(2);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.addView(nm, new LinearLayout.LayoutParams(-2, -2));
        tx.addView(Ui.text(a, "am " + YearLogic.dayLabel(res.bingeMs, tz), 14, Ui.TEXT2, Ui.REGULAR), lp(4));
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f) {{ leftMargin = Ui.dp(16); }});
        c.addView(row, new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(30); }});
        return c;
    }

    private LinearLayout music() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Du hast gehört"));
        TextView n = big("0", 108);
        c.addView(n, lp(6));
        countUp(n, res.audioMin, "");
        c.addView(Ui.text(a, "Minuten Musik", 24, Ui.TEXT, Ui.MEDIUM), lp(0));
        c.addView(Ui.text(a, YearLogic.compareMusic(res.audioMin), 17, 0xFFFFB38F, Ui.REGULAR), lp(14));
        c.addView(Ui.text(a, "Geschätzt  ·  " + num(res.songs) + (res.songs == 1 ? " Titel" : " verschiedene Titel"), 14, Ui.TEXT2, Ui.REGULAR), lp(8));
        LinearLayout two = new LinearLayout(a);
        int w = (a.getResources().getDisplayMetrics().widthPixels - Ui.dp(56) - Ui.dp(16)) / 2;
        if (res.topSong != null) two.addView(coverCard("Top-Song", res.topSong, w), new LinearLayout.LayoutParams(w, -2));
        if (res.topAlbum != null) {
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, -2);
            if (res.topSong != null) l.leftMargin = Ui.dp(16);
            two.addView(coverCard("Top-Album", res.topAlbum, w), l);
        }
        c.addView(two, lp(26));
        return c;
    }

    private View coverCard(String kick, YearLogic.Stat s, int w) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        v.addView(kicker(kick));
        RoundImage p = cover(s, 8);
        lift(p, 8, 12);
        v.addView(p, new LinearLayout.LayoutParams(w, w) {{ topMargin = Ui.dp(10); }});
        TextView nm = Ui.text(a, s.name, 16, Ui.TEXT, Ui.BOLD);
        nm.setMaxLines(2);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.addView(nm, lp(10));
        if (s.sub != null) {
            TextView sb = Ui.text(a, s.sub, 13, Ui.TEXT2, Ui.REGULAR);
            sb.setSingleLine(true);
            sb.setEllipsize(android.text.TextUtils.TruncateAt.END);
            v.addView(sb, lp(2));
        }
        return v;
    }

    private LinearLayout first() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Dein erster Song des Jahres"));
        int w = Math.min(Ui.dp(240), a.getResources().getDisplayMetrics().widthPixels - Ui.dp(56));
        RoundImage p = cover(res.firstSong, 10);
        lift(p, 10, 16);
        c.addView(p, new LinearLayout.LayoutParams(w, w) {{ topMargin = Ui.dp(20); }});
        c.addView(big(res.firstSong.name, 32), lp(24));
        if (res.firstSong.sub != null) c.addView(Ui.text(a, res.firstSong.sub, 18, Ui.TEXT2, Ui.REGULAR), lp(6));
        c.addView(Ui.text(a, YearLogic.dayLabel(res.firstSongMs, tz), 14, 0xFFFFB38F, Ui.REGULAR), lp(10));
        return c;
    }

    private LinearLayout artists() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Deine Top-Künstler"));
        for (int i = 0; i < res.topArtists.size(); i++) {
            YearLogic.Stat s = res.topArtists.get(i);
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(Ui.text(a, String.valueOf(i + 1), i == 0 ? 40 : 26, i == 0 ? ORANGE : Ui.INK3, Ui.BOLD), new LinearLayout.LayoutParams(Ui.dp(38), -2));
            int sz = i == 0 ? 76 : 50;
            RoundImage p = cover(s, sz / 2f);
            lift(p, sz / 2f, i == 0 ? 12 : 6);
            row.addView(p, new LinearLayout.LayoutParams(Ui.dp(sz), Ui.dp(sz)));
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(LinearLayout.VERTICAL);
            TextView nm = Ui.text(a, s.name, i == 0 ? 28 : 19, Ui.TEXT, Ui.BOLD);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tx.addView(nm, new LinearLayout.LayoutParams(-2, -2));
            tx.addView(Ui.text(a, num(s.count) + (s.count == 1 ? " Wiedergabe" : " Wiedergaben") + "  ·  " + YearLogic.duration(Math.round(s.value)), 13, Ui.TEXT2, Ui.REGULAR), lp(3));
            row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f) {{ leftMargin = Ui.dp(14); }});
            c.addView(row, lp(i == 0 ? 24 : 16));
        }
        return c;
    }

    private LinearLayout decades() {
        LinearLayout c = col(Gravity.BOTTOM);
        int best = 0;
        for (int i = 1; i < res.decades.size(); i++) if (res.decades.get(i).count > res.decades.get(best).count) best = i;
        c.addView(kicker("Deine Jahrzehnte"));
        c.addView(big(res.decades.get(best).name, 64), lp(10));
        c.addView(Ui.text(a, "Aus diesem Jahrzehnt stammt die meiste deiner Musik.", 16, Ui.TEXT2, Ui.REGULAR), lp(12));
        int max = res.decades.get(best).count;
        for (int i = 0; i < res.decades.size(); i++) {
            YearLogic.Stat d = res.decades.get(i);
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(Ui.text(a, d.name, 16, i == best ? Ui.TEXT : Ui.TEXT2, i == best ? Ui.BOLD : Ui.MEDIUM), new LinearLayout.LayoutParams(Ui.dp(64), -2));
            row.addView(bar(i == best ? 0xFF1FD6C2 : 0xFFFFFFFF, d.count / (double) max, 3, 450 + i * 90L), new LinearLayout.LayoutParams(0, Ui.dp(8), 1f));
            row.addView(Ui.text(a, String.valueOf(d.count), 13, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(Ui.dp(40), -2) {{ leftMargin = Ui.dp(10); }});
            c.addView(row, lp(i == 0 ? 28 : 14));
        }
        return c;
    }

    private LinearLayout genres() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Deine Genres"));
        int max = Math.max(1, res.genres.get(0).percent);
        for (int i = 0; i < res.genres.size(); i++) {
            YearLogic.Stat g = res.genres.get(i);
            LinearLayout v = new LinearLayout(a);
            v.setOrientation(LinearLayout.VERTICAL);
            LinearLayout top = new LinearLayout(a);
            top.setGravity(Gravity.BOTTOM);
            TextView nm = big(g.name, i == 0 ? 40 : 26);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            top.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));
            top.addView(Ui.text(a, g.percent + " %", i == 0 ? 26 : 20, i == 0 ? 0xFFFF5CC0 : Ui.TEXT2, Ui.MEDIUM), new LinearLayout.LayoutParams(-2, -2));
            v.addView(top, new LinearLayout.LayoutParams(-1, -2));
            v.addView(bar(i == 0 ? 0xFFFF5CC0 : 0xFFFFFFFF, g.percent / (double) max, 3, 500 + i * 160L), new LinearLayout.LayoutParams(-1, Ui.dp(6)) {{ topMargin = Ui.dp(12); }});
            c.addView(v, new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(26); }});
        }
        return c;
    }

    private LinearLayout month() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Dein Monat"));
        c.addView(big(YearLogic.MONTHS[res.bestMonth], 60), lp(10));
        int n = res.months[res.bestMonth];
        c.addView(Ui.text(a, num(n) + " Titel gesehen oder gehört, in keinem Monat mehr.", 15, Ui.TEXT2, Ui.REGULAR), lp(12));
        LinearLayout chart = new LinearLayout(a);
        chart.setGravity(Gravity.BOTTOM);
        int max = Math.max(1, n);
        String[] ab = {"J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D"};
        for (int i = 0; i < 12; i++) {
            LinearLayout b = new LinearLayout(a);
            b.setOrientation(LinearLayout.VERTICAL);
            b.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            View bar = new View(a);
            bar.setBackground(Ui.box(i == res.bestMonth ? 0xFFFFFFFF : 0x33FFFFFF, 3, 0, 0));
            int h = Math.max(Ui.dp(4), Math.round(Ui.dp(130) * res.months[i] / (float) max));
            b.addView(bar, new LinearLayout.LayoutParams(Ui.dp(14), h));
            bar.setPivotY(h);
            bar.setScaleY(0);
            bar.animate().scaleY(1f).setStartDelay(450 + i * 55L).setDuration(800).setInterpolator(Press.EASE).start();
            b.addView(Ui.text(a, ab[i], 11, i == res.bestMonth ? Ui.TEXT : Ui.INK3, Ui.BOLD), lp(8));
            chart.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        c.addView(chart, new LinearLayout.LayoutParams(-1, Ui.dp(160)) {{ topMargin = Ui.dp(36); }});
        return c;
    }

    private LinearLayout type() {
        String t = YearLogic.listenerType(res.topArtistShare, res.artistCount, res.songs);
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Dein Hörtyp"));
        c.addView(big(t, 64), lp(10));
        c.addView(Ui.text(a, YearLogic.typeLine(t), 18, Ui.TEXT2, Ui.REGULAR), lp(14));
        String top = res.topArtists.isEmpty() ? "" : "  ·  " + res.topArtistShare + " % für " + res.topArtists.get(0).name;
        c.addView(Ui.text(a, num(res.artistCount) + (res.artistCount == 1 ? " Künstler" : " Künstler") + top, 14, 0xFFB9A4FF, Ui.REGULAR), lp(12));
        return c;
    }

    // ---- summary: a 9:16 story card (designed at 360 x 640 dp, shown scaled, rendered 1080 x 1920 for sharing)
    private static final int CARD_W = 360, CARD_H = 640;

    private LinearLayout summary() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(0, P.top + Ui.dp(64), 0, Ui.dp(24));
        int screenW = a.getResources().getDisplayMetrics().widthPixels, screenH = a.getResources().getDisplayMetrics().heightPixels;
        int availH = screenH - (P.top + Ui.dp(64)) - Ui.dp(24 + 16 + 48);
        float w = Math.min(screenW - Ui.dp(40), availH * 9f / 16f);
        float scale = w / Ui.dp(CARD_W);
        FrameLayout wrap = new FrameLayout(a);
        FrameLayout card = storyCard();
        shareCard = card;
        card.setScaleX(scale);
        card.setScaleY(scale);
        wrap.addView(card, new FrameLayout.LayoutParams(Ui.dp(CARD_W), Ui.dp(CARD_H), Gravity.CENTER));
        c.addView(wrap, new LinearLayout.LayoutParams(Math.round(w), Math.round(w * 16f / 9f)));
        TextView b = Ui.text(a, "Teilen", 16, 0xFF000000, Ui.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.box(0xFFFFFFFF, 24, 0, 0));
        shareBtn = b;
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Math.round(w), Ui.dp(48));
        bl.topMargin = Ui.dp(16);
        c.addView(b, bl);
        return c;
    }

    private FrameLayout storyCard() {
        FrameLayout card = new FrameLayout(a);
        card.setPivotX(Ui.dp(CARD_W) / 2f);
        card.setPivotY(Ui.dp(CARD_H) / 2f);
        Veil v = new Veil(a, ORANGE);
        card.addView(v, new FrameLayout.LayoutParams(-1, -1));
        YearLogic.Stat art = res.topMovie != null ? res.topMovie : res.topAlbum;
        if (art != null && art.picId != null) v.load(pic(art, 400).url);
        LinearLayout in = new LinearLayout(a);
        in.setOrientation(LinearLayout.VERTICAL);
        in.setPadding(Ui.dp(28), Ui.dp(30), Ui.dp(28), Ui.dp(26));
        TextView wm = Ui.text(a, "FIRE FREE", 11, ORANGE, Ui.BOLD);
        wm.setLetterSpacing(.32f);
        in.addView(wm);
        in.addView(Ui.text(a, "Dein Jahr", 18, Ui.TEXT2, Ui.MEDIUM), lp(18));
        TextView y = big(String.valueOf(year), 92);
        y.setLetterSpacing(-.04f);
        in.addView(y, lp(0));
        in.addView(new View(a), new LinearLayout.LayoutParams(-1, 0, .6f));
        LinearLayout nums = new LinearLayout(a);
        boolean hrs = res.videoMin() >= 60;
        nums.addView(statBlock(hrs ? num(Math.round(res.videoMin() / 60.0)) : num(res.videoMin()), hrs ? "Stunden Film\nund Serien" : "Minuten Film\nund Serien"), new LinearLayout.LayoutParams(0, -2, 1f));
        nums.addView(statBlock(num(res.audioMin), "Minuten\nMusik"), new LinearLayout.LayoutParams(0, -2, 1f));
        nums.addView(statBlock(num(res.movies + res.episodes + res.songs), "verschiedene\nTitel"), new LinearLayout.LayoutParams(0, -2, 1f));
        in.addView(nums, new LinearLayout.LayoutParams(-1, -2));
        in.addView(new View(a), new LinearLayout.LayoutParams(-1, 0, .6f));
        List<View> picks = new ArrayList<>();
        if (res.topMovie != null) picks.add(pick("Top-Film", res.topMovie));
        if (!res.topSeries.isEmpty()) picks.add(pick("Top-Serie", res.topSeries.get(0)));
        if (!res.topArtists.isEmpty()) picks.add(pick("Top-Künstler", res.topArtists.get(0)));
        if (res.topSong != null) picks.add(pick("Top-Song", res.topSong));
        for (int i = 0; i < picks.size(); i += 2) {
            LinearLayout row = new LinearLayout(a);
            row.addView(picks.get(i), new LinearLayout.LayoutParams(0, -2, 1f));
            if (i + 1 < picks.size()) row.addView(picks.get(i + 1), new LinearLayout.LayoutParams(0, -2, 1f) {{ leftMargin = Ui.dp(10); }});
            else row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
            in.addView(row, lp(i == 0 ? 0 : 16));
        }
        in.addView(new View(a), new LinearLayout.LayoutParams(-1, 0, .5f));
        TextView foot = Ui.text(a, "Dein Rückblick  ·  Fire Free", 11, Ui.INK3, Ui.MEDIUM);
        foot.setLetterSpacing(.08f);
        in.addView(foot);
        card.addView(in, new FrameLayout.LayoutParams(-1, -1));
        return card;
    }

    private View pick(String label, YearLogic.Stat s) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        RoundImage p = cover(s, 6);
        row.addView(p, new LinearLayout.LayoutParams(Ui.dp(50), Ui.dp(50)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView k = kicker(label);
        k.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(9));
        tx.addView(k);
        TextView nm = Ui.text(a, s.name, 13, Ui.TEXT, Ui.BOLD);
        nm.setMaxLines(2);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.addView(nm, lp(3));
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f) {{ leftMargin = Ui.dp(9); }});
        return row;
    }

    private View statBlock(String value, String label) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        TextView bv = big(value, value.length() > 6 ? 22 : value.length() > 4 ? 27 : 34); // never wraps: smaller for longer numbers
        bv.setSingleLine(true);
        v.addView(bv, new LinearLayout.LayoutParams(-2, -2));
        v.addView(Ui.text(a, label, 11, Ui.TEXT2, Ui.REGULAR), lp(5));
        return v;
    }

    // ------------------------------------------------------------------ backdrop: colour mood taken from the artwork, soft glow, faint blurred art
    private static final class Veil extends View {
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG), g = new Paint(), glow = new Paint(), wash = new Paint();
        private final int base;
        private int mood;
        private Bitmap soft;
        private float fade, drift;
        private ValueAnimator drifter;
        private String want;
        private int shaderColor, shaderW, shaderH;

        Veil(android.content.Context c, int base) { super(c); this.base = base; mood = base; }

        void load(String url) {
            want = url;
            Img.get(getContext(), url, b -> {
                if (b == null || !url.equals(want)) return;
                int w = 24, h = Math.max(1, Math.round(24f * b.getHeight() / b.getWidth()));
                Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
                mood = moodOf(small);
                soft = Bitmap.createScaledBitmap(small, w * 4, h * 4, true); // two soft steps = a cheap blur
                ValueAnimator f = ValueAnimator.ofFloat(0f, 1f).setDuration(1100);
                f.addUpdateListener(v -> { fade = (float) v.getAnimatedValue(); invalidate(); });
                f.start();
            });
        }

        /** A vivid colour of the picture: average weighted by saturation and brightness, then lifted. */
        static int moodOf(Bitmap s) {
            float r = 0, gr = 0, bl = 0, wt = 0;
            float[] hsv = new float[3];
            for (int y = 0; y < s.getHeight(); y++) for (int x = 0; x < s.getWidth(); x++) {
                int px = s.getPixel(x, y);
                android.graphics.Color.colorToHSV(px, hsv);
                float w = .05f + hsv[1] * hsv[2];
                r += android.graphics.Color.red(px) * w; gr += android.graphics.Color.green(px) * w; bl += android.graphics.Color.blue(px) * w; wt += w;
            }
            if (wt == 0) return ORANGE;
            android.graphics.Color.colorToHSV(android.graphics.Color.rgb(Math.round(r / wt), Math.round(gr / wt), Math.round(bl / wt)), hsv);
            hsv[1] = Math.max(.55f, Math.min(.95f, hsv[1] * 1.2f));
            hsv[2] = Math.max(.75f, hsv[2]);
            return android.graphics.Color.HSVToColor(hsv);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            drifter = ValueAnimator.ofFloat(0f, 1f).setDuration(16000);
            drifter.setInterpolator(new LinearInterpolator());
            drifter.addUpdateListener(v -> { drift = (float) v.getAnimatedValue(); if (soft != null) invalidate(); });
            drifter.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (drifter != null) drifter.cancel();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w == 0) return;
            c.drawColor(0xFF000000);
            int col = (Integer) new android.animation.ArgbEvaluator().evaluate(fade, base, mood);
            if (col != shaderColor || (int) w != shaderW || (int) h != shaderH) {
                shaderColor = col; shaderW = (int) w; shaderH = (int) h;
                int top = android.graphics.Color.argb(0x70, android.graphics.Color.red(col) / 2, android.graphics.Color.green(col) / 2, android.graphics.Color.blue(col) / 2);
                wash.setShader(new LinearGradient(0, 0, 0, h, new int[] {top, 0x00000000}, new float[] {0f, .75f}, Shader.TileMode.CLAMP));
                glow.setShader(new RadialGradient(w * .85f, h * .12f, Math.max(w, h) * .75f, (col & 0xFFFFFF) | 0x66000000, col & 0xFFFFFF, Shader.TileMode.CLAMP));
                g.setShader(new LinearGradient(0, 0, 0, h, new int[] {0x00000000, 0x55000000, 0xE6000000}, new float[] {0f, .5f, 1f}, Shader.TileMode.CLAMP));
            }
            c.drawRect(0, 0, w, h, wash);
            if (soft != null) {
                float s = Math.max(w / soft.getWidth(), h / soft.getHeight()) * (1.05f + .1f * drift);
                int sv = c.save();
                c.translate(w / 2f, h / 2f);
                c.scale(s, s);
                p.setAlpha((int) (255 * .2f * fade));
                c.drawBitmap(soft, -soft.getWidth() / 2f, -soft.getHeight() / 2f, p);
                c.restoreToCount(sv);
            }
            c.drawRect(0, 0, w, h, glow);
            c.drawRect(0, 0, w, h, g);
        }
    }

    /** Tilted wall of the review's artwork that drifts slowly behind the intro and music pages. */
    private final class Mosaic extends FrameLayout {
        private ValueAnimator drift;

        Mosaic(android.content.Context c, List<YearLogic.Stat> pics) {
            super(c);
            setClipChildren(false);
            int t = Ui.dp(118), gap = Ui.dp(10), cols = 4, rows = 6;
            int n = pics.size();
            FrameLayout wall = new FrameLayout(c);
            wall.setClipChildren(false);
            for (int r = 0; r < rows; r++) for (int k = 0; k < cols; k++) {
                RoundImage im = cover(pics.get((r * cols + k * 2 + r) % n), 6);
                FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(t, t);
                l.leftMargin = k * (t + gap) + (r % 2) * (t / 2);
                l.topMargin = r * (t + gap);
                wall.addView(im, l);
            }
            addView(wall, new FrameLayout.LayoutParams(cols * (t + gap) + t, rows * (t + gap), Gravity.CENTER));
            wall.setRotation(-14f);
            wall.setScaleX(1.15f);
            wall.setScaleY(1.15f);
            setAlpha(0f);
            animate().alpha(.42f).setStartDelay(150).setDuration(1400).start();
            drift = ValueAnimator.ofFloat(-1f, 1f).setDuration(18000);
            drift.setRepeatMode(ValueAnimator.REVERSE);
            drift.setRepeatCount(ValueAnimator.INFINITE);
            drift.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            drift.addUpdateListener(v -> { float f = (float) v.getAnimatedValue(); wall.setTranslationY(f * Ui.dp(46)); wall.setTranslationX(-f * Ui.dp(22)); });
            drift.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (drift != null) drift.cancel();
            super.onDetachedFromWindow();
        }
    }

    // ------------------------------------------------------------------ touch: tap right/left, hold = pause, swipe down = close
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                x0 = e.getRawX(); y0 = e.getRawY(); drag = false; hold = false;
                ui.postDelayed(holdRun, 260);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = e.getRawY() - y0, dx = e.getRawX() - x0;
                if (!drag && dy > Ui.dp(14) && dy > Math.abs(dx) * 1.3f) { drag = true; ui.removeCallbacks(holdRun); setPaused(true); }
                if (drag) {
                    float d = Math.max(0, dy);
                    setTranslationY(d);
                    setAlpha(Math.max(.3f, 1f - d / (getHeight() * .8f)));
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                ui.removeCallbacks(holdRun);
                float dy = e.getRawY() - y0, dx = e.getRawX() - x0;
                boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                if (drag) {
                    drag = false;
                    if (up && dy > Ui.dp(110)) { dismiss(); return true; }
                    animate().translationY(0).alpha(1f).setDuration(240).setInterpolator(Press.EASE).start();
                    setPaused(false);
                    return true;
                }
                boolean wasHold = hold;
                hold = false;
                setPaused(false);
                if (!up || wasHold || Math.abs(dx) > Ui.dp(14) || Math.abs(dy) > Ui.dp(14)) return true;
                if (hit(close, e, 8)) { dismiss(); return true; }
                if (shareBtn != null && hit(shareBtn, e, 6)) { share(); return true; }
                if (e.getRawX() < getWidth() * .33f) prev(); else next();
                return true;
            }
            default: return true;
        }
    }

    private static boolean hit(View v, MotionEvent e, int slopDp) {
        int[] l = new int[2];
        v.getLocationOnScreen(l);
        int s = Ui.dp(slopDp);
        return e.getRawX() >= l[0] - s && e.getRawX() <= l[0] + v.getWidth() + s && e.getRawY() >= l[1] - s && e.getRawY() <= l[1] + v.getHeight() + s;
    }

    private void dismiss() {
        animate().translationY(getHeight()).alpha(0f).setDuration(240).setInterpolator(new android.view.animation.AccelerateInterpolator()).withEndAction(() -> { if (!destroyed) a.back(); }).start();
    }

    @Override boolean handleKey(KeyEvent e) { return false; }
    @Override void pause() { setPaused(true); }
    @Override void resume() { if (!hold && !drag) setPaused(false); }
    @Override void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        if (timer != null) { timer.removeAllUpdateListeners(); timer.cancel(); }
        io.shutdownNow();
    }

    // ------------------------------------------------------------------ share: the card as a PNG through the share sheet
    private void share() {
        final FrameLayout card = shareCard;
        if (card == null || card.getWidth() == 0) return;
        float scale = 1080f / card.getWidth(); // the card is drawn at its own size (view scale is not part of draw()), 9:16
        final Bitmap bmp = Bitmap.createBitmap(1080, Math.round(card.getHeight() * scale), Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        cv.scale(scale, scale);
        card.draw(cv);
        io.execute(() -> {
            File dir = new File(a.getCacheDir(), "year");
            dir.mkdirs();
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) f.delete();
            File f = new File(dir, "dein-jahr-" + year + ".png");
            try (FileOutputStream o = new FileOutputStream(f)) { bmp.compress(Bitmap.CompressFormat.PNG, 100, o); } catch (Exception ex) { return; }
            ui.post(() -> {
                if (destroyed) return;
                Intent i = new Intent(Intent.ACTION_SEND).setType("image/png");
                android.net.Uri u = ArtProvider.file(f);
                i.putExtra(Intent.EXTRA_STREAM, u);
                i.setClipData(android.content.ClipData.newRawUri("", u));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try { a.startActivity(Intent.createChooser(i, "Dein Jahr teilen")); } catch (Exception ignored) {}
            });
        });
    }

    // ------------------------------------------------------------------ data
    private YearLogic.Result load() throws Exception {
        String key = "yearv3_" + year + "_" + jf.user();
        String cached = jf.prefs.getString(key, null);
        if (cached != null && System.currentTimeMillis() - jf.prefs.getLong(key + "_t", 0) < CACHE_MS) {
            try { return fromJson(new JSONObject(cached)); } catch (Exception ignored) { /* recompute */ }
        }
        List<YearLogic.Rec> recs = fetch(jf, year, tz);
        YearLogic.Result r = YearLogic.compute(recs, year, tz, null) /* activity log skipped: it counts every start of every user, not distinct items */;
        jf.prefs.edit().putString(key, toJson(r).toString()).putLong(key + "_t", System.currentTimeMillis()).apply();
        return r;
    }

    private static List<YearLogic.Rec> fetch(Jf jf, int year, TimeZone tz) throws Exception {
        long from = YearLogic.yearStart(year, tz), to = YearLogic.yearStart(year + 1, tz);
        List<YearLogic.Rec> out = new ArrayList<>();
        for (String type : new String[] {"Movie", "Episode", "Audio"}) {
            boolean more = true;
            for (int start = 0, n = 0; more && n < 30; start += 500, n++) { // newest first: stop at the first item before the year
                String q = "/Items?userId=" + jf.user() + "&Recursive=true&IncludeItemTypes=" + type + ("Audio".equals(type) ? jf.musicScope() : "")
                        + "&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Descending&StartIndex=" + start + "&Limit=500"
                        + "&Fields=Genres,RunTimeTicks,UserData&EnableUserData=true&EnableImageTypes=Primary&ImageTypeLimit=1";
                JSONArray arr = new JSONObject(jf.http("GET", q, null, 30000)).optJSONArray("Items");
                if (arr == null || arr.length() == 0) break;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    JSONObject ud = o.optJSONObject("UserData");
                    long last = ud == null ? 0 : YearLogic.ms(ud.optString("LastPlayedDate", null));
                    if (last < from) { more = false; break; }
                    if (last >= to) continue;
                    Jf.Item it = Jf.item(o);
                    YearLogic.Rec r = new YearLogic.Rec();
                    r.type = type; r.id = it.id; r.name = it.name; r.series = it.series; r.seriesId = it.seriesId; r.artist = it.artist;
                    r.album = o.optString("Album", null); r.albumId = it.albumId;
                    r.genres.addAll(it.genres);
                    r.runMin = it.runTicks / 600_000_000L;
                    r.prodYear = it.year;
                    r.plays = Math.max(1, ud.optInt("PlayCount", 1));
                    r.lastMs = last;
                    if ("Episode".equals(type) && it.seriesId != null) { r.picId = it.seriesId; r.picTag = it.seriesPrimaryTag; }
                    else if ("Audio".equals(type) && it.albumId != null && it.albumTag != null) { r.picId = it.albumId; r.picTag = it.albumTag; }
                    else { r.picId = it.id; r.picTag = it.primaryTag; }
                    r.picType = "Primary";
                    out.add(r);
                }
                if (arr.length() < 500) more = false;
            }
        }
        // an episode carries no genres: take the series'
        java.util.Map<String, List<String>> sg = new java.util.HashMap<>();
        List<String> ids = new ArrayList<>();
        for (YearLogic.Rec r : out) if ("Episode".equals(r.type) && r.seriesId != null && !ids.contains(r.seriesId)) ids.add(r.seriesId);
        try {
            for (int i = 0; i < ids.size(); i += 40) {
                String q = "/Items?userId=" + jf.user() + "&Ids=" + android.text.TextUtils.join(",", ids.subList(i, Math.min(ids.size(), i + 40))) + "&Fields=Genres";
                JSONArray arr = new JSONObject(jf.http("GET", q, null, 20000)).optJSONArray("Items");
                for (int k = 0; arr != null && k < arr.length(); k++) sg.put(arr.getJSONObject(k).optString("Id"), Jf.item(arr.getJSONObject(k)).genres);
            }
        } catch (Exception ignored) {}
        for (YearLogic.Rec r : out) if ("Episode".equals(r.type) && r.genres.isEmpty() && sg.containsKey(r.seriesId)) r.genres.addAll(sg.get(r.seriesId));
        return out;
    }

    /** Playbacks per month from the activity log (administrators only); null when it cannot be read. */
    private static int[] logMonths(Jf jf, int year, TimeZone tz) {
        try {
            long from = YearLogic.yearStart(year, tz), to = YearLogic.yearStart(year + 1, tz);
            String q = "/System/ActivityLog/Entries?startIndex=0&limit=20000&hasUserId=true&minDate=" + (year - 1) + "-12-31T00:00:00Z";
            JSONArray arr = new JSONObject(jf.http("GET", q, null, 30000)).optJSONArray("Items");
            if (arr == null) return null;
            String me = jf.user().replace("-", "");
            int[] m = new int[12];
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String t = o.optString("Type");
                if (!"VideoPlayback".equals(t) && !"AudioPlayback".equals(t)) continue;
                if (!me.equalsIgnoreCase(o.optString("UserId").replace("-", ""))) continue;
                long ms = YearLogic.ms(o.optString("Date"));
                if (ms >= from && ms < to) m[YearLogic.monthOf(ms, tz)]++;
            }
            return m;
        } catch (Exception e) { return null; }
    }

    // ---- cache (one JSON per year and user)
    private static JSONObject toJson(YearLogic.Result r) throws Exception {
        JSONObject o = new JSONObject();
        o.put("year", r.year).put("mm", r.movieMin).put("sm", r.seriesMin).put("am", r.audioMin).put("mo", r.movies).put("ep", r.episodes).put("so", r.songs);
        o.put("best", r.bestMonth).put("log", r.monthsFromLog);
        o.put("fms", r.firstSongMs).put("bms", r.bingeMs).put("bc", r.bingeCount).put("ac", r.artistCount).put("tas", r.topArtistShare);
        JSONArray hh = new JSONArray();
        for (int v : r.hours) hh.put(v);
        o.put("hours", hh);
        if (r.firstSong != null) o.put("first", stat(r.firstSong));
        if (r.binge != null) o.put("binge", stat(r.binge));
        o.put("dec", stats(r.decades));
        JSONArray m = new JSONArray();
        for (int v : r.months) m.put(v);
        o.put("months", m);
        if (r.topMovie != null) o.put("tm", stat(r.topMovie));
        if (r.topSong != null) o.put("ts", stat(r.topSong));
        if (r.topAlbum != null) o.put("ta", stat(r.topAlbum));
        o.put("series", stats(r.topSeries)).put("artists", stats(r.topArtists)).put("genres", stats(r.genres));
        return o;
    }

    private static JSONArray stats(List<YearLogic.Stat> l) throws Exception {
        JSONArray a = new JSONArray();
        for (YearLogic.Stat s : l) a.put(stat(s));
        return a;
    }

    private static JSONObject stat(YearLogic.Stat s) throws Exception {
        return new JSONObject().put("k", s.key).put("n", s.name).put("s", s.sub).put("v", s.value).put("c", s.count).put("p", s.percent)
                .put("pi", s.picId).put("pt", s.picType).put("pg", s.picTag);
    }

    private static YearLogic.Stat unstat(JSONObject o) {
        if (o == null) return null;
        YearLogic.Stat s = new YearLogic.Stat();
        s.key = o.optString("k", null); s.name = o.optString("n", ""); s.sub = o.isNull("s") ? null : o.optString("s", null);
        s.value = o.optDouble("v"); s.count = o.optInt("c"); s.percent = o.optInt("p");
        s.picId = o.isNull("pi") ? null : o.optString("pi", null); s.picType = o.isNull("pt") ? null : o.optString("pt", null); s.picTag = o.isNull("pg") ? null : o.optString("pg", null);
        return s;
    }

    private static List<YearLogic.Stat> unstats(JSONArray a) {
        List<YearLogic.Stat> l = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) l.add(unstat(a.optJSONObject(i)));
        return l;
    }

    private static YearLogic.Result fromJson(JSONObject o) {
        YearLogic.Result r = new YearLogic.Result();
        r.year = o.optInt("year"); r.movieMin = o.optLong("mm"); r.seriesMin = o.optLong("sm"); r.audioMin = o.optLong("am");
        r.movies = o.optInt("mo"); r.episodes = o.optInt("ep"); r.songs = o.optInt("so");
        r.bestMonth = o.optInt("best", -1); r.monthsFromLog = o.optBoolean("log");
        r.firstSongMs = o.optLong("fms"); r.bingeMs = o.optLong("bms"); r.bingeCount = o.optInt("bc"); r.artistCount = o.optInt("ac"); r.topArtistShare = o.optInt("tas");
        JSONArray hh = o.optJSONArray("hours");
        for (int i = 0; hh != null && i < 24 && i < hh.length(); i++) r.hours[i] = hh.optInt(i);
        r.firstSong = unstat(o.optJSONObject("first")); r.binge = unstat(o.optJSONObject("binge")); r.decades = unstats(o.optJSONArray("dec"));
        JSONArray m = o.optJSONArray("months");
        for (int i = 0; m != null && i < 12 && i < m.length(); i++) r.months[i] = m.optInt(i);
        r.topMovie = unstat(o.optJSONObject("tm")); r.topSong = unstat(o.optJSONObject("ts")); r.topAlbum = unstat(o.optJSONObject("ta"));
        r.topSeries = unstats(o.optJSONArray("series")); r.topArtists = unstats(o.optJSONArray("artists")); r.genres = unstats(o.optJSONArray("genres"));
        return r;
    }
}
