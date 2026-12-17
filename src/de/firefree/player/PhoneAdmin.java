package de.firefree.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Sub-pages of the phone settings: Quick Connect (approve a code shown on another device) and, for administrators only, the server
 * administration (server info, sessions, scheduled tasks, activity, users). All requests go through Jf.http (token in the header only),
 * off the UI thread. Pure parts: AdminLogic.
 */
final class PhoneAdmin extends Screen {
    static final int QUICK = 0, SERVER = 1, SESSIONS = 2, TASKS = 3, ACTIVITY = 4, USERS = 5;
    private static final String[] TITLES = {"Quick Connect", "Server", "Aktive Sitzungen", "Geplante Aufgaben", "Aktivität", "Benutzer"};
    private static final int RED = 0xFFFF6B63, ORANGE = 0xFFFFB454, GREEN = 0xFF6FE0A0;

    private final PhoneActivity a;
    private final Jf jf;
    private final int mode;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-admin"); t.setDaemon(true); return t; });
    private final LinearLayout body;
    private boolean destroyed;
    private int gen; // a newer load makes older answers obsolete

    private static int d(float v) { return Ui.dp(v); }

    PhoneAdmin(PhoneActivity act, int mode) {
        super(act);
        this.a = act;
        this.jf = act.jf;
        this.mode = mode;
        setBackgroundColor(Ui.BG);
        Page page = new Page(act);
        page.setFillViewport(false);
        addView(page, new LayoutParams(-1, -1));
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(P.EDGE), P.top + d(P.TOP_GAP + P.CTRL + 14), d(P.EDGE), P.pageEnd());
        page.content.addView(col, new LinearLayout.LayoutParams(-1, -2));
        col.addView(Ui.text(act, TITLES[mode], P.T_PAGE, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        col.addView(body, new LinearLayout.LayoutParams(-1, -2));

        View back = PhoneRows.roundButton(act, IconView.BACK, 0xB31E1E20);
        LayoutParams bl = new LayoutParams(d(P.CTRL), d(P.CTRL), Gravity.TOP | Gravity.START);
        bl.leftMargin = d(P.EDGE);
        bl.topMargin = P.top + d(P.TOP_GAP);
        addView(back, bl);
        PhoneRows.tap(back, a::back, null);

        if (mode == QUICK) buildQuick(); else load();
    }

    // ------------------------------------------------------------------ building blocks

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.box(Ui.CARD, P.R_PANEL, Ui.LINE, Math.max(1, d(1))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = d(P.S2);
        body.addView(c, lp);
        return c;
    }

    private void divider(LinearLayout c) {
        View v = new View(a);
        v.setBackgroundColor(0x14FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, d(1)));
        lp.leftMargin = d(P.S2);
        c.addView(v, lp);
    }

    /** Row: title (+ optional second line) left, optional value right; tap == null = display only. Dividers between rows. */
    private void item(LinearLayout c, String title, String sub, int subColor, String right, Runnable tap) {
        if (c.getChildCount() > 0) divider(c);
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(P.S2), d(12), d(P.S2), d(12));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(Ui.text(a, title, P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(a, sub, P.T_CAPTION, subColor, Ui.REGULAR);
            s.setLineSpacing(0, 1.2f);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
            sl.topMargin = d(3);
            tx.addView(s, sl);
        }
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        if (right != null && !right.isEmpty()) {
            TextView v = Ui.text(a, right, P.T_META, Ui.INK3, Ui.REGULAR);
            v.setSingleLine(true);
            v.setEllipsize(TextUtils.TruncateAt.END);
            v.setMaxWidth(d(170));
            LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-2, -2);
            vl.leftMargin = d(8);
            r.addView(v, vl);
        }
        if (tap != null) {
            IconView ch = new IconView(a, IconView.CHEVRON, 16);
            ch.setColor(Ui.INK3);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(d(16), d(16));
            cl.leftMargin = d(6);
            r.addView(ch, cl);
            PhoneRows.tap(r, tap, null);
        }
        c.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    private void note(String t, int color) {
        TextView v = Ui.text(a, t, P.T_BODY, color, Ui.REGULAR);
        v.setLineSpacing(0, 1.25f);
        v.setPadding(d(4), d(P.S3), d(4), 0);
        body.addView(v, new LinearLayout.LayoutParams(-1, -2));
    }

    private void fail(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        body.removeAllViews();
        note(m.startsWith("HTTP") ? "Der Server hat abgelehnt (" + m + ")." : "Server nicht erreichbar.", RED);
    }

    private static String reason(Exception e) { return AdminLogic.quickError(e.getMessage()); }

    /** Confirmation as a sheet: `what` explains, the red row runs `go`. */
    private void confirm(String title, String what, String yes, Runnable go) {
        List<Overlays.Row> rows = new ArrayList<>();
        if (what != null) rows.add(Overlays.Row.head(what));
        rows.add(new Overlays.Row(yes, null, go).color(RED));
        rows.add(new Overlays.Row("Abbrechen", null, null));
        a.showOverlay(PhoneRows.sheet(a, title, rows));
    }

    /** Fire-and-report request: "ok" text on success, the reason otherwise; `after` runs on the UI thread on success. */
    private void act(String method, String path, String bodyJson, String ok, Runnable after) {
        io.execute(() -> {
            String res;
            boolean good = true;
            try { jf.http(method, path, bodyJson); res = ok; }
            catch (Exception e) {
                good = false;
                String m = e.getMessage() == null ? "" : e.getMessage();
                res = m.startsWith("HTTP") ? "Fehlgeschlagen (" + m + ")" : "Server nicht erreichbar";
            }
            final String msg = res;
            final boolean g = good;
            ui.post(() -> { if (destroyed) return; PhoneTrackMenu.say(a, msg); if (g && after != null) after.run(); });
        });
    }

    private TextView button(String text, boolean primary) {
        TextView b = Ui.text(a, text, P.T_BODY + 1, primary ? 0xFF000000 : Ui.TEXT, Ui.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.box(primary ? 0xFFFFFFFF : 0xFF2A2A2E, P.CTA / 2f, 0, 0));
        return b;
    }

    private void hideKeys(View v) {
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
        in.setBackground(Ui.box(0xFF000000, 12, Ui.LINE, Math.max(1, d(1))));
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

    private void load() {
        final int my = ++gen;
        io.execute(() -> {
            try {
                String path = mode == SERVER ? "/System/Info" : mode == SESSIONS ? "/Sessions?ActiveWithinSeconds=900"
                        : mode == TASKS ? "/ScheduledTasks" : mode == ACTIVITY ? "/System/ActivityLog/Entries?limit=50" : "/Users";
                String json = jf.http("GET", path, null);
                ui.post(() -> {
                    if (destroyed || my != gen) return;
                    try { render(json); } catch (Exception e) { fail(e); }
                });
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed && my == gen) fail(e); });
            }
        });
    }

    private void again(long ms) {
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(this::load, ms);
    }

    private void render(String json) throws Exception {
        body.removeAllViews();
        TimeZone tz = TimeZone.getDefault();
        if (mode == SERVER) {
            JSONObject o = new JSONObject(json);
            LinearLayout c = card();
            item(c, "Name", null, 0, o.optString("ServerName", "?"), null);
            item(c, "Version", null, 0, o.optString("Version", "?"), null);
            String os = o.optString("OperatingSystemDisplayName", "");
            String sys = os.isEmpty() ? o.optString("OperatingSystem", "") : os;
            if (!sys.isEmpty()) item(c, "System", null, 0, sys, null); // Jellyfin 10.11 no longer reports it
            LinearLayout c2 = card();
            item(c2, "Bibliotheken scannen", "Sucht nach neuen und geänderten Dateien", Ui.INK3, null, () ->
                    confirm("Bibliotheken scannen?", "Alle Bibliotheken werden jetzt nach Änderungen durchsucht. Das kann dauern und den Server belasten.", "Scannen",
                            () -> act("POST", "/Library/Refresh", null, "Scan gestartet", null)));
            LinearLayout c3 = card();
            item(c3, "Server neu starten", "Alle Sitzungen werden unterbrochen", RED, null, () ->
                    confirm("Server neu starten?", "Der Server ist danach einige Minuten nicht erreichbar. Laufende Wiedergaben aller Nutzer brechen ab.", "Server neu starten", () ->
                            io.execute(() -> {
                                String m;
                                try { jf.http("POST", "/System/Restart", null); m = "Server startet neu …"; }
                                catch (Exception e) {
                                    String em = e.getMessage() == null ? "" : e.getMessage();
                                    m = em.startsWith("HTTP") ? "Fehlgeschlagen (" + em + ")" : "Keine Antwort: bitte prüfen, ob der Server neu startet";
                                }
                                final String msg = m;
                                ui.post(() -> { if (!destroyed) PhoneTrackMenu.say(a, msg); });
                            })));
        } else if (mode == SESSIONS) {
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
                            + (ps != null && ps.optBoolean("IsPaused") ? " · pausiert" : "");
                }
                final String id = s.getString("Id"), dev = s.optString("DeviceName", "Gerät");
                final boolean playing = np != null;
                item(c, dev + " · " + s.optString("Client", ""), s.optString("UserName") + " · " + what, Ui.INK3, null, () -> sessionMenu(id, dev, playing));
            }
            if (c == null) note("Keine aktive Sitzung in den letzten 15 Minuten.", Ui.INK3);
            again(10_000);
        } else if (mode == TASKS) {
            JSONArray arr = new JSONArray(json);
            LinearLayout c = null;
            boolean running = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject t = arr.getJSONObject(i);
                if (t.optBoolean("IsHidden")) continue;
                if (c == null) c = card();
                String state = t.optString("State", "Idle");
                running |= "Running".equals(state) || "Cancelling".equals(state);
                JSONObject last = t.optJSONObject("LastExecutionResult");
                double pct = t.isNull("CurrentProgressPercentage") ? -1 : t.optDouble("CurrentProgressPercentage", -1);
                String st = AdminLogic.taskStatus(state, pct, last == null ? null : last.optString("Status", ""), last == null ? null : last.optString("EndTimeUtc", ""), tz);
                final String id = t.getString("Id"), name = t.optString("Name", "Aufgabe");
                final boolean busy = !"Idle".equals(state);
                item(c, name, st, "Failed".equals(last == null ? "" : last.optString("Status")) ? RED : Ui.INK3, null, () -> {
                    if (busy) { PhoneTrackMenu.say(a, "Läuft bereits"); return; }
                    confirm(name, "Diese Aufgabe jetzt ausführen?", "Ausführen", () -> act("POST", "/ScheduledTasks/Running/" + id, null, "Aufgabe gestartet", () -> again(1500)));
                });
            }
            if (c == null) note("Keine Aufgaben.", Ui.INK3);
            if (running) again(3000);
        } else if (mode == ACTIVITY) {
            JSONArray arr = new JSONObject(json).optJSONArray("Items");
            LinearLayout c = null;
            for (int i = 0; arr != null && i < arr.length() && i < 50; i++) {
                JSONObject e = arr.getJSONObject(i);
                if (c == null) c = card();
                String sev = e.optString("Severity", "Information");
                item(c, e.optString("Name", ""), AdminLogic.fmtDate(e.optString("Date", ""), tz) + " · " + AdminLogic.severity(sev),
                        AdminLogic.severe(sev) ? RED : "Warning".equals(sev) ? ORANGE : Ui.INK3, null, null);
            }
            if (c == null) note("Keine Einträge.", Ui.INK3);
        } else {
            JSONArray arr = new JSONArray(json);
            LinearLayout c = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject u = arr.getJSONObject(i);
                if (c == null) c = card();
                JSONObject pol = u.optJSONObject("Policy");
                boolean admin = pol != null && pol.optBoolean("IsAdministrator"), off = pol != null && pol.optBoolean("IsDisabled");
                item(c, u.optString("Name", "?"), "Zuletzt aktiv: " + AdminLogic.fmtDate(u.optString("LastActivityDate", ""), tz) + (off ? " · deaktiviert" : ""),
                        Ui.INK3, admin ? "Administrator" : null, null);
            }
            if (c == null) note("Keine Benutzer.", Ui.INK3);
        }
    }

    private void sessionMenu(String id, String device, boolean playing) {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(new Overlays.Row("Nachricht senden", null, () -> message(id, device)));
        if (playing) rows.add(new Overlays.Row("Wiedergabe stoppen", null, () ->
                confirm("Wiedergabe stoppen?", "Auf „" + device + "“ wird die Wiedergabe beendet.", "Stoppen",
                        () -> act("POST", "/Sessions/" + id + "/Playing/Stop", null, "Wiedergabe gestoppt", () -> again(1000)))).color(RED));
        a.showOverlay(PhoneRows.sheet(a, device, rows));
    }

    private void message(String id, String device) {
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
        panel.addView(Ui.text(a, "Nachricht an " + device, P.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        EditText in = new EditText(a);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        in.setFilters(new InputFilter[] {new InputFilter.LengthFilter(200)});
        in.setSingleLine(true);
        in.setHint("Text der Nachricht");
        in.setHintTextColor(Ui.INK3);
        in.setTextColor(Ui.TEXT);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, d(P.T_BODY));
        in.setBackground(Ui.box(0xFF000000, 12, Ui.LINE, Math.max(1, d(1))));
        in.setPadding(d(14), 0, d(14), 0);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, d(48));
        il.topMargin = d(P.S2);
        panel.addView(in, il);
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, d(P.CTA));
        bl.topMargin = d(P.S2);
        panel.addView(btns, bl);
        TextView cancel = button("Abbrechen", false), send = button("Senden", true);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -1, 1f);
        cl.rightMargin = d(P.S1);
        btns.addView(cancel, cl);
        btns.addView(send, new LinearLayout.LayoutParams(0, -1, 1f));
        Runnable close = () -> { hideKeys(in); a.closeOverlay(); };
        PhoneRows.tap(cancel, close, null);
        PhoneRows.tap(send, () -> {
            String t = in.getText().toString().trim();
            if (t.isEmpty()) return;
            close.run();
            try {
                act("POST", "/Sessions/" + id + "/Message", new JSONObject().put("Header", "Nachricht vom Administrator").put("Text", t).put("TimeoutMs", 15000).toString(), "Nachricht gesendet", null);
            } catch (Exception ignored) {}
        }, null);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        pl.topMargin = P.top + d(70);
        pl.leftMargin = pl.rightMargin = d(P.EDGE);
        o.addView(panel, pl);
        a.showOverlay(o);
        in.requestFocus();
    }

    // ------------------------------------------------------------------ lifecycle

    private boolean paused;

    @Override void resume() { if (paused && mode != QUICK) load(); paused = false; }
    @Override void pause() { paused = true; ui.removeCallbacksAndMessages(null); }
    @Override void destroy() { destroyed = true; ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override boolean handleKey(KeyEvent e) { return false; }
}
