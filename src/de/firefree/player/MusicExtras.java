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

    static final String QUIZ_ID = "quiz";

    static JSONObject quizItem() { return item(QUIZ_ID, "Quiz", "1 bis 4 Spieler"); }

    static void quiz(Activity a) { if (a instanceof MainActivity) ((MainActivity) a).openQuiz(); else ((PhoneActivity) a).openQuiz(); }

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

    // ------------------------------------------------------------------ a playlist of the server: name, picture, delete

    /** Counts edits of playlists: a page that shows them loads again when this changed (main thread only). */
    static int listEdits;

    /** Menu to edit a playlist. `done` runs on the main thread with the playlist as it is now, or null when it is gone. */
    static void playlist(Activity a, Jf jf, Nav nav, JSONObject pl, java.util.function.Consumer<JSONObject> done) {
        final String id = pl.optString("Id"), name = pl.optString("Name");
        MusicApi.EDITS.execute(() -> {
            boolean ok = false;
            try { ok = AdminLogic.isAdmin(jf.http("GET", "/Users/Me", null)); } catch (Exception ignored) { /* then without the picture */ }
            final boolean admin = ok; // the server lets only administrators change pictures
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                List<M> l = new ArrayList<>();
                if (admin) l.add(new M("Bild ändern", null, () -> picture(a, jf, nav, pl, done)));
                l.add(new M("Umbenennen", null, () -> askName(a, nav, name, n -> change(a, jf, id, "Umbenannt", done,
                        () -> jf.http("POST", "/Playlists/" + id, new JSONObject().put("Name", n).toString())))));
                l.add(new M("Playlist löschen", null, () -> {
                    List<M> sure = new ArrayList<>();
                    sure.add(new M("Behalten", null, () -> {}));
                    sure.add(new M("Endgültig löschen", null, () -> change(a, jf, id, "Playlist gelöscht", x -> done.accept(null), () -> jf.http("DELETE", "/Items/" + id, null))));
                    menu(a, nav, "„" + name + "“ löschen?", "Die Playlist wird vom Server gelöscht. Die Lieder selbst bleiben.", sure);
                }));
                menu(a, nav, name, "", l);
            });
        });
    }

    private static void picture(Activity a, Jf jf, Nav nav, JSONObject pl, java.util.function.Consumer<JSONObject> done) {
        final String id = pl.optString("Id"), at = "/Items/" + id + "/Images/Primary";
        List<M> l = new ArrayList<>();
        if (nav == null) l.add(new M("Eigenes Bild vom Handy", null, () -> ((PhoneActivity) a).pick("image/*", u -> change(a, jf, id, "Bild gespeichert", done, () -> jf.http("POST", at, ItemEdit.image(a, u), 30_000)))));
        l.add(new M("Cover aus der Playlist", null, () -> MusicApi.EDITS.execute(() -> {
            java.util.LinkedHashMap<String, M> covers = new java.util.LinkedHashMap<>();
            try {
                for (JSONObject t : new MusicApi(jf).playlistTracks(id)) {
                    String al = t.optString("AlbumId"), tag = t.optString("AlbumPrimaryImageTag");
                    if (al.isEmpty() || tag.isEmpty() || covers.containsKey(al) || covers.size() >= 60) continue;
                    covers.put(al, new M(t.optString("Album"), t.optString("AlbumArtist"), () -> change(a, jf, id, "Bild gespeichert", done, () -> {
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(Jf.base + "/Items/" + al + "/Images/Primary?maxHeight=1000&quality=90&format=Jpg&tag=" + tag).openConnection();
                        c.setConnectTimeout(4000);
                        c.setReadTimeout(15_000);
                        try (java.io.InputStream in = c.getInputStream()) {
                            jf.http("POST", at, "data:image/jpeg;base64," + android.util.Base64.encodeToString(Jf.readAll(in), android.util.Base64.NO_WRAP), 30_000);
                        }
                    })));
                }
            } catch (Exception ignored) { /* empty list = message below */ }
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                if (covers.isEmpty()) say(a, "Keine Cover gefunden"); else menu(a, nav, "Cover wählen", "", new ArrayList<>(covers.values()));
            });
        })));
        if (Jf.item(pl).primaryTag != null) l.add(new M("Automatisch aus vier Covern", null, () -> change(a, jf, id, "Bild entfernt", done, () -> jf.http("DELETE", at, null))));
        menu(a, nav, "Bild ändern", "", l);
    }

    private interface Edit { void run() throws Exception; }

    private static void change(Activity a, Jf jf, String id, String said, java.util.function.Consumer<JSONObject> done, Edit e) {
        MusicApi.EDITS.execute(() -> {
            try { e.run(); }
            catch (Exception x) { a.runOnUiThread(() -> say(a, x instanceof IllegalArgumentException ? x.getMessage() : "Hat nicht geklappt")); return; }
            MusicApi api = new MusicApi(jf);
            api.dc().remove(api.key("m", "m_lists"));
            JSONObject now = null;
            try { now = new JSONObject(jf.http("GET", "/Items/" + id + "?userId=" + jf.user(), null)); } catch (Exception ignored) { /* deleted */ }
            final JSONObject o = now;
            a.runOnUiThread(() -> { listEdits++; if (a.isDestroyed()) return; say(a, said); done.accept(o); });
        });
    }

    private static void say(Activity a, String s) { android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_SHORT).show(); }

    // ------------------------------------------------------------------ automatic playlists

    /** Long press on a rule tile. */
    static void ruleMenu(Activity a, Jf jf, Nav nav, String ruleId, Runnable open, Runnable done) {
        for (TasteLogic.Rule r : Taste.rules(jf)) {
            if (!r.id.equals(ruleId)) continue;
            List<M> l = new ArrayList<>();
            if (open != null) l.add(new M("Öffnen", null, open));
            l.add(new M("Umbenennen", null, () -> askName(a, nav, r.name, n -> { r.name = n; Taste.saveRule(jf, r, false); done.run(); })));
            l.add(new M("Regeln ändern", null, () -> edit(a, jf, nav, r, 0, done)));
            l.add(new M("Löschen", null, () -> {
                List<M> sure = new ArrayList<>();
                sure.add(new M("Behalten", null, () -> {}));
                sure.add(new M("Endgültig löschen", null, () -> { Taste.saveRule(jf, r, true); done.run(); }));
                menu(a, nav, "„" + r.name + "“ löschen?", "Die Lieder selbst bleiben.", sure);
            }));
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
