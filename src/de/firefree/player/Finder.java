package de.firefree.player;

import android.app.Activity;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.function.BiConsumer;

/** Filters and the jump to a letter for the big film and series lists, the same on TV (LibraryView) and phone (PhoneGrid). */
final class Finder {
    private Finder() {}

    private static final int PER_LINE = 7;

    /** Lists of films and series that the server can be asked for again; a person's or a fixed list is short enough without. */
    static boolean fits(Grid g) {
        return g.staticJson == null && !g.video && g.personId == null && g.search == null && (g.types.equals("Movie") || g.types.equals("Series") || g.types.equals("Movie,Series"));
    }

    static String label(Grid g) {
        int n = (g.resume || g.uhd ? 1 : 0) + (g.audio != null ? 1 : 0) + (g.decade > 0 ? 1 : 0) + (g.fsk < RatingFilter.ALL ? 1 : 0);
        return n == 0 ? "Filter" : "Filter · " + n;
    }

    /** The server knows only exact ratings, so the age limit is applied to its answer. */
    static List<Jf.Item> within(Grid g, List<Jf.Item> l) {
        if (g.fsk >= RatingFilter.ALL) return l;
        List<Jf.Item> out = new ArrayList<>();
        for (Jf.Item it : l) if (RatingFilter.allowed(g.fsk, it.rating, RatingFilter.UNKNOWN)) out.add(it);
        return out;
    }

    static void filter(Activity a, Nav nav, Grid g, Runnable done) {
        List<Overlays.Row> only = new ArrayList<>(), ton = new ArrayList<>(), years = new ArrayList<>(), age = new ArrayList<>(), rows = new ArrayList<>();
        only.add(new Overlays.Row("Alle", null, () -> { g.resume = g.uhd = false; done.run(); }).checked(!g.resume && !g.uhd));
        only.add(new Overlays.Row("Angefangen", null, () -> { g.resume = true; g.uhd = false; done.run(); }).checked(g.resume));
        only.add(new Overlays.Row("In 4K", null, () -> { g.uhd = true; g.resume = false; done.run(); }).checked(g.uhd));
        String tone = "Alle";
        for (String[] s : new String[][] {{"Alle", null}, {"Deutsch", "ger,deu"}, {"Englisch", "eng"}, {"Japanisch", "jpn"}}) {
            boolean on = java.util.Objects.equals(s[1], g.audio);
            if (on) tone = s[0];
            ton.add(new Overlays.Row(s[0], null, () -> { g.audio = s[1]; done.run(); }).checked(on));
        }
        years.add(new Overlays.Row("Alle", null, () -> { g.decade = 0; done.run(); }).checked(g.decade == 0));
        for (int d = Calendar.getInstance().get(Calendar.YEAR) / 10 * 10; d >= 1950; d -= 10) {
            final int y = d;
            years.add(new Overlays.Row(y + "er", null, () -> { g.decade = y; done.run(); }).checked(g.decade == y));
        }
        for (int i = 0; i < RatingFilter.LEVELS.length; i++) {
            final int lim = RatingFilter.LEVELS[i];
            age.add(new Overlays.Row(age(i), null, () -> { g.fsk = lim; done.run(); }).checked(g.fsk == lim));
        }
        int at = 0;
        for (int i = 0; i < RatingFilter.LEVELS.length; i++) if (RatingFilter.LEVELS[i] == g.fsk) at = i;
        rows.add(new Overlays.Row("Auswahl", g.resume ? "Angefangen" : g.uhd ? "In 4K" : "Alle", () -> show(a, nav, "Auswahl", only)));
        rows.add(new Overlays.Row("Tonspur", tone, () -> show(a, nav, "Tonspur", ton)));
        rows.add(new Overlays.Row("Jahrzehnt", g.decade == 0 ? "Alle" : g.decade + "er", () -> show(a, nav, "Jahrzehnt", years)));
        rows.add(new Overlays.Row("Freigabe", age(at), () -> show(a, nav, "Freigabe", age)));
        if (!label(g).equals("Filter")) rows.add(new Overlays.Row("Zurücksetzen", null, () -> { g.resume = g.uhd = false; g.audio = null; g.decade = 0; g.fsk = RatingFilter.ALL; done.run(); }));
        show(a, nav, "Filter", rows);
    }

    private static String age(int i) { return i == 0 ? "Alle" : "bis " + RatingFilter.NAMES[i]; }

    private static void show(Activity a, Nav nav, String title, List<Overlays.Row> rows) {
        if (a instanceof PhoneActivity) { nav.showOverlay(PhoneRows.sheet((PhoneActivity) a, title, rows)); return; }
        rows.add(0, Overlays.Row.head(title));
        nav.showOverlay(Overlays.menu(a, nav, rows, Dim.PANEL_W, -1, LibraryView.MARGIN, 148, 340));
    }

    /** The letters that occur, seven in a line; `go` gets the letter and the place of its first title. */
    static void letters(Activity a, Nav nav, List<int[]> found, BiConsumer<Character, Integer> go) {
        final boolean phone = a instanceof PhoneActivity;
        final List<View> cells = new ArrayList<>();
        final int h = Ui.dp(phone ? 48 : Dim.U38);
        LinearLayout pad = new LinearLayout(a);
        pad.setOrientation(LinearLayout.VERTICAL);
        int side = Ui.dp(phone ? P.EDGE : Dim.U8);
        pad.setPadding(side, side, side, side);
        LinearLayout line = null;
        for (int[] f : found) {
            if (cells.size() % PER_LINE == 0) { line = new LinearLayout(a); pad.addView(line, new LinearLayout.LayoutParams(-1, h)); }
            TextView t = Ui.text(a, String.valueOf((char) f[0]), phone ? 18 : Dim.T_BODY, Ui.TEXT, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            Runnable pick = () -> { nav.closeOverlay(); go.accept((char) f[0], f[1]); };
            if (phone) PhoneRows.tap(t, pick, null);
            else {
                t.setFocusable(true);
                t.setOnFocusChangeListener((v, on) -> v.setBackground(on ? Ui.box(0x33FFFFFF, Dim.R_CARD, 0, 0) : null));
                Press.click(t, 1f, .97f, pick);
            }
            line.addView(t, phone ? new LinearLayout.LayoutParams(0, -1, 1f) : new LinearLayout.LayoutParams(h, -1));
            cells.add(t);
        }
        if (phone) {
            while (line != null && line.getChildCount() < PER_LINE) line.addView(new View(a), new LinearLayout.LayoutParams(0, -1, 1f));
            nav.showOverlay(PhoneRows.sheet((PhoneActivity) a, "Zum Buchstaben", new ArrayList<>(), pad));
            return;
        }
        Overlay o = new Overlay(a) {
            @Override boolean handleKey(KeyEvent e) {
                int k = e.getKeyCode(), at = cells.indexOf(a.getCurrentFocus());
                int step = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : k == KeyEvent.KEYCODE_DPAD_UP ? -PER_LINE : k == KeyEvent.KEYCODE_DPAD_DOWN ? PER_LINE : 0;
                if (step == 0) return false;
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    int to = at + step, last = cells.size() - 1;
                    if (step == PER_LINE && to > last && at / PER_LINE < last / PER_LINE) to = last; // the last line is shorter
                    if (to >= 0 && to <= last) cells.get(to).requestFocus();
                }
                return true;
            }
            @Override View first() { return cells.isEmpty() ? null : cells.get(0); }
        };
        pad.setBackground(Glass.menu(Dim.R_PANEL));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP);
        lp.topMargin = Ui.dp(148);
        lp.rightMargin = Ui.dp(LibraryView.MARGIN);
        o.addView(pad, lp);
        nav.showOverlay(o);
    }
}
