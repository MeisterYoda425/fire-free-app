package de.firefree.player;

import android.app.Activity;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Panels above a screen: account menu, "Gemeinsam ansehen", and plain choice menus (sort, genre, "···"). */
final class Overlays {
    private Overlays() {}

    /** One row of a menu. */
    static final class Row {
        final String label, small;
        int color = Ui.TEXT;
        boolean checked, header, first;
        int icon = -1; // IconView kind left of the label, -1 = none
        final Runnable action;
        Row(String label, String small, Runnable action) { this.label = label; this.small = small; this.action = action; }
        Row color(int c) { color = c; return this; }
        Row checked(boolean b) { checked = b; return this; }
        Row icon(int k) { icon = k; return this; }
        /** Focus lands here when the menu opens (instead of the checked row). */
        Row first() { first = true; return this; }
        static Row head(String t) { Row r = new Row(t, null, null); r.header = true; return r; }
    }

    /** A dark rounded panel with rows; up/down move, OK runs the row and closes. rightDp/leftDp: which edge it hangs on. */
    /** Menu of a card: beside the focused view, kept inside the screen. */
    static void menuAt(Activity a, Nav nav, List<Row> rows) {
        View f = a.getCurrentFocus(), root = a.getWindow().getDecorView();
        if (f == null || root.getWidth() == 0) { nav.showOverlay(menu(a, nav, rows, Dim.PANEL_W, -1, Dim.EDGE, Dim.U88, Dim.MENU_MAX_H)); return; }
        int[] p = new int[2];
        f.getLocationInWindow(p);
        float dp = Ui.dp(1000) / 1000f;
        int high = Math.min(Dim.MENU_MAX_H, 60 + rows.size() * 44), w = Math.round(root.getWidth() / dp), h = Math.round(root.getHeight() / dp);
        int left = Math.round((p[0] + Math.min(f.getWidth(), Ui.dp(260)) * .6f) / dp), top = Math.round((p[1] + f.getHeight() * .25f) / dp);
        nav.showOverlay(menu(a, nav, rows, Dim.PANEL_W, Math.max(Dim.EDGE, Math.min(left, w - Dim.PANEL_W - Dim.EDGE)), 0, Math.max(24, Math.min(top, h - high - 24)), Dim.MENU_MAX_H));
    }

    static Overlay menu(Activity a, Nav nav, List<Row> rows, int widthDp, int leftDp, int rightDp, int topDp, int maxHeightDp) { return menu(a, nav, rows, widthDp, leftDp, rightDp, topDp, maxHeightDp, null); }

    /** `top`: a view above the rows (may be null). */
    static Overlay menu(Activity a, Nav nav, List<Row> rows, int widthDp, int leftDp, int rightDp, int topDp, int maxHeightDp, View top) {
        final List<View> focusables = new ArrayList<>();
        Overlay o = new Overlay(a) {
            @Override boolean handleKey(KeyEvent e) {
                int k = e.getKeyCode();
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (e.getAction() == KeyEvent.ACTION_DOWN) {
                        View f = a.getCurrentFocus();
                        int i = focusables.indexOf(f) + (k == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                        if (i >= 0 && i < focusables.size()) focusables.get(i).requestFocus();
                    }
                    return true;
                }
                return k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
            }
            @Override View first() {
                for (View v : focusables) if ("first".equals(v.getTag())) return v;
                for (View v : focusables) if (v instanceof LinearLayout && ((LinearLayout) v).getTag() == Boolean.TRUE) return v;
                return focusables.isEmpty() ? null : focusables.get(0);
            }
        };
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        if (top != null) col.addView(top, new LinearLayout.LayoutParams(-1, -2));
        for (Row r : rows) {
            if (r.header) {
                TextView h = Ui.text(a, r.label, Dim.T_CAPTION, Dim.INK3, Ui.BOLD);
                h.setPadding(Ui.dp(Dim.S1H), Ui.dp(Dim.S1), Ui.dp(Dim.S1H), Ui.dp(Dim.S0));
                col.addView(h, new LinearLayout.LayoutParams(-1, -2));
                continue;
            }
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            if (r.icon >= 0) {
                IconView ic = new IconView(a, r.icon, Dim.ICON);
                LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dp(Dim.ICON), Ui.dp(Dim.ICON));
                il.rightMargin = Ui.dp(Dim.S1H);
                row.addView(ic, il);
            }
            TextView t = Ui.text(a, r.label, Dim.T_BODY, r.color, Ui.MEDIUM);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            if (r.small != null) {
                TextView s = Ui.text(a, r.small, Dim.T_CAPTION, Dim.INK3, Ui.MEDIUM);
                row.addView(s, new LinearLayout.LayoutParams(-2, -2));
            }
            if (r.checked) {
                IconView c = new IconView(a, IconView.CHECK, 16);
                row.addView(c, new LinearLayout.LayoutParams(Ui.dp(Dim.U16), Ui.dp(Dim.U16)));
                row.setTag(Boolean.TRUE); // the first row to focus: the checked one
            }
            if (r.first) row.setTag("first");
            row.setFocusable(true);
            row.setClickable(true);
            row.setOnFocusChangeListener((v, f) -> v.setBackground(f ? Ui.box(0x1AFFFFFF, Dim.R_CARD, 0, 0) : null));
            Press.click(row, 1f, .97f, () -> { nav.closeOverlay(); if (r.action != null) r.action.run(); });
            col.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.U38)));
            focusables.add(row);
        }
        ScrollView sv = new SoftScroll(a) { // stays clipped when showOverlay runs Ui.noClip: long menus scroll inside their box
            @Override public void setClipChildren(boolean c) { super.setClipChildren(true); }
            @Override protected void dispatchDraw(android.graphics.Canvas c) {
                c.save();
                c.clipRect(getScrollX(), getScrollY(), getScrollX() + getWidth(), getScrollY() + getHeight());
                super.dispatchDraw(c);
                c.restore();
            }
        };
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        sv.setBackground(Glass.menu(Dim.R_PANEL));
        int h = Math.min(maxHeightDp, 16 + 38 * focusables.size() + 24 * (rows.size() - focusables.size()));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(widthDp), Ui.dp(h), (leftDp >= 0 ? Gravity.START : Gravity.END) | Gravity.TOP);
        lp.topMargin = Ui.dp(topDp);
        lp.leftMargin = Ui.dp(Math.max(0, leftDp));
        lp.rightMargin = Ui.dp(Math.max(0, rightDp));
        o.addView(sv, lp);
        return o;
    }

    /** Opens the settings page: the host activity's openSettings() (MainActivity, like PhoneActivity.openSettings); nothing happens if it has none. */
    /** Asks before something bigger; "Abbrechen" has the focus. */
    static void confirm(Activity a, Nav nav, String title, String yes, Runnable go) {
        List<Row> ask = new ArrayList<>();
        if (a instanceof PhoneActivity) {
            ask.add(new Row(yes, null, go));
            ask.add(new Row("Abbrechen", null, null));
            nav.showOverlay(PhoneRows.sheet((PhoneActivity) a, title, ask));
            return;
        }
        ask.add(Row.head(title));
        ask.add(new Row("Abbrechen", null, null).first());
        ask.add(new Row(yes, null, go));
        menuAt(a, nav, ask);
    }

    /** "Gesehen" for a title: a series or a collection changes everything in it, so it asks first. */
    static void all(Activity a, Nav nav, Jf.Item it, boolean seen, Runnable go) {
        if (!"Series".equals(it.type) && !"BoxSet".equals(it.type)) { go.run(); return; }
        confirm(a, nav, "Series".equals(it.type) ? "Alle Folgen ändern?" : "Alle Filme ändern?", seen ? "Alle als gesehen markieren" : "Alle als ungesehen markieren", go);
    }

    static void openSettings(Activity a) {
        try {
            java.lang.reflect.Method m = a.getClass().getDeclaredMethod("openSettings");
            m.setAccessible(true);
            m.invoke(a);
        } catch (Exception ignored) {}
    }

    /** Account menu below the avatar button (preview .menu): current user, add server, log out. */
    static Overlay account(Activity a, Jf jf, Nav nav) {
        List<Row> rows = new ArrayList<>();
        rows.add(Row.head("Konto"));
        String u = jf.userName();
        rows.add(new Row(u.isEmpty() ? "Angemeldet" : u, null, null).checked(true));
        rows.add(new Row("Einstellungen", null, () -> openSettings(a)).icon(IconView.GEAR).first());
        rows.add(new Row("Vom Handy übernehmen", null, () -> Handoff.pullToTv(a, nav, jf)));
        rows.add(new Row("Server hinzufügen", "+", nav::addServer));
        rows.add(new Row("Abmelden", null, () -> { // asks first: one slip of OK would end the session
            List<Row> ask = new ArrayList<>();
            ask.add(Row.head("Von diesem Server abmelden?"));
            ask.add(new Row("Abbrechen", null, null).first());
            ask.add(new Row("Abmelden", null, nav::logout).color(0xFFFF6B6B));
            nav.showOverlay(menu(a, nav, ask, Dim.PANEL_W, -1, 35, Dim.BAR_BOTTOM, 260));
        }).color(0xFFFF6B6B));
        return menu(a, nav, rows, Dim.PANEL_W, -1, 35, Dim.BAR_BOTTOM, 260); // hangs right under the header bar
    }
}
