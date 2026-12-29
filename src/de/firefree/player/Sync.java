package de.firefree.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** "Einstellungen abgleichen": the same settings on every device of an account, kept in its display preferences on the server. Off until asked for; what wanders stands in SyncLogic. */
final class Sync {
    private Sync() {}

    private static final String ACCOUNT = "syncFor", AT = "syncAt_";
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService io = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-sync"); t.setDaemon(true); return t; });
    private static final Map<String, Object> seen = new HashMap<>(); // main thread
    private static Jf jf;
    private static boolean applying;
    private static long ran = -1;
    static Runnable hook; // the open settings page: something came from another device (main thread)

    private static String account(Jf j) { return j.server() + "|" + j.user(); }
    static boolean on(Jf j) { return j.connected() && j.prefs.getString(ACCOUNT, "").equals(account(j)); }

    private static final Runnable soon = () -> run(null);

    private static final SharedPreferences.OnSharedPreferenceChangeListener changes = (p, pref) -> { // main thread; held here, the system only keeps a weak reference
        if (applying || pref == null) return;
        Map<String, Object> all = null;
        for (String k : SyncLogic.keys()) if (SyncLogic.from(k, pref)) {
            if (all == null) all = all(p);
            Object v = SyncLogic.toPc(k, all);
            if (Objects.equals(v, seen.put(k, v))) continue;
            p.edit().putLong(AT + k, System.currentTimeMillis()).apply(); // noted also while the exchange is off: later it decides
            ui.removeCallbacks(soon);
            ui.postDelayed(soon, 1500);
        }
    };

    /** From the first Jf on: notes when a setting is chosen. */
    static void watch(Jf j) {
        ui.post(() -> {
            if (jf != null) return;
            jf = j;
            look();
            j.prefs.registerOnSharedPreferenceChangeListener(changes);
        });
    }

    private static void look() { Map<String, Object> all = all(jf.prefs); for (String k : SyncLogic.keys()) seen.put(k, SyncLogic.toPc(k, all)); }

    private static Map<String, Object> all(SharedPreferences p) {
        Map<String, Object> m = new HashMap<>(p.getAll());
        StringBuilder b = new StringBuilder();
        if (PhoneActivity.isTv(jf.ctx)) for (HomeView.RowDef r : HomeView.rowsOf(0)) b.append(b.length() == 0 ? "" : ",").append(r.key);
        else for (PhoneRows.RowDef r : PhoneRows.homeRows()) b.append(b.length() == 0 ? "" : ",").append(r.key);
        m.put(SyncLogic.DEFS, b.toString());
        return m;
    }

    /** The app comes to the front: at most every ten minutes. */
    static void start() {
        long now = SystemClock.elapsedRealtime();
        if (ran >= 0 && now - ran < 600_000) return;
        ran = now;
        ui.post(soon); // after watch()
    }

    private static void run(java.util.function.Consumer<Boolean> done) {
        if (jf == null || !on(jf)) return;
        io.execute(() -> {
            boolean ok = true;
            try { once(); } catch (Exception e) { ok = false; ran = -1; } // no answer: the next start tries again
            final boolean good = ok;
            if (done != null) ui.post(() -> done.accept(good));
        });
    }

    private static void once() throws Exception {
        final String who = account(jf), path = "/DisplayPreferences/firefree-einstellungen?userId=" + jf.user() + "&client=firefree";
        JSONObject d = new JSONObject(jf.http("GET", path, null)), there = d.optJSONObject("CustomPrefs");
        final JSONObject cp = there == null ? new JSONObject() : there;
        final Map<String, SyncLogic.Far> far = new HashMap<>();
        for (String k : SyncLogic.keys()) if (!cp.isNull(k)) far.put(k, far(cp.optString(k)));
        FutureTask<SyncLogic.Result> t = new FutureTask<>(() -> on(jf) && who.equals(account(jf)) ? apply(far) : null); // where the choices are made
        ui.post(t);
        SyncLogic.Result r = t.get(20, TimeUnit.SECONDS);
        if (r == null || r.send.isEmpty()) return;
        for (Map.Entry<String, Object> e : r.send.entrySet()) {
            Object v = e.getValue();
            cp.put(e.getKey(), r.when.get(e.getKey()) + "|" + (v instanceof List ? new JSONArray((List<?>) v).toString() : v instanceof String ? JSONObject.quote((String) v) : v.toString()));
        }
        if (who.equals(account(jf))) jf.http("POST", path, d.put("CustomPrefs", cp).toString());
    }

    private static SyncLogic.Far far(String s) {
        try {
            int i = s.indexOf('|');
            Object v = new JSONArray("[" + s.substring(i + 1) + "]").get(0);
            if (v instanceof Number) v = ((Number) v).doubleValue() == ((Number) v).intValue() ? (Object) ((Number) v).intValue() : v;
            if (v instanceof JSONArray) { List<Object> l = new ArrayList<>(); for (int n = 0; n < ((JSONArray) v).length(); n++) l.add(((JSONArray) v).optString(n)); v = l; }
            return new SyncLogic.Far(Long.parseLong(s.substring(0, i)), v);
        } catch (Exception e) { return new SyncLogic.Far(0, null); } // not ours: left alone until something is chosen here
    }

    private static SyncLogic.Result apply(Map<String, SyncLogic.Far> far) {
        Map<String, Long> at = new HashMap<>();
        for (String k : SyncLogic.keys()) at.put(k, jf.prefs.getLong(AT + k, 0));
        SyncLogic.Result r = SyncLogic.merge(all(jf.prefs), at, far, System.currentTimeMillis());
        SharedPreferences.Editor e = jf.prefs.edit();
        for (Map.Entry<String, Object> x : r.take.entrySet()) {
            Object v = x.getValue();
            if (v instanceof Boolean) e.putBoolean(x.getKey(), (Boolean) v);
            else if (v instanceof Integer) e.putInt(x.getKey(), (Integer) v);
            else e.putString(x.getKey(), (String) v);
        }
        for (Map.Entry<String, Long> x : r.when.entrySet()) e.putLong(AT + x.getKey(), x.getValue());
        applying = true; // apply() calls the listener at once on this thread
        try { e.apply(); } finally { applying = false; }
        look();
        if (!r.take.isEmpty() && hook != null) hook.run();
        return r;
    }

    /** The row in the settings: off at once, on after a question and the first exchange. */
    static void toggle(Activity a, Jf j, Runnable paint) {
        if (on(j)) { j.prefs.edit().remove(ACCOUNT).apply(); paint.run(); return; }
        new AlertDialog.Builder(a, R.style.PlayerDialog).setTitle("Einstellungen abgleichen?")
                .setMessage("Deine Einstellungen werden in deinem Konto auf dem Server gespeichert. Bei Unterschieden zwischen deinen Geräten gilt, was du zuletzt eingestellt hast. "
                        + "Schlüssel, Altersfreigabe, Qualität, Wecker, Wetter-Ort und Kalender bleiben auf diesem Gerät.")
                .setNegativeButton("Abbrechen", null).setPositiveButton("Einschalten", (x, w) -> {
                    j.prefs.edit().putString(ACCOUNT, account(j)).apply();
                    run(ok -> {
                        if (!ok) j.prefs.edit().remove(ACCOUNT).apply();
                        Toast.makeText(a, ok ? "Der Abgleich ist an." : "Keine Verbindung zum Server.", Toast.LENGTH_SHORT).show();
                        paint.run();
                    });
                }).show();
    }
}
