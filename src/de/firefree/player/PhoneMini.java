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

/**
 * Floating mini player above the tab bar (preview `.mp`): dark rounded bar, cover 40, title + artist, white play/pause circle,
 * thin progress line at the bottom. Tap or swipe up opens "Läuft gerade"; swipe left / right = next / previous track (cover and title slide along). PhoneActivity owns the visibility; this class only
 * says whether something is loaded (active()) and calls a.miniChanged() when that flips.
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

    PhoneMini(PhoneActivity a) {
        super(a);
        this.a = a;
        ap = AudioPlayer.get(a, a.jf);
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        setVisibility(GONE);
        setBackground(Glass.pill(P.MINI_H)); // same glass pill as the tab bar under it
        setClickable(true);
        setOnClickListener(v -> a.openNowPlaying());
        setOnLongClickListener(v -> {
            AudioPlayer.Track t = ap.current();
            if (t == null) return true;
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
        tl.leftMargin = Ui.dp(12);
        row.addView(tx, tl);
        play = new Ico(a, Ico.PAUSE, 18);
        play.setBackground(Ui.oval(0xFFFFFFFF, 0, 0));
        play.setColor(0xFF000000);
        PhoneNowPlaying.tap(play, ap::toggle);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(Ui.dp(38), Ui.dp(38));
        pl.leftMargin = Ui.dp(10);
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
    boolean active() { return active; }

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
        if ((what & AudioPlayer.TRACK) != 0) bind();
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
        sync(true);
    }

    private void sync(boolean notify) {
        boolean now = ap.hasTrack();
        if (now != active) { active = now; if (notify) a.miniChanged(); }
        schedule();
    }

    private void bind() {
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
            bar.set(d > 0 ? (float) ap.positionMs() / d : 0);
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
            a.openNowPlaying();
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
            if (cur != null && cur.isBook()) chapter(cur, forward); // audiobooks: next / previous chapter
            else if (forward) ap.next(); else ap.prevTrack();
            slide(-dir * w, 0f);
            cover.animate().translationX(0).alpha(1f).setDuration(200).start();
            tx.animate().translationX(0).alpha(1f).setDuration(200).withEndAction(() -> skipping = false).start();
        }).start();
    }
}
