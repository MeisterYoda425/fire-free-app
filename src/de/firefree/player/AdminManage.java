package de.firefree.player;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The editing pages of the administration (PhoneAdmin shows and drives them): users, libraries, plugins, catalogue, repositories, server /
 * encoding / network configuration, API keys, backups, and the stand-alone editors for a user's rights and a library's options.
 * Everything that deletes or changes access asks first; requests run off the UI thread through PhoneAdmin.act / p.io; passwords and keys are
 * never kept or logged (a key is shown in full once, right after it was created).
 */
final class AdminManage {
    private static final int RED = 0xFFFF6B6B, ORANGE = 0xFFFFB454, GREEN = 0xFF1ED760;
    private final PhoneAdmin p; // only stored here: PhoneAdmin is still being constructed
    private AdminForm form;
    private JSONArray catalog = new JSONArray(), installed = new JSONArray();
    private String catQuery = "";

    AdminManage(PhoneAdmin p) { this.p = p; }

    boolean dirty() { return form != null && form.dirty(); }

    private static String enc(String v) { return PhoneAdmin.encSafe(v); }

    private void say(String m) { PhoneTrackMenu.say(p.a, m); }

    // ------------------------------------------------------------------ requests

    /** The data of a page, or null if the page is not one of this class. */
    String fetch(int tab) throws Exception {
        Jf jf = p.jf;
        switch (tab) {
            case PhoneAdmin.USERS: return jf.http("GET", "/Users", null);
            case PhoneAdmin.LIBS: {
                JSONArray f = new JSONArray(jf.http("GET", "/Library/VirtualFolders", null));
                JSONObject n = new JSONObject();
                for (int i = 0; i < f.length(); i++) {
                    JSONObject l = f.getJSONObject(i);
                    String t = PhoneAdmin.countType(l.optString("CollectionType", null)), id = l.optString("ItemId", "");
                    if (t == null || id.isEmpty()) continue;
                    try {
                        n.put(id, new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&ParentId=" + id + "&Recursive=true&Limit=0&IncludeItemTypes=" + t, null, 20000)).optInt("TotalRecordCount", -1));
                    } catch (Exception ignored) { /* count stays blank */ }
                }
                return new JSONObject().put("f", f).put("n", n).toString();
            }
            case PhoneAdmin.PLUGINS: {
                JSONObject o = new JSONObject().put("p", new JSONArray(jf.http("GET", "/Plugins", null))).put("i", new JSONObject(jf.http("GET", "/System/Info", null)));
                try { o.put("cfg", new JSONArray(jf.http("GET", "/web/ConfigurationPages", null, 12000))); } catch (Exception ignored) { /* no settings buttons */ }
                try { o.put("pk", new JSONArray(jf.http("GET", "/Packages", null, 20000))); } catch (Exception ignored) { /* no update hints */ }
                return o.toString();
            }
            case PhoneAdmin.CATALOG:
                return new JSONObject().put("pk", new JSONArray(jf.http("GET", "/Packages", null, 20000))).put("p", new JSONArray(jf.http("GET", "/Plugins", null))).toString();
            case PhoneAdmin.REPOS: return jf.http("GET", "/Repositories", null);
            case PhoneAdmin.CFG: return jf.http("GET", "/System/Configuration", null);
            case PhoneAdmin.ENC: return jf.http("GET", "/System/Configuration/encoding", null);
            case PhoneAdmin.NET: return jf.http("GET", "/System/Configuration/network", null);
            case PhoneAdmin.KEYS: return jf.http("GET", "/Auth/Keys", null);
            case PhoneAdmin.BACKUPS: return jf.http("GET", "/Backup", null);
            case PhoneAdmin.POLICY: {
                JSONObject o = new JSONObject().put("u", new JSONObject(jf.http("GET", "/Users/" + enc(p.arg), null))).put("f", new JSONArray(jf.http("GET", "/Library/VirtualFolders", null)));
                try { o.put("r", new JSONArray(jf.http("GET", "/Localization/ParentalRatings", null))); } catch (Exception ignored) { /* no rating list */ }
                return o.toString();
            }
            case PhoneAdmin.LIBOPT: return jf.http("GET", "/Library/VirtualFolders", null);
            default: return ItemEdit.fetch(p, tab);
        }
    }

    /** Draws a page into p.body (already cleared); false = not one of ours. */
    boolean render(int tab, String json) throws Exception {
        form = null;
        switch (tab) {
            case PhoneAdmin.USERS: users(new JSONArray(json)); return true;
            case PhoneAdmin.LIBS: libs(new JSONObject(json)); return true;
            case PhoneAdmin.PLUGINS: plugins(new JSONObject(json)); return true;
            case PhoneAdmin.CATALOG: catalog(new JSONObject(json)); return true;
            case PhoneAdmin.REPOS: repos(new JSONArray(json)); return true;
            case PhoneAdmin.CFG: config(json, "/System/Configuration", AdminLogic.CONFIG_SPEC, null, false); return true;
            case PhoneAdmin.ENC: config(json, "/System/Configuration/encoding", AdminLogic.ENC_SPEC,
                    "Falsche Hardware-Einstellungen können dazu führen, dass Videos nicht mehr transcodiert werden und die Wiedergabe abbricht.", false); return true;
            case PhoneAdmin.NET: config(json, "/System/Configuration/network", AdminLogic.NET_SPEC,
                    "Du kannst dich aussperren: ein falscher Port, erzwungenes HTTPS ohne Zertifikat oder ein falsches Netz machen den Server für diese App und alle Geräte unerreichbar. Der Server übernimmt manche Änderungen erst nach einem Neustart.", true); return true;
            case PhoneAdmin.KEYS: keys(new JSONObject(json)); return true;
            case PhoneAdmin.BACKUPS: backups(new JSONArray(json)); return true;
            case PhoneAdmin.POLICY: policy(new JSONObject(json)); return true;
            case PhoneAdmin.LIBOPT: libOptions(new JSONArray(json)); return true;
            case PhoneAdmin.ITEM: item(new JSONObject(json)); return true;
            default: return ItemEdit.render(p, tab, json);
        }
    }

    // ------------------------------------------------------------------ configuration forms

    private void config(String json, String path, String spec, String warn, boolean network) throws Exception {
        if (network) p.note("Achtung: falsche Werte hier sperren dich vom Server aus.", ORANGE);
        form = new AdminForm(p, AdminLogic.fields(spec), new JSONObject(json), path, JSONObject::toString, warn, false);
        form.render();
    }

    /** Details of one title: the whole object goes back to the server, so whatever is not shown here stays as it is. */
    private void item(JSONObject it) throws Exception {
        List<AdminLogic.Field> l = AdminLogic.fields(AdminLogic.itemSpec(it.optString("Type")));
        boolean song = "Audio".equals(it.optString("Type"));
        if (song) { it.put("artistText", String.join("; ", names(it, "ArtistItems"))); it.put("albumArtistText", String.join("; ", names(it, "AlbumArtists"))); }
        for (AdminLogic.Field f : l) if (!it.has(f.key)) it.put(f.key, f.type.equals("l") ? new JSONArray() : JSONObject.NULL); // an empty field can be filled in, too; a list stays a list
        form = new AdminForm(p, l, it, "/Items/" + enc(p.arg), song ? AdminManage::songBody : JSONObject::toString,
                song ? "Die Angaben ändern sich auf dem Server, für alle Benutzer." : null, false);
        form.onSaved = () -> ItemEdit.changed = p.arg;
        form.render();
    }

    private static List<String> names(JSONObject it, String key) {
        List<String> l = new ArrayList<>();
        JSONArray a = it.optJSONArray(key);
        for (int i = 0; a != null && i < a.length(); i++) l.add(a.optJSONObject(i).optString("Name"));
        return l;
    }

    /** The two name fields go back as the server's lists; `o` keeps them, the form shows them again. */
    private static String songBody(JSONObject o) {
        try {
            JSONObject out = new JSONObject(o.toString());
            for (String[] k : new String[][] {{"artistText", "ArtistItems"}, {"albumArtistText", "AlbumArtists"}}) {
                String[] typed = AdminLogic.people(out.isNull(k[0]) ? "" : out.optString(k[0]), names(out, k[1]));
                out.remove(k[0]);
                if (typed == null) continue;
                JSONArray a = new JSONArray();
                for (String n : typed) a.put(new JSONObject().put("Name", n));
                out.put(k[1], a);
            }
            return out.toString();
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); } // AdminForm says "Fehlgeschlagen"
    }

    private void policy(JSONObject o) throws Exception {
        JSONObject u = o.getJSONObject("u"), pol = u.getJSONObject("Policy");
        boolean self = !AdminLogic.canEditUser(p.arg, p.jf.user());
        List<AdminLogic.Field> fl = AdminLogic.fields(AdminLogic.POLICY_SPEC);
        JSONArray folders = o.getJSONArray("f");
        for (AdminLogic.Field f : fl) {
            if (f.key.equals("EnabledFolders")) {
                f.vals = new String[folders.length()];
                f.names = new String[folders.length()];
                for (int i = 0; i < folders.length(); i++) { f.vals[i] = folders.getJSONObject(i).optString("ItemId", ""); f.names[i] = folders.getJSONObject(i).optString("Name", "?"); }
            } else if (f.key.equals("MaxParentalRating")) {
                List<String> v = new ArrayList<>(), n = new ArrayList<>();
                v.add(""); n.add("Keine Begrenzung");
                JSONArray r = o.optJSONArray("r");
                List<JSONObject> rs = new ArrayList<>();
                for (int i = 0; r != null && i < r.length(); i++) rs.add(r.getJSONObject(i));
                Collections.sort(rs, Comparator.comparingInt(x -> x.optInt("Value", 0)));
                for (JSONObject x : rs) {
                    String val = String.valueOf(x.optInt("Value", 0));
                    if (!v.contains(val)) { v.add(val); n.add(x.optString("Name", val)); }
                }
                f.vals = v.toArray(new String[0]);
                f.names = n.toArray(new String[0]);
            }
        }
        if (self) p.note("Das ist dein eigenes Konto: Administrator-Recht und Aktivierung sind gesperrt, damit du dich nicht aussperrst.", ORANGE);
        form = new AdminForm(p, fl, pol, "/Users/" + enc(p.arg) + "/Policy", JSONObject::toString, null, self);
        form.render();
    }

    private void libOptions(JSONArray folders) throws Exception {
        JSONObject lib = null;
        for (int i = 0; i < folders.length(); i++) if (AdminLogic.normId(folders.getJSONObject(i).optString("ItemId", "")).equals(AdminLogic.normId(p.arg))) lib = folders.getJSONObject(i);
        if (lib == null || lib.optJSONObject("LibraryOptions") == null) { p.note("Diese Bibliothek gibt es nicht mehr.", RED); return; }
        final String id = lib.optString("ItemId", p.arg);
        form = new AdminForm(p, AdminLogic.fields(AdminLogic.LIBOPT_SPEC), lib.getJSONObject("LibraryOptions"), "/Library/VirtualFolders/LibraryOptions", o -> {
            try { return new JSONObject().put("Id", id).put("LibraryOptions", o).toString(); } catch (Exception e) { return "{}"; }
        }, null, false);
        form.render();
    }

    // ------------------------------------------------------------------ users

    private void users(JSONArray arr) throws Exception {
        TimeZone tz = TimeZone.getDefault();
        LinearLayout c0 = p.card();
        p.item(c0, "Benutzer anlegen", null, 0, null, this::createUser);
        LinearLayout c = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject u = arr.getJSONObject(i);
            if (c == null) c = p.card();
            JSONObject pol = u.optJSONObject("Policy");
            boolean admin = pol != null && pol.optBoolean("IsAdministrator"), off = pol != null && pol.optBoolean("IsDisabled");
            p.item(c, u.optString("Name", "?"), "Zuletzt aktiv: " + AdminLogic.fmtDate(u.optString("LastActivityDate", ""), tz) + (off ? " · deaktiviert" : ""),
                    off ? ORANGE : Ui.INK3, admin ? "Administrator" : null, () -> userMenu(u));
        }
        if (c == null) p.note("Keine Benutzer.", Ui.INK3);
    }

    private void createUser() {
        p.prompt("Neuer Benutzer", "Name", "", InputType.TYPE_CLASS_TEXT, 80, "Weiter", t -> AdminLogic.validName(t) ? null : "Bitte einen Namen eingeben", name -> {
            final String n = name.trim();
            p.prompt("Passwort für " + n, "Passwort", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 256, "Anlegen",
                    t -> AdminLogic.validPassword(t) ? null : "Bitte ein Passwort eingeben", pw -> {
                        try { p.act("POST", "/Users/New", new JSONObject().put("Name", n).put("Password", pw).toString(), "Benutzer angelegt", p::load); }
                        catch (Exception e) { say("Fehlgeschlagen"); }
                    });
        });
    }

    private void userMenu(JSONObject u) {
        JSONObject pol = u.optJSONObject("Policy");
        final String id = u.optString("Id", ""), name = u.optString("Name", "?");
        TimeZone tz = TimeZone.getDefault();
        final boolean off = pol != null && pol.optBoolean("IsDisabled"), dl = pol != null && pol.optBoolean("EnableContentDownloading", true);
        boolean admin = pol != null && pol.optBoolean("IsAdministrator"), remote = pol == null || pol.optBoolean("EnableRemoteAccess", true);
        String rating = pol == null || pol.isNull("MaxParentalRating") || !pol.has("MaxParentalRating") ? "keine Begrenzung" : "Stufe " + pol.optInt("MaxParentalRating");
        final boolean other = AdminLogic.canEditUser(id, p.jf.user());
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Letzte Anmeldung: " + AdminLogic.fmtDate(u.optString("LastLoginDate", ""), tz) + "\nLetzte Aktivität: " + AdminLogic.fmtDate(u.optString("LastActivityDate", ""), tz)
                + "\nAdministrator: " + (admin ? "ja" : "nein") + " · Deaktiviert: " + (off ? "ja" : "nein") + "\nRemote-Zugriff: " + (remote ? "ja" : "nein")
                + " · Downloads: " + (dl ? "ja" : "nein") + "\nAltersfreigabe: " + rating + (other ? "" : "\nDas ist dein Konto.")));
        rows.add(new Overlays.Row("Rechte und Zugriff bearbeiten", null, () -> p.a.push(new PhoneAdmin(p.a, PhoneAdmin.POLICY, id, name))));
        rows.add(new Overlays.Row("Umbenennen", null, () -> rename(id, name)));
        if (other) {
            rows.add(new Overlays.Row("Passwort setzen", null, () -> setPassword(id, name)));
            rows.add(new Overlays.Row(off ? "Benutzer aktivieren" : "Benutzer deaktivieren", null, () -> p.confirm(name, off ? "Der Benutzer kann sich wieder anmelden." : "Der Benutzer wird gesperrt und kann sich nicht mehr anmelden.",
                    off ? "Aktivieren" : "Deaktivieren", () -> setPolicy(id, "IsDisabled", !off))).color(off ? 0 : RED));
            rows.add(new Overlays.Row(dl ? "Downloads sperren" : "Downloads erlauben", null, () -> p.confirm(name, dl ? "Der Benutzer darf keine Inhalte mehr herunterladen." : "Der Benutzer darf Inhalte herunterladen.",
                    dl ? "Sperren" : "Erlauben", () -> setPolicy(id, "EnableContentDownloading", !dl))));
            rows.add(new Overlays.Row("Passwort entfernen", null, () -> p.confirm(name, "Das Passwort wird gelöscht. Der Benutzer kann sich danach ohne Passwort anmelden.", "Passwort entfernen",
                    () -> p.act("POST", "/Users/" + enc(id) + "/Password", "{\"ResetPassword\":true}", "Passwort entfernt", null))).color(RED));
            rows.add(new Overlays.Row("Benutzer löschen", null, () -> p.confirm("„" + name + "“ löschen?", "Der Benutzer mit allen Einstellungen und Wiedergabeständen wird gelöscht. Das lässt sich nicht rückgängig machen.",
                    "Endgültig löschen", () -> p.act("DELETE", "/Users/" + enc(id), null, "Benutzer gelöscht", p::load))).color(RED));
        }
        p.a.showOverlay(PhoneRows.sheet(p.a, name, rows));
    }

    private void rename(String id, String old) {
        p.prompt("Benutzer umbenennen", "Name", old, InputType.TYPE_CLASS_TEXT, 80, "Umbenennen", t -> AdminLogic.validName(t) ? null : "Bitte einen Namen eingeben", name -> {
            final String n = name.trim();
            if (n.equals(old)) return;
            p.io.execute(() -> {
                String res;
                boolean ok = true;
                try {
                    JSONObject u = new JSONObject(p.jf.http("GET", "/Users/" + enc(id), null));
                    u.put("Name", n);
                    p.jf.http("POST", "/Users?userId=" + enc(id), u.toString());
                    res = "Umbenannt";
                } catch (Exception e) { ok = false; res = PhoneAdmin.reason(e).equals("Server nicht erreichbar") ? "Fehlgeschlagen" : PhoneAdmin.reason(e); }
                final String m = res;
                final boolean g = ok;
                p.ui.post(() -> { if (p.destroyed) return; say(m); if (g) p.load(); });
            });
        });
    }

    private void setPassword(String id, String name) {
        if (!AdminLogic.canEditUser(id, p.jf.user())) return;
        p.prompt("Neues Passwort für " + name, "Passwort", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 256, "Setzen",
                t -> AdminLogic.validPassword(t) ? null : "Bitte ein Passwort eingeben", pw -> {
                    try { p.act("POST", "/Users/" + enc(id) + "/Password", new JSONObject().put("NewPw", pw).put("ResetPassword", false).toString(), "Passwort gesetzt", null); }
                    catch (Exception e) { say("Fehlgeschlagen"); }
                });
    }

    /** One flag of a user: fresh policy from the server, only that key changed, the whole object posted back. */
    private void setPolicy(String id, String key, boolean v) {
        if (!AdminLogic.canEditUser(id, p.jf.user()) && (key.equals("IsDisabled") || key.equals("IsAdministrator"))) return; // never the signed-in admin
        p.io.execute(() -> {
            String res;
            boolean good = true;
            try {
                JSONObject pol = new JSONObject(p.jf.http("GET", "/Users/" + enc(id), null)).getJSONObject("Policy");
                p.jf.http("POST", "/Users/" + enc(id) + "/Policy", AdminLogic.setFlag(pol.toString(), key, v));
                res = "Gespeichert";
            } catch (Exception e) { good = false; res = PhoneAdmin.reason(e).equals("Server nicht erreichbar") ? "Fehlgeschlagen" : PhoneAdmin.reason(e); }
            final String msg = res;
            final boolean g = good;
            p.ui.post(() -> { if (p.destroyed) return; say(msg); if (g) p.load(); });
        });
    }

    // ------------------------------------------------------------------ libraries

    private void libs(JSONObject o) throws Exception {
        JSONArray f = o.getJSONArray("f");
        JSONObject n = o.getJSONObject("n");
        LinearLayout c0 = p.card();
        p.item(c0, "Bibliothek hinzufügen", null, 0, null, this::addLibrary);
        LinearLayout c = null;
        for (int i = 0; i < f.length(); i++) {
            JSONObject l = f.getJSONObject(i);
            if (c == null) c = p.card();
            String ct = l.optString("CollectionType", null), id = l.optString("ItemId", ""), name = l.optString("Name", "?");
            JSONArray loc = l.optJSONArray("Locations");
            StringBuilder sub = new StringBuilder(PhoneAdmin.typeName(ct));
            if (n.has(id) && n.optInt(id, -1) >= 0) sub.append(" · ").append(AdminLogic.fmtCount(n.optInt(id))).append(PhoneAdmin.countLabel(ct));
            for (int k = 0; loc != null && k < loc.length(); k++) sub.append('\n').append(loc.optString(k));
            p.item(c, name, sub.toString(), Ui.INK3, null, id.isEmpty() ? null : () -> libraryMenu(l));
        }
        if (c == null) p.note("Keine Bibliotheken.", Ui.INK3);
    }

    private void libraryMenu(JSONObject l) {
        final String id = l.optString("ItemId", ""), name = l.optString("Name", "?");
        final JSONArray loc = l.optJSONArray("Locations") == null ? new JSONArray() : l.optJSONArray("Locations");
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(new Overlays.Row("Scannen", null, () -> p.confirm(name, "Nach neuen und geänderten Dateien suchen?", "Scannen",
                () -> p.act("POST", "/Items/" + enc(id) + "/Refresh?Recursive=true&MetadataRefreshMode=Default&ImageRefreshMode=Default", null, "Scan gestartet", null))));
        rows.add(new Overlays.Row("Metadaten komplett neu laden", null, () -> p.confirm(name, "Alle Metadaten und Bilder werden neu von den Quellen geladen. Das dauert lange und belastet den Server.",
                "Komplett neu laden", () -> p.act("POST", "/Items/" + enc(id) + "/Refresh?Recursive=true&MetadataRefreshMode=FullRefresh&ImageRefreshMode=FullRefresh&ReplaceAllMetadata=false", null, "Aktualisierung gestartet", null))).color(RED));
        rows.add(new Overlays.Row("Optionen", null, () -> p.a.push(new PhoneAdmin(p.a, PhoneAdmin.LIBOPT, id, name))));
        rows.add(new Overlays.Row("Umbenennen", null, () -> renameLibrary(name)));
        rows.add(new Overlays.Row("Ordner hinzufügen", null, () -> pickPath(path -> p.act("POST", "/Library/VirtualFolders/Paths?refreshLibrary=true",
                pathBody(name, path), "Ordner hinzugefügt", p::load))));
        for (int i = 0; i < loc.length(); i++) {
            final String path = loc.optString(i);
            rows.add(new Overlays.Row("Ordner entfernen: " + path, null, () -> p.confirm(name, "Der Ordner „" + path + "“ wird aus der Bibliothek genommen (die Dateien bleiben liegen).", "Ordner entfernen",
                    () -> p.act("DELETE", "/Library/VirtualFolders/Paths?name=" + enc(name) + "&path=" + enc(path) + "&refreshLibrary=true", null, "Ordner entfernt", p::load))).color(RED));
        }
        rows.add(new Overlays.Row("Bibliothek entfernen", null, () -> removeLibrary(name)).color(RED));
        p.a.showOverlay(PhoneRows.sheet(p.a, name, rows));
    }

    private static String pathBody(String name, String path) {
        try { return new JSONObject().put("Name", name).put("PathInfo", new JSONObject().put("Path", path)).toString(); } catch (Exception e) { return "{}"; }
    }

    private void renameLibrary(String old) {
        p.prompt("Bibliothek umbenennen", "Name", old, InputType.TYPE_CLASS_TEXT, 80, "Umbenennen", t -> AdminLogic.validLibraryName(t) ? null : "Kein leerer Name, keine Zeichen wie / \\ : * ? \" < > |", name -> {
            if (name.trim().equals(old)) return;
            p.act("POST", "/Library/VirtualFolders/Name?name=" + enc(old) + "&newName=" + enc(name.trim()) + "&refreshLibrary=true", null, "Umbenannt", p::load);
        });
    }

    /** Strong confirmation: the library's name has to be typed. The media files stay where they are. */
    private void removeLibrary(String name) {
        p.confirm("„" + name + "“ entfernen?", "Die Bibliothek verschwindet samt ihren Metadaten aus Jellyfin. Die Dateien selbst bleiben liegen. Im nächsten Schritt musst du den Namen eintippen.", "Weiter", () ->
                p.prompt("Zum Bestätigen den Namen eintippen", name, "", InputType.TYPE_CLASS_TEXT, 80, "Entfernen", t -> t.trim().equals(name) ? null : "Der Name stimmt nicht",
                        t -> p.act("DELETE", "/Library/VirtualFolders?name=" + enc(name) + "&refreshLibrary=true", null, "Bibliothek entfernt", p::load)));
    }

    private void addLibrary() {
        List<Overlays.Row> rows = new ArrayList<>();
        for (String[] k : AdminLogic.LIB_KINDS) rows.add(new Overlays.Row(k[1], null, () -> addLibraryName(k[0], k[1])));
        p.a.showOverlay(PhoneRows.sheet(p.a, "Art der Bibliothek", rows));
    }

    private void addLibraryName(String type, String kindName) {
        p.prompt("Name der Bibliothek", kindName, kindName, InputType.TYPE_CLASS_TEXT, 80, "Weiter", t -> AdminLogic.validLibraryName(t) ? null : "Kein leerer Name, keine Zeichen wie / \\ : * ? \" < > |", name ->
                pickPath(path -> {
                    try {
                        String body = new JSONObject().put("LibraryOptions", new JSONObject().put("PathInfos", new JSONArray().put(new JSONObject().put("Path", path)))).toString();
                        p.act("POST", "/Library/VirtualFolders" + AdminLogic.addLibraryQuery(enc(name.trim()), type), body, "Bibliothek angelegt", p::load);
                    } catch (Exception e) { say("Fehlgeschlagen"); }
                }));
    }

    // ---- folder picker (the server's file system, GET /Environment/DirectoryContents)

    private void pickPath(java.util.function.Consumer<String> chosen) { browse("/", chosen); }

    private void typePath(java.util.function.Consumer<String> chosen) {
        p.prompt("Pfad auf dem Server", "/data/Filme", "", InputType.TYPE_CLASS_TEXT, 1024, "Übernehmen", t -> AdminLogic.validPath(t) ? null : "Ein absoluter Pfad, z. B. /data/Filme", t -> chosen.accept(t.trim()));
    }

    private void browse(String path, java.util.function.Consumer<String> chosen) {
        p.io.execute(() -> {
            JSONArray arr = null;
            try { arr = new JSONArray(p.jf.http("GET", "/Environment/DirectoryContents?path=" + enc(path) + "&includeFiles=false&includeDirectories=true", null, 15000)); }
            catch (Exception ignored) { /* shown below: typing still works */ }
            final JSONArray a = arr;
            p.ui.post(() -> { if (!p.destroyed) showBrowse(path, a, chosen); });
        });
    }

    private void showBrowse(String path, JSONArray arr, java.util.function.Consumer<String> chosen) {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head(path + (arr == null ? "\nOrdner konnten nicht gelesen werden" : "")));
        if (AdminLogic.validPath(path)) rows.add(new Overlays.Row("Diesen Ordner wählen", null, () -> chosen.accept(path)).color(GREEN));
        rows.add(new Overlays.Row("Pfad eintippen", null, () -> typePath(chosen)));
        String up = AdminLogic.parentPath(path);
        if (up != null) rows.add(new Overlays.Row("Eine Ebene hoch", null, () -> browse(up, chosen)));
        List<String[]> dirs = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) dirs.add(new String[] {arr.optJSONObject(i).optString("Name", "?"), arr.optJSONObject(i).optString("Path", "")});
        Collections.sort(dirs, (x, y) -> x[0].compareToIgnoreCase(y[0]));
        for (int i = 0; i < dirs.size() && i < 150; i++) {
            final String sub = dirs.get(i)[1];
            if (!sub.isEmpty()) rows.add(new Overlays.Row(dirs.get(i)[0], null, () -> browse(sub, chosen)));
        }
        p.a.showOverlay(PhoneRows.sheet(p.a, "Ordner wählen", rows));
    }

    // ------------------------------------------------------------------ plugins

    private static String normOf(JSONObject o, String key) { return AdminLogic.normId(o.optString(key, "")); }

    /** Newest version string of a catalogue package. */
    private static String latest(JSONObject pkg) {
        JSONArray v = pkg.optJSONArray("versions");
        String best = "";
        for (int i = 0; v != null && i < v.length(); i++) {
            String s = v.optJSONObject(i) == null ? "" : v.optJSONObject(i).optString("version", "");
            if (best.isEmpty() || AdminLogic.newerVersion(best, s)) best = s;
        }
        return best;
    }

    private JSONObject packageOf(JSONArray pk, String pluginId) {
        for (int i = 0; pk != null && i < pk.length(); i++) if (normOf(pk.optJSONObject(i), "guid").equals(AdminLogic.normId(pluginId))) return pk.optJSONObject(i);
        return null;
    }

    private void plugins(JSONObject o) throws Exception {
        JSONObject info = o.getJSONObject("i");
        LinearLayout c0 = p.card();
        boolean has = info.optBoolean("HasUpdateAvailable");
        p.item(c0, "Server-Update", null, 0, has ? "Verfügbar" : info.has("HasUpdateAvailable") ? "Aktuell" : "Unbekannt", null);
        p.item(c0, "Version", null, 0, info.optString("Version", "?"), null);
        JSONArray pl = o.getJSONArray("p"), cfg = o.optJSONArray("cfg"), pk = o.optJSONArray("pk");
        LinearLayout c = null;
        for (int i = 0; i < pl.length(); i++) {
            JSONObject x = pl.getJSONObject(i);
            if (c == null) c = p.card();
            String st = x.optString("Status", "");
            JSONObject pkg = packageOf(pk, x.optString("Id", ""));
            String lat = pkg == null ? "" : latest(pkg);
            boolean upd = !lat.isEmpty() && AdminLogic.newerVersion(x.optString("Version", ""), lat);
            String page = null;
            for (int k = 0; cfg != null && k < cfg.length(); k++) if (normOf(cfg.optJSONObject(k), "PluginId").equals(normOf(x, "Id"))) { page = cfg.optJSONObject(k).optString("Name", null); break; }
            final String pg = page, latest = upd ? lat : null;
            p.item(c, x.optString("Name", "?"), AdminLogic.join(" · ", AdminLogic.pluginStatus(st), upd ? "Update " + lat : ""),
                    "Active".equals(st) ? (upd ? ORANGE : Ui.INK3) : st.equals("Disabled") ? ORANGE : RED, x.optString("Version", ""), () -> pluginMenu(x, pg, pkg, latest));
        }
        if (c == null) p.note("Keine Plugins installiert.", Ui.INK3);
        p.note("Aktivieren, Deaktivieren, Installieren und Entfernen wirkt erst nach einem Neustart des Servers (Wartung).", Ui.INK3);
    }

    private void pluginMenu(JSONObject x, String page, JSONObject pkg, String latest) {
        final String id = x.optString("Id", ""), name = x.optString("Name", "?"), ver = x.optString("Version", ""), st = x.optString("Status", "");
        final String path = "/Plugins/" + enc(id) + "/" + enc(ver);
        List<Overlays.Row> rows = new ArrayList<>();
        String d = x.optString("Description", "");
        rows.add(Overlays.Row.head((d.isEmpty() ? name : d) + "\nVersion " + ver + " · " + AdminLogic.pluginStatus(st)));
        if (page != null) rows.add(new Overlays.Row("Einstellungen", null, () -> p.a.push(new PhoneWebAdmin(p.a, name, AdminLogic.pluginPageUrl(p.jf.server(), page)))));
        if (latest != null && pkg != null) rows.add(new Overlays.Row("Auf Version " + latest + " aktualisieren", null, () -> p.confirm(name, "Die neue Version wird heruntergeladen. Danach muss der Server neu gestartet werden.", "Aktualisieren", () -> install(pkg, latest))));
        if ("Active".equals(st)) rows.add(new Overlays.Row("Deaktivieren", null, () -> p.confirm(name, "Das Plugin wird abgeschaltet. Der Server muss danach neu gestartet werden.", "Deaktivieren",
                () -> p.act("POST", path + "/Disable", null, "Deaktiviert · Neustart nötig", p::load))).color(ORANGE));
        if ("Disabled".equals(st)) rows.add(new Overlays.Row("Aktivieren", null, () -> p.act("POST", path + "/Enable", null, "Aktiviert · Neustart nötig", p::load)));
        if (x.optBoolean("CanUninstall", true)) rows.add(new Overlays.Row("Deinstallieren", null, () -> p.confirm("„" + name + "“ deinstallieren?", "Das Plugin wird vom Server entfernt. Der Server muss danach neu gestartet werden.", "Deinstallieren",
                () -> p.act("DELETE", path, null, "Deinstalliert · Neustart nötig", p::load))).color(RED));
        p.a.showOverlay(PhoneRows.sheet(p.a, name, rows));
    }

    /** POST /Packages/Installed/{name}: version null = the newest compatible one (the server picks). */
    private void install(JSONObject pkg, String version) {
        String repo = "";
        JSONArray vs = pkg.optJSONArray("versions");
        for (int i = 0; vs != null && i < vs.length(); i++) {
            JSONObject v = vs.optJSONObject(i);
            if (v != null && (version == null || version.equals(v.optString("version"))) && !v.optString("repositoryUrl", "").isEmpty()) { repo = v.optString("repositoryUrl"); break; }
        }
        String path = "/Packages/Installed/" + enc(pkg.optString("name", "")) + "?assemblyGuid=" + enc(pkg.optString("guid", "")) + (version == null ? "" : "&version=" + enc(version))
                + (repo.isEmpty() ? "" : "&repositoryUrl=" + enc(repo));
        p.act("POST", path, null, "Installation gestartet · danach Neustart nötig", p::load);
    }

    // ---- catalogue

    private void catalog(JSONObject o) throws Exception {
        catalog = o.getJSONArray("pk");
        installed = o.getJSONArray("p");
        EditText in = new EditText(p.a);
        in.setSingleLine(true);
        in.setHint("Plugins suchen");
        in.setHintTextColor(Ui.INK3);
        in.setTextColor(Ui.TEXT);
        in.setText(catQuery);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, PhoneAdmin.d(P.T_BODY));
        in.setBackground(Ui.box(0xFF000000, P.R_CARD, Ui.LINE, Math.max(1, PhoneAdmin.d(1))));
        in.setPadding(PhoneAdmin.d(Dim.S1H), 0, PhoneAdmin.d(Dim.S1H), 0);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, PhoneAdmin.d(48));
        il.topMargin = PhoneAdmin.d(P.S2);
        p.body.addView(in, il);
        final LinearLayout list = new LinearLayout(p.a);
        list.setOrientation(LinearLayout.VERTICAL);
        p.body.addView(list, new LinearLayout.LayoutParams(-1, -2));
        in.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { catQuery = s.toString(); fillCatalog(list); }
        });
        fillCatalog(list);
    }

    private void fillCatalog(LinearLayout list) {
        list.removeAllViews();
        String q = catQuery.trim().toLowerCase(java.util.Locale.ROOT);
        List<JSONObject> hits = new ArrayList<>();
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject k = catalog.optJSONObject(i);
            if (k == null) continue;
            String hay = (k.optString("name", "") + " " + k.optString("category", "") + " " + k.optString("overview", "")).toLowerCase(java.util.Locale.ROOT);
            if (q.isEmpty() || hay.contains(q)) hits.add(k);
        }
        Collections.sort(hits, (x, y) -> x.optString("name", "").compareToIgnoreCase(y.optString("name", "")));
        if (hits.isEmpty()) { p.note(list, "Nichts gefunden.", Ui.INK3); return; }
        LinearLayout c = new LinearLayout(p.a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.box(Ui.CARD, P.R_PANEL, Ui.LINE, Math.max(1, PhoneAdmin.d(1))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = PhoneAdmin.d(P.S2);
        list.addView(c, lp);
        for (int i = 0; i < hits.size() && i < 100; i++) {
            final JSONObject k = hits.get(i);
            String have = null;
            for (int j = 0; j < installed.length(); j++) if (normOf(installed.optJSONObject(j), "Id").equals(normOf(k, "guid"))) have = installed.optJSONObject(j).optString("Version", "");
            String lat = latest(k);
            final boolean upd = have != null && AdminLogic.newerVersion(have, lat);
            final String h = have;
            String ov = k.optString("overview", "");
            p.item(c, k.optString("name", "?"), AdminLogic.join(" · ", k.optString("category", ""), k.optString("owner", "")) + (ov.isEmpty() ? "" : "\n" + (ov.length() > 140 ? ov.substring(0, 140) + " …" : ov)),
                    Ui.INK3, have == null ? lat : upd ? "Update" : "Installiert", () -> packageMenu(k, h, upd));
        }
        if (hits.size() > 100) p.note(list, "Nur die ersten 100 Treffer: bitte weiter eingrenzen.", Ui.INK3);
    }

    private void packageMenu(JSONObject k, String have, boolean upd) {
        final String name = k.optString("name", "?"), lat = latest(k);
        List<Overlays.Row> rows = new ArrayList<>();
        String d = k.optString("description", "");
        rows.add(Overlays.Row.head((d.isEmpty() ? k.optString("overview", name) : d) + "\nNeueste Version: " + lat + (have == null ? "" : " · installiert: " + have)));
        if (have == null) rows.add(new Overlays.Row("Installieren", null, () -> p.confirm(name, "Das Plugin wird heruntergeladen und installiert. Danach muss der Server neu gestartet werden. Plugins laufen mit voller Server-Berechtigung: nur Quellen nutzen, denen du vertraust.", "Installieren", () -> install(k, null))));
        else if (upd) rows.add(new Overlays.Row("Auf " + lat + " aktualisieren", null, () -> p.confirm(name, "Die neue Version wird installiert. Danach muss der Server neu gestartet werden.", "Aktualisieren", () -> install(k, null))));
        JSONArray vs = k.optJSONArray("versions");
        if (vs != null && vs.length() > 1) rows.add(new Overlays.Row("Bestimmte Version wählen", null, () -> versionMenu(k)));
        p.a.showOverlay(PhoneRows.sheet(p.a, name, rows));
    }

    private void versionMenu(JSONObject k) {
        final String name = k.optString("name", "?");
        List<Overlays.Row> rows = new ArrayList<>();
        JSONArray vs = k.optJSONArray("versions");
        for (int i = 0; vs != null && i < vs.length() && i < 15; i++) {
            JSONObject v = vs.optJSONObject(i);
            if (v == null) continue;
            final String ver = v.optString("version", "");
            rows.add(new Overlays.Row(ver, v.optString("targetAbi", ""), () -> p.confirm(name + " " + ver, "Diese Version installieren? Danach muss der Server neu gestartet werden.", "Installieren", () -> install(k, ver))));
        }
        p.a.showOverlay(PhoneRows.sheet(p.a, name + ": Versionen", rows));
    }

    // ---- repositories

    private void repos(JSONArray arr) throws Exception {
        LinearLayout c0 = p.card();
        p.item(c0, "Repository hinzufügen", null, 0, null, () -> addRepo(arr));
        LinearLayout c = null;
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject r = arr.getJSONObject(i);
            final int idx = i;
            if (c == null) c = p.card();
            boolean on = r.optBoolean("Enabled", true);
            p.item(c, r.optString("Name", "?"), r.optString("Url", ""), Ui.INK3, on ? "An" : "Aus", () -> repoMenu(arr, idx));
        }
        if (c == null) p.note("Keine Repositories.", Ui.INK3);
        p.note("Plugins aus einem Repository erscheinen im Katalog.", Ui.INK3);
    }

    private void saveRepos(JSONArray all, String ok) { p.act("POST", "/Repositories", all.toString(), ok, p::load); }

    private void repoMenu(JSONArray arr, int idx) {
        final JSONObject r = arr.optJSONObject(idx);
        final String name = r.optString("Name", "?");
        final boolean on = r.optBoolean("Enabled", true);
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head(r.optString("Url", "")));
        rows.add(new Overlays.Row(on ? "Ausschalten" : "Einschalten", null, () -> {
            try {
                JSONArray n = new JSONArray(arr.toString());
                n.getJSONObject(idx).put("Enabled", !on);
                if (on) p.confirm(name, "Plugins aus diesem Repository erscheinen nicht mehr im Katalog.", "Ausschalten", () -> saveRepos(n, "Gespeichert")); else saveRepos(n, "Gespeichert");
            } catch (Exception e) { say("Fehlgeschlagen"); }
        }));
        rows.add(new Overlays.Row("Entfernen", null, () -> p.confirm("„" + name + "“ entfernen?", "Das Repository wird aus der Liste genommen. Schon installierte Plugins bleiben.", "Entfernen", () -> {
            JSONArray n = new JSONArray();
            for (int j = 0; j < arr.length(); j++) if (j != idx) n.put(arr.opt(j));
            saveRepos(n, "Entfernt");
        })).color(RED));
        p.a.showOverlay(PhoneRows.sheet(p.a, name, rows));
    }

    private void addRepo(JSONArray arr) {
        p.prompt("Name des Repositories", "Name", "", InputType.TYPE_CLASS_TEXT, 80, "Weiter", t -> AdminLogic.validName(t) ? null : "Bitte einen Namen eingeben", name ->
                p.prompt("Adresse des Repositories", "https://…/manifest.json", "https://", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 1024, "Hinzufügen",
                        t -> t.trim().matches("(?i)https?://[^\\s]+") ? null : "Eine Adresse mit http:// oder https://", url -> {
                            try {
                                JSONArray n = new JSONArray(arr.toString());
                                n.put(new JSONObject().put("Name", name.trim()).put("Url", url.trim()).put("Enabled", true));
                                saveRepos(n, "Repository hinzugefügt");
                            } catch (Exception e) { say("Fehlgeschlagen"); }
                        }));
    }

    // ------------------------------------------------------------------ API keys

    private void keys(JSONObject o) throws Exception {
        JSONArray it = o.optJSONArray("Items");
        TimeZone tz = TimeZone.getDefault();
        LinearLayout c0 = p.card();
        p.item(c0, "Schlüssel erstellen", "Für Programme, die auf den Server zugreifen sollen", Ui.INK3, null, this::createKey);
        LinearLayout c = null;
        for (int i = 0; it != null && i < it.length(); i++) {
            final JSONObject k = it.getJSONObject(i);
            if (c == null) c = p.card();
            final String app = k.optString("AppName", "?"), tok = k.optString("AccessToken", "");
            p.item(c, app, AdminLogic.maskKey(tok) + " · erstellt " + AdminLogic.fmtDate(k.optString("DateCreated", ""), tz), Ui.INK3, null, tok.isEmpty() ? null :
                    () -> p.confirm("„" + app + "“ widerrufen?", "Programme mit diesem Schlüssel verlieren sofort den Zugriff. Das lässt sich nicht rückgängig machen.", "Widerrufen",
                            () -> p.act("DELETE", "/Auth/Keys/" + enc(tok), null, "Schlüssel widerrufen", p::load)));
        }
        if (c == null) p.note("Keine API-Schlüssel.", Ui.INK3);
        p.note("Ein Schlüssel wird nur direkt nach dem Erstellen vollständig angezeigt.", Ui.INK3);
    }

    private void createKey() {
        p.prompt("Name des Programms", "z. B. Home Assistant", "", InputType.TYPE_CLASS_TEXT, 80, "Erstellen", t -> AdminLogic.validName(t) ? null : "Bitte einen Namen eingeben", app -> p.io.execute(() -> {
            String err = null, key = null;
            try {
                List<String> before = tokens(new JSONObject(p.jf.http("GET", "/Auth/Keys", null)));
                p.jf.http("POST", "/Auth/Keys?app=" + enc(app.trim()), null);
                key = AdminLogic.newKey(before, tokens(new JSONObject(p.jf.http("GET", "/Auth/Keys", null))));
                if (key == null) err = "Schlüssel erstellt, aber nicht gefunden: bitte die Liste ansehen";
            } catch (Exception e) { err = PhoneAdmin.reason(e).equals("Server nicht erreichbar") ? "Fehlgeschlagen" : PhoneAdmin.reason(e); }
            final String fe = err, fk = key;
            p.ui.post(() -> {
                if (p.destroyed) return;
                if (fe != null) say(fe);
                if (fk != null) showKey(app.trim(), fk);
                p.load();
            });
        }));
    }

    private static List<String> tokens(JSONObject o) {
        List<String> l = new ArrayList<>();
        JSONArray it = o.optJSONArray("Items");
        for (int i = 0; it != null && i < it.length(); i++) l.add(it.optJSONObject(i).optString("AccessToken", ""));
        return l;
    }

    /** The only time the whole key is on screen; copy puts it on the clipboard. */
    private void showKey(String app, String key) {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Schlüssel für „" + app + "“. Er wird nur jetzt vollständig angezeigt:\n\n" + key));
        rows.add(new Overlays.Row("Kopieren", null, () -> {
            ClipboardManager cm = (ClipboardManager) p.a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) { cm.setPrimaryClip(ClipData.newPlainText("API-Schlüssel", key)); say("Schlüssel kopiert"); }
        }).color(GREEN));
        rows.add(new Overlays.Row("Fertig", null, null));
        p.a.showOverlay(PhoneRows.sheet(p.a, "Neuer API-Schlüssel", rows));
    }

    // ------------------------------------------------------------------ backups

    private void backups(JSONArray arr) throws Exception {
        TimeZone tz = TimeZone.getDefault();
        LinearLayout c0 = p.card();
        p.item(c0, "Backup erstellen", "Datenbank, Metadaten und Untertitel", Ui.INK3, null, () -> p.confirm("Backup erstellen?", "Der Server sichert Datenbank, Metadaten und Untertitel. Das kann einige Minuten dauern.", "Erstellen",
                () -> p.act("POST", "/Backup/Create", "{\"Metadata\":true,\"Trickplay\":false,\"Subtitles\":true,\"Database\":true}", "Backup gestartet", () -> p.again(4000))));
        LinearLayout c = null;
        for (int i = arr.length() - 1; i >= 0; i--) {
            JSONObject b = arr.getJSONObject(i);
            if (c == null) c = p.card();
            p.item(c, AdminLogic.fileName(b.optString("Path", "Backup")), AdminLogic.join(" · ", AdminLogic.fmtDate(b.optString("DateCreated", ""), tz), "Server " + b.optString("ServerVersion", "?")), Ui.INK3, null,
                    () -> restoreInfo());
        }
        if (c == null) p.note("Keine Backups gefunden.", Ui.INK3);
        p.note("Wiederherstellen geht nur im Jellyfin-Dashboard (Backups): der Server startet dabei neu.", Ui.INK3);
    }

    private void restoreInfo() {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Ein Backup wird im Jellyfin-Dashboard wiederhergestellt. Dabei startet der Server neu und alle Daten werden ersetzt."));
        rows.add(new Overlays.Row("Dashboard öffnen", null, () -> p.a.push(new PhoneWebAdmin(p.a, "Backups", AdminLogic.dashUrl(p.jf.server(), "/dashboard/backups")))));
        rows.add(new Overlays.Row("Abbrechen", null, null));
        p.a.showOverlay(PhoneRows.sheet(p.a, "Wiederherstellen", rows));
    }
}
