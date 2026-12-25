package de.firefree.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import de.firefree.player.DownloadLogic.Entry;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Download state icon: arrow (not downloaded), progress ring with a stop square (queued / running; a short arc while the size is
 * unknown or it waits), green check (done). Three uses: the round button (bind + tap), the small mark on downloaded rows (mark = true,
 * draws only when done) and a plain arrow glyph for sheet rows (glyph). It follows Downloads by itself while it is on screen.
 */
final class DlButton extends View implements Downloads.Listener {
    static final int GREEN = 0xFF1ED760;

    private final boolean mark, glyph;
    private final float iconPx;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();
    private Supplier<List<String>> ids;
    private List<String> shownIds = new ArrayList<>();
    private Downloads.Agg agg = new Downloads.Agg();
    private int color = 0xFFF0F0F2;

    private DlButton(Context c, boolean mark, boolean glyph, float iconDp) {
        super(c);
        this.mark = mark;
        this.glyph = glyph;
        iconPx = Ui.dp(iconDp);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }

    /** Round button content (the caller sets the glass background and the size). */
    static DlButton button(Context c, float iconDp) { return new DlButton(c, false, false, iconDp); }

    /** Small green check, invisible unless the ids are all downloaded. */
    static DlButton mark(Context c, float dp) { return new DlButton(c, true, false, dp); }

    /** The plain arrow icon (sheet rows). */
    static DlButton glyph(Context c, float dp) { return new DlButton(c, false, true, dp); }

    void setColor(int c) { color = c; invalidate(); }

    /** The items this icon stands for (asked again on every change, so a list that fills later works too). */
    void bind(Supplier<List<String>> source) {
        ids = source;
        refresh();
    }

    void bindOne(String id) { bind(() -> java.util.Collections.singletonList(id)); }

    private void refresh() {
        if (ids == null) return;
        shownIds = ids.get();
        agg = Downloads.agg(getContext(), shownIds);
        if (mark) setVisibility(agg.state == DownloadLogic.DONE ? VISIBLE : GONE);
        invalidate();
        if (agg.state == DownloadLogic.ACTIVE && (agg.frac < 0 || agg.waiting != null)) postInvalidateOnAnimation();
    }

    @Override public void changed() { refresh(); }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (glyph) return;
        Downloads.addListener(this);
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        Downloads.removeListener(this);
        super.onDetachedFromWindow();
    }

    int state() { return agg.state; }

    @Override
    protected void onDraw(Canvas c) {
        float s = iconPx / 24f;
        c.save();
        c.translate((getWidth() - iconPx) / 2f, (getHeight() - iconPx) / 2f);
        c.scale(s, s);
        p.setStrokeWidth(Ui.dp(1.6f) / s);
        p.setStyle(Paint.Style.STROKE);
        int st = glyph ? DownloadLogic.NONE : agg.state;
        if (mark) {
            if (st == DownloadLogic.DONE) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(GREEN);
                c.drawCircle(12, 12, 11, p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(0xFF000000);
                p.setStrokeWidth(Ui.dp(2f) / s);
                tick(c);
            }
        } else if (st == DownloadLogic.NONE) {
            p.setColor(color);
            c.drawLine(12, 4, 12, 15, p);
            path.reset();
            path.moveTo(7, 10.5f); path.lineTo(12, 15.5f); path.lineTo(17, 10.5f);
            c.drawPath(path, p);
            c.drawLine(5, 19.5f, 19, 19.5f, p);
        } else if (st == DownloadLogic.DONE) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(GREEN);
            c.drawCircle(12, 12, 10, p);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(0xFF000000);
            p.setStrokeWidth(Ui.dp(2f) / s);
            tick(c);
        } else { // queued / running
            r.set(3, 3, 21, 21);
            p.setColor(0x33FFFFFF);
            c.drawCircle(12, 12, 9, p);
            p.setColor(color);
            p.setStrokeWidth(Ui.dp(2f) / s);
            if (agg.frac < 0 || agg.waiting != null || st == DownloadLogic.QUEUED && agg.frac <= 0) {
                float a = (System.currentTimeMillis() % 1200) / 1200f * 360f;
                c.drawArc(r, a - 90, 90, false, p);
                if (st == DownloadLogic.ACTIVE) postInvalidateOnAnimation();
            } else {
                c.drawArc(r, -90, Math.max(8f, agg.frac * 360f), false, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            c.drawRect(9.5f, 9.5f, 14.5f, 14.5f, p);
        }
        c.restore();
    }

    private void tick(Canvas c) {
        path.reset();
        path.moveTo(7.5f, 12.5f); path.lineTo(10.7f, 15.7f); path.lineTo(16.5f, 8.8f);
        c.drawPath(path, p);
    }

    /** Text pill "Herunterladen" / "Lädt … 43 %" / "Heruntergeladen" for the title page of a film or episode. */
    static final class Pill extends android.widget.TextView implements Downloads.Listener {
        private final String id;

        Pill(Context c, String id) {
            super(c);
            this.id = id;
            setGravity(android.view.Gravity.CENTER);
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(P.T_BODY + 1));
            setTextColor(Ui.TEXT);
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            changed();
        }

        @Override public void changed() {
            Downloads.Agg g = Downloads.agg(getContext(), id);
            String t = g.state == DownloadLogic.DONE ? "Heruntergeladen  ✓"
                    : g.state == DownloadLogic.NONE ? "Herunterladen"
                    : g.waiting != null ? g.waiting : g.frac > 0 ? "Lädt … " + Math.round(g.frac * 100) + " %" : "Lädt …";
            if (!t.contentEquals(getText())) setText(t);
            setTextColor(g.state == DownloadLogic.DONE ? GREEN : Ui.TEXT);
        }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); Downloads.addListener(this); changed(); }
        @Override protected void onDetachedFromWindow() { Downloads.removeListener(this); super.onDetachedFromWindow(); }
    }

    // ------------------------------------------------------------------ what a tap does

    /** The ids of a list of entries. */
    static List<String> idsOf(List<Entry> l) {
        List<String> ids = new ArrayList<>();
        for (Entry e : l) ids.add(e.id);
        return ids;
    }

    /**
     * Tap on a download button for `items` (named `what` in the sheet): not downloaded = start (video: ask the quality first), running =
     * "Download abbrechen", all done = "Download entfernen".
     */
    static void tap(PhoneActivity a, String what, List<Entry> items) {
        if (items == null || items.isEmpty()) return;
        List<String> ids = idsOf(items);
        Downloads.Agg g = Downloads.agg(a, ids);
        if (g.state == DownloadLogic.DONE) {
            PhoneSheet s = PhoneSheet.of(a).header(null, what, "Heruntergeladen");
            s.row(PhoneNowIcon.CLOSE, "Download entfernen", null, () -> Downloads.remove(a, ids)).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
            keepRow(a, s, ids);
            s.row(PhoneSheet.DL, "Zu den Downloads", null, () -> a.push(new PhoneDownloads(a, null)));
            s.show();
        } else if (g.state == DownloadLogic.QUEUED || g.state == DownloadLogic.ACTIVE) {
            PhoneSheet s = PhoneSheet.of(a).header(null, what, g.waiting != null ? g.waiting : "Wird heruntergeladen");
            s.row(PhoneNowIcon.CLOSE, "Download abbrechen", null, () -> {
                List<String> pending = new ArrayList<>();
                for (String id : ids) { Entry e = Downloads.entry(a, id); if (e != null && !e.done) pending.add(id); }
                Downloads.remove(a, pending);
            }).color(0xFFFF6B6B).iconColor(0xFFFF6B6B);
            keepRow(a, s, ids);
            s.show();
        } else {
            start(a, what, items);
        }
    }

    /** For what the automation loaded: makes it the user's own, so it is never tidied away. */
    static void keepRow(PhoneActivity a, PhoneSheet s, List<String> ids) {
        if (SmartDownloads.anyAuto(a, ids)) s.row(PhoneSheet.DL, "Dauerhaft behalten", null, () -> SmartDownloads.manual(a, ids));
    }

    /** Starts the download; for video first the quality (Original / 1080p / 720p, remembered as pref_dl_quality). */
    static void start(PhoneActivity a, String what, List<Entry> items) {
        boolean video = false;
        for (Entry e : items) if (!e.isAudio()) video = true;
        if (!video) { go(a, items); return; }
        int cur = Downloads.quality(a);
        PhoneSheet s = PhoneSheet.of(a).header(null, "Herunterladen", what + " · Qualität");
        int[] qs = {DownloadLogic.Q720, DownloadLogic.Q1080, DownloadLogic.ORIGINAL};
        for (int q : qs) {
            s.row(-1, DownloadLogic.qualityName(q), q == DownloadLogic.ORIGINAL ? "Größte Datei" : q == DownloadLogic.Q1080 ? "Groß" : "Spart Platz", () -> {
                Downloads.setQuality(a, q);
                go(a, items);
            }).checked(q == cur);
        }
        s.show();
    }

    private static void go(PhoneActivity a, List<Entry> items) {
        java.util.List<String> byHand = new java.util.ArrayList<>();
        for (DownloadLogic.Entry e : items) if (e != null) byHand.add(e.id);
        int n;
        synchronized (SmartDownloads.SETS) { // together: the automation cannot mark one of them in between
            n = Downloads.enqueue(a, items);
            SmartDownloads.manual(a, byHand);
        }
        PhoneTrackMenu.say(a, n == 0 ? "Schon heruntergeladen" : Downloads.wifiOnly(a) ? "Download gestartet (nur über WLAN)" : "Download gestartet");
    }
}
