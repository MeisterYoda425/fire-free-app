package de.firefree.player;

import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Floating mini player above the tab bar (preview `.mp`): dark rounded bar, cover 40, title + artist, white play/pause circle,
 * thin progress line at the bottom. Tap or swipe up opens "Läuft gerade" (in TV mode: the remote page); swipe left / right = next / previous track (cover and title slide along). PhoneActivity owns the visibility; this class only
 * says whether something is loaded (active()) and calls a.miniChanged() when that flips.
 * TV mode: after a hand-off ("Auf Fernseher weiter") the mini shows what the TV session plays and is its remote (play/pause, swipe = next /
 * previous for music, tap = remote page). The local AudioPlayer is never touched then; it ends when the session is idle, the user went back
 * to the phone or the phone plays itself again.
 */
final class PhoneMini extends FrameLayout implements AudioPlayer.Listener {
    final PhoneActivity a;
    private final AudioPlayer ap;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final RoundImage cover;
    private final TextView title, artist;
    private final LinearLayout tx;
    private final Ico play;
    private final MusicUi.Bar bar;
    private boolean active, destroyed, ticking;
    private String shown = "";
    private float downY, downX;
    private boolean hDrag;
    private android.view.VelocityTracker vt;
    private final int slop;
    // TV mode (see class comment)
    private PhoneRemote.Dev tvDev;
    private boolean tvOn, tvPaused, tvVideo, front;
    private String tvKey = "", tvTitle = "", tvSub = "";
    private Jf.Item tvItem;
    private long tvBase, tvAt, tvDur, tvGuard;
    private final java.util.concurrent.atomic.AtomicBoolean busy = new java.util.concurrent.atomic.AtomicBoolean();

    PhoneMini(PhoneActivity a) {
        super(a);
        this.a = a;
        ap = AudioPlayer.get(a, a.jf);
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        setVisibility(GONE);
        setBackground(Glass.dock(P.MINI_H)); // same glass pill as the tab bar under it
        setClickable(true);
        setOnClickListener(v -> open());
        setOnLongClickListener(v -> {
            AudioPlayer.Track t = ap.current();
            if (t == null || tv()) return true;
            PhoneSheet s = PhoneSheet.of(a).header(t.isExternal() ? null : t.it, t.title, t.artist.isEmpty() ? t.album : t.artist);
            s.row(PhoneNowIcon.CLOSE, "Wiedergabe beenden", null, () -> { ap.stop(); sync(true); });
            s.show();
            return true;
        });

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(P.S1), 0, Ui.dp(P.S1), 0);
        addView(row, new LayoutParams(-1, -1));
        cover = new RoundImage(a, Ui.dp(20)); // round cover: follows the pill's curve
        row.addView(cover, new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(40)));
        tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        title = MusicUi.text(a, "", 13, Ui.TEXT, Ui.MEDIUM);
        artist = MusicUi.text(a, "", 12, Ui.TEXT2, Ui.REGULAR);
        tx.addView(title, new LinearLayout.LayoutParams(-1, -2));
        tx.addView(artist, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(P.GAP);
        row.addView(tx, tl);
        play = new Ico(a, Ico.PAUSE, 18);
        play.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        play.setColor(0xFF000000);
        PhoneNowPlaying.tap(play, () -> { if (tv()) tvToggle(); else ap.toggle(); });
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(Ui.dp(38), Ui.dp(38));
        pl.leftMargin = Ui.dp(P.GAP);
        row.addView(play, pl);

        bar = new MusicUi.Bar(a);
        bar.color(0xE6E4A0D6);
        LayoutParams bl = new LayoutParams(-1, Ui.dp(2), Gravity.BOTTOM);
        bl.leftMargin = bl.rightMargin = Ui.dp(P.MINI_H / 2); // inside the straight part of the pill
        addView(bar, bl);

        active = ap.hasTrack();
        ap.addListener(this);
        bind();
    }

    /** Something is loaded in the AudioPlayer (playing or paused). */
    boolean active() { return active || tvOn; }

    /** Re-read the player state (activity resumed). Calls a.miniChanged() when active() changes. */
    void refresh() {
        bind();
        sync(true);
    }

    void destroy() {
        destroyed = true;
        ap.removeListener(this);
        ui.removeCallbacksAndMessages(null);
    }

    @Override public void changed(int what) {
        if (destroyed) return;
        bind(); // also switches between local and TV mode when the phone starts / stops playing
        sync(true);
    }

    private void sync(boolean notify) {
        boolean now = ap.hasTrack();
        if (now != active) { active = now; if (notify) a.miniChanged(); }
        schedule();
    }

    private boolean tv() { return RemoteLogic.miniTv(tvOn, ap.wantsPlay()); }

    private void open() {
        if (tv()) a.openRemote(tvDev); else a.openNowPlaying();
    }

    private void bind() {
        if (tv()) {
            title.setText(tvTitle);
            artist.setText(tvSub);
            play.setKind(tvPaused ? Ico.PLAY : Ico.PAUSE);
            String k = "tv\n" + tvKey;
            if (!k.equals(shown)) {
                shown = k;
                bar.color(0xE6E4A0D6);
                if (tvItem != null) Img.into(cover, Jf.poster(tvItem, 80));
            }
            return;
        }
        AudioPlayer.Track t = ap.current();
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
        if (t == null) { shown = ""; return; }
        String key = t.id() + '\n' + t.title; // radio: the song changes under the same station id
        if (key.equals(shown)) return;
        shown = key;
        title.setText(t.title);
        artist.setText(t.artist.isEmpty() ? t.album : t.artist);
        Jf.Pic pic = MusicUi.pic(t.it, 40);
        PhoneNowPlaying.art(cover, t, pic);
        String url = t.isExternal() ? t.imageUrl : pic.url;
        if (url != null && !url.isEmpty()) Img.get(a, url, bm -> { if (bm != null && !destroyed && key.equals(shown)) bar.color(MusicUi.light(MusicUi.accent(bm))); });
    }

    // ------------------------------------------------------------------ progress line (only while on screen)
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            ticking = false;
            if (destroyed || !isShown()) return;
            long d = ap.durationMs();
            if (tv()) bar.set(tvDur > 0 ? (float) tvPos() / tvDur : 0);
            else bar.set(d > 0 ? (float) ap.positionMs() / d : 0);
            schedule();
        }
    };

    private void schedule() {
        if (ticking || destroyed || !isShown()) return;
        ticking = true;
        ui.postDelayed(tick, 400);
    }

    @Override protected void onVisibilityChanged(View v, int vis) { super.onVisibilityChanged(v, vis); if (vis == VISIBLE) schedule(); }
    @Override public void onWindowVisibilityChanged(int vis) { super.onWindowVisibilityChanged(vis); if (vis == VISIBLE) schedule(); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); schedule(); }

    // ------------------------------------------------------------------ swipe up opens the player, swipe sideways skips
    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); hDrag = false; }
        else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float dx = e.getX() - downX, dy = e.getY() - downY;
            if (-dy > slop * 2 && -dy > Math.abs(dx)) return true;
            if (Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy) * 1.5f && canSkip()) {
                hDrag = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
        }
        return false;
    }

    /** Cover and title follow the finger and fade; the play button and the progress line stay. */
    private void slide(float x, float alpha) {
        cover.setTranslationX(x);
        tx.setTranslationX(x);
        cover.setAlpha(alpha);
        tx.setAlpha(alpha);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (skipping) return true; // a new touch must not cancel the skip animation half way (PH-21)
        int m = e.getActionMasked();
        if (m == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downY = e.getY();
            hDrag = false;
            if (vt != null) vt.recycle();
            vt = android.view.VelocityTracker.obtain();
        }
        if (vt != null) vt.addMovement(e);
        // a touch that started on cover/title (no clickable child) never passes onInterceptTouchEvent again, so detect the drag here too
        if (!hDrag && m == MotionEvent.ACTION_MOVE) {
            float dx0 = e.getX() - downX, dy0 = e.getY() - downY;
            if (Math.abs(dx0) > slop * 2 && Math.abs(dx0) > Math.abs(dy0) * 1.5f && canSkip()) {
                hDrag = true;
                setPressed(false);
                cancelLongPress();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            }
        }
        if (hDrag) {
            float dx = e.getX() - downX;
            if (m == MotionEvent.ACTION_MOVE) {
                cover.animate().cancel();
                tx.animate().cancel();
                slide(dx * .8f, 1f - Math.min(1f, Math.abs(dx) / Math.max(1, getWidth()) * 1.4f));
                return true;
            }
            if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) {
                float vx = 0;
                if (vt != null) { vt.computeCurrentVelocity(1000); vx = vt.getXVelocity(); }
                hDrag = false;
                boolean go = m == MotionEvent.ACTION_UP && (Math.abs(dx) > getWidth() * .22f || Math.abs(vx) > Ui.dp(500));
                if (go) skip(dx != 0 ? dx < 0 : vx < 0);
                else settle();
                return true;
            }
        }
        if (m == MotionEvent.ACTION_UP && downY - e.getY() > Ui.dp(24) && downY - e.getY() > Math.abs(downX - e.getX())) {
            open();
            return true;
        }
        return super.onTouchEvent(e);
    }

    private void settle() {
        cover.animate().translationX(0).alpha(1f).setDuration(180).start();
        tx.animate().translationX(0).alpha(1f).setDuration(180).start();
    }

    /** Next chapter, or back to the start of this chapter (the previous one within its first 3 s), like the book player. */
    private void chapter(AudioPlayer.Track t, boolean forward) {
        java.util.List<BookPlayerLogic.Ch> l = BookPlayerView.chapters(ap);
        long pos = BookPlayerView.bookPos(ap, t);
        int i = BookPlayerLogic.chapterAt(l, pos);
        if (i < 0) return;
        int to = forward ? i + 1 : pos - l.get(i).bookMs < 3000 ? i - 1 : i;
        if (to >= l.size()) return;
        BookPlayerView.jumpTo(ap, l.get(Math.max(0, to)).bookMs);
    }

    /** A single radio station has no next / previous. */
    private boolean canSkip() {
        if (tv()) return !tvVideo && !tvKey.isEmpty();
        AudioPlayer.Track t = ap.current();
        return t == null || !t.isExternal() || ap.q.size() > 1;
    }

    /** Slides the content out, switches the track, slides the new content in from the other side. */
    private boolean skipping;

    private void skip(boolean forward) {
        skipping = true;
        final float w = Math.max(1, getWidth()) * .5f, dir = forward ? -1f : 1f;
        cover.animate().translationX(dir * w).alpha(0f).setDuration(110).start();
        tx.animate().translationX(dir * w).alpha(0f).setDuration(110).withEndAction(() -> {
            if (destroyed) { skipping = false; return; }
            AudioPlayer.Track cur = ap.current();
            if (tv()) tvCmd(forward ? "NextTrack" : "PreviousTrack");
            else if (cur != null && cur.isBook()) chapter(cur, forward); // audiobooks: next / previous chapter
            else if (forward) ap.next(); else ap.prevTrack();
            slide(-dir * w, 0f);
            cover.animate().translationX(0).alpha(1f).setDuration(200).start();
            tx.animate().translationX(0).alpha(1f).setDuration(200).withEndAction(() -> skipping = false).start();
        }).start();
    }

    // ------------------------------------------------------------------ TV mode: polls the session we handed something to
    /** Phone page in front (true) or away (false): only then the session is polled (every 2 s). */
    void run(boolean f) {
        front = f;
        ui.removeCallbacks(tvTick);
        if (f) ui.post(tvTick);
    }

    private final Runnable tvTick = new Runnable() {
        @Override public void run() {
            if (!front || destroyed) return;
            pollNow();
            ui.postDelayed(this, 2000);
        }
    };

    private long lookedAt = -10_000;

    /** d == null: looks for a device where this user started something without the phone. */
    private void pollNow() {
        final PhoneRemote.Dev d = Handoff.last();
        long now = android.os.SystemClock.elapsedRealtime();
        if (d == null) {
            tvApply(null, null);
            if (now - lookedAt < 10_000) return;
        }
        lookedAt = now;
        if (busy.compareAndSet(false, true)) new Thread(() -> tvPoll(d), "ff-mini-tv").start();
    }

    private void tvPoll(PhoneRemote.Dev d) {
        JSONObject se = null;
        boolean ok = false;
        try {
            JSONArray arr = new JSONArray(a.jf.http("GET", "/Sessions?ControllableByUserId=" + a.jf.user(), null, 4000));
            ok = true;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (d != null ? d.deviceId.equals(o.optString("DeviceId")) : o.optJSONObject("NowPlayingItem") != null && o.optBoolean("SupportsRemoteControl")
                        && a.jf.user().equals(o.optString("UserId")) && !a.jf.deviceId.equals(o.optString("DeviceId"))) { se = o; break; }
            }
        } catch (Exception ignored) { /* offline: keep what is shown */ } finally { busy.set(false); }
        final JSONObject fse = se;
        if (d == null && se != null) {
            PhoneRemote.Dev n = new PhoneRemote.Dev();
            n.id = se.optString("Id");
            n.deviceId = se.optString("DeviceId");
            n.name = se.optString("DeviceName", "Gerät");
            ui.post(() -> { if (!destroyed && Handoff.last() == null) { Handoff.remember(n); tvApply(n, fse); } });
        } else if (ok && d != null) ui.post(() -> { if (!destroyed) tvApply(d, fse); });
    }

    /** Takes over the polled session (d == null: nothing remembered any more). */
    private void tvApply(PhoneRemote.Dev d, JSONObject se) {
        JSONObject np = se == null ? null : se.optJSONObject("NowPlayingItem");
        boolean act = d != null && RemoteLogic.entryActive(true, np != null, Handoff.sinceHandoff());
        if (d != null && !act) Handoff.forget();
        boolean was = tvOn;
        tvOn = act;
        if (act) {
            tvDev = d;
            if (se != null && !se.optString("Id").isEmpty()) d.id = se.optString("Id");
            if (np == null) {
                tvKey = "";
                tvItem = null;
                tvTitle = "Wird gestartet …";
                tvSub = RemoteLogic.miniSub(d.name, null);
                tvPaused = true;
                tvDur = 0;
            } else {
                Jf.Item it = Jf.item(np);
                tvVideo = "Video".equals(np.optString("MediaType"));
                tvKey = it.id == null ? "" : it.id;
                tvItem = it;
                tvTitle = it.name == null ? "" : it.name;
                String s = "";
                if (it.isEpisode()) s = (it.series == null ? "" : it.series + " · ") + it.episodeLabel(" ");
                else if (it.artist != null && !it.artist.isEmpty()) s = it.artist;
                tvSub = RemoteLogic.miniSub(d.name, s);
                JSONObject ps = se.optJSONObject("PlayState");
                if (ps == null) ps = new JSONObject();
                tvDur = RemoteLogic.ticksToMs(np.optLong("RunTimeTicks"));
                long now = android.os.SystemClock.elapsedRealtime();
                if (now > tvGuard) {
                    tvPaused = ps.optBoolean("IsPaused");
                    long age = tvPaused ? 0 : Jf.ageMs(se.optString("LastPlaybackCheckIn", ""), System.currentTimeMillis() + Jf.serverSkew);
                    tvBase = RemoteLogic.ticksToMs(ps.optLong("PositionTicks")) + age;
                    tvAt = now;
                }
            }
        }
        if (was != tvOn) { shown = ""; a.miniChanged(); }
        bind();
        schedule();
    }

    private long tvPos() { return RemoteLogic.extrapolate(tvBase, tvAt, android.os.SystemClock.elapsedRealtime(), tvPaused, tvDur); }

    private void tvToggle() {
        if (tvKey.isEmpty()) return; // still starting: nothing to pause yet
        long now = android.os.SystemClock.elapsedRealtime();
        tvBase = tvPos();
        tvAt = now;
        tvPaused = !tvPaused;
        tvGuard = now + 2500;
        play.setKind(tvPaused ? Ico.PLAY : Ico.PAUSE);
        tvCmd(tvPaused ? "Pause" : "Unpause");
    }

    /** Playstate command to the TV session (same calls as the remote page), then a quick re-poll for the new title. */
    private void tvCmd(String c) {
        final PhoneRemote.Dev d = tvDev;
        if (d == null) return;
        new Thread(() -> {
            try { a.jf.http("POST", "/Sessions/" + d.id + "/Playing/" + c, null, 6000); }
            catch (Exception e) { ui.post(() -> { if (!destroyed) PhoneTrackMenu.say(a, "Befehl fehlgeschlagen"); }); return; }
            ui.postDelayed(this::pollNow, 700);
        }, "ff-mini-cmd").start();
    }
}
