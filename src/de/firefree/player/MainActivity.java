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
        Ui.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // test: `--ez wake true` switches the screen on without injecting a wake key (that triggers Alexa on Fire TV)
        if (getIntent() != null && testHooks() && getIntent().getBooleanExtra("wake", false))
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        jf = new Jf(this);
        Jf.onSignedOut = signedOut;
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        setContentView(root);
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

    /** Public intent for the launcher: extras `id` (Jellyfin item id), optional `play` (boolean) and `startTicks` (long). */
    static final String OPEN = "de.firefree.player.OPEN";

    private void route(Intent i) {
        boolean test = i != null && testHooks();
        String s = test ? i.getStringExtra("screen") : null;
        if (!jf.connected() || "login".equals(s)) { showLogin(); return; }
        showHome();
        PlayerActivity.testQuality = 0; // a forced test quality never outlives ADB being switched off
        if (i != null && OPEN.equals(i.getAction())) { // the Fire Free launcher opens a title here (hero, "Weiterschauen")
            String id = i.getStringExtra("id");
            if (id != null && id.matches("[0-9a-fA-F]{32}")) { // exported: only a plain Jellyfin id gets through
                if (i.getBooleanExtra("play", false)) PlayerActivity.play(this, id, Math.max(0, i.getLongExtra("startTicks", 0)));
                else openDetail(id);
            }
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

    // ------------------------------------------------------------------ stack

    void openSettings() { if (!(top() instanceof SettingsView)) push(new SettingsView(this, jf, this)); }

    private Screen top() { return stack.isEmpty() ? null : stack.get(stack.size() - 1); }

    private void clearAll() {
        closeOverlay();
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
    }

    private void push(Screen s) {
        closeOverlay();
        Screen old = top();
        // the start page and cached tab pages keep their pictures (back is instant, no re-decoding); deeper pages give theirs up.
        // Under memory pressure onTrimMemory still trims every page.
        if (old != null) { old.rememberFocus(); old.pause(); if (!(old instanceof HomeView) && !tabCache.containsValue(old)) old.trim(); old.setVisibility(View.GONE); }
        if (stack.size() >= MAX_STACK) { Screen drop = stack.remove(1); release(drop); }
        stack.add(s);
        root.addView(s, new FrameLayout.LayoutParams(-1, -1));
        Ui.noClip(s);
        if (resumed) s.resume();
    }

    private void pop() {
        closeOverlay();
        if (stack.size() <= 1) return;
        Screen gone = stack.remove(stack.size() - 1);
        release(gone);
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
    public void back() { onBackPressed(); }

    @Override
    public void goTab(int tab) {
        closeOverlay();
        if (tab >= 3 && stack.size() > 1 && tabScreen == top() && tabScreenTab == tab) return; // already there
        while (stack.size() > 1) {
            Screen s = stack.remove(stack.size() - 1);
            if (tabCache.containsValue(s)) { s.rememberFocus(); s.pause(); root.removeView(s); } // kept built with its pictures, only taken off screen
            else release(s);
        }
        tabScreen = null;
        Screen h = top();
        if (!(h instanceof HomeView)) return;
        h.setVisibility(View.VISIBLE);
        if (tab <= 2) {
            ((HomeView) h).goTab(tab);
            if (resumed) h.resume();
            h.post(() -> focusTab(h, tab));
            return;
        }
        Screen s = tabCache.get(tab);
        if (s != null) {
            push(s);
        } else if (tab == 3) {
            s = MusicView.create(this, jf, this);
            tabCache.put(tab, s);
            push(s);
        } else {
            return;
        }
        tabScreen = s;
        tabScreenTab = tab;
        final Screen fs = s;
        s.post(() -> focusTab(fs, tab));
    }

    /** Puts the focus on the header tab `tab` of a screen (found by its label), so the arrow keys carry on along the bar. */
    private void focusTab(View v, int tab) {
        View t = findTab(v, Header.TABS[tab]);
        if (t != null) t.requestFocus();
    }

    private View findTab(View v, String label) {
        if (v instanceof android.widget.TextView && v.isFocusable() && label.contentEquals(((android.widget.TextView) v).getText())) return v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { View r = findTab(g.getChildAt(i), label); if (r != null) return r; }
        }
        return null;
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
        closeOverlay();
        focusBeforeOverlay = getCurrentFocus();
        overlay = o;
        root.addView(o, new FrameLayout.LayoutParams(-1, -1));
        Ui.noClip(o);
        View f = o.first();
        if (f != null) f.requestFocus();
    }

    @Override
    public void closeOverlay() {
        if (overlay == null) return;
        root.removeView(overlay);
        overlay = null;
        View f = focusBeforeOverlay;
        focusBeforeOverlay = null;
        if (f != null && f.isAttachedToWindow() && f.getVisibility() == View.VISIBLE) f.requestFocus();
    }

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onStart() {
        super.onStart();
        Img.hidden = false;
        Remote.hold(this, jf); // "Play on this device" / remote control (Jellyfin sessions) while the app is on screen
        Remote.setNav(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        Jf.onSignedOut = signedOut;
        if (!jf.connected() && login == null) { showLogin(); return; } // signed out while in the background
        Screen t = top();
        if (t != null) t.resume();
    }

    @Override
    protected void onPause() {
        resumed = false;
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
        for (Screen s : stack) s.destroy();
        for (Screen s : tabCache.values()) if (!stack.contains(s)) s.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (overlay != null) { closeOverlay(); return; }
        if (login != null && jf.connected()) { showHome(); return; } // "Server hinzufügen" opened from the account menu: back = stay
        if (stack.size() > 1) { pop(); return; }
        if (top() instanceof HomeView && ((HomeView) top()).tab() != 0) { goTab(0); return; } // Filme / Serien: back to the start page, like the phone
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean dpad = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (dpad && !Focus.kb && e.getAction() == KeyEvent.ACTION_DOWN) { // the first arrow key switches ring and scale on
            Focus.kb = true;
            Focus.refresh(getCurrentFocus());
        }
        if (overlay != null) { if (overlay.handleKey(e)) return true; }
        else if (login == null) {
            Screen t = top();
            if (t != null && t.handleKey(e)) return true;
        }
        return super.dispatchKeyEvent(e);
    }
}
