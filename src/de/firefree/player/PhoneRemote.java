package de.firefree.player;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phone as remote control of another device (the Fire TV) through Jellyfin's session API: the picker "Abspielen auf ..." and the remote
 * page (title and picture of what runs there, play/pause, -10/+10 s, draggable position, stop, audio and subtitle track, volume of the
 * TV). The session is polled once a second while the page is visible; the position between polls is interpolated.
 */
final class PhoneRemote extends Screen {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService PICK = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-cast"); t.setDaemon(true); return t; });

    // ------------------------------------------------------------------ picker
    static final String NO_TV = "Fernseher nicht erreichbar – ist Fire Free auf dem Fernseher installiert und der Fernseher an?";

    static final class Dev {
        String id, deviceId, name, client, playing;
    }

    /** Controllable sessions of this user without this device (one per device). Blocks. */
    static List<Dev> devices(Jf jf) throws Exception {
        JSONArray a = new JSONArray(jf.http("GET", "/Sessions?ControllableByUserId=" + jf.user(), null, 6000));
        List<Dev> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || jf.deviceId.equals(o.optString("DeviceId")) || !o.optBoolean("SupportsRemoteControl", true)) continue;
            String did = o.optString("DeviceId");
            boolean dup = false;
            for (Dev d : out) if (d.deviceId.equals(did)) dup = true;
            if (dup || o.optString("Id").isEmpty()) continue;
            Dev d = new Dev();
            d.id = o.optString("Id");
            d.deviceId = did;
            d.name = o.optString("DeviceName", "Gerät");
            d.client = o.optString("Client", "");
            JSONObject np = o.optJSONObject("NowPlayingItem");
            d.playing = np == null ? null : np.optString("Name");
            out.add(d);
        }
        return out;
    }

    /**
     * "Abspielen auf ...": asks for the devices, lets the user pick one, starts `ids` there (from startTicks) and opens the remote page.
     * afterStart runs on the main thread once the page is open (the phone's own player pauses there), may be null.
     */
    private static boolean casting; // main thread only
    static void cast(PhoneActivity a, List<String> ids, long startTicks, Runnable afterStart) { cast(a, ids, startTicks, afterStart, false); }

    /** oneTap: a single other device is started without asking ("Auf Fernseher weiter", Handoff). */
    static void cast(PhoneActivity a, List<String> ids, long startTicks, Runnable afterStart, boolean oneTap) {
        if (ids.isEmpty() || casting) return; // a second tap while the device list loads would open a second picker
        casting = true;
        PhoneTrackMenu.say(a, "Lädt …");
        PICK.execute(() -> {
            try {
                List<Dev> devs = devices(a.jf);
                MAIN.post(() -> {
                    casting = false;
                    if (oneTap && devs.size() == 1) start(a, devs.get(0), ids, startTicks, afterStart); else pick(a, devs, ids, startTicks, afterStart);
                });
            } catch (Exception e) {
                MAIN.post(() -> { casting = false; PhoneTrackMenu.say(a, "Geräte nicht abrufbar"); });
            }
        });
    }

    /** Series: the next episode (the server would expand it, but this way the right episode starts); everything else as it is. */
    static void castItem(PhoneActivity a, Jf.Item it, Jf.Item nextEp) {
        if ("Series".equals(it.type)) {
            if (nextEp != null) { cast(a, one(nextEp.id), nextEp.posTicks, null); return; }
            PICK.execute(() -> {
                String id = it.id;
                long t = 0;
                try {
                    List<Jf.Item> n = Jf.parse(a.jf.nextUp(it.id));
                    if (!n.isEmpty()) { id = n.get(0).id; t = n.get(0).posTicks; }
                } catch (Exception ignored) {}
                final String fid = id;
                final long ft = t;
                MAIN.post(() -> cast(a, one(fid), ft, null));
            });
            return;
        }
        cast(a, one(it.id), it.posTicks, null);
    }

    private static List<String> one(String id) {
        List<String> l = new ArrayList<>();
        l.add(id);
        return l;
    }

    private static void pick(PhoneActivity a, List<Dev> devs, List<String> ids, long startTicks, Runnable afterStart) {
        if (devs.isEmpty()) { PhoneTrackMenu.say(a, NO_TV); return; }
        PhoneSheet s = PhoneSheet.of(a).header(null, "Abspielen auf …", "Gerät wählen");
        for (Dev d : devs) {
            String small = d.playing != null && !d.playing.isEmpty() ? "Läuft: " + d.playing : d.client;
            s.row(PhoneNowIcon.CAST, d.name, small, () -> start(a, d, ids, startTicks, afterStart));
        }
        for (Dev d : devs) if (d.playing != null && !d.playing.isEmpty()) s.row(PhoneNowIcon.CAST, "Von " + d.name + " übernehmen", d.playing, () -> Handoff.pull(a, d.id, d.name));
        s.show();
    }

    private static void start(PhoneActivity a, Dev d, List<String> ids, long startTicks, Runnable afterStart) {
        Handoff.remember(d);
        a.push(new PhoneRemote(a, d.id, d.deviceId, d.name, true));
        if (afterStart != null) afterStart.run();
        final Jf jf = a.jf;
        PICK.execute(() -> {
            try {
                jf.http("POST", "/Sessions/" + d.id + "/Playing?playCommand=PlayNow&itemIds=" + android.text.TextUtils.join(",", ids)
                        + "&startPositionTicks=" + Math.max(0, startTicks), null, 8000);
            } catch (Exception e) {
                MAIN.post(() -> PhoneTrackMenu.say(a, "Starten fehlgeschlagen"));
            }
        });
    }

    // ------------------------------------------------------------------ page
    private final PhoneActivity a;
    private final Jf jf;
    private final String deviceId, deviceName;
    private volatile String sessionId; // read from the command thread too (PH-77)
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-rem-poll"); t.setDaemon(true); return t; });
    private final ExecutorService cmd = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-rem-cmd"); t.setDaemon(true); return t; });
    private final AtomicBoolean polling = new AtomicBoolean();
    private final RoundImage cover;
    private final FrameLayout coverBox;
    private final TextView title, sub, state, tCur, tEnd, btnAudio, btnSub;
    private final SeekBar seek;
    private final Ico prevBtn, nextBtn;
    private final Ico playBtn;
    private final View[] needs;
    private boolean resumed, destroyed, paused, video, gone;
    private String curId = "";
    private long baseMs, durMs, baseAt, guardUntil, pauseGuardUntil;
    private final long openedAt = SystemClock.elapsedRealtime();
    private int audioIdx = -1, subIdx = -1;
    private final List<String[]> audioTracks = new ArrayList<>(), subTracks = new ArrayList<>(); // {index, label}
    private long lastErrToast;

    PhoneRemote(PhoneActivity a, String sessionId, String deviceId, String deviceName, boolean starting) {
        super(a);
        this.a = a;
        this.jf = a.jf;
        this.sessionId = sessionId;
        this.deviceId = deviceId;
        this.deviceName = deviceName;
        setBackgroundColor(Ui.BG);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(P.EDGE), P.top + Ui.dp(P.TOP_GAP), Ui.dp(P.EDGE), P.bottom + Ui.dp(P.S2));
        addView(col, new LayoutParams(-1, -1));

        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Ico back = new Ico(a, Ico.DOWN, 26);
        back.setColor(0xFFE8E8EC);
        PhoneLogin.tap(back, a::back);
        top.addView(back, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        LinearLayout tt = new LinearLayout(a);
        tt.setOrientation(LinearLayout.VERTICAL);
        tt.setGravity(Gravity.CENTER);
        TextView h1 = MusicUi.text(a, "Fernbedienung", 13, 0xFFE8E8EC, Ui.MEDIUM);
        h1.setGravity(Gravity.CENTER);
        TextView h2 = MusicUi.text(a, deviceName, 11, 0x80FFFFFF, Ui.REGULAR);
        h2.setGravity(Gravity.CENTER);
        tt.addView(h1, new LinearLayout.LayoutParams(-1, -2));
        tt.addView(h2, new LinearLayout.LayoutParams(-1, -2));
        top.addView(tt, new LinearLayout.LayoutParams(0, -2, 1f));
        top.addView(new View(a), new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        col.addView(top, new LinearLayout.LayoutParams(-1, Ui.dp(48)));

        coverBox = new FrameLayout(a);
        cover = new RoundImage(a, Ui.dp(14));
        coverBox.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, 0, 1f);
        cl.topMargin = Ui.dp(12);
        cl.bottomMargin = Ui.dp(14);
        col.addView(coverBox, cl);

        title = MusicUi.text(a, starting ? "Wird gestartet …" : "", 24, 0xFFF4F4F6, Ui.BOLD);
        col.addView(title, new LinearLayout.LayoutParams(-1, -2));
        sub = MusicUi.text(a, "", 15, 0xB8FFFFFF, Ui.REGULAR);
        col.addView(sub, new LinearLayout.LayoutParams(-1, -2));
        state = MusicUi.text(a, "", 12, Ui.INK3, Ui.MEDIUM);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = Ui.dp(4);
        col.addView(state, sl);

        seek = new SeekBar(a);
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-1, Ui.dp(28));
        kl.topMargin = Ui.dp(10);
        col.addView(seek, kl);
        LinearLayout times = new LinearLayout(a);
        tCur = MusicUi.text(a, "0:00", 12, Ui.INK3, Ui.MEDIUM);
        tEnd = MusicUi.text(a, "0:00", 12, Ui.INK3, Ui.MEDIUM);
        tEnd.setGravity(Gravity.END);
        times.addView(tCur, new LinearLayout.LayoutParams(0, -2, 1f));
        times.addView(tEnd, new LinearLayout.LayoutParams(0, -2, 1f));
        col.addView(times, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout ctl = new LinearLayout(a);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        Ico rew = new Ico(a, Ico.BACK, 30), prev = new Ico(a, Ico.PREV, 28), next = new Ico(a, Ico.NEXT, 28), fwd = new Ico(a, Ico.FWD, 30);
        rew.setLabel("10");
        fwd.setLabel("10");
        playBtn = new Ico(a, Ico.PAUSE, 28);
        playBtn.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        playBtn.setColor(0xFF000000);
        prevBtn = prev;
        nextBtn = next;
        for (Ico i : new Ico[] {rew, prev, next, fwd}) i.setColor(0xFFF0F0F2);
        PhoneLogin.tap(rew, () -> seekTo(position() - 10_000));
        PhoneLogin.tap(fwd, () -> seekTo(position() + 10_000));
        PhoneLogin.tap(prev, () -> playstate("PreviousTrack"));
        PhoneLogin.tap(next, () -> playstate("NextTrack"));
        PhoneLogin.tap(playBtn, this::togglePlay);
        View[] cells = {rew, prev, playBtn, next, fwd};
        for (View v : cells) {
            FrameLayout cell = new FrameLayout(a);
            int sz = v == playBtn ? 66 : 52;
            cell.addView(v, new FrameLayout.LayoutParams(Ui.dp(sz), Ui.dp(sz), Gravity.CENTER));
            ctl.addView(cell, new LinearLayout.LayoutParams(0, Ui.dp(68), 1f));
        }
        col.addView(ctl, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout jump = new LinearLayout(a);
        jump.setGravity(Gravity.CENTER);
        TextView back30 = pill("−30 s"), fwd30 = pill("+30 s");
        PhoneLogin.tap(back30, () -> seekTo(position() - 30_000));
        PhoneLogin.tap(fwd30, () -> seekTo(position() + 30_000));
        for (TextView t : new TextView[] {back30, fwd30}) {
            LinearLayout.LayoutParams jl = new LinearLayout.LayoutParams(0, Ui.dp(40), 1f);
            jl.leftMargin = jl.rightMargin = Ui.dp(4);
            jump.addView(t, jl);
        }
        LinearLayout.LayoutParams jll = new LinearLayout.LayoutParams(-1, -2);
        jll.topMargin = Ui.dp(4);
        col.addView(jump, jll);

        LinearLayout acts = new LinearLayout(a);
        acts.setGravity(Gravity.CENTER);
        TextView stop = pill("Stopp");
        btnAudio = pill("Ton");
        btnSub = pill("Untertitel");
        PhoneLogin.tap(stop, () -> playstate("Stop"));
        PhoneLogin.tap(btnAudio, this::audioMenu);
        PhoneLogin.tap(btnSub, this::subMenu);
        for (TextView t : new TextView[] {stop, btnAudio, btnSub}) {
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(0, Ui.dp(40), 1f);
            pl.leftMargin = pl.rightMargin = Ui.dp(4);
            acts.addView(t, pl);
        }
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Ui.dp(10);
        col.addView(acts, al);
        TextView pull = pill("Zurück aufs Handy");
        PhoneLogin.tap(pull, () -> { Handoff.forget(); Handoff.pull(a, sessionId, deviceName); });
        LinearLayout.LayoutParams pl2 = new LinearLayout.LayoutParams(-1, Ui.dp(40));
        pl2.topMargin = Ui.dp(8);
        pl2.leftMargin = pl2.rightMargin = Ui.dp(4);
        col.addView(pull, pl2);

        LinearLayout vol = new LinearLayout(a);
        vol.setGravity(Gravity.CENTER_VERTICAL);
        Ico sp = Ico.osd(a, Ico.VOLUME, 22);
        sp.setColor(0xFFB0B0B8);
        vol.addView(sp, new LinearLayout.LayoutParams(Ui.dp(28), Ui.dp(28)));
        TextView vl = MusicUi.text(a, "Lautstärke", 13, Ui.INK3, Ui.MEDIUM);
        LinearLayout.LayoutParams vll = new LinearLayout.LayoutParams(0, -2, 1f);
        vll.leftMargin = Ui.dp(8);
        vol.addView(vl, vll);
        TextView vm = round("−"), vp = round("+"), mute = pill("Stumm");
        PhoneLogin.tap(mute, () -> command("/Sessions/" + sessionId + "/Command/ToggleMute", null));
        hold(vm, "VolumeDown");
        hold(vp, "VolumeUp");
        LinearLayout.LayoutParams mul = new LinearLayout.LayoutParams(Ui.dp(76), Ui.dp(40));
        mul.rightMargin = Ui.dp(10);
        vol.addView(mute, mul);
        vol.addView(vm, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        LinearLayout.LayoutParams vpl = new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44));
        vpl.leftMargin = Ui.dp(10);
        vol.addView(vp, vpl);
        LinearLayout.LayoutParams voll = new LinearLayout.LayoutParams(-1, -2);
        voll.topMargin = Ui.dp(12);
        col.addView(vol, voll);

        needs = new View[] {rew, prev, next, fwd, playBtn, stop, pull};
        btnAudio.setVisibility(GONE);
        btnSub.setVisibility(GONE);

        seek.listener = new SeekBar.Listener() {
            @Override public void scrub(float f) { tCur.setText(PlayerLogic.fmt((long) (f * durMs))); }
            @Override public void commit(float f) { if (durMs > 0) seekTo((long) (f * durMs)); }
        };
    }

    private TextView pill(String s) {
        TextView t = Ui.text(a, s, 14, Ui.TEXT, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Glass.panel(20));
        return t;
    }

    private TextView round(String s) {
        TextView t = Ui.text(a, s, 24, Ui.TEXT, Ui.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Glass.circle());
        return t;
    }

    /** Volume button: one step per press, repeating while held. */
    private void hold(View v, String command) {
        final Runnable rep = new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                command("/Sessions/" + sessionId + "/Command/" + command, null);
                ui.postDelayed(this, 220);
            }
        };
        v.setOnTouchListener((x, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x.animate().scaleX(.92f).scaleY(.92f).setDuration(80).start();
                    command("/Sessions/" + sessionId + "/Command/" + command, null);
                    ui.postDelayed(rep, 450);
                    return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                    ui.removeCallbacks(rep);
                    x.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                    return true;
                default: return true;
            }
        });
    }

    // ------------------------------------------------------------------ lifecycle
    @Override boolean handleKey(KeyEvent e) { return false; }

    @Override void resume() {
        resumed = true;
        ui.removeCallbacks(pollTick);
        ui.removeCallbacks(clock);
        ui.post(pollTick);
        ui.post(clock);
    }

    @Override void pause() {
        resumed = false;
        ui.removeCallbacks(pollTick);
        ui.removeCallbacks(clock);
    }

    @Override void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        io.shutdown();
        cmd.shutdown();
    }

    private final Runnable pollTick = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed) return;
            if (polling.compareAndSet(false, true)) io.execute(PhoneRemote.this::poll);
            ui.postDelayed(this, 1000);
        }
    };

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed) return;
            if (!seek.scrubbing()) {
                long p = position();
                seek.set(durMs > 0 ? p / (float) durMs : 0);
                tCur.setText(PlayerLogic.fmt(p));
            }
            ui.postDelayed(this, 250);
        }
    };

    // ------------------------------------------------------------------ state
    private long position() {
        return RemoteLogic.extrapolate(baseMs, baseAt, SystemClock.elapsedRealtime(), paused, durMs);
    }

    private void poll() {
        try {
            JSONArray arr = new JSONArray(jf.http("GET", "/Sessions?ControllableByUserId=" + jf.user(), null, 4000));
            JSONObject found = null, byDev = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (sessionId.equals(o.optString("Id"))) found = o;
                else if (deviceId.equals(o.optString("DeviceId"))) byDev = o;
            }
            final JSONObject se = found != null ? found : byDev;
            ui.post(() -> { if (!destroyed) apply(se); });
        } catch (Exception e) {
            ui.post(() -> { if (!destroyed) { state.setText("Keine Verbindung zum Server"); } });
        } finally {
            polling.set(false);
        }
    }

    private void apply(JSONObject se) {
        gone = se == null;
        if (se == null) {
            state.setText(deviceName + " ist nicht erreichbar. Fire Free dort öffnen.");
            enable(false);
            return;
        }
        sessionId = se.optString("Id", sessionId);
        JSONObject np = se.optJSONObject("NowPlayingItem");
        if (np == null) {
            enable(false);
            boolean starting = SystemClock.elapsedRealtime() - openedAt < 25_000 && curId.isEmpty();
            title.setText(starting ? "Wird gestartet …" : "Es läuft nichts");
            sub.setText("");
            state.setText(deviceName);
            curId = "";
            durMs = 0;
            paused = true;
            return;
        }
        enable(true);
        Jf.Item it = Jf.item(np);
        if (it.id != null && !it.id.equals(curId)) load(it, np);
        JSONObject ps = se.optJSONObject("PlayState");
        if (ps == null) ps = new JSONObject();
        durMs = RemoteLogic.ticksToMs(np.optLong("RunTimeTicks"));
        audioIdx = ps.optInt("AudioStreamIndex", -1);
        subIdx = ps.optInt("SubtitleStreamIndex", -1);
        long now = SystemClock.elapsedRealtime();
        boolean srvPaused = ps.optBoolean("IsPaused");
        if (now > pauseGuardUntil) paused = srvPaused;
        if (now > guardUntil && !seek.scrubbing()) {
            long age = srvPaused ? 0 : Jf.ageMs(se.optString("LastPlaybackCheckIn", ""), System.currentTimeMillis() + Jf.serverSkew);
            baseMs = RemoteLogic.ticksToMs(ps.optLong("PositionTicks")) + age;
            baseAt = now;
        }
        playBtn.setKind(paused ? Ico.PLAY : Ico.PAUSE);
        tEnd.setText(PlayerLogic.fmt(durMs));
        state.setText(deviceName + " · " + (paused ? "Pausiert" : "Wiedergabe"));
    }

    private void enable(boolean on) {
        live = on;
        for (View v : needs) { v.setAlpha(on ? 1f : .35f); v.setEnabled(on); }
    }

    private void load(Jf.Item it, JSONObject np) {
        curId = it.id;
        video = "Video".equals(np.optString("MediaType"));
        title.setText(it.name == null ? "" : it.name);
        int sk = RemoteLogic.showSkip(video) ? VISIBLE : INVISIBLE;
        prevBtn.setVisibility(sk);
        nextBtn.setVisibility(sk);
        String s = "";
        if (it.isEpisode()) s = (it.series == null ? "" : it.series + " · ") + it.episodeLabel(" ");
        else if (it.artist != null && !it.artist.isEmpty()) s = it.artist;
        else if (it.year > 0) s = String.valueOf(it.year);
        sub.setText(s);
        // picture: wide for video, square for music
        int w = getResources().getDisplayMetrics().widthPixels - 2 * Ui.dp(P.EDGE);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) cover.getLayoutParams();
        if (video) { lp.width = -1; lp.height = Math.round(w * 9f / 16f); lp.gravity = Gravity.CENTER; Img.into(cover, Jf.landscape(it, 900)); }
        else { int sz = Math.min(w, coverBox.getHeight() > 0 ? coverBox.getHeight() : w); lp.width = sz; lp.height = sz; lp.gravity = Gravity.CENTER; Img.into(cover, Jf.poster(it, 900)); }
        cover.setLayoutParams(lp);
        audioTracks.clear();
        subTracks.clear();
        btnAudio.setVisibility(GONE);
        btnSub.setVisibility(GONE);
        if (!video) return;
        final String id = it.id;
        io.execute(() -> {
            try {
                JSONArray st = np.optJSONArray("MediaStreams");
                if (st == null) {
                    JSONArray items = new JSONObject(jf.detail(id)).optJSONArray("Items");
                    if (items != null && items.length() > 0) st = items.getJSONObject(0).optJSONArray("MediaStreams");
                }
                if (st == null) return;
                final List<String[]> au = new ArrayList<>(), su = new ArrayList<>();
                for (int i = 0; i < st.length(); i++) {
                    JSONObject m = st.optJSONObject(i);
                    if (m == null) continue;
                    String type = m.optString("Type"), label = m.optString("DisplayTitle", "");
                    if (label.isEmpty()) label = PlayerLogic.langName(m.optString("Language")) + " " + m.optString("Codec").toUpperCase();
                    String[] row = {String.valueOf(m.optInt("Index")), label};
                    if (type.equals("Audio")) au.add(row); else if (type.equals("Subtitle")) su.add(row);
                }
                ui.post(() -> {
                    if (destroyed || !id.equals(curId)) return;
                    audioTracks.addAll(au);
                    subTracks.addAll(su);
                    btnAudio.setVisibility(RemoteLogic.showAudio(au.size()) ? VISIBLE : GONE);
                    btnSub.setVisibility(RemoteLogic.showSubs(video, su.size()) ? VISIBLE : GONE);
                });
            } catch (Exception ignored) {}
        });
    }

    // ------------------------------------------------------------------ commands
    private boolean live = true; // false = nothing is playing on the device: no commands
    private void command(String path, String body) {
        if (!live) return;
        if (gone && body == null && path.contains("/Command/")) { /* still try: the page may be behind by a second */ }
        cmd.execute(() -> {
            try { jf.http("POST", path, body, 6000); }
            catch (Exception e) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastErrToast > 4000) { lastErrToast = now; ui.post(() -> { if (!destroyed) PhoneTrackMenu.say(a, "Befehl fehlgeschlagen"); }); }
            }
        });
    }

    private void playstate(String c) { command("/Sessions/" + sessionId + "/Playing/" + c, null); }

    private void togglePlay() {
        long now = SystemClock.elapsedRealtime();
        long p = position();
        paused = !paused;
        baseMs = p;
        baseAt = now;
        pauseGuardUntil = now + 2500;
        playBtn.setKind(paused ? Ico.PLAY : Ico.PAUSE);
        playstate(paused ? "Pause" : "Unpause");
    }

    private void seekTo(long ms) {
        ms = RemoteLogic.clampSeek(ms, durMs);
        baseMs = ms;
        baseAt = SystemClock.elapsedRealtime();
        guardUntil = baseAt + 2500;
        seek.set(durMs > 0 ? ms / (float) durMs : 0);
        tCur.setText(PlayerLogic.fmt(ms));
        command("/Sessions/" + sessionId + "/Playing/Seek?seekPositionTicks=" + RemoteLogic.msToTicks(ms), null);
    }

    private void setTrack(String name, int index) {
        try {
            command("/Sessions/" + sessionId + "/Command", new JSONObject().put("Name", name).put("Arguments", new JSONObject().put("Index", String.valueOf(index))).toString());
        } catch (Exception ignored) {}
    }

    private void audioMenu() {
        PhoneSheet s = PhoneSheet.of(a).header(null, "Ton", deviceName);
        for (String[] t : audioTracks) {
            int idx = Integer.parseInt(t[0]);
            s.row(-1, t[1], null, () -> { audioIdx = idx; setTrack("SetAudioStreamIndex", idx); }).checked(idx == audioIdx);
        }
        s.show();
    }

    private void subMenu() {
        PhoneSheet s = PhoneSheet.of(a).header(null, "Untertitel", deviceName);
        s.row(-1, "Aus", null, () -> { subIdx = -1; setTrack("SetSubtitleStreamIndex", -1); }).checked(subIdx < 0);
        for (String[] t : subTracks) {
            int idx = Integer.parseInt(t[0]);
            s.row(-1, t[1], null, () -> { subIdx = idx; setTrack("SetSubtitleStreamIndex", idx); }).checked(idx == subIdx);
        }
        s.show();
    }

    // ------------------------------------------------------------------ mini entry
    /**
     * Small pill above the mini player while the TV session we handed something to still plays it: "Fernbedienung · name", tap opens the
     * remote page again. Polls /Sessions every 5 s while the phone page is in front; PhoneActivity decides where it sits.
     */
    static final class Chip extends FrameLayout {
        static final int H = 44;
        private final PhoneActivity a;
        private final TextView t1, t2;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final AtomicBoolean busy = new AtomicBoolean();
        private boolean active, on;

        Chip(PhoneActivity a) {
            super(a);
            this.a = a;
            setVisibility(GONE);
            setBackground(Glass.pill(H));
            setClickable(true);
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(LinearLayout.VERTICAL);
            tx.setGravity(Gravity.CENTER_VERTICAL);
            t1 = MusicUi.text(a, "Fernbedienung", 11, Ui.TEXT2, Ui.REGULAR);
            t2 = MusicUi.text(a, "", 13, Ui.TEXT, Ui.MEDIUM);
            tx.addView(t1, new LinearLayout.LayoutParams(-1, -2));
            tx.addView(t2, new LinearLayout.LayoutParams(-1, -2));
            tx.setPadding(Ui.dp(18), 0, Ui.dp(18), 0);
            addView(tx, new LayoutParams(-1, -1));
            setOnClickListener(v -> {
                PhoneRemote.Dev d = Handoff.last();
                if (d != null) a.push(new PhoneRemote(a, d.id, d.deviceId, d.name, false));
            });
        }

        boolean active() { return active; }

        /** Phone page in front (true) or away (false). */
        void run(boolean front) {
            on = front;
            ui.removeCallbacks(tick);
            if (front) ui.post(tick);
        }

        private final Runnable tick = new Runnable() {
            @Override public void run() {
                if (!on) return;
                final PhoneRemote.Dev d = Handoff.last();
                if (d == null) set(false, null);
                else if (busy.compareAndSet(false, true)) new Thread(() -> poll(d), "ff-rem-chip").start();
                ui.postDelayed(this, 5000);
            }
        };

        private void poll(PhoneRemote.Dev d) {
            String name = null;
            boolean ok = false;
            try {
                JSONArray arr = new JSONArray(a.jf.http("GET", "/Sessions?ControllableByUserId=" + a.jf.user(), null, 4000));
                ok = true;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null || !d.deviceId.equals(o.optString("DeviceId"))) continue;
                    JSONObject np = o.optJSONObject("NowPlayingItem");
                    if (np != null) name = np.optString("Name");
                    break;
                }
            } catch (Exception ignored) { /* offline: keep what is shown */ } finally { busy.set(false); }
            final String n = name;
            final boolean fok = ok;
            ui.post(() -> {
                if (!fok) return;
                boolean act = RemoteLogic.entryActive(true, n != null, Handoff.sinceHandoff());
                if (!act && n == null) Handoff.forget();
                set(act, n == null ? d.name : n);
            });
        }

        private void set(boolean act, String text) {
            if (text != null) t2.setText(text);
            if (act != active) { active = act; a.miniChanged(); }
        }
    }

    // ------------------------------------------------------------------ position bar
    private static final class SeekBar extends View {
        interface Listener { void scrub(float f); void commit(float f); }
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;
        private boolean scrub;
        Listener listener;

        SeekBar(android.content.Context c) { super(c); }

        boolean scrubbing() { return scrub; }
        void set(float f) { f = Math.max(0, Math.min(1, f)); if (Math.abs(f - frac) < .0003f) return; frac = f; invalidate(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: getParent().requestDisallowInterceptTouchEvent(true); scrub = true; move(e); return true;
                case MotionEvent.ACTION_MOVE: move(e); return true;
                case MotionEvent.ACTION_UP: move(e); scrub = false; if (listener != null) listener.commit(frac); return true;
                case MotionEvent.ACTION_CANCEL: scrub = false; return true;
                default: return super.onTouchEvent(e);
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
}
