package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.view.DisplayCutout;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Executors;

/**
 * Video player: Media3 ExoPlayer on a SurfaceView (straight to the display hardware; VideoEngine), OSD from PlayerOsd, Jellyfin through Playback.
 * Direct play when the device decodes the file, else the server's HLS transcode. Fallback order when it fails before the first picture:
 * ExoPlayer -> MediaPlayer (own PlaybackInfo, old profile) -> server HLS transcode (once). Reports start / progress / stop to the server.
 */
public final class PlayerActivity extends Activity implements PlayerOsd.Host {
    static final String EXTRA_ID = "id", EXTRA_START = "startTicks", EXTRA_ASK = "askResume", EXTRA_BACK = "backToLauncher";
    static int testQuality; // set by MainActivity `--ei quality 2` (forces a transcode for the resume test); 0 = normal
    static final String TAG = "ffplay";
    static final int PREPARE_MS = 60_000, RENDER_MS = 15_000, REPORT_MS = 10_000, SEEK_DELAY_MS = 350;
    static final float[] SPEEDS = {.5f, .75f, 1f, 1.25f, 1.5f, 2f};
    static final int OSD_LIFT = 132; // dp the subtitles and the skip button move up while the OSD (title, bar, buttons) is shown

    /** Plays a movie/episode/music video from startTicks (0 = from the start; resume position = Item.posTicks). */
    private static long lastStart;

    static void play(Context c, String itemId, long startTicks) { play(c, itemId, startTicks, false); }

    /** Music videos run like music: one after the other, by themselves, from the start again after the last. Empty for everything else. */
    private static List<Jf.Item> queue = java.util.Collections.emptyList();
    static void playQueue(Context c, List<Jf.Item> l, int at) { playQueue(c, l, at, 0); }
    static void playQueue(Context c, List<Jf.Item> l, int at, long startMs) {
        if (l.isEmpty()) return;
        play(c, l.get(at).id, startMs * PlayerLogic.TICKS_PER_MS);
        queue = new ArrayList<>(l);
    }
    /** Closed by hand on the phone: a running music video goes on as music, with the mini player and the whole queue. */
    private void leaveToMusic() {
        List<AudioPlayer.Track> l = new ArrayList<>();
        int at = -1;
        if (touch && prepared && !paused && !ended && !errored) for (Jf.Item i : queue) {
            if (i.id.equals(itemId)) at = l.size();
            l.add(AudioPlayer.videoTrack(i));
        }
        long pos = posMs();
        leave();
        if (at >= 0) AudioPlayer.get(getApplicationContext(), jf).playList(l, at, false, pos);
    }

    /** The queue as a list, the running video in the middle of it. */
    private void openQueue() {
        List<PlayerOsd.Row> rows = new ArrayList<>();
        int cur = 0;
        for (Jf.Item i : queue) if (i.id.equals(itemId)) cur = queue.indexOf(i);
        int from = Math.max(0, cur - 10), to = Math.min(queue.size(), cur + 60);
        for (Jf.Item i : queue.subList(from, to)) {
            boolean on = i.id.equals(itemId);
            rows.add(PlayerOsd.Row.item(i.name, i.artist, on, () -> { osd.closePanel(); if (on) return; ended = true; stopReportAt(posMs()); reset(i.id, 0); }));
        }
        osd.openPanel(PlayerOsd.EPISODES, "Warteschlange", rows, cur - from);
    }

    /** The queued video `dir` places after the one that runs, or null (no queue, or nothing else in it). */
    private Jf.Item queued(int dir) {
        for (int i = 0; i < queue.size(); i++) if (queue.get(i).id.equals(itemId)) return queue.size() < 2 ? null : queue.get(Math.floorMod(i + dir, queue.size()));
        return null;
    }
    private void previous() {
        Jf.Item p = queued(-1);
        if (p == null || posMs() > 5000 || ended) { seekTo(0); return; }
        ended = true;
        stopReportAt(posMs());
        reset(p.id, 0);
    }

    /**
     * ask = true: a start that was not an explicit "Fortsetzen" (poster tap, grid, hero): with a saved position the player first
     * offers "Fortsetzen bei 12:34 / Von vorn". The "Fortsetzen" buttons and the continue-watching rows keep play(c, id, ticks).
     */
    static void play(Context c, String itemId, long startTicks, boolean ask) { play(c, itemId, startTicks, ask, false); }

    /** back = true: the launcher started it, BACK (and the end of the last episode) lead there. */
    static void play(Context c, String itemId, long startTicks, boolean ask, boolean back) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastStart < 1500) return; // double tap / OK pressed twice: one player, not two
        lastStart = now;
        queue = java.util.Collections.emptyList();
        Runnable go = () -> c.startActivity(new Intent(c, PlayerActivity.class).putExtra(EXTRA_ID, itemId).putExtra(EXTRA_START, startTicks).putExtra(EXTRA_ASK, ask).putExtra(EXTRA_BACK, back));
        View dots = Play.cover(c);
        if (dots == null) go.run(); else dots.postOnAnimation(() -> dots.postOnAnimation(go)); // one frame with the dots before this page is built
    }

    /** Where the time from the press to the picture goes: "adb logcat -s ffplay". */
    private static void mark(String step) {
        long ms = SystemClock.elapsedRealtime() - lastStart;
        if (ms < 60_000) Log.i(TAG, "start: " + step + " after " + ms + " ms");
    }

    private final Handler ui = new Handler();
    private final ExecutorService io = Executors.newSingleThreadExecutor();    // reports: one thread, so they arrive in order
    private final ExecutorService setup = Executors.newSingleThreadExecutor(); // item info + PlaybackInfo
    private final ExecutorService side = Executors.newSingleThreadExecutor();
    private final ExecutorService epx = Executors.newSingleThreadExecutor(); // episode sheet: never behind a slow subtitle extraction on `side`  // next episode, segments, subtitles: never queue in front of a PlaybackInfo
    private Jf jf;
    private Playback pb;
    private FrameLayout root, nextCard;
    private SurfaceView surface;
    private TextView subText, status, nextHead, nextSub, creditsBtn;
    private LinearLayout nextBox;
    private boolean creditsSel; // next-episode card: "Abspann ansehen" is selected instead of "Nächste Folge"
    private PlayerOsd osd;

    private VideoEngine eng; // ExoPlayer (default) or MediaPlayer, see VideoEngine
    private boolean exoFailed, usingExo; // Exo failed before the first picture for this item: MediaPlayer from here on
    private View veil;
    private boolean buffering, startedSmooth;
    private boolean surfaceReady, prepared, rendered, paused, left, errored, ended, startAfterSeek, startedReported, sessionOpen, directBroken, directWorked;
    private Runnable whenSurface;
    private String itemId;
    private Playback.Info info;
    private Playback.Plan plan;
    private final Playback.Opts opts = new Playback.Opts();
    private long baseMs, lastPosMs, pendingMs = -1, lastReport, subOffset;
    private volatile int gen; // read by the setup thread: a load that is already outdated skips its PlaybackInfo
    private int audioSel = -1, subSel = -1, quality, videoW, videoH, lastCue = -2;
    // robustness: reconnect attempts, whether this item ever showed a picture, stall watch
    private int retry;
    private long failAt = -1; // where the last reconnect started (-1: none yet)
    private long earlyAt = -1; // where the stream last ended too early (-1: never)
    private boolean everPlayed;
    private long stallPos = -1, stallSince;
    // settings defaults (missing pref = old behaviour) and screen size for the transcode cap
    private long prefCap = Long.MAX_VALUE;
    private int capW, capH;
    // media segments: skip button (Intro/Recap), earlier next-episode card (Outro)
    private List<PlayerLogic.Segment> segs;
    private long outroMs = -1;
    private int skipIdx = -1, lastCount = -1;
    // settings: "Nächste Folge automatisch" (pref_autoplay_next) and "Intro überspringen" (pref_skip_intro: 0 button, 1 automatic, 2 off)
    private boolean autoNext = true;
    private int autoRun; // episodes that started by themselves since the last key press or touch

    /** Does the next episode start by itself? Not after `still` of them (0 = never asks) without a sign of life: then the card asks. */
    private boolean autoNow() { return autoNext && (still == 0 || autoRun < still); }
    private int still = PlayerLogic.STILL_THERE, jumpSec = 10;
    @Override public int jumpSec() { return jumpSec; }
    private int skipMode;
    private long autoSkipped; // bit per segment index: skipped automatically once (seeking back into it does not bounce again)
    private boolean nextDismissed, inPip, brightAuto;
    private TextView skipBtn;
    private FrameLayout.LayoutParams lSkip;
    private android.content.BroadcastReceiver rx;
    static final String ACTION_PIP = "de.firefree.player.PIP";
    private static volatile PlayerActivity live; // for the crash hook: Stopped still reaches the server
    private static boolean crashHook;
    private float speed = 1f;
    private android.media.AudioManager audioMgr;
    private final android.media.AudioManager.OnAudioFocusChangeListener focusL = change -> {
        if (change == android.media.AudioManager.AUDIOFOCUS_LOSS || change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (!paused && prepared) { playPause(); cut(); lostByFocus = change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT; }
            else if (!prepared && !PlayerActivity.this.hold && !left && change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) PlayerActivity.this.hold = PlayerActivity.this.lostByFocus = true; // a call while the film loads
        }
        else if (change == android.media.AudioManager.AUDIOFOCUS_GAIN && PlayerActivity.this.lostByFocus) { PlayerActivity.this.lostByFocus = false; if (!prepared) PlayerActivity.this.hold = false; else if (paused && !left && PlayerActivity.this.visible) playPause(); } // never in the background; a call / short sound is over (TV-61)
    };
    private boolean lostByFocus, visible;
    private boolean hold; // the film was paused when it had to be opened again: it comes back paused
    private long cutAt, cutSeen; // another app paused the film (0 = the user did, or it plays); back in front since

    private void cut() { if (paused) { cutAt = SystemClock.elapsedRealtime(); cutSeen = 0; } }
    private int flashGen;
    private List<PlayerLogic.Cue> cues;
    private List<PlayerLogic.Cue> echo;  // "Was hat er gesagt?": subtitles only for the part heard twice
    private String echoFor = "";         // item and track they were asked for
    private long echoUntil = -1;
    private boolean echoOn; // the jump has arrived: until then the old position is still reported
    private Jf.Item next;
    private boolean nextFilm; // `next` is the following film of a collection: only offered, never started by itself
    private Ahead ahead; // `next` made ready while this one ends
    private boolean lineFree;
    private int beat;

    private boolean autoCard() { return autoNow() && !nextFilm; }
    // trickplay / chapter pictures while scrubbing
    private Trickplay trick;
    private String trickFor;
    // subtitle style (pref_sub_size 0..3, pref_sub_pos -1..6, pref_sub_color 0/1, pref_sub_bg)
    private int subSize = 1, subPos, subColor;
    private boolean subBg;
    // night mode (pref_night): DynamicsProcessing (API 28+) or LoudnessEnhancer on the player's audio session
    private boolean night;
    private android.media.audiofx.AudioEffect nightFx;
    // sleep timer: sleepAt = elapsedRealtime of the end (0 = off), sleepEnd = at the end of this episode / film
    private long sleepAt;
    private boolean sleepEnd, sleeping;
    private float preDim = -1f; // window brightness before the sleep dimming (-1 = system)
    private View dim;
    // episode sheet, stream info, resume prompt, buffer
    private EpisodePanel episodes;
    private TextView infoView;
    private boolean infoOn, okLong;
    private LinearLayout askView;
    private boolean xlate;
    private Thread translator;
    private AskDialog askDialog;
    private TextView[] askBtn;
    private int askSel;
    private long askTicks;
    private float bufferedF;

    private Integer lateAudio, lateSub; // tracks the remote chose while the film was (re)connecting: applied with the first picture

    /** One after the other: if the first one has to open the film again, the second waits for that. */
    private void applyLate() {
        Integer a = lateAudio, s = lateSub;
        lateAudio = lateSub = null;
        if (a != null) remote.audio(a);
        if (s != null) remote.subtitle(s);
    }

    /** Commands of the remote (Jellyfin session API, see Remote): forwarded to the methods the OSD uses. Main thread. */
    private final Remote.Target remote = new Remote.Target() {
        @Override void pause() { if (!paused && !hold) playPause(); }
        @Override void unpause() { if (paused || hold) playPause(); }
        @Override void toggle() { playPause(); }
        @Override void seekTo(long ms) { if (!left) PlayerActivity.this.seekTo(Math.max(0, Math.min(ms, Math.max(0, durMs() - 1000)))); }
        @Override void seekBy(long ms) { PlayerActivity.this.seekBy(ms); }
        @Override void stop() { leave(); }
        @Override void next() { userNext(); }
        @Override void prev() { previous(); }
        @Override void audio(int idx) {
            if (plan == null || !prepared) { lateAudio = idx; return; }
            for (Playback.Stream s : plan.audio) if (s.index == idx) { selectAudio(s); return; }
        }
        @Override void subtitle(int idx) {
            if (plan == null || !prepared) { lateSub = idx; return; }
            if (idx < 0) { selectSubtitle(null); return; }
            for (Playback.Stream s : plan.subs) if (s.index == idx) { selectSubtitle(s); return; }
        }
    };

    // phone (touch) only
    private boolean touch;
    private TextView seekFb, hud;
    private GestureDetector gd;
    private FrameLayout.LayoutParams lcNext, lsSub, lFb, lHud;
    private int gMode, insL, insT, insR, insB; // gMode: 0 undecided, 1 volume, 2 brightness, -1 not a vertical swipe
    private float gAcc;
    private long seekAccum;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        touch = !PhoneActivity.isTv(this);
        if (touch) Ui.SCALE = 1f; // phone layouts are plain dp (before anything is built)
        Ui.init(this);
        if (touch) {
            immersive();
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams wa = getWindow().getAttributes();
                wa.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                getWindow().setAttributes(wa);
            }
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF000000));
        jf = new Jf(this);
        AudioPlayer music = AudioPlayer.peek();
        if (music != null) music.pause(); // background music must not play under a film
        audioMgr = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
        try { audioMgr.requestAudioFocus(focusL, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN); } catch (Exception ignored) {}
        itemId = getIntent().getStringExtra(EXTRA_ID);
        long startTicks = getIntent().getLongExtra(EXTRA_START, 0);
        quality = testQuality > 1 ? 720 : testQuality;
        if (quality == 0) { // app setting "Qualität": 1 = Original, a height (1080/720/...) = bit-rate cap for "Automatisch"
            long pq = prefNum("pref_quality", 0);
            if (pq == 1) quality = 1; else if (pq > 1) prefCap = PlayerLogic.bitrateForHeight((int) pq);
        }
        autoNext = prefFlag(PhoneSettings.AUTOPLAY_NEXT, true);
        still = (int) prefNum(PhoneSettings.STILL, PlayerLogic.STILL_THERE);
        jumpSec = Math.max(1, (int) prefNum(PhoneSettings.JUMP, 10));
        subSize = PlayerLogic.clampSubSize(prefNum("pref_sub_size", 1));
        subPos = PlayerLogic.clampSubPos(prefNum("pref_sub_pos", 0));
        subColor = (int) prefNum("pref_sub_color", 0);
        subBg = prefFlag("pref_sub_bg", false);
        night = prefFlag("pref_night", false);
        skipMode = (int) prefNum(PhoneSettings.SKIP_INTRO, 0);
        try {
            android.view.Display.Mode md = getWindowManager().getDefaultDisplay().getMode();
            capW = md.getPhysicalWidth(); capH = md.getPhysicalHeight();
        } catch (Exception ignored) {}
        installCrashHook();
        live = this;
        Remote.setVideo(remote);
        Remote.hold(this, jf);
        mark("page");
        Log.i(TAG, "open " + itemId + " at " + startTicks / 10_000_000L + " s");

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        surface = new SurfaceView(this); // not a TextureView: that goes through the GPU and stutters at 4K (see MusicVideoActivity in the launcher)
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                surfaceReady = true;
                VideoEngine m = eng;
                if (m != null) try { m.setDisplay(h); } catch (Exception ignored) {}
                Runnable r = whenSurface;
                whenSurface = null;
                if (r != null) r.run();
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {}
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                surfaceReady = false;
                VideoEngine m = eng;
                if (m != null) try { m.setDisplay(null); } catch (Exception ignored) {}
            }
        });
        root.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
            if (r - l == or - ol && bt - t == ob - ot) return;
            fit();
            if (touch) subText.setMaxWidth(Math.max(Ui.dp(200), r - l - lsSub.leftMargin - lsSub.rightMargin));
        });
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        subText = Ui.text(this, "", 22, 0xFFFFFFFF, Ui.MEDIUM);
        subText.setGravity(Gravity.CENTER);
        subText.setVisibility(View.GONE);
        subText.setMaxWidth(Ui.dp(820)); // wrap_content: a background box only covers the text
        FrameLayout.LayoutParams ls = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        if (touch) ls.leftMargin = ls.rightMargin = Ui.dp(Dim.S4);
        lsSub = ls;
        root.addView(subText, ls);
        applySubStyle();

        osd = new PlayerOsd(this, this);
        root.addView(osd.view, new FrameLayout.LayoutParams(-1, -1));

        nextCard = new FrameLayout(this);
        nextCard.setVisibility(View.GONE);
        LinearLayout nl = nextBox = new LinearLayout(this);
        nl.setOrientation(LinearLayout.VERTICAL);
        nl.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(16), Ui.dp(12));
        nextHead = Ui.text(this, "", 14, 0xFF000000, Ui.BOLD);
        nextSub = Ui.text(this, "", 12, 0xFF55555E, Ui.MEDIUM);
        nextSub.setSingleLine(true);
        nextSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nl.addView(nextHead, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams lsn = new LinearLayout.LayoutParams(Ui.dp(260), -2);
        lsn.topMargin = Ui.dp(3);
        nl.addView(nextSub, lsn);
        creditsBtn = Ui.text(this, "Abspann ansehen", 14, 0xFFFFFFFF, Ui.BOLD);
        creditsBtn.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        LinearLayout both = new LinearLayout(this);
        both.setOrientation(LinearLayout.VERTICAL);
        both.setGravity(Gravity.END);
        LinearLayout.LayoutParams lcb = new LinearLayout.LayoutParams(-2, -2);
        lcb.bottomMargin = Ui.dp(8);
        both.addView(creditsBtn, lcb);
        both.addView(nl, new LinearLayout.LayoutParams(-2, -2));
        nextCard.addView(both);
        selectCredits(false);
        FrameLayout.LayoutParams lc = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        lc.setMargins(0, 0, Ui.dp(PlayerOsd.SIDE), Ui.dp(96));
        lcNext = lc;
        if (touch) { nextBox.setOnClickListener(v -> userNext()); creditsBtn.setOnClickListener(v -> watchCredits()); } // tap = start the next episode now
        root.addView(nextCard, lc);

        skipBtn = Ui.text(this, "", 15, 0xFF000000, Ui.BOLD); // white pill like a focused button: on the TV, OK presses it
        skipBtn.setBackground(Ui.box(0xFFFFFFFF, 22, 0, 0));
        skipBtn.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(18), Ui.dp(10));
        skipBtn.setVisibility(View.GONE);
        skipBtn.setOnClickListener(v -> skip());
        lSkip = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        lSkip.setMargins(0, 0, Ui.dp(PlayerOsd.SIDE), Ui.dp(96));
        root.addView(skipBtn, lSkip);

        status = Ui.text(this, "", 16, 0xFFB0B0B0, Ui.REGULAR);
        status.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lst = new FrameLayout.LayoutParams(Ui.dp(700), -2, Gravity.CENTER);
        veil = new View(this); // black loading screen: better than a frozen first frame while the stream still buffers
        veil.setBackground(Spinner.onBlack(this));
        root.addView(veil, new FrameLayout.LayoutParams(-1, -1));
        infoView = Ui.text(this, "", Dim.T_CAPTION, 0xFFFFFFFF, Ui.MEDIUM);
        infoView.setTypeface(android.graphics.Typeface.MONOSPACE);
        infoView.setBackground(Glass.panel(Dim.R_SMALL));
        infoView.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1), Ui.dp(Dim.S1H), Ui.dp(Dim.S1));
        infoView.setVisibility(View.GONE);
        FrameLayout.LayoutParams li = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        li.setMargins(0, Ui.dp(Dim.S3), Ui.dp(PlayerOsd.SIDE), 0);
        root.addView(infoView, li);
        dim = new View(this); // sleep timer: dark over the paused picture
        dim.setBackgroundColor(0xFF000000);
        dim.setAlpha(0f);
        dim.setVisibility(View.GONE);
        root.addView(dim, new FrameLayout.LayoutParams(-1, -1));
        pauseView = buildPauseView();
        root.addView(pauseView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(status, lst);
        if (touch) setupTouch();
        setContentView(root);
        registerRx();

        if (itemId == null) { error("kein Titel angegeben"); return; }
        if (getIntent().getBooleanExtra(EXTRA_ASK, false) && PlayerLogic.askResume(startTicks / PlayerLogic.TICKS_PER_MS, 0)) askResume(startTicks);
        else load(startTicks);
        ui.postDelayed(tick, 250);
        mark("page built");
        root.post(() -> mark("page shown"));
    }

    // ---- touch (phone only; every entry point is behind `touch`)
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (touch && hasFocus) immersive();
    }

    private TextView pill(int gravity) {
        TextView t = Ui.text(this, "", 15, 0xFFFFFFFF, Ui.MEDIUM);
        t.setBackground(Ui.box(0xB3141416, 20, 0x14FFFFFF, Math.max(1, Ui.dp(Dim.HAIR))));
        t.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.S1), Ui.dp(Dim.S2), Ui.dp(Dim.S1));
        t.setGravity(Gravity.CENTER);
        t.setVisibility(View.GONE);
        return t;
    }

    private void setupTouch() {
        seekFb = pill(Gravity.CENTER_VERTICAL);
        lFb = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL | Gravity.START);
        root.addView(seekFb, lFb);
        hud = pill(Gravity.TOP);
        lHud = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lHud.topMargin = Ui.dp(Dim.S3);
        root.addView(hud, lHud);
        ripple = new View(this);
        ripple.setBackground(Ui.oval(0x24FFFFFF, 0, 0));
        ripple.setVisibility(View.GONE);
        root.addView(ripple, 1, new FrameLayout.LayoutParams(1, 1)); // above the picture, below subtitles and OSD
        gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                gMode = 0;
                // after a double tap, every further tap on the same side within 700 ms adds one jump at once (like YouTube)
                int side = e.getX() < root.getWidth() / 2f ? -1 : 1;
                tapTaken = SystemClock.uptimeMillis() < tapSeekUntil && side == tapSide;
                if (tapTaken) seekTouch(side * jumpSec * 1000L);
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { if (!tapTaken) tap(); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (tapTaken || osd.panelOpen() || episodesOpen()) return true;
                seekTouch((e.getX() < root.getWidth() / 2f ? -1000L : 1000L) * jumpSec);
                return true;
            }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) { return swipe(e1, e2, dy); }
        });
        gd.setIsLongpressEnabled(false); // own long press (2x speed), see touchRoot
        sgd = new android.view.ScaleGestureDetector(this, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(android.view.ScaleGestureDetector d) { pinch = 1f; return !episodesOpen(); }
            @Override public boolean onScale(android.view.ScaleGestureDetector d) { pinch *= d.getScaleFactor(); return true; }
            @Override public void onScaleEnd(android.view.ScaleGestureDetector d) {
                boolean want = pinch > 1.12f ? true : pinch < .9f ? false : fill;
                if (want != fill) toggleFill();
                showHud(fill ? "Bildschirm f\u00fcllen" : "Ganzes Bild", 900);
            }
        });
        root.setOnTouchListener((v, e) -> touchRoot(e)); // only what the OSD controls did not take
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int l = in.getSystemWindowInsetLeft(), t = in.getSystemWindowInsetTop(), r = in.getSystemWindowInsetRight(), bt = in.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 28) {
                DisplayCutout dc = in.getDisplayCutout();
                if (dc != null) { l = Math.max(l, dc.getSafeInsetLeft()); t = Math.max(t, dc.getSafeInsetTop()); r = Math.max(r, dc.getSafeInsetRight()); bt = Math.max(bt, dc.getSafeInsetBottom()); }
            }
            insL = l; insT = t; insR = r; insB = bt;
            osd.setInsets(l, t, r, bt);
            lcNext.rightMargin = Math.max(Ui.dp(PlayerOsd.SIDE), r);
            lcNext.bottomMargin = Ui.dp(96) + bt;
            lsSub.leftMargin = Math.max(Ui.dp(Dim.S4), l); lsSub.rightMargin = Math.max(Ui.dp(Dim.S4), r);
            applySubStyle();
            lHud.topMargin = Ui.dp(Dim.S3) + t;
            lFb.leftMargin = lFb.rightMargin = Math.max(Ui.dp(96), Math.max(l, r));
            root.requestLayout();
            return in;
        });
    }

    /** One tap: closes a menu, else shows / hides the OSD. */
    private void tap() {
        if (errored) return; // its buttons decide
        if (sleeping) { wake(); return; }
        if (askView != null) return;
        if (episodesOpen()) episodes.close();
        else if (osd.panelOpen()) osd.closePanel();
        else if (osd.isShown()) osd.hide();
        else osd.show();
    }

    private View ripple;
    private android.view.ScaleGestureDetector sgd;
    private float pinch = 1f, downX, downY;
    private boolean tapTaken, multi, boosting;
    private int tapSide;
    private long tapSeekUntil;
    private float boostFrom = 1f;

    /** All touches on the picture: pinch (fit/fill), long press (2x while held), else taps, double taps and swipes. */
    private boolean touchRoot(MotionEvent e) {
        int a = e.getActionMasked();
        sgd.onTouchEvent(e);
        if (a == MotionEvent.ACTION_DOWN) {
            multi = false;
            downX = e.getX(); downY = e.getY();
            ui.removeCallbacks(boost);
            int edge = Ui.dp(40); // a hold at the screen edge is the system back gesture / a grip, not a 2x request
            boolean inside = e.getX() > edge && e.getX() < root.getWidth() - edge && e.getY() > edge && e.getY() < root.getHeight() - edge;
            if (inside && !osd.panelOpen() && !episodesOpen() && prepared && !paused && !errored) ui.postDelayed(boost, 700);
        } else if (a == MotionEvent.ACTION_POINTER_DOWN) {
            multi = true; // two fingers: never a volume / brightness swipe, never a tap
            ui.removeCallbacks(boost);
            gMode = -1;
            MotionEvent c = MotionEvent.obtain(e);
            c.setAction(MotionEvent.ACTION_CANCEL);
            gd.onTouchEvent(c);
            c.recycle();
            return true;
        } else if (a == MotionEvent.ACTION_MOVE) {
            if (Math.hypot(e.getX() - downX, e.getY() - downY) > Ui.dp(12)) ui.removeCallbacks(boost);
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            ui.removeCallbacks(boost);
            if (boosting) { // end of the 2x hold: back to the speed before, and no tap
                boosting = false;
                speed = boostFrom;
                applySpeed();
                ui.post(hudHide);
                MotionEvent c = MotionEvent.obtain(e);
                c.setAction(MotionEvent.ACTION_CANCEL);
                gd.onTouchEvent(c);
                c.recycle();
                return true;
            }
        }
        if (multi || boosting) return true;
        return gd.onTouchEvent(e);
    }

    private final Runnable boost = () -> {
        if (paused || !prepared || speed >= 2f) return;
        boosting = true;
        boostFrom = speed;
        speed = 2f;
        applySpeed();
        gMode = -1;
        showHud("2\u00d7  \u25b6\u25b6", 0);
    };

    /** Small pill at the top; ms = 0 keeps it until hidden. */
    private void showHud(String t, long ms) {
        if (hud == null) return;
        hud.setText(t);
        hud.animate().cancel();
        hud.setAlpha(1f);
        hud.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hudHide);
        if (ms > 0) ui.postDelayed(hudHide, ms);
    }

    /** Round light on the tapped side, half outside the screen, fading out (double-tap feedback). */
    private void rippleAt(int side) {
        int h = root.getHeight(), sz = Math.round(h * 1.1f);
        if (h == 0) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ripple.getLayoutParams();
        lp.width = lp.height = sz;
        lp.gravity = Gravity.TOP | Gravity.START;
        ripple.setLayoutParams(lp);
        ripple.setX(side < 0 ? -sz * .55f : root.getWidth() - sz * .45f);
        ripple.setY((h - sz) / 2f);
        ripple.animate().cancel();
        ripple.setVisibility(View.VISIBLE);
        ripple.setAlpha(1f);
        ripple.setScaleX(.85f); ripple.setScaleY(.85f);
        ripple.animate().alpha(0f).scaleX(1f).scaleY(1f).setDuration(550).withEndAction(() -> ripple.setVisibility(View.GONE)).start();
    }

    private final Runnable fbHide = () -> { seekAccum = 0; seekFb.animate().alpha(0f).setDuration(160).withEndAction(() -> seekFb.setVisibility(View.GONE)).start(); };
    private final Runnable hudHide = () -> hud.animate().alpha(0f).setDuration(160).withEndAction(() -> hud.setVisibility(View.GONE)).start();

    /** Double tap: -10 s / +10 s without bringing up the OSD; repeated taps add up in the feedback. */
    private void seekTouch(long delta) {
        if (eng == null || !prepared || errored) return;
        long base = pendingMs >= 0 ? pendingMs : posMs();
        pendingMs = PlayerLogic.clampSeek(base, delta, durMs());
        if (osd.isShown()) osd.update(pendingMs, durMs(), speed);
        ui.removeCallbacks(applySeek);
        ui.postDelayed(applySeek, SEEK_DELAY_MS);
        seekAccum += delta;
        tapSide = delta < 0 ? -1 : 1;
        tapSeekUntil = SystemClock.uptimeMillis() + 700;
        rippleAt(tapSide);
        lFb.gravity = Gravity.CENTER_VERTICAL | (delta < 0 ? Gravity.START : Gravity.END);
        seekFb.setLayoutParams(lFb);
        seekFb.setText((seekAccum < 0 ? "\u2212 " : "+ ") + Math.abs(seekAccum) / 1000 + " s");
        seekFb.animate().cancel();
        seekFb.setAlpha(1f);
        seekFb.setVisibility(View.VISIBLE);
        ui.removeCallbacks(fbHide);
        ui.postDelayed(fbHide, 800);
    }

    /** Vertical swipe: right half = volume, left half = brightness. */
    private boolean swipe(MotionEvent e1, MotionEvent e2, float dy) {
        if (e1 == null || e2 == null || errored || osd.panelOpen() || episodesOpen() || multi || boosting || e2.getPointerCount() > 1) return false;
        android.media.AudioManager am = audioMgr;
        if (gMode == 3) { // swipe up from the bottom band: the episode sheet, once
            if (e1.getY() - e2.getY() > Ui.dp(40)) { gMode = -1; if (hasEpisodes()) menu(PlayerOsd.EPISODES); }
            return true;
        }
        if (gMode == 0) {
            if (Math.abs(e2.getY() - e1.getY()) < Math.abs(e2.getX() - e1.getX())) { gMode = -1; return false; }
            int h = root.getHeight();
            // bottom band (above the system gesture edge): reserved for "Folgen", never volume or brightness
            if (e1.getY() > h - insB - Ui.dp(130) && e1.getY() < h - insB - Ui.dp(20)) { gMode = hasEpisodes() ? 3 : -1; return true; }
            if (e1.getX() > root.getWidth() / 2f && am != null) {
                gMode = 1;
                gAcc = (float) am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
            } else {
                gMode = 2;
                float cur = getWindow().getAttributes().screenBrightness;
                gAcc = cur < 0 ? systemBrightness() : cur; // from "Auto" a swipe starts at the system's current value
                brightAuto = false;
            }
        }
        if (gMode < 0) return false;
        float step = dy / (root.getHeight() * .8f);
        int pct;
        if (gMode == 1) {
            gAcc = Math.max(0f, Math.min(1f, gAcc + step));
            int max = Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)), v = Math.round(gAcc * max);
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0);
            pct = v * 100 / max;
        } else {
            // all the way down = automatic brightness again (window value only, no system setting); up from there = manual from the system value
            if (brightAuto) { if (step > 0) { brightAuto = false; gAcc = Math.min(1f, systemBrightness() + step); } }
            else {
                gAcc = gAcc + step;
                if (gAcc <= 0f) { gAcc = 0f; brightAuto = true; }
                gAcc = Math.min(1f, gAcc);
            }
            WindowManager.LayoutParams wa = getWindow().getAttributes();
            wa.screenBrightness = brightAuto ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(.02f, gAcc);
            getWindow().setAttributes(wa);
            pct = Math.round(gAcc * 100);
        }
        hud.setText(gMode == 1 ? "Lautst\u00e4rke  " + pct + " %" : brightAuto ? "Helligkeit  Auto" : "Helligkeit  " + pct + " %");
        hud.animate().cancel();
        hud.setAlpha(1f);
        hud.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hudHide);
        ui.postDelayed(hudHide, 800);
        return true;
    }

    private float systemBrightness() {
        try { return android.provider.Settings.System.getInt(getContentResolver(), android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f; }
        catch (Exception ex) { return .5f; }
    }

    /** Timeline touch (PlayerOsd.Host): preview while the finger is down, seek on release. */
    @Override public void scrub(float f, boolean done) {
        if (eng == null || !prepared) return;
        ui.removeCallbacks(applySeek);
        if (f < 0) { pendingMs = -1; osd.hidePreview(); return; }
        long dur = durMs();
        if (dur <= 0) return;
        long t = (long) (f * dur);
        osd.update(t, dur, speed);
        if (done) { pendingMs = -1; osd.hidePreview(); seekTo(t); }
        else { pendingMs = t; showPreview(t); }
    }

    /** TV: left/right on the seek bar (or with the OSD hidden): the scrub position moves, faster the longer the key is held. */
    @Override public void scrubKey(int dir, int repeat) {
        if (eng == null || !prepared) return;
        long dur = durMs();
        long base = pendingMs >= 0 ? pendingMs : posMs();
        pendingMs = PlayerLogic.clampSeek(base, dir *PlayerLogic.scrubStep(repeat, dur), dur);
        if (!inPip) osd.show();
        osd.update(pendingMs, dur, speed);
        showPreview(pendingMs);
        ui.removeCallbacks(applySeek);
        // OK applies at once; otherwise it is applied when the keys rest (longer with a picture to look at)
        ui.postDelayed(applySeek, hasPreviewPics() ? 1500 : 700);
    }

    @Override public boolean skipIfVisible() {
        if (skipIdx >= 0) { skip(); return true; }
        return nextIfVisible();
    }

    @Override public boolean commitScrub() {
        if (pendingMs < 0) return false;
        ui.removeCallbacks(applySeek);
        applySeek.run();
        return true;
    }

    private boolean hasPreviewPics() {
        if (info == null) return false;
        if (info.trick != null) return true;
        for (Playback.Chapter c : info.chapters) if (c.tag != null) return true;
        return false;
    }

    /** Preview over the seek bar: trickplay picture, else the chapter picture, else only time and chapter name. */
    private void showPreview(long t) {
        if (info == null || inPip) return;
        long dur = durMs();
        String chap = null;
        Playback.Chapter ch = null;
        if (!info.chapters.isEmpty()) {
            long[] ts = new long[info.chapters.size()];
            for (int i = 0; i < ts.length; i++) ts[i] = info.chapters.get(i).ticks;
            int ci = PlayerLogic.chapterAt(ts, t * PlayerLogic.TICKS_PER_MS);
            if (ci >= 0) { ch = info.chapters.get(ci); chap = ch.name; }
        }
        boolean pics = hasPreviewPics();
        osd.preview(null, pics, t, dur, chap);
        if (info.trick != null && pb != null) {
            ensureTrick();
            trick.request(t, (b, p) -> osd.previewPicture(b));
        }
        if ((info.trick == null || !trick.any()) && ch != null && ch.tag != null && pb != null) { // also until the first sheet is here
            final String url = pb.chapterImage(itemId, ch, 320);
            Img.get(this, url, () -> osd.previewShown() && (trick == null || !trick.any()), b -> osd.previewPicture(b));
        }
    }

    // ---- loading: item info + PlaybackInfo on a worker, then start on the UI thread
    private void load(long startTicks) {
        final int g = ++gen;
        final String id = itemId;
        if (startTicks > 0) lastPosMs = startTicks / PlayerLogic.TICKS_PER_MS; // "Erneut versuchen" goes there even if the server never answered
        buffering = false; startedSmooth = false;
        status(""); // the veil's dots show the loading
        loading(true);
        opts.allowDirect = !directBroken && quality < 2;
        opts.maxBitrate = quality == 0 ? 80_000_000L : quality == 1 ? 400_000_000L : PlayerLogic.bitrateForHeight(quality);
        final Playback.Opts o = new Playback.Opts();
        o.allowDirect = opts.allowDirect; o.maxBitrate = opts.maxBitrate; o.subtitleIndex = opts.subtitleIndex;
        // audio: a server-side choice (opts.audioIndex) wins; a choice made inside the player (audioSel) is kept on a reopen without blocking direct play
        o.audioIndex = opts.audioIndex >= 0 ? opts.audioIndex : audioSel;
        o.audioKeepsDirect = opts.audioIndex < 0;
        o.capW = capW; o.capH = capH;
        o.exo = PlayerLogic.useExo(false, exoFailed); // the DeviceProfile of the engine that will play it
        final Ahead a = ahead;
        ahead = null;
        final Ahead ready = a != null && info == null && startTicks == 0 && o.allowDirect && o.exo && a.fits(id, quality) ? a : null;
        if (a != null) a.close();
        if (quality == 0) o.maxBitrate = Math.min(o.maxBitrate, prefCap);
        final long cellMax = quality == 0 ? (jf.prefs.contains("pref_cell_max") ? prefNum("pref_cell_max", 0) : PhoneSettings.CELL_DEFAULT) : 0;
        final boolean needInfo = info == null, auto = quality == 0;
        final String audioLang = needInfo ? prefStr("pref_audio_lang") : null, subMode = needInfo ? subsMode(prefStr("pref_subs")) : null, subLang = needInfo ? prefStr("pref_sub_lang") : null;
        final boolean allowLocal = !directBroken && quality < 2; // a local file that failed once: the server's stream instead
        try { setup.execute(() -> {
            if (g != gen) return; // replaced by a newer load before it started: no PlaybackInfo (and no server session) for it
            try {
                if (pb == null) pb = new Playback(jf);
                if (online()) ProgressQueue.flush(this, jf, id); // positions that could not be sent earlier
                java.io.File local = allowLocal ? Downloads.localFile(this, id) : null;
                if (local != null) { startLocal(g, id, local, startTicks, needInfo, audioLang, subMode, subLang); return; }
                Playback.Info i = ready != null ? ready.info : null;
                java.util.concurrent.Future<Playback.Info> ask = null; // info and PlaybackInfo at the same time: one round trip less before the picture
                if (i == null && (needInfo || RatingFilter.max < RatingFilter.ALL)) { // child mode: every title is checked here, whoever asked to play it (remote, handoff)
                    ask = Jf.beside(() -> {
                        try { return pb.info(id); } catch (Exception e) { Log.w(TAG, "item info: " + e.getMessage()); Playback.Info x = new Playback.Info(); x.title = ""; x.sub = ""; x.failed = true; return x; }
                    });
                }
                if (cellMax > 0 && Line.metered(this)) o.maxBitrate = Math.min(o.maxBitrate, cellMax);
                if (auto) o.maxBitrate = Math.min(o.maxBitrate, Line.limit(this, jf, !touch, 1500)); // no 4K original over a slow line
                Playback.Plan p = ready != null ? ready.plan : null;
                Exception noPlan = null;
                if (p == null) try { p = pb.open(id, startTicks, o); } catch (Exception e) { noPlan = e; }
                if (ask != null) i = ask.get();
                if (i != null && i.blocked) { ui.post(() -> { if (g == gen && !left) error("Dieser Titel ist für dieses Profil gesperrt."); }); return; }
                if (noPlan != null) throw noPlan;
                int[] pick = needInfo ? seriesDefaults(id, i, audioLang, subMode, subLang, o) : null;
                if (pick != null && !(ready != null && p == ready.plan && java.util.Arrays.equals(pick, ready.pick)) && !planFits(p, pick)) p = pb.open(id, startTicks, o); // the default tracks need another plan
                begin(g, id, needInfo ? i : null, pick, p, startTicks);
            } catch (Exception e) {
                Log.w(TAG, "open failed: " + e);
                ui.post(() -> {
                    if (g != gen || left) return;
                    // a reconnect (server restart, network gone) keeps trying; a lost login or a missing title ends at once
                    if ((retry > 0 || everPlayed) && PlayerLogic.retryable(e.getMessage())) recover(friendly(e), lastPosMs);
                    else error(friendly(e));
                });
            }
        }); } catch (RejectedExecutionException ignored) {}
    }

    private static boolean planFits(Playback.Plan p, int[] pick) {
        Playback.Stream def = null, want = null;
        for (Playback.Stream s : p.audio) { if (s.index == p.defaultAudio) def = s; if (s.index == pick[0]) want = s; }
        return PlayerLogic.planFits(p.direct, pick[2] == 1 ? pick[1] : -1, pick[0], p.defaultAudio, want == null ? null : want.codec, want == null ? 0 : want.channels, def == null ? null : def.codec, def == null ? 0 : def.channels);
    }

    /** Setup thread: hands a finished plan to the screen. */
    private void begin(int g, String id, Playback.Info fi, int[] pick, Playback.Plan p, long startTicks) {
        ui.post(() -> {
            if (g != gen || left) { dropPlan(id, p); return; }
            if (fi != null) applyInfo(fi);
            if (pick != null) applyDefaults(pick);
            begin(p, startTicks);
            if (fi != null && fi.failed) retryInfo(id, 3000, 10_000);
        });
    }

    /**
     * Setup thread: a downloaded copy plays at once from the file (no PlaybackInfo, no transcode); titles come from the download
     * index, the item info (chapters, next episode, trickplay) follows from the server if it can be reached.
     */
    private void startLocal(int g, String id, java.io.File f, long startTicks, boolean needInfo, String audioLang, String subMode, String subLang) {
        Playback.Plan p = Playback.local(f, id, null);
        DownloadLogic.Entry de = Downloads.entry(this, id);
        if (de != null && de.runMs > 0) p.runTicks = de.runMs * PlayerLogic.TICKS_PER_MS; // fragmented MP4: MediaPlayer may not know the length
        List<java.io.File> subs = Downloads.subtitles(this, id);
        for (int i = 0; i < subs.size(); i++) {
            Playback.Stream st = new Playback.Stream();
            st.index = 10_000 + i; // own range: never a Jellyfin index, never negative (negative = "off")
            st.type = "Subtitle"; st.codec = "srt"; st.text = true; st.external = true;
            st.lang = Downloads.subtitleLang(id, subs.get(i));
            st.path = subs.get(i).getAbsolutePath();
            p.subs.add(st);
        }
        // the same language / per-series defaults as for a stream: subtitles from the file list now, the audio track once MediaPlayer lists its tracks (prepared)
        int[] pick = null;
        if (needInfo) {
            Playback.Info li = new Playback.Info();
            li.episode = de != null && de.isEpisode();
            li.seriesId = de != null ? de.seriesId : null;
            li.subs.addAll(p.subs);
            pick = seriesDefaults(id, li, audioLang, subMode, subLang, new Playback.Opts());
            localAudioLang = seriesAudioLang(id, li, audioLang);
        }
        final int[] lpick = pick;
        Log.i(TAG, "offline: local file" + (subs.isEmpty() ? "" : ", " + subs.size() + " subtitle files"));
        ui.post(() -> {
            if (g != gen || left) return;
            if (needInfo && de != null) {
                boolean ep = de.isEpisode();
                if (lpick != null) applyDefaults(lpick);
                osd.setTitles(ep && de.series != null && !de.series.isEmpty() ? de.series : de.title, ep ? "S" + de.season + ":E" + de.episode + " - " + de.title : "");
            }
            begin(p, startTicks);
        });
        if (!needInfo) return;
        try {
            Playback.Info i = pb.info(id);
            ui.post(() -> { if (g == gen && !left && id.equals(itemId)) applyInfo(i); });
        } catch (Exception e) {
            Log.i(TAG, "offline: no item info (" + e.getMessage() + ")");
            // the menus need an Info: a minimal one from the download index (no segments / next episode calls offline)
            Playback.Info mi = new Playback.Info();
            mi.title = de != null ? de.title : "";
            mi.sub = "";
            mi.runTicks = p.runTicks;
            mi.failed = true;
            ui.post(() -> { if (g == gen && !left && id.equals(itemId) && info == null) { info = mi; retryInfo(id, 3000, 10_000); } });
        }
    }

    /** Item info that failed to load: ask again after each delay while the same item plays; applyInfo brings chapters, intro skip and next episode. */
    private void retryInfo(String id, long... delays) {
        if (delays.length == 0) return;
        final long[] rest = java.util.Arrays.copyOfRange(delays, 1, delays.length);
        ui.postDelayed(() -> {
            if (left || !id.equals(itemId) || info == null || !info.failed || pb == null) return;
            bg(() -> {
                try {
                    Playback.Info i = pb.info(id);
                    ui.post(() -> { if (!left && id.equals(itemId) && info != null && info.failed) applyInfo(i); });
                } catch (Exception e) {
                    Log.w(TAG, "item info retry: " + e.getMessage());
                    ui.post(() -> retryInfo(id, rest));
                }
            });
        }, delays[0]);
    }

    /** Tracks picked by hand are kept for the whole series, else for the title itself. */
    private static String trackKey(String id, Playback.Info i) { return i != null && i.episode && i.seriesId != null ? i.seriesId : id; }

    private String seriesAudioLang(String id, Playback.Info i, String audioLang) {
        String sa = String.valueOf(jf.prefs.getString("series_audio_" + trackKey(id, i), ""));
        return sa.isEmpty() ? audioLang : sa;
    }

    /** The tracks picked by hand (earlier episode, same film before) beat the general settings. */
    private int[] seriesDefaults(String id, Playback.Info i, String audioLang, String subMode, String subLang, Playback.Opts o) {
        return defaults(id, i, seriesAudioLang(id, i, audioLang), subMode, subLang, o);
    }

    private String localAudioLang; // set for a downloaded file: preferred audio language, applied in prepared()

    /** Position that could not be reported: kept for ProgressQueue (worker thread). */
    private void queueLate(String id, long posTicks, long runTicks) {
        ProgressQueue.add(this, jf.user(), id, posTicks, ProgressQueue.playedAt(posTicks, runTicks));
    }

    /** Report result: sent = an older waiting entry of the item is obsolete; failed = keep the position for later. */
    private void reported(boolean ok, String id, long posTicks, long runTicks) {
        if (ok) ProgressQueue.clear(this, jf.user(), id); else queueLate(id, posTicks, runTicks);
    }

    /** Network up? Reports of a local file only go out then (else they would queue up behind timeouts). */
    private boolean online() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) { return true; }
    }

    private boolean reportable(Playback.Plan p) { return p != null && (!p.local || online()); }

    /** A plan that arrived after the player moved on: end its server session so no transcode keeps running. */
    private void dropPlan(String id, Playback.Plan p) {
        if (p.direct) return;
        try { io.execute(() -> pb.dropEncoding(p)); } catch (RejectedExecutionException ignored) { new Thread(() -> pb.dropEncoding(p), "ff-drop").start(); } // io is already shut down when the screen was left
    }

    // ---- settings defaults (written by the phone settings page; numbers may be stored as int, long or text)
    private long prefNum(String k, long def) {
        Object v = jf.prefs.getAll().get(k);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) try { return Long.parseLong(((String) v).trim()); } catch (NumberFormatException ignored) {}
        return def;
    }

    /** PhoneSettings stores pref_subs as 0 = only forced, 1 = always, 2 = off; pickSubtitle wants the words. */
    static String subsMode(String v) { return "0".equals(v) ? "forced" : "1".equals(v) ? "always" : "2".equals(v) ? "off" : v; }

    private String prefStr(String k) {
        Object v = jf.prefs.getAll().get(k);
        return v == null ? null : v.toString();
    }

    /** Worker thread: default audio / subtitle track from the settings, written into `o`. Returns {audio, subtitle, burnt} (-1 = untouched). */
    private int[] defaults(String id, Playback.Info i, String audioLang, String subMode, String subLang, Playback.Opts o) {
        int[] r = {-1, -1, 0};
        if (i == null) return r;
        List<String> al = new ArrayList<>();
        List<Integer> an = new ArrayList<>(), sn = new ArrayList<>();
        for (Playback.Stream s : i.audio) { al.add(s.lang); an.add(s.index); }
        int a = PlayerLogic.ownTrack(jf.prefs.getString("track_audio_" + id, ""), an, al);
        if (a < 0) a = PlayerLogic.firstInLang(al, audioLang);
        if (a >= 0 && o.audioIndex < 0) { r[0] = i.audio.get(a).index; o.audioIndex = r[0]; o.audioKeepsDirect = true; }
        List<String> sl = new ArrayList<>();
        List<Boolean> fo = new ArrayList<>(), tx = new ArrayList<>();
        for (Playback.Stream s : i.subs) { sl.add(s.lang); fo.add(s.forced); tx.add(s.text); sn.add(s.index); }
        int si = PlayerLogic.keptSub(jf.prefs.getString("track_sub_" + id, ""), jf.prefs.getString("series_sub_" + trackKey(id, i), ""), sn, sl, fo, tx);
        if (si == -2) si = PlayerLogic.pickSubtitle(sl, fo, tx, subMode, subLang != null && !subLang.isEmpty() ? subLang : audioLang);
        if (si >= 0) {
            Playback.Stream s = i.subs.get(si);
            r[1] = s.index;
            if (!s.text) { r[2] = 1; o.subtitleIndex = s.index; } // picture subtitles: burnt in by the server
        }
        if (r[0] >= 0 || r[1] >= 0) Log.i(TAG, "settings default: audio " + r[0] + ", subtitle " + r[1] + (r[2] == 1 ? " (burnt in)" : ""));
        return r;
    }

    private void applyDefaults(int[] r) {
        if (r[0] >= 0) audioSel = r[0];
        if (r[1] >= 0) {
            stopTranslating();
            subSel = r[1];
            opts.subtitleIndex = r[2] == 1 ? r[1] : -1;
        }
    }

    /** Loading screen: fully black before the first smooth frames, half dark over the picture for a later stall. */
    private void loading(boolean on) {
        status(""); // the veil's dots show the loading
        status.setVisibility(on ? View.VISIBLE : View.GONE);
        veil.setAlpha(startedSmooth ? .55f : 1f);
        veil.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on && rendered) startedSmooth = true;
    }

    /** One Trickplay per item, with its disk cache (cacheDir/trick). */
    private void ensureTrick() {
        String src = plan != null ? plan.mediaSourceId : itemId, key = itemId + "|" + src; // the plan can arrive after the info
        if (trick != null && key.equals(trickFor)) return;
        if (trick != null) trick.close();
        trick = new Trickplay(this, pb, itemId, src, info.trick);
        trickFor = key;
        trick.room = false; // tick() opens it once the film has enough ahead
    }

    private void applyInfo(Playback.Info i) {
        info = i;
        subOffset = jf.prefs.getLong(offsetKey(), 0); // the timing set by hand stays for the whole series
        if (i.trick != null && pb != null && !inPip) { ensureTrick(); trick.prefetch(Math.max(0, posMs())); } // preview frames ready before the first skip
        osd.setTitles(i.title, i.sub);
        osd.setEpisodes(hasEpisodes() || queued(1) != null, hasEpisodes() ? "Folgen" : "Liste");
        long[] t = new long[i.chapters.size()];
        for (int k = 0; k < t.length; k++) t[k] = i.chapters.get(k).ticks;
        osd.setChapters(PlayerLogic.chapterFractions(t, i.runTicks));
        final String id = itemId;
        bg(() -> {
            List<PlayerLogic.Segment> l = pb.segments(id);
            ui.post(() -> {
                if (!id.equals(itemId) || l.isEmpty()) return;
                segs = l;
                outroMs = PlayerLogic.outroStart(l, durMs());
                skipIdx = -1;
            });
        });
        if (i.episode && i.seriesId != null && i.posTicks == 0) bg(() -> {
            org.json.JSONObject o = pb.previousEpisode(i.seriesId, id), u = o == null ? null : o.optJSONObject("UserData");
            if (u != null && !o.optString("Overview").isEmpty() && PlayerLogic.recapDue(u.optBoolean("Played"), u.optString("LastPlayedDate"), System.currentTimeMillis()))
                ui.post(() -> { if (!left && id.equals(itemId)) showRecap(o); });
        });
        if (i.episode && i.seriesId != null) {
            findNext(i.seriesId, id);
        } else {
            next = queued(1);
            osd.setNext(next != null);
            if (next == null && i.film) ui.postDelayed(() -> { // not before the film runs: it may ask for many collections
                if (left || !id.equals(itemId)) return;
                try {
                    epx.execute(() -> {
                        Jf.Item n = FilmSeries.after(jf, id);
                        ui.post(() -> { if (!left && n != null && id.equals(itemId) && next == null) { next = n; nextFilm = true; osd.setNext(true); } });
                    });
                } catch (RejectedExecutionException ignored) {}
            }, 8000);
        }
    }

    /** The following episode; without a connection it is asked for again, or the series would end here. */
    private void findNext(String series, String id) {
        bg(() -> {
            try {
                Jf.Item n = pb.nextEpisode(series, id);
                ui.post(() -> { if (!left && id.equals(itemId)) { next = n; osd.setNext(n != null); } });
            } catch (Exception e) {
                Log.w(TAG, "next episode: " + e.getMessage());
                if (PlayerLogic.retryable(e.getMessage())) ui.postDelayed(() -> { if (!left && id.equals(itemId)) findNext(series, id); }, 20_000);
            }
        });
    }

    /** Small network jobs on the setup thread (nothing starts after leave()). */
    private void bg(Runnable r) {
        try { side.execute(r); } catch (RejectedExecutionException ignored) {}
    }

    private void begin(Playback.Plan p, long startTicks) {
        mark("plan");
        plan = p;
        sessionOpen = true;
        if (p.burnt != opts.subtitleIndex) { // the server decided otherwise: the menu shows what really runs
            Log.w(TAG, "subtitles: asked for " + opts.subtitleIndex + ", the picture carries " + p.burnt);
            if (opts.subtitleIndex >= 0) flash("Untertitel konnten nicht geladen werden");
            stopTranslating();
            cues = null;
            subSel = opts.subtitleIndex = p.burnt;
        }
        if (knownSubs != null) { // a subtitle was just downloaded: switch to the track that is new
            for (Playback.Stream s : p.subs) if (!knownSubs.contains(s.index) && s.text) { stopTranslating(); subSel = s.index; cues = null; rememberTrack("sub", s); break; }
            knownSubs = null;
        }
        baseMs = p.baseTicks / PlayerLogic.TICKS_PER_MS;
        lastPosMs = startTicks / PlayerLogic.TICKS_PER_MS;
        Runnable go = () -> startPlayer(p, startTicks / PlayerLogic.TICKS_PER_MS);
        if (surfaceReady) go.run(); else whenSurface = go;
    }

    private void startPlayer(Playback.Plan p, long startMs) {
        release();
        prepared = false; rendered = false; paused = false; ended = false; startAfterSeek = false; pausePending = false; startedReported = false;
        lastCue = -2;
        try {
            final boolean exo = usingExo = PlayerLogic.useExo(p.local, exoFailed);
            final VideoEngine.Cb cb = new VideoEngine.Cb() {
                @Override public void prepared() { mark("ready"); if (!left) PlayerActivity.this.prepared(p, startMs); }
                @Override public void seekDone() { if (left) return; if (startAfterSeek) { startAfterSeek = false; startNow(); if (pausePending) { pausePending = false; playPause(); } } }
                @Override public void size(int w, int hh) { videoW = w; videoH = hh; fit(); updatePip(); }
                @Override public void buffering(boolean on) {
                    if (left) return;
                    buffering = on;
                    loading(buffering || !rendered);
                }
                @Override public void firstFrame() {
                    if (left) return;
                    ui.removeCallbacks(renderDog);
                    if (!rendered) mark("picture");
                    rendered = true;
                    everPlayed = true;
                    if (plan != null && plan.direct) directWorked = true;
                    loading(buffering); // the reconnect budget is renewed in recover() when the position moved on, not by every first frame
                    if (!startedReported) {
                        startedReported = true;
                        lastReport = System.currentTimeMillis();
                        final Playback.Plan pl = plan;
                        final String id = itemId;
                        final long pos = posMs() * PlayerLogic.TICKS_PER_MS;
                        final int a = audioSel >= 0 ? audioSel : pl.defaultAudio, s = PlayerLogic.reportSub(subSel);
                        if (reportable(pl)) try { io.execute(() -> pb.started(id, pl, pos, a, s)); } catch (RejectedExecutionException ignored) {}
                    }
                    if (hold) { hold = false; boolean call = lostByFocus; if (!paused) playPause(); lostByFocus = call; }
                    if (lateAudio != null || lateSub != null) { final int g = gen; ui.post(() -> { if (g == gen && !left) applyLate(); }); }
                }
                @Override public void ended() {
                    if (left) return;
                    // HLS: NuPlayer reports "completed" when the connection drops; far before the end that is a reconnect, not the end
                    // the same spot twice (a broken file end, a too long runtime): that is the end, not a dropped connection (no endless loop)
                    boolean again = earlyAt >= 0 && Math.abs(lastPosMs - earlyAt) < 30_000;
                    if (plan != null && !plan.direct && !again && PlayerLogic.earlyEnd(lastPosMs, durMs()) && PlayerLogic.retryDelayMs(retry) >= 0) {
                        earlyAt = lastPosMs;
                        recover("Stream endete zu früh", lastPosMs);
                    } else onEnded();
                }
                @Override public void error(String why) { if (!left) fail(why); }
            };
            bufferedF = 0;
            Log.i(TAG, "engine " + (exo ? "exoplayer" : "mediaplayer"));
            TrailerBg.awaitGone();
            VideoEngine e = exo ? new VideoEngine.Exo(this, jf.auth(), p, startMs - baseMs > 3000 ? startMs - baseMs : 0, audioSel >= 0 ? audioSel : p.defaultAudio, surface.getHolder(), cb) : new VideoEngine.Mp(this, p, jf.auth(), surface.getHolder(), cb);
            eng = e;
            attachNight(e);
            ui.removeCallbacks(prepareDog);
            // phone: a direct stream that needs >10 s to prepare (seen: HTTP 416 retries every 3 s on a remote server) goes to HLS early
            ui.postDelayed(prepareDog, touch && p.direct ? 10_000 : PREPARE_MS);
        } catch (Exception e) {
            fail("Player lässt sich nicht starten");
        }
    }

    private void prepared(Playback.Plan p, long startMs) {
        final VideoEngine m = eng;
        if (m == null) return;
        ui.removeCallbacks(prepareDog);
        prepared = true;
        // HLS: NuPlayer often lists no video track before the first segment plays; renderDog below still catches a stream without a picture
        if (p.direct && !m.hasVideo()) { fail("Die Datei enthält kein abspielbares Bild"); return; }
        ui.postDelayed(renderDog, p.direct ? RENDER_MS : 2 * RENDER_MS); // server stream: 30 s (a resume jump may need a fresh transcode); a picture that never comes (4K that the decoder takes silently) counts as a failure
        // Track chosen in the player (settings, menu): selected before start (MediaPlayer keeps the old track's buffered audio when
        // switched while playing, and starts with the file's flagged track, not always the first). If the engine cannot select it,
        // the server converts that track.
        // Downloaded file (MediaPlayer): the plan has no track list, so it is built from the player's own (index = position) and the preferred language picked from it
        if (p.local && p.audio.isEmpty() && audioSel < 0 && localAudioLang != null && !localAudioLang.isEmpty()) {
            List<String> langs = m.audioLangs();
            if (langs != null) {
                for (int i = 0; i < langs.size(); i++) {
                    Playback.Stream st = new Playback.Stream();
                    st.index = i; st.type = "Audio"; st.lang = langs.get(i);
                    p.audio.add(st);
                }
                int a = langs.size() > 1 ? PlayerLogic.firstInLang(langs, localAudioLang) : -1;
                if (a >= 0) audioSel = p.audio.get(a).index;
                if (langs.size() < 2) p.audio.clear(); // one track: nothing to choose, keep the plan as it was
            }
        }
        int want = audioSel >= 0 ? audioSel : p.defaultAudio;
        // Fire TV MediaPlayer cannot select: it is only safe to direct-play when the wanted track is both the first and the flagged one (or none
        // is flagged), since it is unclear which of the two the Amazon player starts with. Every other case goes to the server.
        boolean firstOnFire = !m.isExo() && DeviceProfile.amazon() && !p.audio.isEmpty() && want == p.audio.get(0).index && !otherFlagged(p.audio, want);
        if (p.direct && want >= 0 && p.audio.size() > 1 && !firstOnFire && !m.selectAudio(p, want)) {
            // a real choice; with MediaPlayer on Fire TV also the server's default (it cannot select, and which track it starts with is unclear)
            if (!p.local && (audioSel >= 0 || !m.isExo() && DeviceProfile.amazon())) {
                Log.i(TAG, "audio track " + want + " not selectable in the player: transcode with it");
                audioSel = want;
                opts.audioIndex = want;
                reopen(startMs);
                return;
            }
        }
        updatePip();
        // Resume by seek (MediaPlayer; ExoPlayer was started at the place). baseMs > 0 only when the HLS URL itself starts at the resume point; the player clock then runs from 0.
        long into = startMs - baseMs;
        if (into > 3000 && !m.isExo()) {
            startAfterSeek = true;
            Log.i(TAG, "resume by seek" + (p.direct ? " (direct)" : " (hls, stream base " + baseMs / 1000 + " s)"));
            m.seekTo(into);
        } else startNow();
        if (subSel >= 0 && opts.subtitleIndex < 0 && cues == null) { if (xlate) translate(); else fetchSubtitle(subSel); }
    }

    /** True if a track other than `index` carries the file's default flag. */
    static boolean otherFlagged(List<Playback.Stream> audio, int index) {
        for (Playback.Stream s : audio) if (s.isDefault && s.index != index) return true;
        return false;
    }

    private void startNow() {
        VideoEngine m = eng;
        if (m == null) return;
        try {
            m.start();
            if (speed != 1f) applySpeed();
        } catch (Exception e) { fail("Player lässt sich nicht starten"); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // a pause before had taken it away
        stallPos = -1;
        osd.setPlaying(true);
    }

    private final Runnable prepareDog = () -> fail("Zeitüberschreitung beim Laden");
    private final Runnable renderDog = () -> fail("Es kommt kein Bild");

    /** Direct play that does not work gets exactly one more try as an HLS transcode; anything else ends in the error message. */
    private void fail(String why) {
        if (left || errored) return;
        Log.w(TAG, "playback failed (" + (plan != null && plan.direct ? "direct" : "transcode") + "): " + why);
        ui.removeCallbacks(prepareDog);
        ui.removeCallbacks(renderDog);
        if (PlayerLogic.exoFallback(usingExo, everPlayed, exoFailed)) { // ExoPlayer never showed a picture: the old MediaPlayer path (its own PlaybackInfo, then HLS as before)
            exoFailed = true;
            Log.i(TAG, "exoplayer failed before the first picture: MediaPlayer");
            reopen(posMs());
            return;
        }
        if (plan != null && plan.direct && !directBroken && !directWorked) {
            directBroken = true;
            Log.i(TAG, "retry once with transcoding");
            reopen(posMs());
            return;
        }
        if (everPlayed) recover(why, lastPosMs); // it played before: network gone, WLAN switch, server restart -> reconnect at the position
        else error(why);
    }

    /** Reconnect with growing pauses (about a minute in all), same mode as before, from `atMs`; then the error message. */
    private void recover(String why, long atMs) {
        hold |= paused;
        if (failAt >= 0 && Math.abs(atMs - failAt) > 30_000) retry = 0; // it really got further than last time: a new budget
        failAt = atMs;
        int d = PlayerLogic.retryDelayMs(retry);
        if (d < 0) { error(why); return; }
        retry++;
        Log.w(TAG, "reconnect " + retry + " in " + d / 1000 + " s at " + atMs / 1000 + " s: " + why);
        stopReportAt(atMs);
        release(true); // the reload comes after the delay: the blocking release must not freeze the screen
        plan = null;
        final int g = ++gen;
        lastPosMs = atMs;
        osd.hide();
        loading(true);
        status("Verbindung unterbrochen \u2026");
        Line.reset(); // measure the line again (the phone may have changed from WLAN to mobile data)
        ui.postDelayed(() -> { if (g == gen && !left) load(atMs * PlayerLogic.TICKS_PER_MS); }, d);
    }

    private boolean pausePending;
    private final Runnable errLeave = () -> { if (!left) leave(); };

    private void error(String why) {
        if (errored) return;
        errored = true;
        gen++;
        stopReport();
        release();
        osd.hide();
        subText.setVisibility(View.GONE);
        nextCard.setVisibility(View.GONE);
        skipBtn.setVisibility(View.GONE);
        updatePip();
        status("Wiedergabe nicht möglich: " + why);
        status.setVisibility(View.VISIBLE);
        if (askView != null) root.removeView(askView);
        FrameLayout.LayoutParams lp = askBox(LinearLayout.HORIZONTAL, 164, "Erneut versuchen", "Zurück");
        lp.topMargin = Ui.dp(80); // under the message
        root.addView(askView, lp);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // nobody there: the screen may go off
        ui.postDelayed(errLeave, 60_000);
    }

    private void closeError() {
        if (!errored) return;
        errored = false;
        ui.removeCallbacks(errLeave);
        if (askView != null) root.removeView(askView);
        askView = null;
    }

    /** From the error screen: the same title again from the last position. */
    private void again() {
        closeError();
        hold = paused = false;
        flash("Neuer Versuch \u2026");
        plan = null;
        load(lastPosMs * PlayerLogic.TICKS_PER_MS);
    }

    /** New PlaybackInfo (audio, quality, burnt-in subtitles, direct -> transcode) from the current position. */
    private void reopen(long posMs) {
        hold |= paused;
        stopReport();
        release();
        plan = null;
        load(posMs * PlayerLogic.TICKS_PER_MS);
    }

    private static String friendly(Exception e) {
        String m = String.valueOf(e.getMessage());
        if (m.contains("HTTP 401") || m.contains("HTTP 403")) return "Anmeldung nicht mehr gültig";
        if (m.contains("HTTP 404")) return "Titel nicht gefunden";
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException || e instanceof java.net.SocketTimeoutException)
            return "keine Verbindung zum Server";
        return m.isEmpty() || m.equals("null") ? "unbekannter Fehler" : m;
    }

    // ---- state helpers
    private long posMs() {
        VideoEngine m = eng;
        if (m != null && prepared) try { lastPosMs = baseMs + m.pos(); } catch (IllegalStateException ignored) {}
        return lastPosMs;
    }

    private long durMs() {
        if (plan != null && plan.runTicks > 0) return plan.runTicks / PlayerLogic.TICKS_PER_MS;
        if (info != null && info.runTicks > 0) return info.runTicks / PlayerLogic.TICKS_PER_MS;
        VideoEngine m = eng; // a local file without any known length: what the file says
        if (m != null && prepared && plan != null && plan.local) try { return m.dur(); } catch (Exception ignored) {}
        return 0;
    }

    private String offsetKey() { return "subofs_" + (hasEpisodes() ? info.seriesId : itemId); }
    private boolean hasEpisodes() { return info != null && info.episode && info.seriesId != null; }
    private boolean episodesOpen() { return episodes != null && episodes.isOpen(); }

    private void release() { release(false); }

    /** `async`: a blocking HLS MediaPlayer release goes to its own thread (only where the next engine starts later, e.g. after a reconnect delay). */
    private void release(boolean async) {
        releaseNight();
        ui.removeCallbacks(prepareDog);
        ui.removeCallbacks(renderDog);
        VideoEngine m = eng;
        eng = null;
        prepared = false;
        if (m != null) try { m.release(async); } catch (Exception ignored) {}
    }

    private void fit() {
        int rw = root.getWidth(), rh = root.getHeight();
        if (rw == 0 || rh == 0 || videoW == 0 || videoH == 0) return;
        float s = fill ? Math.max((float) rw / videoW, (float) rh / videoH) : Math.min((float) rw / videoW, (float) rh / videoH);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(videoW * s), Math.round(videoH * s), Gravity.CENTER);
        surface.setLayoutParams(lp);
    }

    // ---- reports
    private void sendProgress(String event) {
        if (pb == null || plan == null) return;
        if (!reportable(plan)) { // a downloaded file offline: keep the position for later
            if (plan.local && prepared && posMs() > 0) { final String qid = itemId; final long qp = posMs() * PlayerLogic.TICKS_PER_MS, qr = plan.runTicks; try { io.execute(() -> queueLate(qid, qp, qr)); } catch (RejectedExecutionException ignored) {} }
            return;
        }
        if (!startedReported) return;
        final Playback.Plan pl = plan;
        final String id = itemId;
        final long pos = posMs() * PlayerLogic.TICKS_PER_MS;
        Log.i(TAG, "report " + event + " at " + pos / PlayerLogic.TICKS_PER_MS / 1000 + " s");
        final boolean ps = paused;
        final int a = audioSel >= 0 ? audioSel : pl.defaultAudio, s = PlayerLogic.reportSub(subSel);
        final long run = pl.runTicks;
        try { io.execute(() -> reported(pb.progress(id, pl, pos, ps, event, a, s), id, pos, run)); } catch (RejectedExecutionException ignored) {}
    }

    /** Stopped for the current session (so the server ends its transcode). */
    private void stopReport() { stopReportAt(posMs()); }

    private void stopReportAt(long posMs) {
        if (pb == null || plan == null || !sessionOpen || (!startedReported && plan.direct)) return;
        if (!reportable(plan)) {
            startedReported = false; sessionOpen = false;
            if (posMs > 0) { final String qid = itemId; final long qp = posMs * PlayerLogic.TICKS_PER_MS, qr = plan.runTicks; try { io.execute(() -> queueLate(qid, qp, qr)); } catch (RejectedExecutionException ignored) {} }
            return;
        }
        final Playback.Plan pl = plan;
        final String id = itemId;
        startedReported = false;
        sessionOpen = false;
        try {
            final long tk = posMs * PlayerLogic.TICKS_PER_MS, run = pl.runTicks;
            io.execute(() -> reported(pb.stopped(id, pl, tk), id, tk, run)); // the server marks it played itself
        } catch (Exception ignored) {}
    }

    private void leave() {
        if (left) return;
        stopReport();
        shutdown();
        if (visible && getIntent().getBooleanExtra(EXTRA_BACK, false)) moveTaskToBack(true); // started by the launcher: back to its card, the player's pages stay as they were
        finish();
    }

    /** Everything that ends with the activity; the player is released off the UI thread (HLS release can block for seconds). */
    private void shutdown() {
        left = true;
        gen++;
        stopTranslating();
        if (askDialog != null) askDialog.dismiss();
        if (live == this) live = null;
        Remote.clearVideo(remote);
        Remote.drop(this);
        ui.removeCallbacksAndMessages(null);
        final VideoEngine m = eng;
        eng = null;
        prepared = false;
        releaseNight();
        if (trick != null) { trick.close(); trick = null; }
        if (ahead != null) { ahead.close(); ahead = null; }
        if (m != null) try { m.release(true); } catch (Exception ignored) {} // Exo: right here on the main thread; MediaPlayer: on its own thread (HLS release can block)
        if (audioMgr != null) try { audioMgr.abandonAudioFocus(focusL); } catch (Exception ignored) {}
        if (rx != null) try { unregisterReceiver(rx); } catch (Exception ignored) {}
        rx = null;
        io.shutdown();   // lets the queued Stopped report finish
        setup.shutdown();
        side.shutdown();
        epx.shutdown();
    }

    private final Runnable stopLeave = this::leave;

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        ui.removeCallbacks(stopLeave); // back in front: the film waits paused where it was
    }

    /**
     * Screen off, Home, a call, the TV screensaver: the film pauses and keeps its place (PH-91, TV-60). It ends for good only when the
     * activity is finishing, was not yet playing, or nobody comes back within a while (the server session must not hang open).
     */
    @Override protected void onStop() {
        super.onStop();
        visible = false;
        if (isFinishing() || left || !prepared || errored || ended) { leave(); return; }
        if (!paused) { playPause(); cut(); }
        ui.removeCallbacks(stopLeave);
        ui.postDelayed(stopLeave, touch ? 30 * 60_000L : 10 * 60_000L);
    }

    @Override protected void onResume() {
        super.onResume();
        HomeNet.check(jf, () -> {});
        if (cutAt != 0 && cutSeen == 0) cutSeen = SystemClock.elapsedRealtime();
        String said = SayActivity.take();
        if (said != null) root.post(() -> said(said));
    }

    // ---- voice key (words from the launcher, see SayActivity)
    private void said(String text) {
        if (left) return;
        autoRun = 0; // somebody is there
        VoiceLogic.Cmd c = VoiceLogic.parse(text, VoiceLogic.Where.VIDEO);
        boolean pause = c != null && c.kind == VoiceLogic.Kind.PAUSE, cut = paused && VoiceLogic.goOn(SystemClock.elapsedRealtime(), cutAt, cutSeen);
        if (cut || pause) lostByFocus = false; // Alexa's sound ending later changes nothing any more
        if (cut && !pause) playPause();
        if (text.isEmpty()) return;
        if (sleeping) wake();
        if (VoiceLogic.way(c, VoiceLogic.Where.VIDEO, false) == VoiceLogic.Way.DO && plan != null && info != null && prepared && !ended && askView == null && run(c)) return;
        String no = c == null ? "Das habe ich nicht verstanden" : "Das geht hier nicht";
        java.util.function.Consumer<String> note = t -> { if (left) return; if (rendered) flash(t); else android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show(); };
        HomeSheet.say(this, jf, text, () -> note.accept(no), note); // "Licht aus" during a film
    }

    /** False = not possible here. */
    private boolean run(VoiceLogic.Cmd c) {
        switch (c.kind) {
            case PAUSE: remote.pause(); return true;
            case RESUME: remote.unpause(); return true;
            case NEXT: if (next == null) return false; userNext(); return true;
            case PREV: previous(); return true;
            case RESTART: remote.seekTo(0); return true;
            case SEEK_BY: seekBy(c.sec * 1000L); return true;
            case SEEK_TO: if (c.sec * 1000L >= durMs()) return false; seekTo(c.sec * 1000L); return true;
            case SPEED_SET: speed = c.speed; applySpeed(); return true;
            case SPEED_UP: case SPEED_DOWN: speed = Math.max(.5f, Math.min(2f, speed + (c.kind == VoiceLogic.Kind.SPEED_UP ? .25f : -.25f))); applySpeed(); return true;
            case SKIP_INTRO: if (skipIdx < 0) return false; skip(); return true;
            case SKIP_CREDITS: if (next == null || outroMs <= 0 || posMs() < outroMs) return false; userNext(); return true;
            case SUB_OFF: selectSubtitle(null); return true;
            case SUB_ON: if (subSel >= 0) return true; return sub(null);
            case SUB_LANG: return sub(PlayerLogic.langName(c.lang));
            case SUB_NEXT: {
                if (plan.subs.isEmpty()) return false;
                int at = -1;
                for (int i = 0; i < plan.subs.size(); i++) if (plan.subs.get(i).index == subSel) at = i;
                selectSubtitle(plan.subs.get((at + 1) % plan.subs.size()));
                return true;
            }
            case SUB_TRANSLATE: { Playback.Stream s = xlateSource(); if (s == null) return false; selectTranslated(s); return true; }
            case AUDIO_NEXT: {
                if (plan.audio.size() < 2) return false;
                int cur = audioSel >= 0 ? audioSel : plan.defaultAudio, at = -1;
                for (int i = 0; i < plan.audio.size(); i++) if (plan.audio.get(i).index == cur) at = i;
                selectAudio(plan.audio.get((at + 1) % plan.audio.size()));
                return true;
            }
            case AUDIO_LANG:
                for (Playback.Stream s : plan.audio) if (PlayerLogic.langName(s.lang).equals(PlayerLogic.langName(c.lang))) { selectAudio(s); return true; }
                return false;
            case SAVE_SCENE: {
                String k = "scenes_" + itemId, saved = jf.prefs.getString(k, ""), after = PlayerLogic.toggleScene(saved, posMs());
                if (after.length() > saved.length()) jf.prefs.edit().putString(k, after).apply(); // else it is kept already
                flash("Szene gemerkt");
                return true;
            }
            case SLEEP_IN: setSleep(c.sec * 1000L, false); flash("Einschlaftimer: " + sleepLabel()); return true;
            case SLEEP_END: setSleep(0, true); flash("Einschlaftimer: " + sleepLabel()); return true;
            case SLEEP_OFF: setSleep(0, false); flash("Einschlaftimer aus"); return true;
            case VOL_UP: case VOL_DOWN: return Remote.louder(this, c.kind == VoiceLogic.Kind.VOL_UP);
            case ASK: openAsk(); if (askDialog != null) askDialog.own(c.text); return true;
            default: return false;
        }
    }

    /** Full subtitles in this language (its name), or null: German, else the first ones. */
    private boolean sub(String lang) {
        Playback.Stream pick = null;
        for (Playback.Stream s : plan.subs) {
            if (s.forced || lang != null && !PlayerLogic.langName(s.lang).equals(lang)) continue;
            if (pick == null || AiLogic.german(s.lang) && !AiLogic.german(pick.lang)) pick = s;
        }
        if (pick != null) selectSubtitle(pick);
        return pick != null;
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (!left) { stopReport(); shutdown(); }
    }

    // ---- crash: the last position still reaches the server (progress every 10 s covers a kill)
    private static void installCrashHook() {
        if (crashHook) return;
        crashHook = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> {
            PlayerActivity a = live;
            if (a != null) a.crashStop();
            if (prev != null) prev.uncaughtException(t, ex);
        });
    }

    private void crashStop() {
        final Playback pbk = pb;
        final Playback.Plan pl = plan;
        final String id = itemId;
        final long pos = lastPosMs;
        if (pbk == null || pl == null || !sessionOpen || pl.local) return;
        Thread th = new Thread(() -> pbk.stopped(id, pl, pos * PlayerLogic.TICKS_PER_MS));
        th.start();
        try { th.join(1500); } catch (InterruptedException ignored) {}
    }

    // ---- picture-in-picture (phone only) + headphones unplugged
    private boolean pipAllowed() { return touch && Build.VERSION.SDK_INT >= 26 && prepared && !errored && !ended && !left; }

    private android.app.PictureInPictureParams pipParams() {
        android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder();
        int w = videoW > 0 ? videoW : 16, h = videoH > 0 ? videoH : 9;
        if (w * 100L > h * 239L) { w = 239; h = 100; } else if (h * 100L > w * 239L) { w = 100; h = 239; } // Android allows 1:2.39 .. 2.39:1
        b.setAspectRatio(new android.util.Rational(w, h));
        List<android.app.RemoteAction> acts = new ArrayList<>();
        acts.add(pipAction(1, android.R.drawable.ic_media_rew, "\u2212" + jumpSec + " s"));
        acts.add(pipAction(0, paused ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause, paused ? "Abspielen" : "Pause"));
        acts.add(pipAction(2, android.R.drawable.ic_media_ff, "+" + jumpSec + " s"));
        b.setActions(acts);
        if (Build.VERSION.SDK_INT >= 31) { b.setAutoEnterEnabled(pipAllowed()); b.setSeamlessResizeEnabled(true); }
        return b.build();
    }

    private android.app.RemoteAction pipAction(int code, int icon, String title) {
        Intent i = new Intent(ACTION_PIP).setPackage(getPackageName()).putExtra("c", code); // explicit package: only this app receives it
        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(this, code, i,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        return new android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, icon), title, title, pi);
    }

    /** Keeps the PiP window's ratio, buttons and auto-enter (API 31+) in step with the player. */
    private void updatePip() {
        if (!touch || Build.VERSION.SDK_INT < 26 || left) return;
        try { setPictureInPictureParams(pipParams()); } catch (Exception e) { Log.w(TAG, "pip params: " + e); }
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // API 31+ enters by itself (setAutoEnterEnabled); before that, Home asks for it here
        if (Build.VERSION.SDK_INT >= 26 && Build.VERSION.SDK_INT < 31 && pipAllowed()) {
            try { enterPictureInPictureMode(pipParams()); } catch (Exception e) { Log.w(TAG, "pip: " + e); }
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean pip, android.content.res.Configuration c) {
        super.onPictureInPictureModeChanged(pip, c);
        inPip = pip;
        Log.i(TAG, "pip " + pip);
        if (pip) {
            osd.hide();
            if (hud != null) hud.setVisibility(View.GONE);
            if (seekFb != null) seekFb.setVisibility(View.GONE);
            nextCard.setVisibility(View.GONE);
            skipBtn.setVisibility(View.GONE);
            skipIdx = -1;
            if (episodesOpen()) episodes.close();
            infoView.setVisibility(View.GONE);
            applySubStyle(); // subtitles stay, sized for the small window
        } else {
            applySubStyle();
            if (infoOn) infoView.setVisibility(View.VISIBLE);
            immersive();
            root.requestApplyInsets();
            if (!errored && prepared) osd.show();
        }
    }

    private void registerRx() {
        rx = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (left) return;
                if (android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) { if (!paused && prepared) playPause(); return; } // headphones out: no film through the speaker
                switch (i.getIntExtra("c", -1)) {
                    case 0: playPause(); break;
                    case 1: seekBy(-jumpSec * 1000L); break;
                    case 2: seekBy(jumpSec * 1000L); break;
                    default:
                }
            }
        };
        android.content.IntentFilter f = new android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        try {
            if (Build.VERSION.SDK_INT >= 33) { if (touch) f.addAction(ACTION_PIP); registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED); }
            else {
                registerReceiver(rx, f); // the system's "noisy" broadcast: the worst another app can do is pause
                // our own PiP buttons: only senders that hold our signature permission (a plain receiver would take them from any app)
                if (touch) registerReceiver(rx, new android.content.IntentFilter(ACTION_PIP), "de.firefree.player.permission.PIP", null);
            }
        } catch (Exception e) { rx = null; Log.w(TAG, "receiver: " + e); }
    }

    /** End of the file: report it, then the next episode (if there is one) or back to the app. */
    private void onEnded() { onEnded(false); }

    /** Jumps to the next (dir > 0) or the previous chapter (more than 3 s into one: its start). False = no chapter to go to. */
    private boolean chapterSkip(int dir) {
        if (info == null || info.chapters.isEmpty() || ended) return false;
        long pos = posMs(), tgt = -1;
        for (Playback.Chapter c : info.chapters) {
            long ms = c.ticks / PlayerLogic.TICKS_PER_MS;
            if (dir > 0 && ms > pos + 500) { tgt = ms; break; }
            if (dir < 0 && ms < pos - 3000) tgt = ms;
        }
        if (tgt < 0 && dir < 0) tgt = 0;
        if (tgt < 0) return false;
        seekTo(tgt);
        osd.show();
        return true;
    }

    /** The user wants the next episode now (next button, card tap, OK on the card). */
    @Override public void next() { userNext(); }
    private void userNext() { if (next != null && !ended) onEnded(true); }

    /** OK while the next-episode card shows starts it. Not when paused (OK resumes) or while scrubbing (OK confirms the position). */
    private boolean nextIfVisible() {
        if (next == null || paused || pendingMs >= 0 || nextCard.getVisibility() != View.VISIBLE) return false;
        if (creditsSel) watchCredits(); else userNext();
        return true;
    }

    /** The selected one of the two is white, like every focused button. */
    private void selectCredits(boolean on) {
        creditsSel = on;
        creditsBtn.setBackground(Ui.box(on ? 0xFFFFFFFF : Ui.CARD, 12, 0, 0));
        creditsBtn.setTextColor(on ? 0xFF000000 : 0xFFFFFFFF);
        nextBox.setBackground(Ui.box(on ? Ui.CARD : 0xFFFFFFFF, 12, 0, 0));
        nextHead.setTextColor(on ? 0xFFFFFFFF : 0xFF000000);
        nextSub.setTextColor(on ? 0xFFB0B0B0 : 0xFF55555E);
    }

    /** The credits run on; the next episode starts at the real end. */
    private void watchCredits() { nextDismissed = true; nextCard.setVisibility(View.GONE); }

    /** `user`: asked for by the user (next button, card tap/OK); otherwise the file ran out and "Nächste Folge automatisch" decides. */
    private void onEnded(boolean user) {
        if (ended) return;
        ended = true;
        final long dur = durMs(), pos = posMs();
        // skipped by hand early (minute 3): the real position, so the episode is not marked as watched; near the end (credits, card on screen) = watched
        stopReportAt(dur > 0 && !(user && pos < dur * 9 / 10 && nextCard.getVisibility() != View.VISIBLE) ? dur : pos);
        Jf.Item n = next;
        if (n == null) { leave(); return; }
        boolean video = queued(1) != null;
        if (!user && (!video && !autoCard() || sleepEnd)) { leave(); return; } // autoplay off / nobody there / sleep timer "end of episode": nothing switches by itself
        if (!user && !video) autoRun++;
        reset(n.id, nextFilm && !n.isPlayed ? n.posTicks : 0); // a film that was begun goes on where it was
    }

    /** Episode sheet: another episode in this same player; the current one is reported at its real position (not as watched). */
    private void switchTo(Jf.Item n) {
        if (episodes != null) episodes.close();
        if (n.id.equals(itemId)) return;
        ended = true;
        stopReportAt(posMs());
        long from = !n.isPlayed && n.posTicks > 0 ? n.posTicks : 0;
        Log.i(TAG, "episode sheet: switch" + (from > 0 ? " (resume)" : ""));
        reset(n.id, from);
    }

    /** Channel keys of the remote: next / previous episode (or video of the queue). Like the episode sheet: the position here is kept, nothing is marked as watched. */
    private void channel(int dir) {
        final String id = itemId;
        if (dir > 0) { if (next != null) switchTo(next); else flash("Keine weitere Folge"); return; }
        Jf.Item q = queued(-1);
        if (q != null) { switchTo(q); return; }
        if (info == null || info.seriesId == null || info.seriesId.isEmpty()) { seekTo(0); return; } // a film: back to its start
        final String series = info.seriesId;
        try {
            epx.execute(() -> {
                org.json.JSONObject o = pb.previousEpisode(series, id);
                java.util.List<Jf.Item> l = new java.util.ArrayList<>();
                try { if (o != null) l.addAll(Jf.parse(new org.json.JSONObject().put("Items", new org.json.JSONArray().put(o)).toString())); } catch (Exception ignored) {}
                ui.post(() -> {
                    if (left || !id.equals(itemId)) return; // switched again meanwhile
                    if (l.isEmpty()) flash("Das ist die erste Folge"); else switchTo(l.get(0));
                });
            });
        } catch (RejectedExecutionException ignored) {}
    }

    /** Everything that belongs to one item goes; then `id` loads from startTicks. */
    private void reset(String id, long startTicks) {
        autoSkipped = 0;
        hold = paused = false; // another title starts playing
        lateAudio = lateSub = null;
        closeError();
        hidePauseScreen();
        itemId = id;
        if (episodes != null) { final View ev = episodes.view; ui.postDelayed(() -> root.removeView(ev), 300); episodes = null; } // the next item builds its own sheet
        if (trick != null) { trick.close(); trick = null; }
        osd.hidePreview();
        info = null; plan = null; next = null; nextFilm = false; cues = null; echo = null; echoFor = ""; echoUntil = -1; echoOn = false;
        hideRecap();
        osd.setNext(false);
        stopTranslating();
        if (askDialog != null) askDialog.dismiss();
        subSel = -1; audioSel = -1;
        opts.audioIndex = -1; opts.subtitleIndex = -1;
        directBroken = false; directWorked = false; exoFailed = false; everPlayed = false; retry = 0; failAt = -1; earlyAt = -1; baseMs = 0; lastPosMs = 0; pendingMs = -1; subOffset = 0;
        segs = null; outroMs = -1; skipIdx = -1; nextDismissed = false; lastCount = -1;
        skipBtn.setVisibility(View.GONE);
        nextCard.setVisibility(View.GONE);
        subText.setVisibility(View.GONE);
        osd.hide();
        release();
        load(startTicks);
    }

    // ---- 250 ms heartbeat: subtitles, OSD numbers, next-episode card, 10 s progress
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (left) return;
            if (prepared && eng != null) {
                long pos = posMs(), dur = durMs();
                bufferedF = eng.buffered();
                updateSubtitle(pos);
                if (osd.isShown()) osd.update(pendingMs >= 0 ? pendingMs : pos, dur, speed);
                updateSkip(pos);
                updateNext(PlayerLogic.nextRemaining(pos, dur, autoCard() ? outroMs : -1), PlayerLogic.nextWindow(dur, outroMs, autoCard()));
                spareLine(pos, dur);
                updateSleep(pos, dur);
                if (osd.isShown()) osd.setBuffered(plan != null && plan.direct && !plan.local ? bufferedF : 0f);
                if (infoOn && ++infoTick % 4 == 0) updateInfo();
                long now = System.currentTimeMillis();
                if (rendered && !paused && now - lastReport >= REPORT_MS) { lastReport = now; sendProgress("TimeUpdate"); }
                // stuck stream: playing, a picture was there, but the clock has not moved for STALL_MS -> reconnect
                long up = SystemClock.uptimeMillis();
                if (!rendered || paused || startAfterSeek || pendingMs >= 0 || ended || pos != stallPos) { stallPos = pos; stallSince = up; }
                else if (up - stallSince > PlayerLogic.STALL_MS) { // stuck in the last minute = the end that never got reported
                    stallPos = -1;
                    if (dur > 0 && pos >= dur - 60_000) onEnded(); else fail("Stream hängt");
                }
            }
            if (!left) ui.postDelayed(this, 250);
        }
    };

    private void updateSubtitle(long pos) {
        if (pos < echoUntil) echoOn = true;
        else if (echoOn) { echoOn = false; echoUntil = -1; }
        List<PlayerLogic.Cue> cues = this.cues != null ? this.cues : subSel < 0 && echoOn ? echo : null;
        int i = cues == null ? -1 : PlayerLogic.cueAt(cues, pos - subOffset);
        if (i == lastCue || lastCue == -3 && i < 0) return; // -3: the style sample stays for its 2.5 s
        lastCue = i;
        if (i < 0) subText.setVisibility(View.GONE);
        else { subText.setText(cues.get(i).text); subText.setVisibility(View.VISIBLE); }
    }

    private void updateNext(long remaining, long window) {
        if (queued(1) != null) return; // music videos: no card, the next one simply follows
        if (autoCard() && !sleepEnd && outroMs > 0 && next != null && !nextDismissed && !ended && remaining <= 0 && !paused && pendingMs < 0) { if (creditsSel && nextCard.getVisibility() == View.VISIBLE) watchCredits(); else onEnded(); return; } // credits: the card ran out
        int s = next == null || osd.panelOpen() || ended || nextDismissed || inPip || sleepEnd || episodesOpen() ? 0 : PlayerLogic.nextCountdown(remaining, window);
        if (s == 0) { lastCount = -1; if (nextCard.getVisibility() == View.VISIBLE) nextCard.setVisibility(View.GONE); return; }
        if (s == lastCount) return; // text changes once a second, not on every 250 ms tick
        if (lastCount < 0) nextSub.setText(nextFilm ? next.name + (next.year > 0 ? " (" + next.year + ")" : "") : next.episodeLabel(":") + " - " + next.name);
        lastCount = s;
        nextHead.setText(nextFilm ? "Nächster Film" : autoNow() ? "Nächste Folge in " + s + " s" : autoNext ? "Schaust du noch?" : "Nächste Folge"); // autoplay off: no countdown, nothing switches by itself
        if (nextCard.getVisibility() != View.VISIBLE) {
            selectCredits(false);
            creditsBtn.setVisibility(outroMs > 0 ? View.VISIBLE : View.GONE);
            nextCard.setTranslationY(osd.isShown() ? -Ui.dp(OSD_LIFT) : 0);
            nextCard.setAlpha(0f);
            nextCard.setVisibility(View.VISIBLE);
            nextCard.animate().alpha(1f).setDuration(160).start();
        }
    }

    /** What may load beside the film: preview pictures and the next episode, only while the film has enough ahead and never over mobile data. */
    private void spareLine(long pos, long dur) {
        if (eng == null || plan == null) return; // the card has just started the next one
        if (beat++ % 20 == 0) lineFree = Line.free(this); // every 5 s: it asks the system
        boolean spare = rendered && lineFree && eng.spare();
        if (trick != null) trick.room = spare;
        if (ahead != null && (next == null || !ahead.fits(next.id, quality))) { ahead.close(); ahead = null; }
        if (!spare) { if (ahead != null) ahead.pause(); return; }
        if (next == null || nextFilm || sleepEnd || ended || !plan.direct || plan.local || quality > 1 || !PlayerLogic.aheadTime(pos, dur, outroMs)) return;
        if (ahead == null) ahead = new Ahead(next.id, quality);
        final Ahead a = ahead;
        final Playback.Opts o = new Playback.Opts();
        o.maxBitrate = quality == 0 ? Math.min(80_000_000L, prefCap) : 400_000_000L;
        o.capW = capW; o.capH = capH;
        o.exo = true;
        final boolean auto = quality == 0;
        a.go(this, jf.auth(), () -> {
            if (Downloads.localFile(this, a.id) != null) return null; // plays from the file anyway
            Playback.Info i = pb.info(a.id);
            if (i.blocked) return null;
            if (auto) o.maxBitrate = Math.min(o.maxBitrate, Line.limit(this, jf, !touch, 1500));
            a.pick = seriesDefaults(a.id, i, prefStr("pref_audio_lang"), subsMode(prefStr("pref_subs")), prefStr("pref_sub_lang"), o);
            Playback.Plan p = pb.open(a.id, 0, o);
            if (p.direct) a.plan = p;
            a.info = i;
            return null;
        });
    }

    /** Skip button while an Intro/Recap segment runs (no allocation unless it changes). */
    private void updateSkip(long pos) {
        int si = inPip || skipMode == 2 ? -1 : PlayerLogic.skippableAt(segs, pos); // 2 = "Aus": no button
        // 1 = automatic, once per segment, and only while playback is settled (a resume seek in flight reads ~0 and would skip a start intro)
        if (skipMode == 1 && si >= 0 && si < 64 && (autoSkipped & (1L << si)) == 0) {
            if (!rendered || startAfterSeek || pendingMs >= 0 || paused) return; // not yet: decide on a later tick
            autoSkipped |= 1L << si;
            skipIdx = si;
            skip();
            return;
        }
        if (si == skipIdx) return;
        skipIdx = si;
        if (si < 0) { skipBtn.setVisibility(View.GONE); return; }
        skipBtn.setText(segs.get(si).type.equals("Recap") ? "R\u00fcckblick \u00fcberspringen" : "Intro \u00fcberspringen");
        skipBtn.setTranslationY(osd.isShown() ? -Ui.dp(OSD_LIFT) : 0);
        skipBtn.setVisibility(View.VISIBLE);
    }

    private void skip() {
        int si = skipIdx;
        if (si < 0 || segs == null || si >= segs.size()) return;
        long to = segs.get(si).end;
        Log.i(TAG, "skip " + segs.get(si).type + " to " + to / 1000 + " s");
        skipIdx = -1;
        skipBtn.setVisibility(View.GONE);
        seekTo(Math.min(to, Math.max(0, durMs() - 1000)));
    }

    // ---- controls (PlayerOsd.Host)
    @Override public void playPause() {
        cutAt = 0;
        lostByFocus = false; // the user decides now, not the end of a call
        VideoEngine m = eng;
        if (m == null || !prepared) { if (everPlayed && !errored) { hold = !hold; paused = false; flash(hold ? "Bleibt in Pause" : "Spielt gleich weiter"); } return; } // while it reconnects
        if (startAfterSeek) { pausePending = !pausePending; return; } // resume seek still running: apply the wish afterwards (TV-65)
        try {
            if (paused) {
                if (audioMgr != null) try { audioMgr.requestAudioFocus(focusL, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN); } catch (Exception ignored) {}
                m.start(); paused = false; applySpeed();
            } else { m.pause(); paused = true; }
            root.removeCallbacks(pauseShow);
            if (paused) root.postDelayed(pauseShow, PAUSE_SCREEN_MS); else hidePauseScreen();
        } catch (IllegalStateException e) { return; }
        updatePip();
        if (paused) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        osd.setPlaying(!paused);
        sendProgress(paused ? "Pause" : "Unpause");
        if (!inPip) osd.show();
    }

    @Override public void seekBy(long deltaMs) {
        if (eng == null || !prepared) return;
        long base = pendingMs >= 0 ? pendingMs : posMs();
        pendingMs = PlayerLogic.clampSeek(base, deltaMs, durMs());
        if ((deltaMs == -10_000 || deltaMs == -jumpSec * 1000L) && subSel < 0 && prefFlag(PhoneSettings.ECHO, true)) { echoUntil = Math.max(echoUntil, base); fetchEcho(); }
        if (!inPip) { osd.show(); osd.update(pendingMs, durMs(), speed); } // PiP buttons: no OSD in the small window
        ui.removeCallbacks(applySeek);
        ui.postDelayed(applySeek, SEEK_DELAY_MS); // one seek after the key stops repeating: HLS seeks would pile up
    }

    private final Runnable applySeek = () -> {
        long t = pendingMs;
        pendingMs = -1;
        osd.hidePreview();
        if (t >= 0) seekTo(t);
    };

    private void seekTo(long t) {
        VideoEngine m = eng;
        if (m == null || !prepared) return;
        if (outroMs > 0 && autoCard()) nextDismissed = PlayerLogic.pastCredits(t, outroMs);
        if (plan != null && !plan.direct && t < baseMs) { reopen(t); return; } // before the point where this transcode starts
        try { m.seekTo(Math.max(0, t - baseMs)); } catch (IllegalStateException e) { return; }
        lastPosMs = t;
        lastCue = -2;
        stallPos = -1;
        sendProgress("TimeUpdate");
    }

    private void applySpeed() {
        VideoEngine m = eng;
        if (m == null || !prepared || paused) return; // a speed other than 0 would start a paused player
        // voices keep their pitch, whatever the music player is set to
        try { m.setSpeed(speed, true); } catch (Exception e) { Log.w(TAG, "speed: " + e); }
    }

    private boolean prefFlag(String k, boolean def) {
        Object v = jf.prefs.getAll().get(k);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) return Boolean.parseBoolean(((String) v).trim());
        return def;
    }

    @Override public void exit() { leaveToMusic(); }

    // ---- pause screen: after PAUSE_SCREEN_MS in pause the picture dims and shows what is playing (Netflix-like)
    private static final long PAUSE_SCREEN_MS = 8000;
    private View pauseView;
    private TextView pauseTitle, pauseSub, pauseText;
    private final Runnable pauseShow = () -> {
        if (!paused || pauseView == null || info == null || osd.panelOpen() || isInPictureInPictureMode()) return;
        osd.hide();
        pauseTitle.setText(info.title);
        pauseSub.setText(info.sub == null ? "" : info.sub);
        pauseSub.setVisibility(info.sub == null || info.sub.isEmpty() ? View.GONE : View.VISIBLE);
        pauseText.setText(info.overview);
        pauseText.setVisibility(info.overview.isEmpty() ? View.GONE : View.VISIBLE);
        pauseView.setAlpha(0f);
        pauseView.setVisibility(View.VISIBLE);
        pauseView.animate().alpha(1f).setDuration(600).start();
    };

    private void hidePauseScreen() {
        if (root != null) root.removeCallbacks(pauseShow);
        if (pauseView == null || pauseView.getVisibility() != View.VISIBLE) return;
        pauseView.animate().alpha(0f).setDuration(200).withEndAction(() -> pauseView.setVisibility(View.GONE)).start();
    }

    private View buildPauseView() {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0xE6000000, 0x99000000, 0x33000000}));
        f.setVisibility(View.GONE);
        f.setClickable(true);
        f.setOnClickListener(v -> { hidePauseScreen(); osd.show(); });
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView k = Ui.text(this, "DU SIEHST GERADE", Dim.T_META, 0xFF9A9AA2, Ui.BOLD);
        pauseTitle = Ui.text(this, "", Dim.T_HERO, 0xFFFFFFFF, Ui.BOLD);
        pauseSub = Ui.text(this, "", Dim.T_LEAD, 0xD9FFFFFF, Ui.MEDIUM);
        pauseText = Ui.text(this, "", Dim.T_LEAD, 0xBFFFFFFF, Ui.REGULAR);
        pauseText.setMaxLines(5);
        pauseText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(k);
        LinearLayout.LayoutParams g = new LinearLayout.LayoutParams(-2, -2);
        g.topMargin = Ui.dp(Dim.S2);
        col.addView(pauseTitle, g);
        col.addView(pauseSub, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams t = new LinearLayout.LayoutParams(-1, -2);
        t.topMargin = Ui.dp(Dim.S3);
        col.addView(pauseText, t);
        int side = Ui.dp(PlayerOsd.SIDE);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(Math.min(getResources().getDisplayMetrics().widthPixels * 11 / 20, Ui.dp(760)), -2,
                Gravity.START | Gravity.CENTER_VERTICAL);
        cl.setMargins(side, 0, side, 0);
        f.addView(col, cl);
        return f;
    }

    @Override public void osdVisible(boolean shown) {
        subText.animate().translationY(shown ? -Ui.dp(OSD_LIFT) : 0).setDuration(160).start();
        skipBtn.animate().translationY(shown ? -Ui.dp(OSD_LIFT) : 0).setDuration(160).start();
        nextCard.animate().translationY(shown ? -Ui.dp(OSD_LIFT) : 0).setDuration(160).start();
        if (shown) osd.update(pendingMs >= 0 ? pendingMs : posMs(), durMs(), speed);
    }

    // ---- menus
    @Override public void menu(int kind) {
        if (plan == null || info == null) return;
        if (kind == PlayerOsd.EPISODES) { if (hasEpisodes()) openEpisodes(); else if (queued(1) != null) openQueue(); return; }
        if (osd.panelOpen() && kind == lastMenu) { osd.closePanel(); return; }
        lastMenu = kind;
        List<PlayerOsd.Row> rows = new ArrayList<>();
        int sel = -1;
        String head;
        if (kind == PlayerOsd.AV) { avMenu(); return; }
        if (kind == PlayerOsd.SUBSTYLE) { subStyleMenu(); return; }
        if (kind == PlayerOsd.MORE) { moreMenu(); return; }
        if (kind == PlayerOsd.SLEEP) { sleepMenu(); return; }
        if (kind == PlayerOsd.CHAPTERS) {
            head = "Kapitel und Szenen";
            final String sk = "scenes_" + itemId, saved = jf.prefs.getString(sk, "");
            final long here = posMs();
            final String after = PlayerLogic.toggleScene(saved, here);
            final boolean gone = after.length() < saved.length();
            rows.add(PlayerOsd.Row.item(gone ? "Gemerkte Szene entfernen" : "Diese Szene merken", PlayerLogic.fmt(here), false, () -> {
                jf.prefs.edit().putString(sk, after).apply();
                flash(gone ? "Szene entfernt" : "Szene gemerkt");
            }));
            for (long ms : PlayerLogic.scenes(saved)) rows.add(PlayerOsd.Row.item("Gemerkte Szene", PlayerLogic.fmt(ms), false, () -> { osd.show(); seekTo(ms); }));
            int marks = rows.size();
            long[] t = new long[info.chapters.size()];
            for (int i = 0; i < t.length; i++) t[i] = info.chapters.get(i).ticks;
            int cur = PlayerLogic.chapterAt(t, posMs() * PlayerLogic.TICKS_PER_MS);
            for (int i = 0; i < t.length; i++) {
                Playback.Chapter c = info.chapters.get(i);
                PlayerOsd.Row r = PlayerOsd.Row.item(c.name, PlayerLogic.fmt(c.ticks / PlayerLogic.TICKS_PER_MS), i == cur, () -> { osd.show(); seekTo(c.ticks / PlayerLogic.TICKS_PER_MS); });
                String img = pb.chapterImage(itemId, c);
                r.thumb = img == null ? "" : img;
                if (img == null && info.trick != null) { // no chapter picture on the server: the one from scrubbing, 10 s in (0:00 is mostly black)
                    ensureTrick();
                    r.still = s -> { if (trick != null) trick.still(c.ticks / PlayerLogic.TICKS_PER_MS + 10_000, s); };
                }
                rows.add(r);
            }
            sel = cur < 0 ? 0 : marks + cur;
        } else if (kind == PlayerOsd.VOLUME) {
            volumeMenu();
            return;
        } else if (kind == PlayerOsd.SPEED) {
            head = "Wiedergabegeschwindigkeit";
            for (float f : SPEEDS) {
                String label = f == 1f ? "1× (Normal)" : (f == (int) f ? String.valueOf((int) f) : String.valueOf(f)) + "×";
                if (f == speed) sel = rows.size();
                rows.add(PlayerOsd.Row.item(label, null, f == speed, () -> { speed = f; applySpeed(); }));
            }
        } else {
            head = "Qualität";
            if (plan.local) rows.add(PlayerOsd.Row.item("Heruntergeladene Datei", null, true, null));
            rows.add(PlayerOsd.Row.item("Automatisch", null, quality == 0 && !plan.local, () -> selectQuality(0)));
            rows.add(PlayerOsd.Row.item((plan.sourceHeight > 0 ? plan.sourceHeight + "p · " : "") + "Original", null, quality == 1, () -> selectQuality(1)));
            int[] hs = PlayerLogic.qualityHeights(plan.sourceHeight > 0 ? plan.sourceHeight : 1080, quality);
            sel = quality > 1 ? 0 : quality;
            for (int h : hs) {
                if (h == quality) sel = rows.size() - (plan.local ? 1 : 0);
                rows.add(PlayerOsd.Row.item(h + "p", null, quality == h, () -> selectQuality(h)));
            }
            if (plan.local) sel++;
        }
        osd.openPanel(kind, head, rows, sel);
    }

    /** A row that opens another panel: it must not close the panel after its action (that would close the new one). */
    private static PlayerOsd.Row sub(String label, String small, Runnable open) {
        PlayerOsd.Row r = PlayerOsd.Row.item(label, small, false, open);
        r.keepOpen = true;
        return r;
    }

    /** "Audio & Untertitel": two columns like Netflix. Audio tracks + Nachtmodus | Aus, subtitle tracks, Darstellung, Suche, Timing. */
    private void avMenu() {
        List<PlayerOsd.Row> a = new ArrayList<>(), sb = new ArrayList<>();
        int selA = -1, selS = -1;
        int cur = audioSel >= 0 ? audioSel : plan.defaultAudio;
        for (Playback.Stream s : plan.audio) {
            if (s.index == cur) selA = a.size();
            String small = PlayerLogic.channels(s.channels);
            String codec = s.codec == null ? "" : s.codec.toUpperCase(Locale.ROOT);
            if (!codec.isEmpty()) small = small.isEmpty() ? codec : small + " · " + codec;
            String label = PlayerLogic.langName(s.lang);
            if (s.title != null && !s.title.isEmpty() && !s.title.equalsIgnoreCase(label) && s.title.length() < 48) label += " · " + s.title;
            a.add(PlayerOsd.Row.item(label, small, s.index == cur, () -> selectAudio(s)));
        }
        if (a.isEmpty()) a.add(PlayerOsd.Row.item("Originalton", null, true, null));
        a.add(PlayerOsd.Row.sep());
        a.add(PlayerOsd.Row.item("Nachtmodus", night ? "An" : "Aus", night, this::toggleNight));
        sb.add(PlayerOsd.Row.item("Aus", null, subSel < 0, () -> selectSubtitle(null)));
        if (subSel < 0) selS = 0;
        for (Playback.Stream s : plan.subs) {
            String fmt = PlayerLogic.subFormat(s.codec);
            String label = PlayerLogic.langName(s.lang) + (s.forced ? " · erzwungen" : "");
            if (subSel == s.index) selS = sb.size();
            sb.add(PlayerOsd.Row.item(label, s.path != null ? "offline" : fmt, subSel == s.index && !xlate, () -> selectSubtitle(s)));
            if (xlate && subSel == s.index) selS = -1;
        }
        final Playback.Stream from = xlateSource();
        if (from != null) {
            boolean on = xlate && subSel == from.index;
            if (on) selS = sb.size();
            String small = Lyrics.geminiKey(jf.prefs).isEmpty() ? "Gemini-Schlüssel nötig" : "aus " + PlayerLogic.langName(from.lang);
            sb.add(PlayerOsd.Row.item("Deutsch (übersetzt)", small, on, () -> selectTranslated(from)));
        }
        sb.add(PlayerOsd.Row.sep());
        sb.add(sub("Darstellung", PlayerLogic.SUB_SIZE_NAME[subSize] + (subColor == 1 ? " · Gelb" : ""), () -> menu(PlayerOsd.SUBSTYLE)));
        if (!plan.local) sb.add(sub("Untertitel suchen \u2026", null, this::searchSubs));
        PlayerOsd.Row t = PlayerOsd.Row.item("Timing", String.format(Locale.ROOT, "%.1fs", subOffset / 1000f), false, null);
        t.timing = dir -> { long n = subOffset + dir * 100L; if (Math.abs(n) > 10_000) return null; subOffset = n; jf.prefs.edit().putLong(offsetKey(), n).apply(); lastCue = -2; return String.format(Locale.ROOT, "%.1fs", subOffset / 1000f); };
        sb.add(t);
        List<List<PlayerOsd.Row>> cols = new ArrayList<>();
        cols.add(a);
        cols.add(sb);
        osd.openColumns(PlayerOsd.AV, new String[] {"Audio", "Untertitel"}, cols, new int[] {selA, selS}, touch ? 0 : 1);
    }

    /** Subtitle look: size, colour, box, height; left/right (or - / +) change it live, saved at once. */
    private void subStyleMenu() {
        List<PlayerOsd.Row> rows = new ArrayList<>();
        PlayerOsd.Row size = PlayerOsd.Row.item("Größe", PlayerLogic.SUB_SIZE_NAME[subSize], false, null);
        size.timing = dir -> { subSize = PlayerLogic.clampSubSize(subSize + dir); saveSub(); return PlayerLogic.SUB_SIZE_NAME[subSize]; };
        rows.add(size);
        PlayerOsd.Row col = PlayerOsd.Row.item("Farbe", subColor == 1 ? "Gelb" : "Weiß", false, null);
        col.timing = dir -> { subColor = subColor == 1 ? 0 : 1; saveSub(); return subColor == 1 ? "Gelb" : "Weiß"; };
        rows.add(col);
        PlayerOsd.Row box = PlayerOsd.Row.item("Hintergrund", subBg ? "An" : "Aus", false, null);
        box.timing = dir -> { subBg = !subBg; saveSub(); return subBg ? "An" : "Aus"; };
        rows.add(box);
        PlayerOsd.Row pos = PlayerOsd.Row.item("Position", PlayerLogic.subPosName(subPos), false, null);
        pos.timing = dir -> { subPos = PlayerLogic.clampSubPos(subPos + dir); saveSub(); return PlayerLogic.subPosName(subPos); };
        rows.add(pos);
        osd.openPanel(PlayerOsd.SUBSTYLE, "Untertitel-Darstellung", rows, 0);
        previewSub();
    }

    /** While the style panel is open and no cue runs: a sample line, so the change is visible. */
    private void previewSub() {
        if (lastCue >= 0) return;
        subText.setText("Untertitel \u00b7 Beispiel");
        subText.setVisibility(View.VISIBLE);
        lastCue = -3; // the next tick replaces or hides it
        ui.removeCallbacks(sampleOff);
        ui.postDelayed(sampleOff, 2500);
    }

    private final Runnable sampleOff = () -> { if (lastCue == -3) { lastCue = -2; } };

    private void saveSub() {
        jf.prefs.edit().putInt("pref_sub_size", subSize).putInt("pref_sub_pos", subPos).putInt("pref_sub_color", subColor).putBoolean("pref_sub_bg", subBg).apply();
        applySubStyle();
        previewSub();
    }

    /** Size, colour, box and height of the subtitle view from the prefs (PiP: small, no box). */
    private void applySubStyle() {
        if (subText == null) return;
        subText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(inPip ? 11 : PlayerLogic.subSizeDp(subSize)));
        subText.setTextColor(PlayerLogic.subColor(subColor));
        if (subBg && !inPip) {
            subText.setBackground(Ui.box(0xB8000000, Dim.R_TAG, 0, 0));
            subText.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S0), Ui.dp(Dim.S1H), Ui.dp(Dim.S0));
            subText.setShadowLayer(0, 0, 0, 0);
        } else {
            subText.setBackground(null);
            subText.setPadding(0, 0, 0, 0);
            subText.setShadowLayer(Ui.dp(3), 0, Ui.dp(1.5f), 0xFF000000);
        }
        if (lsSub != null) {
            lsSub.bottomMargin = Ui.dp(inPip ? 8 : PlayerLogic.subBottomDp(subPos)) + (inPip ? 0 : insB);
            subText.setLayoutParams(lsSub);
        }
    }

    /** "Mehr": chapters, quality, sleep timer, stream info, picture size, volume. */
    private void moreMenu() {
        List<PlayerOsd.Row> rows = new ArrayList<>();
        rows.add(sub("Kapitel und Szenen", info.chapters.isEmpty() ? null : String.valueOf(info.chapters.size()), () -> menu(PlayerOsd.CHAPTERS)));
        String q = plan.local ? "Offline" : quality == 0 ? "Automatisch" : quality == 1 ? "Original" : quality + "p";
        rows.add(sub("Qualität", q, () -> menu(PlayerOsd.QUALITY)));
        rows.add(sub("Einschlaftimer", sleepLabel(), () -> menu(PlayerOsd.SLEEP)));
        if (HomeNet.on) rows.add(PlayerOsd.Row.item("Zuhause", null, false, () -> { osd.closePanel(); HomePage.film(this, jf, touch); }));
        rows.add(PlayerOsd.Row.item("Stream-Info", infoOn ? "An" : "Aus", infoOn, this::toggleInfo));
        rows.add(PlayerOsd.Row.item("Bildformat", fill ? "Füllen" : "Einpassen", false, this::toggleFill));
        rows.add(sub("Lautstärke", null, () -> menu(PlayerOsd.VOLUME)));
        if (itemId != null) rows.add(PlayerOsd.Row.item("Fragen", Lyrics.geminiKey(jf.prefs).isEmpty() ? "Gemini-Schlüssel nötig" : null, false, this::openAsk));
        if (touch && itemId != null) rows.add(sub("Auf Fernseher weiter", null, () -> Handoff.videoToTv(this, jf, itemId, posMs(), () -> { if (!paused) playPause(); })));
        if (!touch && itemId != null) rows.add(sub("Auf Handy weiter", null, () -> Handoff.videoToTv(this, jf, itemId, posMs(), () -> { if (!paused) playPause(); }))); // same generic hand-off: it lists the other devices
        osd.openPanel(PlayerOsd.MORE, "Mehr", rows, 0);
    }

    private int lastMenu = -1, infoTick;

    // ---- night mode: compresses loud passages, lifts quiet ones (on the player's own audio session, never the system volume)
    private void toggleNight() {
        night = !night;
        jf.prefs.edit().putBoolean("pref_night", night).apply();
        attachNight(eng);
        if (night && nightFx == null && eng != null) flash("Nachtmodus wird auf diesem Gerät nicht unterstützt");
    }

    private void attachNight(VideoEngine m) {
        releaseNight();
        if (!night || m == null) return;
        int sid;
        try { sid = m.audioSession(); } catch (Throwable t) { return; }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                android.media.audiofx.DynamicsProcessing.Config cfg = new android.media.audiofx.DynamicsProcessing.Config.Builder(
                        android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, false, 0, true, 1, false, 0, true).build();
                android.media.audiofx.DynamicsProcessing dp = new android.media.audiofx.DynamicsProcessing(0, sid, cfg);
                // one full-range band: above -28 dB compressed 3.5:1, then 7 dB make-up gain (quiet dialogue gets louder), limiter at -2 dB
                dp.setMbcBandAllChannelsTo(0, new android.media.audiofx.DynamicsProcessing.MbcBand(true, 20_000f, 5f, 150f, 3.5f, -28f, 6f, -90f, 1f, 0f, 7f));
                dp.setLimiterAllChannelsTo(new android.media.audiofx.DynamicsProcessing.Limiter(true, true, 0, 1f, 80f, 10f, -2f, 0f));
                dp.setEnabled(true);
                nightFx = dp;
                Log.i(TAG, "night mode: dynamics processing");
                return;
            } catch (Throwable t) { Log.w(TAG, "night mode (dynamics): " + t); }
        }
        try {
            android.media.audiofx.LoudnessEnhancer le = new android.media.audiofx.LoudnessEnhancer(sid);
            le.setTargetGain(600); // +6 dB with its own limiter: quiet passages up, peaks held
            le.setEnabled(true);
            nightFx = le;
            Log.i(TAG, "night mode: loudness enhancer");
        } catch (Throwable t) { Log.w(TAG, "night mode not available: " + t); }
    }

    private void releaseNight() {
        android.media.audiofx.AudioEffect fx = nightFx;
        nightFx = null;
        if (fx != null) try { fx.release(); } catch (Throwable ignored) {}
    }

    // ---- stream info (experts): small overlay top right, once a second
    private void toggleInfo() {
        infoOn = !infoOn;
        infoView.setVisibility(infoOn && !inPip ? View.VISIBLE : View.GONE);
        if (infoOn) updateInfo();
    }

    private void updateInfo() {
        Playback.Plan p = plan;
        if (p == null) { infoView.setText("Lade …"); return; }
        StringBuilder b = new StringBuilder();
        b.append("Wiedergabe  ").append(p.local ? "Offline (Datei)" : p.direct ? "Direkt" : "Transcode");
        if (!p.direct && p.reasons != null && !p.reasons.isEmpty()) b.append("\n  Grund  ").append(p.reasons.replace("%2C", ",").replace(",", ", "));
        Playback.Stream v = p.video;
        if (v != null) {
            b.append("\nVideo  ").append(v.codec).append(v.profile != null && !v.profile.isEmpty() ? " " + v.profile : "");
            if (v.width > 0) b.append("  ").append(v.width).append('\u00d7').append(v.height);
            if (v.range != null && !v.range.isEmpty() && !v.range.equalsIgnoreCase("SDR")) b.append("  ").append(v.range);
            if (v.fps > 0) b.append(String.format(Locale.ROOT, "  %.3f fps", v.fps));
        }
        if (!p.direct && !p.tcVideo.isEmpty()) b.append("\n  \u2192 ").append(p.tcVideo).append(p.tcBitrate > 0 ? "  " + PlayerLogic.bitrate(p.tcBitrate) : "");
        if (videoW > 0) b.append("\nBild  ").append(videoW).append('\u00d7').append(videoH).append(fill ? "  (füllen)" : "");
        long br = p.bitrate > 0 ? p.bitrate : v != null ? v.bitrate : 0;
        if (br > 0) b.append("\nBitrate  ").append(PlayerLogic.bitrate(br));
        int a = audioSel >= 0 ? audioSel : p.defaultAudio;
        for (Playback.Stream s : p.audio) if (s.index == a || a < 0 && s == p.audio.get(0)) {
            b.append("\nAudio  ").append(s.codec).append(' ').append(PlayerLogic.channels(s.channels)).append("  ").append(PlayerLogic.langName(s.lang));
            break;
        }
        if (!p.direct && !p.tcAudio.isEmpty()) b.append("\n  \u2192 ").append(p.tcAudio);
        if (!p.container.isEmpty()) b.append("\nContainer  ").append(p.container);
        if (night) b.append("\nNachtmodus  ").append(nightFx == null ? "nicht verfügbar" : nightFx instanceof android.media.audiofx.LoudnessEnhancer ? "Anhebung" : "Kompressor");
        if (p.direct && !p.local && bufferedF > 0) b.append(String.format(Locale.ROOT, "\nPuffer  %d %%  (%s)", Math.round(bufferedF * 100), PlayerLogic.fmt(Math.max(0, (long) (bufferedF * durMs()) - posMs()))));
        VideoEngine m = eng;
        if (m != null && prepared) try { String st = m.stats(); if (!st.isEmpty()) b.append('\n').append(st); } catch (Throwable ignored) {}
        if (speed != 1f) b.append("\nTempo  ").append(speed).append('\u00d7');
        infoView.setText(b);
    }

    // ---- sleep timer: fade the player's own volume out, pause, dim; any key / tap wakes
    private String sleepLabel() {
        if (sleepEnd) return info != null && info.episode ? "Ende der Folge" : "Ende des Films";
        if (sleepAt <= 0) return "Aus";
        return "noch " + Math.max(1, (sleepAt - SystemClock.elapsedRealtime() + 59_999) / 60_000) + " Min.";
    }

    private void sleepMenu() {
        List<PlayerOsd.Row> rows = new ArrayList<>();
        boolean off = sleepAt <= 0 && !sleepEnd;
        rows.add(PlayerOsd.Row.item("Aus", null, off, () -> setSleep(0, false)));
        for (int min : new int[] {15, 30, 60, 90})
            rows.add(PlayerOsd.Row.item(min + " Minuten", null, false, () -> setSleep(min * 60_000L, false)));
        rows.add(PlayerOsd.Row.item(info.episode ? "Ende der Folge" : "Ende des Films", null, sleepEnd, () -> setSleep(0, true)));
        if (!off) rows.add(PlayerOsd.Row.item("L\u00e4uft: " + sleepLabel(), null, false, null));
        osd.openPanel(PlayerOsd.SLEEP, "Einschlaftimer", rows, off ? 0 : sleepEnd ? 5 : -1);
    }

    private void setSleep(long ms, boolean end) {
        sleepAt = ms > 0 ? SystemClock.elapsedRealtime() + ms : 0;
        sleepEnd = end;
        Log.i(TAG, "sleep timer " + (end ? "end of item" : ms > 0 ? ms / 60_000 + " min" : "off"));
        VideoEngine m = eng;
        if (m != null && sleepAt == 0 && !end) try { m.setVolume(1f); } catch (Exception ignored) {}
    }

    private void updateSleep(long pos, long dur) {
        if (sleepAt <= 0 && !sleepEnd || paused || !rendered) return;
        long left = sleepEnd ? (outroMs > 0 ? outroMs : dur > 0 ? dur - 1500 : Long.MAX_VALUE) - pos : sleepAt - SystemClock.elapsedRealtime();
        VideoEngine m = eng;
        float v = PlayerLogic.sleepVolume(left);
        if (m != null) try { m.setVolume(v); } catch (Exception ignored) {}
        if (left <= 0) sleepNow();
    }

    private void sleepNow() {
        sleepAt = 0;
        sleepEnd = false;
        Log.i(TAG, "sleep timer: pause");
        HomeNet.night(jf); // before the pause
        if (!paused) playPause();
        VideoEngine m = eng;
        if (m != null) try { m.setVolume(1f); } catch (Exception ignored) {} // paused: the next play is at full volume again
        osd.hide();
        nextCard.setVisibility(View.GONE);
        sleeping = true;
        dim.setVisibility(View.VISIBLE);
        dim.animate().cancel();
        dim.animate().alpha(.92f).setDuration(2500).start();
        if (touch) { WindowManager.LayoutParams wa = getWindow().getAttributes(); preDim = wa.screenBrightness; wa.screenBrightness = .01f; getWindow().setAttributes(wa); }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // the screen may go off by itself now
    }

    private void wake() {
        if (!sleeping) return;
        sleeping = false;
        dim.animate().cancel();
        dim.animate().alpha(0f).setDuration(200).withEndAction(() -> dim.setVisibility(View.GONE)).start();
        if (touch) { WindowManager.LayoutParams wa = getWindow().getAttributes(); wa.screenBrightness = preDim; getWindow().setAttributes(wa); }
        osd.show();
    }

    // ---- episode sheet
    private void openEpisodes() {
        if (!hasEpisodes() || pb == null || inPip) return;
        if (osd.panelOpen()) osd.closePanel();
        if (episodes == null) {
            episodes = new EpisodePanel(this, new EpisodePanel.Host() {
                @Override public void playEpisode(Jf.Item it) { switchTo(it); }
                @Override public void episodesClosed() { if (!left && !errored) osd.show(); }
                @Override public void bg(Runnable r) { try { epx.execute(r); } catch (RejectedExecutionException ignored) {} }
                @Override public void post(Runnable r) { ui.post(r); }
            }, pb, info.seriesId, info.seasonId, itemId);
            root.addView(episodes.view, root.indexOfChild(osd.view) + 1, new FrameLayout.LayoutParams(-1, -1));
            if (touch) episodes.view.setPadding(insL, insT, insR, insB);
        }
        osd.hide();
        nextCard.setVisibility(View.GONE);
        episodes.show();
    }

    // ---- resume prompt (only when started with play(..., ask = true) and a saved position)
    private void askResume(long ticks) {
        askTicks = ticks;
        veil.setVisibility(View.VISIBLE);
        veil.setAlpha(1f);
        status.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = askBox(LinearLayout.VERTICAL, 280, "Fortsetzen bei " + PlayerLogic.fmt(ticks / PlayerLogic.TICKS_PER_MS), "Von vorn");
        root.addView(askView, lp);
    }

    /** Two buttons in the middle, the first one selected (resume prompt, error screen); answerAsk takes the answer. */
    private FrameLayout.LayoutParams askBox(int way, int width, String first, String second) {
        askView = new LinearLayout(this);
        askView.setOrientation(way);
        askView.setGravity(Gravity.CENTER_HORIZONTAL);
        askBtn = new TextView[] {
                Ui.text(this, first, Dim.T_BODY + 1, 0xFF000000, Ui.BOLD),
                Ui.text(this, second, Dim.T_BODY + 1, 0xFFFFFFFF, Ui.BOLD)};
        for (int i = 0; i < 2; i++) {
            TextView t = askBtn[i];
            t.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(width), Ui.dp(Dim.CTA));
            if (i > 0) { if (way == LinearLayout.VERTICAL) lp.topMargin = Ui.dp(Dim.S1H); else lp.leftMargin = Ui.dp(Dim.S1H); }
            final int k = i;
            if (touch) t.setOnClickListener(v -> answerAsk(k));
            askView.addView(t, lp);
        }
        askSel = 0;
        paintAsk();
        return new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
    }

    private void paintAsk() {
        for (int i = 0; i < 2; i++) {
            boolean f = i == askSel;
            askBtn[i].setBackground(f ? Ui.box(0xFFFFFFFF, Dim.CTA / 2f, 0, 0) : Glass.pill(Dim.CTA));
            askBtn[i].setTextColor(f ? 0xFF000000 : 0xFFFFFFFF);
        }
    }

    private void answerAsk(int k) {
        if (askView == null || left) return;
        if (errored) { if (k == 0) again(); else leave(); return; }
        root.removeView(askView);
        askView = null;
        Log.i(TAG, "resume prompt: " + (k == 0 ? "resume" : "from the start"));
        load(k == 0 ? askTicks : 0);
    }

    private void askKey(int k) {
        if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || errored && (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)) { askSel = 1 - askSel; paintAsk(); }
        else if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) answerAsk(askSel);
        else if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) leave();
    }
    private boolean fill;
    private java.util.Set<Integer> knownSubs;

    @Override public void toggleFill() {
        fill = !fill;
        osd.setFill(fill);
        fit();
    }

    private void volumeMenu() {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am.isVolumeFixed()) { flash("Lautst\u00e4rke wird am Fernseher geregelt"); return; } // HDMI volume is fixed: the slider would do nothing (TV-63)
        final int max = Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
        PlayerOsd.Row r = PlayerOsd.Row.item("Lautst\u00e4rke", am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) * 100 / max + " %", false, null);
        r.slider = true;
        r.timing = dir -> {
            int v = Math.max(0, Math.min(max, am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) + dir));
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0);
            return v * 100 / max + " %";
        };
        List<PlayerOsd.Row> rows = new ArrayList<>();
        rows.add(r);
        osd.openPanel(PlayerOsd.VOLUME, "Lautst\u00e4rke", rows, 0);
    }

    /** "Untertitel suchen": the server's providers, German first, then English; OK on a result downloads it and plays it. */
    private void searchSubs() {
        final String id = itemId;
        List<PlayerOsd.Row> wait = new ArrayList<>();
        wait.add(PlayerOsd.Row.item("Suche \u2026", null, false, null));
        osd.openPanel(PlayerOsd.SUBTITLES, "Untertitel suchen", wait, 0);
        bg(() -> {
            List<PlayerOsd.Row> rows = new ArrayList<>();
            try {
                List<Playback.Remote> all = new ArrayList<>(pb.searchSubtitles(id, "ger"));
                all.addAll(pb.searchSubtitles(id, "eng"));
                for (Playback.Remote r : all) {
                    String small = (r.lang.equals("ger") ? "DE" : "EN") + (r.format.isEmpty() ? "" : " \u00b7 " + r.format);
                    rows.add(PlayerOsd.Row.item(r.name.isEmpty() ? r.provider : r.name, small, false, () -> downloadSub(id, r)));
                }
                if (rows.isEmpty()) rows.add(PlayerOsd.Row.item("Keine Untertitel gefunden", null, false, null));
            } catch (Exception e) {
                Log.w(TAG, "subtitle search: " + e.getMessage());
                rows.add(PlayerOsd.Row.item("Kein Untertitel-Anbieter auf dem Server eingerichtet", null, false, null));
            }
            ui.post(() -> { if (!left && osd.panelOpen()) osd.openPanel(PlayerOsd.SUBTITLES, "Untertitel suchen", rows, -1); });
        });
    }

    private void downloadSub(String id, Playback.Remote r) {
        if (plan == null) return;
        knownSubs = new java.util.HashSet<>();
        for (Playback.Stream s : plan.subs) knownSubs.add(s.index);
        bg(() -> {
            try {
                pb.downloadSubtitle(id, r.id);
                ui.post(() -> { if (!left && id.equals(itemId)) { opts.subtitleIndex = -1; reopen(posMs()); } }); // new PlaybackInfo lists the new track; begin() picks it
            } catch (Exception e) {
                Log.w(TAG, "subtitle download: " + e.getMessage());
                ui.post(() -> { knownSubs = null; flash("Untertitel konnten nicht geladen werden"); });
            }
        });
    }

    /** 0 = automatic, 1 = original, else the height itself (it means the same for the next title, whatever its source is). */
    private void selectQuality(int q) {
        if (q == quality) return;
        quality = q;
        if (q < 2 && plan != null) { // a track picked while the server converted would keep it converting: the player takes it over if it can decode it
            String codec = null;
            for (Playback.Stream s : plan.audio) if (s.index == audioSel) codec = s.codec;
            if (pb.decodesAudio(codec)) opts.audioIndex = -1;
        }
        Log.i(TAG, "quality option " + q);
        reopen(posMs());
    }

    private void selectAudio(Playback.Stream s) {
        if (plan == null) return;
        int cur = audioSel >= 0 ? audioSel : plan.defaultAudio;
        if (s.index == cur) return;
        audioSel = s.index;
        // Direct play (and a local file) with a track the device decodes: a fresh player on the same file at the same position,
        // the track is selected before it starts (prepared()). Otherwise (HLS, or a codec the device cannot decode): a new
        // PlaybackInfo with AudioStreamIndex, the server converts that track. Either way the loading veil covers the switch.
        boolean inPlayer = PlayerLogic.audioInPlayer(plan.direct, plan.local, pb.decodesAudio(s.codec), eng != null && eng.isExo(), DeviceProfile.amazon());
        rememberTrack("audio", s);
        Log.i(TAG, "audio switch to " + s.index + " (" + s.codec + "): " + (inPlayer ? "restart, track picked in the player" : "new PlaybackInfo with the track"));
        opts.audioIndex = inPlayer ? -1 : s.index;
        reopen(posMs());
    }

    /** Hand-picked track (null = off): this title comes back with exactly it, the next episodes of the series with the same language. */
    private void rememberTrack(String kind, Playback.Stream s) {
        String all = PlayerLogic.keepSeries(s != null, s == null ? null : s.lang, kind.equals("sub") && s != null && s.forced), key = "series_" + kind + "_" + trackKey(itemId, info);
        android.content.SharedPreferences.Editor e = jf.prefs.edit();
        if (plan == null || !plan.local || kind.equals("sub")) e.putString("track_" + kind + "_" + itemId, PlayerLogic.keepOwn(s == null ? -1 : s.index, s == null ? null : s.lang)); // the audio numbers of a file are not the server's
        if (all.isEmpty()) e.remove(key); else e.putString(key, all);
        e.apply();
    }

    private void selectSubtitle(Playback.Stream s) {
        rememberTrack("sub", s);
        switchSubtitle(s, false);
    }

    /** The one place that changes the running subtitles; PlayerLogic.subStep decides. */
    private void switchSubtitle(Playback.Stream s, boolean translated) {
        stopTranslating();
        cues = null;
        lastCue = -2;
        subText.setVisibility(View.GONE);
        PlayerLogic.SubStep st = PlayerLogic.subStep(s == null ? -1 : s.index, s == null || s.text, opts.subtitleIndex);
        subSel = st.sel;
        xlate = translated;
        opts.subtitleIndex = st.burn;
        if (st.reopen) { reopen(posMs()); return; } // texts load after the restart (prepared())
        if (st.fetch && plan != null) { if (xlate) translate(); else fetchSubtitle(subSel); }
        sendProgress("SubtitleTrackChange"); // a remote shows the choice at once
    }

    /** The texts did not come: the menu must not claim a track that nobody sees. */
    private void subtitleFailed() {
        stopTranslating();
        subSel = -1;
        flash("Untertitel konnten nicht geladen werden");
    }

    // ---- "Deutsch (übersetzt)": subSel stays the source track (server reports), xlate marks the translation
    private Playback.Stream xlateSource() {
        List<String> langs = new ArrayList<>();
        List<Boolean> forced = new ArrayList<>(), text = new ArrayList<>();
        for (Playback.Stream s : plan.subs) { langs.add(s.lang); forced.add(s.forced); text.add(s.text); }
        int k = AiLogic.sourceSub(langs, forced, text);
        return k < 0 ? null : plan.subs.get(k);
    }

    private void selectTranslated(Playback.Stream s) {
        if (Lyrics.geminiKey(jf.prefs).isEmpty()) { flash("Gemini-Schlüssel in den Einstellungen eintragen"); return; }
        if (xlate && subSel == s.index && translator != null && translator.isAlive()) return; // after an abort, choosing it again retries
        switchSubtitle(s, true); // not remembered for the series: the next episode must not start in the source language
    }

    private void translate() {
        if (translator != null) translator.interrupt();
        final Playback.Plan pl = plan;
        final String id = itemId;
        final int index = subSel;
        String path = null;
        for (Playback.Stream st : pl.subs) if (st.index == index) path = st.path;
        final String file = path;
        translator = new SubTranslate(() -> loadCues(id, pl, index, file), Lyrics.geminiKey(jf.prefs), id + "|" + pl.mediaSourceId + "|" + index,
                getCacheDir(), () -> lastPosMs - subOffset, new SubTranslate.Listener() {
            private void onUi(Thread job, Runnable r) { ui.post(() -> { if (!left && job == translator) r.run(); }); }
            @Override public void cues(List<PlayerLogic.Cue> c) { onUi(Thread.currentThread(), () -> { cues = c; lastCue = -2; }); }
            @Override public void note(String text, boolean working) { onUi(Thread.currentThread(), () -> { if (!working && cues == null) { subtitleFailed(); return; } flash(text); if (working) KiLight.beside(status, 28, LoopLogic.THINK, true); }); }
        });
        translator.start();
    }

    private void stopTranslating() {
        xlate = false;
        if (translator != null) translator.interrupt();
        translator = null;
    }

    // ---- "Fragen": pauses, asks Gemini with the subtitles up to here, resumes when closed
    private void openAsk() {
        if (Lyrics.geminiKey(jf.prefs).isEmpty()) { flash("Gemini-Schlüssel in den Einstellungen eintragen"); return; }
        if (plan == null || askDialog != null) return;
        final Playback.Plan pl = plan;
        final String id = itemId;
        final long pos = posMs(), subPosMs = pos - subOffset;
        final boolean wasPlaying = !paused;
        if (wasPlaying) playPause();
        Playback.Stream pick = null; // text track, German first, never a forced-only one
        for (Playback.Stream s : pl.subs) if (s.text && !s.forced && (pick == null || AiLogic.german(s.lang) && !AiLogic.german(pick.lang))) pick = s;
        final Playback.Stream track = pick;
        askDialog = new AskDialog(this, touch, !queue.isEmpty(), question -> {
            List<String> lines = new ArrayList<>();
            if (track != null) try { lines = AiLogic.upTo(loadCues(id, pl, track.index, track.path), subPosMs, 20_000); } catch (Exception e) { Log.w(TAG, "ask: subtitles not loaded"); }
            return Ai.question(jf, id, pos, lines, question);
        });
        askDialog.setOnDismissListener(d -> {
            askDialog = null;
            if (wasPlaying && paused && !left) playPause();
        });
        askDialog.show();
    }

    private void fetchSubtitle(int index) {
        final Playback.Plan pl = plan;
        final String id = itemId;
        String path = null;
        for (Playback.Stream st : pl.subs) if (st.index == index) path = st.path;
        final String file = path;
        Jf.beside(() -> { // not on `side`: a track that is still being extracted must not hold up the next choice
            try {
                List<PlayerLogic.Cue> c = loadCues(id, pl, index, file);
                ui.post(() -> { if (!left && subSel == index && !xlate && id.equals(itemId)) { cues = c; lastCue = -2; } });
            } catch (Exception e) {
                Log.w(TAG, "subtitle: " + e.getMessage());
                ui.post(() -> { if (!left && subSel == index && !xlate && id.equals(itemId) && cues == null) subtitleFailed(); });
            }
            return null;
        });
    }

    private List<PlayerLogic.Cue> loadCues(String id, Playback.Plan pl, int index, String file) throws Exception {
        return file != null
                ? PlayerLogic.parseSrt(new String(java.nio.file.Files.readAllBytes(new java.io.File(file).toPath()), java.nio.charset.StandardCharsets.UTF_8))
                : pb.subtitle(id, pl, index);
    }

    private void fetchEcho() {
        final Playback.Plan pl = plan;
        if (pl == null) return;
        String spoken = pl.audio.isEmpty() ? null : pl.audio.get(0).lang;
        for (Playback.Stream s : pl.audio) if (audioSel >= 0 ? s.index == audioSel : s.isDefault) { spoken = s.lang; break; }
        List<String> langs = new ArrayList<>(), titles = new ArrayList<>();
        List<Boolean> forced = new ArrayList<>(), text = new ArrayList<>();
        for (Playback.Stream s : pl.subs) { langs.add(s.lang); titles.add(s.title); forced.add(s.forced); text.add(s.text); }
        int k = PlayerLogic.echoSubtitle(langs, forced, text, titles, spoken);
        if (k < 0) return;
        final Playback.Stream s = pl.subs.get(k);
        final String id = itemId, key = id + ":" + s.index;
        if (key.equals(echoFor)) return;
        echoFor = key;
        echo = null;
        bg(() -> {
            try {
                List<PlayerLogic.Cue> c = loadCues(id, pl, s.index, s.path);
                ui.post(() -> { if (!left && key.equals(echoFor)) { echo = c; lastCue = -2; } });
            } catch (Exception e) {
                Log.w(TAG, "echo: " + e.getMessage());
                ui.post(() -> { if (key.equals(echoFor)) echoFor = ""; }); // the next jump back asks again
            }
        });
    }

    /** "Zuletzt passiert": what happened in the episode before, for whoever comes back after weeks. Takes no focus and leaves by itself. */
    private void showRecap(org.json.JSONObject o) {
        if (inPip || recap != null) return;
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(16));
        v.setBackground(Glass.menu(16));
        v.addView(Ui.text(this, "Zuletzt passiert", Dim.T_CAPTION, Ui.TEXT2, Ui.MEDIUM));
        TextView name = Ui.text(this, "S" + o.optInt("ParentIndexNumber") + " F" + o.optInt("IndexNumber") + " · " + o.optString("Name"), Dim.T_BODY, Ui.TEXT, Ui.BOLD);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.addView(name);
        TextView t = Ui.text(this, o.optString("Overview"), Dim.T_META, Ui.TEXT, Ui.REGULAR);
        t.setMaxLines(6);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(6);
        v.addView(t, tl);
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(Ui.dp(360), -2, Gravity.TOP | Gravity.END);
        l.topMargin = l.rightMargin = Ui.dp(touch ? 64 : Dim.EDGE);
        root.addView(v, root.indexOfChild(osd.view), l);
        recap = v;
        v.setAlpha(0);
        v.animate().alpha(1).setDuration(250).start();
        ui.postDelayed(() -> { if (recap == v) hideRecap(); }, 15_000);
    }

    private View recap;
    private void hideRecap() { if (recap != null) { root.removeView(recap); recap = null; } }

    /** A short message in the middle (3 s), over the picture. */
    private void status(String t) {
        status.setCompoundDrawables(null, null, null, null); // the light belongs to its own message
        status.setText(t);
    }

    private void flash(String t) {
        status(t);
        status.setVisibility(View.VISIBLE);
        final int fg = ++flashGen; // an older message's timer must not hide a newer one (TV-64)
        ui.postDelayed(() -> { if (fg == flashGen && rendered && !buffering && !left) status.setVisibility(View.GONE); }, 3000);
    }

    private void back() {
        if (askView != null) { leave(); return; }
        if (sleeping) { wake(); return; }
        if (episodesOpen()) { episodes.close(); return; }
        if (osd.panelOpen() && lastMenu == PlayerOsd.SUBSTYLE) { lastMenu = PlayerOsd.AV; avMenu(); } // back from "Darstellung" returns to "Audio & Untertitel"
        else if (osd.panelOpen()) osd.closePanel();
        else if (osd.isShown()) osd.hide();
        else if (nextCard.getVisibility() == View.VISIBLE && outroMs > 0) watchCredits();
        else leaveToMusic();
    }

    /** System back (gesture / button on the phone) behaves like Back on the TV remote. */
    @Override public void onBackPressed() {
        if (errored || askView == null && eng == null && !prepared && plan == null) leave();
        else back();
    }

    // ---- keys
    @Override public void onUserInteraction() { autoRun = 0; } // any key or touch

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        autoRun = 0; // onUserInteraction only comes with super.dispatchKeyEvent
        if (pauseView != null && pauseView.getVisibility() == View.VISIBLE && e.getAction() == KeyEvent.ACTION_DOWN
                && e.getKeyCode() != KeyEvent.KEYCODE_VOLUME_UP && e.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN
                && e.getKeyCode() != KeyEvent.KEYCODE_BACK && e.getKeyCode() != KeyEvent.KEYCODE_ESCAPE) { // Back goes straight through (TV-59)
            hidePauseScreen(); // first key only wakes the controls, like Netflix
            osd.show();
            return true;
        }
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e);
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        // episode sheet first: OK acts on release, a held OK (key repeat) shows the overview instead
        if (episodesOpen()) {
            if (ok) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    if (e.getRepeatCount() == 0) okLong = false;
                    else if (!okLong) { okLong = true; episodes.key(k, true); }
                } else if (e.getAction() == KeyEvent.ACTION_UP && !okLong) episodes.key(k, false);
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_DOWN) episodes.key(k, false);
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        boolean back = k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE;
        if (askView != null) { askKey(k); return true; }
        if (sleeping) { wake(); return true; } // any key brings the paused, dimmed player back
        if (errored || eng == null && !prepared && plan == null) {
            if (back) leave();
            return true;
        }
        switch (k) {
            case KeyEvent.KEYCODE_MEDIA_PLAY: remote.unpause(); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: remote.pause(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: playPause(); return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: seekBy(jumpSec * 1000L); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND: seekBy(-jumpSec * 1000L); return true;
            case KeyEvent.KEYCODE_MEDIA_STOP: leave(); return true;
            case KeyEvent.KEYCODE_CHANNEL_UP: if (e.getRepeatCount() == 0) channel(1); return true;
            case KeyEvent.KEYCODE_CHANNEL_DOWN: if (e.getRepeatCount() == 0) channel(-1); return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT: if ((nextFilm || next == null) && chapterSkip(1)) return true; userNext(); return true; // next episode, else next chapter
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: if (!chapterSkip(-1)) previous(); return true; // previous chapter / start of this one, else the beginning
            default:
        }
        if (back) {
            back();
            return true;
        }
        if (ok && !osd.isShown() && nextIfVisible()) return true;
        if (!osd.isShown() && nextCard.getVisibility() == View.VISIBLE && creditsBtn.getVisibility() == View.VISIBLE
                && k == (creditsSel ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP)) { selectCredits(!creditsSel); return true; }
        if (!osd.isShown()) {
            if (k == KeyEvent.KEYCODE_DPAD_LEFT) scrubKey(-1, e.getRepeatCount());
            else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) scrubKey(1, e.getRepeatCount());
            else if (ok) { if (skipIdx >= 0) skip(); else playPause(); } // OK on the skip button
            else if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO) { osd.show(); menu(PlayerOsd.MORE); }
            else if (k == KeyEvent.KEYCODE_DPAD_DOWN) osd.toAv();
            else osd.show(); // any other key only brings the OSD back
            return true;
        }
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO) { menu(PlayerOsd.MORE); return true; }
        osd.key(k, e.getRepeatCount());
        return true;
    }
}
