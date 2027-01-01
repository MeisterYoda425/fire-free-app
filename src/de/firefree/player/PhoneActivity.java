package de.firefree.player;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Phone host (portrait, touch). Tabs Start · Filme · Serien · Musik in a floating pill bar at the bottom, a mini player
 * above it, pushed pages (title page, grid, search, album, Läuft gerade) on a back stack. On a TV it hands over to
 * MainActivity. The phone screens are Screen subclasses (handleKey returns false: touch only) and use P for sizes.
 */
public final class PhoneActivity extends Activity implements Nav {
    static final String[] TABS = {"Start", "Filme", "Serien", "Musik", "Bibliothek"};

    Jf jf;
    private FrameLayout root, host;
    private LinearLayout bar;
    private PhoneMini mini;
    private final Map<Integer, Screen> tabs = new HashMap<>();
    private final Map<Integer, List<Screen>> stacks = new HashMap<>(); // pushed pages per tab: switching tabs keeps each tab's pages
    private List<Screen> stack = new ArrayList<>(); // pages of the current tab
    private Overlay overlay;
    private int tab = -1;
    private boolean resumed, built;

    static boolean isTv(Context c) {
        UiModeManager m = (UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
        return m != null && m.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (isTv(this)) { startActivity(new Intent(this, MainActivity.class)); finish(); return; }
        Ui.SCALE = 1f; // phone layouts are plain dp (TV uses 1.06)
        Ui.init(this);
        jf = new Jf(this);
        PlayerUpdater.start(this); // OTA: at most one GitHub look per day, in the background
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(0);
        getWindow().setNavigationBarColor(0);
        if (android.os.Build.VERSION.SDK_INT >= 28) { // draw behind the camera cutout too, else Android keeps a black band at the top
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        root = new FrameLayout(this);
        fly = new PosterFly(root);
        root.setBackgroundColor(Ui.BG);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            P.top = in.getSystemWindowInsetTop();
            boolean kb = in.getSystemWindowInsetBottom() > Ui.dp(160); // keyboard open: hide bar + mini instead of lifting them over it
            if (!kb) P.bottom = in.getSystemWindowInsetBottom();
            if (!built) { built = true; build(); shortcuts(); openFromNotification(getIntent()); Handoff.openPending(this); } else placeBottom();
            if (kb != keyboard) { keyboard = kb; chrome(chromeOn); }
            return in.consumeSystemWindowInsets();
        });
        setContentView(root);
    }

    private View dockFade; // behind the tab bar: rows end softly instead of showing under it

    private void build() {
        host = new FrameLayout(this);
        root.addView(host, new FrameLayout.LayoutParams(-1, -1));
        dockFade = new View(this);
        dockFade.setBackground(Glass.fade(false));
        root.addView(dockFade, new FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM));
        mini = new PhoneMini(this);
        root.addView(mini, new FrameLayout.LayoutParams(-1, Ui.dp(P.MINI_H), Gravity.BOTTOM));
        bar = makeBar();
        root.addView(bar, new FrameLayout.LayoutParams(-1, Ui.dp(P.BAR_H), Gravity.BOTTOM));
        placeBottom();
        if (jf.connected()) goTab(0); else showLogin();
        offBanner = Ui.text(this, "Offline \u00b7 deine Downloads", P.T_META, 0xFF000000, Ui.BOLD);
        offBanner.setGravity(Gravity.CENTER);
        offBanner.setPadding(Ui.dp(P.GAP), 0, Ui.dp(P.GAP), 0);
        offBanner.setBackground(Ui.box(0xFFF5C542, P.R_CARD, 0, 0));
        offBanner.setVisibility(View.GONE);
        offBanner.setOnClickListener(v -> { checkServer(); if (!(current() instanceof PhoneDownloads) && !(current() instanceof PhoneOffline)) push(new PhoneOffline(this)); }); // tap also rechecks at once (PH-3)
        FrameLayout.LayoutParams ol = new FrameLayout.LayoutParams(-2, Ui.dp(28), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ol.topMargin = P.top + Ui.dp(Dim.S0);
        root.addView(offBanner, ol);
        checkServer();
        offUi.postDelayed(() -> PhoneCommon.prebuffer(this), 2500); // after the first screen is up
        offUi.postDelayed(() -> Line.warm(this, jf, false), 3000); // the first film start finds the line measured
        offUi.postDelayed(() -> { if (jf.connected()) ItemEdit.ask(jf, null); }, 2000); // after the first screen: the first long press already knows
    }

    // ------------------------------------------------------------------ offline mode
    // The server is asked at start, on every return to the app and every 20 s while offline. Offline: a yellow banner on top
    // (tap = Downloads) and the Downloads page opens by itself once; back online: "Wieder online" and the page reloads.
    private TextView offBanner;
    private boolean offline;
    private final android.os.Handler offUi = new android.os.Handler();
    private final Runnable recheck = this::checkServer;

    private void checkServer() {
        offUi.removeCallbacks(recheck);
        if (jf == null || !jf.connected()) return;
        new Thread(() -> {
            boolean off;
            // only no network / no answer counts; an HTTP error (proxy 502, server restarting) means the network is there
            try { jf.http("GET", "/System/Info/Public", null, 4000); off = false; } catch (java.io.IOException e) { off = true; } catch (Exception e) { off = false; }
            final boolean o = off;
            if (!off) { ProgressQueue.flush(this, jf, null); Downloads.resume(this, false); } // server reachable: send positions watched offline, go on loading
            runOnUiThread(() -> { if (!isDestroyed()) setOffline(o); });
        }, "ff-online").start();
    }

    private void setOffline(boolean off) {
        if (resumed) offUi.postDelayed(recheck, off ? 20_000 : 60_000); // while the app is in front
        if (off == offline || offBanner == null) return;
        offline = off;
        offBanner.setVisibility(off ? View.VISIBLE : View.GONE);
        if (off) {
            Screen top = current();
            boolean fullTop = full(top) || top instanceof PhoneBookPlayer; // not on top of a running player
            if (!fullTop && Downloads.usedBytes(this) > 0 && !PhoneDownloads.autoShown) { PhoneDownloads.autoShown = true; push(new PhoneOffline(this)); }
        } else {
            android.widget.Toast.makeText(this, "Wieder online", android.widget.Toast.LENGTH_SHORT).show();
            if (current() instanceof PhoneOffline) pop(); // the offline page has no use once the server is back
            Screen sc = current(); if (sc != null) sc.resume();
        }
    }

    private void placeBottom() {
        if (bar == null) return;
        FrameLayout.LayoutParams bl = (FrameLayout.LayoutParams) bar.getLayoutParams();
        bl.leftMargin = bl.rightMargin = Ui.dp(P.BAR_SIDE);
        bl.bottomMargin = P.bottom + Ui.dp(P.BAR_SIDE);
        bar.setLayoutParams(bl);
        FrameLayout.LayoutParams fl = (FrameLayout.LayoutParams) dockFade.getLayoutParams();
        fl.height = bl.bottomMargin + Ui.dp(P.BAR_H + 28);
        dockFade.setLayoutParams(fl);
        FrameLayout.LayoutParams ml = (FrameLayout.LayoutParams) mini.getLayoutParams();
        ml.leftMargin = ml.rightMargin = Ui.dp(P.BAR_SIDE);
        ml.bottomMargin = bl.bottomMargin + Ui.dp(P.BAR_H + P.MINI_GAP);
        mini.setLayoutParams(ml);
    }

    void openRemote(PhoneRemote.Dev d) { if (!(current() instanceof PhoneRemote)) push(new PhoneRemote(this, d.id, d.deviceId, d.name, true)); }

    // ------------------------------------------------------------------ bottom bar

    private final List<TextView> labels = new ArrayList<>();
    private final List<TabIcon> icons = new ArrayList<>();

    private LinearLayout makeBar() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setBackground(Glass.dock(P.BAR_H)); // same glass pill as the mini player above it
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            TabIcon ic = new TabIcon(this, i);
            cell.addView(ic, new LinearLayout.LayoutParams(Ui.dp(P.ICON + 2), Ui.dp(P.ICON + 2)));
            TextView t = Ui.text(this, TABS[i], P.T_TAB, Ui.INK3, Ui.MEDIUM);
            t.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
            tl.topMargin = Ui.dp(Dim.NUDGE);
            cell.addView(t, tl);
            cell.setOnClickListener(v -> { if (idx == tab) toTop(); else goTab(idx); });
            b.addView(cell, new LinearLayout.LayoutParams(0, -1, 1f));
            labels.add(t);
            icons.add(ic);
        }
        return b;
    }

    private void paintBar() {
        for (int i = 0; i < labels.size(); i++) {
            boolean on = i == tab;
            labels.get(i).setTextColor(on ? Ui.TEXT : Ui.INK3);
            icons.get(i).setOn(on);
        }
    }

    /** Tapping the active tab again: pop its pushed pages, else scroll it back to the top. */
    private void toTop() {
        if (!stack.isEmpty()) { popAll(); return; }
        Screen s = tabs.get(tab);
        if (s instanceof PhoneHome) ((PhoneHome) s).scrollTop();
        else if (s instanceof PhoneBrowse) ((PhoneBrowse) s).scrollTop();
        else if (s instanceof PhoneMusic) ((PhoneMusic) s).scrollTop();
        else if (s instanceof PhoneLibrary) ((PhoneLibrary) s).scrollTop();
    }

    /** Bar + mini player hidden for full-screen pages (Läuft gerade, login). */
    private boolean keyboard, chromeOn = true;

    void chrome(boolean on) {
        chromeOn = on;
        boolean show = on && !keyboard;
        bar.setVisibility(show ? View.VISIBLE : View.GONE);
        dockFade.setVisibility(bar.getVisibility());
        mini.setVisibility(show && mini.active() ? View.VISIBLE : View.GONE);
    }

    /** Called by PhoneMini when playback (local or on the TV) starts or ends. */
    void miniChanged() {
        boolean full = !stack.isEmpty() && full(stack.get(stack.size() - 1));
        mini.setVisibility(!full && bar.getVisibility() == View.VISIBLE && mini.active() ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------------ screens

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        if (code == 4711 && current() instanceof PhoneSearch) ((PhoneSearch) current()).onPermission(r.length > 0 && r[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
    }

    private Screen current() { return !stack.isEmpty() ? stack.get(stack.size() - 1) : tabs.get(tab); }

    private Screen makeTab(int i) {
        switch (i) {
            case 1: return new PhoneBrowse(this, false);
            case 2: return new PhoneBrowse(this, true);
            case 3: return new PhoneMusic(this);
            case 4: return new PhoneLibrary(this);
            default: return new PhoneHome(this);
        }
    }

    private static boolean full(Screen s) { return s instanceof PhoneNowPlaying || s instanceof PhoneRemote || s instanceof PhoneBookPlayer || s instanceof PhoneYear || s instanceof DjView || s instanceof PhoneDrive || s instanceof QuizView; }

    @Override public void goTab(int i) {
        fly.finish();
        if (i == tab) { while (!stack.isEmpty()) pop(false); } // the same tab asked for: back to its root page (resumed once below)
        else {
            while (!stack.isEmpty() && full(stack.get(stack.size() - 1))) pop(false); // a full-screen player does not wait behind a tab
            Screen old = current();
            if (old != null) { old.pause(); old.trim(); old.setVisibility(View.GONE); }
            tab = i;
            stack = stacks.get(i);
            if (stack == null) { stack = new ArrayList<>(); stacks.put(i, stack); }
        }
        Screen s = tabs.get(i);
        if (s == null) { s = makeTab(i); tabs.put(i, s); host.addView(s, new FrameLayout.LayoutParams(-1, -1)); }
        Screen now = current(); // the tab's page, or the last page pushed on it
        now.setVisibility(View.VISIBLE);
        if (resumed) now.resume();
        chrome(true);
        paintBar();
    }

    /** Puts a page on top (title page, grid, album, Läuft gerade ...). */
    private PosterFly fly;

    void push(Screen s) {
        fly.finish();
        Screen old = current();
        if (old instanceof PhoneDrive) setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT); // the other pages are upright
        PhoneDetail film = resumed && old != null && s instanceof PhoneDetail ? (PhoneDetail) s : null;
        if (old != null) { old.pause(); if (film == null) { old.trim(); old.setVisibility(View.GONE); } }
        stack.add(s);
        host.addView(s, new FrameLayout.LayoutParams(-1, -1));
        if (film != null) fly.go(true, film, film.from, film.poster, () -> { old.trim(); old.setVisibility(View.GONE); film.landed(); });
        if (full(s)) chrome(false);
        if (resumed) s.resume();
    }

    private void pop() { pop(true); }

    /** Pops every pushed page of the tab; only the page left on top is resumed, not each one on the way (PH-1). */
    private void popAll() {
        while (!stack.isEmpty()) pop(false);
        Screen now = current();
        if (now != null && resumed) now.resume();
    }

    private void pop(boolean res) {
        fly.finish();
        Screen s = stack.remove(stack.size() - 1);
        s.pause();
        s.destroy();
        Screen now = current();
        if (res && resumed && now != null && s instanceof PhoneDetail) fly.go(false, s, ((PhoneDetail) s).from, ((PhoneDetail) s).poster, () -> host.removeView(s));
        else host.removeView(s);
        if (now != null) { now.setVisibility(View.VISIBLE); if (resumed && res) now.resume(); }
        if (full(s)) chrome(!full(now));
    }

    void openQuiz() {
        if (!(current() instanceof QuizView)) push(new QuizView(this, jf));
    }

    void openDrive() {
        if (jf.connected() && !(current() instanceof PhoneDrive)) push(new PhoneDrive(this));
    }

    /** The DJ's page; starts him when he is not at work yet. */
    void openDj() {
        Dj dj = Dj.of(this, jf);
        if (!dj.active()) dj.start();
        if (current() instanceof DjView) return;
        final Screen[] me = new Screen[1];
        push(me[0] = new DjView(this, jf, this::openNowPlaying, () -> { if (current() == me[0]) pop(); }));
    }

    void openNowPlaying() {
        if (current() instanceof PhoneNowPlaying || current() instanceof PhoneBookPlayer) return;
        if (Dj.on() && !(current() instanceof DjView)) { openDj(); return; }
        AudioPlayer.Track t = AudioPlayer.get(this, jf).current();
        push(t != null && t.isBook() ? new PhoneBookPlayer(this) : new PhoneNowPlaying(this)); // audiobook: its own player
    }

    /** Tap on the music notification / lock-screen player: straight to "Läuft gerade". */
    @Override protected void onNewIntent(android.content.Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (built) openFromNotification(i);
    }

    /** Long press on the app icon. */
    private void shortcuts() {
        if (android.os.Build.VERSION.SDK_INT < 25) return;
        String[][] l = {{"search", "Suche"}, {"remote", "Fernbedienung"}, {"downloads", "Downloads"}};
        View[] ico = {new Ico(this, Ico.SEARCH, 24), new PhoneNowIcon(this, PhoneNowIcon.CAST, 24), new Ico(this, Ico.DOWN, 24)};
        java.util.List<android.content.pm.ShortcutInfo> out = new java.util.ArrayList<>();
        for (int k = 0; k < l.length; k++) {
            int n = Ui.dp(48);
            View v = ico[k];
            v.setBackground(Ui.oval(0xFF1A1A1E, 0, 0));
            v.measure(View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY));
            v.layout(0, 0, n, n);
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
            v.draw(new android.graphics.Canvas(b));
            out.add(new android.content.pm.ShortcutInfo.Builder(this, l[k][0]).setShortLabel(l[k][1]).setRank(k).setIcon(android.graphics.drawable.Icon.createWithBitmap(b))
                    .setIntent(new android.content.Intent(android.content.Intent.ACTION_VIEW, null, this, PhoneActivity.class).putExtra("go", l[k][0])).build());
        }
        try { getSystemService(android.content.pm.ShortcutManager.class).setDynamicShortcuts(out); } catch (RuntimeException ignored) {} // some launchers refuse
    }

    /** Plays on from where the server is now (maybe watched on the TV since); without an answer from where the widget was. */
    private void resume(String id, long stored) {
        Img.POOL.execute(() -> {
            long at = stored;
            try {
                org.json.JSONObject u = new org.json.JSONObject(jf.http("GET", "/Items/" + id + "?userId=" + jf.user(), null, 2500)).optJSONObject("UserData");
                if (u != null) at = u.optLong("PlaybackPositionTicks");
            } catch (Exception ignored) { /* offline: the stored position */ }
            final long t = at;
            Img.MAIN.post(() -> { if (!isDestroyed()) PlayerActivity.play(this, id, t); });
        });
    }

    private void openFromNotification(android.content.Intent i) {
        if (i == null || !jf.connected()) return;
        if (MainActivity.OPEN.equals(i.getAction())) { // another app opens a title
            i.setAction(null); // once, like below
            String id = i.getStringExtra("id");
            if (id == null || !id.matches("[0-9a-fA-F]{32}")) return; // exported: only a plain Jellyfin id gets through
            long ticks = Math.max(0, i.getLongExtra("startTicks", 0));
            if (i.getBooleanExtra("resume", false)) resume(id, ticks); // widget: its position may be hours old
            else if (i.getBooleanExtra("play", false)) PlayerActivity.play(this, id, ticks);
            else openDetail(id);
            return;
        }
        if (android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH.equals(i.getAction())) { // "spiel … auf Fire Free" on systems that open the app for it
            i.setAction(null);
            AutoService.playSearch(AudioPlayer.get(this, jf), i.getStringExtra(android.app.SearchManager.QUERY), i.getExtras());
            return;
        }
        String go = i.getStringExtra("go"); // long press on the app icon
        i.removeExtra("go");
        if ("search".equals(go)) openSearch();
        else if ("drive".equals(go)) openDrive();
        else if ("remote".equals(go)) PhoneRemote.open(this);
        else if ("downloads".equals(go)) push(new PhoneDownloads(this, null));
        if (!i.getBooleanExtra("openNowPlaying", false)) return;
        i.removeExtra("openNowPlaying"); // once: a later recreate must not open it again
        openNowPlaying();
    }

    @Override public void openDetail(String itemId) {
        RoundImage card = PosterFly.tapped(itemId);
        PhoneDetail p = new PhoneDetail(this, itemId);
        if (card != null) p.from(card);
        push(p);
    }
    /** Series page with that season selected ("Zur Staffel"). */
    void openDetail(String seriesId, String seasonId) { push(new PhoneDetail(this, seriesId, seasonId)); }
    void openSettings() { if (!(current() instanceof PhoneSettings)) push(new PhoneSettings(this)); }
    @Override public void openGrid(Grid spec) { push(new PhoneGrid(this, spec)); }
    @Override public void openSearch() { push(new PhoneSearch(this)); }
    @Override public void searchFor(String text) { PhoneSearch p = new PhoneSearch(this); push(p); p.type(text); }
    @Override public void back() { onBackPressed(); }

    @Override public void showOverlay(Overlay o) {
        closeOverlay();
        overlay = o;
        root.addView(o, new FrameLayout.LayoutParams(-1, -1));
    }

    Overlay overlay() { return overlay; }

    @Override public void closeOverlay() {
        if (overlay == null) return;
        root.removeView(overlay);
        overlay = null;
    }

    @Override public void logout() {
        AudioPlayer p = AudioPlayer.peek();
        if (p != null) p.stop(); // the old account's music must not play on
        jf.logout();
        showLogin();
    }

    /** Token revoked (Jf dropped the session on a worker thread): back to the login, the server address stays. tab == -1: login is showing. */
    private final Runnable signedOut = () -> runOnUiThread(() -> { if (!isDestroyed() && built && tab != -1) showLogin(); });

    @Override public void addServer() { showLogin(); }

    private void showLogin() {
        fly.finish();
        closeOverlay();
        for (List<Screen> l : stacks.values()) for (Screen p : l) { p.pause(); p.destroy(); host.removeView(p); }
        stacks.clear();
        stack = new ArrayList<>();
        for (Screen s : tabs.values()) { s.pause(); s.destroy(); host.removeView(s); }
        tabs.clear();
        tab = -1;
        chrome(false);
        host.addView(new PhoneLogin(this, () -> { host.removeAllViews(); goTab(0); Downloads.resume(this, true); }), new FrameLayout.LayoutParams(-1, -1));
    }

    private java.util.function.Consumer<android.net.Uri> picked;

    /** Lets the user choose a file; `ok` gets it. */
    void pick(String mime, java.util.function.Consumer<android.net.Uri> ok) {
        picked = ok;
        try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime), 71); }
        catch (Exception e) { PhoneTrackMenu.say(this, "Keine App zum Auswählen gefunden"); }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 71 && result == RESULT_OK && data != null && data.getData() != null && picked != null) picked.accept(data.getData());
        if (code == 71) picked = null;
        if (code == PhoneDrive.VOICE_REQUEST && result == RESULT_OK && data != null) {
            java.util.ArrayList<String> said = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (said != null && !said.isEmpty()) AutoService.playSearch(AudioPlayer.get(this, jf), said.get(0), null);
        }
        if (code == MusicExtras.VOICE_REQUEST && result == RESULT_OK && data != null) {
            java.util.ArrayList<String> said = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (said != null && !said.isEmpty()) Dj.of(this, jf).wish(said.get(0));
        }
    }

    /** While the remote is open, the phone's volume keys turn the TV up and down. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        Screen s = current();
        return s instanceof PhoneRemote && s.handleKey(e) || super.dispatchKeyEvent(e);
    }

    @Override
    public void onBackPressed() {
        if (overlay != null) { if (overlay instanceof PhoneSheet.Ov) ((PhoneSheet.Ov) overlay).dismiss(); else closeOverlay(); return; }
        Screen s = current();
        if (s != null && s.handleKey(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))) return; // a page closes its own panel first
        if (!stack.isEmpty()) { pop(); return; }
        if (tab > 0) { goTab(0); popAll(); return; } // Start opens at its root, not at an old pushed page
        super.onBackPressed();
    }

    private HomeNews house;
    private volatile boolean front;

    @Override protected void onStart() {
        super.onStart();
        if (jf == null) return;
        Sync.start();
        front = true;
        if (house == null) house = new HomeNews(jf, () -> { AudioPlayer p = AudioPlayer.peek(); return front || p != null && p.wantsPlay(); /* off the main thread: playing() may not be asked here */ }, n -> HouseNote.show(getApplicationContext(), jf, n));
        Remote.hold(this, jf);
        Remote.setNav(this);
    }
    @Override protected void onStop() { front = false; Remote.clearNav(this); Remote.drop(this); super.onStop(); }

    @Override protected void onResume() {
        super.onResume();
        AudioService.ringStop(this); // alarm fallback ringtone: opening the app stops it
        resumed = true;
        if (jf == null) return; // handed over to MainActivity (TV)
        DriveReceiver.front = this;
        Jf.onSignedOut = signedOut;
        if (built && tab != -1 && !jf.connected()) { showLogin(); return; } // signed out while in the background (login not already showing)
        Screen s = current(); if (s != null) s.resume(); if (mini != null) mini.refresh();
        if (built) { checkServer(); Handoff.openPending(this); }
        if (mini != null) mini.run(true);
    }
    @Override protected void onPause() { resumed = false; DriveReceiver.front = null; fly.finish(); Fresh.stop(true); if (mini != null) mini.run(false); Screen s = current(); if (s != null) s.pause(); super.onPause(); }

    @Override
    protected void onDestroy() {
        if (house != null) house.close();
        offUi.removeCallbacksAndMessages(null);
        if (Jf.onSignedOut == signedOut) Jf.onSignedOut = null;
        for (List<Screen> l : stacks.values()) for (Screen s : l) s.destroy();
        for (Screen s : tabs.values()) s.destroy();
        if (mini != null) mini.destroy();
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= 10) Img.MEM.evictAll();
    }

    /** Line icons of the bar: home, film, tv, note (stroke 1.8, 24 grid like the preview). */
    static final class TabIcon extends View {
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        TabIcon(Context c, int kind) {
            super(c);
            this.kind = kind;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            setOn(false);
        }

        void setOn(boolean on) { p.setColor(on ? Ui.TEXT : Ui.INK3); invalidate(); }

        @Override
        protected void onDraw(Canvas c) {
            float s = getWidth() / 24f;
            p.setStrokeWidth(1.8f); // path units: the canvas is scaled below
            path.reset();
            switch (kind) {
                case 0: // home
                    path.moveTo(4, 11); path.lineTo(12, 4); path.lineTo(20, 11); path.lineTo(20, 20); path.lineTo(4, 20); path.close();
                    path.moveTo(10, 20); path.lineTo(10, 14); path.lineTo(14, 14); path.lineTo(14, 20);
                    break;
                case 1: // film: rounded screen with a play triangle
                    path.addRoundRect(3, 5, 21, 19, 2.5f, 2.5f, Path.Direction.CW);
                    path.moveTo(10, 9); path.lineTo(15, 12); path.lineTo(10, 15); path.close();
                    break;
                case 2: // tv: screen on a foot
                    path.addRoundRect(3, 4, 21, 16, 2f, 2f, Path.Direction.CW);
                    path.moveTo(8, 20); path.lineTo(16, 20); path.moveTo(12, 16); path.lineTo(12, 20);
                    break;
                case 4: // library: two books and a leaning one (Spotify-like)
                    path.moveTo(5, 4); path.lineTo(5, 20); path.moveTo(10, 4); path.lineTo(10, 20);
                    path.moveTo(14, 5); path.lineTo(19, 19.5f);
                    break;
                default: // note
                    path.moveTo(9, 17); path.lineTo(9, 5); path.lineTo(19, 3); path.lineTo(19, 15);
                    path.addCircle(7, 17, 2.2f, Path.Direction.CW);
                    path.addCircle(17, 15, 2.2f, Path.Direction.CW);
                    break;
            }
            c.save();
            c.scale(s, s);
            c.drawPath(path, p);
            c.restore();
        }
    }
}
