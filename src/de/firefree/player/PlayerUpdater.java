package de.firefree.player;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;

/**
 * Update from the app itself (GitHub release of fire-free-app, the asset of this build variant): look, download, verify against
 * SHA256SUMS, hand over to the system installer (which asks the user; never silent). Logic without Android is in UpdateLogic.
 * Settings (phone and TV) show `status` / `desc` and the cached release (`pending()`); `hook` is called on every change.
 */
final class PlayerUpdater {
    static final String TAG = "FireFree";
    private static final String FILE = "update", LAST = "last", VERSION = "ver", BODY = "body", BAD = "bad";

    static volatile Runnable hook;   // set by the settings screen that is open (called on any thread)
    static volatile String status = "", desc = "";
    static volatile boolean busy;
    private static volatile boolean running;

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences(FILE, 0); }

    private static void set(String s, String d, boolean b) {
        status = s;
        desc = d == null ? "" : d;
        busy = b;
        Runnable h = hook;
        if (h != null) h.run();
    }

    /** Answer of the PackageInstaller session (UpdateResult), shown in the row. */
    static void failed(int st, String msg) { set(st == PackageInstaller.STATUS_FAILURE_ABORTED ? "Abgebrochen" : "Nicht installiert", failText(st, msg), false); }

    static String own(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "0"; }
    }

    /** Version of a newer release found earlier (re-checked against the installed version), else null. */
    static String pending(Context c) {
        SharedPreferences p = prefs(c);
        String v = p.getString(VERSION, null);
        return v != null && UpdateLogic.newer(v, own(c)) && !(","+p.getString(BAD, "")+",").contains("," + v + ",") ? v : null;
    }

    /** First lines of the release text of the pending update, plain text. */
    static String changelog(Context c) { return prefs(c).getString(BODY, ""); }

    /** One line for the settings row. */
    static String summary(Context c) {
        if (!status.isEmpty()) return status;
        String v = pending(c);
        return v != null ? "Update verfügbar · " + v : "Version " + own(c);
    }

    // ---------------------------------------------------------------- start / check

    /** At app start: clean leftovers, then look at most once a day, only with a network, in the background. */
    static void start(Context c) {
        Context app = c.getApplicationContext();
        cleanup(app);
        SharedPreferences p = prefs(app);
        if (!UpdateLogic.due(p.getLong(LAST, 0), System.currentTimeMillis()) || !online(app)) return;
        check(app, false);
    }

    private static boolean online(Context c) {
        try {
            NetworkInfo n = ((ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
            return n != null && n.isConnected();
        } catch (Exception e) {
            return false;
        }
    }

    /** Asks GitHub for the latest release. manual = the user pressed "Nach Updates suchen" (shows progress and every result). */
    static void check(Context c, boolean manual) {
        if (running) return;
        Context app = c.getApplicationContext();
        running = true;
        new Thread(() -> {
            try {
                if (manual) set("Suche …", null, true);
                String json = UpdateLogic.latestJson();
                SharedPreferences p = prefs(app);
                p.edit().putLong(LAST, System.currentTimeMillis()).apply(); // answered: not again today
                UpdateLogic.Release r = UpdateLogic.parse(json, Variant.NAME);
                String tag = UpdateLogic.tag(json);
                if (r == null) {
                    p.edit().remove(VERSION).remove(BODY).apply();
                    if (manual) set(tag != null && UpdateLogic.newer(tag, own(app)) ? "Keine Datei" : "Aktuell",
                            tag != null && UpdateLogic.newer(tag, own(app)) ? "Für diese Ausführung (" + Variant.NAME + ") gibt es in Version " + tag + " keine App-Datei." : "Es gibt kein neueres Update.", false);
                    else set("", null, false);
                    return;
                }
                p.edit().putString(VERSION, r.version).putString(BODY, UpdateLogic.changelog(r.body, 10)).apply();
                if (UpdateLogic.newer(r.version, own(app))) set("Update verfügbar · " + r.version, null, false);
                else set(manual ? "Aktuell" : "", manual ? "Es gibt kein neueres Update." : null, false);
            } catch (Exception e) {
                Log.i(TAG, "update check: " + e);
                set(manual ? "Nicht möglich" : "", manual ? e.getMessage() : null, false);
            } finally {
                running = false;
            }
        }, "ff-update").start();
    }

    // ---------------------------------------------------------------- install

    /** Download, verify, install. Every refusal ends with a German sentence in `status`/`desc`; nothing is installed unchecked. */
    static void install(Context c) {
        if (running) return;
        Context app = c.getApplicationContext();
        running = true;
        new Thread(() -> {
            File f = new File(app.getCacheDir(), "update/fire-free-update.apk");
            try {
                set("Suche …", null, true);
                UpdateLogic.Release r = UpdateLogic.parse(UpdateLogic.latestJson(), Variant.NAME);
                if (r == null || !UpdateLogic.newer(r.version, own(app))) { set("Aktuell", "Es gibt kein neueres Update für diese Ausführung.", false); return; }
                if (!installAllowed(app)) {
                    openUnknownSources(app);
                    set("Erlaubnis nötig", hint(), false);
                    return;
                }
                String sha = null;
                if (r.sums != null) {
                    try { sha = UpdateLogic.sumFor(UpdateLogic.getText(r.sums, 65536), r.file); } catch (Exception e) { Log.i(TAG, "update: sums: " + e); }
                }
                if (sha == null) sha = r.sha; // GitHub's own digest of the asset
                if (sha == null) { set("Nicht installiert", "Zu dieser Version gibt es keine Prüfsumme (SHA256SUMS). Aus Sicherheitsgründen wird nichts installiert.", false); return; }
                f.getParentFile().mkdirs();
                f.delete();
                long[] last = {0};
                String got = UpdateLogic.download(r.url, f, r.size, (d, t) -> {
                    long now = SystemClock.elapsedRealtime();
                    if (now - last[0] < 500) return;
                    last[0] = now;
                    set(t > 0 ? "Lädt " + (int) (d * 100 / t) + " %" : "Lädt " + (d >> 20) + " MB", null, true);
                });
                set("Prüft …", null, true);
                if (!sha.equalsIgnoreCase(got)) { set("Prüfsumme falsch", "Die heruntergeladene Datei ist nicht die veröffentlichte. Sie wurde verworfen.", false); return; }
                String bad = verify(app, f);
                if (bad != null) {
                    if (bad.startsWith("!")) { // certificate: never offer this version again
                        SharedPreferences p = prefs(app);
                        String old = p.getString(BAD, "");
                        p.edit().putString(BAD, old.isEmpty() ? r.version : old + "," + r.version).apply();
                        bad = bad.substring(1);
                    }
                    set("Nicht installiert", bad, false);
                    return;
                }
                commit(app, f);
                set("Bitte bestätigen", "Das System fragt jetzt nach.", false);
            } catch (Exception e) {
                Log.w(TAG, "update failed: " + e);
                set("Fehlgeschlagen", e.getMessage() == null ? e.toString() : e.getMessage(), false);
            } finally {
                f.delete(); // the session holds its own copy
                running = false;
            }
        }, "ff-update").start();
    }

    static String hint() {
        return "Fire Free Player darf noch keine Apps installieren. In den Systemeinstellungen „Apps aus unbekannten Quellen“ für diese App erlauben, dann hier erneut versuchen.";
    }

    /** null = fine, else the reason; a leading "!" marks a certificate mismatch. Fails closed when the signature cannot be read. */
    static String verify(Context c, File f) {
        PackageManager pm = c.getPackageManager();
        PackageInfo a = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
        if (a == null) return "Die Datei ist keine gültige App.";
        if (!c.getPackageName().equals(a.packageName)) return "Das ist nicht Fire Free Player.";
        try {
            PackageInfo me = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
            if (a.versionCode < me.versionCode) return "Die Version ist älter als die installierte.";
            if (a.signatures == null || a.signatures.length == 0 || me.signatures == null || me.signatures.length == 0)
                return "Die Signatur lässt sich auf diesem Gerät nicht prüfen. Aus Sicherheitsgründen wird nichts installiert.";
            if (!new HashSet<>(Arrays.asList(a.signatures)).equals(new HashSet<>(Arrays.asList(me.signatures))))
                return "!Dieses Update ist mit einem anderen Schlüssel signiert als die installierte App und lässt sich nicht darüberspielen. Nach Deinstallieren (Einstellungen gehen verloren) oder per PC (adb) installieren.";
        } catch (Exception e) {
            return "Die installierte Version lässt sich nicht lesen.";
        }
        return null;
    }

    static boolean installAllowed(Context c) {
        if (Build.VERSION.SDK_INT >= 26) return c.getPackageManager().canRequestPackageInstalls();
        return Settings.Secure.getInt(c.getContentResolver(), Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1;
    }

    /** The system screen that lets this app install apps; falls back to the settings start page. */
    static void openUnknownSources(Context c) {
        Intent[] tries = {
                Build.VERSION.SDK_INT >= 26 ? new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName())) : new Intent(Settings.ACTION_SECURITY_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS)};
        for (Intent i : tries) {
            try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (Exception e) { Log.i(TAG, "update: settings: " + e); }
        }
    }

    /** Streams the checked file into a PackageInstaller session; the result (confirm dialog, failure) comes to UpdateResult. */
    static void commit(Context c, File f) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo s : pi.getMySessions()) pi.abandonSession(s.getSessionId()); // an old, unanswered one
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        sp.setSize(f.length());
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("fire-free-player", 0, f.length())) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent i = new Intent(c, UpdateResult.class);
            s.commit(android.app.PendingIntent.getBroadcast(c, id, i, android.app.PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
        } catch (Exception e) {
            try { pi.abandonSession(id); } catch (Exception ignored) {}
            throw e;
        }
    }

    /** At app start (new process): leftover download and unanswered sessions. */
    static void cleanup(Context c) {
        if (running) return;
        try {
            File[] fs = new File(c.getCacheDir(), "update").listFiles();
            if (fs != null) for (File x : fs) x.delete();
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            for (PackageInstaller.SessionInfo s : pi.getMySessions()) pi.abandonSession(s.getSessionId());
        } catch (Exception e) {
            Log.i(TAG, "update cleanup: " + e);
        }
    }

    static String failText(int status, String msg) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED: return "Abgebrochen.";
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return hint();
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "Das Update passt nicht zur installierten Version.";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "Das Update ist mit dieser Installation nicht verträglich (anderer Schlüssel oder niedrigere Version).";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "Nicht genug Speicherplatz.";
            default: return "Installation fehlgeschlagen" + (msg == null ? "" : " (" + msg + ")") + ".";
        }
    }
}
