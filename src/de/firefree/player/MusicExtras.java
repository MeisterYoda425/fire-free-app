package de.firefree.player;

import android.app.Activity;
import android.view.View;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Menus of the DJ and of the automatic playlists: the TV's menu panel (`nav` set) or the phone's bottom sheet (`nav` null). */
final class MusicExtras {
    private MusicExtras() {}

    static final int VOICE_REQUEST = 4712; // PhoneActivity.onActivityResult
    static final String DJ_ID = "dj", NEW_RULE_ID = "newrule";

    static JSONObject djItem() { return item(DJ_ID, "DJ", "Spielt und erzählt"); }

    static JSONObject newRuleItem() { return item(NEW_RULE_ID, "Auto-Playlist", "Nach deinen Regeln"); }

    private static JSONObject item(String id, String name, String sub) {
        try { return new JSONObject().put("Id", id).put("Name", name).put("Type", "Playlist").put("Sub", sub); } catch (Exception e) { return new JSONObject(); }
    }

    private static final class M {
        final String label, small;
        final Runnable run;
        boolean checked, first;
        M(String label, String small, Runnable run) { this.label = label; this.small = small; this.run = run; }
    }

    private static void menu(Activity a, Nav nav, String title, String text, List<M> items) {
        if (nav == null) {
            PhoneSheet s = PhoneSheet.of((PhoneActivity) a).header(null, title, "");
            if (!text.isEmpty()) { // a moderation is longer than the header's one line
                android.widget.TextView t = Ui.text(a, text, P.T_BODY, Ui.TEXT2, Ui.REGULAR);
                t.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), Ui.dp(P.S2));
                s.top(t);
            }
            for (M m : items) s.row(-1, m.label, m.small, m.run).checked(m.checked);
            s.show();
            return;
        }
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head(title));
        for (String line : wrap(text, 44)) rows.add(Overlays.Row.head(line));
        for (M m : items) {
            Overlays.Row r = new Overlays.Row(m.label, m.small, m.run).checked(m.checked);
            rows.add(m.first ? r.first() : r);
        }
        Overlays.menuAt(a, nav, rows);
    }

    private static List<String> wrap(String s, int width) {
        List<String> r = new ArrayList<>();
        String line = "";
        for (String w : s.split(" ")) {
            if (!line.isEmpty() && line.length() + w.length() >= width) { r.add(line); line = ""; }
            line += (line.isEmpty() ? "" : " ") + w;
        }
        if (!line.isEmpty()) r.add(line);
        return r;
    }

    // ------------------------------------------------------------------ DJ

    /** Opens the DJ's page; he starts when he is not at work yet. */
    static void dj(Activity a) { if (a instanceof MainActivity) ((MainActivity) a).openDj(); else ((PhoneActivity) a).openDj(); }

    // ------------------------------------------------------------------ automatic playlists

    /** Long press on a rule tile. */
    static void ruleMenu(Activity a, Jf jf, Nav nav, String ruleId, Runnable open, Runnable done) {
        for (TasteLogic.Rule r : Taste.rules(jf)) {
            if (!r.id.equals(ruleId)) continue;
            List<M> l = new ArrayList<>();
            if (open != null) l.add(new M("Öffnen", null, open));
            l.add(new M("Umbenennen", null, () -> askName(a, nav, r.name, n -> { r.name = n; Taste.saveRule(jf, r, false); done.run(); })));
            l.add(new M("Regeln ändern", null, () -> edit(a, jf, nav, r, 0, done)));
            l.add(new M("Löschen", null, () -> { Taste.saveRule(jf, r, true); done.run(); }));
            menu(a, nav, r.name, r.describe(), l);
        }
    }

    static void newRule(Activity a, Jf jf, Nav nav, Runnable done) {
        TasteLogic.Rule r = new TasteLogic.Rule();
        r.id = Long.toString(System.currentTimeMillis(), 36);
        edit(a, jf, nav, r, 0, done);
    }

    private static void askName(Activity a, Nav nav, String now, java.util.function.Consumer<String> ok) {
        if (nav == null) PhoneTrackMenu.askLine((PhoneActivity) a, "Name der Playlist", now, "Speichern", ok);
        else TvKeyboard.ask(a, "Name der Playlist", now, n -> { if (!n.trim().isEmpty()) ok.accept(n.trim()); });
    }

    private static String defaultName(TasteLogic.Rule r) {
        String s = ((r.favorite ? "Lieblinge " : "") + r.genre + (r.decade > 0 ? " " + r.decade + "er" : "")).trim();
        return !s.isEmpty() ? s : r.old ? "Lange nicht gehört" : "Meine Mischung";
    }

    /** One row per rule; a press changes it and shows the menu again with the focus on the same row. */
    private static void edit(Activity a, Jf jf, Nav nav, TasteLogic.Rule r, int focus, Runnable done) {
        List<M> l = new ArrayList<>();
        l.add(new M("Genre", r.genre.isEmpty() ? "Alle" : r.genre, () -> genres(a, jf, nav, r, done)));
        l.add(new M("Jahrzehnt", r.decade == 0 ? "Alle" : r.decade + "er", () -> { r.decade = r.decade == 0 ? 1960 : r.decade >= 2020 ? 0 : r.decade + 10; edit(a, jf, nav, r, 1, done); }));
        l.add(new M("Nur Favoriten", r.favorite ? "Ja" : "Nein", () -> { r.favorite = !r.favorite; edit(a, jf, nav, r, 2, done); }));
        l.add(new M("Lange nicht gehört", r.old ? "Ja" : "Nein", () -> { r.old = !r.old; edit(a, jf, nav, r, 3, done); }));
        l.add(new M("Anzahl", r.count + " Titel", () -> { r.count = r.count >= 200 ? 25 : r.count * 2; edit(a, jf, nav, r, 4, done); }));
        l.add(new M("Speichern", r.name.isEmpty() ? null : r.name, () -> {
            if (!r.name.isEmpty()) { Taste.saveRule(jf, r, false); done.run(); return; }
            askName(a, nav, defaultName(r), n -> { r.name = n; Taste.saveRule(jf, r, false); done.run(); });
        }));
        l.get(focus).first = true;
        later(a, () -> menu(a, nav, "Auto-Playlist", "", l));
    }

    private static void genres(Activity a, Jf jf, Nav nav, TasteLogic.Rule r, Runnable done) {
        new Thread(() -> {
            List<String> names = new ArrayList<>();
            try {
                for (JSONObject o : new MusicApi(jf).list("/MusicGenres?userId=" + jf.user() + "&Recursive=true&SortBy=SortName" + jf.musicScope())) names.add(o.optString("Name"));
            } catch (Exception ignored) {}
            a.runOnUiThread(() -> {
                List<M> l = new ArrayList<>();
                names.add(0, "");
                for (String g : names) {
                    M m = new M(g.isEmpty() ? "Alle" : g, null, () -> { r.genre = g; edit(a, jf, nav, r, 0, done); });
                    m.checked = g.equals(r.genre);
                    l.add(m);
                }
                if (!a.isFinishing()) menu(a, nav, "Genre", "", l);
            });
        }, "ff-genres").start();
    }

    /** After the menu or sheet that was just pressed has closed. */
    private static void later(Activity a, Runnable r) {
        View v = a.getWindow().getDecorView();
        v.postDelayed(() -> { if (!a.isFinishing()) r.run(); }, 60);
    }
}
