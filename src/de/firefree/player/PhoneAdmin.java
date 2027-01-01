package de.firefree.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.net.URLEncoder;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Quick Connect (approve a code shown on another device) and, for administrators only, the server administration: a dashboard (DASH) and
 * five merged pages with pill tabs (Inhalte, Nutzer & Geräte, Plugins, Einstellungen, Wartung). Everything that deletes, disables or restarts
 * asks first. All requests go through Jf.http (token in the header only), off the UI thread. Pure parts: AdminLogic; editors: AdminForm,
 * AdminManage (plugins, users, libraries, keys, backups, config).
 */
final class PhoneAdmin extends Screen {
    /** Sub-pages (what a tab shows); POLICY / LIBOPT are stand-alone editors (arg = user / library id). */
    static final int QUICK = 0, DASH = 1, SESSIONS = 2, TASKS = 3, ACTIVITY = 4, USERS = 5, LIBS = 6, STATS = 7, DEVICES = 8, PLUGINS = 9, LOGS = 10,
            CFG = 11, ENC = 12, NET = 13, CATALOG = 14, REPOS = 15, KEYS = 16, BACKUPS = 17, POLICY = 18, LIBOPT = 19, POWER = 20, ITEM = 21, PICS = 22, IDENT = 23, FINDPIC = 24;
    /** Merged pages with pill tabs on top. */
    static final int PG_CONTENT = 30, PG_PEOPLE = 31, PG_PLUGINS = 32, PG_SETTINGS = 33, PG_MAINT = 34;
    private static final String[] PAGE_TITLES = {"Inhalte", "Nutzer & Geräte", "Plugins", "Einstellungen", "Wartung"};
    private static final int[][] PAGE_TABS = {{LIBS, STATS}, {USERS, DEVICES, SESSIONS}, {PLUGINS, CATALOG, REPOS}, {CFG, ENC, NET, KEYS, BACKUPS}, {TASKS, LOGS, ACTIVITY, POWER}};
    private static final String[] TAB_NAMES = {"Quick Connect", "Server", "Sitzungen", "Aufgaben", "Aktivität", "Benutzer", "Bibliotheken", "Statistik", "Geräte", "Installiert", "Protokolle",
            "Allgemein", "Wiedergabe", "Netzwerk", "Katalog", "Repositories", "API-Schlüssel", "Backups", "Rechte", "Bibliothek", "Neustart", "Angaben", "Bilder", "Identifizieren", "Bild suchen"};
    private static final int RED = 0xFFFF6B6B, ORANGE = 0xFFFFB454, GREEN = 0xFF1ED760;

    final PhoneActivity a;
    final Jf jf;
    private final int mode;
    final String arg, argName;
    private int tab; // the sub-page shown now (== mode unless this is a merged page)
    private final int pageIdx; // index in PAGE_TABS, -1 = no tabs
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newFixedThreadPool(4, r -> { Thread t = new Thread(r, "ff-admin"); t.setDaemon(true); return t; });
    final LinearLayout body;
    private LinearLayout into, dashBox, pills;
    private final AdminManage mg;
    boolean destroyed;
    private static final int PAGE = 100;
    private final List<JSONObject> acts = new ArrayList<>();
    private boolean actFull;
    private int actFilter = AdminLogic.ALL;
    private String statsCache; // computed once per open page
    private int gen; // a newer load makes older answers obsolete

    static int d(float v) { return Ui.dp(v); }

    PhoneAdmin(PhoneActivity act, int mode) { this(act, mode, null, null); }

    /** arg: user / library id for POLICY / LIBOPT, or the tab to start on for a merged page. */
    PhoneAdmin(PhoneActivity act, int mode, String arg, String argName) {
        super(act);
        this.a = act;
        this.jf = act.jf;
        this.mode = mode;
        this.arg = arg;
        this.argName = argName;
        this.pageIdx = mode >= PG_CONTENT ? mode - PG_CONTENT : -1;
        int t0 = pageIdx >= 0 ? PAGE_TABS[pageIdx][0] : mode;
        if (pageIdx >= 0 && arg != null) t0 = Integer.parseInt(arg);
        this.tab = t0;
        this.mg = new AdminManage(this);
        setBackgroundColor(Ui.BG);
        Page page = new Page(act);
        page.setFillViewport(false);
        addView(page, new LayoutParams(-1, -1));
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(P.EDGE), P.top + d(P.TOP_GAP + P.CTRL + 14), d(P.EDGE), P.pageEnd());
        page.content.addView(col, new LinearLayout.LayoutParams(-1, -2));
        String title = pageIdx >= 0 ? PAGE_TITLES[pageIdx] : mode == POLICY ? "Rechte" : mode == LIBOPT ? "Bibliothek" : mode == DASH ? "Server" : TAB_NAMES[mode];
        col.addView(Ui.text(act, title, P.T_PAGE, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        if (argName != null && (mode == POLICY || mode == LIBOPT || mode >= ITEM && mode < PG_CONTENT)) {
            TextView sub = Ui.text(act, argName, P.T_BODY, Ui.INK3, Ui.REGULAR);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(sub, new LinearLayout.LayoutParams(-1, -2));
        }
        if (pageIdx >= 0) {
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(act);
            hs.setHorizontalScrollBarEnabled(false);
            pills = new LinearLayout(act);
            pills.setOrientation(LinearLayout.HORIZONTAL);
            hs.addView(pills, new ViewGroup.LayoutParams(-2, -2));
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
            hl.topMargin = d(P.S2);
            col.addView(hs, hl);
            paintPills();
        }
        body = new LinearLayout(act);
        into = null;
        body.setOrientation(LinearLayout.VERTICAL);
        col.addView(body, new LinearLayout.LayoutParams(-1, -2));

        View back = PhoneRows.roundButton(act, IconView.BACK, 0xB31E1E20);
        LayoutParams bl = new LayoutParams(d(P.CTRL), d(P.CTRL), Gravity.TOP | Gravity.START);
        bl.leftMargin = d(P.EDGE);
        bl.topMargin = P.top + d(P.TOP_GAP);
        addView(back, bl);
        PhoneRows.tap(back, a::back, null);

        into = body;
        if (mode == QUICK) buildQuick();
        else {
            if (mode == DASH) {
                dashBox = new LinearLayout(act);
                dashBox.setOrientation(LinearLayout.VERTICAL);
                body.addView(dashBox, new LinearLayout.LayoutParams(-1, -2));
                note(dashBox, "Lädt …", Ui.INK3);
                buildNav();
            }
            load();
        }
    }

    private void paintPills() {
        pills.removeAllViews();
        int[] ts = PAGE_TABS[pageIdx];
        for (int t : ts) {
            final boolean on = t == tab;
            TextView v = Ui.text(a, TAB_NAMES[t], P.T_BODY, on ? 0xFF000000 : Ui.TEXT, Ui.MEDIUM);
            v.setGravity(Gravity.CENTER);
            v.setSingleLine(true);
            v.setPadding(d(P.GAP), d(P.S1), d(P.GAP), d(P.S1));
            v.setBackground(Ui.box(on ? 0xFFFFFFFF : 0xFF2A2A2C, P.CTA / 2f, 0, 0));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = d(P.S1);
            pills.addView(v, lp);
            PhoneRows.tap(v, () -> { if (tab == t) return; tab = t; gen++; ui.removeCallbacksAndMessages(null); paintPills(); body.removeAllViews(); note("Lädt …", Ui.INK3); load(); }, null);
        }
    }

    // ------------------------------------------------------------------ building blocks

    LinearLayout card() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.box(Ui.CARD, P.R_PANEL, Ui.LINE, Math.max(1, d(1))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = d(P.S2);
        into.addView(c, lp);
        return c;
    }

    void divider(LinearLayout c) {
        View v = new View(a);
        v.setBackgroundColor(0x14FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, d(1)));
        lp.leftMargin = d(P.S2);
        c.addView(v, lp);
    }

    /** Row: title (+ optional second line) left, optional value right; tap == null = display only. Dividers between rows. */
    void item(LinearLayout c, String title, String sub, int subColor, String right, Runnable tap) {
        if (c.getChildCount() > 0) divider(c);
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(P.S2), d(P.GAP), d(P.S2), d(P.GAP));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(Ui.text(a, title, P.T_LEAD, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(a, sub, P.T_CAPTION, subColor, Ui.REGULAR);
            s.setLineSpacing(0, 1.2f);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
            sl.topMargin = d(Dim.S0);
            tx.addView(s, sl);
        }
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        if (right != null && !right.isEmpty()) {
            TextView v = Ui.text(a, right, P.T_META, Ui.INK3, Ui.REGULAR);
            v.setSingleLine(true);
            v.setEllipsize(TextUtils.TruncateAt.END);
            v.setMaxWidth(d(170));
            LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-2, -2);
            vl.leftMargin = d(P.S1);
            r.addView(v, vl);
        }
        if (tap != null) {
            IconView ch = new IconView(a, IconView.CHEVRON, 16);
            ch.setColor(Ui.INK3);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(d(16), d(16));
            cl.leftMargin = d(P.S1);
            r.addView(ch, cl);
            PhoneRows.tap(r, tap, null);
        }
        c.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    void note(String t, int color) { note(into, t, color); }

    void note(LinearLayout to, String t, int color) {
        TextView v = Ui.text(a, t, P.T_BODY, color, Ui.REGULAR);
        v.setLineSpacing(0, 1.25f);
        v.setPadding(d(Dim.S0), d(P.S3), d(Dim.S0), 0);
        to.addView(v, new LinearLayout.LayoutParams(-1, -2));
    }

    void fail(Exception e) {
        android.util.Log.w("ffadmin", "tab " + tab, e);
        String m = e.getMessage() == null ? "" : e.getMessage();
        LinearLayout to = mode == DASH ? dashBox : body;
        to.removeAllViews();
        note(to, m.startsWith("HTTP") ? "Der Server hat abgelehnt (" + m + ")." : e instanceof java.io.IOException ? "Server nicht erreichbar." : "Die Seite ließ sich nicht anzeigen (" + e.getClass().getSimpleName() + ").", RED);
    }

    static String reason(Exception e) { return AdminLogic.quickError(e.getMessage()); }

    /** Confirmation as a sheet: `what` explains, the red row runs `go`. */
    void confirm(String title, String what, String yes, Runnable go) {
        List<Overlays.Row> rows = new ArrayList<>();
        if (what != null) rows.add(Overlays.Row.head(what));
        rows.add(new Overlays.Row(yes, null, go).color(RED));
        rows.add(new Overlays.Row("Abbrechen", null, null));
        a.showOverlay(PhoneRows.sheet(a, title, rows));
    }

    /** Fire-and-report request: "ok" text on success, the reason otherwise; `after` runs on the UI thread on success. */
    void act(String method, String path, String bodyJson, String ok, Runnable after) {
        io.execute(() -> {
            String res;
            boolean good = true;
            try { jf.http(method, path, bodyJson); res = ok; }
            catch (Exception e) {
                good = false;
                String m = e.getMessage() == null ? "" : e.getMessage();
                res = m.equals("HTTP 401") || m.equals("HTTP 403") ? "Dafür fehlt die Berechtigung" : m.startsWith("HTTP") ? "Fehlgeschlagen (" + m + ")" : "Server nicht erreichbar";
            }
            final String msg = res;
            final boolean g = good;
            ui.post(() -> { if (destroyed) return; PhoneTrackMenu.say(a, msg); if (g && after != null) after.run(); });
        });
    }

    TextView button(String text, boolean primary) {
        TextView b = Ui.text(a, text, P.T_LEAD, primary ? 0xFF000000 : Ui.TEXT, Ui.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.box(primary ? 0xFFFFFFFF : 0xFF2A2A2C, P.CTA / 2f, 0, 0));
        return b;
    }

    void hideKeys(View v) {
        InputMethodManager im = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    // ------------------------------------------------------------------ Quick Connect

    private void buildQuick() {
        note("Gib den 6-stelligen Code ein, der auf dem anderen Gerät beim Anmelden mit Quick Connect angezeigt wird.", Ui.INK3);
        EditText in = new EditText(a);
        in.setInputType(InputType.TYPE_CLASS_NUMBER);
        in.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
        in.setSingleLine(true);
        in.setGravity(Gravity.CENTER);
        in.setHint("000000");
        in.setHintTextColor(0xFF3A3A3E);
        in.setTextColor(Ui.TEXT);
        in.setLetterSpacing(.3f);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, d(28));
        in.setBackground(Ui.box(0xFF000000, P.R_CARD, Ui.LINE, Math.max(1, d(1))));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, d(64));
        il.topMargin = d(P.S2);
        body.addView(in, il);
        TextView res = Ui.text(a, "", P.T_BODY, RED, Ui.MEDIUM);
        res.setGravity(Gravity.CENTER);
        res.setVisibility(View.GONE);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
        rl.topMargin = d(P.S2);
        body.addView(res, rl);
        TextView go = button("Freigeben", true);
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, d(P.CTA));
        gl.topMargin = d(P.S2);
        body.addView(go, gl);

        boolean[] busy = {false}, off = {false};
        PhoneRows.tap(go, () -> {
            if (busy[0] || off[0]) return;
            String code = AdminLogic.cleanCode(in.getText().toString());
            if (code == null) { show(res, "Der Code besteht aus genau 6 Ziffern.", RED); return; }
            busy[0] = true;
            go.setAlpha(.5f);
            hideKeys(in);
            io.execute(() -> {
                String msg;
                boolean good = false;
                try {
                    String r = jf.http("POST", "/QuickConnect/Authorize?code=" + code, null).trim();
                    good = !"false".equalsIgnoreCase(r);
                    msg = good ? "Gerät angemeldet" : "Code ungültig oder abgelaufen";
                } catch (Exception e) { msg = reason(e); }
                final String m = msg;
                final boolean g = good;
                ui.post(() -> {
                    if (destroyed) return;
                    busy[0] = false;
                    go.setAlpha(1f);
                    show(res, m, g ? GREEN : RED);
                    if (g) in.setText("");
                });
            });
        }, null);
        io.execute(() -> { // switched off on the server? say so at once instead of after a failed try
            boolean on = true;
            try { on = !"false".equalsIgnoreCase(jf.http("GET", "/QuickConnect/Enabled", null).trim()); } catch (Exception ignored) {}
            final boolean o = on;
            ui.post(() -> {
                if (destroyed || o) return;
                off[0] = true;
                go.setAlpha(.4f);
                in.setEnabled(false);
                show(res, "Quick Connect ist auf dem Server ausgeschaltet", ORANGE);
            });
        });
    }

    private static void show(TextView v, String t, int color) {
        v.setText(t);
        v.setTextColor(color);
        v.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ admin pages

    void load() {
        final int my = ++gen;
        io.execute(() -> {
            try {
                String json = fetch();
                ui.post(() -> {
                    if (destroyed || my != gen) return;
                    try { render(json); } catch (Exception e) { fail(e); }
                });
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed && my == gen) fail(e); });
            }
        });
    }

    static String enc(String v) throws Exception { return URLEncoder.encode(v, "UTF-8"); }

    /** Collection type of a library -> the item type to count in it (null = do not count). */
    static String countType(String ct) {
        if (ct == null) return null;
        switch (ct) {
            case "movies": return "Movie";
            case "tvshows": return "Episode";
            case "music": return "Audio";
            case "musicvideos": return "MusicVideo";
            case "books": return "Book,AudioBook";
            default: return null;
        }
    }

    static String typeName(String ct) {
        if (ct == null) return "Gemischt";
        switch (ct) {
            case "movies": return "Filme";
            case "tvshows": return "Serien";
            case "music": return "Musik";
            case "musicvideos": return "Musikvideos";
            case "books": return "Bücher";
            case "homevideos": return "Heimvideos";
            case "boxsets": return "Sammlungen";
            default: return "Gemischt";
        }
    }

    static String countLabel(String ct) {
        if (ct == null) return "";
        switch (ct) {
            case "movies": return " Filme";
            case "tvshows": return " Folgen";
            case "music": return " Titel";
            case "musicvideos": return " Musikvideos";
            case "books": return " Bücher";
            default: return "";
        }
    }

    /** Item total via Limit=0; -1 if the server refuses. */
    private long total(String query) {
        try { return new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&Recursive=true&Limit=0&" + query, null, 20000)).optLong("TotalRecordCount", -1); }
        catch (Exception e) { return -1; }
    }

    /** Items added since d7 / d30 (ISO, same format as DateCreated). Jellyfin 10.11 ignores MinDateCreated, so count the newest first.
     *  shortcut: looks at the newest 10000 only, so a bigger import shows "10.000"; page further if that ever matters. */
    private long[] added(String types, String d7, String d30) {
        long[] n = {0, 0};
        try {
            org.json.JSONArray it = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&Recursive=true&IncludeItemTypes=" + types
                    + "&SortBy=DateCreated&SortOrder=Descending&Fields=DateCreated&EnableImages=false&EnableUserData=false&Limit=10000", null, 30000)).optJSONArray("Items");
            for (int i = 0; it != null && i < it.length(); i++) {
                String c = it.getJSONObject(i).optString("DateCreated");
                if (c.compareTo(d30) < 0) break; // ISO strings sort like dates
                n[1]++;
                if (c.compareTo(d7) >= 0) n[0]++;
            }
        } catch (Exception e) { return new long[] {-1, -1}; }
        return n;
    }

    /** Runtime of a type from the first 3000 items (extrapolated if there are more): text for the card. */
    private String runtime(String type) {
        try {
            JSONObject r = new JSONObject(jf.http("GET", "/Items?userId=" + jf.user() + "&Recursive=true&IncludeItemTypes=" + type
                    + "&Limit=3000&EnableImages=false&EnableUserData=false&Fields=", null, 30000));
            JSONArray it = r.optJSONArray("Items");
            long sum = 0, n = it == null ? 0 : it.length(), all = r.optLong("TotalRecordCount", n);
            for (int i = 0; i < n; i++) sum += it.getJSONObject(i).optLong("RunTimeTicks", 0);
            if (n > 0 && all > n) return "ca. " + AdminLogic.fmtRuntime(sum / n * all);
            return AdminLogic.fmtRuntime(sum);
        } catch (Exception e) { return "–"; }
    }

    private JSONArray top(String path, String countKeyA, String countKeyB, int n) {
        try {
            JSONArray it = new JSONObject(jf.http("GET", path, null, 30000)).optJSONArray("Items");
            int len = it == null ? 0 : it.length();
            long[] v = new long[len];
            for (int i = 0; i < len; i++) v[i] = it.getJSONObject(i).optLong(countKeyA, 0) + (countKeyB == null ? 0 : it.getJSONObject(i).optLong(countKeyB, 0));
            JSONArray out = new JSONArray();
            for (int i : AdminLogic.topIdx(v, n)) out.put(new JSONArray().put(it.getJSONObject(i).optString("Name", "?")).put(v[i]));
            return out;
        } catch (Exception e) { return null; }
    }

    /** The statistics page: every section is optional (a refused request only drops its section). */
    private String stats() throws Exception {
        JSONObject o = new JSONObject();
        o.put("c", new JSONObject(jf.http("GET", "/Items/Counts", null)));
        o.put("s", new JSONArray(jf.http("GET", "/Sessions?ActiveWithinSeconds=900", null)));
        try { o.put("st", new JSONObject(jf.http("GET", "/System/Info/Storage", null))); } catch (Exception ignored) { /* older servers: 404 */ }
        String u = "userId=" + jf.user();
        o.put("rt", new JSONObject().put("Movie", runtime("Movie")).put("Episode", runtime("Episode")).put("Audio", runtime("Audio")));
        long now = System.currentTimeMillis(), day = 86_400_000L;
        String d7 = AdminLogic.isoUtc(now - 7 * day), d30 = AdminLogic.isoUtc(now - 30 * day);
        long[] v = added("Movie,Episode", d7, d30), au = added("Audio", d7, d30);
        o.put("new", new JSONObject().put("v7", v[0]).put("v30", v[1]).put("a7", au[0]).put("a30", au[1]));
        JSONArray us = new JSONArray();
        try {
            JSONArray all = new JSONArray(jf.http("GET", "/Users", null));
            for (int i = 0; i < all.length() && i < 10; i++) {
                String id = all.getJSONObject(i).optString("Id", "");
                String q = "/Items?userId=" + id + "&Recursive=true&Limit=0&IncludeItemTypes=Movie,Episode";
                us.put(new JSONObject().put("name", all.getJSONObject(i).optString("Name", "?"))
                        .put("played", cntAt(q + "&IsPlayed=true")).put("fav", cntAt("/Items?userId=" + id + "&Recursive=true&Limit=0&Filters=IsFavorite")).put("resume", cntAt(q + "&Filters=IsResumable"))); // favourites: all types, songs included
            }
        } catch (Exception ignored) { /* no users section */ }
        o.put("users", us);
        JSONArray g = top("/Genres?" + u + "&IncludeItemTypes=Movie,Series&Recursive=true&Fields=ItemCounts&EnableImages=false", "MovieCount", "SeriesCount", 8);
        if (g != null) o.put("genres", g);
        JSONArray ar = top("/Artists/AlbumArtists?" + u + "&Recursive=true&Fields=ItemCounts&EnableImages=false&Limit=3000", "SongCount", null, 8);
        if (ar != null) o.put("artists", ar);
        long mt = total("IncludeItemTypes=Movie"), ms = total("IncludeItemTypes=Movie,Series");
        JSONObject q = new JSONObject().put("movies", mt).put("k4", total("IncludeItemTypes=Movie&Is4K=true")).put("total", ms);
        long withImg = total("IncludeItemTypes=Movie,Series&ImageTypes=Primary");
        q.put("noImg", ms >= 0 && withImg >= 0 ? Math.max(0, ms - withImg) : -1);
        o.put("q", q);
        try {
            JSONArray en = new JSONObject(jf.http("GET", "/System/ActivityLog/Entries?limit=1000&minDate=" + d7, null, 20000)).optJSONArray("Items");
            java.util.Calendar mid = java.util.Calendar.getInstance();
            mid.set(java.util.Calendar.HOUR_OF_DAY, 0); mid.set(java.util.Calendar.MINUTE, 0); mid.set(java.util.Calendar.SECOND, 0); mid.set(java.util.Calendar.MILLISECOND, 0);
            long today = 0, week = 0;
            for (int i = 0; en != null && i < en.length(); i++) {
                JSONObject e = en.getJSONObject(i);
                if (!AdminLogic.isPlayStart(e.optString("Type", ""))) continue;
                long t = AdminLogic.isoMs(e.optString("Date", ""));
                if (t >= now - 7 * day) week++;
                if (t >= mid.getTimeInMillis()) today++;
            }
            o.put("plays", new JSONObject().put("today", today).put("week", week).put("cut", en != null && en.length() >= 1000));
        } catch (Exception ignored) { /* no section */ }
        return o.toString();
    }

    private long cntAt(String path) {
        try { return new JSONObject(jf.http("GET", path, null, 20000)).optLong("TotalRecordCount", -1); } catch (Exception e) { return -1; }
    }

    /** All requests of a page (off the UI thread); pages with several requests return one JSON object. */
    private String fetch() throws Exception {
        String m = mg.fetch(tab);
        if (m != null) return m;
        switch (tab) {
            case DASH: return dash();
            case POWER: return "{}";
            case SESSIONS: return jf.http("GET", "/Sessions?ActiveWithinSeconds=900", null);
            case TASKS: return jf.http("GET", "/ScheduledTasks", null);
            case ACTIVITY: return jf.http("GET", "/System/ActivityLog/Entries?limit=" + PAGE + "&startIndex=0", null);
            case DEVICES: return jf.http("GET", "/Devices", null);
            case STATS: {
                if (statsCache != null) return statsCache;
                String r = stats();
                statsCache = r;
                return r;
            }
            default: { // LOGS
                JSONArray l = new JSONArray(jf.http("GET", "/System/Logs", null));
                String name = null, best = "";
                for (int i = 0; i < l.length(); i++) { // newest server log (log_*.log), else newest file
                    JSONObject f = l.getJSONObject(i);
                    String nm = f.optString("Name", ""), dt = (nm.startsWith("log_") ? "1" : "0") + f.optString("DateModified", "");
                    if (dt.compareTo(best) > 0) { best = dt; name = nm; }
                }
                if (name == null) return new JSONObject().put("name", "").put("text", "").toString();
                String t = jf.http("GET", "/System/Logs/Log?name=" + enc(name), null, 30000);
                return new JSONObject().put("name", name).put("text", AdminLogic.redact(AdminLogic.lastLines(t, 300))).toString();
            }
        }
    }

    void again(long ms) {
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(this::load, ms);
    }

    private void render(String json) throws Exception {
        if (tab == DASH) { renderDash(new JSONObject(json)); return; }
        body.removeAllViews();
        TimeZone tz = TimeZone.getDefault();
        if (mg.render(tab, json)) { dashLink(); return; }
        if (tab == POWER) {
            LinearLayout c3 = card();
            item(c3, "Herunterfahren", "Der Server muss danach von Hand wieder gestartet werden", RED, null, () ->
                    confirm("Server herunterfahren?", "Der Server geht aus und ist erst wieder erreichbar, wenn du ihn selbst startest. Laufende Wiedergaben aller Nutzer brechen ab.", "Herunterfahren",
                            () -> power("/System/Shutdown", "Server fährt herunter …")));
            item(c3, "Server neu starten", "Alle Sitzungen werden unterbrochen", RED, null, () ->
                    confirm("Server neu starten?", "Der Server ist danach einige Minuten nicht erreichbar. Laufende Wiedergaben aller Nutzer brechen ab.", "Server neu starten",
                            () -> power("/System/Restart", "Server startet neu …")));
        } else if (tab == SESSIONS) {
            JSONArray arr = new JSONArray(json);
            LinearLayout c = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.getJSONObject(i);
                if (s.optString("UserName", "").isEmpty()) continue;
                if (c == null) c = card();
                JSONObject np = s.optJSONObject("NowPlayingItem");
                JSONObject ps = s.optJSONObject("PlayState");
                String artist = np != null && np.optJSONArray("Artists") != null && np.optJSONArray("Artists").length() > 0 ? np.optJSONArray("Artists").optString(0) : "";
                String what = np == null ? "Nichts" : AdminLogic.nowPlaying(np.optString("Name", ""), np.optString("SeriesName", ""), artist);
                if (np != null) {
                    what += "\n" + AdminLogic.progress(ps == null ? 0 : ps.optLong("PositionTicks", 0), np.optLong("RunTimeTicks", 0))
                            + (ps != null && ps.optBoolean("IsPaused") ? " · pausiert" : "") + (s.optJSONObject("TranscodingInfo") != null ? " · transcodiert" : "");
                }
                final String dev = s.optString("DeviceName", "Gerät");
                item(c, dev + " · " + s.optString("Client", ""), s.optString("UserName") + " · " + what, Ui.INK3, null, () -> sessionMenu(s, dev));
            }
            if (c == null) note("Keine aktive Sitzung in den letzten 15 Minuten.", Ui.INK3);
            again(10_000);
        } else if (tab == TASKS) {
            JSONArray arr = new JSONArray(json);
            java.util.LinkedHashMap<String, List<JSONObject>> groups = new java.util.LinkedHashMap<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject t = arr.getJSONObject(i);
                if (t.optBoolean("IsHidden")) continue;
                String cat = t.optString("Category", "Sonstige");
                if (!groups.containsKey(cat)) groups.put(cat, new ArrayList<>());
                groups.get(cat).add(t);
            }
            boolean running = false;
            long now = System.currentTimeMillis();
            for (java.util.Map.Entry<String, List<JSONObject>> g : groups.entrySet()) {
                note(g.getKey(), Ui.INK3);
                LinearLayout c = card();
                for (JSONObject t : g.getValue()) {
                    String state = t.optString("State", "Idle");
                    running |= "Running".equals(state) || "Cancelling".equals(state);
                    JSONObject last = t.optJSONObject("LastExecutionResult");
                    double pct = t.isNull("CurrentProgressPercentage") ? -1 : t.optDouble("CurrentProgressPercentage", -1);
                    String lastStatus = last == null ? null : last.optString("Status", "");
                    StringBuilder sub = new StringBuilder(AdminLogic.taskStatus(state, pct, lastStatus, last == null ? null : last.optString("EndTimeUtc", ""), tz));
                    if (last != null) {
                        long st = AdminLogic.isoMs(last.optString("StartTimeUtc", "")), en = AdminLogic.isoMs(last.optString("EndTimeUtc", ""));
                        if (st > 0 && en >= st) sub.append("\nZuletzt: ").append(AdminLogic.fmtDate(last.optString("StartTimeUtc", ""), tz)).append(" · Dauer ").append(AdminLogic.fmtDuration(en - st));
                        String err = last.optString("ErrorMessage", "");
                        if ("Failed".equals(lastStatus) && !err.isEmpty()) sub.append("\nFehler: ").append(err.length() > 160 ? err.substring(0, 160) + " …" : err);
                    }
                    if ("Idle".equals(state)) {
                        long next = nextRun(t, last, now, tz);
                        if (next > 0) sub.append("\nNächste: ").append(AdminLogic.fmtNext(next, now, tz));
                    }
                    final JSONObject task = t;
                    item(c, t.optString("Name", "Aufgabe"), sub.toString(), "Failed".equals(lastStatus) ? RED : Ui.INK3, null, () -> taskMenu(task));
                    if ("Running".equals(state) && pct >= 0) bar(c, AdminLogic.frac(Math.round(pct), 100), 0xFFFFFFFF);
                }
            }
            if (groups.isEmpty()) note("Keine Aufgaben.", Ui.INK3);
            if (running) again(3000);
        } else if (tab == ACTIVITY) {
            JSONArray arr = new JSONObject(json).optJSONArray("Items");
            acts.clear();
            for (int i = 0; arr != null && i < arr.length(); i++) acts.add(arr.getJSONObject(i));
            actFull = arr != null && arr.length() >= PAGE;
            renderActivity();
        } else if (tab == STATS) {
            renderStats(new JSONObject(json));
        } else if (tab == DEVICES) {
            JSONArray arr = new JSONObject(json).optJSONArray("Items");
            LinearLayout c = null;
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject dv = arr.getJSONObject(i);
                if (c == null) c = card();
                final String id = dv.optString("Id", ""), name = dv.optString("Name", "Gerät");
                final boolean own = id.equals(jf.deviceId);
                String app = dv.optString("AppName", "") + (dv.optString("AppVersion", "").isEmpty() ? "" : " " + dv.optString("AppVersion"));
                item(c, name + (own ? " (dieses Gerät)" : ""), app + "\n" + dv.optString("LastUserName", "?") + " · zuletzt " + AdminLogic.fmtDate(dv.optString("DateLastActivity", ""), tz),
                        Ui.INK3, null, id.isEmpty() || own ? null : () -> confirm(name, "Das Gerät wird abgemeldet und aus der Liste entfernt. Es muss sich neu anmelden.", "Gerät entfernen",
                                () -> act("DELETE", "/Devices?id=" + encSafe(id), null, "Gerät entfernt", this::load)));
            }
            if (c == null) note("Keine Geräte.", Ui.INK3);
        } else {
            JSONObject o = new JSONObject(json);
            String name = o.optString("name", ""), text = o.optString("text", "");
            if (name.isEmpty()) { note("Keine Protokolle gefunden.", Ui.INK3); dashLink(); return; }
            note(name + " · letzte 300 Zeilen (Schlüssel ausgeblendet)", Ui.INK3);
            TextView t = Ui.text(a, text, P.T_TAB, 0xFFD0D0D6, Ui.REGULAR);
            t.setTypeface(Typeface.MONOSPACE);
            t.setTextIsSelectable(true);
            t.setPadding(d(P.S2), d(P.S2), d(P.S2), d(P.S2));
            t.setBackground(Ui.box(0xFF000000, P.R_PANEL, Ui.LINE, Math.max(1, d(1))));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = d(P.S2);
            body.addView(t, lp);
        }
        dashLink();
    }

    static String encSafe(String v) { try { return enc(v); } catch (Exception e) { return v; } }

    // ---- activity: filter chips + paging (the filter works on the entries loaded so far)

    private void renderActivity() {
        body.removeAllViews();
        LinearLayout chips = new LinearLayout(a);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"Alle", "Fehler", "Anmeldungen", "Wiedergabe"};
        for (int i = 0; i < names.length; i++) {
            final int f = i;
            TextView t = Ui.text(a, names[i], P.T_BODY, f == actFilter ? 0xFF000000 : Ui.TEXT, Ui.MEDIUM);
            t.setGravity(Gravity.CENTER);
            t.setPadding(d(P.GAP), d(P.S1), d(P.GAP), d(P.S1));
            t.setBackground(Ui.box(f == actFilter ? 0xFFFFFFFF : 0xFF2A2A2C, P.CTA / 2f, 0, 0));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = d(P.S1);
            chips.addView(t, lp);
            PhoneRows.tap(t, () -> { actFilter = f; renderActivity(); }, null);
        }
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = d(P.S2);
        body.addView(chips, cl);
        TimeZone tz = TimeZone.getDefault();
        LinearLayout c = null;
        for (JSONObject e : acts) {
            String sev = e.optString("Severity", "Information");
            if (!AdminLogic.activityMatches(actFilter, e.optString("Type", ""), sev)) continue;
            if (c == null) c = card();
            item(c, e.optString("Name", ""), AdminLogic.fmtDate(e.optString("Date", ""), tz) + " · " + AdminLogic.severity(sev),
                    AdminLogic.severe(sev) ? RED : "Warning".equals(sev) ? ORANGE : Ui.INK3, null, null);
        }
        if (c == null) note(actFull ? "Keine passenden Einträge unter den geladenen." : "Keine Einträge.", Ui.INK3);
        if (actFull) {
            TextView more = button("Mehr laden", false);
            LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, d(P.CTA));
            ml.topMargin = d(P.S2);
            body.addView(more, ml);
            PhoneRows.tap(more, this::loadMore, null);
        }
        dashLink();
    }

    private void loadMore() {
        final int my = gen, start = acts.size();
        io.execute(() -> {
            try {
                JSONArray arr = new JSONObject(jf.http("GET", "/System/ActivityLog/Entries?limit=" + PAGE + "&startIndex=" + start, null)).optJSONArray("Items");
                ui.post(() -> {
                    if (destroyed || my != gen || acts.size() != start) return;
                    try {
                        for (int i = 0; arr != null && i < arr.length(); i++) acts.add(arr.getJSONObject(i));
                        actFull = arr != null && arr.length() >= PAGE;
                        renderActivity();
                    } catch (Exception e) { PhoneTrackMenu.say(a, "Fehlgeschlagen"); }
                });
            } catch (Exception e) { ui.post(() -> { if (!destroyed) PhoneTrackMenu.say(a, reason(e)); }); }
        });
    }

    // ---- statistics

    void bar(LinearLayout c, float frac, int color) {
        FrameLayout f = new FrameLayout(a);
        f.setBackground(Ui.box(0x14FFFFFF, 3, 0, 0));
        View v = new View(a);
        v.setBackground(Ui.box(color, 3, 0, 0));
        f.addView(v, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, d(4));
        lp.leftMargin = lp.rightMargin = d(P.S2);
        lp.bottomMargin = d(P.S1);
        c.addView(f, lp);
        f.post(() -> { ViewGroup.LayoutParams l = v.getLayoutParams(); l.width = Math.max(d(2), Math.round(f.getWidth() * frac)); v.setLayoutParams(l); });
    }

    /** One row with a proportional bar below. */
    private void barRow(LinearLayout c, String label, String value, float frac) {
        item(c, label, null, 0, value, null);
        bar(c, frac, 0xFF6FA8FF);
    }

    /** Big number with a label (two per row). */
    private void bigPair(String n1, String l1, String n2, String l2) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
        rl.topMargin = d(P.S2);
        into.addView(r, rl);
        String[][] cells = {{n1, l1}, {n2, l2}};
        for (int i = 0; i < 2; i++) {
            if (cells[i][0] == null) { r.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f)); continue; }
            LinearLayout c = new LinearLayout(a);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(d(P.S2), d(P.GAP), d(P.S2), d(P.GAP));
            c.setBackground(Ui.box(Ui.CARD, P.R_PANEL, Ui.LINE, Math.max(1, d(1))));
            c.addView(Ui.text(a, cells[i][0], P.T_HERO, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
            c.addView(Ui.text(a, cells[i][1], P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i == 0) cl.rightMargin = d(P.S1);
            r.addView(c, cl);
        }
    }

    private static long cnt(JSONObject o, String k) { return o == null ? -1 : o.optLong(k, -1); }

    private static String num(long v) { return v < 0 ? "?" : AdminLogic.fmtCount(v); }

    private void renderStats(JSONObject o) throws Exception {
        JSONObject cn = o.getJSONObject("c"), rt = o.optJSONObject("rt"), nw = o.optJSONObject("new"), q = o.optJSONObject("q"), pl = o.optJSONObject("plays");
        long films = cn.optLong("MovieCount", 0), eps = cn.optLong("EpisodeCount", 0), songs = cn.optLong("SongCount", 0);
        bigPair(AdminLogic.fmtCount(films), "Filme", AdminLogic.fmtCount(cn.optLong("SeriesCount", 0)), "Serien");
        bigPair(AdminLogic.fmtCount(eps), "Folgen", AdminLogic.fmtCount(songs), "Lieder");
        LinearLayout c = card();
        item(c, "Alben", null, 0, AdminLogic.fmtCount(cn.optLong("AlbumCount", 0)), null);
        item(c, "Musikvideos", null, 0, AdminLogic.fmtCount(cn.optLong("MusicVideoCount", 0)), null);
        item(c, "Bücher", null, 0, AdminLogic.fmtCount(cn.optLong("BookCount", 0)), null);
        if (rt != null) {
            note("Gesamtlaufzeit", Ui.INK3);
            LinearLayout cr = card();
            item(cr, "Filme", null, 0, rt.optString("Movie", "–"), null);
            item(cr, "Folgen", null, 0, rt.optString("Episode", "–"), null);
            item(cr, "Musik", null, 0, rt.optString("Audio", "–"), null);
        }
        if (nw != null) {
            note("Neu hinzugefügt", Ui.INK3);
            LinearLayout cw = card();
            item(cw, "Filme und Folgen · 7 Tage", null, 0, num(cnt(nw, "v7")), null);
            item(cw, "Filme und Folgen · 30 Tage", null, 0, num(cnt(nw, "v30")), null);
            item(cw, "Lieder · 7 Tage", null, 0, num(cnt(nw, "a7")), null);
            item(cw, "Lieder · 30 Tage", null, 0, num(cnt(nw, "a30")), null);
        }
        JSONArray us = o.optJSONArray("users");
        if (us != null && us.length() > 0) {
            note("Nutzung je Benutzer", Ui.INK3);
            LinearLayout cu = card();
            for (int i = 0; i < us.length(); i++) {
                JSONObject u = us.getJSONObject(i);
                item(cu, u.optString("name", "?"), "Gesehen: " + num(cnt(u, "played")) + " · Favoriten: " + num(cnt(u, "fav")) + " · Angefangen: " + num(cnt(u, "resume")), Ui.INK3, null, null);
            }
        }
        bars("Top-Genres (Filme und Serien)", o.optJSONArray("genres"), " Titel");
        bars("Top-Künstler (nach Liedern)", o.optJSONArray("artists"), " Lieder");
        if (q != null) {
            note("Qualität", Ui.INK3);
            LinearLayout cq = card();
            long mt = cnt(q, "movies"), k4 = cnt(q, "k4");
            if (k4 >= 0) barRow(cq, "Filme in 4K", num(k4) + " (" + AdminLogic.pct(k4, mt) + ")", AdminLogic.frac(k4, mt));
            long tot = cnt(q, "total"), noimg = cnt(q, "noImg");
            if (noimg >= 0) barRow(cq, "Ohne Cover (Filme und Serien)", num(noimg) + " (" + AdminLogic.pct(noimg, tot) + ")", AdminLogic.frac(noimg, tot));
        }
        if (pl != null) {
            note("Wiedergaben (Aktivitätsprotokoll)", Ui.INK3);
            LinearLayout cp = card();
            item(cp, "Heute", null, 0, num(cnt(pl, "today")), null);
            item(cp, "Letzte 7 Tage", null, 0, num(cnt(pl, "week")) + (pl.optBoolean("cut") ? "+" : ""), null);
        }
        JSONArray ss = o.getJSONArray("s");
        int play = 0, tc = 0;
        for (int i = 0; i < ss.length(); i++) {
            JSONObject s = ss.getJSONObject(i);
            if (s.optJSONObject("NowPlayingItem") != null) play++;
            if (s.optJSONObject("TranscodingInfo") != null) tc++;
        }
        note("Jetzt", Ui.INK3);
        LinearLayout c2 = card();
        item(c2, "Aktive Wiedergaben", null, 0, String.valueOf(play), null);
        item(c2, "Transcodierende Sitzungen", null, 0, String.valueOf(tc), null);
        JSONObject st = o.optJSONObject("st");
        if (st == null) note("Speicherinformationen sind auf diesem Server nicht verfügbar.", Ui.INK3);
        else {
            note("Speicher", Ui.INK3);
            LinearLayout c3 = card();
            JSONObject pd = st.optJSONObject("ProgramDataFolder");
            if (pd != null) item(c3, "Programmdaten", null, 0, space(pd), null);
            JSONArray libs = st.optJSONArray("Libraries");
            for (int i = 0; libs != null && i < libs.length(); i++) {
                JSONObject l = libs.getJSONObject(i);
                JSONArray fo = l.optJSONArray("Folders");
                if (fo != null && fo.length() > 0) item(c3, l.optString("Name", "?"), null, 0, space(fo.getJSONObject(0)), null);
            }
        }
        LinearLayout c4 = card();
        item(c4, "Neu berechnen", "Statistik wird beim Öffnen einmal berechnet", Ui.INK3, null, () -> { statsCache = null; load(); });
    }

    /** Card with ranked bars from [[name, count], ...]. */
    private void bars(String title, JSONArray arr, String unit) throws Exception {
        if (arr == null || arr.length() == 0) return;
        note(title, Ui.INK3);
        LinearLayout c = card();
        long max = arr.getJSONArray(0).getLong(1);
        for (int i = 0; i < arr.length(); i++) barRow(c, arr.getJSONArray(i).getString(0), AdminLogic.fmtCount(arr.getJSONArray(i).getLong(1)) + unit, AdminLogic.frac(arr.getJSONArray(i).getLong(1), max));
    }

    /** "1,2 TB frei von 8,0 TB" from a storage folder object. */
    private static String space(JSONObject f) {
        long free = f.optLong("FreeSpace", -1), used = f.optLong("UsedSpace", -1);
        if (free < 0) return "?";
        return AdminLogic.fmtBytes(free) + " frei" + (used >= 0 ? " von " + AdminLogic.fmtBytes(free + used) : "");
    }

    // ---- scheduled tasks

    private static long nextRun(JSONObject task, JSONObject last, long now, TimeZone tz) {
        JSONArray tr = task.optJSONArray("Triggers");
        long lastEnd = last == null ? -1 : AdminLogic.isoMs(last.optString("EndTimeUtc", "")), best = -1;
        for (int i = 0; tr != null && i < tr.length(); i++) {
            JSONObject t = tr.optJSONObject(i);
            if (t == null) continue;
            long n = AdminLogic.nextRunMs(t.optString("Type", ""), t.optLong("TimeOfDayTicks", 0), t.optLong("IntervalTicks", 0), t.optString("DayOfWeek", ""), now, lastEnd, tz);
            if (n > 0 && (best < 0 || n < best)) best = n;
        }
        return best;
    }

    private static String triggerLine(JSONObject t) {
        return AdminLogic.triggerText(t.optString("Type", ""), t.optLong("TimeOfDayTicks", 0), t.optLong("IntervalTicks", 0), t.optString("DayOfWeek", ""));
    }

    private void taskMenu(JSONObject t) {
        final String id = t.optString("Id", ""), name = t.optString("Name", "Aufgabe"), state = t.optString("State", "Idle");
        final JSONArray tr = t.optJSONArray("Triggers") == null ? new JSONArray() : t.optJSONArray("Triggers");
        List<Overlays.Row> rows = new ArrayList<>();
        StringBuilder h = new StringBuilder(t.optString("Description", ""));
        if (h.length() > 0) h.append("\n\n");
        h.append("Auslöser:");
        if (tr.length() == 0) h.append("\nkeine (nur manuell)");
        for (int i = 0; i < tr.length(); i++) h.append("\n").append(triggerLine(tr.optJSONObject(i)));
        rows.add(Overlays.Row.head(h.toString()));
        if ("Idle".equals(state)) rows.add(new Overlays.Row("Jetzt ausführen", null, () -> confirm(name, "Diese Aufgabe jetzt ausführen?", "Ausführen",
                () -> act("POST", "/ScheduledTasks/Running/" + encSafe(id), null, "Aufgabe gestartet", () -> again(1500)))));
        else rows.add(new Overlays.Row("Abbrechen", null, () -> confirm(name, "Die laufende Aufgabe wird abgebrochen.", "Aufgabe abbrechen",
                () -> act("DELETE", "/ScheduledTasks/Running/" + encSafe(id), null, "Wird abgebrochen", () -> again(1500)))).color(RED));
        rows.add(new Overlays.Row("Auslöser hinzufügen", null, () -> addTrigger(id, name, tr)));
        for (int i = 0; i < tr.length(); i++) {
            final int k = i;
            final String line = triggerLine(tr.optJSONObject(i));
            rows.add(new Overlays.Row("Entfernen: " + line, null, () -> {
                JSONArray n = new JSONArray();
                for (int j = 0; j < tr.length(); j++) if (j != k) n.put(tr.opt(j));
                confirm(name, "Auslöser „" + line + "“ entfernen?" + (n.length() == 0 ? " Die Aufgabe läuft danach nur noch manuell." : ""), "Entfernen", () -> saveTriggers(id, n));
            }).color(RED));
        }
        a.showOverlay(PhoneRows.sheet(a, name, rows));
    }

    private void addTrigger(String id, String name, JSONArray tr) {
        final long H = 3600 * AdminLogic.TPS;
        final Object[][] pre = {{"StartupTrigger", 0L, 0L, ""}, {"DailyTrigger", AdminLogic.tod(3, 0), 0L, ""}, {"DailyTrigger", AdminLogic.tod(2, 0), 0L, ""},
                {"IntervalTrigger", 0L, 6 * H, ""}, {"IntervalTrigger", 0L, 12 * H, ""}, {"WeeklyTrigger", AdminLogic.tod(2, 0), 0L, "Monday"}, {"WeeklyTrigger", AdminLogic.tod(4, 0), 0L, "Sunday"}};
        List<Overlays.Row> rows = new ArrayList<>();
        for (Object[] p : pre) {
            final String type = (String) p[0], day = (String) p[3], text = AdminLogic.triggerText(type, (Long) p[1], (Long) p[2], day);
            final long tod = (Long) p[1], iv = (Long) p[2];
            rows.add(new Overlays.Row(text, null, () -> {
                try {
                    JSONArray n = new JSONArray(tr.toString());
                    n.put(new JSONObject(AdminLogic.triggerJson(type, tod, iv, day)));
                    confirm(name, "Auslöser „" + text + "“ hinzufügen?", "Hinzufügen", () -> saveTriggers(id, n));
                } catch (Exception ignored) {}
            }));
        }
        a.showOverlay(PhoneRows.sheet(a, "Auslöser hinzufügen", rows));
    }

    private void saveTriggers(String id, JSONArray all) {
        act("POST", "/ScheduledTasks/" + encSafe(id) + "/Triggers", all.toString(), "Gespeichert", () -> again(500));
    }

    private void sessionMenu(JSONObject s, String device) {
        final String id = s.optString("Id", ""), devId = s.optString("DeviceId", "");
        JSONObject np = s.optJSONObject("NowPlayingItem"), ps = s.optJSONObject("PlayState"), tr = s.optJSONObject("TranscodingInfo");
        List<Overlays.Row> rows = new ArrayList<>();
        String ip = AdminLogic.ip(s.optString("RemoteEndPoint", ""));
        String info = s.optString("UserName", "") + " · " + s.optString("Client", "") + " " + s.optString("ApplicationVersion", "") + (ip.isEmpty() ? "" : "\nIP: " + ip);
        if (tr != null) {
            JSONArray rs = tr.optJSONArray("TranscodeReasons");
            StringBuilder r = new StringBuilder();
            for (int i = 0; rs != null && i < rs.length(); i++) { if (i > 0) r.append(','); r.append(rs.optString(i)); }
            String t = AdminLogic.transcode(tr.optString("VideoCodec", ""), tr.optString("AudioCodec", ""), tr.optLong("Bitrate", 0), r.toString(),
                    tr.optString("HardwareAccelerationType", ""), tr.optBoolean("IsVideoDirect"), tr.optBoolean("IsAudioDirect"));
            if (!t.isEmpty()) info += "\n" + t;
        } else if (np != null) info += "\nDirekte Wiedergabe";
        rows.add(Overlays.Row.head(info));
        if (np != null) {
            final long pos = ps == null ? 0 : ps.optLong("PositionTicks", 0);
            rows.add(new Overlays.Row(ps != null && ps.optBoolean("IsPaused") ? "Fortsetzen" : "Pausieren", null, () -> act("POST", "/Sessions/" + id + "/Playing/PlayPause", null, "Gesendet", () -> again(1000))));
            rows.add(new Overlays.Row("30 Sekunden zurück", null, () -> act("POST", "/Sessions/" + id + "/Playing/Seek?seekPositionTicks=" + Math.max(0, pos - 300_000_000L), null, "Gesendet", () -> again(1000))));
            rows.add(new Overlays.Row("30 Sekunden vor", null, () -> act("POST", "/Sessions/" + id + "/Playing/Seek?seekPositionTicks=" + (pos + 300_000_000L), null, "Gesendet", () -> again(1000))));
        }
        rows.add(new Overlays.Row("Nachricht senden", null, () -> message(id, device)));
        if (np != null) rows.add(new Overlays.Row("Wiedergabe stoppen", null, () ->
                confirm("Wiedergabe stoppen?", "Auf „" + device + "“ wird die Wiedergabe beendet.", "Stoppen",
                        () -> act("POST", "/Sessions/" + id + "/Playing/Stop", null, "Wiedergabe gestoppt", () -> again(1000)))).color(RED));
        if (!devId.isEmpty() && !devId.equals(jf.deviceId)) rows.add(new Overlays.Row("Abmelden erzwingen", null, () ->
                confirm("Abmelden erzwingen?", "„" + device + "“ wird abgemeldet und muss sich neu anmelden.", "Abmelden",
                        () -> act("DELETE", "/Devices?id=" + encSafe(devId), null, "Gerät abgemeldet", () -> again(1000)))).color(RED));
        a.showOverlay(PhoneRows.sheet(a, device, rows));
    }

    private void message(String id, String device) {
        prompt("Nachricht an " + device, "Text der Nachricht", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 200, "Senden", t -> t.trim().isEmpty() ? "Bitte Text eingeben" : null, t -> {
            try {
                act("POST", "/Sessions/" + id + "/Message", new JSONObject().put("Header", "Nachricht vom Administrator").put("Text", t.trim()).put("TimeoutMs", 15000).toString(), "Nachricht gesendet", null);
            } catch (Exception ignored) {}
        });
    }

    /** Text input as a panel over the page. `check` returns an error text (panel stays open) or null; `ok` gets the text. A password field (TYPE_TEXT_VARIATION_PASSWORD) is masked and never kept. */
    void prompt(String title, String hint, String initial, int inputType, int maxLen, String yes, java.util.function.Function<String, String> check, java.util.function.Consumer<String> ok) {
        Overlay o = new Overlay(a) {
            @Override boolean handleKey(KeyEvent e) { return false; }
            @Override View first() { return null; }
        };
        o.setBackgroundColor(0xCC000000);
        o.setClickable(true);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setPadding(d(P.S2 + 4), d(P.S2 + 4), d(P.S2 + 4), d(P.S2 + 4));
        panel.setBackground(Ui.box(0xFF1C1C1E, P.R_PANEL + 4, Ui.LINE, Math.max(1, d(1))));
        panel.addView(Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        EditText in = new EditText(a);
        in.setInputType(inputType);
        in.setFilters(new InputFilter[] {new InputFilter.LengthFilter(maxLen)});
        boolean multi = (inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        in.setSingleLine(!multi);
        if (multi) in.setMaxLines(9);
        in.setHint(hint);
        in.setHintTextColor(Ui.INK3);
        in.setTextColor(Ui.TEXT);
        in.setText(initial);
        in.setSelection(in.getText().length());
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, d(P.T_BODY));
        in.setBackground(Ui.box(0xFF000000, P.R_CARD, Ui.LINE, Math.max(1, d(1))));
        in.setPadding(d(P.GAP), multi ? d(P.S1) : 0, d(P.GAP), multi ? d(P.S1) : 0);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, multi ? -2 : d(48));
        il.topMargin = d(P.S2);
        panel.addView(in, il);
        TextView err = Ui.text(a, "", P.T_CAPTION, RED, Ui.MEDIUM);
        err.setVisibility(View.GONE);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.topMargin = d(P.S1);
        panel.addView(err, el);
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, d(P.CTA));
        bl.topMargin = d(P.S2);
        panel.addView(btns, bl);
        TextView cancel = button("Abbrechen", false), send = button(yes, true);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -1, 1f);
        cl.rightMargin = d(P.S1);
        btns.addView(cancel, cl);
        btns.addView(send, new LinearLayout.LayoutParams(0, -1, 1f));
        Runnable close = () -> { hideKeys(in); a.closeOverlay(); };
        PhoneRows.tap(cancel, close, null);
        PhoneRows.tap(send, () -> {
            String t = in.getText().toString();
            String e = check == null ? null : check.apply(t);
            if (e != null) { show(err, e, RED); return; }
            close.run();
            ok.accept(t);
        }, null);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        pl.topMargin = P.top + d(70);
        pl.leftMargin = pl.rightMargin = d(P.EDGE);
        o.addView(panel, pl);
        a.showOverlay(o);
        in.requestFocus();
    }

    /** Restart / shut down: the server may drop the connection before answering, which is the normal outcome. */
    private void power(String path, String okText) {
        io.execute(() -> {
            String m;
            try { jf.http("POST", path, null); m = okText; }
            catch (Exception e) {
                String em = e.getMessage() == null ? "" : e.getMessage();
                m = em.startsWith("HTTP") ? "Fehlgeschlagen (" + em + ")" : "Keine Antwort: bitte prüfen, ob der Server reagiert hat";
            }
            final String msg = m;
            ui.post(() -> { if (!destroyed) PhoneTrackMenu.say(a, msg); });
        });
    }

    /** "Im Jellyfin-Dashboard öffnen" row at the end of a merged page (the matching route of the open tab). */
    void dashLink() {
        if (pageIdx < 0) return;
        LinearLayout c = card();
        item(c, "Im Jellyfin-Dashboard öffnen", "Die Web-Oberfläche für das, was hier fehlt", Ui.INK3, null,
                () -> a.push(new PhoneWebAdmin(a, TAB_NAMES[tab], AdminLogic.dashUrl(jf.server(), AdminLogic.DASH[tab]))));
    }

    // ------------------------------------------------------------------ dashboard

    private static final String[] DASH_KEYS = {"i", "c", "s", "t", "a"};
    private static final String[] DASH_PATHS = {"/System/Info", "/Items/Counts", "/Sessions?ActiveWithinSeconds=900", "/ScheduledTasks", "/System/ActivityLog/Entries?limit=5&startIndex=0"};

    /** Five requests in parallel; a refused one only drops its card. All five failing = the error of the first. */
    private String dash() throws Exception {
        final String[] res = new String[DASH_PATHS.length];
        final Exception[] errs = new Exception[DASH_PATHS.length];
        Thread[] th = new Thread[DASH_PATHS.length];
        for (int i = 0; i < th.length; i++) {
            final int k = i;
            th[i] = new Thread(() -> { try { res[k] = jf.http("GET", DASH_PATHS[k], null, 12000); } catch (Exception e) { errs[k] = e; } }, "ff-dash");
            th[i].start();
        }
        for (Thread t : th) t.join();
        JSONObject o = new JSONObject();
        for (int i = 0; i < res.length; i++) {
            if (res[i] == null) continue;
            try { o.put(DASH_KEYS[i], i == 2 || i == 3 ? (Object) new JSONArray(res[i]) : (Object) new JSONObject(res[i])); } catch (Exception ignored) { /* card stays hidden */ }
        }
        if (o.length() == 0) throw errs[0] != null ? errs[0] : new Exception("no data");
        return o.toString();
    }

    private void renderDash(JSONObject o) throws Exception {
        into = dashBox;
        dashBox.removeAllViews();
        try {
            TimeZone tz = TimeZone.getDefault();
            JSONObject info = o.optJSONObject("i"), cn = o.optJSONObject("c");
            JSONArray ss = o.optJSONArray("s"), tasks = o.optJSONArray("t");
            JSONObject act = o.optJSONObject("a");
            if (info != null) {
                LinearLayout c = card();
                c.setPadding(d(P.S2), d(P.S2), d(P.S2), d(P.S2));
                c.addView(Ui.text(a, info.optString("ServerName", "Jellyfin"), 22, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
                LinearLayout vr = new LinearLayout(a);
                vr.setGravity(Gravity.CENTER_VERTICAL);
                vr.addView(Ui.text(a, "Jellyfin " + info.optString("Version", "?"), P.T_BODY, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
                if (info.optBoolean("HasUpdateAvailable")) {
                    TextView b = Ui.text(a, "Update verfügbar", P.T_CAPTION, 0xFF000000, Ui.BOLD);
                    b.setPadding(d(P.GAP), d(Dim.S0), d(P.GAP), d(Dim.S0));
                    b.setBackground(Ui.box(ORANGE, P.R_CARD, 0, 0));
                    LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
                    bl.leftMargin = d(P.GAP);
                    vr.addView(b, bl);
                }
                LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, -2);
                vl.topMargin = d(Dim.S0);
                c.addView(vr, vl);
                String os = info.optString("OperatingSystemDisplayName", ""), sys = AdminLogic.join(" · ", os.isEmpty() ? info.optString("OperatingSystem", "") : os, info.optString("SystemArchitecture", ""));
                if (!sys.isEmpty()) { // Jellyfin 10.11 reports it only sometimes
                    LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
                    sl.topMargin = d(Dim.S0);
                    c.addView(Ui.text(a, sys, P.T_CAPTION, Ui.INK3, Ui.REGULAR), sl);
                }
            }
            int active = 0;
            for (int i = 0; ss != null && i < ss.length(); i++) if (!ss.getJSONObject(i).optString("UserName", "").isEmpty()) active++;
            if (cn != null) {
                bigPair(AdminLogic.fmtCount(cn.optLong("MovieCount", 0)), "Filme", AdminLogic.fmtCount(cn.optLong("SeriesCount", 0)), "Serien");
                bigPair(AdminLogic.fmtCount(cn.optLong("SongCount", 0)), "Lieder", ss == null ? null : String.valueOf(active), ss == null ? null : "Aktive Sitzungen");
            }
            LinearLayout c2 = card();
            item(c2, "Bibliotheken scannen", "Sucht nach neuen und geänderten Dateien", Ui.INK3, null, () ->
                    confirm("Bibliotheken scannen?", "Alle Bibliotheken werden jetzt nach Änderungen durchsucht. Das kann dauern und den Server belasten.", "Scannen",
                            () -> act("POST", "/Library/Refresh", null, "Scan gestartet", () -> again(1500))));
            if (ss != null) {
                note("Läuft gerade", Ui.INK3);
                LinearLayout c = card();
                int n = 0;
                for (int i = 0; i < ss.length(); i++) {
                    JSONObject s = ss.getJSONObject(i), np = s.optJSONObject("NowPlayingItem"), ps = s.optJSONObject("PlayState");
                    if (np == null || s.optString("UserName", "").isEmpty()) continue;
                    n++;
                    JSONArray ar = np.optJSONArray("Artists");
                    String what = AdminLogic.nowPlaying(np.optString("Name", ""), np.optString("SeriesName", ""), ar != null && ar.length() > 0 ? ar.optString(0) : "");
                    long pos = ps == null ? 0 : ps.optLong("PositionTicks", 0), run = np.optLong("RunTimeTicks", 0);
                    final String dev = s.optString("DeviceName", "Gerät");
                    item(c, dev + " · " + s.optString("UserName"), AdminLogic.join(" · ", what, ps != null && ps.optBoolean("IsPaused") ? "pausiert" : "", s.optJSONObject("TranscodingInfo") != null ? "transcodiert" : ""),
                            Ui.INK3, AdminLogic.progress(pos, run), () -> sessionMenu(s, dev));
                    bar(c, AdminLogic.frac(pos, run), 0xFFFFFFFF);
                }
                if (n == 0) item(c, "Gerade läuft nichts", null, 0, null, null);
                again(10_000);
            }
            boolean head = false;
            for (int i = 0; tasks != null && i < tasks.length(); i++) {
                JSONObject t = tasks.getJSONObject(i);
                String st = t.optString("State", "Idle");
                if (!"Running".equals(st) && !"Cancelling".equals(st)) continue;
                if (!head) { note("Laufende Aufgaben", Ui.INK3); head = true; }
                LinearLayout c = card();
                double pct = t.isNull("CurrentProgressPercentage") ? -1 : t.optDouble("CurrentProgressPercentage", -1);
                item(c, t.optString("Name", "Aufgabe"), AdminLogic.taskStatus(st, pct, null, null, tz), Ui.INK3, null, () -> a.push(new PhoneAdmin(a, PG_MAINT, String.valueOf(TASKS), null)));
                if (pct >= 0) bar(c, AdminLogic.frac(Math.round(pct), 100), 0xFFFFFFFF);
            }
            JSONArray en = act == null ? null : act.optJSONArray("Items");
            if (en != null && en.length() > 0) {
                note("Letzte Aktivität", Ui.INK3);
                LinearLayout c = card();
                for (int i = 0; i < en.length() && i < 5; i++) {
                    JSONObject e = en.getJSONObject(i);
                    String sev = e.optString("Severity", "Information");
                    item(c, e.optString("Name", ""), AdminLogic.fmtDate(e.optString("Date", ""), tz) + " · " + AdminLogic.severity(sev),
                            AdminLogic.severe(sev) ? RED : "Warning".equals(sev) ? ORANGE : Ui.INK3, null, null);
                }
                item(c, "Alle anzeigen", null, 0, null, () -> a.push(new PhoneAdmin(a, PG_MAINT, String.valueOf(ACTIVITY), null)));
            }
        } finally { into = body; }
    }

    /** Entry cards below the dashboard. */
    private void buildNav() {
        note("Verwalten", Ui.INK3);
        LinearLayout c = card();
        String[] names = {"Inhalte", "Nutzer & Geräte", "Plugins", "Einstellungen", "Wartung"};
        String[] subs = {"Bibliotheken, Statistik", "Benutzer, Geräte, Sitzungen", "Installiert, Katalog, Repositories", "Allgemein, Wiedergabe, Netzwerk, Schlüssel, Backups", "Aufgaben, Protokolle, Aktivität, Neustart"};
        for (int i = 0; i < names.length; i++) {
            final int pg = PG_CONTENT + i;
            item(c, names[i], subs[i], Ui.INK3, null, () -> a.push(new PhoneAdmin(a, pg)));
        }
        LinearLayout w = card();
        item(w, "Im Jellyfin-Dashboard öffnen", null, 0, null, () -> a.push(new PhoneWebAdmin(a, "Dashboard", AdminLogic.dashUrl(jf.server(), "/dashboard"))));
    }

    // ------------------------------------------------------------------ lifecycle

    private boolean paused;

    @Override void resume() { if (paused && mode != QUICK && !mg.dirty()) load(); paused = false; }
    @Override void pause() { paused = true; ui.removeCallbacksAndMessages(null); }
    @Override void destroy() { destroyed = true; ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override boolean handleKey(KeyEvent e) { return false; }
}
