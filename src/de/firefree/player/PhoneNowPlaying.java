package de.firefree.player;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phone "Läuft gerade", variant A of handy-player-varianten.html: the cover fills the screen and drifts slowly (Ken Burns, 22 s),
 * dark at the top, clear in the middle, black at the bottom; there sit title, artist, quality badges, progress, the five controls and
 * the four round buttons Liedtext / Visualizer / Warteschlange / Info. A button opens variant C: the cover stays, darkened to 52 %,
 * the pane (lyrics with the word sweep, visualizer, queue, info) sits above a glass bar that carries the same controls (the active
 * button is white). Swipe down closes. For an audiobook the buttons are Kapitel / Info and the outer controls jump back / forward.
 */
final class PhoneNowPlaying extends Screen implements AudioPlayer.Listener, PhoneFav.Listener {
    static final int M_A = 0, M_LYR = 1, M_VIZ = 2, M_Q = 3, M_INFO = 4;
    private static final Set<String> NO_WORDS = java.util.Collections.synchronizedSet(new HashSet<String>());
    private static final ExecutorService WORDS = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-words"); t.setDaemon(true); return t; });
    private static int wordFails;

    final PhoneActivity a;
    private final Jf jf;
    private final AudioPlayer ap;
    private final MusicApi api;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-np-net"); t.setDaemon(true); return t; });
    private final int slop;

    private final RoundImage cover, miniCover, logo; // logo: radio / podcast artwork, a square card instead of the full-page cover
    private final Shade shadeA;
    private final View shadeC;
    private final LinearLayout topBar;
    private final TextView topTitle, topSub;
    private final FrameLayout pane;
    private final LyricsView lyr;
    private final TextView lyrMsg, vizMsg;
    private final Viz viz;
    private final ScrollView qScroll, infoScroll;
    private final LinearLayout qList, infoList;
    private final LinearLayout lower, head, titleBlock, chips, ctlRow, actsRow;
    private final TextView title, artist, headTitle, headArtist, tcur, ttot;
    private final Seek seek;
    private final Ico shuffle, prev, next, repeat, playBtn;
    private final FrameLayout[] actBtn = new FrameLayout[4];
    private final PhoneNowIcon[] actIcon = new PhoneNowIcon[4];
    private final int[] actMode = new int[4];
    private final FrameLayout playCell;
    private ValueAnimator kb;
    private PhoneNowIcon heartA, heartC;
    private final List<View> qRows = new ArrayList<>(); // the rows of the upcoming tracks, in play order (for dragging)
    private boolean qDrag, qDirty;

    private int mode = M_A, shownSec = -1, accent = 0xFF7A3A6E, chapShown = -2;
    private boolean resumed, destroyed, book, ext, live, pod, dragging, fromSeek, switching;
    private String trackId = "", lyricsFor = "";
    private Lyrics lyrics;
    private TextView speedPill, snack;
    private LinearLayout lyrOff;
    private boolean offEdit; // the offset pill shows only while adjusting (··· › Liedtext-Versatz), then hides itself
    private final Runnable hideOff = () -> { offEdit = false; lyrOff.setVisibility(GONE); };
    private Lyrics trans; // the translation on screen, or null (lyrics keeps the original)
    private TextView lyrOffText;
    /** Lyrics offset of the playing track (ms, + = text earlier), pref "lyr_off_<id>". */
    private long lyricOffsetMs;
    private TextView lyrReset;
    private float dx0, dy0;
    private boolean hDrag; // sideways swipe over the cover = next / previous song (Spotify)
    private VelocityTracker vt;

    PhoneNowPlaying(PhoneActivity a) {
        super(a);
        this.a = a;
        jf = a.jf;
        ap = AudioPlayer.get(a, jf);
        api = new MusicApi(jf);
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        setBackgroundColor(0xFF000000);
        setClickable(true); // swallows touches that reach nothing else (nothing below may react)

        cover = new RoundImage(a, 0);
        addView(cover, new LayoutParams(0, 0, Gravity.CENTER));
        logo = new RoundImage(a, Ui.dp(16));
        logo.setVisibility(GONE);
        LayoutParams ll = new LayoutParams(Ui.dp(260), Ui.dp(260), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        ll.topMargin = Ui.dp(150);
        addView(logo, ll);
        mvView = new MusicVideoView(a, a.jf); // the song's music video (button "Musikvideo"): a 16:9 box above the title, Spotify-like
        mvView.fit = true;
        mvView.sound = true; // the video's own sound: the song pauses while it shows
        mvView.onEnd = () -> { paintVideoBtn(); resumeSong(); paintPlay(); };
        mvView.setOnClickListener(v -> fullVideo()); // tap = full screen in the video player
        mvView.onSize = this::placeVideo;
        shadeA = new Shade(a);
        addView(shadeA, new LayoutParams(-1, -1));
        shadeC = new View(a);
        shadeC.setBackgroundColor(0xCC000000); // 80 % like the TV: lyrics must stay readable over bright covers
        shadeC.setAlpha(0f);
        addView(shadeC, new LayoutParams(-1, -1));

        // ---- pane (variant C): lyrics, visualizer, queue, info
        pane = new FrameLayout(a);
        pane.setVisibility(GONE);
        LayoutParams pp = new LayoutParams(-1, -1);
        pp.leftMargin = pp.rightMargin = Ui.dp(28);
        pp.topMargin = P.top + Ui.dp(P.TOP_GAP + 44 + 16);
        pp.bottomMargin = Ui.dp(300);
        addView(pane, pp);
        lyr = new LyricsView(a, 25);
        lyr.words = jf.prefs.getBoolean("lyricWords", true);
        lyr.setClock(new LyricsView.Clock() {
            @Override public long ms() { return ap.smoothPositionMs() + lyricOffsetMs; }
            @Override public boolean live() { return ap.playing(); }
        });
        lyr.setVisibility(GONE);
        pane.addView(lyr, new LayoutParams(-1, -1));
        lyrMsg = Ui.text(a, "", 15, 0x80FFFFFF, Ui.REGULAR);
        Spinner.onLoadingText(lyrMsg);
        lyrMsg.setGravity(Gravity.CENTER);
        pane.addView(lyrMsg, new LayoutParams(-2, -2, Gravity.CENTER));
        lyrOff = offsetPill();
        pane.addView(lyrOff, new LayoutParams(-2, Ui.dp(32), Gravity.TOP | Gravity.END));
        LineLoop loop = new LineLoop(ap, lyr, () -> lyricOffsetMs, m -> PhoneTrackMenu.say(a, m));
        lyr.onHold = i -> loop.toggle(i, "Nochmal halten beendet es.");
        lyr.onSeek = ms -> { loop.stop(); ap.seekTo(Math.max(0, ms - lyricOffsetMs)); }; // LyricsView scrolls on drag and seeks on a tapped line itself
        viz = new Viz(a);
        viz.setVisibility(GONE);
        pane.addView(viz, new LayoutParams(-1, -1));
        vizMsg = Ui.text(a, "Der Visualizer ist ausgeschaltet.", 15, 0x80FFFFFF, Ui.REGULAR);
        vizMsg.setVisibility(GONE);
        pane.addView(vizMsg, new LayoutParams(-2, -2, Gravity.CENTER));
        qScroll = scroller();
        qList = new LinearLayout(a);
        qList.setOrientation(LinearLayout.VERTICAL);
        qScroll.addView(qList, new FrameLayout.LayoutParams(-1, -2));
        infoScroll = scroller();
        infoList = new LinearLayout(a);
        infoList.setOrientation(LinearLayout.VERTICAL);
        infoScroll.addView(infoList, new FrameLayout.LayoutParams(-1, -2));

        // ---- top bar: close, title, menu
        topBar = new LinearLayout(a);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams tp = new LayoutParams(-1, Ui.dp(44), Gravity.TOP);
        tp.topMargin = P.top + Ui.dp(P.TOP_GAP);
        tp.leftMargin = tp.rightMargin = Ui.dp(8);
        addView(topBar, tp);
        Ico down = new Ico(a, Ico.DOWN, 26);
        down.setColor(0xFFF0F0F2);
        tap(down, this::closeNow);
        topBar.addView(down, new LinearLayout.LayoutParams(Ui.dp(48), -1));
        LinearLayout tt = new LinearLayout(a);
        tt.setOrientation(LinearLayout.VERTICAL);
        tt.setGravity(Gravity.CENTER);
        topTitle = Ui.text(a, "Läuft gerade", 13, 0xFFF0F0F2, Ui.MEDIUM);
        topTitle.setGravity(Gravity.CENTER);
        topTitle.setSingleLine(true);
        topSub = MusicUi.text(a, "", 11, 0x80FFFFFF, Ui.REGULAR);
        topSub.setGravity(Gravity.CENTER);
        tt.addView(topTitle, new LinearLayout.LayoutParams(-1, -2));
        tt.addView(topSub, new LinearLayout.LayoutParams(-1, -2));
        topBar.addView(tt, new LinearLayout.LayoutParams(0, -2, 1f));
        topBar.addView(menuButton(), new LinearLayout.LayoutParams(Ui.dp(48), -1));

        // ---- lower block: title, progress, controls, buttons (variant A) / glass bar (variant C)
        lower = new LinearLayout(a);
        lower.setOrientation(LinearLayout.VERTICAL);
        LayoutParams lp = new LayoutParams(-1, -2, Gravity.BOTTOM);
        addView(lower, lp);

        head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        miniCover = new RoundImage(a, Ui.dp(8));
        head.addView(miniCover, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        LinearLayout hx = new LinearLayout(a);
        hx.setOrientation(LinearLayout.VERTICAL);
        headTitle = MusicUi.text(a, "", 15, 0xFFFFFFFF, Ui.BOLD);
        headArtist = MusicUi.text(a, "", 13, 0xB8FFFFFF, Ui.REGULAR);
        hx.addView(headTitle, new LinearLayout.LayoutParams(-1, -2));
        hx.addView(headArtist, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams hxl = new LinearLayout.LayoutParams(0, -2, 1f);
        hxl.leftMargin = Ui.dp(12);
        head.addView(hx, hxl);
        heartC = heart(22);
        head.addView(heartC, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        head.addView(menuButton(), new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        lower.addView(head, new LinearLayout.LayoutParams(-1, -2));

        titleBlock = new LinearLayout(a);
        titleBlock.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(a);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleTx = new LinearLayout(a);
        titleTx.setOrientation(LinearLayout.VERTICAL);
        title = MusicUi.text(a, "", 26, 0xFFF0F0F2, Ui.BOLD);
        title.setLetterSpacing(-.01f);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE); // long titles scroll through instead of "I Don't Want To B…"
        title.setMarqueeRepeatLimit(-1);
        title.setHorizontalFadingEdgeEnabled(true);
        title.setSelected(true); // marquee runs without focus
        titleTx.addView(title, new LinearLayout.LayoutParams(-1, -2));
        artist = MusicUi.text(a, "", 16, 0xB8FFFFFF, Ui.REGULAR);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(2);
        titleTx.addView(artist, al);
        titleRow.addView(titleTx, new LinearLayout.LayoutParams(0, -2, 1f));
        heartA = heart(26);
        titleRow.addView(heartA, new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48)));
        titleBlock.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));
        chips = new LinearLayout(a);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = Ui.dp(10);
        titleBlock.addView(chips, cl);
        lower.addView(titleBlock, new LinearLayout.LayoutParams(-1, -2));

        seek = new Seek(a);
        lower.addView(seek, new LinearLayout.LayoutParams(-1, Ui.dp(28)));
        LinearLayout times = new LinearLayout(a);
        times.setOrientation(LinearLayout.HORIZONTAL);
        tcur = Ui.text(a, "0:00", 12, 0xB8FFFFFF, Ui.REGULAR);
        ttot = Ui.text(a, "0:00", 12, 0xB8FFFFFF, Ui.REGULAR);
        ttot.setGravity(Gravity.END);
        times.setGravity(Gravity.CENTER_VERTICAL);
        times.addView(tcur, new LinearLayout.LayoutParams(0, -2, 1f));
        speedPill = Ui.text(a, "1,0×", 12, 0xFFF0F0F2, Ui.MEDIUM);
        speedPill.setGravity(Gravity.CENTER);
        speedPill.setPadding(Ui.dp(10), Ui.dp(3), Ui.dp(10), Ui.dp(3));
        speedPill.setBackground(Ui.box(0x26FFFFFF, 12, 0, 0));
        speedPill.setContentDescription("Wiedergabetempo");
        tap(speedPill, () -> { if (!live) AudioPanels.phoneSpeed(a, ap); });
        times.addView(speedPill, new LinearLayout.LayoutParams(-2, -2));
        times.addView(ttot, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams tml = new LinearLayout.LayoutParams(-1, -2);
        tml.topMargin = Ui.dp(-2);
        lower.addView(times, tml);
        seek.listener = new Seek.Listener() {
            @Override public void scrub(float f) { tcur.setText(AudioLogic.clock((long) (f * ap.durationMs()))); }
            @Override public void commit(float f) {
                if (mvView.on()) mvView.seek((long) (f * mvView.dur())); else ap.seekTo((long) (f * ap.durationMs()));
                ui.postDelayed(() -> tick(true), 60);
            }
        };

        ctlRow = new LinearLayout(a);
        ctlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctlRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams crl = new LinearLayout.LayoutParams(-1, -2);
        crl.topMargin = Ui.dp(8);
        lower.addView(ctlRow, crl);
        shuffle = new Ico(a, Ico.SHUFFLE, 24);
        prev = new Ico(a, Ico.PREV, 30);
        next = new Ico(a, Ico.NEXT, 30);
        repeat = new Ico(a, Ico.REPEAT, 24);
        playBtn = new Ico(a, Ico.PAUSE, 28);
        playBtn.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        playBtn.setColor(0xFF000000);
        for (View v : new View[] {shuffle, prev, next, repeat}) ((Ico) v).setColor(0xFFF0F0F2);
        tap(shuffle, () -> { if (book || pod) ap.skipBy(-(pod ? 30 : ap.backSec) * 1000L); else ap.cycleShuffle(s -> PhoneTrackMenu.say(a, s)); });
        tap(prev, ap::prev);
        tap(playBtn, () -> { if (mvView.on()) { mvView.toggle(); paintPlay(); } else ap.toggle(); });
        tap(next, ap::next);
        tap(repeat, () -> { if (book || pod) ap.skipBy((pod ? 30 : ap.fwdSec) * 1000L); else ap.cycleRepeat(); });
        playCell = new FrameLayout(a);
        for (View v : new View[] {shuffle, prev, playBtn, next, repeat}) {
            FrameLayout cell = v == playBtn ? playCell : new FrameLayout(a);
            if (v == playBtn) cell.addView(v, new FrameLayout.LayoutParams(Ui.dp(66), Ui.dp(66), Gravity.CENTER));
            else cell.addView(v, new FrameLayout.LayoutParams(Ui.dp(52), Ui.dp(52), Gravity.CENTER));
            ctlRow.addView(cell, new LinearLayout.LayoutParams(0, -2, 1f));
        }

        actsRow = new LinearLayout(a);
        actsRow.setOrientation(LinearLayout.HORIZONTAL);
        actsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams arl = new LinearLayout.LayoutParams(-1, -2);
        arl.topMargin = Ui.dp(22);
        lower.addView(actsRow, arl);
        int[] kinds = {PhoneNowIcon.LYRICS, PhoneNowIcon.VIZ, PhoneNowIcon.QUEUE, PhoneNowIcon.INFO};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            actIcon[i] = new PhoneNowIcon(a, kinds[i], 19);
            actBtn[i] = new FrameLayout(a);
            actBtn[i].addView(actIcon[i], new FrameLayout.LayoutParams(-1, -1));
            tap(actBtn[i], () -> setMode(mode == actMode[idx] ? M_A : actMode[idx]));
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(40));
            if (i > 0) bl.leftMargin = Ui.dp(14);
            actsRow.addView(actBtn[i], bl);
        }
        // Spotify-like: the song's music video, shown only when the library has one (checkVideo)
        mvBtn = new FrameLayout(a);
        PhoneNowIcon mvIcon = new PhoneNowIcon(a, PhoneNowIcon.VIDEO, 19);
        mvIcon.setColor(0xFFF0F0F2);
        mvBtn.addView(mvIcon, new FrameLayout.LayoutParams(-1, -1));
        mvBtn.setBackground(Ui.oval(0x1FFFFFFF, 0, 0));
        mvBtn.setContentDescription("Musikvideo");
        mvBtn.setVisibility(GONE);
        tap(mvBtn, () -> {
            if (mvView.on()) { mvView.stop(); resumeSong(); }
            else if (mv != null) { songWasPlaying = ap.wantsPlay(); ap.pause(); placeVideo(); mvView.start(mv.id, 0); }
            paintVideoBtn();
        });
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(40));
        ml.leftMargin = Ui.dp(14);
        actsRow.addView(mvBtn, ml);
        lower.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (getHeight() == 0) return;
            int bm = getHeight() - t + Ui.dp(8);
            LayoutParams p = (LayoutParams) pane.getLayoutParams();
            if (Math.abs(p.bottomMargin - bm) > 1) { p.bottomMargin = bm; pane.setLayoutParams(p); }
        });

        applyLayout(M_A);
        ap.addListener(this);
        PhoneFav.add(this);
        bind(true);
    }

    /** The favourite heart (Jellyfin favourite of the playing track). */
    private PhoneNowIcon heart(int iconDp) {
        PhoneNowIcon h = new PhoneNowIcon(a, PhoneNowIcon.HEART, iconDp);
        h.setContentDescription("Favorit");
        tap(h, () -> {
            AudioPlayer.Track t = ap.current();
            if (t == null || book || t.isExternal()) return;
            h.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            PhoneFav.toggle(a, jf, t);
        });
        return h;
    }

    private void paintHearts() {
        AudioPlayer.Track t = ap.current();
        boolean fav = t != null && !book && !ext && PhoneFav.is(t);
        for (PhoneNowIcon h : new PhoneNowIcon[] {heartA, heartC}) {
            h.setFilled(fav);
            h.setColor(fav ? 0xFF1ED760 : 0xFFF0F0F2);
            h.setVisibility(book || ext ? GONE : VISIBLE);
        }
    }

    @Override public void favChanged(String id) {
        if (!destroyed) paintHearts();
    }

    // ------------------------------------------------------------------ helpers
    private static android.graphics.Bitmap noArt;

    /** Cover of any track: Jellyfin art, the picture of a radio station / podcast (plain GET, never with the Jellyfin token), else a neutral glyph tile. */
    static void art(RoundImage v, AudioPlayer.Track t, Jf.Pic jelly) {
        if (!t.isExternal()) { Img.into(v, jelly); return; }
        if (t.imageUrl != null && !t.imageUrl.isEmpty()) { Img.into(v, new Jf.Pic(t.imageUrl, null)); return; }
        v.setTag(null);
        if (noArt == null) {
            int px = Ui.dp(96);
            noArt = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(noArt);
            c.drawColor(0xFF1C1C20);
            PhoneNowIcon g = new PhoneNowIcon(v.getContext(), PhoneNowIcon.RADIO, 40);
            g.setColor(0x80FFFFFF);
            g.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY));
            g.layout(0, 0, px, px);
            g.draw(c);
        }
        v.set(noArt, false);
    }

    /** Tap target with a short dip while the finger is down (Press.click only reacts to keys). */
    static void tap(View v, Runnable r) {
        Press.click(v, 1f, .94f, r);
        v.setOnTouchListener((x, e) -> {
            int m = e.getActionMasked();
            if (m == MotionEvent.ACTION_DOWN && Press.motion(x)) x.animate().scaleX(.94f).scaleY(.94f).setDuration(80).start();
            else if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) x.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
            return false;
        });
    }

    private View menuButton() {
        PhoneNowIcon d = new PhoneNowIcon(a, PhoneNowIcon.DOTS, 22);
        d.setColor(0xFFF0F0F2);
        tap(d, this::showMenu);
        return d;
    }

    private ScrollView scroller() {
        ScrollView s = new ScrollView(a);
        s.setVerticalScrollBarEnabled(false);
        s.setOverScrollMode(OVER_SCROLL_NEVER);
        s.setVisibility(GONE);
        pane.addView(s, new LayoutParams(-1, -1));
        return s;
    }

    // ------------------------------------------------------------------ lifecycle
    @Override void resume() {
        if (destroyed) return; // executors are shut down then (PH-57)
        resumed = true;
        ap.addListener(this);
        ui.removeCallbacks(clock);
        ui.post(clock);
        startKb();
        viz.run(mode == M_VIZ && !book && ap.playing());
        bind(false);
    }

    @Override void pause() {
        resumed = false;
        ui.removeCallbacks(clock);
        if (kb != null) kb.pause();
        viz.run(false);
    }

    @Override void destroy() {
        destroyed = true;
        ap.removeListener(this);
        if (mvView.on()) { mvView.stop(); resumeSong(); } // closing "Läuft gerade" while the video plays: back to the song
        PhoneFav.remove(this);
        ui.removeCallbacksAndMessages(null);
        if (kb != null) { kb.cancel(); kb = null; }
        viz.run(false);
        io.shutdownNow();
        lyr.set(null);
    }

    @Override boolean handleKey(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && e.getAction() == KeyEvent.ACTION_DOWN) {
            if (mode != M_A) { setMode(M_A); return true; }
        }
        return false;
    }

    /** Close without the "panel first" rule of handleKey (⌄ and swipe down). */
    private void closeNow() {
        if (destroyed) return;
        mode = M_A;
        a.back();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        post(() -> {
            LayoutParams cp = (LayoutParams) cover.getLayoutParams();
            cp.width = Math.round(w * 1.12f); // like the preview's inset -6 %
            cp.height = Math.round(h * 1.12f);
            cover.setLayoutParams(cp);
        });
    }

    private void startKb() {
        if (kb == null && Press.motion(this)) {
            kb = ValueAnimator.ofFloat(0f, 1f);
            kb.setDuration(22_000);
            kb.setRepeatCount(ValueAnimator.INFINITE);
            kb.setRepeatMode(ValueAnimator.REVERSE);
            kb.setInterpolator(new AccelerateDecelerateInterpolator());
            kb.addUpdateListener(an -> {
                float t = (float) an.getAnimatedValue(), s = 1.05f + .11f * t;
                cover.setScaleX(s);
                cover.setScaleY(s);
                cover.setTranslationX((-.02f + .05f * t) * cover.getWidth());
                cover.setTranslationY((.01f - .03f * t) * cover.getHeight());
            });
            kb.start();
        } else if (kb != null) kb.resume();
    }

    @Override public void changed(int what) {
        if (destroyed) return;
        if (mvView.on() && ap.wantsPlay()) { songWasPlaying = false; mvView.stop(); paintVideoBtn(); } // the song was started elsewhere (headset, notification)
        if ((what & AudioPlayer.TRACK) != 0) bind(false);
        if ((what & AudioPlayer.QUEUE) != 0 && mode == M_Q) { if (qDrag) qDirty = true; else buildList(); }
        paintPlay();
        viz.run(resumed && mode == M_VIZ && ap.playing());
        if ((what & AudioPlayer.STATE) != 0) tick(true);
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed) return;
            tick(false);
            ui.postDelayed(this, 100); // the lyrics run on their own frame loop (LyricsView.setClock)
        }
    };

    private void tick(boolean force) {
        if (live) { if (force) { tcur.setText(""); ttot.setText(""); } return; } // radio: no position, no length
        boolean vid = mvView.on(); // the video plays with its own sound: the bar and the times show the video
        long pos = vid ? mvView.pos() : ap.positionMs(), dur = vid ? mvView.dur() : ap.durationMs();
        if (vid) paintPlay();
        if (!seek.scrubbing()) {
            seek.set(dur > 0 ? (float) pos / dur : 0);
            int sec = (int) (pos / 1000);
            if (sec != shownSec || force) { shownSec = sec; tcur.setText(AudioLogic.clock(pos)); }
        }
        ttot.setText(AudioLogic.clock(dur));
        if (mode == M_LYR && lyrics != null) lyr.kick(); // play/pause/seek: the frame loop takes it from here
        if (book) { AudioPlayer.Track t = ap.current(); if (t != null && t.chapMs.length > 0) { int c = ap.chapter(); if (c != chapShown) { chapShown = c; bindTexts(t); } } }
    }

    private void paintPlay() {
        playBtn.setKind((mvView.on() ? mvView.videoPlaying() : ap.wantsPlay()) ? Ico.PAUSE : Ico.PLAY);
        float sp = ap.speed();
        speedPill.setText(live ? "LIVE" : AudioPanels.speedText(sp));
        speedPill.setVisibility(live || book || pod || Math.abs(sp - 1f) > .001f ? VISIBLE : INVISIBLE); // music at 1.0×: quiet (the ··· menu has it)
        boolean skip = book || pod;
        shuffle.setVisibility(live ? INVISIBLE : VISIBLE);
        repeat.setVisibility(live ? INVISIBLE : VISIBLE);
        prev.setVisibility((live || pod) && ap.q.size() <= 1 ? INVISIBLE : VISIBLE); // a station list can skip, a single station / episode cannot
        next.setVisibility(prev.getVisibility());
        if (!skip) shuffle.setKind(ap.smart() ? Ico.SMART : Ico.SHUFFLE);
        shuffle.setColor(!skip && ap.shuffle() ? 0xFFFFFFFF : 0xFFF0F0F2);
        repeat.setKind(skip ? Ico.FWD : ap.repeat() == AudioLogic.REPEAT_ONE ? Ico.REPEAT_ONE : Ico.REPEAT);
        repeat.setColor(!skip && ap.repeat() != AudioLogic.REPEAT_OFF ? 0xFFFFFFFF : 0xFFF0F0F2);
        shuffle.setAlpha(!skip && !ap.shuffle() ? .38f : 1f);
        repeat.setAlpha(!skip && ap.repeat() == AudioLogic.REPEAT_OFF ? .38f : 1f);
    }

    // ------------------------------------------------------------------ track data
    private FrameLayout mvBtn;
    private MusicVideoView mvView;
    private LinearLayout titleTx;
    private String mvFor;
    private Jf.Item mv;

    /** The video box: full width minus margins, 16:9, centred in the free space between the top bar and the title. */
    private void placeVideo() {
        if (mvView.getParent() == null) addView(mvView, indexOfChild(shadeC) + 1, new LayoutParams(0, 0, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        int top = Ui.dp(96);
        int[] me = new int[2], tt = new int[2];
        getLocationInWindow(me);
        titleTx.getLocationInWindow(tt);
        int bottom = tt[1] - me[1] - Ui.dp(16);
        int w = getWidth(), h = Math.min(Math.round(w * mvView.aspect()), Math.max(Ui.dp(120), bottom - top)); // edge to edge
        LayoutParams lp = (LayoutParams) mvView.getLayoutParams();
        lp.width = w; lp.height = h;
        lp.topMargin = top + Math.max(0, (bottom - top - h) / 2);
        mvView.setLayoutParams(lp);
    }

    private boolean songWasPlaying;

    /** The video ended or was closed: the song goes on if it was playing before. */
    private void resumeSong() { if (songWasPlaying) { songWasPlaying = false; ap.play(); } }

    /** The video in the full player (its own controls, landscape); the song stays paused. */
    private void fullVideo() {
        if (mv == null || !mvView.on()) return;
        long ms = mvView.pos();
        songWasPlaying = false; // the video goes on in the full player; the song stays paused
        mvView.stop();
        paintVideoBtn();
        PlayerActivity.play(a, mv.id, ms * PlayerLogic.TICKS_PER_MS);
    }

    private void paintVideoBtn() {
        boolean on = mvView.on();
        cover.animate().alpha(on ? .12f : 1f).setDuration(300).start(); // the video stands on a dark stage, the cover only glows behind
        mvBtn.setBackground(Ui.oval(on ? 0xFFFFFFFF : 0x1FFFFFFF, 0, 0));
        ((PhoneNowIcon) mvBtn.getChildAt(0)).setColor(on ? 0xFF000000 : 0xFFF0F0F2);
    }

    /** Looks up the playing song's music video once per track; the button appears only if there is one. */
    private void checkVideo(AudioPlayer.Track t) {
        final String key = t.id();
        if (key.equals(mvFor)) return;
        mvFor = key;
        mv = null;
        mvView.stop(); // next song: back to its cover
        paintVideoBtn();
        mvBtn.setVisibility(GONE);
        if (t.isBook() || t.isExternal()) return;
        final String title = t.title, artist = t.artist;
        new Thread(() -> {
            Jf.Item v = null;
            try { v = a.jf.musicVideoFor(title, artist); } catch (Exception ignored) {}
            android.util.Log.i("ffmusicvideo", v != null ? "found for this song" : "none for this song");
            final Jf.Item f = v;
            ui.post(() -> { if (destroyed || f == null || !key.equals(mvFor)) return; mv = f; mvBtn.setVisibility(VISIBLE); MusicVideoView.prefetch(a.jf, f.id, true); }); // warm the stream: the video starts without a long wait
        }, "ff-musicvideo").start();
    }

    private void bind(boolean first) {
        AudioPlayer.Track t = ap.current();
        if (t == null) { if (!destroyed) ui.post(this::closeNow); return; }
        checkVideo(t);
        boolean nb = t.isBook(), ne = t.isExternal(), np = t.isPodcast(), nl = ne && ap.isLive();
        if (first || nb != book || ne != ext || np != pod || nl != live) {
            book = nb; ext = ne; pod = np; live = nl;
            shuffle.setKind(nb || np ? Ico.BACK : Ico.SHUFFLE);
            shuffle.setLabel(nb ? String.valueOf(ap.backSec) : np ? "30" : "");
            repeat.setLabel(nb ? String.valueOf(ap.fwdSec) : np ? "30" : "");
            seek.setVisibility(live ? GONE : VISIBLE);
            speedPill.setTextColor(live ? 0xFF000000 : 0xFFF0F0F2);
            speedPill.setBackground(Ui.box(live ? 0xFFFFFFFF : 0x26FFFFFF, 12, 0, 0));
            buildButtons();
        }
        paintPlay();
        paintHearts();
        if (t.id().equals(trackId) && !first) { bindTexts(t); return; }
        trackId = t.id();
        chapShown = -2;
        lyricOffsetMs = jf.prefs.getLong("lyr_off_" + trackId, 0);
        paintOffset();
        bindTexts(t);
        int hpx = Math.min(2600, Math.round(getResources().getDisplayMetrics().heightPixels * 1.1f));
        Jf.Pic big = Jf.poster(t.it, hpx);
        cover.setVisibility(ext ? INVISIBLE : VISIBLE); // station / show logos are small and square: no blown-up crop, plain dark page
        if (!ext) art(cover, t, big);
        logo.setVisibility(ext ? VISIBLE : GONE);
        if (ext) art(logo, t, big);
        art(miniCover, t, MusicUi.pic(t.it, 44));
        final String id = trackId;
        String bigUrl = ext ? t.imageUrl : big.url;
        if (bigUrl != null && !bigUrl.isEmpty()) Img.get(a, bigUrl, b -> {
            if (b == null || destroyed || !id.equals(trackId)) return;
            accent = MusicUi.accent(b);
            viz.color(accent);
            lyr.setAccent(MusicUi.light(accent));
        });
        loadLyrics(t);
        if (!book && !ext) fetchDetail(t);
        if (mode == M_Q) { if (qDrag) qDirty = true; else buildList(); }
        buildInfo();
    }

    private void bindTexts(AudioPlayer.Track t) {
        title.setText(t.title);
        headTitle.setText(t.title);
        String who;
        if (ext) { // radio: song / station, podcast: episode / show
            who = t.artist;
            artist.setText(t.artist);
            topSub.setText(t.album);
        } else if (book) {
            who = t.artist.isEmpty() ? t.album : t.artist;
            int c = ap.chapter();
            String line = t.chapMs.length > 0 && c >= 0 ? (t.chapName[c].isEmpty() ? "Kapitel " + (c + 1) : t.chapName[c]) + " · " + (c + 1) + "/" + t.chapMs.length
                    : "Kapitel " + (t.bookIndex + 1) + (ap.q.size() > 1 ? " von " + ap.q.size() : "");
            artist.setText(who + (who.isEmpty() ? "" : " · ") + line);
            topSub.setText("Hörbuch · " + (t.album.isEmpty() ? t.title : t.album));
        } else {
            who = t.artist;
            artist.setText(t.artist + (t.album.isEmpty() ? "" : (t.artist.isEmpty() ? "" : " · ") + t.album));
            topSub.setText(ap.journey != null ? ap.journey : t.album.isEmpty() ? "" : "Album · " + t.album);
        }
        headArtist.setText(who);
        if (mode == M_A) topTitle.setText("Läuft gerade");
        chips.removeAllViews();
        if (ext || !jf.prefs.getBoolean("showQuality", true)) return;
        if (book) {
            long left = t.bookTotalMs > 0 ? t.bookTotalMs - ap.bookPositionMs() : t.runMs - ap.positionMs();
            if (left > 0) chip(AudioLogic.left(left));
            return;
        }
        String c = t.codec == null ? "" : t.codec.toUpperCase(Locale.ROOT);
        if (c.isEmpty()) return;
        boolean lossless = c.equals("FLAC") || c.equals("ALAC") || c.startsWith("PCM") || c.equals("WAV");
        StringBuilder sb = new StringBuilder(c.equals("VORBIS") ? "OGG" : c);
        if (t.bits > 0 && t.hz > 0 && lossless) sb.append(" · ").append(t.bits).append("/").append(t.hz % 1000 == 0 ? String.valueOf(t.hz / 1000) : String.format(Locale.ROOT, "%.1f", t.hz / 1000f));
        if (t.bitrate > 0) sb.append(" · ").append(AudioLogic.kbits(t.bitrate));
        chip(sb.toString());
        if (lossless && (t.bits >= 24 || t.hz > 48000)) chip("Hi-Res");
    }

    private void chip(String s) {
        TextView c = Ui.text(a, s, 11, 0xFFF0F0F2, Ui.MEDIUM);
        c.setSingleLine(true);
        c.setPadding(Ui.dp(6), Ui.dp(2), Ui.dp(6), Ui.dp(2));
        c.setBackground(Ui.box(0, 4, 0x73FFFFFF, Math.max(1, Ui.dp(1))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        if (chips.getChildCount() > 0) lp.leftMargin = Ui.dp(6);
        chips.addView(c, lp);
    }

    /** The queue only carries what the list query had; the full item brings codec, bit depth, rates and size. */
    private void fetchDetail(AudioPlayer.Track t) {
        if (t.codec != null && t.bits > 0 && t.size > 0) return;
        io.execute(() -> {
            try {
                JSONObject o = api.detail(t.id());
                ui.post(() -> {
                    if (destroyed) return;
                    t.fill(o);
                    JSONObject ud = o.optJSONObject("UserData");
                    if (ud != null) PhoneFav.learn(t, ud.optBoolean("IsFavorite"));
                    if (t.id().equals(trackId)) { bindTexts(t); buildInfo(); paintHearts(); }
                });
            } catch (Exception ignored) {}
        });
    }

    // ------------------------------------------------------------------ lyrics (like the TV page: lines first, words swap in)
    private void loadLyrics(AudioPlayer.Track t) {
        lyrics = null;
        lyr.set(null);
        lyricsFor = t.id();
        trans = null;
        hideOff.run();
        lyrMsg.setText("");
        if (book || ext) return;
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
                lyrMsg.setVisibility(l != null || mode != M_LYR ? GONE : VISIBLE);
                lyrOff.setVisibility(l != null && mode == M_LYR && offEdit ? VISIBLE : GONE);
                tick(true);
                if (l != null) words(id, l);
            });
        });
    }

    private void words(String id, Lyrics base) {
        if (NO_WORDS.contains(id) || wordFails >= 3 || !lyr.words) return;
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
            } catch (Exception e) { wordFails++; }
            if (none) NO_WORDS.add(id);
            final Lyrics f = w;
            if (f != null) ui.post(() -> { if (!destroyed && id.equals(lyricsFor) && lyrics == base) { lyrics = f; if (trans == null) { lyr.swap(f); tick(true); } } });
        });
    }

    private String statusUrl() {
        String s = jf.prefs.getString("statusUrl", "");
        if (!s.isEmpty()) return s;
        try {
            java.net.URI u = new java.net.URI(Jf.base);
            return u.getHost() == null ? null : "http://" + u.getHost() + ":8095/status.json";
        } catch (Exception e) { return null; }
    }

    // ------------------------------------------------------------------ modes (A = player, 1..4 = variant C with a pane)
    private void buildButtons() {
        int[] modes = live ? new int[] {M_VIZ} : ext ? new int[] {M_VIZ, M_Q} : book ? new int[] {M_Q, M_INFO} : new int[] {M_LYR, M_VIZ, M_Q, M_INFO};
        int[] kinds = live ? new int[] {PhoneNowIcon.VIZ} : ext ? new int[] {PhoneNowIcon.VIZ, PhoneNowIcon.QUEUE} : book ? new int[] {PhoneNowIcon.BOOK, PhoneNowIcon.INFO} : new int[] {PhoneNowIcon.LYRICS, PhoneNowIcon.VIZ, PhoneNowIcon.QUEUE, PhoneNowIcon.INFO};
        for (int i = 0; i < 4; i++) {
            boolean used = i < modes.length;
            actMode[i] = used ? modes[i] : -1;
            actBtn[i].setVisibility(used ? VISIBLE : GONE);
            if (!used) continue;
            actBtn[i].removeAllViews(); // the same four round buttons serve both kinds: other icon, other pane
            actIcon[i] = new PhoneNowIcon(a, kinds[i], 19);
            actBtn[i].addView(actIcon[i], new FrameLayout.LayoutParams(-1, -1));
        }
        if (book && (mode == M_LYR || mode == M_VIZ) || ext && (mode == M_LYR || mode == M_INFO) || live && mode == M_Q) {
            mode = M_A; // this panel does not exist for the new kind of track
            applyLayout(M_A);
            shadeA.setAlpha(1f);
            shadeC.setAlpha(0f);
            pane.setVisibility(GONE);
        }
        paintButtons();
    }

    private void paintButtons() {
        for (int i = 0; i < 4; i++) {
            if (actMode[i] < 0) continue;
            boolean on = mode == actMode[i];
            actBtn[i].setBackground(Ui.oval(on ? 0xFFFFFFFF : 0x1FFFFFFF, 0, 0));
            actIcon[i].setColor(on ? 0xFF000000 : 0xFFF0F0F2);
        }
    }

    private void setMode(int m) {
        if (m == mode || switching) return;
        switching = true;
        final int target = m;
        lower.animate().alpha(0f).setDuration(110).withEndAction(() -> {
            if (destroyed) return;
            mode = target;
            applyLayout(target);
            lower.animate().alpha(1f).setDuration(140).withEndAction(() -> switching = false).start();
        }).start();
        shadeA.animate().alpha(m == M_A ? 1f : 0f).setDuration(260).start();
        shadeC.animate().alpha(m == M_A ? 0f : 1f).setDuration(260).start();
        if (m == M_A) pane.animate().alpha(0f).setDuration(160).withEndAction(() -> { if (mode == M_A) pane.setVisibility(GONE); }).start();
    }

    private void applyLayout(int m) {
        boolean panel = m != M_A;
        head.setVisibility(panel ? VISIBLE : GONE);
        titleBlock.setVisibility(panel ? GONE : VISIBLE);
        lower.setBackground(panel ? Ui.box(0x8C141418, 24, 0x14FFFFFF, Math.max(1, Ui.dp(1))) : null);
        int pad = Ui.dp(panel ? 16 : 8);
        lower.setPadding(pad, panel ? Ui.dp(14) : 0, pad, panel ? Ui.dp(14) : 0);
        LayoutParams lp = (LayoutParams) lower.getLayoutParams();
        lp.leftMargin = lp.rightMargin = Ui.dp(20);
        lp.bottomMargin = P.bottom + Ui.dp(panel ? 14 : 20);
        lower.setLayoutParams(lp);
        LinearLayout.LayoutParams sl = (LinearLayout.LayoutParams) seek.getLayoutParams();
        sl.topMargin = Ui.dp(panel ? 4 : 10);
        seek.setLayoutParams(sl);
        int ps = Ui.dp(panel ? 56 : 66);
        FrameLayout.LayoutParams pl = (FrameLayout.LayoutParams) playBtn.getLayoutParams();
        pl.width = pl.height = ps;
        playBtn.setLayoutParams(pl);
        LinearLayout.LayoutParams al = (LinearLayout.LayoutParams) actsRow.getLayoutParams();
        al.topMargin = Ui.dp(panel ? 12 : 22);
        actsRow.setLayoutParams(al);
        paintButtons();
        // top bar text
        if (!panel) { topTitle.setText("Läuft gerade"); topSub.setVisibility(VISIBLE); }
        else {
            topTitle.setText(m == M_LYR ? "Liedtext" : m == M_VIZ ? "Visualizer" : m == M_Q ? (book ? "Kapitel" : ap.journey != null ? ap.journey : "Warteschlange") : "Info");
            topSub.setVisibility(GONE);
        }
        // pane
        View[] all = {lyr, viz, qScroll, infoScroll, lyrMsg, vizMsg, lyrOff};
        for (View v : all) v.setVisibility(GONE);
        if (panel) {
            pane.setVisibility(VISIBLE);
            pane.setAlpha(0f);
            pane.animate().alpha(1f).setDuration(220).start();
            View p = m == M_LYR ? lyr : m == M_VIZ ? viz : m == M_Q ? qScroll : infoScroll;
            p.setVisibility(VISIBLE);
            if (m == M_LYR) lyrMsg.setVisibility(lyrics == null ? VISIBLE : GONE);
            lyrOff.setVisibility(m == M_LYR && lyrics != null && offEdit ? VISIBLE : GONE);
            if (m == M_VIZ) {
                boolean off = jf.prefs.getInt("vizStyle", 0) == 2;
                viz.setVisibility(off ? GONE : VISIBLE);
                vizMsg.setVisibility(off ? VISIBLE : GONE);
            }
            if (m == M_Q) buildList();
            if (m == M_INFO) buildInfo();
        }
        viz.run(resumed && m == M_VIZ && ap.playing());
        tick(true);
    }

    // ------------------------------------------------------------------ queue / chapters
    private void buildList() {
        qList.removeAllViews();
        qRows.clear();
        qDirty = false;
        if (destroyed) return;
        AudioPlayer.Track cur = ap.current();
        if (cur == null) return;
        if (book) { buildChapters(cur); return; }
        List<Integer> up = ap.q.upcoming();
        LinearLayout hr = new LinearLayout(a);
        hr.setOrientation(LinearLayout.HORIZONTAL);
        hr.setGravity(Gravity.CENTER_VERTICAL);
        hr.addView(listHead("Als Nächstes"), new LinearLayout.LayoutParams(0, -2, 1f));
        if (!up.isEmpty()) {
            TextView keep = Ui.text(a, "Als Playlist", 13, 0xCCFFFFFF, Ui.MEDIUM);
            keep.setPadding(Ui.dp(12), Ui.dp(4), Ui.dp(12), Ui.dp(4));
            keep.setBackground(Ui.box(0x1AFFFFFF, 12, 0, 0));
            keep.setContentDescription("Warteschlange in einer Playlist speichern");
            tap(keep, () -> { List<String> ids = new ArrayList<>(); for (AudioPlayer.Track x : ap.q.inOrder()) if (!x.isExternal()) ids.add(x.id()); PhoneTrackMenu.pickPlaylist(a, ids); });
            LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-2, -2);
            kl.bottomMargin = kl.rightMargin = Ui.dp(8);
            hr.addView(keep, kl);
            TextView clr = Ui.text(a, "Leeren", 13, 0xCCFFFFFF, Ui.MEDIUM);
            clr.setPadding(Ui.dp(12), Ui.dp(4), Ui.dp(12), Ui.dp(4));
            clr.setBackground(Ui.box(0x1AFFFFFF, 12, 0, 0));
            clr.setContentDescription("Warteschlange leeren außer dem aktuellen Titel");
            tap(clr, this::clearQueue);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
            cl.bottomMargin = Ui.dp(8);
            hr.addView(clr, cl);
        }
        qList.addView(hr, new LinearLayout.LayoutParams(-1, -2));
        qList.addView(queueRow(cur, ap.q.index(), -1), new LinearLayout.LayoutParams(-1, Ui.dp(56)));
        int n = 0;
        for (int i : up) {
            if (n >= 80) break;
            View r = queueRow(ap.q.items.get(i), i, n++);
            qRows.add(r);
            qList.addView(r, new LinearLayout.LayoutParams(-1, Ui.dp(56)));
        }
        if (up.size() > 80) {
            TextView more = Ui.text(a, "… und " + (up.size() - 80) + " weitere", 13, 0x80FFFFFF, Ui.REGULAR);
            more.setPadding(Ui.dp(8), Ui.dp(8), 0, 0);
            qList.addView(more, new LinearLayout.LayoutParams(-1, -2));
        }
        TextView foot = Ui.text(a, footText(), 13, 0x99FFFFFF, Ui.REGULAR);
        foot.setPadding(Ui.dp(12), Ui.dp(12), Ui.dp(12), Ui.dp(12));
        foot.setBackground(Ui.box(0x14FFFFFF, 12, 0, 0));
        tap(foot, () -> { ap.setAutoMix(!ap.autoMix); foot.setText(footText()); });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-2, -2);
        fl.topMargin = Ui.dp(12);
        qList.addView(foot, fl);
    }

    private String footText() { return ap.autoMix ? "Danach: Ähnliche Titel" : "Danach: Ende der Wiedergabe"; }

    private TextView listHead(String s) {
        TextView h = Ui.text(a, s, 13, 0x80FFFFFF, Ui.MEDIUM);
        h.setPadding(Ui.dp(4), 0, 0, Ui.dp(8));
        return h;
    }

    /**
     * One row of the queue. upPos = position among the upcoming tracks, -1 for the playing one. Tap plays it, long press opens the track
     * menu, swipe to the left removes it, the handle on the right drags it to another place.
     */
    private View queueRow(AudioPlayer.Track t, int itemIdx, int upPos) {
        final boolean current = upPos < 0;
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(6), 0, Ui.dp(2), 0);
        r.setBackground(current ? Ui.box(0x1FFFFFFF, 12, 0, 0) : null);
        RoundImage c = new RoundImage(a, Ui.dp(6));
        art(c, t, MusicUi.pic(t.it, 44));
        r.addView(c, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(MusicUi.text(a, t.title, 15, Ui.TEXT, current ? Ui.BOLD : Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
        tx.addView(MusicUi.text(a, (ap.isExtra(t) ? "Vorschlag  ·  " : "") + t.artist, 13, 0x99FFFFFF, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
        xl.leftMargin = Ui.dp(12);
        r.addView(tx, xl);
        r.addView(Ui.text(a, t.runMs > 0 ? AudioLogic.clock(t.runMs) : "", 12, 0x80FFFFFF, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        if (!current) {
            PhoneNowIcon grip = new PhoneNowIcon(a, PhoneNowIcon.HANDLE, 20);
            grip.setColor(0x99FFFFFF);
            grip.setContentDescription("Verschieben");
            attachDrag(grip, r, upPos);
            r.addView(grip, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(56)));
        } else r.addView(new View(a), new LinearLayout.LayoutParams(Ui.dp(10), 1));
        tap(r, () -> { if (!current) ap.jumpTo(itemIdx); });
        if (!current) PhoneSwipe.remove(r, () -> removeWithUndo(t, itemIdx, upPos));
        r.setOnLongClickListener(v -> {
            r.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            PhoneTrackMenu.show(a, t, true, this::closeNow, current ? null : s -> s.row(PhoneNowIcon.CLOSE, "Aus der Warteschlange entfernen", null, () -> removeWithUndo(t, itemIdx, upPos)));
            return true;
        });
        return r;
    }

    // ---- drag to reorder (the handle on the right of an upcoming row)
    private float dragStartY, dragStartScroll, dragRawY;
    private int dragPos, dragTo;
    private View dragRow;

    private void attachDrag(View grip, View row, int pos) {
        grip.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    qDrag = true;
                    dragRow = row;
                    dragPos = dragTo = pos;
                    dragStartY = dragRawY = e.getRawY();
                    dragStartScroll = qScroll.getScrollY();
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    row.setBackground(Ui.box(0xFF2C2C30, 12, 0, 0));
                    row.setTranslationZ(Ui.dp(6));
                    row.animate().scaleX(1.02f).scaleY(1.02f).setDuration(100).start();
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    ui.post(dragScroll);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (qDrag && row == dragRow) { dragRawY = e.getRawY(); applyDrag(); }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!qDrag || row != dragRow) return true;
                    qDrag = false;
                    ui.removeCallbacks(dragScroll);
                    boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                    int from = dragPos, to = dragTo;
                    boolean stale = qDirty; // the queue changed under the finger: do not move by old positions
                    dragRow = null;
                    if (up && !stale && to != from) {
                        row.setTranslationY((to - from) * Ui.dp(56)); // already where the rebuilt list will show it
                        if (!ap.move(from, to)) buildList();
                    } else buildList();
                    return true;
                }
                default:
                    return true;
            }
        });
    }

    /** Dragged row follows the finger; the rows it passes make room (one row height up or down). */
    private void applyDrag() {
        if (dragRow == null) return;
        int h = Ui.dp(56), n = qRows.size();
        float dy = (dragRawY - dragStartY) + (qScroll.getScrollY() - dragStartScroll);
        dy = Math.max(-dragPos * h, Math.min((n - 1 - dragPos) * h, dy));
        dragRow.setTranslationY(dy);
        int to = Math.max(0, Math.min(n - 1, dragPos + Math.round(dy / h)));
        if (to == dragTo) return;
        dragTo = to;
        for (int i = 0; i < n; i++) {
            if (i == dragPos) continue;
            float shift = dragPos < to && i > dragPos && i <= to ? -h : dragPos > to && i >= to && i < dragPos ? h : 0;
            qRows.get(i).animate().translationY(shift).setDuration(120).start();
        }
        dragRow.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }

    /** Near the top or bottom edge of the list the list scrolls by itself while a row is dragged. */
    private final Runnable dragScroll = new Runnable() {
        @Override public void run() {
            if (!qDrag || destroyed) return;
            int[] loc = new int[2];
            qScroll.getLocationOnScreen(loc);
            int edge = Ui.dp(64);
            float top = loc[1], bottom = loc[1] + qScroll.getHeight();
            int step = 0;
            if (dragRawY < top + edge) step = -Math.round(Ui.dp(10) * Math.min(1f, (top + edge - dragRawY) / edge));
            else if (dragRawY > bottom - edge) step = Math.round(Ui.dp(10) * Math.min(1f, (dragRawY - (bottom - edge)) / edge));
            if (step != 0) { int before = qScroll.getScrollY(); qScroll.scrollBy(0, step); if (qScroll.getScrollY() != before) applyDrag(); }
            ui.postDelayed(this, 16);
        }
    };

    private void buildChapters(AudioPlayer.Track cur) {
        if (cur.chapMs.length > 0) {
            int now = ap.chapter();
            for (int i = 0; i < Math.min(cur.chapMs.length, 400); i++) {
                final int k = i;
                String nm = cur.chapName[i].isEmpty() ? "Kapitel " + (i + 1) : cur.chapName[i];
                qList.addView(chapterRow(nm, AudioLogic.clock(cur.chapMs[i]), i == now, () -> ap.seekTo(cur.chapMs[k])), new LinearLayout.LayoutParams(-1, Ui.dp(48)));
            }
        } else {
            int now = ap.q.index();
            for (int i = 0; i < Math.min(ap.q.size(), 400); i++) {
                final int k = i;
                AudioPlayer.Track t = ap.q.items.get(i);
                qList.addView(chapterRow(t.title.isEmpty() ? "Kapitel " + (i + 1) : t.title, t.runMs > 0 ? AudioLogic.clock(t.runMs) : "", i == now, () -> ap.jumpTo(k)), new LinearLayout.LayoutParams(-1, Ui.dp(48)));
            }
        }
    }

    private View chapterRow(String name, String time, boolean current, Runnable go) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        r.setBackground(current ? Ui.box(0x1FFFFFFF, 12, 0, 0) : null);
        r.addView(MusicUi.text(a, name, 15, current ? 0xFFFFFFFF : 0xFFF0F0F2, current ? Ui.BOLD : Ui.MEDIUM), new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(Ui.text(a, time, 13, 0x80FFFFFF, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        tap(r, go);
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
        String codec = t.codec == null ? "" : t.codec.toUpperCase(Locale.ROOT);
        rows.add(new String[] {"Format", codec.equals("VORBIS") ? "OGG" : codec});
        if (t.bitrate > 0) rows.add(new String[] {"Bitrate", AudioLogic.kbits(t.bitrate)});
        if (t.bits > 0) rows.add(new String[] {"Bittiefe", t.bits + " Bit"});
        if (t.hz > 0) rows.add(new String[] {"Abtastrate", (t.hz % 1000 == 0 ? String.valueOf(t.hz / 1000) : String.format(Locale.GERMAN, "%.1f", t.hz / 1000f)) + " kHz"});
        if (t.channels > 0) rows.add(new String[] {"Kanäle", AudioLogic.channels(t.channels)});
        if (t.size > 0) rows.add(new String[] {"Dateigröße", String.format(Locale.GERMAN, "%.1f MB", t.size / 1048576.0)});
        rows.add(new String[] {"Wiedergabe", t.transcoded || !t.directOk() ? "Transkodiert" : "Direkt"});
        if (!book && t.plays > 0) rows.add(new String[] {"Wiedergaben", t.plays + "×"});
        for (String[] r : rows) {
            if (r[1] == null || r[1].isEmpty()) continue;
            LinearLayout line = new LinearLayout(a);
            line.setOrientation(LinearLayout.HORIZONTAL);
            TextView k = Ui.text(a, r[0], 15, 0x80FFFFFF, Ui.REGULAR);
            TextView v = Ui.text(a, r[1], 15, 0xFFF0F0F2, Ui.MEDIUM);
            line.addView(k, new LinearLayout.LayoutParams(Ui.dp(110), -2));
            LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(0, -2, 1f);
            vl.leftMargin = Ui.dp(8);
            line.addView(v, vl);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
            ll.bottomMargin = Ui.dp(14);
            infoList.addView(line, ll);
        }
    }

    // ------------------------------------------------------------------ ··· menu
    /** The ··· of Läuft gerade: the track menu with the sleep timer as one more row (an audiobook only has the timer). */
    private void showMenu() {
        AudioPlayer.Track t = ap.current();
        if (t == null) return;
        PhoneTrackMenu.show(a, t, !book, this::closeNow, s -> {
            if (!book && !ext) s.row(PhoneNowIcon.CAST, "Abspielen auf …", null, this::castHere);
            if (!book && !ext) s.row(PhoneNowIcon.CAST, "Auf Fernseher weiter", null, () -> Handoff.musicToTv(a, ap));
            if (!live) s.row(PhoneNowIcon.SPEED, book ? "Hörbuch-Tempo" : "Wiedergabetempo", AudioPanels.speedText(ap.speed()), () -> AudioPanels.phoneSpeed(a, ap));
            s.row(PhoneNowIcon.EQ, "Klang", ap.fx != null && ap.fx.supported() && ap.fx.on() ? "Equalizer an" : null, () -> AudioPanels.phoneSound(a, ap));
            s.row(PhoneNowIcon.TIMER, "Einschlaftimer", sleepSmall(), this::showSleep);
            if (lyrics != null) {
                s.row(PhoneNowIcon.LYRICS, trans == null ? "Liedtext übersetzen" : "Originaltext zeigen", null, () -> { setMode(M_LYR); translate(); });
                s.row(PhoneNowIcon.LYRICS, "Liedtext-Versatz", lyricOffsetMs == 0 ? null : offText(), () -> { setMode(M_LYR); editOffset(); });
            }
        });
    }

    /** Plays this track and the next ones (up to 50) on another device; the phone pauses once the page of the remote is open. */
    private void castHere() {
        AudioPlayer.Track cur = ap.current();
        if (cur == null) return;
        List<String> ids = new ArrayList<>();
        ids.add(cur.id());
        for (AudioPlayer.Track t : ap.upcoming()) { if (ids.size() >= 50) break; ids.add(t.id()); }
        PhoneRemote.cast(a, ids, ap.positionMs() * 10_000L, ap::pause);
    }

    /** Short state of the sleep timer for the menu row. */
    private String sleepSmall() { return AudioPanels.sleepState(ap); }

    /** Remaining time shown in the sleep sheet's header (asked again every second while it is open). */
    private String sleepLine() {
        int m = ap.sleepMode();
        if (m == 0) return "Der Timer ist aus.";
        long left = ap.sleepLeftMs() + 999;
        return m == 2 ? "Pausiert am Ende " + (book ? "der Datei" : "des Titels") + ", noch " + AudioLogic.clock(left)
                : m == 3 ? "Pausiert am Ende des Kapitels, noch " + AudioLogic.clock(left) : "Pausiert in " + AudioLogic.clock(left);
    }

    private void showSleep() {
        PhoneSheet s = PhoneSheet.of(a).header(null, "Einschlaftimer", "").live(this::sleepLine);
        int def = ap.defaultSleepMinutes(); // the setting "Einschlaftimer" marks its time (0 = ask: nothing marked)
        AudioPlayer.Track t = ap.current();
        if (book && t != null && t.chapMs.length > 0)
            s.row(PhoneNowIcon.BOOK, "Ende des Kapitels", null, () -> { ap.sleepAtEndOfChapter(); PhoneTrackMenu.say(a, "Pausiert am Ende des Kapitels"); }).checked(ap.sleepMode() == 3);
        for (int min : AudioPanels.sleepChoices(def)) {
            s.row(PhoneNowIcon.TIMER, min + " Minuten", min == def && ap.sleepMode() == 0 ? "Standard" : null, () -> { ap.sleepIn(min); PhoneTrackMenu.say(a, "Pausiert in " + min + " Minuten"); })
                    .checked(min == def && ap.sleepMode() == 0);
        }
        if (!live) s.row(PhoneNowIcon.TIMER, book ? "Ende der Datei" : "Ende des Titels", null, () -> { ap.sleepAtEndOfTrack(); PhoneTrackMenu.say(a, "Pausiert am Ende " + (book ? "der Datei" : "des Titels")); }).checked(ap.sleepMode() == 2);
        if (ap.sleepMode() != 0) s.row(PhoneNowIcon.CLOSE, "Timer ausschalten", null, () -> { ap.cancelSleep(); PhoneTrackMenu.say(a, "Einschlaftimer aus"); }).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
        s.show();
    }

    // ------------------------------------------------------------------ queue undo, lyrics offset
    /** Removes an upcoming track and offers "Rückgängig" for a few seconds (puts it back at the same place). */
    private void removeWithUndo(AudioPlayer.Track t, int itemIdx, int upPos) {
        if (!ap.remove(itemIdx)) { buildList(); return; }
        snack("Entfernt: " + t.title, () -> ap.reinsert(Math.max(0, upPos), t));
    }

    private void clearQueue() {
        List<AudioPlayer.Track> gone = ap.upcoming();
        if (gone.isEmpty()) return;
        ap.clearUpcoming();
        snack(gone.size() == 1 ? "1 Titel entfernt" : gone.size() + " Titel entfernt", () -> { for (int i = 0; i < gone.size(); i++) ap.reinsert(i, gone.get(i)); });
    }

    private final Runnable snackHide = () -> { if (snack != null) snack.animate().alpha(0f).translationY(Ui.dp(12)).setDuration(180).withEndAction(() -> snack.setVisibility(GONE)).start(); };

    /** Small bar above the controls: text and "Rückgängig" (4 s). */
    private void snack(String text, Runnable undo) {
        if (snack == null) {
            snack = Ui.text(a, "", 14, 0xFFFFFFFF, Ui.MEDIUM);
            snack.setSingleLine(true);
            snack.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            snack.setGravity(Gravity.CENTER_VERTICAL);
            snack.setPadding(Ui.dp(16), 0, Ui.dp(16), 0);
            snack.setBackground(Ui.box(0xF22C2C30, 14, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
            snack.setElevation(Ui.dp(8));
            LayoutParams sl = new LayoutParams(-1, Ui.dp(48), Gravity.TOP);
            sl.leftMargin = sl.rightMargin = Ui.dp(20);
            sl.topMargin = P.top + Ui.dp(P.TOP_GAP + 44 + 8);
            addView(snack, sl);
        }
        android.text.SpannableString sp = new android.text.SpannableString(text + "     Rückgängig");
        sp.setSpan(new android.text.style.ForegroundColorSpan(0xFF1ED760), text.length() + 5, sp.length(), 0);
        sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), text.length() + 5, sp.length(), 0);
        snack.setText(sp);
        snack.setOnClickListener(v -> { ui.removeCallbacks(snackHide); undo.run(); v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); snackHide.run(); });
        snack.setVisibility(VISIBLE);
        snack.setAlpha(0f);
        snack.setTranslationY(-Ui.dp(12));
        snack.animate().alpha(1f).translationY(0).setDuration(200).start();
        ui.removeCallbacks(snackHide);
        ui.postDelayed(snackHide, 4000);
    }

    /** "−  0,0 s  +" in the corner of the lyrics: shifts the text against the music in 0.5-s steps, kept per track. */
    private LinearLayout offsetPill() {
        LinearLayout p = new LinearLayout(a);
        p.setOrientation(LinearLayout.HORIZONTAL);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setBackground(Ui.box(0x33000000, 16, 0x1FFFFFFF, Math.max(1, Ui.dp(1))));
        p.setVisibility(GONE);
        TextView minus = Ui.text(a, "−", 16, 0xFFF0F0F2, Ui.MEDIUM), plus = Ui.text(a, "+", 16, 0xFFF0F0F2, Ui.MEDIUM);
        lyrOffText = Ui.text(a, "", 12, 0xCCFFFFFF, Ui.MEDIUM);
        lyrOffText.setGravity(Gravity.CENTER);
        for (TextView t : new TextView[] {minus, plus}) t.setGravity(Gravity.CENTER);
        minus.setContentDescription("Liedtext später");
        plus.setContentDescription("Liedtext früher");
        tap(minus, () -> shiftLyrics(-500));
        tap(plus, () -> shiftLyrics(500));
        tap(lyrOffText, () -> shiftLyrics(-lyricOffsetMs));
        p.addView(minus, new LinearLayout.LayoutParams(Ui.dp(36), -1));
        p.addView(lyrOffText, new LinearLayout.LayoutParams(Ui.dp(64), -1));
        p.addView(plus, new LinearLayout.LayoutParams(Ui.dp(36), -1));
        lyrReset = Ui.text(a, "0", 13, 0xFF000000, Ui.BOLD); // visible reset: only while an offset is set
        lyrReset.setGravity(Gravity.CENTER);
        lyrReset.setBackground(Ui.box(0xFFFFFFFF, 11, 0, 0));
        lyrReset.setContentDescription("Versatz zurücksetzen");
        lyrReset.setVisibility(GONE);
        tap(lyrReset, () -> shiftLyrics(-lyricOffsetMs));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(Ui.dp(22), Ui.dp(22));
        rl.rightMargin = Ui.dp(6);
        p.addView(lyrReset, rl);
        return p;
    }

    /** Toggles between the original and a translation into the phone's language (Lyrics.translated). */
    private void translate() {
        if (lyrics == null) return;
        if (trans != null) { trans = null; lyr.set(lyrics); tick(true); return; }
        final String id = lyricsFor;
        final Lyrics base = lyrics;
        final AudioPlayer.Track now = ap.current();
        final String song = now == null || !id.equals(now.id()) ? "" : "„" + now.title + "“" + (now.artist == null || now.artist.isEmpty() ? "" : " von " + now.artist);
        PhoneTrackMenu.say(a, "Wird übersetzt …");
        io.execute(() -> {
            Lyrics t = null;
            String err;
            try {
                t = base.translated(java.util.Locale.getDefault().getLanguage(), Lyrics.geminiKey(jf.prefs), song);
                err = t == null ? "Der Liedtext ist schon in deiner Sprache." : null;
            } catch (Exception e) { err = "Übersetzen gerade nicht möglich."; }
            final Lyrics f = t;
            final String msg = err;
            ui.post(() -> {
                if (destroyed || !id.equals(lyricsFor)) return;
                if (f == null) { PhoneTrackMenu.say(a, msg); return; }
                if (Lyrics.geminiNote != null) PhoneTrackMenu.say(a, Lyrics.geminiNote + ", übersetzt mit Google");
                trans = f;
                lyr.set(f);
                tick(true);
            });
        });
    }

    private String offText() { return (lyricOffsetMs > 0 ? "+" : "−") + String.format(Locale.GERMAN, "%.1f s", Math.abs(lyricOffsetMs) / 1000f); }

    /** Shows the − / + pill over the lyrics for a few seconds; every tap on it keeps it open. */
    private void editOffset() {
        offEdit = true;
        lyrOff.setVisibility(VISIBLE);
        ui.removeCallbacks(hideOff);
        ui.postDelayed(hideOff, 5000);
    }

    private void shiftLyrics(long d) {
        if (offEdit) editOffset();
        if (trackId.isEmpty()) return;
        lyricOffsetMs = Math.max(-10_000, Math.min(10_000, lyricOffsetMs + d));
        if (lyricOffsetMs == 0) jf.prefs.edit().remove("lyr_off_" + trackId).apply();
        else jf.prefs.edit().putLong("lyr_off_" + trackId, lyricOffsetMs).apply();
        lyrOffText.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        paintOffset();
        lyr.kick();
    }

    private void paintOffset() {
        if (lyrOffText == null) return;
        if (lyrReset != null) lyrReset.setVisibility(lyricOffsetMs == 0 ? GONE : VISIBLE);
        lyrOffText.setText(lyricOffsetMs == 0 ? "Versatz" : offText());
    }

    // ------------------------------------------------------------------ swipe down closes
    private boolean paneScrolls() {
        if (mode == M_Q) return qScroll.canScrollVertically(-1);
        if (mode == M_INFO) return infoScroll.canScrollVertically(-1);
        return mode == M_LYR && !lyr.scrolledTop(); // lyrics scrolled down own the drag; at the top a swipe down closes
    }

    private boolean onSeek(MotionEvent e) {
        int[] loc = new int[2];
        seek.getLocationOnScreen(loc);
        return e.getRawX() >= loc[0] && e.getRawX() <= loc[0] + seek.getWidth() && e.getRawY() >= loc[1] - Ui.dp(12) && e.getRawY() <= loc[1] + seek.getHeight() + Ui.dp(12);
    }

    private boolean track(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dx0 = e.getRawX();
                dy0 = e.getRawY();
                dragging = false;
                hDrag = false;
                fromSeek = onSeek(e);
                if (vt != null) vt.recycle();
                vt = VelocityTracker.obtain();
                vt.addMovement(e);
                break;
            case MotionEvent.ACTION_MOVE:
                if (vt != null) vt.addMovement(e);
                if (!dragging && !fromSeek) {
                    float dy = e.getRawY() - dy0, dx = e.getRawX() - dx0;
                    if (dy > slop * 2 && dy > Math.abs(dx) * 1.6f && !paneScrolls()) { dragging = true; dy0 = e.getRawY() - slop; }
                    else if (mode == M_A && !book && !(ext && ap.q.size() <= 1) && Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy) * 1.6f && aboveTitle(dy0)) hDrag = true;
                }
                break;
            default:
        }
        return dragging || hDrag;
    }

    /** The sideways swipe only starts on the picture area, above the title (the buttons below keep their taps). */
    private boolean aboveTitle(float rawY) {
        int[] l = new int[2];
        titleTx.getLocationOnScreen(l);
        return rawY < l[1] + titleTx.getHeight();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) { return track(e); }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        track(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (dragging) setTranslationY(Math.max(0, e.getRawY() - dy0));
                if (hDrag) { float dx = e.getRawX() - dx0; titleTx.setTranslationX(dx * .7f); titleTx.setAlpha(1f - Math.min(.7f, Math.abs(dx) / getWidth())); }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (hDrag) {
                    float dx = e.getRawX() - dx0, vx = 0;
                    if (vt != null) { vt.computeCurrentVelocity(1000); vx = vt.getXVelocity(); }
                    boolean go = e.getActionMasked() == MotionEvent.ACTION_UP && (Math.abs(dx) > getWidth() * .25f || Math.abs(vx) > 1200 && Math.abs(dx) > slop * 3);
                    if (go) {
                        final boolean nextSong = dx < 0;
                        titleTx.animate().translationX(nextSong ? -getWidth() : getWidth()).alpha(0f).setDuration(140).withEndAction(() -> {
                            if (nextSong) ap.next(); else ap.prev();
                            titleTx.setTranslationX(nextSong ? getWidth() * .4f : -getWidth() * .4f);
                            titleTx.animate().translationX(0).alpha(1f).setDuration(220).start(); // the new title slides in from the other side
                        }).start();
                    } else titleTx.animate().translationX(0).alpha(1f).setDuration(200).start();
                    hDrag = false;
                }
                if (dragging) {
                    float vy = 0;
                    if (vt != null) { vt.computeCurrentVelocity(1000); vy = vt.getYVelocity(); }
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && (getTranslationY() > getHeight() * .22f || vy > 1400)) {
                        animate().translationY(getHeight()).setDuration(180).withEndAction(this::closeNow).start();
                    } else animate().translationY(0).setDuration(220).start();
                    dragging = false;
                }
                break;
            default:
        }
        return true;
    }

    // ------------------------------------------------------------------ small views
    /** Variant A shade: dark top, clear middle, black bottom. */
    private static final class Shade extends View {
        private final Paint p = new Paint();
        Shade(android.content.Context c) { super(c); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            p.setShader(new LinearGradient(0, 0, 0, h,
                    new int[] {0xB3000000, 0x59000000, 0x00000000, 0x00000000, 0xB8000000, 0xFF000000, 0xFF000000},
                    new float[] {0f, .12f, .24f, .42f, .62f, .86f, 1f}, Shader.TileMode.CLAMP));
        }
        @Override protected void onDraw(Canvas c) { c.drawRect(0, 0, getWidth(), getHeight(), p); }
    }

    /** Progress bar: 4 dp track in a 28 dp touch band, white fill with a knob; drags without the page swiping. */
    private static final class Seek extends View {
        interface Listener { void scrub(float f); void commit(float f); }
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;
        private boolean scrub;
        Listener listener;

        Seek(android.content.Context c) { super(c); }

        boolean scrubbing() { return scrub; }
        void set(float f) { f = Math.max(0, Math.min(1, f)); if (Math.abs(f - frac) < .0003f) return; frac = f; invalidate(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    scrub = true;
                    move(e);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    move(e);
                    return true;
                case MotionEvent.ACTION_UP:
                    move(e);
                    scrub = false;
                    if (listener != null) listener.commit(frac);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    scrub = false;
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        private void move(MotionEvent e) {
            float pad = Ui.dp(6), w = Math.max(1, getWidth() - 2 * pad);
            frac = Math.max(0, Math.min(1, (e.getX() - pad) / w));
            invalidate();
            if (listener != null) listener.scrub(frac);
        }

        @Override protected void onDraw(Canvas c) {
            float pad = Ui.dp(6), w = getWidth() - 2 * pad, h = Ui.dp(4), y = (getHeight() - h) / 2f;
            p.setColor(0x40FFFFFF);
            r.set(pad, y, pad + w, y + h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            p.setColor(0xFFFFFFFF);
            float x = pad + w * frac;
            r.set(pad, y, Math.max(pad + h, x), y + h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            c.drawCircle(x, getHeight() / 2f, Ui.dp(scrub ? 8 : 6), p);
        }
    }

    /**
     * Visualizer: the preview's soft animation of bars (or waves) in the cover colors. Android's own Visualizer needs RECORD_AUDIO, so
     * this is only an animation: 30 frames per second, only while the pane is visible and music plays.
     */
    private final class Viz extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float[] h = new float[28];
        private boolean on, waves, built;
        private int c0 = 0xFF6A1B62, c1 = 0xFFF06AD4;
        private final VizTap tap = new VizTap();
        private float[] live;
        private int frames;
        private final Runnable step = new Runnable() { @Override public void run() {
            if (!on && !settling()) { invalidate(); return; } // paused: keep drawing until the bars have fallen to rest
            if (on && !tap.running() && ++frames % 30 == 0) tap.start(getContext(), ap.session()); // permission granted meanwhile
            invalidate();
            postDelayed(this, 33);
        } };

        Viz(android.content.Context c) { super(c); p.setStrokeCap(Paint.Cap.ROUND); java.util.Arrays.fill(h, .05f); waves = jf.prefs.getInt("vizStyle", 0) == 1; }

        void color(int accent) { c0 = android.graphics.Color.rgb(android.graphics.Color.red(accent) * 6 / 10, android.graphics.Color.green(accent) * 6 / 10, android.graphics.Color.blue(accent) * 6 / 10); c1 = MusicUi.light(accent); built = false; invalidate(); }

        private boolean settling() { for (float v : h) if (v > .06f) return true; return false; }

        void run(boolean go) {
            if (go == on) return;
            on = go;
            if (go) waves = jf.prefs.getInt("vizStyle", 0) == 1;
            removeCallbacks(step);
            post(step); // stops itself once idle and settled
            if (go) tap.start(getContext(), ap.session()); else tap.stop();
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int hh, int ow, int oh) { built = false; }
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(step); tap.stop(); }
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (on) post(step); }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), hh = getHeight();
            if (w == 0) return;
            if (!built) { p.setShader(new LinearGradient(0, hh, 0, 0, c0, c1, Shader.TileMode.CLAMP)); built = true; }
            double t = SystemClock.uptimeMillis() / 1000.0;
            int n = h.length;
            double kick = Math.pow(Math.max(0, Math.sin(t * 2.1)), 3);
            if (live == null || live.length != n) live = new float[n];
            boolean real = on && tap.bands(live); // the music's own spectrum; the soft animation only without permission
            for (int i = 0; i < n; i++) {
                double tg = real ? live[i] : on ? .14 + .34 * Math.abs(Math.sin(t * 1.3 + i * .38)) + .26 * kick * (1 - i / (double) n) + .1 * Math.sin(t * 3.1 + i) : .05;
                tg = Math.max(.05, Math.min(1, tg));
                h[i] += (tg - h[i]) * .2f;
            }
            if (waves) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dp(4));
                path.reset();
                for (int i = 0; i < n; i++) {
                    float x = w * (i + .5f) / n, y = hh * (1 - h[i]) * .9f + hh * .05f;
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                c.drawPath(path, p);
                return;
            }
            float gap = w / (float) n, lw = gap * .52f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(lw);
            for (int i = 0; i < n; i++) {
                float x = gap * (i + .5f), base = hh - lw / 2 - 2, top = base - Math.max(0, h[i] * (hh - lw - 6) - lw);
                c.drawLine(x, base, x, top, p);
            }
        }
    }
}
