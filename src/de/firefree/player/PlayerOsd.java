package de.firefree.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.function.IntFunction;

/**
 * On-screen display of the player, laid out like Netflix / Apple TV: back button top left; at the bottom the title block
 * (title, episode, "Endet um"), a thick seek bar (thicker while focused or touched, buffer area, chapter gaps, round thumb, a big
 * preview picture above the thumb while scrubbing) with the time left and the time that remains right, and one row of glass
 * buttons: play/pause, -10 / +10 | Folgen, Audio & Untertitel, Geschwindigkeit, Mehr. Menus open as glass panels above the row;
 * "Audio & Untertitel" has two columns. Keys are not routed through Android focus: the activity calls key().
 */
final class PlayerOsd {
    // panel kinds (Host.menu)
    static final int CHAPTERS = 0, SUBTITLES = 1, AUDIO = 2, SPEED = 3, QUALITY = 4, VOLUME = 5, MORE = 6, EPISODES = 7, SLEEP = 8, SUBSTYLE = 9, INFO = 10;
    /** The combined "Audio & Untertitel" panel uses kind SUBTITLES. */
    static final int AV = SUBTITLES;
    static final int HIDE_MS = 4000, FADE_MS = 160, SIDE = Dim.EDGE;
    private static final int ZONE_BAR = 0, ZONE_TIMELINE = 1, ZONE_TOP = 2;
    private static final int B_PLAY = 0, B_REW = 1, B_FWD = 2, B_NEXT = 3, B_EPIS = 4, B_AV = 5, B_SPEED = 6, B_MORE = 7, NB = 8;

    interface Host {
        void playPause();
        void seekBy(long ms);
        int jumpSec();
        void next();
        void menu(int kind);
        void toggleFill();
        void exit();
        void osdVisible(boolean shown);
        /** Touch scrubbing of the timeline: f = 0..1 position, done = finger lifted; f < 0 = cancelled. */
        void scrub(float f, boolean done);
        /** TV: left/right on the seek bar (dir -1/+1, key repeat count): moves the scrub position, the preview follows. */
        void scrubKey(int dir, int repeat);
        /** TV: OK on the seek bar. True if a scrub position was waiting and is now applied (else OK = play/pause). */
        boolean commitScrub();
        /** TV: OK on the bar/timeline presses a visible "skip intro" / next-episode card first. True if it did. */
        boolean skipIfVisible();
    }

    /** One line of a menu panel. */
    static final class Row {
        String label, small, thumb;
        java.util.function.Consumer<Trickplay.Sink> still; // brings the picture when there is no thumb address
        boolean on, separator, keepOpen, slider;
        Runnable act;
        IntFunction<String> timing; // non-null: a "- value +" row, left/right change it and return the new value text

        static Row item(String label, String small, boolean on, Runnable act) {
            Row r = new Row(); r.label = label; r.small = small; r.on = on; r.act = act; return r;
        }
        static Row sep() { Row r = new Row(); r.separator = true; return r; }
    }

    /** One column of a panel. */
    private static final class Col {
        final List<Row> rows = new ArrayList<>();
        final List<View> views = new ArrayList<>();
        ScrollView scroll;
        int sel;
    }

    /** A bar button: glass circle (icon) or glass pill (icon + label). */
    private static final class Btn {
        FrameLayout v;
        Ico icon;
        TextView label;
        Drawable idle, focus;
        boolean visible = true;
        int state = -1;
    }

    final FrameLayout view;
    private final Context ctx;
    private final boolean touch; // phone: taps, drags, no focus rings; the TV path never sets a listener
    private FrameLayout.LayoutParams lTop, lBottom, lPanel;
    private final Host host;
    private final Handler ui = new Handler();
    private final TextView title, sub, ends, cur, end;
    private final Track track;
    private final View back;
    private final LinearLayout bottom, info, seekRow;
    private final Btn[] btn = new Btn[NB];
    private final FrameLayout panelBox, preview;
    private final ImageView previewPic;
    private final TextView previewTime;
    private LinearLayout panel;
    private final List<Col> cols = new ArrayList<>();
    private int colSel, panelKind = -1, zone = ZONE_TIMELINE, barSel;
    private boolean shown, paused, hasEpisodes, holdOpen;
    private String curText = "", endText = "", endsText = "";

    PlayerOsd(Context c, Host h) {
        ctx = c;
        host = h;
        touch = !PhoneActivity.isTv(c);
        view = new FrameLayout(c);
        view.setAlpha(0f);
        view.setVisibility(View.GONE);

        View top = new View(c); // strips: black fading to nothing, no other full-screen layer
        top.setBackground(Ui.fade(GradientDrawable.Orientation.TOP_BOTTOM, 0x99000000, 0x00000000));
        view.addView(top, new FrameLayout.LayoutParams(-1, Ui.dp(Dim.OSD_SHADE_TOP), Gravity.TOP));
        View bot = new View(c);
        bot.setBackground(Ui.fade(GradientDrawable.Orientation.BOTTOM_TOP, 0xF0000000, 0xA0000000, 0x00000000));
        view.addView(bot, new FrameLayout.LayoutParams(-1, Ui.dp(Dim.OSD_SHADE_BOTTOM + Dim.S4), Gravity.BOTTOM));

        // top left: round glass back button
        back = new FrameLayout(c);
        ((FrameLayout) back).addView(Ico.osd(c, Ico.LEFT, Dim.ICON), new FrameLayout.LayoutParams(-1, -1));
        back.setBackground(Glass.circle());
        lTop = new FrameLayout.LayoutParams(Ui.dp(Dim.CTRL), Ui.dp(Dim.CTRL), Gravity.TOP | Gravity.START);
        lTop.setMargins(Ui.dp(SIDE), Ui.dp(Dim.S3), 0, 0);
        view.addView(back, lTop);

        bottom = new LinearLayout(c);
        bottom.setOrientation(LinearLayout.VERTICAL);

        // title block: title, "S1:E7 - Folgentitel" | "Endet um 22:14"
        info = new LinearLayout(c);
        info.setGravity(Gravity.BOTTOM);
        LinearLayout tx = new LinearLayout(c);
        tx.setOrientation(LinearLayout.VERTICAL);
        title = Ui.text(c, "", Dim.T_EPISODE - 4, 0xFFFFFFFF, Ui.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub = Ui.text(c, "", Dim.T_BODY, 0xFFD0D0D6, Ui.MEDIUM);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.addView(title, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams ls = new LinearLayout.LayoutParams(-1, -2);
        ls.topMargin = Ui.dp(Dim.NUDGE);
        tx.addView(sub, ls);
        info.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        ends = Ui.text(c, "", Dim.T_META, 0xFFB8B8BE, Ui.MEDIUM);
        LinearLayout.LayoutParams le = new LinearLayout.LayoutParams(-2, -2);
        le.leftMargin = Ui.dp(Dim.S2);
        info.addView(ends, le);
        bottom.addView(info, new LinearLayout.LayoutParams(-1, -2));

        // seek bar: time | thick bar | remaining
        seekRow = new LinearLayout(c);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        cur = Ui.text(c, "0:00", Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        track = new Track(c);
        end = Ui.text(c, "", Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        end.setGravity(Gravity.END);
        cur.setGravity(Gravity.START);
        cur.setFontFeatureSettings("tnum"); // equal-width digits: the bar does not wobble every second
        end.setFontFeatureSettings("tnum");
        // both times hug the bar with the same gap (fixed-width boxes left a wide hole after "0:03" but none before "-1:46:52")
        seekRow.addView(cur, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams lk = new LinearLayout.LayoutParams(0, Ui.dp(touch ? Dim.CTRL + Dim.S1 : Dim.S3), 1f); // phone: a finger-high touch strip
        lk.setMargins(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), 0); // + the 9 dp knob inset inside the bar
        seekRow.addView(track, lk);
        seekRow.addView(end, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams lsr = new LinearLayout.LayoutParams(-1, -2);
        lsr.topMargin = Ui.dp(touch ? 0 : Dim.S1);
        bottom.addView(seekRow, lsr);

        // button row: play/pause, -10, +10 | Folgen, Audio & Untertitel, Geschwindigkeit, Mehr
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        btn[B_PLAY] = circle(Ico.OSD_PAUSE);
        btn[B_REW] = circle(Ico.REW);
        btn[B_FWD] = circle(Ico.FWD10);
        if (host.jumpSec() != 10) for (int i : new int[] {B_REW, B_FWD}) btn[i].icon.setLabel(String.valueOf(host.jumpSec()));
        btn[B_NEXT] = circle(Ico.NEXT);
        btn[B_NEXT].v.setContentDescription("Nächstes");
        btn[B_EPIS] = pill(Ico.EPISODES, "Folgen");
        btn[B_AV] = pill(Ico.CC, "Audio & Untertitel");
        btn[B_SPEED] = pill(Ico.SPEED, "Geschwindigkeit");
        btn[B_MORE] = pill(Ico.MORE, "Mehr");
        for (int i = 0; i < NB; i++) {
            if (i == B_EPIS) bar.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
            LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(i <= B_NEXT ? Ui.dp(Dim.CTRL) : -2, Ui.dp(Dim.CTRL));
            if (i != 0 && i != B_EPIS) lb.leftMargin = Ui.dp(Dim.S1);
            bar.addView(btn[i].v, lb);
        }
        setNext(false);
        btn[B_EPIS].visible = false;
        btn[B_EPIS].v.setVisibility(View.GONE);
        LinearLayout.LayoutParams lbar = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTRL));
        lbar.topMargin = Ui.dp(touch ? 0 : Dim.S2);
        bottom.addView(bar, lbar);
        lBottom = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lBottom.setMargins(Ui.dp(SIDE), 0, Ui.dp(SIDE), Ui.dp(Dim.S3));
        view.addView(bottom, lBottom);

        // scrub preview: picture with a white rim, time and chapter under it; placed over the thumb by previewAt()
        preview = new FrameLayout(c);
        preview.setVisibility(View.GONE);
        LinearLayout pv = new LinearLayout(c);
        pv.setOrientation(LinearLayout.VERTICAL);
        pv.setGravity(Gravity.CENTER_HORIZONTAL);
        previewPic = new ImageView(c);
        previewPic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        previewPic.setBackgroundColor(0xFF1C1C1E);
        previewPic.setClipToOutline(true);
        previewPic.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View vv, Outline o) { o.setRoundRect(0, 0, vv.getWidth(), vv.getHeight(), Ui.dp(Dim.R_SMALL)); }
        });
        previewPic.setForeground(Ui.box(0, Dim.R_SMALL, 0xE6FFFFFF, Ui.dp(Dim.RING)));
        pv.addView(previewPic, new LinearLayout.LayoutParams(Ui.dp(PREV_W()), Ui.dp(PREV_W() * 9 / 16)));
        previewTime = Ui.text(c, "", Dim.T_BODY, 0xFFFFFFFF, Ui.BOLD);
        previewTime.setGravity(Gravity.CENTER);
        previewTime.setShadowLayer(Ui.dp(3), 0, Ui.dp(1), 0xFF000000);
        previewTime.setSingleLine(true);
        previewTime.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lpt = new LinearLayout.LayoutParams(Ui.dp(PREV_W()), -2);
        lpt.topMargin = Ui.dp(Dim.S0);
        pv.addView(previewTime, lpt);
        preview.addView(pv, new FrameLayout.LayoutParams(-2, -2));
        view.addView(preview, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));

        panelBox = new FrameLayout(c);
        panelBox.setVisibility(View.GONE);
        lPanel = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        lPanel.setMargins(0, 0, Ui.dp(SIDE), Ui.dp(Dim.S3 + Dim.CTRL + Dim.S2));
        view.addView(panelBox, lPanel);
        if (touch) wireTouch();
        refresh();
    }

    private int PREV_W() { return touch ? 200 : 256; }

    private Btn circle(int icon) {
        Btn b = new Btn();
        b.v = new FrameLayout(ctx);
        b.icon = Ico.osd(ctx, icon, Dim.ICON_CTA);
        b.v.addView(b.icon, new FrameLayout.LayoutParams(-1, -1));
        b.idle = Glass.circle();
        b.focus = Ui.oval(0xFFFFFFFF, 0, 0);
        return b;
    }

    private Btn pill(int icon, String label) {
        Btn b = new Btn();
        b.v = new FrameLayout(ctx);
        LinearLayout l = new LinearLayout(ctx);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S2), 0);
        b.icon = Ico.osd(ctx, icon, Dim.ICON);
        l.addView(b.icon, new LinearLayout.LayoutParams(Ui.dp(Dim.ICON + 2), Ui.dp(Dim.ICON + 2)));
        b.label = Ui.text(ctx, label, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-2, -2);
        ll.leftMargin = Ui.dp(Dim.S0 + 2);
        l.addView(b.label, ll);
        b.v.addView(l, new FrameLayout.LayoutParams(-2, -1));
        b.idle = Glass.pill(Dim.CTRL);
        b.focus = Ui.box(0xFFFFFFFF, Dim.CTRL / 2f, 0, 0);
        return b;
    }

    // ---- touch (phone only)
    /** Display cutout / system bar insets in px: the OSD edges keep at least the normal margin and clear the cutout. */
    void setInsets(int l, int t, int r, int b) {
        lTop.leftMargin = Math.max(Ui.dp(SIDE), l); lTop.topMargin = Ui.dp(Dim.S3) + t;
        lBottom.leftMargin = Math.max(Ui.dp(SIDE), l); lBottom.rightMargin = Math.max(Ui.dp(SIDE), r); lBottom.bottomMargin = Ui.dp(Dim.S2) + b;
        lPanel.rightMargin = Math.max(Ui.dp(SIDE), r); lPanel.bottomMargin = Ui.dp(Dim.S2 + Dim.CTRL + Dim.S2) + b;
        view.requestLayout();
    }

    /** A dimmed press state that does not touch the background (the focus drawables stay out of the phone path). */
    private static void pressFeedback(View v) {
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) x.setAlpha(.55f);
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) x.setAlpha(1f);
            return false;
        });
    }

    private void wireTouch() {
        back.setOnClickListener(v -> host.exit());
        pressFeedback(back);
        for (int i = 0; i < NB; i++) {
            final int k = i;
            btn[i].v.setOnClickListener(v -> { schedule(); activate(k); });
            pressFeedback(btn[i].v);
        }
        track.scrub = (f, done) -> {
            ui.removeCallbacks(hider); // no auto-hide while the finger is on the bar
            host.scrub(f, done);
            if (done || f < 0) schedule();
        };
    }

    // ---- content
    void setTitles(String t, String s) {
        title.setText(t);
        sub.setText(s);
        sub.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** Next episode or music video: only while there is one. */
    void setNext(boolean on) {
        btn[B_NEXT].visible = on;
        btn[B_NEXT].v.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on && barSel == B_NEXT) barSel = B_PLAY;
    }

    /** "Folgen" button: only for episodes of a series. */
    void setEpisodes(boolean on, String label) {
        btn[B_EPIS].label.setText(label);
        hasEpisodes = on;
        btn[B_EPIS].visible = on;
        btn[B_EPIS].v.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on && barSel == B_EPIS) barSel = B_PLAY;
        refresh();
    }

    void setChapters(float[] fractions) { track.marks = fractions; track.invalidate(); }

    void setBuffered(float f) { if (Math.abs(f - track.buffered) > .002f) { track.buffered = f; track.invalidate(); } }

    void setPlaying(boolean playing) {
        paused = !playing;
        btn[B_PLAY].icon.setKind(playing ? Ico.OSD_PAUSE : Ico.OSD_PLAY);
        if (shown) schedule();
    }

    /** Times and bar. posMs may be a pending seek target. */
    void update(long posMs, long durMs, float speed) {
        String c = PlayerLogic.fmt(posMs);
        String e = durMs > 0 ? PlayerLogic.remaining(durMs - posMs) : "";
        String en = durMs > 0 ? "Endet um " + PlayerLogic.endsAt(System.currentTimeMillis(), durMs - posMs, speed, TimeZone.getDefault()) : "";
        if (!c.equals(curText)) { curText = c; cur.setText(c); }
        if (!e.equals(endText)) { endText = e; end.setText(e); }
        if (!en.equals(endsText)) { endsText = en; ends.setText(en); }
        float f = durMs > 0 ? Math.max(0f, Math.min(1f, (float) posMs / durMs)) : 0f;
        if (f != track.frac && !track.dragging) { track.frac = f; track.invalidate(); }
    }

    /** Kept for the activity: the fill state now lives in the "Mehr" menu. */
    void setFill(boolean fill) {}

    // ---- scrub preview
    /** Shows / moves the preview over the bar at posMs; `pic` null = time only (no thumbnails on the server). */
    void preview(Bitmap pic, boolean hasPics, long posMs, long durMs, String chapter) {
        if (!shown || durMs <= 0) return;
        previewPic.setVisibility(hasPics ? View.VISIBLE : View.GONE);
        if (pic != null) previewPic.setImageBitmap(pic);
        String t = PlayerLogic.fmt(posMs);
        previewTime.setText(chapter == null || chapter.isEmpty() ? t : t + "  ·  " + chapter);
        if (preview.getVisibility() != View.VISIBLE) {
            preview.setVisibility(View.VISIBLE);
            preview.setAlpha(0f);
            preview.animate().alpha(1f).setDuration(120).start();
        }
        info.setAlpha(0f); // the preview stands where the title is
        track.scrubbing = true;
        float f = Math.max(0f, Math.min(1f, (float) posMs / durMs));
        if (!track.dragging) { track.frac = f; }
        track.invalidate();
        preview.post(() -> placePreview(f));
    }

    /** Only the picture (it arrived later than the position). */
    void previewPicture(Bitmap pic) { if (preview.getVisibility() == View.VISIBLE && pic != null) previewPic.setImageBitmap(pic); }

    private void placePreview(float f) {
        int w = preview.getWidth(), h = preview.getHeight();
        if (w == 0) { preview.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); w = preview.getMeasuredWidth(); h = preview.getMeasuredHeight(); }
        float tx = bottom.getLeft() + seekRow.getLeft() + track.getLeft() + Ui.dp(9f) + f * (track.getWidth() - 2 * Ui.dp(9f)); // same inset as Track.onDraw
        float x = Math.max(Ui.dp(Dim.S2), Math.min(view.getWidth() - w - Ui.dp(Dim.S2), tx - w / 2f));
        float y = bottom.getTop() + seekRow.getTop() + track.getTop() + track.getHeight() / 2f - Ui.dp(Dim.S2) - h;
        preview.setX(x);
        preview.setY(y);
    }

    void hidePreview() {
        info.setAlpha(1f);
        track.scrubbing = false;
        track.invalidate();
        if (preview.getVisibility() != View.VISIBLE) return;
        preview.animate().cancel();
        preview.animate().alpha(0f).setDuration(120).withEndAction(() -> { preview.setVisibility(View.GONE); previewPic.setImageBitmap(null); }).start();
    }

    boolean previewShown() { return preview.getVisibility() == View.VISIBLE; }

    // ---- show / hide
    boolean isShown() { return shown; }
    boolean panelOpen() { return panelKind >= 0; }

    void show() {
        if (!shown) {
            shown = true;
            zone = ZONE_TIMELINE; // like Netflix: left/right scrub right away, down for the buttons
            view.setVisibility(View.VISIBLE);
            view.animate().cancel();
            view.animate().alpha(1f).setDuration(FADE_MS).start();
            host.osdVisible(true);
        }
        refresh();
        schedule();
    }

    /** TV: "down" leads straight to "Audio & Untertitel". */
    void toAv() { show(); zone = ZONE_BAR; barSel = B_AV; refresh(); }

    void hide() {
        ui.removeCallbacks(hider);
        closePanel();
        hidePreview();
        if (!shown) return;
        shown = false;
        view.animate().cancel();
        view.animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> { if (!shown) view.setVisibility(View.GONE); }).start();
        host.osdVisible(false);
    }

    private final Runnable hider = this::hide;

    /** Keeps the OSD up while something else (the episode sheet) is open over the video. */
    void hold(boolean on) { holdOpen = on; schedule(); }

    /** Restarts the 4 s timer; the OSD stays while paused, while a menu is open or while held. */
    void schedule() {
        ui.removeCallbacks(hider);
        if (shown && !paused && panelKind < 0 && !holdOpen && !track.dragging) ui.postDelayed(hider, HIDE_MS);
    }

    // ---- focus drawing
    private int backState = -1;
    private Drawable backFocus, backIdle;

    private void refresh() {
        for (int i = 0; i < NB; i++) {
            Btn b = btn[i];
            boolean f = !touch && shown && zone == ZONE_BAR && barSel == i && panelKind < 0;
            boolean act = panelKind >= 0 && (i == B_AV && (panelKind == AV || panelKind == SUBSTYLE) || i == B_SPEED && panelKind == SPEED
                    || i == B_MORE && (panelKind == MORE || panelKind == QUALITY || panelKind == CHAPTERS || panelKind == SLEEP || panelKind == VOLUME));
            int st = f || act ? 1 : 0;
            if (st == b.state) continue;
            b.state = st;
            b.v.setBackground(st == 1 ? b.focus : b.idle);
            int col = st == 1 ? 0xFF000000 : 0xFFF0F0F2;
            b.icon.setColor(col);
            if (b.label != null) b.label.setTextColor(col);
        }
        int bs = !touch && shown && zone == ZONE_TOP ? 1 : 0;
        if (bs != backState) {
            backState = bs;
            if (backFocus == null) { backFocus = Ui.oval(0xFFFFFFFF, 0, 0); backIdle = Glass.circle(); }
            back.setBackground(bs == 1 ? backFocus : backIdle);
            ((Ico) ((FrameLayout) back).getChildAt(0)).setColor(bs == 1 ? 0xFF000000 : 0xFFF0F0F2);
        }
        boolean tf = !touch && shown && zone == ZONE_TIMELINE && panelKind < 0;
        if (tf != track.focused) { track.focused = tf; track.invalidate(); }
    }

    private int nextBtn(int from, int dir) {
        for (int i = from + dir; i >= 0 && i < NB; i += dir) if (btn[i].visible) return i;
        return from;
    }

    // ---- keys (OSD visible)
    private long upAt;
    boolean key(int k, int repeat) {
        schedule();
        boolean left = k == KeyEvent.KEYCODE_DPAD_LEFT, right = k == KeyEvent.KEYCODE_DPAD_RIGHT, up = k == KeyEvent.KEYCODE_DPAD_UP,
                down = k == KeyEvent.KEYCODE_DPAD_DOWN, ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (panelOpen()) return panelKey(k);
        if (zone == ZONE_BAR) {
            if (left) barSel = nextBtn(barSel, -1);
            else if (right) barSel = nextBtn(barSel, 1);
            else if (up) zone = ZONE_TIMELINE;
            else if (down) { if (hasEpisodes) host.menu(EPISODES); }
            else if (ok) { if (!(barSel == B_PLAY && host.skipIfVisible())) activate(barSel); }
            else return false;
        } else if (zone == ZONE_TIMELINE) {
            if (left || right) host.scrubKey(left ? -1 : 1, repeat);
            else if (up) { // the back arrow takes a deliberate second UP (it used to be one accidental press away)
                long now = android.os.SystemClock.uptimeMillis();
                if (now - upAt < 1500) zone = ZONE_TOP; else upAt = now;
            }
            else if (down) { hidePreview(); toAv(); }
            else if (ok) { if (!host.skipIfVisible() && !host.commitScrub()) host.playPause(); }
            else return false;
        } else {
            if (down) zone = ZONE_TIMELINE;
            else if (ok) host.exit();
            else return false;
        }
        refresh();
        return true;
    }

    private void activate(int i) {
        if (i == B_PLAY) host.playPause();
        else if (i == B_REW) host.seekBy(-host.jumpSec() * 1000L);
        else if (i == B_FWD) host.seekBy(host.jumpSec() * 1000L);
        else if (i == B_NEXT) host.next();
        else if (i == B_EPIS) host.menu(EPISODES);
        else if (i == B_AV) host.menu(AV);
        else if (i == B_SPEED) host.menu(SPEED);
        else host.menu(MORE);
    }

    // ---- panel
    /** Opens a one-column menu panel above the bar. selected = row to start on (-1 = first selectable). */
    void openPanel(int kind, String heading, List<Row> list, int selected) {
        List<List<Row>> l = new ArrayList<>();
        l.add(list);
        openColumns(kind, new String[] {heading}, l, new int[] {selected}, 0);
    }

    /** A panel with one or more columns side by side ("Audio & Untertitel"); left/right moves between columns. */
    void openColumns(int kind, String[] heads, List<List<Row>> lists, int[] selected, int startCol) {
        closePanel();
        panelKind = kind;
        cols.clear();
        panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setBackground(Glass.menu(Dim.R_PANEL));
        panel.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1H), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        if (touch) panel.setClickable(true); // a tap on the panel itself must not reach the picture (that closes the panel)
        for (int ci = 0; ci < lists.size(); ci++) {
            Col col = new Col();
            col.rows.addAll(lists.get(ci));
            LinearLayout cv = new LinearLayout(ctx);
            cv.setOrientation(LinearLayout.VERTICAL);
            TextView h = Ui.text(ctx, heads[ci], Dim.T_BODY, 0xFFFFFFFF, Ui.BOLD);
            LinearLayout.LayoutParams lh = new LinearLayout.LayoutParams(-2, -2);
            lh.setMargins(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), Ui.dp(Dim.S1));
            cv.addView(h, lh);
            col.scroll = new ScrollView(ctx) {
                @Override protected void onMeasure(int w, int hh) {
                    int cap = Math.min(Ui.dp(Dim.OSD_LIST_H), MeasureSpec.getSize(hh));
                    if (view.getHeight() > 0) // low landscape (phone): stay below the back button, minus heading and padding
                        cap = Math.min(cap, view.getHeight() - lPanel.bottomMargin - lTop.topMargin - Ui.dp(Dim.CTRL + Dim.S2 + Dim.S4));
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(Math.max(Ui.dp(Dim.CTRL), cap), MeasureSpec.AT_MOST));
                }
            };
            col.scroll.setVerticalScrollBarEnabled(false);
            col.scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout list2 = new LinearLayout(ctx);
            list2.setOrientation(LinearLayout.VERTICAL);
            col.scroll.addView(list2, new FrameLayout.LayoutParams(-1, -2));
            for (Row r : col.rows) {
                View v = r.separator ? separator() : r.timing != null ? timingRow(r) : r.thumb != null ? chapterRow(r) : itemRow(r);
                if (touch) wireRow(v, ci, col.views.size(), r);
                col.views.add(v);
                list2.addView(v);
            }
            cv.addView(col.scroll, new LinearLayout.LayoutParams(-1, -2));
            int sel = selected[ci];
            col.sel = sel >= 0 && sel < col.rows.size() && !col.rows.get(sel).separator ? sel : next(col, -1, 1);
            list2.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); // as wide as the longest line, up to an equal share of the screen
            int room = (view.getWidth() - 2 * Math.max(Ui.dp(SIDE), lPanel.rightMargin) - 2 * Ui.dp(Dim.S1)) / lists.size() - Ui.dp(Dim.S1);
            int colW = PlayerLogic.columnWidth(list2.getMeasuredWidth() + Ui.dp(Dim.S1), Ui.dp(lists.size() > 1 ? Dim.OSD_PANEL_W - Dim.S4 : Dim.OSD_PANEL_W), room);
            LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(colW, -2);
            if (ci > 0) lc.leftMargin = Ui.dp(Dim.S1);
            panel.addView(cv, lc);
            cols.add(col);
        }
        colSel = Math.max(0, Math.min(cols.size() - 1, startCol));
        panelBox.removeAllViews();
        panelBox.addView(panel, new FrameLayout.LayoutParams(-2, -2));
        panelBox.setVisibility(View.VISIBLE);
        panelBox.setAlpha(0f);
        panelBox.setTranslationY(Ui.dp(Dim.S1));
        panelBox.animate().alpha(1f).translationY(0).setDuration(180).start();
        info.animate().alpha(0f).setDuration(FADE_MS).start(); // the title block would sit behind the panel
        seekRow.animate().alpha(.25f).setDuration(FADE_MS).start();
        hidePreview();
        paintSel();
        ui.removeCallbacks(hider);
        refresh();
        for (Col c : cols) { final Col cc = c; c.scroll.post(() -> scrollToSel(cc)); }
    }

    void closePanel() {
        if (panelKind < 0) return;
        panelKind = -1;
        panelBox.animate().cancel();
        panelBox.setVisibility(View.GONE);
        panelBox.removeAllViews();
        cols.clear();
        info.animate().alpha(1f).setDuration(FADE_MS).start();
        seekRow.animate().alpha(1f).setDuration(FADE_MS).start();
        refresh();
        schedule();
    }

    private static int next(Col c, int from, int dir) {
        for (int i = from + dir; i >= 0 && i < c.rows.size(); i += dir) if (!c.rows.get(i).separator) return i;
        return from < 0 ? 0 : from;
    }

    private boolean panelKey(int k) {
        Col c = cols.get(colSel);
        if (k == KeyEvent.KEYCODE_DPAD_UP) c.sel = next(c, c.sel, -1);
        else if (k == KeyEvent.KEYCODE_DPAD_DOWN) c.sel = next(c, c.sel, 1);
        else if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
            if (c.sel < c.rows.size() && c.rows.get(c.sel).timing != null && adjustRow(c, c.sel, dir)) return true; // at its limit the key moves on to the next column
            int n = colSel + dir;
            if (n < 0 || n >= cols.size()) return true;
            colSel = n;
        } else if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (c.sel >= c.rows.size()) return true;
            Row r = c.rows.get(c.sel);
            if (r.act != null) {
                boolean keep = r.keepOpen;
                r.act.run();
                if (!keep) closePanel();
            }
            return true;
        } else return false;
        paintSel();
        scrollToSel(cols.get(colSel));
        return true;
    }

    /** "- value +" row: one step; updates the value text and the slider fill. */
    private boolean adjustRow(Col c, int i, int dir) {
        Row r = c.rows.get(i);
        if (r.timing == null) return false;
        String t = r.timing.apply(dir);
        if (t == null) return false;
        ViewGroup2 g = (ViewGroup2) c.views.get(i);
        g.value.setText(t);
        if (g.fill != null) {
            g.fill.getLayoutParams().width = Ui.dp(pctOf(t));
            g.fill.requestLayout();
        }
        return true;
    }

    private static int pctOf(String t) {
        try { return Integer.parseInt(t.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    /** Touch on a menu line: same as OK on the selected line. */
    private void tapRow(int ci, int i) {
        if (ci >= cols.size() || i >= cols.get(ci).rows.size()) return;
        Row r = cols.get(ci).rows.get(i);
        if (r.act == null) return;
        cols.get(ci).sel = i;
        boolean keep = r.keepOpen;
        r.act.run();
        if (!keep) closePanel();
    }

    private void wireRow(View v, int ci, int i, Row r) {
        if (r.separator) return;
        if (r.timing == null) {
            if (r.act != null) { v.setOnClickListener(x -> tapRow(ci, i)); pressFeedback(v); }
            return;
        }
        final ViewGroup2 g = (ViewGroup2) v;
        if (r.slider) { // volume: touch or drag on the bar sets the level
            g.setOnTouchListener((x, e) -> {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    if (e.getX() < g.bar.getLeft() - Ui.dp(Dim.S2)) return false;
                    x.getParent().requestDisallowInterceptTouchEvent(true);
                    g.dragging = true;
                }
                if (!g.dragging) return false;
                if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_UP)
                    setSlider(ci, i, (e.getX() - g.bar.getLeft()) / Math.max(1, g.bar.getWidth()));
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) g.dragging = false;
                return true;
            });
        } else {
            g.minus.setOnClickListener(x -> { if (ci < cols.size()) adjustRow(cols.get(ci), i, -1); });
            g.plus.setOnClickListener(x -> { if (ci < cols.size()) adjustRow(cols.get(ci), i, 1); });
        }
    }

    /** Steps the row's value towards a target percentage (the row only knows +1 / -1 steps). */
    private void setSlider(int ci, int i, float f) {
        if (ci >= cols.size()) return;
        Row r = cols.get(ci).rows.get(i);
        ViewGroup2 g = (ViewGroup2) cols.get(ci).views.get(i);
        int target = Math.round(Math.max(0f, Math.min(1f, f)) * 100), cur = pctOf(g.value.getText().toString());
        for (int n = 0; n < 40 && cur != target; n++) {
            int dir = target > cur ? 1 : -1;
            String t = r.timing.apply(dir);
            if (t == null) break;
            int nc = pctOf(t);
            if (nc == cur) break; // at the end of the range
            if ((dir > 0 ? nc > target : nc < target) && Math.abs(nc - target) > Math.abs(cur - target)) { // overshot: the step before was closer
                t = r.timing.apply(-dir);
                if (t != null) nc = pctOf(t);
                g.value.setText(t == null ? g.value.getText() : t);
                if (g.fill != null) { g.fill.getLayoutParams().width = Ui.dp(nc); g.fill.requestLayout(); }
                return;
            }
            cur = nc;
            g.value.setText(t);
            if (g.fill != null) { g.fill.getLayoutParams().width = Ui.dp(nc); g.fill.requestLayout(); }
        }
    }

    private void paintSel() {
        for (int ci = 0; ci < cols.size(); ci++) {
            Col c = cols.get(ci);
            for (int i = 0; i < c.views.size(); i++) {
                View v = c.views.get(i);
                Row r = c.rows.get(i);
                if (r.separator) continue;
                boolean cur = r.on && r.thumb != null; // current chapter: faint, like the preview
                boolean f = i == c.sel && ci == colSel && !touch;
                v.setBackground(f ? Ui.box(0x33FFFFFF, Dim.R_SMALL, 0, 0) : cur ? Ui.box(0x1AFFFFFF, Dim.R_CARD, 0, 0) : null);
            }
        }
    }

    private static void scrollToSel(Col c) {
        if (c.scroll == null || c.sel >= c.views.size()) return;
        View v = c.views.get(c.sel);
        int t = v.getTop(), b = v.getBottom(), y = c.scroll.getScrollY(), h = c.scroll.getHeight();
        if (t < y) c.scroll.scrollTo(0, t);
        else if (b > y + h) c.scroll.scrollTo(0, b - h);
    }

    /** A row view that remembers its value label (timing rows). */
    private static final class ViewGroup2 extends LinearLayout {
        TextView value, minus, plus;
        View fill, bar;
        boolean dragging;
        ViewGroup2(Context c) { super(c); }
    }

    private View separator() {
        View v = new View(ctx);
        v.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(Dim.HAIR)));
        l.setMargins(Ui.dp(Dim.S1), Ui.dp(Dim.S0), Ui.dp(Dim.S1), Ui.dp(Dim.S0));
        v.setLayoutParams(l);
        return v;
    }

    /** Menu line: check mark (only on the active one), label, small gray text on the right. one OSD row (Dim.CTRL) high. */
    private View itemRow(Row r) {
        LinearLayout l = new LinearLayout(ctx);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), 0);
        Ico ck = Ico.osd(ctx, Ico.CHECK, Dim.ICON);
        ck.setVisibility(r.on ? View.VISIBLE : View.INVISIBLE);
        l.addView(ck, new LinearLayout.LayoutParams(Ui.dp(Dim.ICON), Ui.dp(Dim.ICON)));
        TextView t = Ui.text(ctx, r.label, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        boolean msg = r.act == null && r.label.length() > 30; // a message line: wraps instead of being cut off
        if (!msg) { t.setSingleLine(true); t.setEllipsize(android.text.TextUtils.TruncateAt.END); }
        LinearLayout.LayoutParams lt = new LinearLayout.LayoutParams(0, -2, 1f);
        lt.leftMargin = Ui.dp(Dim.S1);
        l.addView(t, lt);
        if (r.small != null && !r.small.isEmpty()) {
            TextView s = Ui.text(ctx, r.small, Dim.T_CAPTION, Dim.INK3, Ui.MEDIUM);
            LinearLayout.LayoutParams ls = new LinearLayout.LayoutParams(-2, -2);
            ls.leftMargin = Ui.dp(Dim.S1);
            l.addView(s, ls);
        }
        if (msg) l.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        l.setLayoutParams(new LinearLayout.LayoutParams(-1, msg ? -2 : Ui.dp(Dim.CTRL)));
        return l;
    }

    /** "- value +" row (subtitle timing, size, ...): left/right while selected. */
    private View timingRow(Row r) {
        ViewGroup2 l = new ViewGroup2(ctx);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), 0);
        TextView lab = Ui.text(ctx, r.label, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        lab.setSingleLine(true);
        lab.setEllipsize(android.text.TextUtils.TruncateAt.END);
        l.addView(lab, new LinearLayout.LayoutParams(0, -2, 1f));
        if (r.slider) { // volume: a Dim.OSD_SLIDER dp bar (1 dp per percent) and the value
            FrameLayout bar = new FrameLayout(ctx);
            bar.setBackground(Ui.box(0x40FFFFFF, Dim.R_BAR, 0, 0));
            View f = new View(ctx);
            f.setBackground(Ui.box(0xFFFFFFFF, Dim.R_BAR, 0, 0));
            int pct = 0;
            try { pct = Integer.parseInt(r.small.replaceAll("[^0-9]", "")); } catch (Exception ignored) {}
            bar.addView(f, new FrameLayout.LayoutParams(Ui.dp(pct), -1));
            l.fill = f;
            l.bar = bar;
            l.addView(bar, new LinearLayout.LayoutParams(Ui.dp(Dim.OSD_SLIDER), Ui.dp(Dim.S0)));
            TextView v = Ui.text(ctx, r.small, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
            v.setGravity(Gravity.END);
            l.value = v;
            LinearLayout.LayoutParams lv = new LinearLayout.LayoutParams(Ui.dp(Dim.OSD_TIME_W), -2);
            lv.leftMargin = Ui.dp(Dim.S1);
            l.addView(v, lv);
            l.setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTRL)));
            return l;
        }
        TextView minus = Ui.text(ctx, "−", Dim.T_BODY, 0xFFB0B0B0, Ui.MEDIUM), plus = Ui.text(ctx, "+", Dim.T_BODY, 0xFFB0B0B0, Ui.MEDIUM);
        l.minus = minus; l.plus = plus;
        if (touch) { // bigger touch targets
            minus.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
            plus.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S2), Ui.dp(Dim.S1));
        }
        l.addView(minus, new LinearLayout.LayoutParams(-2, -2));
        TextView v = Ui.text(ctx, r.small == null ? "0.0s" : r.small, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        l.value = v;
        l.addView(v, new LinearLayout.LayoutParams(Ui.dp(Dim.S4 + Dim.S1), -2));
        l.addView(plus, new LinearLayout.LayoutParams(-2, -2));
        l.setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTRL)));
        return l;
    }

    /** Chapter line: 16:9 picture, name, time, check on the current one. Dim.S4 high. */
    private View chapterRow(Row r) {
        LinearLayout l = new LinearLayout(ctx);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), 0);
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF2A2A2C);
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View vv, Outline o) { o.setRoundRect(0, 0, vv.getWidth(), vv.getHeight(), Ui.dp(Dim.R_SMALL)); }
        });
        l.addView(iv, new LinearLayout.LayoutParams(Ui.dp(Dim.CTRL * 16 / 9), Ui.dp(Dim.CTRL)));
        if (!r.thumb.isEmpty()) Img.get(ctx, r.thumb, () -> panelKind == CHAPTERS, b -> { if (b != null) iv.setImageBitmap(b); });
        else if (r.still != null) r.still.accept((b, at) -> iv.setImageBitmap(b));
        LinearLayout nm = new LinearLayout(ctx);
        nm.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(ctx, r.label, Dim.T_META, 0xFFFFFFFF, Ui.MEDIUM);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nm.addView(t, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams lsm = new LinearLayout.LayoutParams(-2, -2);
        lsm.topMargin = Ui.dp(Dim.NUDGE);
        nm.addView(Ui.text(ctx, r.small == null ? "" : r.small, Dim.T_CAPTION, Dim.INK3, Ui.MEDIUM), lsm);
        LinearLayout.LayoutParams ln = new LinearLayout.LayoutParams(0, -2, 1f);
        ln.leftMargin = Ui.dp(Dim.S1);
        l.addView(nm, ln);
        if (r.on) l.addView(Ico.osd(ctx, Ico.CHECK, Dim.ICON), new LinearLayout.LayoutParams(Ui.dp(Dim.ICON), Ui.dp(Dim.ICON)));
        l.setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(Dim.S4)));
        return l;
    }

    // ---- seek bar: track, buffer, fill, chapter gaps, knob (one view, one draw)
    private static final class Track extends View {
        float frac, buffered, grow; // grow: 0 = thin, 1 = thick (focused / touched / scrubbing)
        float[] marks = new float[0];
        boolean focused, dragging, scrubbing;
        interface Scrub { void on(float f, boolean done); }
        Scrub scrub; // phone only; null = the bar ignores touch
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float lastX, downY;
        private long lastFrame;

        Track(Context c) { super(c); }

        /** Phone: the finger sets the position; dragged more than ~1 cm above the bar it moves 5x finer (exact scene). */
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (scrub == null) return false;
            int a = e.getActionMasked();
            float w = Math.max(1, getWidth());
            if (a == MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                frac = Math.max(0f, Math.min(1f, (e.getX() - Ui.dp(9f)) / Math.max(1f, w - 2 * Ui.dp(9f))));
                lastX = e.getX();
                downY = e.getY();
            } else if (!dragging) return false;
            if (a == MotionEvent.ACTION_CANCEL) { dragging = false; invalidate(); scrub.on(-1f, true); return true; }
            if (a == MotionEvent.ACTION_MOVE) {
                boolean fine = downY - e.getY() > Ui.dp(Dim.S4);
                frac = Math.max(0f, Math.min(1f, frac + (e.getX() - lastX) / w * (fine ? .2f : 1f)));
                lastX = e.getX();
            }
            invalidate();
            boolean up = a == MotionEvent.ACTION_UP;
            if (up) dragging = false;
            scrub.on(frac, up);
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            float target = focused || dragging || scrubbing ? 1f : 0f;
            long now = android.os.SystemClock.uptimeMillis();
            if (grow != target) { // grows / shrinks over ~120 ms, drawn frame by frame (no animator object)
                float step = lastFrame == 0 ? .12f : Math.min(1f, (now - lastFrame) / 120f);
                grow = target > grow ? Math.min(target, grow + step) : Math.max(target, grow - step);
                postInvalidateOnAnimation();
            }
            lastFrame = grow == target ? 0 : now;
            // the bar is inset by the largest knob radius: at 0:00 / the end the round knob stays whole (it was cut in half)
            float R = Ui.dp(9f), l = R, span = Math.max(1, getWidth() - 2 * R);
            float cy = getHeight() / 2f, h2 = Ui.dp(2f + 2f * grow), x = l + frac * span;
            p.setColor(0x40FFFFFF);
            r.set(l, cy - h2, l + span, cy + h2);
            c.drawRoundRect(r, h2, h2, p);
            if (buffered > frac) { // what the player has loaded ahead
                p.setColor(0x66FFFFFF);
                r.set(l, cy - h2, l + buffered * span, cy + h2);
                c.drawRoundRect(r, h2, h2, p);
            }
            p.setColor(0xFFFFFFFF);
            r.set(l, cy - h2, x, cy + h2);
            c.drawRoundRect(r, h2, h2, p);
            p.setColor(0xFF000000); // chapter gaps
            float gap = Math.max(1, Ui.dp(1.5f));
            for (float m : marks) {
                float mx = l + m * span;
                c.drawRect(mx - gap / 2, cy - h2 - 1, mx + gap / 2, cy + h2 + 1, p);
            }
            p.setColor(0xFFFFFFFF);
            c.drawCircle(x, cy, Ui.dp(5f + 4f * grow), p);
        }
    }
}
