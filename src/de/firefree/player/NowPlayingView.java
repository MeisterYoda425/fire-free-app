package de.firefree.player;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * "Läuft gerade" (preview frame "Fernseher · Läuft gerade"): cover-colored background, large cover, title block with quality chips,
 * seek bar, transport row, and on the right the tabs Liedtext / Visualizer / Warteschlange / Info. For an audiobook the tabs are
 * Kapitel / Info and the outer transport buttons jump back / forward by the configured seconds.
 * Keys: ctl row (LEFT/RIGHT, UP to the seek bar), seek bar (LEFT/RIGHT seeks, UP to the tabs), tabs (LEFT/RIGHT switch, DOWN to the
 * list or the transport row), list (UP/DOWN, OK plays that entry). BACK closes.
 */
final class NowPlayingView extends Screen implements AudioPlayer.Listener {
    private static final Set<String> NO_WORDS = java.util.Collections.synchronizedSet(new HashSet<String>());
    private static final ExecutorService WORDS = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-words"); t.setDaemon(true); return t; });
    /** Word timing: after 3 failed requests in a row the sweep is skipped for 10 minutes, then it tries again. */
    private static int wordFails;
    private static volatile long wordsRetryAt;

    /** Left column: the cover is centred in it; the texts, buttons and pills use its whole width. */
    private static final int COL = 292, COVER = 200;
    /** The page that opens "Zum Album / Künstler" (set by the MusicView that shows this screen). */
    AlbumView.Host host;
    private final Activity act;
    private final Jf jf;
    private final AudioPlayer ap;
    private final MusicApi api;
    private final Runnable onClose;
    Runnable beforeNav; // closes this page on the way to another one
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-np-net"); t.setDaemon(true); return t; });

    private final Bg bg;
    private final RoundImage cover;
    private final TextView title, artist, album, tcur, ttot;
    private final LinearLayout chips;
    private final Seek seek;
    private final Ico shuffle, prev, next, repeat;
    private final Ico playBtn;
    private final List<View> ctl = new ArrayList<>(), tabs = new ArrayList<>(), list = new ArrayList<>();
    private final FrameLayout panes;
    private final LyricsView lyr;
    private final TextView lyrMsg, vizMsg;
    private final VizView viz;
    private final SoftScroll qScroll, infoScroll;
    private final LinearLayout qList, infoList;
    private int tab = 0, accent = 0xFF7A3A6E, shownSec = -1;
    private boolean resumed, destroyed, backDown, book;
    private String trackId = "", lyricsFor = "";
    private Lyrics lyrics, trans; // trans: the translation on screen instead of `lyrics`, or null
    /** Lyrics offset of the playing track (ms, + = text earlier), pref "lyr_off_<id>". */
    private long lyricOffsetMs;
    private final String[] names = new String[4];

    NowPlayingView(Activity a, Jf jf, AudioPlayer ap, MusicApi api, Runnable onClose) {
        super(a);
        act = a;
        this.jf = jf;
        this.ap = ap;
        this.api = api;
        this.onClose = onClose;
        setClipChildren(false);

        bg = new Bg(a); // fills the whole page itself: a background colour here would be one more full-screen layer
        addView(bg, new LayoutParams(-1, -1));
        mvView = new MusicVideoView(a, jf); // the song's music video behind everything, in place of the blurred cover (pill "Musikvideo")
        addView(mvView, new LayoutParams(-1, -1));
        cover = new RoundImage(a, Ui.dp(Dim.R_PANEL));
        LayoutParams cp = new LayoutParams(Ui.dp(COVER), Ui.dp(COVER));
        cp.leftMargin = Ui.dp(Dim.EDGE + (COL - COVER) / 2);
        cp.topMargin = Ui.dp(Dim.S3);
        addView(cover, cp);

        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setClipChildren(false);
        LayoutParams ip = new LayoutParams(Ui.dp(COL), -2);
        ip.leftMargin = Ui.dp(Dim.EDGE);
        ip.topMargin = Ui.dp(Dim.S3 + COVER + Dim.S1H);
        addView(info, ip);
        title = MusicUi.text(a, "", Dim.T_EPISODE, Ui.TEXT, Ui.BOLD);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE); // long titles scroll through instead of "I Don't Want To B…"
        title.setMarqueeRepeatLimit(-1);
        title.setHorizontalFadingEdgeEnabled(true);
        title.setSelected(true); // marquee runs without focus
        info.addView(title, new LinearLayout.LayoutParams(-1, -2));
        artist = MusicUi.text(a, "", Dim.T_LEAD, 0xFFD0D0D6, Ui.REGULAR);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(Dim.NUDGE);
        info.addView(artist, al);
        album = MusicUi.text(a, "", Dim.T_META, Dim.INK3, Ui.REGULAR);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = Ui.dp(Dim.S0);
        info.addView(album, bl);
        chips = new LinearLayout(a);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams chl = new LinearLayout.LayoutParams(-1, -2);
        chl.topMargin = Ui.dp(Dim.S1);
        info.addView(chips, chl);
        seek = new Seek(a);
        seek.setFocusable(true);
        seek.setClickable(true);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S2));
        sl.topMargin = Ui.dp(Dim.S1);
        info.addView(seek, sl);
        LinearLayout times = new LinearLayout(a);
        times.setOrientation(LinearLayout.HORIZONTAL);
        tcur = Ui.text(a, "0:00", Dim.T_META, 0xFFB0B0B0, Ui.REGULAR);
        ttot = Ui.text(a, "0:00", Dim.T_META, 0xFFB0B0B0, Ui.REGULAR);
        ttot.setGravity(Gravity.END);
        times.addView(tcur, new LinearLayout.LayoutParams(0, -2, 1f));
        liveTag = Ui.text(a, "LIVE", Dim.T_CAPTION, 0xFF000000, Ui.BOLD); // radio: a pill instead of bar and times
        liveTag.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.HAIR), Ui.dp(Dim.S1), Ui.dp(Dim.HAIR));
        liveTag.setBackground(Ui.box(0xFFFFFFFF, Dim.R_TAG, 0, 0));
        liveTag.setVisibility(GONE);
        times.addView(liveTag, new LinearLayout.LayoutParams(-2, -2));
        times.addView(ttot, new LinearLayout.LayoutParams(0, -2, 1f));
        info.addView(times, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTA + Dim.S1));
        rl.topMargin = Ui.dp(Dim.S1);
        info.addView(row, rl);
        shuffle = ctlIcon(Ico.SHUFFLE, Dim.ICON_CTA);
        prev = ctlIcon(Ico.PREV, Dim.ICON_CTA);
        next = ctlIcon(Ico.NEXT, Dim.ICON_CTA);
        repeat = ctlIcon(Ico.REPEAT, Dim.ICON_CTA);
        playBtn = new Ico(a, Ico.PAUSE, Dim.ICON_CTA);
        playBtn.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        playBtn.setColor(0xFF000000);
        Focus.make(playBtn, (Dim.CTA + Dim.S1) / 2f);
        for (View v : new View[] {shuffle, prev, playBtn, next, repeat}) {
            FrameLayout cell = new FrameLayout(a);
            cell.setClipChildren(false);
            boolean big = v == playBtn;
            cell.addView(v, new FrameLayout.LayoutParams(Ui.dp(big ? Dim.CTA + Dim.S1 : Dim.CTRL), Ui.dp(big ? Dim.CTA + Dim.S1 : Dim.CTRL), Gravity.CENTER));
            row.addView(cell, new LinearLayout.LayoutParams(0, -1, big ? 1.3f : 1f));
            ctl.add(v);
        }
        Press.click(shuffle, Focus.SCALE, .94f, () -> { if (book || pod) ap.skipBy(-ap.bookSec() * 1000L); else ap.cycleShuffle(s -> android.widget.Toast.makeText(getContext(), s, android.widget.Toast.LENGTH_SHORT).show()); });
        Press.click(prev, Focus.SCALE, .94f, ap::prev);
        Press.click(playBtn, Focus.SCALE, .94f, ap::toggle);
        Press.click(next, Focus.SCALE, .94f, ap::next);
        Press.click(repeat, Focus.SCALE, .94f, () -> { if (book || pod) ap.skipBy(ap.bookSec() * 1000L); else ap.cycleRepeat(); });
        seek.setOnClickListener(v -> ap.toggle());

        // ---- one quiet row under the controls: favourite, music video, "···" (tempo, sound, timer, offset and the track menu)
        ex = new LinearLayout(a);
        ex.setOrientation(LinearLayout.HORIZONTAL);
        ex.setGravity(Gravity.CENTER);
        ex.setClipChildren(false);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTRL));
        el.topMargin = Ui.dp(Dim.S2);
        info.addView(ex, el);
        heart = roundBtn(IconView.HEART, () -> { AudioPlayer.Track c = ap.current(); if (c != null && !c.isExternal()) PhoneFav.toggle(act, jf, c); });
        mvBtn = pill(ex, "Musikvideo", () -> { // Spotify-like, only if the library has one
            // the video with its own sound in the full player (song paused); the muted background video stays for "Cover"
            if (mvView.on()) mvView.stop();
            else if (mv != null) { ap.pause(); PlayerActivity.play(getContext(), mv.id, 0); return; }
            mvBtn.setText(mvView.on() ? "Cover" : "Musikvideo");
        });
        more = roundBtn(IconView.DOTS, this::moreMenu);
        mvBtn.setVisibility(GONE);

        // ---- right side: tabs and panes
        FrameLayout rc = new FrameLayout(a);
        rc.setClipChildren(false);
        LayoutParams rp = new LayoutParams(-1, -1);
        rp.leftMargin = Ui.dp(Dim.EDGE + COL + Dim.S3);
        rp.rightMargin = Ui.dp(Dim.EDGE);
        addView(rc, rp);
        panes = new FrameLayout(a);
        rc.addView(panes, new LayoutParams(-1, -1));
        lyr = new LyricsView(a, lyricSize());
        lyr.words = jf.prefs.getBoolean("lyricWords", true);
        lyr.setClock(new LyricsView.Clock() {
            @Override public long ms() { return ap.smoothPositionMs() + lyricOffsetMs; }
            @Override public boolean live() { return ap.playing(); }
        });
        lyr.setTv(true); // LCD TV: pure white sung line with glow, everything else small and dim
        lineLoop = new LineLoop(ap, lyr, () -> lyricOffsetMs, m -> android.widget.Toast.makeText(a, m, android.widget.Toast.LENGTH_SHORT).show());
        lyr.onSeek = ms -> { lineLoop.stop(); ap.seekTo(Math.max(0, ms - lyricOffsetMs)); };
        lyr.setVisibility(GONE);
        LayoutParams lyp = new LayoutParams(-1, -1);
        lyp.topMargin = Ui.dp(Dim.S3 + Dim.CTRL + Dim.S1); // starts below the tab row: lines fade out there instead of sliding under the tabs
        panes.addView(lyr, lyp);
        lyrMsg = Ui.text(a, "", Dim.T_BODY, Dim.INK3, Ui.REGULAR);
        Spinner.onLoadingText(lyrMsg);
        lyrMsg.setGravity(Gravity.CENTER);
        panes.addView(lyrMsg, new LayoutParams(-2, -2, Gravity.CENTER));
        viz = new VizView(a, ap);
        viz.setVisibility(GONE);
        LayoutParams vp = new LayoutParams(-1, -1);
        vp.topMargin = Ui.dp(PANE_TOP);
        vp.bottomMargin = Ui.dp(Dim.CTRL);
        panes.addView(viz, vp);
        vizMsg = Ui.text(a, "Der Visualizer ist ausgeschaltet.", Dim.T_BODY, Dim.INK3, Ui.REGULAR);
        vizMsg.setVisibility(GONE);
        panes.addView(vizMsg, new LayoutParams(-2, -2, Gravity.CENTER));
        qScroll = pane(a);
        qList = new LinearLayout(a);
        qList.setOrientation(LinearLayout.VERTICAL);
        qScroll.addView(qList, new FrameLayout.LayoutParams(-1, -2));
        infoScroll = pane(a);
        infoList = new LinearLayout(a);
        infoList.setOrientation(LinearLayout.VERTICAL);
        infoScroll.addView(infoList, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout tabRow = new LinearLayout(a);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setClipChildren(false);
        LayoutParams tp = new LayoutParams(-2, Ui.dp(Dim.CTRL), Gravity.TOP | Gravity.START);
        tp.topMargin = Ui.dp(Dim.S3);
        rc.addView(tabRow, tp);
        tabRow.setTag("tabs");
        tabsRow = tabRow;

        ap.addListener(this);
        bind(true);
    }

    private TextView liveTag;
    private boolean ext, live, pod; // radio / podcast in the one player
    private final List<View> extra = new ArrayList<>();
    private LinearLayout ex;
    private IconView heart, more;
    private final PhoneFav.Listener favL = id -> paintHeart();
    private LineLoop lineLoop;
    private boolean okDown, okLong; // OK on a line: short jumps there, held repeats it
    private boolean lyrBrowse;

    private IconView roundBtn(int kind, Runnable r) {
        IconView v = new IconView(act, kind, Dim.ICON);
        v.setBackground(Glass.circle());
        Focus.make(v, Dim.CTRL / 2f);
        Press.click(v, Focus.SCALE, .94f, r);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL));
        lp.leftMargin = lp.rightMargin = Ui.dp(Dim.S1 / 2f); // half on each side: with hidden neighbours (radio) the rest stays centred
        ex.addView(v, lp);
        extra.add(v);
        return v;
    }

    private void paintHeart() {
        AudioPlayer.Track c = ap.current();
        boolean fav = c != null && !c.isExternal() && PhoneFav.is(c);
        heart.setFilled(fav);
        heart.setColor(fav ? 0xFF1ED760 : 0xFFF0F0F2);
    }

    /** Songs kept from the radio: OK searches for one or takes it off the list. */
    private void keptSongs() {
        List<Overlays.Row> rows = new ArrayList<>();
        for (String s : RadioPlayer.kept(jf)) rows.add(new Overlays.Row(s, null, () -> {
            List<Overlays.Row> o = new ArrayList<>();
            o.add(Overlays.Row.head(s));
            o.add(new Overlays.Row("In Fire Free suchen", null, () -> host.nav().searchFor(s)));
            o.add(new Overlays.Row("Aus der Liste entfernen", null, () -> RadioPlayer.keep(jf, s, false)));
            host.nav().showOverlay(Overlays.menu(act, host.nav(), o, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
        }));
        host.nav().showOverlay(Overlays.menu(act, host.nav(), rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
    }

    /** "···": tempo, sound, sleep timer, lyrics offset, then the track menu (next, queue, album, artist, favourite, playlist, radio). */
    private void moreMenu() {
        AudioPlayer.Track t = ap.current();
        if (t == null || host == null || host.nav() == null) return;
        List<Overlays.Row> rows = new ArrayList<>();
        int m = ap.sleepMode();
        if (!live) rows.add(new Overlays.Row("Tempo · " + AudioPanels.speedText(ap.speed()), null, () -> AudioPanels.tvSpeed(act, ap)));
        rows.add(new Overlays.Row("Klang", null, () -> AudioPanels.tvSound(act, ap)));
        rows.add(new Overlays.Row(m == 0 ? "Schlaftimer" : m == 1 ? "Schlaftimer · " + AudioLogic.clock(ap.sleepLeftMs() + 999) : "Schlaftimer · Ende des Titels", null, () -> AudioPanels.tvSleep(act, ap)));
        if (book || ext) { // audiobooks, radio, podcasts: no song actions
            if (live) {
                List<String> kept = RadioPlayer.kept(jf);
                if (!kept.isEmpty()) rows.add(0, new Overlays.Row("Gemerkte Lieder", String.valueOf(kept.size()), this::keptSongs));
                if (t.title != null && !t.title.isEmpty() && !t.title.equals(t.artist)) rows.add(0, new Overlays.Row("Lied merken", null, () -> {
                    RadioPlayer.keep(jf, t.title, true);
                    android.widget.Toast.makeText(act, "Lied gemerkt", android.widget.Toast.LENGTH_SHORT).show();
                }));
            }
            rows.add(0, Overlays.Row.head(t.title));
            host.nav().showOverlay(Overlays.menu(act, host.nav(), rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H));
            return;
        }
        if (lyrics != null) rows.add(new Overlays.Row(trans == null ? "Liedtext übersetzen" : "Originaltext zeigen", null, this::translate));
        rows.add(new Overlays.Row("Liedtext-Versatz", null, this::offsetPanel));
        rows.add(0, new Overlays.Row("Karaoke", null, () -> ui.post(() -> karaoke(true)))); // after the menu has closed and given the focus back
        rows.add(new Overlays.Row("Auf Handy weiter", null, () -> Handoff.musicToPhone(act, host.nav(), jf, ap)));
        rows.add(new Overlays.Row("Vom Handy übernehmen", null, () -> Handoff.pullToTv(act, host.nav(), jf)));
        AlbumView.trackMenu(act, jf, host, t, rows, beforeNav);
    }

    /** OK held on a queue row: move it up / remove it, plus the track menu. */
    private void rowMenu(AudioPlayer.Track t, int itemIdx, boolean current) {
        if (host == null) return;
        List<Overlays.Row> ex = new ArrayList<>();
        final int pos = ap.q.upcoming().indexOf(itemIdx);
        if (!current && pos > 0) ex.add(new Overlays.Row("An den Anfang der Warteschlange", null, () -> ap.move(pos, 0)));
        if (!current && pos >= 0) ex.add(new Overlays.Row("Aus der Warteschlange entfernen", null, () -> ap.remove(itemIdx)));
        if (ap.q.inOrder().stream().anyMatch(x -> !x.isExternal())) ex.add(new Overlays.Row("Warteschlange als Playlist speichern", null, () -> {
            List<String> ids = new ArrayList<>();
            for (AudioPlayer.Track x : ap.q.inOrder()) if (!x.isExternal()) ids.add(x.id());
            AlbumView.pickPlaylist(act, jf, host.nav(), ids);
        }));
        AlbumView.trackMenu(act, jf, host, t, ex, beforeNav);
    }

    private TextView mvBtn;
    private MusicVideoView mvView;
    private String mvFor;
    private Jf.Item mv;

    /** Looks up the playing song's music video once per track; the pill appears only if there is one. */
    private void checkVideo(AudioPlayer.Track t) {
        final String key = t.id();
        if (key.equals(mvFor)) return;
        mvFor = key;
        mv = null;
        if (mvBtn.hasFocus()) more.requestFocus();
        mvView.stop();
        mvBtn.setText("Musikvideo");
        mvBtn.setVisibility(GONE);
        if (book || ext) return;
        final String title = t.title, artist = t.artist;
        new Thread(() -> {
            Jf.Item v = null;
            try { v = jf.musicVideoFor(title, artist); } catch (Exception ignored) {}
            android.util.Log.i("ffmusicvideo", v != null ? "found for this song" : "none for this song");
            final Jf.Item f = v;
            post(() -> { if (destroyed || f == null || !key.equals(mvFor)) return; mv = f; mvBtn.setVisibility(VISIBLE); MusicVideoView.prefetch(jf, f.id, false); });
        }, "ff-musicvideo").start();
    }

    private TextView pill(LinearLayout row, String s, Runnable r) {
        TextView t = Ui.text(act, s, Dim.T_META, 0xFFF0F0F2, Ui.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true); // "Versatz" never wraps onto two lines
        t.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(Ui.box(0x1FFFFFFF, Dim.CTRL / 2f, 0, 0));
        t.setOnFocusChangeListener((v, f) -> v.setBackground(Ui.box(f && Focus.kb ? 0x4DFFFFFF : 0x1FFFFFFF, Dim.CTRL / 2f, 0, 0)));
        Press.click(t, Focus.SCALE, .95f, r);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL - Dim.S0));
        lp.leftMargin = lp.rightMargin = Ui.dp(Dim.S1 / 2f);
        row.addView(t, lp);
        extra.add(t);
        return t;
    }

    private void paintExtra() {
        heart.setVisibility(book || ext ? GONE : VISIBLE);
        if (!book && !ext) paintHeart();
        if ((book || ext) && heart.isFocused()) more.requestFocus();
    }

    /** TV: shift the lyrics against the music in 0.5-s steps (kept per track). */
    private void offsetPanel() {
        List<AudioPanels.Item> l = new ArrayList<>();
        l.add(new AudioPanels.Item("Liedtext-Versatz", () -> lyricOffsetMs == 0 ? "0,0 s" : (lyricOffsetMs > 0 ? "+" : "−") + String.format(java.util.Locale.GERMAN, "%.1f s", Math.abs(lyricOffsetMs) / 1000f),
                d -> setOffset(lyricOffsetMs + d * 500), () -> setOffset(0)));
        AudioPanels.tvPanel(act, "Liedtext", l);
    }

    private void setOffset(long ms) {
        lyricOffsetMs = Math.max(-10_000, Math.min(10_000, ms));
        if (lyricOffsetMs == 0) jf.prefs.edit().remove("lyr_off_" + trackId).apply();
        else jf.prefs.edit().putLong("lyr_off_" + trackId, lyricOffsetMs).apply();
        lyr.kick();
    }

    /** Room above the lists and the visualizer: the tab row. */
    private static final int PANE_TOP = Dim.S4 + Dim.CTRL;
    private LinearLayout tabsRow;

    private SoftScroll pane(Activity a) {
        SoftScroll s = new SoftScroll(a);
        s.setVerticalScrollBarEnabled(false);
        s.setOverScrollMode(OVER_SCROLL_NEVER);
        s.setClipToPadding(false);
        s.setPadding(0, Ui.dp(PANE_TOP), 0, Ui.dp(Dim.CTRL));
        s.setVisibility(GONE);
        panes.addView(s, new LayoutParams(-1, -1));
        return s;
    }

    private Ico ctlIcon(int kind, float dp) {
        Ico v = new Ico(act, kind, dp);
        v.setColor(0xFFF0F0F2);
        Focus.make(v, Dim.CTRL / 2f);
        return v;
    }

    private float lyricSize() { int s = jf.prefs.getInt("lyricSize", 1); return s == 0 ? Dim.T_ROW : s == 2 ? Dim.T_PAGE : Dim.T_EPISODE; }

    // ------------------------------------------------------------------ lifecycle
    @Override void resume() {
        resumed = true;
        ap.addListener(this);
        PhoneFav.add(favL);
        changed(AudioPlayer.TRACK | AudioPlayer.STATE | AudioPlayer.QUEUE); // catch up with what happened while paused
        ui.removeCallbacks(clock);
        ui.post(clock);
        viz.run(karaoke == null && tab == vizTab() && ap.playing());
    }

    @Override void pause() {
        resumed = false;
        ap.removeListener(this); // nothing to show while paused: no redraws in the background
        PhoneFav.remove(favL);
        ui.removeCallbacks(clock);
        viz.run(false);
    }

    @Override void destroy() {
        destroyed = true;
        mvView.stop();
        ap.removeListener(this);
        PhoneFav.remove(favL);
        ui.removeCallbacksAndMessages(null);
        viz.run(false);
        io.shutdownNow();
        lyr.set(null);
    }

    void focusDefault() { playBtn.requestFocus(); }
    @Override void restoreFocus() { if (act.getCurrentFocus() == null || !act.getCurrentFocus().isShown()) focusDefault(); }

    @Override public void changed(int what) {
        if (destroyed) return;
        String before = trackId;
        if ((what & AudioPlayer.TRACK) != 0) bind(false); // builds the list itself when the track changed
        if ((what & AudioPlayer.QUEUE) != 0 && paneOf(tab) == qScroll && java.util.Objects.equals(before, trackId)) buildList();
        paintPlay();
        viz.run(karaoke == null && resumed && tab == vizTab() && ap.playing());
        if ((what & AudioPlayer.STATE) != 0) tick(true);
    }

    private int vizTab() { return book ? -1 : ext ? 0 : 1; }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed) return;
            tick(false);
            ui.postDelayed(this, 100); // the lyrics run on their own frame loop (LyricsView.setClock)
        }
    };

    private void tick(boolean force) {
        if (live) return; // radio: no position, no length
        long pos = ap.positionMs(), dur = ap.durationMs();
        if (mvView.on()) { if (force) mvView.jumped(); mvView.sync(pos, ap.playing()); } // song controls steer the video
        seek.set(dur > 0 ? (float) pos / dur : 0);
        int sec = (int) (pos / 1000);
        if (sec != shownSec || force) {
            shownSec = sec;
            tcur.setText(AudioLogic.clock(pos));
            ttot.setText(AudioLogic.clock(dur));
            if (ap.sleepMode() == 1) paintExtra();
        }
        if (lyr.getVisibility() == VISIBLE && lyrics != null) lyr.kick();
        if (book) { AudioPlayer.Track t = ap.current(); if (t != null && t.chapMs.length > 0) { int c = ap.chapter(); if (c != chapShown) { chapShown = c; bindTexts(t); } } }
    }

    private int chapShown = -2;

    private void paintPlay() {
        playBtn.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
        paintExtra();
        boolean skip = book || pod;
        shuffle.setVisibility(live ? INVISIBLE : VISIBLE); // hidden views take no focus; handleKey walks the visible ones only
        repeat.setVisibility(live ? INVISIBLE : VISIBLE);
        prev.setVisibility((live || pod) && ap.q.size() <= 1 ? INVISIBLE : VISIBLE); // one station / one episode: nothing to skip to
        next.setVisibility(prev.getVisibility());
        if ((live || pod) && (shuffle.isFocused() || repeat.isFocused() || prev.isFocused() && prev.getVisibility() != VISIBLE || next.isFocused() && next.getVisibility() != VISIBLE)) playBtn.requestFocus();
        if (!skip) shuffle.setKind(ap.smart() ? Ico.SMART : Ico.SHUFFLE);
        shuffle.setColor(!skip && ap.shuffle() ? 0xFFFFFFFF : 0xFFF0F0F2);
        repeat.setKind(skip ? Ico.FWD : ap.repeat() == AudioLogic.REPEAT_ONE ? Ico.REPEAT_ONE : Ico.REPEAT);
        repeat.setColor(!skip && ap.repeat() != AudioLogic.REPEAT_OFF ? 0xFFFFFFFF : 0xFFF0F0F2);
        shuffle.setAlpha(!skip && !ap.shuffle() ? .7f : 1f);
        repeat.setAlpha(!skip && ap.repeat() == AudioLogic.REPEAT_OFF ? .7f : 1f);
    }

    // ------------------------------------------------------------------ track data
    private void bind(boolean first) {
        AudioPlayer.Track t = ap.current();
        if (t == null) { onClose.run(); return; }
        boolean nb = t.isBook(), ne = t.isExternal(), np = t.isPodcast(), nl = ne && ap.isLive();
        if (first || nb != book || ne != ext || np != pod || nl != live) {
            book = nb; ext = ne; pod = np; live = nl;
            buildTabs();
            shuffle.setKind(nb || np ? Ico.BACK : Ico.SHUFFLE);
            shuffle.setLabel(nb || np ? String.valueOf(ap.bookSec()) : "");
            repeat.setLabel(nb || np ? String.valueOf(ap.bookSec()) : "");
            seek.setVisibility(live ? GONE : VISIBLE);
            liveTag.setVisibility(live ? VISIBLE : GONE);
            tcur.setVisibility(live ? INVISIBLE : VISIBLE); // keeps its half of the row: the LIVE pill sits in the middle
            ttot.setVisibility(live ? INVISIBLE : VISIBLE);
            if (live && seek.isFocused()) playBtn.requestFocus();
        }
        paintPlay();
        if (t.id().equals(trackId) && !first) { bindTexts(t); return; }
        trackId = t.id();
        chapShown = -2;
        lyricOffsetMs = jf.prefs.getLong("lyr_off_" + trackId, 0);
        bindTexts(t);
        PhoneNowPlaying.art(cover, t, MusicUi.pic(t.it, Dim.NOW_COVER));
        String artUrl = ext ? t.imageUrl : MusicUi.pic(t.it, Dim.NOW_COVER).url;
        if (artUrl == null || artUrl.isEmpty()) bg.set(null);
        else Img.get(act, artUrl, b -> {
            if (b == null || destroyed || !t.id().equals(trackId)) return;
            accent = MusicUi.accent(b);
            bg.set(cropTiny(b, ext));
            seek.color(MusicUi.light(accent));
            lyr.setAccent(MusicUi.light(accent));
            viz.color(accent);
        });
        if (book || ext) karaoke(false); // radio or an audiobook took over: nothing to sing
        loadLyrics(t);
        checkVideo(t);
        if (!book && !ext) fetchDetail(t);
        buildList();
        if (paneOf(tab) == infoScroll) buildInfo(); // else showPane builds it when it is opened
    }

    private static Bitmap cropTiny(Bitmap b, boolean logo) {
        int w = b.getWidth(), h = b.getHeight(), ch = Math.min(h, w * 9 / 16);
        Paint f = new Paint(Paint.FILTER_BITMAP_FLAG);
        Bitmap o = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888); // tiny = blurred; 565 showed colour bands
        new Canvas(o).drawBitmap(b, new Rect(0, (h - ch) / 2, w, (h - ch) / 2 + ch), new Rect(0, 0, 32, 18), f);
        if (logo) { // station and podcast logos are flat colours: their hard edges stayed visible, so blur much further
            for (int[] d : new int[][] {{16, 9}, {8, 5}, {4, 3}, {8, 5}, {16, 9}, {32, 18}}) {
                Bitmap n = Bitmap.createScaledBitmap(o, d[0], d[1], true);
                if (n != o) o.recycle();
                o = n;
            }
        }
        for (int s = 64; s <= 256; s *= 2) { // enlarge in steps: one bilinear jump 32 -> 1920 px looked like coarse pixels
            Bitmap n = Bitmap.createBitmap(s, s * 9 / 16, Bitmap.Config.ARGB_8888);
            new Canvas(n).drawBitmap(o, null, new Rect(0, 0, n.getWidth(), n.getHeight()), f);
            o.recycle();
            o = n;
        }
        return o;
    }

    private void bindTexts(AudioPlayer.Track t) {
        title.setText(t.title);
        if (ext) { // radio: song / station, podcast: episode / show
            artist.setText(t.artist);
            album.setText(t.album);
        } else if (book) {
            artist.setText(t.artist.isEmpty() ? t.album : t.artist);
            int c = ap.chapter();
            String line;
            if (t.chapMs.length > 0 && c >= 0) line = (t.chapName[c].isEmpty() ? "Kapitel " + (c + 1) : t.chapName[c]) + " · " + (c + 1) + "/" + t.chapMs.length;
            else line = "Kapitel " + (t.bookIndex + 1) + (ap.q.size() > 1 ? " von " + ap.q.size() : "");
            album.setText(line);
        } else {
            artist.setText(t.artist);
            album.setText((t.album.isEmpty() ? "" : t.album + " · ") + (t.transcoded || !t.directOk() ? "Transkodiert" : "Direkt"));
        }
        chips.removeAllViews();
        if (ext || !jf.prefs.getBoolean("showQuality", true)) return;
        if (book) {
            long left = t.bookTotalMs > 0 ? t.bookTotalMs - ap.bookPositionMs() : t.runMs - ap.positionMs();
            if (left > 0) chip(AudioLogic.left(left));
            return;
        }
        String c = t.codec == null ? "" : t.codec.toUpperCase(java.util.Locale.ROOT);
        if (c.isEmpty()) return;
        boolean lossless = c.equals("FLAC") || c.equals("ALAC") || c.startsWith("PCM") || c.equals("WAV");
        String badge = AudioLogic.badge(t.codec, t.bits, t.hz, 0); // "FLAC 24/96", or just the codec for lossy
        chip(t.bitrate > 0 ? badge + " · " + AudioLogic.kbits(t.bitrate) : badge);
        if (lossless && (t.bits >= 24 || t.hz > 48000)) chip("Hi-Res");
    }

    private void chip(String s) {
        TextView c = Ui.text(act, s, Dim.T_CAPTION, 0xFFDCDCE2, Ui.MEDIUM);
        c.setSingleLine(true);
        c.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.HAIR), Ui.dp(Dim.S1), Ui.dp(Dim.HAIR));
        c.setBackground(Ui.box(0, Dim.R_TAG, 0x52FFFFFF, MusicUi.line()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        if (chips.getChildCount() > 0) lp.leftMargin = Ui.dp(Dim.S1);
        chips.addView(c, lp);
    }

    /** The queue only knows what the list query carried; the full item brings the codec, bit depth, rates and size. */
    private void fetchDetail(AudioPlayer.Track t) {
        if (t.codec != null && t.bits > 0 && t.size > 0) return;
        io.execute(() -> {
            try {
                JSONObject o = api.detail(t.id());
                ui.post(() -> { if (destroyed) return; t.fill(o); if (t.id().equals(trackId)) { bindTexts(t); if (paneOf(tab) == infoScroll) buildInfo(); } });
            } catch (Exception ignored) {}
        });
    }

    // ------------------------------------------------------------------ lyrics
    private void loadLyrics(AudioPlayer.Track t) {
        lyrics = trans = null;
        lyr.set(null);
        lyricsFor = t.id();
        lyrMsg.setText("");
        if (book || ext) { return; }
        lyrMsg.setText("Lädt …");
        final String id = t.id();
        io.execute(() -> {
            String json = jf.lyrics(id);
            Lyrics l = json == null ? null : Lyrics.fromJson(json);
            boolean none = json == null || !json.contains("\"Lyrics\"") || json.contains("\"Lyrics\":[]");
            ui.post(() -> {
                if (destroyed || !id.equals(lyricsFor)) return;
                lyrics = l;
                lyr.set(l);
                lyrMsg.setText(l != null ? "" : none ? "Kein Liedtext vorhanden." : "Liedtext ohne Zeitangaben.");
                lyrMsg.setVisibility(l != null || tab != 0 && karaoke == null ? GONE : VISIBLE);
                tick(true);
                if (l != null) words(id, l);
            });
        });
    }

    /** Translation of the lyric lines in place, and back (same as on the phone). */
    /** Spoken: the translation or the original on screen. False = there are no lyrics. */
    boolean words(boolean translated) {
        if (lyrics == null) return false;
        if (translated != (trans != null)) translate();
        return true;
    }

    private void translate() {
        if (lyrics == null) return;
        if (trans != null) { trans = null; lyr.set(lyrics); tick(true); return; }
        final String id = lyricsFor;
        final Lyrics base = lyrics;
        final AudioPlayer.Track now = ap.current();
        final String song = now == null || !id.equals(now.id()) ? "" : "„" + now.title + "“" + (now.artist == null || now.artist.isEmpty() ? "" : " von " + now.artist);
        say("Wird übersetzt …");
        final KiLight light = lyr.light();
        new Thread(() -> { // not on `io`: the next song's lyrics would wait for the translation
            Lyrics t = null;
            String err = "Der Liedtext ist schon in deiner Sprache.";
            try { t = base.translated(java.util.Locale.getDefault().getLanguage(), Lyrics.geminiKey(jf.prefs), song); }
            catch (Exception e) { err = "Übersetzen gerade nicht möglich."; }
            final Lyrics f = t;
            final String msg = err;
            ui.post(() -> {
                light.set(f == null && !msg.startsWith("Der Liedtext ist schon") ? LoopLogic.ERROR : LoopLogic.DONE);
                if (destroyed || !id.equals(lyricsFor)) return;
                if (f == null) { say(msg); return; }
                if (Lyrics.geminiNote != null) say(Lyrics.geminiNote + ", übersetzt mit Google");
                trans = f;
                lyr.set(f);
                tick(true);
            });
        }, "ff-translate").start();
    }

    private void say(String m) { android.widget.Toast.makeText(act, m, android.widget.Toast.LENGTH_SHORT).show(); }

    /** Word timing from our server (<origin of the status address>/words/<id>); lines are shown first, words swap in when they arrive. */
    private void words(String id, Lyrics base) {
        if (NO_WORDS.contains(id) || SystemClock.elapsedRealtime() < wordsRetryAt || !lyr.words) return;
        final String url = statusUrl();
        if (url == null) return;
        WORDS.execute(() -> {
            Lyrics w = null;
            boolean none = false;
            try {
                String j = Lyrics.fetchWords(url, id);
                w = j == null ? null : base.withWordsJson(j);
                none = w == null;
                wordFails = 0;
            } catch (Exception e) { if (++wordFails >= 3) { wordFails = 0; wordsRetryAt = SystemClock.elapsedRealtime() + 600_000; } } // network trouble: pause 10 min
            if (none) NO_WORDS.add(id);
            final Lyrics f = w;
            if (f != null) ui.post(() -> { if (!destroyed && id.equals(lyricsFor) && lyrics == base) { lyrics = f; if (trans == null) lyr.swap(f); tick(true); } });
        });
    }

    /** Pref "statusUrl" (set by the host from its settings), else http://<jellyfin host>:8095/status.json. */
    private String statusUrl() {
        String s = jf.prefs.getString("statusUrl", "");
        if (!s.isEmpty()) return s;
        try {
            java.net.URI u = new java.net.URI(Jf.base);
            return u.getHost() == null ? null : "http://" + u.getHost() + ":8095/status.json";
        } catch (Exception e) { return null; }
    }

    // ------------------------------------------------------------------ tabs
    private void buildTabs() {
        tabsRow.removeAllViews();
        tabs.clear();
        String[] n = live ? new String[] {"Visualizer"} : ext ? new String[] {"Visualizer", "Warteschlange"} : book ? new String[] {"Kapitel", "Info"} : new String[] {"Liedtext", "Visualizer", "Warteschlange", "Info"};
        for (int i = 0; i < 4; i++) names[i] = i < n.length ? n[i] : null;
        for (int i = 0; i < n.length && !live; i++) { // radio has one page: nothing to choose
            final int idx = i;
            TextView t = Ui.text(act, n[i], Dim.T_META, 0xFFA4A4AE, Ui.MEDIUM);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnFocusChangeListener((v, f) -> { if (f) selectTab(idx); else paintTabs(); });
            Press.click(t, 1f, .96f, () -> selectTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTRL));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.S0);
            tabsRow.addView(t, lp);
            tabs.add(t);
        }
        tab = Math.min(tab, n.length - 1);
        if (book) tab = 0;
        showPane();
    }

    private void paintTabs() {
        for (int i = 0; i < tabs.size(); i++) {
            TextView t = (TextView) tabs.get(i);
            boolean on = i == tab, f = t.isFocused() && Focus.kb; // the focused one is white, as in the header
            t.setBackground(f ? Ui.box(0xFFFFFFFF, Dim.CTRL / 2f, 0, 0) : on ? Ui.box(0x1FFFFFFF, Dim.CTRL / 2f, 0, 0) : null);
            t.setTextColor(f ? 0xFF000000 : on ? 0xFFFFFFFF : 0xFFA4A4AE);
        }
    }

    private void selectTab(int i) {
        if (i == tab && panes.getChildCount() > 0 && paneOf(i) != null && paneOf(i).getVisibility() == VISIBLE) { paintTabs(); return; }
        tab = i;
        showPane();
    }

    // ------------------------------------------------------------------ karaoke: nothing but the lines, large, on black; Back ends it
    private FrameLayout karaoke;
    private final List<View> under = new ArrayList<>(); // hidden meanwhile, so nothing below is drawn

    private void karaoke(boolean on) {
        if (on == (karaoke != null) || on && (destroyed || book || ext)) return;
        if (on) {
            karaoke = new FrameLayout(act);
            karaoke.setBackgroundColor(0xFF000000);
            karaoke.setFocusable(true);
            if (android.os.Build.VERSION.SDK_INT >= 26) karaoke.setDefaultFocusHighlightEnabled(false);
            panes.removeView(lyr); // the same views: lyrics, word times, translation and offset go on as they are
            panes.removeView(lyrMsg);
            LayoutParams full = new LayoutParams(-1, -1);
            full.leftMargin = full.rightMargin = Ui.dp(Dim.EDGE * 2);
            karaoke.addView(lyr, full);
            karaoke.addView(lyrMsg, new LayoutParams(-2, -2, Gravity.CENTER));
            lyr.setSize(KARAOKE_DP);
            for (int i = 0; i < getChildCount(); i++) { View v = getChildAt(i); if (v.getVisibility() == VISIBLE) { v.setVisibility(INVISIBLE); under.add(v); } }
            addView(karaoke, new LayoutParams(-1, -1));
            lyrBrowse = false;
            lyr.follow();
            lyr.setAlpha(1f);
            lyrMsg.setAlpha(1f);
            showPane();
            karaoke.requestFocus();
        } else {
            karaoke.removeAllViews();
            removeView(karaoke);
            karaoke = null;
            for (View v : under) v.setVisibility(VISIBLE);
            under.clear();
            LayoutParams lyp = new LayoutParams(-1, -1);
            lyp.topMargin = Ui.dp(Dim.S3 + Dim.CTRL + Dim.S1);
            panes.addView(lyr, 0, lyp);
            panes.addView(lyrMsg, 1, new LayoutParams(-2, -2, Gravity.CENTER));
            lyr.setSize(lyricSize());
            showPane();
            playBtn.requestFocus();
        }
    }

    private static final int KARAOKE_DP = 44;

    /** Pane view that belongs to tab index i of the current tab set. */
    private View paneOf(int i) {
        if (ext) return i == 0 ? viz : qScroll;
        if (book) return i == 0 ? qScroll : infoScroll;
        return i == 0 ? lyr : i == 1 ? viz : i == 2 ? qScroll : infoScroll;
    }

    private void showPane() {
        if (karaoke != null) {
            lyr.setVisibility(VISIBLE);
            lyrMsg.setVisibility(lyrics == null ? VISIBLE : GONE);
            viz.run(false);
            lyr.kick();
            return;
        }
        View[] all = {lyr, viz, qScroll, infoScroll, lyrMsg, vizMsg};
        for (View v : all) v.setVisibility(GONE);
        View p = paneOf(tab);
        p.setVisibility(VISIBLE);
        p.setAlpha(0f);
        p.animate().alpha(1f).setDuration(200).start();
        if (p == lyr) lyrMsg.setVisibility(lyrics == null ? VISIBLE : GONE);
        if (p == viz) {
            boolean off = jf.prefs.getInt("vizStyle", 0) == 2;
            viz.setVisibility(off ? GONE : VISIBLE);
            vizMsg.setVisibility(off ? VISIBLE : GONE);
        }
        if (p == qScroll) buildList();
        if (p == infoScroll) buildInfo();
        paintTabs();
        bg.dim(p == lyr); // darker behind the lyrics
        if (p != lyr) { lyrBrowse = false; lyr.follow(); }
        viz.run(resumed && p == viz && ap.playing());
        tick(true);
    }

    // ------------------------------------------------------------------ queue / chapters
    private void buildList() {
        qList.removeAllViews();
        list.clear();
        if (destroyed || qScroll.getVisibility() != VISIBLE && paneOf(tab) != qScroll) return;
        AudioPlayer.Track cur = ap.current();
        if (cur == null) return;
        if (book) { buildChapters(cur); return; }
        TextView h = Ui.text(act, "Als Nächstes  ·  OK halten für Optionen", Dim.T_META, Dim.INK3, Ui.MEDIUM);
        h.setPadding(Ui.dp(Dim.S0), 0, 0, Ui.dp(Dim.S1));
        qList.addView(h, new LinearLayout.LayoutParams(-1, -2));
        qList.addView(queueRow(cur, ap.q.index(), true), new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S4)));
        queueRows(new ArrayList<>(ap.q.upcoming()), 0, qScroll.getScrollY() == 0 ? 10 : 80, qList.getChildAt(1));
    }

    /** Rows from `from` on, `step` per message (80 at once blocked the remote's keys), then the foot. Another view in the place of `first` = the list was rebuilt meanwhile. */
    private void queueRows(List<Integer> up, int from, int step, View first) {
        int max = Math.min(80, up.size()), to = Math.min(max, from + step);
        for (int k = from; k < to; k++) {
            int i = up.get(k);
            if (i < ap.q.items.size()) qList.addView(queueRow(ap.q.items.get(i), i, false), new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S4)));
        }
        if (to < max) { ui.post(() -> { if (!destroyed && qList.getChildAt(1) == first) queueRows(up, to, step, first); }); return; }
        if (up.size() > 80) {
            TextView more = Ui.text(act, "… und " + (up.size() - 80) + " weitere", Dim.T_META, Dim.INK3, Ui.REGULAR);
            more.setPadding(Ui.dp(Dim.S0), Ui.dp(Dim.S1), 0, 0);
            qList.addView(more, new LinearLayout.LayoutParams(-1, -2));
        }
        // what happens after the last track: a real switch (OK toggles "similar tracks" on or off)
        TextView foot = Ui.text(act, footText(), Dim.T_META, Dim.INK3, Ui.REGULAR);
        foot.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1), Ui.dp(Dim.S1H), Ui.dp(Dim.S1));
        foot.setFocusable(true);
        foot.setClickable(true);
        foot.setOnFocusChangeListener((v, f) -> foot.setBackground(f && Focus.kb ? Ui.box(0x26FFFFFF, Dim.R_CARD, 0, 0) : null));
        Press.click(foot, 1f, .97f, () -> { ap.setAutoMix(!ap.autoMix()); foot.setText(footText()); });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-2, -2);
        fl.topMargin = Ui.dp(Dim.S1);
        qList.addView(foot, fl);
        list.add(foot);
        // keep the current track's row first in the focus order: rows were added by queueRow
    }

    private String footText() { return ap.autoMix() ? "Danach: Ähnliche Titel" : "Danach: Ende der Wiedergabe"; }

    private View queueRow(AudioPlayer.Track t, int itemIdx, boolean current) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1H), 0);
        r.setBackground(current ? Ui.box(0x1AFFFFFF, Dim.R_CARD, 0, 0) : null);
        r.setFocusable(true);
        r.setClickable(true);
        r.setOnFocusChangeListener((v, f) -> r.setBackground(f && Focus.kb ? Ui.box(0x33FFFFFF, Dim.R_CARD, 0, 0) : current ? Ui.box(0x1AFFFFFF, Dim.R_CARD, 0, 0) : null));
        RoundImage c = new RoundImage(act, Ui.dp(Dim.R_SMALL));
        PhoneNowPlaying.art(c, t, MusicUi.pic(t.it, Dim.CTRL));
        r.addView(c, new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL)));
        LinearLayout tx = new LinearLayout(act);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(MusicUi.text(act, t.title, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
        tx.addView(MusicUi.text(act, t.artist, Dim.T_META, Dim.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
        xl.leftMargin = Ui.dp(Dim.S1H);
        r.addView(tx, xl);
        TextView d = Ui.text(act, t.runMs > 0 ? AudioLogic.clock(t.runMs) : "", Dim.T_META, Dim.INK3, Ui.REGULAR);
        r.addView(d, new LinearLayout.LayoutParams(-2, -2));
        Press.click(r, 1f, .97f, () -> { if (!current) ap.jumpTo(itemIdx); });
        r.setOnLongClickListener(v -> { rowMenu(t, itemIdx, current); return true; });
        list.add(r);
        return r;
    }

    /** Audiobook: chapters of the file (names and start times) or, for a book made of files, the files in order. */
    private void buildChapters(AudioPlayer.Track cur) {
        if (cur.chapMs.length > 0) {
            int now = ap.chapter();
            for (int i = 0; i < Math.min(cur.chapMs.length, 400); i++) {
                final int k = i;
                String nm = cur.chapName[i].isEmpty() ? "Kapitel " + (i + 1) : cur.chapName[i];
                qList.addView(chapterRow(nm, AudioLogic.clock(cur.chapMs[i]), i == now, () -> ap.seekTo(cur.chapMs[k])), new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTA)));
            }
        } else {
            int now = ap.q.index();
            for (int i = 0; i < Math.min(ap.q.size(), 400); i++) {
                final int k = i;
                AudioPlayer.Track t = ap.q.items.get(i);
                qList.addView(chapterRow(t.title.isEmpty() ? "Kapitel " + (i + 1) : t.title, t.runMs > 0 ? AudioLogic.clock(t.runMs) : "", i == now, () -> ap.jumpTo(k)), new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTA)));
            }
        }
        if (!list.isEmpty()) {
            int now = cur.chapMs.length > 0 ? Math.max(0, ap.chapter()) : Math.max(0, ap.q.index());
            chapterFocus = Math.min(now, list.size() - 1);
        }
    }

    private int chapterFocus;

    private View chapterRow(String name, String time, boolean current, Runnable go) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        r.setBackground(current ? Ui.box(0x1AFFFFFF, Dim.R_CARD, 0, 0) : null);
        r.setFocusable(true);
        r.setClickable(true);
        r.setOnFocusChangeListener((v, f) -> r.setBackground(f && Focus.kb ? Ui.box(0x33FFFFFF, Dim.R_CARD, 0, 0) : current ? Ui.box(0x1AFFFFFF, Dim.R_CARD, 0, 0) : null));
        TextView n = MusicUi.text(act, name, Dim.T_BODY, current ? 0xFFFFFFFF : 0xFFF0F0F2, current ? Ui.BOLD : Ui.MEDIUM);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(Ui.text(act, time, Dim.T_META, Dim.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        Press.click(r, 1f, .97f, go);
        list.add(r);
        return r;
    }

    // ------------------------------------------------------------------ info
    private void buildInfo() {
        infoList.removeAllViews();
        AudioPlayer.Track t = ap.current();
        if (t == null || ext) return;
        List<String[]> rows = new ArrayList<>();
        if (book) {
            rows.add(new String[] {"Titel", t.album.isEmpty() ? t.title : t.album});
            if (!t.artist.isEmpty()) rows.add(new String[] {"Autor", t.artist});
            if (t.it.year > 0) rows.add(new String[] {"Jahr", String.valueOf(t.it.year)});
            if (t.bookTotalMs > 0) rows.add(new String[] {"Gesamtdauer", AudioLogic.clock(t.bookTotalMs)});
            if (t.chapMs.length > 0) rows.add(new String[] {"Kapitel", String.valueOf(t.chapMs.length)});
            else if (ap.q.size() > 1) rows.add(new String[] {"Kapitel", String.valueOf(ap.q.size())});
        } else {
            rows.add(new String[] {"Album", t.album});
            rows.add(new String[] {"Künstler", t.artist});
            if (t.it.year > 0) rows.add(new String[] {"Jahr", String.valueOf(t.it.year)});
            rows.add(new String[] {"Genre", t.genre});
        }
        String codec = t.codec == null ? "" : t.codec.toUpperCase(java.util.Locale.ROOT);
        rows.add(new String[] {"Format", codec.equals("VORBIS") ? "OGG" : codec});
        if (t.bitrate > 0) rows.add(new String[] {"Bitrate", AudioLogic.kbits(t.bitrate)});
        if (t.bits > 0) rows.add(new String[] {"Bittiefe", t.bits + " Bit"});
        if (t.hz > 0) rows.add(new String[] {"Abtastrate", (t.hz % 1000 == 0 ? String.valueOf(t.hz / 1000) : String.format(java.util.Locale.GERMAN, "%.1f", t.hz / 1000f)) + " kHz"});
        if (t.channels > 0) rows.add(new String[] {"Kanäle", AudioLogic.channels(t.channels)});
        if (t.size > 0) rows.add(new String[] {"Dateigröße", String.format(java.util.Locale.GERMAN, "%.1f MB", t.size / 1048576.0)});
        rows.add(new String[] {"Wiedergabe", t.transcoded || !t.directOk() ? "Transkodiert" : "Direkt"});
        if (!book && t.plays > 0) rows.add(new String[] {"Wiedergaben", t.plays + "×"});
        for (String[] r : rows) {
            if (r[1] == null || r[1].isEmpty()) continue;
            LinearLayout line = new LinearLayout(act);
            line.setOrientation(LinearLayout.HORIZONTAL);
            TextView k = Ui.text(act, r[0], Dim.T_BODY, Dim.INK3, Ui.REGULAR);
            TextView v = Ui.text(act, r[1], Dim.T_BODY, 0xFFF0F0F2, Ui.MEDIUM);
            line.addView(k, new LinearLayout.LayoutParams(Ui.dp(Dim.PANEL_W / 2), -2));
            LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(0, -2, 1f);
            vl.leftMargin = Ui.dp(Dim.S1H);
            line.addView(v, vl);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
            ll.leftMargin = Ui.dp(Dim.S0);
            ll.bottomMargin = Ui.dp(Dim.S1);
            infoList.addView(line, ll);
        }
    }

    // ------------------------------------------------------------------ keys
    @Override
    boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (lyrBrowse && !lyr.browsing() && !okDown) lyrBrowse = false; // 3 s idle: back to following the song
        if (k == KeyEvent.KEYCODE_BACK) {
            if (down) {
                backDown = true;
                if (e.getRepeatCount() > 0) return true; // a held key does one step only
                if (karaoke != null) karaoke(false);
                else if (playBtn.isFocused()) onClose.run();
                else { lyr.follow(); lyrBrowse = false; playBtn.requestFocus(); } // from the lyrics or any other control first back to play/pause
                return true;
            }
            boolean r = backDown;
            backDown = false;
            return r;
        }
        if (karaoke != null) { // OK pauses, left / right change the song; the focus stays here
            boolean press = down && e.getRepeatCount() == 0;
            if (Press.isOk(k)) { if (press) ap.toggle(); return true; }
            if (k == Dpad.LEFT) { if (press) ap.prev(); return true; }
            if (k == Dpad.RIGHT) { if (press) ap.next(); return true; }
            if (Dpad.isArrow(k)) return true;
        }
        switch (k) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: if (down && e.getRepeatCount() == 0) ap.toggle(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY: if (down) ap.play(); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: if (down) ap.pause(); return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT: if (down) ap.next(); return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: if (down) ap.prev(); return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: if (down && !live) ap.skipBy(book || pod ? ap.bookSec() * 1000L : 10_000); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND: if (down && !live) ap.skipBy(book || pod ? -ap.bookSec() * 1000L : -10_000); return true;
            default:
        }
        if (lyrBrowse && (Dpad.isArrow(k) || Press.isOk(k))) { // lyrics: UP/DOWN move the line cursor, OK seeks, LEFT / UP at the top leave
            if (Press.isOk(k)) {
                if (down && e.getRepeatCount() == 0) { okDown = true; okLong = false; }
                else if (down) { if (okDown && !okLong && lyr.selected() >= 0) { okLong = true; lineLoop.toggle(lyr.selected(), ""); lyr.follow(); } }
                else { if (okDown && !okLong) lyr.key(KeyEvent.KEYCODE_DPAD_CENTER); okDown = false; lyrBrowse = false; }
                return true;
            }
            if (!down) return true;
            if (k == Dpad.LEFT) { lyr.follow(); lyrBrowse = false; playBtn.requestFocus(); }
            else if (k == Dpad.UP && lyr.atTop()) { lyr.follow(); lyrBrowse = false; tabs.get(tab).requestFocus(); }
            else if (k == Dpad.UP || k == Dpad.DOWN) lyr.key(k);
            return true;
        }
        if (!Dpad.isArrow(k)) return false;
        if (!down) return true;
        View f = act.getCurrentFocus();
        if (f == null || !f.isAttachedToWindow() || !(ctl.contains(f) || f == seek || tabs.contains(f) || list.contains(f) || extra.contains(f))) { playBtn.requestFocus(); return true; }
        if (ctl.contains(f)) {
            List<View> cv = visible(ctl);
            int i = cv.indexOf(f);
            if (k == Dpad.LEFT && i > 0) cv.get(i - 1).requestFocus();
            else if (k == Dpad.RIGHT) { if (i < cv.size() - 1) cv.get(i + 1).requestFocus(); else if (!tabs.isEmpty()) tabs.get(tab).requestFocus(); }
            else if (k == Dpad.UP) { if (seek.getVisibility() == VISIBLE) seek.requestFocus(); else if (!tabs.isEmpty()) tabs.get(tab).requestFocus(); }
            else if (k == Dpad.DOWN) { List<View> v = visible(extra); if (!v.isEmpty()) v.get(Math.min(v.size() - 1, v.size() / 2)).requestFocus(); }
        } else if (extra.contains(f)) {
            List<View> vis = visible(extra);
            int i = vis.indexOf(f);
            if (k == Dpad.LEFT && i > 0) vis.get(i - 1).requestFocus();
            else if (k == Dpad.RIGHT) { if (i < vis.size() - 1) vis.get(i + 1).requestFocus(); else if (!tabs.isEmpty()) tabs.get(tab).requestFocus(); }
            else if (k == Dpad.UP) playBtn.requestFocus();
        } else if (f == seek) {
            if (k == Dpad.LEFT || k == Dpad.RIGHT) {
                long step = (k == Dpad.LEFT ? -1 : 1) * (book || pod ? ap.bookSec() * 1000L : 10_000L);
                ap.skipBy(step * (e.getRepeatCount() > 6 ? 3 : 1));
                tick(true);
            } else if (k == Dpad.UP) { if (!tabs.isEmpty()) tabs.get(tab).requestFocus(); }
            else playBtn.requestFocus();
        } else if (tabs.contains(f)) {
            int i = tabs.indexOf(f);
            if (k == Dpad.LEFT) { if (i > 0) tabs.get(i - 1).requestFocus(); else playBtn.requestFocus(); }
            else if (k == Dpad.RIGHT) { if (i < tabs.size() - 1) tabs.get(i + 1).requestFocus(); }
            else if (k == Dpad.DOWN) {
                if (paneOf(tab) == lyr && lyrics != null) { lyrBrowse = true; lyr.key(Dpad.DOWN); }
                else if (!list.isEmpty() && paneOf(tab) == qScroll) list.get(book ? Math.min(chapterFocus, list.size() - 1) : 0).requestFocus();
                else if (paneOf(tab) == infoScroll) infoScroll.glideTo(Glide.endY(infoScroll) + Ui.dp(Dim.PANEL_W / 2));
                else playBtn.requestFocus();
            }
        } else { // list
            int i = list.indexOf(f);
            if (k == Dpad.UP) { if (i > 0) { list.get(i - 1).requestFocus(); keep(list.get(i - 1)); } else tabs.get(tab).requestFocus(); }
            else if (k == Dpad.DOWN) { if (i < list.size() - 1) { list.get(i + 1).requestFocus(); keep(list.get(i + 1)); } }
            else if (k == Dpad.LEFT) playBtn.requestFocus();
        }
        return true;
    }

    private static List<View> visible(List<View> l) {
        List<View> r = new ArrayList<>();
        for (View v : l) if (v.getVisibility() == View.VISIBLE) r.add(v);
        return r;
    }

    /** Scrolls the list so that `v` is fully visible. */
    private void keep(View v) {
        int top = v.getTop() - qScroll.getScrollY(), bottom = v.getBottom() - qScroll.getScrollY(), h = qScroll.getHeight() - Ui.dp(PANE_TOP + Dim.CTRL);
        if (top < 0) qScroll.glideTo(v.getTop() - Ui.dp(Dim.S1));
        else if (bottom > h) qScroll.glideTo(v.getBottom() - h + Ui.dp(Dim.S1));
    }

    // ------------------------------------------------------------------ small views
    /** Background: the cover shrunk to 32 x 18 and drawn up to full size (soft by itself), then 62 % black on top. */
    private static final class Bg extends View {
        private Bitmap bm;
        private int shade = 0x9E000000;
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect dst = new Rect();
        Bg(android.content.Context c) { super(c); tint(); }
        private void tint() { p.setColorFilter(new android.graphics.PorterDuffColorFilter(shade, android.graphics.PorterDuff.Mode.SRC_ATOP)); }
        void dim(boolean strong) { int s = strong ? 0xCC000000 : 0x9E000000; if (s != shade) { shade = s; tint(); invalidate(); } }
        void set(Bitmap b) { bm = b; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            if (bm == null) { c.drawColor(Ui.BG); return; }
            dst.set(0, 0, getWidth(), getHeight());
            c.drawBitmap(bm, null, dst, p); // the shade is in the paint: one full-screen layer less for the GPU, the lyrics redraw this 60 times a second
        }
    }

    /** Seek bar: 4 dp track (6 dp and a knob while focused). */
    private static final class Seek extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;
        private int fill = 0xE6E4A0D6;
        Seek(android.content.Context c) { super(c); }
        void set(float f) { f = Math.max(0, Math.min(1, f)); if (Math.abs(f - frac) < .0003f) return; frac = f; invalidate(); }
        void color(int c) { fill = c; invalidate(); }
        @Override protected void onFocusChanged(boolean g, int d, Rect rr) { super.onFocusChanged(g, d, rr); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = Ui.dp(isFocused() && Focus.kb ? Dim.S0 + Dim.NUDGE : Dim.S0), y = (getHeight() - h) / 2f;
            p.setColor(0x2EFFFFFF);
            r.set(0, y, w, y + h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            p.setColor(fill);
            r.set(0, y, Math.max(h, w * frac), y + h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            if (isFocused() && Focus.kb) { p.setColor(0xFFFFFFFF); c.drawCircle(Math.max(h / 2, w * frac), getHeight() / 2f, Ui.dp(Dim.S0 + Dim.NUDGE), p); }
        }
    }
}
