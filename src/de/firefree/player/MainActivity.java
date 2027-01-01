package de.firefree.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;

/**
 * Host of the screens: login (no token yet) or the back stack start page -> title page -> ... Back pops one screen and the
 * focus lands on the card that was focused before. Intent extra "screen" picks a screen for screenshots:
 * `am start -n de.firefree.player/.MainActivity --es screen start|login|detail|search|filme|serien|alle [--es id <ItemId>]`.
 */
public final class MainActivity extends Activity implements Nav {
    private static final int MAX_STACK = 12;

    private Jf jf;
    private FrameLayout root;
    private final List<Screen> stack = new ArrayList<>();
    private LoginView login;
    private Overlay overlay;
    private View focusBeforeOverlay;
    private boolean resumed;
    private Screen tabScreen;   // Musik page on top of the start page
    private int tabScreenTab;
    private final java.util.Map<Integer, Screen> tabCache = new java.util.HashMap<>(); // built tab pages stay in memory: switching only shows/hides

    // A visit from the launcher: its first page; BACK there leads to the launcher. What was open before waits in `aside`.
    private Screen guest;
    private final List<Screen> aside = new ArrayList<>();
    private Screen asideTabScreen;
    private int asideTabScreenTab, asideTab, asideSub;
    private boolean leaving, opening;

    /** The launcher opens a page: everything above the start page steps aside first. */
    private void visit(Runnable open) {
        Focus.kb = true; // the press came from the remote, in the launcher
        endVisit();
        HomeView home = (HomeView) stack.get(0);
        asideTab = home.tab();
        asideTabScreen = tabScreen;
        asideTabScreenTab = tabScreenTab;
        Screen was = top(), m = tabCache.get(3);
        asideSub = m instanceof MusicView ? Math.max(MusicView.SUB_RECENT, ((MusicView) m).sub()) : MusicView.SUB_RECENT; // -1: never shown yet
        if (stack.size() > 1) {
            was.rememberFocus();
            was.pause();
            was.setVisibility(tabCache.containsValue(was) ? View.INVISIBLE : View.GONE);
            aside.addAll(stack.subList(1, stack.size()));
            stack.subList(1, stack.size()).clear();
            tabScreen = null;
        }
        opening = true;
        try { open.run(); } finally { opening = false; }
        guest = top();
    }

    /** Takes the visit's pages away and puts back what was open before it. */
    private void endVisit() {
        leaving = false;
        if (guest == null) return;
        guest = null;
        closeOverlay();
        root.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS); // or Android puts the focus on a header tab, and its page opens
        top().pause();
        while (stack.size() > 1) takeOff(stack.remove(stack.size() - 1));
        Screen m = tabCache.get(3);
        if (m instanceof MusicView) { ((MusicView) m).backSub = MusicView.SUB_RECENT; if (((MusicView) m).sub() != asideSub) ((MusicView) m).selectSub(asideSub); }
        HomeView home = (HomeView) stack.get(0);
        home.setVisibility(View.VISIBLE);
        if (home.tab() != asideTab) home.goTab(asideTab);
        tabScreen = asideTabScreen;
        tabScreenTab = asideTabScreenTab;
        asideTabScreen = null;
        if (!aside.isEmpty()) top().setVisibility(View.INVISIBLE);
        for (Screen s : aside) { stack.add(s); s.bringToFront(); }
        aside.clear();
        Screen now = top();
        now.setVisibility(View.VISIBLE);
        if (resumed) now.resume();
        root.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
        now.restoreFocus();
        View f = root.findFocus();
        if ((f == null || !f.isShown()) && now instanceof MusicView) ((MusicView) now).focusDefault();
    }

    /** The user goes elsewhere in the player himself: an ordinary stay from now on. */
    private void stay() {
        if (opening) return;
        guest = null;
        if (tabCache.get(3) instanceof MusicView) ((MusicView) tabCache.get(3)).backSub = MusicView.SUB_RECENT;
        for (Screen s : aside) takeOff(s);
        aside.clear();
    }

    private void takeOff(Screen s) {
        if (tabCache.containsValue(s)) { if (!aside.contains(s)) s.rememberFocus(); s.pause(); s.setVisibility(View.INVISIBLE); } // kept built with its pictures, only taken off screen
        else release(s);
    }

    /** BACK on the visit's first page: the launcher is right behind, on the card the user came from; music plays on. */
    private boolean leaveVisit() {
        if (guest == null || top() != guest || !moveTaskToBack(true)) return false;
        leaving = true; // the pages change in onStop, out of sight
        return true;
    }

    /** Destroys a screen for good (and forgets it if it was a cached tab page). */
    private void release(Screen s) {
        tabCache.values().remove(s);
        s.pause();
        s.destroy();
        root.removeView(s);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!PhoneActivity.isTv(this)) { // never the TV pages on a phone: they are sideways, and leaving them stops all pictures (Img.hidden)
            Intent i = new Intent(this, PhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (getIntent() != null && OPEN.equals(getIntent().getAction())) i.setAction(OPEN).putExtras(getIntent());
            startActivity(i);
            finish();
            return;
        }
        Ui.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // test: `--ez wake true` switches the screen on without injecting a wake key (that triggers Alexa on Fire TV)
        if (getIntent() != null && testHooks() && getIntent().getBooleanExtra("wake", false))
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        jf = new Jf(this);
        PlayerUpdater.start(this); // OTA: at most one GitHub look per day, in the background
        Jf.onSignedOut = signedOut;
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        setContentView(root);
        Marks.frames(this);
        route(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        route(i);
    }

    /** Scripted D-pad walk through rows and tabs, posted into this activity (not system input). `--ez bench true`. */
    private void bench() {
        final String keys = benchKeys != null ? benchKeys : "DDDDDDDDRRRRRRRRRRLLLLLLLLLLUUUUUUUUUURRRLLLDDDDDDRRRRRRUUUUUU";
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        for (int k = 0; k < keys.length(); k++) {
            if ("DURLCB".indexOf(keys.charAt(k)) < 0) continue; // any other character (e.g. _) is a 350 ms pause
            final int code = new int[] {KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK}["DURLCB".indexOf(keys.charAt(k))];
            h.postDelayed(() -> {
                long t = android.os.SystemClock.uptimeMillis(); // real event times, else gfxinfo counts input latency from 0
                dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
                dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
            }, (benchSecond ? 0 : 3000) + k * 350L);
        }
        long pass = keys.length() * 350L + 2000; // walked twice: pass 1 builds and caches, pass 2 is the warm one to measure
        if (!benchSecond) h.postDelayed(() -> android.util.Log.i("fftab", "bench pass1"), 3000 + pass - 1000);
        h.postDelayed(this::benchAgain, (benchSecond ? 0 : 3000) + pass);
    }

    private boolean benchSecond;
    private String benchKeys; // `--es keys DDR...`: one walk only (focus checks), no second pass
    private void benchAgain() {
        if (benchSecond || benchKeys != null) { android.util.Log.i("fftab", "bench done"); return; }
        benchSecond = true;
        bench();
    }

    /**
     * Test hooks (screen, wake, keys, bench, quality) only while ADB is switched on.
     * Decision 09.12.2026: FLAG_DEBUGGABLE does not work here (the test builds are not debuggable, run-as fails), the calling package
     * of an `am start` is not reliable, and a per-install secret token read via adb shell is too much machinery. With ADB off no
     * other app can drive the UI or force a transcode through these extras; with ADB on, the shell can send key events anyway.
     */
    private boolean testHooks() {
        try { return Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1; } catch (Exception e) { return false; }
    }

    /** Token revoked (Jf dropped the session on a worker thread): back to the login, the server address stays. */
    private final Runnable signedOut = () -> runOnUiThread(() -> { if (!isDestroyed() && login == null) showLogin(); });

    /** Public intent for the launcher: extras `id` (Jellyfin item id), optional `play` (boolean) and `startTicks` (long); or `go` = one of goTo(). */
    static final String OPEN = "de.firefree.player.OPEN";

    private void route(Intent i) {
        boolean test = i != null && testHooks();
        String s = test ? i.getStringExtra("screen") : null;
        if (!jf.connected() || "login".equals(s)) { showLogin(); return; }
        if (!(i != null && OPEN.equals(i.getAction()) && !stack.isEmpty() && login == null)) showHome(); // an OPEN intent keeps the pages the user is on (TV-1)
        if (i != null && i.getBooleanExtra("openNowPlaying", false)) { // the music notification / widget
            i.removeExtra("openNowPlaying");
            root.post(this::openNowPlaying);
            return;
        }
        PlayerActivity.testQuality = 0; // a forced test quality never outlives ADB being switched off
        if (i != null && OPEN.equals(i.getAction())) { // the Fire Free launcher opens a title here (hero, "Weiterschauen")
            String id = i.getStringExtra("id"), go = i.getStringExtra("go");
            boolean valid = id != null && id.matches("[0-9a-fA-F]{32}"); // exported: only a plain Jellyfin id gets through
            if (go != null || valid) { TvKeyboard.close(); if (AlbumView.asking != null) AlbumView.asking.dismiss(); closeOverlay(); } // nothing stays open above the new page
            if (go != null) { i.removeExtra("go"); if ("musikvideo".equals(go)) goTo(go, valid ? id : null); else visit(() -> goTo(go, valid ? id : null)); return; } // once: a recreate must not go there again
            if (valid) {
                if (i.getBooleanExtra("play", false)) PlayerActivity.play(this, id, Math.max(0, i.getLongExtra("startTicks", 0)), false, true);
                else visit(() -> openDetail(id));
            } else endVisit(); // the app's own tile: what was open before
            return;
        }
        if (!test) return;
        benchKeys = i.getStringExtra("keys");
        PlayerActivity.testQuality = i.getIntExtra("quality", 0);
        if (i.getBooleanExtra("bench", false) || benchKeys != null) bench(); // frame-time test without ADB key injection
        if ("detail".equals(s) && i.getStringExtra("id") != null) openDetail(i.getStringExtra("id"));
        else if ("search".equals(s)) openSearch();
        else if ("filme".equals(s)) goTab(1);
        else if ("serien".equals(s)) goTab(2);
        else if ("musik".equals(s)) goTab(3);
        else if ("play".equals(s) && i.getStringExtra("id") != null) PlayerActivity.play(this, i.getStringExtra("id"), i.getLongExtra("start", 0) * 10_000_000L); // test: `--el start <s>`
        else if ("alle".equals(s)) {
            Grid g = new Grid();
            g.title = "Filme";
            openGrid(g);
        }
    }

    /** Jump targets of the launcher (extra `go`); anything else is ignored. */
    private void goTo(String go, String id) {
        switch (go) {
            case "filme": goTab(1); break;
            case "serien": goTab(2); break;
            case "musik": goTab(3); break;
            case "musikvideos": goMusic(MusicView.SUB_VIDEOS); break;
            case "radio": goMusic(MusicView.SUB_RADIO); break;
            case "podcasts": goMusic(MusicView.SUB_PODCASTS); break;
            case "suche": openSearch(); break;
            case "berater": openSearch(); if (top() instanceof SearchView) { SearchView v = (SearchView) top(); v.post(v::askAdvisor); } break;
            case "dj": openDj(); break;
            case "woche": openMusic(AlbumView.MIX, PhoneAlbum.mixItem(PhoneAlbum.WEEK)); break;
            case "tageszeit": openMusic(AlbumView.MIX, PhoneAlbum.mixItem(PhoneAlbum.DAY)); break;
            case "ruhig": { AlbumScreen s = new AlbumScreen(this, jf, AlbumView.MIX, PhoneAlbum.calmItem()); s.playWhenLoaded(); push(s); s.firstFocus(); break; } // plays at once
            case "musikvideo": LibraryView.shuffleVideos(this, jf, id); break;
            default: // unknown: the app just opens
        }
    }

    private void goMusic(int sub) {
        goTab(3);
        Screen s = tabCache.get(3);
        if (s instanceof MusicView) { if (opening) ((MusicView) s).backSub = sub; s.post(() -> { ((MusicView) s).selectSub(sub); if (top() == s) ((MusicView) s).focusDefault(); }); } // the focused card may just have gone: Android would take the tab "Start", and its page opens
    }

    // ------------------------------------------------------------------ stack

    void openSettings() { if (!(top() instanceof SettingsView)) push(new SettingsView(this, jf, this)); }

    private Screen top() { return stack.isEmpty() ? null : stack.get(stack.size() - 1); }

    private void clearAll() {
        closeOverlay();
        stack.addAll(aside);
        aside.clear();
        guest = null;
        for (Screen s : stack) { s.pause(); s.destroy(); }
        for (Screen s : tabCache.values()) if (!stack.contains(s)) s.destroy();
        tabCache.clear();
        stack.clear();
        root.removeAllViews();
        login = null;
    }

    private void showLogin() {
        clearAll();
        login = new LoginView(this, jf, this::showHome);
        root.addView(login, new FrameLayout.LayoutParams(-1, -1));
    }

    private void showHome() {
        clearAll();
        HomeView home = new HomeView(this, jf, this);
        stack.add(home);
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));
        home.start();
        if (resumed) home.resume();
        idleUi.removeCallbacks(ahead);
        idleUi.postDelayed(ahead, 6000);
        idleUi.postDelayed(() -> SearchIndex.Net.ensure(jf, false), 4000); // music hits are there at the first search
        idleUi.postDelayed(() -> Line.warm(this, jf, true), 3000); // the first film start finds the line measured
    }

    /** Album, artist or playlist (AlbumView kinds) as a page of its own. */
    void openMusic(int kind, org.json.JSONObject item) {
        AlbumScreen s = new AlbumScreen(this, jf, kind, item);
        push(s);
        s.firstFocus();
    }

    private void push(Screen s) {
        closeOverlay();
        Screen old = top();
        // the start page and cached tab pages keep their pictures (back is instant, no re-decoding); deeper pages give theirs up.
        // Under memory pressure onTrimMemory still trims every page.
        if (old != null) { old.rememberFocus(); old.pause(); if (!(old instanceof HomeView) && !tabCache.containsValue(old)) old.trim(); old.setVisibility(tabCache.containsValue(s) ? View.INVISIBLE : View.GONE); }
        if (stack.size() >= MAX_STACK) { Screen drop = stack.remove(1); release(drop); }
        stack.add(s);
        s.setVisibility(View.VISIBLE); // cached tab pages were left GONE by the earlier push
        if (s.getParent() == root) s.bringToFront(); // a cached tab page stays attached: nothing to lay out or record again
        else { root.addView(s, new FrameLayout.LayoutParams(-1, -1)); Ui.noClip(s); }
        if (resumed) s.resume();
    }

    private void pop() {
        closeOverlay();
        if (leaveVisit()) return;
        if (stack.size() <= 1) return;
        Screen gone = stack.remove(stack.size() - 1);
        if (tabCache.containsValue(gone)) { gone.rememberFocus(); gone.pause(); gone.setVisibility(View.INVISIBLE); if (tabScreen == gone) tabScreen = null; } // cached tab page stays built (TV-2)
        else release(gone);
        Screen now = top();
        now.setVisibility(View.VISIBLE);
        if (resumed) now.resume();
        now.post(now::restoreFocus);
    }

    @Override public void openDetail(String itemId) { push(new DetailView(this, jf, this, itemId)); }

    @Override
    public void openGrid(Grid spec) {
        LibraryView v = new LibraryView(this, jf, this, spec);
        push(v);
        v.post(v::focusStart);
    }

    @Override
    public void openSearch() {
        if (top() instanceof SearchView) return;
        SearchView v = new SearchView(this, jf, this);
        push(v);
        v.post(v::focusStart);
    }

    @Override
    public void searchFor(String text) {
        if (!resumed) return; // another app is in front
        openSearch();
        if (top() instanceof SearchView) ((SearchView) top()).type(text);
    }

    @Override
    public void back() { onBackPressed(); }

    void openQuiz() {
        if (top() instanceof QuizView) return;
        final QuizView v = new QuizView(this, jf);
        push(v);
        v.firstFocus();
    }

    /** The DJ's page; starts him when he is not at work yet. */
    void openDj() {
        Dj dj = Dj.of(this, jf);
        if (!dj.active()) dj.start();
        if (top() instanceof DjView) return;
        final DjView[] me = new DjView[1];
        push(me[0] = new DjView(this, jf, this::openNowPlaying, () -> { if (top() == me[0]) pop(); }));
        me[0].firstFocus();
    }

    // ------------------------------------------------------------------ voice key (words from the launcher, see SayActivity)

    private void said(String text) {
        if (!resumed || login != null || top() == null || TvKeyboard.put(text)) return; // an open keyboard takes them, a PIN field nothing
        Screen t = top();
        NowPlayingView np = t instanceof MusicView ? ((MusicView) t).playing() : t instanceof NowPlayingView ? (NowPlayingView) t : null;
        boolean dj = t instanceof DjView;
        VoiceLogic.Where where = dj || np != null || t instanceof BookPlayerView ? VoiceLogic.Where.MUSIK : VoiceLogic.Where.SEITE;
        VoiceLogic.Cmd c = VoiceLogic.parse(text, where);
        if (VoiceLogic.way(c, where, dj) == VoiceLogic.Way.DO) { heard(text, c, where, np, dj); return; }
        HomeSheet.say(this, jf, text, () -> { if (resumed && login == null && top() == t) heard(text, c, where, np, dj); }, // "Licht aus"
                n -> android.widget.Toast.makeText(this, n, android.widget.Toast.LENGTH_LONG).show());
    }

    private void heard(String text, VoiceLogic.Cmd c, VoiceLogic.Where where, NowPlayingView np, boolean dj) {
        switch (VoiceLogic.way(c, where, dj)) {
            case SEARCH: searchFor(c == null ? text : c.text); break;
            case WISH: Dj.of(this, jf).wish(dj || c == null ? text : c.text); openDj(); break; // the wish first: it starts him, openDj() then does not
            case DO: {
                if (c.kind == VoiceLogic.Kind.OPEN) { goTo(c.text, null); break; }
                AudioPlayer p = AudioPlayer.get(this, jf);
                String no = !p.hasTrack() ? "Gerade läuft keine Musik" : music(c, p, np) ? null : "Das geht hier nicht";
                if (no != null) android.widget.Toast.makeText(this, no, android.widget.Toast.LENGTH_SHORT).show();
                break;
            }
            default:
        }
    }

    /** False = not possible here. */
    private boolean music(VoiceLogic.Cmd c, AudioPlayer p, NowPlayingView np) {
        switch (c.kind) {
            case PAUSE: p.pause(); return true;
            case RESUME: p.play(); return true;
            case NEXT: p.next(); return true;
            case PREV: p.prevTrack(); return true;
            case RESTART: if (p.canSeek()) p.seekTo(0); return p.canSeek();
            case SEEK_BY: if (p.canSeek()) p.seekTo(Math.max(0, Math.min(p.positionMs() + c.sec * 1000L, p.durationMs() - 1000))); return p.canSeek();
            case SEEK_TO: if (!p.canSeek() || c.sec * 1000L >= p.durationMs()) return false; p.seekTo(c.sec * 1000L); return true;
            case SPEED_SET: case SPEED_UP: case SPEED_DOWN:
                if (p.isLive()) return false;
                p.setSpeed(c.kind == VoiceLogic.Kind.SPEED_SET ? c.speed : p.speed() + (c.kind == VoiceLogic.Kind.SPEED_UP ? .25f : -.25f), p.keepPitch());
                return true;
            case SHUFFLE_ON: case SHUFFLE_OFF: p.setShuffle(c.kind == VoiceLogic.Kind.SHUFFLE_ON); return true;
            case REPEAT_ON: case REPEAT_OFF: {
                int want = c.kind == VoiceLogic.Kind.REPEAT_ON ? AudioLogic.REPEAT_ONE : AudioLogic.REPEAT_OFF;
                while (p.repeat() != want) p.cycleRepeat();
                return true;
            }
            case VOL_UP: case VOL_DOWN: return Remote.louder(this, c.kind == VoiceLogic.Kind.VOL_UP);
            case FAVORITE: {
                AudioPlayer.Track t = p.current();
                if (t.isExternal() || t.isBook()) return false;
                if (!PhoneFav.is(t)) PhoneFav.toggle(this, jf, t);
                return true;
            }
            case SLEEP_IN: p.sleepIn(Math.max(1, Math.round(c.sec / 60f))); return true;
            case SLEEP_END: p.sleepAtEndOfTrack(); return true;
            case SLEEP_OFF: p.cancelSleep(); return true;
            case LYRICS_TRANSLATE: case LYRICS_ORIGINAL: return np != null && np.words(c.kind == VoiceLogic.Kind.LYRICS_TRANSLATE);
            default: return false;
        }
    }

    /** Musik tab with "Läuft gerade" open (the DJ's page first while he is at work); nothing loaded = a short hint instead. */
    void openNowPlaying() {
        if (Dj.on() && !(top() instanceof DjView)) { openDj(); return; }
        if (!AudioPlayer.get(this, jf).hasTrack()) { android.widget.Toast.makeText(this, "Gerade läuft keine Musik", android.widget.Toast.LENGTH_SHORT).show(); return; }
        AudioPlayer.Track bt = AudioPlayer.get(this, jf).current();
        if (bt != null && bt.isBook()) { // audiobook: its own player instead of the music "Läuft gerade"
            if (!(top() instanceof BookPlayerView)) { closeOverlay(); push(new BookPlayerView(this, jf, AudioPlayer.get(this, jf), this::back)); }
            return;
        }
        closeOverlay();
        final Screen t = top();
        if (t instanceof NowPlayingView) return;
        if (!(t instanceof HomeView || t instanceof MusicView || t == tabScreen)) { playingOver(); return; } // goTab would throw this page away
        final int from = top() instanceof HomeView ? ((HomeView) top()).tab() : tabScreen != null && tabScreen == top() ? tabScreenTab : 3;
        goTab(3);
        Screen s = tabCache.get(3);
        if (s instanceof MusicView) s.post(() -> ((MusicView) s).openNowPlaying(from == 3 ? null : () -> { goTab(from); if (top() != null) top().restoreFocus(); }));
    }

    /** "Läuft gerade" on top of a deeper page (artist, album, title, search): Back returns to exactly that page. */
    private void playingOver() {
        AudioPlayer ap = AudioPlayer.get(this, jf);
        NowPlayingView np = new NowPlayingView(this, jf, ap, new MusicApi(jf), this::leavePlaying);
        np.beforeNav = this::leavePlaying;
        np.host = new AlbumView.Host() {
            @Override public Nav nav() { return MainActivity.this; }
            @Override public int tab() { return 3; }
            @Override public AudioPlayer ap() { return ap; }
            @Override public void closeDetail() { leavePlaying(); }
            @Override public void openAlbum(org.json.JSONObject al) { openMusic(AlbumView.ALBUM, al); }
            @Override public void openArtist(org.json.JSONObject ar) { openMusic(AlbumView.ARTIST, ar); }
        };
        np.setBackgroundColor(Ui.BG);
        push(np);
        np.focusDefault();
    }

    private void leavePlaying() { if (top() instanceof NowPlayingView) pop(); }

    @Override
    public void goTab(int tab) {
        long t0 = Marks.now();
        closeOverlay();
        if (tab >= 3 && stack.size() > 1 && tabScreen == top() && tabScreenTab == tab) return; // already there
        stay();
        while (stack.size() > 1) takeOff(stack.remove(stack.size() - 1));
        tabScreen = null;
        Screen h = top();
        if (!(h instanceof HomeView)) return;
        h.setVisibility(View.VISIBLE);
        if (tab <= 2) {
            ((HomeView) h).goTab(tab);
            if (resumed) h.resume();
            focusTab(h, tab);
            return;
        }
        Screen s = tabCache.get(tab);
        if (s != null) {
            push(s);
        } else if (tab == 3) {
            s = MusicView.create(this, jf, this);
            tabCache.put(tab, s);
            push(s);
        } else if (tab == 4) {
            s = TvLibraryView.create(this, jf, this);
            tabCache.put(tab, s);
            push(s);
        } else {
            return;
        }
        tabScreen = s;
        tabScreenTab = tab;
        s.animate().cancel(); // the bar stays, only the page below it fades
        s.setAlpha(1f);
        focusTab(s, tab); // at once: a posted focus undid an arrow key pressed in the meantime
        Ui.fadeIn(s);
        Marks.step("page " + tab, t0);
    }

    /** Puts the focus on the header tab `tab` of a screen (its bar), so the arrow keys carry on along the bar. */
    private static boolean focusTab(android.view.ViewGroup v, int tab) {
        for (int i = v.getChildCount() - 1; i >= 0; i--) {
            View c = v.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (c instanceof Header) { ((Header) c).focusTab(tab); return true; }
            if (v instanceof Screen && c instanceof android.view.ViewGroup && focusTab((android.view.ViewGroup) c, tab)) return true; // Musik: one level down, with its sub tabs
        }
        return false;
    }

    @Override
    public void logout() {
        AudioPlayer p = AudioPlayer.peek();
        if (p != null) p.stop(); // the old account's music must not play on
        jf.logout();
        showLogin();
    }

    @Override public void addServer() { showLogin(); }

    // ------------------------------------------------------------------ overlays

    @Override
    public void showOverlay(Overlay o) {
        View prev = overlay != null ? focusBeforeOverlay : getCurrentFocus(); // replacing a menu keeps the original return target (TV-4)
        closeOverlay();
        focusBeforeOverlay = prev;
        overlay = o;
        root.addView(o, new FrameLayout.LayoutParams(-1, -1));
        Ui.noClip(o);
        View f = o.first();
        if (f != null) f.requestFocus();
    }

    /** A menu lies over the pages of this window. */
    boolean covers(View window) { return overlay != null && window == getWindow().getDecorView(); }

    @Override
    public void closeOverlay() {
        if (overlay == null) return;
        root.removeView(overlay);
        overlay = null;
        View f = focusBeforeOverlay;
        focusBeforeOverlay = null;
        if (f != null && f.isAttachedToWindow() && f.getVisibility() == View.VISIBLE) f.requestFocus();
        else if (f != null && top() != null) top().restoreFocus(); // the old focus is gone: the screen's own default
    }

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onStart() {
        super.onStart();
        Img.hidden = false;
        RemoteService.ensure(this); // TV: the link stays up after the app is closed
        Remote.hold(this, jf); // "Play on this device" / remote control (Jellyfin sessions) while the app is on screen
        Remote.setNav(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        leaving = false;
        Jf.onSignedOut = signedOut;
        if (!jf.connected() && login == null) { showLogin(); return; } // signed out while in the background
        HomeNet.check(jf, () -> {});
        Sync.start();
        Screen t = top();
        if (t != null) t.resume();
        String said = SayActivity.take();
        if (said != null && !said.isEmpty()) root.post(() -> said(said));
    }

    @Override
    protected void onPause() {
        resumed = false;
        Fresh.stop(true);
        Screen t = top();
        if (t != null) t.pause();
        super.onPause();
    }

    @Override
    protected void onStop() {
        Press.reset();
        Remote.clearNav(this);
        Remote.drop(this);
        Img.hidden = true; // nobody looks: no memory cache, no prefetch
        Img.MEM.evictAll();
        if (leaving) endVisit();
        super.onStop();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        int d = Trim.decide(level, resumed);
        if (d != Trim.NONE) Img.MEM.evictAll();
        if (d == Trim.FULL) for (Screen s : stack) s.trim();
    }

    @Override
    protected void onDestroy() {
        if (Jf.onSignedOut == signedOut) Jf.onSignedOut = null;
        stack.addAll(aside);
        for (Screen s : stack) s.destroy();
        for (Screen s : tabCache.values()) if (!stack.contains(s)) s.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (overlay != null) { closeOverlay(); return; }
        if (login != null && jf.connected()) { showHome(); return; } // "Server hinzufügen" opened from the account menu: back = stay
        if (login != null) { super.onBackPressed(); return; } // login page: leave at once, nothing to protect (TV-5)
        if (top() instanceof SearchView && ((SearchView) top()).backToField()) return;
        if (leaveVisit()) return;
        if (stack.size() > 1) { pop(); return; }
        if (top() instanceof HomeView && ((HomeView) top()).tab() != 0) { goTab(0); return; } // Filme / Serien: back to the start page, like the phone
        if (top() instanceof HomeView && ((HomeView) top()).backToTop()) return; // start page below the hero: up first, leave on the next BACK
        long now = android.os.SystemClock.uptimeMillis(); // one BACK on the start page's top only warns: a slip of the remote must not close the app
        if (now - lastBackAt > 2000) {
            lastBackAt = now;
            android.widget.Toast.makeText(this, "Nochmal Zurück zum Beenden", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        super.onBackPressed();
    }
    private long lastBackAt;

    /** ☰ on the remote: closes an open menu / the music player; with music loaded opens it; else the card's menu or the account menu. */
    private void menuKey() {
        if (overlay != null) { closeOverlay(); return; }
        Screen t = top();
        if (t instanceof NowPlayingView) { leavePlaying(); return; }
        if (t instanceof MusicView && hasNowPlaying(t)) { t.handleKey(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)); return; } // BACK closes "Läuft gerade"
        if (t != null && t.menuOnFocus()) return; // a focused card's menu wins over the music player
        AudioPlayer ap = AudioPlayer.peek();
        if (ap != null && ap.hasTrack()) { openNowPlaying(); return; }
        showOverlay(Overlays.account(this, jf, this));
    }

    private static boolean hasNowPlaying(View v) {
        if (v instanceof NowPlayingView) return true;
        if (v instanceof android.view.ViewGroup) { android.view.ViewGroup g = (android.view.ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) if (hasNowPlaying(g.getChildAt(i))) return true; }
        return false;
    }

    /** Channel keys: next / previous song while music plays (and on the music page); without music they jump three rows. */
    private boolean channelKey(KeyEvent e) {
        boolean up = e.getKeyCode() == KeyEvent.KEYCODE_CHANNEL_UP;
        AudioPlayer ap = AudioPlayer.peek();
        if (ap != null && ap.hasTrack() && (ap.playing() || top() instanceof MusicView || top() instanceof NowPlayingView || top() instanceof DjView)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) { if (up) ap.next(); else ap.prev(); }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) for (int i = 0; i < 3; i++) {
            int k = up ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN;
            if (!dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, k)) && getCurrentFocus() != null) { // the system moves the focus only for real keys
                android.view.View n = getCurrentFocus().focusSearch(up ? android.view.View.FOCUS_UP : android.view.View.FOCUS_DOWN);
                if (n != null) n.requestFocus();
            }
            dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, k));
        }
        return true;
    }

    /** Transport keys of the remote control the music from any page (the video player is its own activity). True = consumed. */
    private boolean mediaKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k != KeyEvent.KEYCODE_MEDIA_PLAY && k != KeyEvent.KEYCODE_MEDIA_PAUSE && k != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                && k != KeyEvent.KEYCODE_MEDIA_NEXT && k != KeyEvent.KEYCODE_MEDIA_PREVIOUS) return false;
        AudioPlayer ap = AudioPlayer.peek();
        if (ap == null || !ap.hasTrack() || top() instanceof MusicView || top() instanceof NowPlayingView) return false; // the music page handles its own keys
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { if (e.getRepeatCount() == 0) ap.toggle(); }
        else if (k == KeyEvent.KEYCODE_MEDIA_PLAY) ap.play();
        else if (k == KeyEvent.KEYCODE_MEDIA_PAUSE) ap.pause();
        else if (k == KeyEvent.KEYCODE_MEDIA_NEXT) ap.next();
        else ap.prev();
        return true;
    }

    /** Time of the last key: pages are only built ahead while nobody is pressing. */
    static long keyAt;
    static boolean idle() { return android.os.SystemClock.uptimeMillis() - keyAt > 1500; }

    /** Builds the music and library pages ahead, one at a time, so that the first switch to them is instant too. */
    private final android.os.Handler idleUi = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable ahead = new Runnable() {
        @Override public void run() {
            int tab = !tabCache.containsKey(3) ? 3 : !tabCache.containsKey(4) ? 4 : 0;
            if (tab == 0 || isDestroyed()) return;
            if (!resumed || !(top() instanceof HomeView)) { idleUi.postDelayed(this, 5000); return; }
            if (idle()) {
                long t0 = Marks.now();
                Screen s = tab == 3 ? MusicView.create(MainActivity.this, jf, MainActivity.this) : TvLibraryView.create(MainActivity.this, jf, MainActivity.this);
                tabCache.put(tab, s);
                s.setVisibility(View.INVISIBLE); // laid out now, below the start page, not at the first switch
                root.addView(s, 0, new FrameLayout.LayoutParams(-1, -1));
                Ui.noClip(s);
                Marks.step("ahead " + tab, t0);
            }
            idleUi.postDelayed(this, 2000);
        }
    };

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        keyAt = android.os.SystemClock.uptimeMillis();
        if (e.getKeyCode() == KeyEvent.KEYCODE_CHANNEL_UP || e.getKeyCode() == KeyEvent.KEYCODE_CHANNEL_DOWN) return channelKey(e);
        if (top() instanceof QuizView && top().handleKey(e)) return true; // no media key starts music under the quiz
        if (RadioPlayer.handleKey(e)) return true; // play/pause/stop go to the radio while a station is loaded, on every page
        int k = e.getKeyCode();
        boolean dpad = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (dpad && !Focus.kb && e.getAction() == KeyEvent.ACTION_DOWN) { // the first arrow key switches ring and scale on
            Focus.kb = true;
            Focus.refresh(getCurrentFocus());
        }
        if (k == KeyEvent.KEYCODE_MENU && login == null) { // ☰ on the remote: the music player from anywhere, without scrolling to the mini bar
            if (e.getAction() == KeyEvent.ACTION_UP) menuKey();
            return true;
        }
        if (login == null && mediaKey(e)) return true;
        if (overlay != null) { if (overlay.handleKey(e)) return true; }
        else if (login == null) {
            Screen t = top();
            if (t != null && t.handleKey(e)) return true;
        }
        return super.dispatchKeyEvent(e);
    }
}
