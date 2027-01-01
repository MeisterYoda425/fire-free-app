package de.firefree.player;

import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Admin: edit one title of the library. Sub-pages of PhoneAdmin: details (AdminForm), pictures, picture search and identify.
 * Pictures of the search come straight from the providers (no token goes there, Img sends none); the server downloads the chosen one itself.
 */
final class ItemEdit {
    private ItemEdit() {}

    static String changed; // id of a title edited just now: its page loads again (main thread only)
    static volatile boolean may; // this account may edit titles; asked again by every place that offers it
    private static final int INK = Ui.INK3;
    private static final String[] TYPES = {"Primary", "Backdrop", "Logo", "Thumb", "Banner"}, NAMES = {"Poster", "Hintergrund", "Logo", "Vorschaubild", "Banner"};

    /** Asks the server in the background; `yes` runs on the main thread when the account may edit. */
    static void ask(Jf jf, Runnable yes) {
        Img.POOL.execute(() -> {
            String who = jf.user();
            boolean ok;
            try { ok = AdminLogic.isAdmin(jf.http("GET", "/Users/Me", null)); } catch (Exception e) { return; } // offline: as last heard
            if (!jf.connected() || !who.equals(jf.user())) return; // signed out meanwhile: the answer is for nobody
            may = ok;
            if (ok && yes != null) Img.MAIN.post(yes);
        });
    }

    static void menu(PhoneActivity a, String id, String name, String type) {
        PhoneSheet s = PhoneSheet.of(a).header(null, name, "Bearbeiten");
        s.row(-1, "Angaben", "Titel, Beschreibung, Jahr, Genres …", () -> a.push(new PhoneAdmin(a, PhoneAdmin.ITEM, id, name)));
        s.row(-1, "Bilder", "Poster, Hintergrund, Logo …", () -> a.push(new PhoneAdmin(a, PhoneAdmin.PICS, id, name)));
        if (canIdentify(type)) s.row(-1, "Identifizieren", "Den richtigen Titel suchen und zuordnen", () -> a.push(new PhoneAdmin(a, PhoneAdmin.IDENT, id, name)));
        s.row(-1, "Fehlende Angaben laden", null, () -> refresh(a, id, false));
        s.row(-1, "Alles neu laden", "Ersetzt Angaben und Bilder", () -> {
            PhoneSheet q = PhoneSheet.of(a).header(null, "Alles neu laden?", "Auch eigene Änderungen werden ersetzt");
            q.row(-1, "Neu laden", null, () -> refresh(a, id, true));
            q.show();
        });
        s.show();
    }

    static boolean canIdentify(String type) { return type != null && type.matches("Movie|Series|BoxSet|Person|MusicAlbum|MusicArtist|MusicVideo|Book"); }

    private static void refresh(PhoneActivity a, String id, boolean all) {
        Img.POOL.execute(() -> {
            String m = "Der Server lädt die Angaben neu";
            try { a.jf.http("POST", "/Items/" + id + "/Refresh?Recursive=true&MetadataRefreshMode=FullRefresh&ImageRefreshMode=FullRefresh&ReplaceAllMetadata=" + all + "&ReplaceAllImages=" + all, null); changedSoon(id); }
            catch (Exception e) { m = PhoneAdmin.reason(e); }
            final String t = m;
            Img.MAIN.post(() -> PhoneTrackMenu.say(a, t));
        });
    }

    private static void changedSoon(String id) { Img.MAIN.post(() -> changed = id); }

    // ------------------------------------------------------------------ pages
    static String fetch(PhoneAdmin p, int tab) throws Exception {
        String[] g = String.valueOf(p.arg).split("\\|"); // every admin page asks here first, most have no title
        switch (tab) {
            case PhoneAdmin.ITEM: case PhoneAdmin.IDENT: return p.jf.http("GET", "/Items/" + g[0] + "?userId=" + p.jf.user(), null);
            case PhoneAdmin.PICS: return p.jf.http("GET", "/Items/" + g[0] + "/Images", null);
            case PhoneAdmin.FINDPIC: return p.jf.http("GET", "/Items/" + g[0] + "/RemoteImages?type=" + g[1] + "&limit=60&includeAllLanguages=true", null, 30_000);
            default: return null;
        }
    }

    static boolean render(PhoneAdmin p, int tab, String json) throws Exception {
        switch (tab) {
            case PhoneAdmin.PICS: pics(p, new JSONArray(json)); return true;
            case PhoneAdmin.FINDPIC: found(p, new JSONObject(json).optJSONArray("Images")); return true;
            case PhoneAdmin.IDENT: identify(p, new JSONObject(json)); return true;
            default: return false;
        }
    }

    private static void done(PhoneAdmin p, String id) { changed = id; p.load(); }

    private static void pics(PhoneAdmin p, JSONArray have) throws Exception {
        for (int k = 0; k < TYPES.length; k++) {
            final String type = TYPES[k], name = NAMES[k];
            List<JSONObject> l = new ArrayList<>();
            for (int i = 0; i < have.length(); i++) if (type.equals(have.getJSONObject(i).optString("ImageType"))) l.add(have.getJSONObject(i));
            LinearLayout c = p.card();
            if (!l.isEmpty()) {
                RoundImage v = new RoundImage(p.a, 0);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(k == 0 ? 190 : 110));
                float w = l.get(0).optInt("Width"), h = l.get(0).optInt("Height");
                lp.width = Math.min(Math.round(lp.height * (w > 0 && h > 0 ? w / h : 1.6f)), p.getResources().getDisplayMetrics().widthPixels - 2 * Ui.dp(P.EDGE + P.S2));
                lp.setMargins(Ui.dp(P.S2), Ui.dp(P.S2), Ui.dp(P.S2), 0);
                c.addView(v, lp);
                Img.into(v, new Jf.Pic(p.jf.base + "/Items/" + p.arg + "/Images/" + type + "?maxHeight=600&quality=85&tag=" + PhoneAdmin.encSafe(l.get(0).optString("ImageTag")), null));
            }
            p.item(c, name, l.isEmpty() ? "Keins vorhanden" : l.size() > 1 ? l.size() + " Bilder" : l.get(0).optInt("Width") + " × " + l.get(0).optInt("Height"), INK, "Ändern", () -> {
                PhoneSheet s = PhoneSheet.of(p.a).header(null, name, p.argName);
                s.row(-1, "Im Internet suchen", null, () -> p.a.push(new PhoneAdmin(p.a, PhoneAdmin.FINDPIC, p.arg + "|" + type, name + " · " + p.argName)));
                s.row(-1, "Eigenes Bild vom Handy", null, () -> p.a.pick("image/*", u -> upload(p, type, u)));
                if (!l.isEmpty()) s.row(-1, l.size() > 1 ? "Erstes Bild löschen" : "Löschen", null, () -> p.confirm("Bild löschen?", name + " wird vom Server entfernt.", "Löschen",
                        () -> p.act("DELETE", "/Items/" + p.arg + "/Images/" + type + (type.equals("Backdrop") ? "/0" : ""), null, "Gelöscht", () -> done(p, p.arg))));
                s.show();
            });
        }
    }

    private static void upload(PhoneAdmin p, String type, Uri u) {
        p.io.execute(() -> {
            try { p.act("POST", "/Items/" + p.arg + "/Images/" + type, image(p.a, u), "Bild gespeichert", () -> done(p, p.arg)); }
            catch (Exception e) { p.ui.post(() -> PhoneTrackMenu.say(p.a, e instanceof IllegalArgumentException ? e.getMessage() : "Bild nicht lesbar")); }
        });
    }

    /** A chosen picture as Jf.http sends it; the message of an IllegalArgumentException is for the user. */
    static String image(android.app.Activity a, Uri u) throws Exception {
        try (InputStream in = a.getContentResolver().openInputStream(u)) {
            byte[] b = Jf.readAll(in);
            String mime = a.getContentResolver().getType(u);
            if (mime == null || !mime.matches("image/(jpeg|png|webp|gif)") || b.length > 10 << 20) throw new IllegalArgumentException("Bitte ein JPG, PNG oder WebP bis 10 MB wählen");
            return "data:" + mime + ";base64," + Base64.encodeToString(b, Base64.NO_WRAP);
        }
    }

    /** A provider's picture address in a small size: TMDB lists only originals. */
    static String small(String thumb, String url) {
        return thumb != null && thumb.startsWith("https://") ? thumb : url.replace("image.tmdb.org/t/p/original/", "image.tmdb.org/t/p/w342/");
    }

    private static void found(PhoneAdmin p, JSONArray l) {
        String[] g = p.arg.split("\\|");
        if (l == null || l.length() == 0) { p.note("Dafür wurde nichts gefunden.", INK); return; }
        int cols = g[1].equals("Primary") ? 3 : g[1].equals("Banner") ? 1 : 2, gap = Ui.dp(10), w = (p.getResources().getDisplayMetrics().widthPixels - 2 * Ui.dp(P.EDGE) - (cols - 1) * gap) / cols;
        LinearLayout row = null;
        for (int i = 0; i < l.length(); i++) {
            JSONObject o = l.optJSONObject(i);
            String url = o == null ? "" : o.optString("Url");
            if (!url.startsWith("http")) continue;
            if (row == null || row.getChildCount() == cols) {
                row = new LinearLayout(p.a);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                rl.topMargin = gap;
                p.body.addView(row, rl);
            }
            LinearLayout cell = new LinearLayout(p.a);
            cell.setOrientation(LinearLayout.VERTICAL);
            RoundImage v = new RoundImage(p.a, Ui.dp(10));
            float ow = o.optInt("Width"), oh = o.optInt("Height");
            cell.addView(v, new LinearLayout.LayoutParams(w, Math.round(w / (ow > 0 && oh > 0 ? Math.max(.5f, ow / oh) : cols == 3 ? .667f : 1.78f))));
            TextView t = Ui.text(p.a, (ow > 0 ? (int) ow + " × " + (int) oh + "\n" : "") + o.optString("ProviderName") + (o.isNull("Language") ? "" : " · " + o.optString("Language")), P.T_CAPTION, INK, Ui.REGULAR);
            t.setPadding(0, Ui.dp(Dim.S0), 0, 0);
            cell.addView(t, new LinearLayout.LayoutParams(w, -2));
            cell.setContentDescription("Bild von " + o.optString("ProviderName"));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(w, -2);
            if (row.getChildCount() > 0) cl.leftMargin = gap;
            row.addView(cell, cl);
            Img.into(v, new Jf.Pic(small(o.isNull("ThumbnailUrl") ? null : o.optString("ThumbnailUrl"), url), null));
            PhoneRows.tap(cell, () -> p.act("POST", "/Items/" + g[0] + "/RemoteImages/Download?type=" + g[1] + "&imageUrl=" + PhoneAdmin.encSafe(url), null, "Bild übernommen", () -> { changed = g[0]; p.a.back(); }), null);
        }
    }

    // ------------------------------------------------------------------ identify
    /** "Titel (2010)" or "tt1375666" as the server's search terms. */
    static JSONObject query(String text) throws Exception {
        String t = text.trim();
        JSONObject q = new JSONObject();
        if (t.matches("tt\\d{5,10}")) return q.put("ProviderIds", new JSONObject().put("Imdb", t));
        Matcher m = Pattern.compile("^(.+?)\\s*\\((\\d{4})\\)$").matcher(t);
        if (m.matches()) return q.put("Name", m.group(1)).put("Year", Integer.parseInt(m.group(2)));
        return q.put("Name", t);
    }

    private static void identify(PhoneAdmin p, JSONObject it) {
        String type = it.optString("Type"), start = it.optString("Name") + (it.optInt("ProductionYear") > 0 ? " (" + it.optInt("ProductionYear") + ")" : "");
        p.note("Wähle den richtigen Treffer. Angaben und Bilder werden danach neu geladen.", INK);
        LinearLayout hits = new LinearLayout(p.a);
        hits.setOrientation(LinearLayout.VERTICAL);
        TextView b = p.button("Anders suchen", false);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(P.CTA));
        bl.topMargin = Ui.dp(P.S2);
        p.body.addView(b, bl);
        p.body.addView(hits, new LinearLayout.LayoutParams(-1, -2));
        String[] last = {start};
        PhoneRows.tap(b, () -> p.prompt("Titel suchen", "Titel (Jahr) oder IMDb-Nummer", last[0], InputType.TYPE_CLASS_TEXT, 200, "Suchen", t -> t.trim().isEmpty() ? "Bitte etwas eingeben" : null, t -> { last[0] = t; search(p, type, t, hits); }), null);
        search(p, type, start, hits);
    }

    private static void search(PhoneAdmin p, String type, String text, LinearLayout hits) {
        hits.removeAllViews();
        p.note(hits, "Sucht „" + text + "“ …", INK);
        p.io.execute(() -> {
            JSONArray res;
            String err = null;
            try { res = new JSONArray(p.jf.http("POST", "/Items/RemoteSearch/" + type, new JSONObject().put("SearchInfo", query(text)).put("ItemId", p.arg).toString(), 40_000)); }
            catch (Exception e) { res = new JSONArray(); err = PhoneAdmin.reason(e); }
            final JSONArray r = res;
            final String why = err;
            p.ui.post(() -> {
                if (p.destroyed) return;
                hits.removeAllViews();
                if (r.length() == 0) { p.note(hits, why != null ? why : "Kein Treffer. Versuch es mit dem Originaltitel oder ohne Jahr.", INK); return; }
                for (int i = 0; i < r.length(); i++) hit(p, r.optJSONObject(i), hits);
            });
        });
    }

    private static void hit(PhoneAdmin p, JSONObject o, LinearLayout hits) {
        if (o == null) return;
        LinearLayout row = new LinearLayout(p.a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1));
        RoundImage v = new RoundImage(p.a, Ui.dp(8));
        row.addView(v, new LinearLayout.LayoutParams(Ui.dp(62), Ui.dp(93)));
        if (!o.isNull("ImageUrl")) Img.into(v, new Jf.Pic(small(null, o.optString("ImageUrl")), null));
        String title = o.optString("Name") + (o.optInt("ProductionYear") > 0 ? " (" + o.optInt("ProductionYear") + ")" : ""), ov = o.isNull("Overview") ? "" : o.optString("Overview");
        LinearLayout tx = new LinearLayout(p.a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(Ui.text(p.a, title, P.T_LEAD, Ui.TEXT, Ui.MEDIUM));
        TextView s = Ui.text(p.a, o.optString("SearchProviderName") + (ov.isEmpty() ? "" : " · " + ov), P.T_CAPTION, INK, Ui.REGULAR);
        s.setMaxLines(3);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.addView(s);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S1H);
        row.addView(tx, tl);
        hits.addView(row, new LinearLayout.LayoutParams(-1, -2));
        PhoneRows.tap(row, () -> p.confirm("Als „" + title + "“ zuordnen?", "Angaben und Bilder von „" + p.argName + "“ werden ersetzt.", "Zuordnen", () -> p.io.execute(() -> {
            String m = "Zugeordnet, der Server lädt die Angaben";
            try { p.jf.http("POST", "/Items/RemoteSearch/Apply/" + p.arg + "?replaceAllImages=true", o.toString(), 90_000); changedSoon(p.arg); }
            catch (Exception e) { m = PhoneAdmin.reason(e); }
            final String t = m;
            p.ui.post(() -> { if (p.destroyed) return; PhoneTrackMenu.say(p.a, t); if (p.arg.equals(changed)) p.a.back(); });
        })), null);
    }

    public static void main(String[] x) throws Exception {
        assert query("Heat (1995)").toString().contains("1995") && query("Heat (1995)").getString("Name").equals("Heat") && query(" 1917 ").getString("Name").equals("1917");
        assert query("tt1375666").getJSONObject("ProviderIds").getString("Imdb").equals("tt1375666");
        assert small(null, "https://image.tmdb.org/t/p/original/a.jpg").endsWith("/w342/a.jpg") && small("https://x/t.jpg", "https://x/b.jpg").endsWith("t.jpg") && small("null", "https://x/b.jpg").endsWith("b.jpg");
        assert canIdentify("Series") && !canIdentify("Episode") && !canIdentify(null);
        System.out.println("ItemEdit OK");
    }
}
