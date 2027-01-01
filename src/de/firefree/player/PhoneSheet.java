package de.firefree.player;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Bottom sheet of the phone's music screens, built like PhoneRows.sheet (dark panel, round top corners, dimmed page behind, a tap
 * outside or Back closes it) but with an optional track header (cover, title, subtitle) and line icons in front of the rows.
 * Use: PhoneSheet.of(a).header(...).row(...).show(). A tap on a row closes the sheet first and then runs the action, unless keepOpen().
 */
final class PhoneSheet {
    /** Row icon: the download arrow (drawn by DlButton; the other icons are PhoneNowIcon kinds). */
    static final int DL = 1000;

    static final class R {
        final int icon;
        final String label;
        String small;
        final Runnable action;
        int color = Ui.TEXT, iconColor = 0xFFD0D0D6;
        boolean checked, filled, keepOpen;
        R(int icon, String label, String small, Runnable action) { this.icon = icon; this.label = label; this.small = small; this.action = action; }
        R color(int c) { color = c; return this; }
        R iconColor(int c) { iconColor = c; return this; }
        R checked(boolean b) { checked = b; return this; }
        /** Solid icon (a favourite heart that is on). */
        R filled(boolean b) { filled = b; return this; }
        R keepOpen() { keepOpen = true; return this; }
    }

    private final PhoneActivity a;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<R> rows = new ArrayList<>();
    private Jf.Item coverItem;
    private String title, subtitle;
    private java.util.function.Supplier<String> live;
    private Ov overlay;

    private PhoneSheet(PhoneActivity a) { this.a = a; }

    static PhoneSheet of(PhoneActivity a) { return new PhoneSheet(a); }

    /** Header with a cover (may be null), a title and a second line. */
    PhoneSheet header(Jf.Item cover, String title, String subtitle) {
        this.coverItem = cover;
        this.title = title;
        this.subtitle = subtitle;
        return this;
    }

    /** The second line of the header is asked again every second while the sheet is open (remaining time of the sleep timer). */
    PhoneSheet live(java.util.function.Supplier<String> text) { live = text; return this; }

    private View body;

    /** A custom view instead of the rows (the Klang-Reise picker). */
    PhoneSheet body(View v) { body = v; return this; }

    private static final int TITLE = 1001;
    private View top;

    /** A view above the rows. */
    PhoneSheet top(View v) { top = v; return this; }

    /** A small heading between the rows. */
    void title(String s) { rows.add(new R(TITLE, s, null, null)); }

    R row(int icon, String label, String small, Runnable action) {
        R r = new R(icon, label, small, action);
        rows.add(r);
        return r;
    }

    void close() { if (overlay != null) overlay.dismiss(); }

    void show() {
        Ov o = new Ov(a);
        overlay = o;
        o.setBackgroundColor(P.SCRIM);
        o.setAlpha(0f);
        o.setClickable(true);
        o.setOnClickListener(v -> o.dismiss());

        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setBackground(Glass.sheet(P.R_SHEET));
        o.panel = panel;

        View handle = new View(a);
        handle.setBackground(Ui.box(0x33FFFFFF, 2, 0, 0));
        FrameLayout grip = new FrameLayout(a); // taller touch area around the handle
        grip.addView(handle, new FrameLayout.LayoutParams(Ui.dp(36), Ui.dp(4), Gravity.CENTER));
        panel.addView(grip, new LinearLayout.LayoutParams(-1, Ui.dp(24)));
        grip.setOnTouchListener(o.drag());

        if (title != null) {
            LinearLayout head = new LinearLayout(a);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), Ui.dp(P.GAP));
            if (coverItem != null) {
                RoundImage c = new RoundImage(a, Ui.dp(P.R_SMALL));
                Img.into(c, MusicUi.pic(coverItem, 52));
                head.addView(c, new LinearLayout.LayoutParams(Ui.dp(52), Ui.dp(52)));
            }
            LinearLayout tx = new LinearLayout(a);
            tx.setOrientation(LinearLayout.VERTICAL);
            TextView t = MusicUi.text(a, title, P.T_ROW - 2, Ui.TEXT, Ui.BOLD);
            tx.addView(t, new LinearLayout.LayoutParams(-1, -2));
            final TextView sub = MusicUi.text(a, live != null ? live.get() : subtitle == null ? "" : subtitle, P.T_META, Ui.INK3, Ui.REGULAR);
            sub.setVisibility(sub.getText().length() == 0 ? View.GONE : View.VISIBLE);
            tx.addView(sub, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
            if (coverItem != null) xl.leftMargin = Ui.dp(P.GAP);
            head.addView(tx, xl);
            panel.addView(head, new LinearLayout.LayoutParams(-1, -2));
            head.setOnTouchListener(o.drag());
            if (live != null) {
                final Runnable[] tick = new Runnable[1];
                tick[0] = () -> {
                    if (!o.isAttachedToWindow()) return;
                    String s = live.get();
                    sub.setText(s);
                    sub.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
                    ui.postDelayed(tick[0], 1000);
                };
                ui.postDelayed(tick[0], 1000);
            }
            View line = new View(a);
            line.setBackgroundColor(0x14FFFFFF);
            panel.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(1))));
        }

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, Ui.dp(P.S1), 0, 0);
        if (body != null) col.addView(body, new LinearLayout.LayoutParams(-1, -2));
        else {
            if (top != null) col.addView(top, new LinearLayout.LayoutParams(-1, -2));
            for (R r : rows) {
                if (r.action == null && r.icon == TITLE) { TextView t = Ui.text(a, r.label, P.T_META, Ui.INK3, Ui.BOLD); t.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), Ui.dp(Dim.S0)); col.addView(t); }
                else col.addView(line(r), new LinearLayout.LayoutParams(-1, Ui.dp(52)));
            }
        }
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        final int maxH = Math.round(a.getResources().getDisplayMetrics().heightPixels * (body != null ? .85f : .6f));
        panel.addView(new FrameLayout(a) {
            { addView(sv, new LayoutParams(-1, -2)); }
            @Override protected void onMeasure(int w, int h) { super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)); }
        }, new LinearLayout.LayoutParams(-1, -2));
        panel.setPadding(0, 0, 0, P.bottom + Ui.dp(P.S1));

        o.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        panel.setTranslationY(a.getResources().getDisplayMetrics().heightPixels);
        a.showOverlay(o);
        o.post(() -> {
            o.animate().alpha(1f).setDuration(180).start();
            panel.animate().translationY(0).setDuration(240).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        });
    }

    /** The sheet's overlay: dismiss() slides it out before it is removed (tap outside, Back, drag down on handle/header). */
    static final class Ov extends Overlay {
        LinearLayout panel;
        private boolean closing;
        private final PhoneActivity act;
        Ov(PhoneActivity a) { super(a); act = a; }
        @Override boolean handleKey(KeyEvent e) { return false; }
        @Override View first() { return null; }

        void dismiss() {
            if (closing || panel == null) return;
            closing = true;
            animate().alpha(0f).setDuration(160).start();
            panel.animate().translationY(panel.getHeight()).setDuration(180).setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f))
                    .withEndAction(() -> { if (act.overlay() == this) act.closeOverlay(); }).start();
        }

        View.OnTouchListener drag() {
            return new View.OnTouchListener() {
                float y0;
                @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                    if (closing || panel == null) return true;
                    switch (e.getActionMasked()) {
                        case android.view.MotionEvent.ACTION_DOWN: y0 = e.getRawY(); break;
                        case android.view.MotionEvent.ACTION_MOVE:
                            panel.setTranslationY(Math.max(0, e.getRawY() - y0));
                            setAlpha(1f - Math.min(1f, panel.getTranslationY() / Math.max(1, panel.getHeight())) * .6f);
                            break;
                        case android.view.MotionEvent.ACTION_UP:
                        case android.view.MotionEvent.ACTION_CANCEL:
                            if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP && panel.getTranslationY() > Ui.dp(70)) dismiss();
                            else { panel.animate().translationY(0).setDuration(160).start(); animate().alpha(1f).setDuration(160).start(); }
                            break;
                        default: break;
                    }
                    return true;
                }
            };
        }
    }

    private View line(R r) {
        LinearLayout line = new LinearLayout(a);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(0x1AFFFFFF));
        sl.addState(new int[0], new ColorDrawable(Color.TRANSPARENT));
        line.setBackground(sl);
        if (r.icon == DL) {
            DlButton ic = DlButton.glyph(a, 22);
            ic.setColor(r.iconColor);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dp(28), Ui.dp(28));
            il.rightMargin = Ui.dp(P.S2);
            line.addView(ic, il);
        } else if (r.icon >= 0) {
            PhoneNowIcon ic = new PhoneNowIcon(a, r.icon, 22);
            ic.setColor(r.iconColor);
            ic.setFilled(r.filled);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dp(28), Ui.dp(28));
            il.rightMargin = Ui.dp(P.S2);
            line.addView(ic, il);
        }
        TextView t = Ui.text(a, r.label, P.T_LEAD, r.color, Ui.MEDIUM);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        if (r.small != null) line.addView(Ui.text(a, r.small, P.T_CAPTION, Ui.INK3, Ui.MEDIUM), new LinearLayout.LayoutParams(-2, -2));
        if (r.checked) {
            PhoneNowIcon ck = new PhoneNowIcon(a, PhoneNowIcon.CHECK, 20);
            ck.setColor(0xFF1ED760);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(24), Ui.dp(24));
            cl.leftMargin = Ui.dp(P.S1);
            line.addView(ck, cl);
        }
        line.setClickable(true);
        line.setOnClickListener(v -> {
            if (!r.keepOpen) a.closeOverlay();
            if (r.action != null) r.action.run();
        });
        return line;
    }
}
