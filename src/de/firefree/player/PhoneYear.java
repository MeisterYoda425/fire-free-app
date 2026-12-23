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
 * The songs of the year play along (ThemeMusic.song). Tap right / left = next / back, hold = pause, swipe down = close, ~7 s per page. The numbers come from YearLogic.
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
    private static final int INTRO = 0, HOURS = 1, FILM = 2, SERIES = 3, CHRONO = 4, BINGE = 5, MUSIC = 6, FIRST = 7, ARTISTS = 8, DECADES = 9, GENRES = 10, MONTH = 11, TYPE = 12, SUMMARY = 13, NOTHING = 14, QUIZ = 15, TRAVEL = 16;

    // ------------------------------------------------------------------ the user's own songs play along
    private static final String MUTE = "pref_year_mute";
    private List<JSONObject> songs = new ArrayList<>(); // of this year, most played first
    private final List<Object[]> taps = new ArrayList<>(); // {View, Runnable} of the shown page
    private final Ico sound;

    private static List<JSONObject> songs(Jf jf, int year, TimeZone tz) throws Exception {
        long from = YearLogic.yearStart(year, tz), to = YearLogic.yearStart(year + 1, tz);
        JSONArray arr = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&Recursive=true&IncludeItemTypes=Audio" + jf.musicScope()
                + "&Filters=IsPlayed&SortBy=PlayCount&SortOrder=Descending&Limit=400&EnableUserData=true&EnableImageTypes=Primary&ImageTypeLimit=1", null, 30000)).optJSONArray("Items");
        List<JSONObject> l = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i), ud = o.optJSONObject("UserData");
            long last = ud == null ? 0 : YearLogic.ms(ud.optString("LastPlayedDate", null));
            if (last >= from && last < to) l.add(o);
        }
        return l;
    }

    private JSONObject songOf(String artist) {
        for (JSONObject o : songs) {
            JSONArray n = o.optJSONArray("Artists");
            if (artist.equals(o.optString("AlbumArtist"))) return o;
            for (int i = 0; n != null && i < n.length(); i++) if (artist.equals(n.optString(i))) return o;
        }
        return null;
    }

    private void play(JSONObject o) {
        if (o != null && !jf.prefs.getBoolean(MUTE, false)) ThemeMusic.song(a, jf, o.optString("Id"), o.optLong("RunTimeTicks") / 10000 * 35 / 100);
    }

    /** The song of the shown page: the first song and the top artist get their own, else the favourites take turns (a new one every other page). */
    private void soundtrack() {
        if (idx < 0 || songs.isEmpty() || destroyed) return;
        int id = pages.get(idx);
        JSONObject o = null;
        if (id == QUIZ) return; // no hint
        if (id == FILM || id == SERIES || id == BINGE) { titleMusic(id == FILM ? res.topMovie : id == BINGE ? res.binge : show(0)); return; }
        if (id == ARTISTS) o = songOf(res.topArtists.get(0).name);
        else if (id == FIRST) for (JSONObject s : songs) if (s.optString("Name").equals(res.firstSong.name)) { o = s; break; }
        play(o != null ? o : songs.get(idx / 2 % Math.min(8, songs.size())));
    }

    // ------------------------------------------------------------------ full-screen posters without text, with the real logo of the title
    private static final java.util.Map<String, String> POSTERS = new java.util.concurrent.ConcurrentHashMap<>();

    /** The best textless poster the server's picture sources know (TMDB, Fanart), else the title's own one. Worker thread. */
    private static String poster(Jf jf, String id) {
        String u = POSTERS.get(id);
        if (u != null) return u;
        u = Jf.img(new Jf.Item(), id, "Primary", null, "maxHeight=1920").url;
        try {
            JSONArray l = new JSONObject(jf.http("GET", "/Items/" + id + "/RemoteImages?type=Primary&includeAllLanguages=true&limit=200", null, 20000)).optJSONArray("Images");
            double best = -1;
            for (int i = 0; l != null && i < l.length(); i++) {
                JSONObject o = l.getJSONObject(i);
                String url = o.optString("Url");
                if (!o.isNull("Language") && !o.optString("Language").isEmpty() || !url.startsWith("https://") || o.optInt("Height") <= o.optInt("Width")) continue;
                double v = (o.optInt("Height") >= 1400 ? 100 : 0) + o.optDouble("CommunityRating", 0);
                if (v > best) { best = v; u = url.replace("/original/", "/w1280/"); } // TMDB: sharp enough for a phone, a fraction of the bytes
            }
        } catch (Exception ignored) {}
        POSTERS.put(id, u);
        return u;
    }

    /** One picture over the whole page, slowly coming closer; the next one fades in over it. Dark only where the text stands. */
    private final class Poster extends FrameLayout {
        private String want;

        Poster() {
            super(a);
            View sh = new View(a);
            sh.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x73000000, 0x00000000, 0x00000000, 0xA6000000, 0xF2000000}));
            addView(sh, new LayoutParams(-1, -1));
        }

        void title(String id) {
            want = id;
            String u = POSTERS.get(id);
            if (u != null) { load(id, u); return; }
            io.execute(() -> { String f = poster(jf, id); ui.post(() -> load(id, f)); });
        }

        void load(String id, String url) {
            want = id;
            Img.get(a, url, b -> {
                if (b == null || destroyed || !id.equals(want)) return;
                android.widget.ImageView v = new android.widget.ImageView(a);
                v.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                v.setImageBitmap(b);
                v.setAlpha(0f);
                addView(v, getChildCount() - 1, new LayoutParams(-1, -1)); // below the shade
                v.animate().alpha(1f).setDuration(600).withEndAction(() -> { while (getChildCount() > 2 && getChildAt(0) != v) removeViewAt(0); }).start();
                ValueAnimator z = ValueAnimator.ofFloat(1f, 1.08f).setDuration(16000);
                z.setInterpolator(new LinearInterpolator());
                z.addUpdateListener(x -> { if (!v.isAttachedToWindow() && v.getAlpha() == 1f) z.cancel(); v.setScaleX((float) x.getAnimatedValue()); v.setScaleY((float) x.getAnimatedValue()); });
                z.start();
            });
        }
    }

    private Poster back;

    /** The title's logo; its name in big letters until it is there or when it has none. */
    private FrameLayout logo(YearLogic.Stat s, boolean ask) {
        FrameLayout f = new FrameLayout(a);
        TextView t = big(s.name, s.name.length() > 18 ? 34 : 44);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        f.addView(t, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        if (!ask) return f;
        Img.get(a, Jf.img(new Jf.Item(), s.picId, "Logo", null, "maxWidth=900").url, b -> {
            if (b == null || destroyed) return;
            android.widget.ImageView v = new android.widget.ImageView(a);
            v.setImageBitmap(b);
            v.setContentDescription(s.name);
            float k = Math.min(Ui.dp(270) / (float) b.getWidth(), Ui.dp(110) / (float) b.getHeight());
            f.removeAllViews();
            f.addView(v, new FrameLayout.LayoutParams(Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), Gravity.BOTTOM));
        });
        return f;
    }

    /** Ranking as a gallery: the first fills the page, a touch on a small picture brings another one, with its music. */
    private LinearLayout gallery(String kick, List<YearLogic.Stat> l, boolean artists) {
        LinearLayout c = col(Gravity.BOTTOM);
        final TextView rank = kicker(kick);
        final FrameLayout name = new FrameLayout(a);
        final TextView line = Ui.text(a, "", 19, Ui.TEXT, Ui.MEDIUM);
        c.addView(rank);
        c.addView(name, new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(12); }});
        c.addView(line, lp(12));
        LinearLayout strip = new LinearLayout(a);
        strip.setClipChildren(false);
        final List<RoundImage> small = new ArrayList<>();
        final boolean[] touched = {false};
        final java.util.function.IntConsumer pick = i -> {
            YearLogic.Stat s = l.get(i);
            JSONObject song = artists ? songOf(s.name) : null;
            JSONArray who = song == null ? null : song.optJSONArray("ArtistItems");
            String artist = who == null || who.length() == 0 ? null : who.optJSONObject(0).optString("Id");
            if (!artists) back.title(s.picId);
            else back.load("a" + i, artist == null ? pic(s, 1200).url : Jf.img(new Jf.Item(), artist, "Primary", null, "maxHeight=1600").url);
            rank.setText((kick + "  ·  Platz " + (i + 1)).toUpperCase(Locale.GERMANY));
            name.removeAllViews();
            name.addView(logo(s, !artists), new FrameLayout.LayoutParams(-1, -2));
            line.setText(artists ? YearLogic.duration(Math.round(s.value)) + "  ·  " + num(s.count) + (s.count == 1 ? " Wiedergabe" : " Wiedergaben") : num(s.count) + (s.count == 1 ? " Folge" : " Folgen"));
            for (View v : new View[] {name, line}) { v.setAlpha(0f); v.setTranslationY(Ui.dp(14)); v.animate().alpha(1f).translationY(0).setDuration(450).setInterpolator(Press.EASE).start(); }
            for (int k = 0; k < small.size(); k++) small.get(k).animate().alpha(k == i ? 1f : .5f).scaleX(k == i ? 1f : .86f).scaleY(k == i ? 1f : .86f).setDuration(250).start();
            if (touched[0]) { if (artists) play(song); else titleMusic(s); }
        };
        int n = l.size(), gap = Ui.dp(10), w = (a.getResources().getDisplayMetrics().widthPixels - Ui.dp(56) - gap * 4) / 5;
        for (int i = 0; i < n; i++) {
            final int at = i;
            RoundImage p = cover(l.get(i), artists ? w / 2f / a.getResources().getDisplayMetrics().density : 8);
            p.setContentDescription(l.get(i).name);
            small.add(p);
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(w, artists ? w : w * 3 / 2);
            if (i > 0) pl.leftMargin = gap;
            strip.addView(p, pl);
            taps.add(new Object[] {p, (Runnable) () -> { touched[0] = true; pick.accept(at); if (timer != null) timer.setCurrentPlayTime(0); }});
        }
        c.addView(strip, new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(26); }});
        final int page = idx;
        for (int i = 0; i < n; i++) { // shows all of them by itself until somebody touches one
            final int at = i;
            Runnable next = () -> { if (!destroyed && idx == page && !touched[0] && name.isAttachedToWindow()) pick.accept(at); };
            if (i == 0) pick.accept(0); else ui.postDelayed(next, i * (long) time(SERIES) / n);
        }
        return c;
    }

    private void titleMusic(YearLogic.Stat s) { if (s.picId != null && !jf.prefs.getBoolean(MUTE, false)) ThemeMusic.title(a, jf, s.picId); }

    /** Numbers like windows: the picture of a title moves inside the letters. */
    private TextView window(TextView t, YearLogic.Stat s) {
        if (s == null || s.picId == null) return t;
        Img.get(a, Jf.img(new Jf.Item(), s.picId, "Backdrop", null, "maxWidth=1280").url, raw -> {
            if (raw == null || destroyed) return;
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(raw.getWidth(), raw.getHeight(), android.graphics.Bitmap.Config.ARGB_8888); // lifted: dark scenes stay readable on black (a colour filter on the text itself is ignored)
            android.graphics.Bitmap soft = raw.getConfig() == android.graphics.Bitmap.Config.HARDWARE ? raw.copy(android.graphics.Bitmap.Config.ARGB_8888, false) : raw;
            android.graphics.Paint lift = new android.graphics.Paint();
            lift.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[] {1.1f, 0, 0, 0, 125, 0, 1.1f, 0, 0, 125, 0, 0, 1.1f, 0, 125, 0, 0, 0, 1, 0}));
            new android.graphics.Canvas(b).drawBitmap(soft, 0, 0, lift);
            android.graphics.BitmapShader sh = new android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.MIRROR, android.graphics.Shader.TileMode.MIRROR);
            android.graphics.Matrix m = new android.graphics.Matrix();
            t.getPaint().setShader(sh);
            ValueAnimator v = ValueAnimator.ofFloat(0f, 1f).setDuration(20000);
            v.setInterpolator(new LinearInterpolator());
            v.addUpdateListener(x -> {
                float k = Math.max(t.getWidth() * 1.35f / b.getWidth(), t.getHeight() * 1.1f / b.getHeight());
                m.setScale(k, k);
                m.postTranslate((t.getWidth() - b.getWidth() * k) * (float) x.getAnimatedValue(), (t.getHeight() - b.getHeight() * k) / 2f);
                sh.setLocalMatrix(m);
                t.invalidate();
                if (destroyed) v.cancel();
            });
            t.addOnAttachStateChangeListener(new OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View x) {}
                @Override public void onViewDetachedFromWindow(View x) { v.cancel(); }
            });
            v.start();
        });
        return t;
    }

    private YearLogic.Stat show(int k) { List<YearLogic.Stat> s = res.topSeries; return s.isEmpty() ? res.topMovie : s.get(k % s.size()); }

    private void muted(boolean m) {
        jf.prefs.edit().putBoolean(MUTE, m).apply();
        sound.setAlpha(m ? .35f : 1f);
        sound.setContentDescription(m ? "Musik an" : "Musik aus");
        if (m) ThemeMusic.stop(); else soundtrack();
    }

    /** Guess the first of `top`; the answer plays. */
    private LinearLayout quiz(String question, List<YearLogic.Stat> top, float radius, java.util.function.Consumer<YearLogic.Stat> answer) {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Rate mal"));
        TextView t = big(question, 32);
        c.addView(t, lp(10));
        List<YearLogic.Stat> l = new ArrayList<>(top.subList(0, Math.min(4, top.size())));
        final YearLogic.Stat right = l.get(0);
        java.util.Collections.shuffle(l);
        final List<LinearLayout> rows = new ArrayList<>();
        for (final YearLogic.Stat s : l) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(16), Ui.dp(8));
            row.setBackground(Ui.box(0x26FFFFFF, 20, 0, 0));
            row.addView(cover(s, radius), new LinearLayout.LayoutParams(Ui.dp(52), Ui.dp(52)));
            TextView n = Ui.text(a, s.name, 19, Ui.TEXT, Ui.BOLD);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            n.setPadding(Ui.dp(14), 0, 0, 0);
            row.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
            rows.add(row);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            rl.topMargin = Ui.dp(rows.size() == 1 ? 24 : 10);
            c.addView(row, rl);
            taps.add(new Object[] {row, (Runnable) () -> {
                if (t.getTag() != null) return;
                t.setTag(true);
                t.setText(s == right ? "Richtig!" : "Knapp daneben: " + right.name);
                for (int i = 0; i < rows.size(); i++) {
                    boolean ok = l.get(i) == right;
                    rows.get(i).animate().alpha(ok ? 1f : .4f).setDuration(250).start();
                    if (ok) { rows.get(i).setBackground(Ui.box(0xFFFFFFFF, 20, 0, 0)); ((TextView) rows.get(i).getChildAt(1)).setTextColor(0xFF000000); }
                }
                answer.accept(right);
                if (timer != null) timer.setCurrentPlayTime(timer.getDuration() - 6000);
            }});
        }
        return c;
    }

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

        sound = new Ico(a, Ico.SOUND, 20);
        LayoutParams sl = new LayoutParams(Ui.dp(44), Ui.dp(44), Gravity.TOP | Gravity.END);
        sl.topMargin = P.top + Ui.dp(18);
        sl.rightMargin = Ui.dp(52);
        addView(sound, sl);
        boolean m = jf.prefs.getBoolean(MUTE, false);
        sound.setAlpha(m ? .35f : 1f);
        sound.setContentDescription(m ? "Musik an" : "Musik aus");

        io.execute(() -> {
            YearLogic.Result r = null;
            try { r = load(); } catch (Throwable ignored) {}
            final YearLogic.Result fr = r;
            ui.post(() -> { if (!destroyed) loaded(fr); });
            try {
                List<JSONObject> l = songs(jf, year, tz);
                ui.post(() -> { if (!destroyed) { songs = l; soundtrack(); } });
            } catch (Throwable ignored) {} // the story also works without music
            if (r == null) return;
            List<YearLogic.Stat> l = new ArrayList<>(r.topSeries); // posters ready before their page comes
            if (r.binge != null) l.add(0, r.binge);
            if (r.topMovie != null) l.add(0, r.topMovie);
            for (YearLogic.Stat s : l) if (s.picId != null && !destroyed) { String u = poster(jf, s.picId); ui.post(() -> { if (!destroyed) Img.get(a, u, b -> {}); }); }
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
            if (r.oldest != null) pages.add(TRAVEL);
            if (YearLogic.chrono(r.hours) != null) pages.add(CHRONO);
            if (r.songs > 0) pages.add(MUSIC);
            if (r.firstSong != null && r.songs >= 3) pages.add(FIRST);
            if (r.topArtists.size() >= 3) pages.add(QUIZ);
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
        back = null;
        taps.clear();
        cur = build(pages.get(i));
        soundtrack();
        stage.addView(cur, new FrameLayout.LayoutParams(-1, -1));
        cur.setAlpha(0f);
        cur.setScaleX(1.05f); cur.setScaleY(1.05f); // the new page settles in while the old one recedes
        cur.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(first ? 800 : 650).setInterpolator(Press.EASE).start();
        if (old != null) old.animate().alpha(0f).scaleX(.95f).scaleY(.95f).setDuration(380).withEndAction(() -> stage.removeView(old)).start();
        reveal(cur);
        close.bringToFront();
        sound.bringToFront();
        bars.bringToFront();
        if (i < pages.size() - 1) {
            final View f = fills.get(i);
            timer = ValueAnimator.ofFloat(0f, 1f).setDuration(time(pages.get(i)));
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

    /** Guessing and trailers need more time. */
    private static int time(int id) { return id == QUIZ || id == SERIES || id == ARTISTS ? 15000 : id == FILM || id == BINGE ? 10000 : PAGE_MS; }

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
        t.setSingleLine(true);
        int digits = num(target).length();
        if (digits > 4) t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, t.getTextSize() * 4.2f / digits); // "18.377" stays on one line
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
            case CHRONO: mood = 0xFF3B5CFF; art = show(1); break;
            case DECADES: mood = 0xFF16A89A; mosaic = covers(); break;
            case GENRES: mood = 0xFFC02E8A; art = show(2); break;
            case QUIZ: mosaic = covers(); break;
            case TYPE: mood = 0xFF7A4DFF; mosaic = covers(); break;
            case MONTH: art = show(3); break;
            default: break;
        }
        boolean full = id == FILM || id == SERIES || id == BINGE || id == ARTISTS || id == TRAVEL;
        Veil veil = new Veil(a, mood);
        if (id == TRAVEL) { // two pictures share the page: the oldest on top, the newest below
            LinearLayout two = new LinearLayout(a);
            two.setOrientation(LinearLayout.VERTICAL);
            for (YearLogic.Stat t : new YearLogic.Stat[] {res.oldest, res.newest}) {
                Poster p = new Poster();
                p.title(t.picId);
                p.setClipChildren(true);
                LinearLayout w = new LinearLayout(a);
                w.setOrientation(LinearLayout.VERTICAL);
                w.setGravity(Gravity.BOTTOM);
                w.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x00000000, 0x33000000, 0xE6000000}));
                w.setPadding(Ui.dp(28), 0, Ui.dp(28), Ui.dp(t == res.newest ? 40 : 18));
                TextView n = big("0", 76);
                w.addView(n);
                n.setText(t.sub); // a year: no counting, no thousands dot
                w.addView(Ui.text(a, t.name, 19, Ui.TEXT, Ui.MEDIUM), lp(2));
                p.addView(w, new FrameLayout.LayoutParams(-1, -1));
                two.addView(p, new LinearLayout.LayoutParams(-1, 0, 1f));
            }
            page.addView(two, new FrameLayout.LayoutParams(-1, -1));
        } else if (full) page.addView(back = new Poster(), new FrameLayout.LayoutParams(-1, -1));
        else page.addView(veil, new FrameLayout.LayoutParams(-1, -1));
        if (!full && art != null && art.picId != null) veil.load(pic(art, 400).url);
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
            case SERIES: c = gallery("Deine Serien", res.topSeries, false); break;
            case CHRONO: c = chrono(); break;
            case BINGE: c = binge(); break;
            case MUSIC: c = music(); break;
            case FIRST: c = first(); break;
            case QUIZ: c = quiz("Wen hast du am meisten gehört?", res.topArtists, 26, s -> play(songOf(s.name))); break;
            case ARTISTS: c = gallery("Deine Künstler", res.topArtists, true); break;
            case DECADES: c = decades(); break;
            case GENRES: c = genres(); break;
            case MONTH: c = month(); break;
            case TRAVEL: c = travel(); break;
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
        c.addView(window(big(String.valueOf(year), 128), show(0)), lp(0));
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
        window(n, show(1));
        countUp(n, hrs ? Math.round(min / 60.0) : min, "");
        c.addView(Ui.text(a, hrs ? "Stunden Filme und Serien" : "Minuten Filme und Serien", 24, Ui.TEXT, Ui.MEDIUM), lp(0));
        c.addView(Ui.text(a, YearLogic.compareVideo(min), 17, 0xFFFFB38F, Ui.REGULAR), lp(16));
        c.addView(Ui.text(a, "Geschätzt  ·  " + num(res.movies) + (res.movies == 1 ? " Film" : " Filme") + "  ·  " + num(res.episodes) + (res.episodes == 1 ? " Folge" : " Folgen"), 14, Ui.TEXT2, Ui.REGULAR), lp(10));
        return c;
    }

    private LinearLayout film() {
        LinearLayout c = col(Gravity.BOTTOM);
        back.title(res.topMovie.picId);
        c.addView(kicker("Dein Film des Jahres"));
        c.addView(logo(res.topMovie, true), new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(12); }});
        c.addView(Ui.text(a, res.topMovie.count > 1 ? "Den hast du mehrfach gesehen." : "Kein Film lief bei dir öfter.", 19, Ui.TEXT, Ui.MEDIUM), lp(14));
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
        back.title(res.binge.picId);
        c.addView(kicker("Dein längster Tag  ·  " + YearLogic.dayLabel(res.bingeMs, tz)));
        TextView n = big("0", 140);
        c.addView(n, lp(6));
        countUp(n, res.bingeCount, "");
        c.addView(Ui.text(a, "Folgen an einem Tag", 24, Ui.TEXT, Ui.MEDIUM), lp(0));
        c.addView(logo(res.binge, true), new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(22); }});
        return c;
    }

    private LinearLayout music() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Du hast gehört"));
        TextView n = big("0", 108);
        c.addView(n, lp(6));
        window(n, res.topMovie != null ? res.topMovie : show(0));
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

    /** The year as a wall: every month wears the picture of what it belonged to, the strongest one glows. */
    private LinearLayout month() {
        LinearLayout c = col(Gravity.BOTTOM);
        c.addView(kicker("Deine Monate"));
        c.addView(big("Am meisten im " + YearLogic.MONTHS[res.bestMonth], 34), lp(8));
        int gap = Ui.dp(8), w = (a.getResources().getDisplayMetrics().widthPixels - Ui.dp(56) - gap * 3) / 4;
        for (int row = 0; row < 3; row++) {
            LinearLayout l = new LinearLayout(a);
            for (int k = 0; k < 4; k++) {
                final int m = row * 4 + k;
                YearLogic.Stat f = res.faces[m];
                FrameLayout t = new FrameLayout(a);
                RoundImage p = cover(f, 10);
                t.setBackground(Ui.box(0x14FFFFFF, 10, 0, 0));
                t.addView(p, new FrameLayout.LayoutParams(-1, -1));
                View sh = new View(a);
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x00000000, 0x00000000, 0xD9000000});
                g.setCornerRadius(Ui.dp(10));
                sh.setBackground(g);
                t.addView(sh, new FrameLayout.LayoutParams(-1, -1));
                TextView n = Ui.text(a, YearLogic.MONTHS[m].substring(0, 3), 13, Ui.TEXT, Ui.BOLD);
                n.setPadding(Ui.dp(8), 0, 0, Ui.dp(6));
                t.addView(n, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM));
                t.setContentDescription(YearLogic.MONTHS[m] + (f == null ? "" : ": " + f.name));
                float end = f == null ? .35f : m == res.bestMonth ? 1f : .8f;
                t.setAlpha(0f); t.setScaleX(.8f); t.setScaleY(.8f);
                t.animate().alpha(end).scaleX(m == res.bestMonth ? 1.05f : 1f).scaleY(m == res.bestMonth ? 1.05f : 1f).setStartDelay(150 + m * 70L).setDuration(420).setInterpolator(Press.EASE).start();
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(w, w * 4 / 3);
                if (k > 0) tl.leftMargin = gap;
                l.addView(t, tl);
            }
            l.setClipChildren(false);
            c.addView(l, new LinearLayout.LayoutParams(-1, -2) {{ topMargin = Ui.dp(10); }});
        }
        c.setClipChildren(false);
        return c;
    }

    private LinearLayout travel() {
        LinearLayout c = col(Gravity.TOP);
        c.setPadding(c.getPaddingLeft(), Ui.dp(112), c.getPaddingRight(), 0);
        c.addView(kicker("Deine Zeitreise"));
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
        LinearLayout two = new LinearLayout(a);
        two.addView(b, new LinearLayout.LayoutParams(0, -1, 1f));
        TextView mix = Ui.text(a, "Als Mix hören", 16, Ui.TEXT, Ui.BOLD);
        mix.setGravity(Gravity.CENTER);
        mix.setBackground(Ui.box(0x33FFFFFF, 24, 0, 0));
        if (!songs.isEmpty()) {
            two.addView(mix, new LinearLayout.LayoutParams(0, -1, 1f) {{ leftMargin = Ui.dp(10); }});
            taps.add(new Object[] {mix, (Runnable) () -> {
                List<AudioPlayer.Track> t = new ArrayList<>();
                for (JSONObject o : songs.subList(0, Math.min(50, songs.size()))) t.add(AudioPlayer.Track.of(o));
                ThemeMusic.stop();
                AudioPlayer.get(a, jf).playList(t, 0, false);
                dismiss();
            }});
        }
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Math.round(w), Ui.dp(48));
        bl.topMargin = Ui.dp(16);
        c.addView(two, bl);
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
                if (hit(sound, e, 4)) { muted(!jf.prefs.getBoolean(MUTE, false)); return true; }
                for (Object[] t : taps) if (hit((View) t[0], e, 4)) { ((Runnable) t[1]).run(); return true; }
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
    @Override void pause() { setPaused(true); ThemeMusic.leave(); }
    @Override void resume() { if (!hold && !drag) setPaused(false); soundtrack(); }
    @Override void destroy() {
        destroyed = true;
        ThemeMusic.leave();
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
        String key = "yearv4_" + year + "_" + jf.user();
        String cached = jf.prefs.getString(key, null);
        if (cached != null && System.currentTimeMillis() - jf.prefs.getLong(key + "_t", 0) < CACHE_MS) {
            try { return fromJson(new JSONObject(cached)); } catch (Exception ignored) { /* recompute */ }
        }
        List<YearLogic.Rec> recs = keep(a, jf, year, fetch(jf, year, tz));
        YearLogic.Result r = YearLogic.compute(recs, year, tz, null) /* activity log skipped: it counts every start of every user, not distinct items */;
        jf.prefs.edit().putString(key, toJson(r).toString()).putLong(key + "_t", System.currentTimeMillis()).apply();
        return r;
    }

    /** Adds what this device saw earlier of that year and stores the union. */
    private static synchronized List<YearLogic.Rec> keep(android.content.Context c, Jf jf, int year, List<YearLogic.Rec> live) {
        File f = new File(c.getFilesDir(), "year_" + year + "_" + jf.user() + ".json"), tmp = new File(f.getPath() + ".tmp");
        List<YearLogic.Rec> kept = new ArrayList<>();
        try {
            if (f.exists()) {
                JSONArray l = new JSONArray(new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8"));
                for (int i = 0; i < l.length(); i++) kept.add(unrec(l.getJSONObject(i)));
            }
            List<YearLogic.Rec> all = YearLogic.merge(live, kept);
            JSONArray out = new JSONArray();
            for (YearLogic.Rec r : all) out.put(rec(r));
            java.nio.file.Files.write(tmp.toPath(), out.toString().getBytes("UTF-8"));
            tmp.renameTo(f);
            return all;
        } catch (Exception e) { return live; }
    }

    private static JSONObject rec(YearLogic.Rec r) throws Exception {
        return new JSONObject().put("t", r.type).put("i", r.id).put("n", r.name).put("s", r.series).put("si", r.seriesId).put("a", r.artist).put("al", r.album).put("ai", r.albumId)
                .put("g", new JSONArray(r.genres)).put("m", r.runMin).put("p", r.plays).put("l", r.lastMs).put("y", r.prodYear).put("pi", r.picId).put("pt", r.picType).put("pg", r.picTag);
    }

    private static YearLogic.Rec unrec(JSONObject o) throws Exception {
        YearLogic.Rec r = new YearLogic.Rec();
        r.type = o.getString("t"); r.id = o.getString("i"); r.name = o.optString("n", null); r.series = o.optString("s", null); r.seriesId = o.optString("si", null);
        r.artist = o.optString("a", null); r.album = o.optString("al", null); r.albumId = o.optString("ai", null);
        JSONArray g = o.optJSONArray("g");
        for (int i = 0; g != null && i < g.length(); i++) r.genres.add(g.getString(i));
        r.runMin = o.optLong("m"); r.plays = o.optInt("p", 1); r.lastMs = o.optLong("l"); r.prodYear = o.optInt("y");
        r.picId = o.optString("pi", null); r.picType = o.optString("pt", null); r.picTag = o.optString("pg", null);
        return r;
    }

    /** Once a day around the turn of the year: secures the year's titles before January overwrites their dates. */
    static void secure(PhoneActivity a) {
        String day = new java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new java.util.Date());
        Calendar now = Calendar.getInstance();
        if (day.equals(a.jf.prefs.getString("year_day", ""))) return;
        new Thread(() -> {
            try {
                int y = YearLogic.showYear(now);
                keep(a.getApplicationContext(), a.jf, y, fetch(a.jf, y, now.getTimeZone()));
                a.jf.prefs.edit().putString("year_day", day).apply();
            } catch (Exception ignored) {} // offline: the next start tries again
        }, "year").start();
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
        if (r.oldest != null) o.put("old", stat(r.oldest)).put("new", stat(r.newest));
        JSONArray fc = new JSONArray();
        for (YearLogic.Stat f : r.faces) fc.put(f == null ? JSONObject.NULL : stat(f));
        o.put("faces", fc);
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
        r.firstSong = unstat(o.optJSONObject("first")); r.binge = unstat(o.optJSONObject("binge")); r.oldest = unstat(o.optJSONObject("old")); r.newest = unstat(o.optJSONObject("new"));
        JSONArray fc = o.optJSONArray("faces");
        for (int i = 0; fc != null && i < 12; i++) r.faces[i] = unstat(fc.optJSONObject(i));
        r.decades = unstats(o.optJSONArray("dec"));
        JSONArray m = o.optJSONArray("months");
        for (int i = 0; m != null && i < 12 && i < m.length(); i++) r.months[i] = m.optInt(i);
        r.topMovie = unstat(o.optJSONObject("tm")); r.topSong = unstat(o.optJSONObject("ts")); r.topAlbum = unstat(o.optJSONObject("ta"));
        r.topSeries = unstats(o.optJSONArray("series")); r.topArtists = unstats(o.optJSONArray("artists")); r.genres = unstats(o.optJSONArray("genres"));
        return r;
    }
}
