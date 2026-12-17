package de.firefree.player;

import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

/** Pure logic of the phone's Quick Connect screen and the admin section (PhoneAdmin): code check, admin flag, labels, dates. Self-test in main. */
final class AdminLogic {
    private AdminLogic() {}

    private static final Pattern CODE = Pattern.compile("\\d{6}");
    // shortcut: a regex instead of org.json (the self-test runs on the plain JVM); /Users/Me has this key only once, in Policy
    private static final Pattern ADMIN = Pattern.compile("\"IsAdministrator\"\\s*:\\s*true");

    /** The 6 digits of the Quick Connect code, or null if the input is not exactly 6 digits (blanks around it are ignored). */
    static String cleanCode(String raw) {
        String s = raw == null ? "" : raw.trim();
        return CODE.matcher(s).matches() ? s : null;
    }

    /** GET /Users/Me answer: Policy.IsAdministrator. */
    static boolean isAdmin(String usersMeJson) { return usersMeJson != null && ADMIN.matcher(usersMeJson).find(); }

    /** Text for a failed POST /QuickConnect/Authorize; `msg` is the exception text of Jf.http ("HTTP 404"). */
    static String quickError(String msg) {
        String m = msg == null ? "" : msg;
        if (m.contains("HTTP 400") || m.contains("HTTP 404")) return "Code ungültig oder abgelaufen";
        if (m.contains("HTTP 401") || m.contains("HTTP 403")) return "Dafür fehlt die Berechtigung";
        return "Server nicht erreichbar";
    }

    static String fmtTime(long ms) {
        long s = Math.max(0, ms) / 1000, h = s / 3600, m = s / 60 % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s % 60) : String.format(Locale.ROOT, "%d:%02d", m, s % 60);
    }

    /** "12:34 / 45:00" from Jellyfin ticks; just the position if the length is unknown. */
    static String progress(long posTicks, long runTicks) {
        if (runTicks <= 0) return fmtTime(posTicks / 10_000L);
        return fmtTime(Math.min(posTicks, runTicks) / 10_000L) + " / " + fmtTime(runTicks / 10_000L);
    }

    /** What a session plays: "Serie – Folge", "Künstler – Titel", the plain name, or "Nichts" (name empty). */
    static String nowPlaying(String name, String series, String artist) {
        if (name == null || name.isEmpty()) return "Nichts";
        if (series != null && !series.isEmpty()) return series + " – " + name;
        if (artist != null && !artist.isEmpty()) return artist + " – " + name;
        return name;
    }

    /** Jellyfin date (UTC, up to 7 fraction digits, "Z") as "17.12. 14:05" in `tz`; "nie" if empty or unreadable. */
    static String fmtDate(String iso, TimeZone tz) {
        if (iso == null || iso.length() < 19) return "nie";
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
            in.setTimeZone(TimeZone.getTimeZone("UTC"));
            SimpleDateFormat out = new SimpleDateFormat("dd.MM. HH:mm", Locale.ROOT);
            out.setTimeZone(tz);
            return out.format(in.parse(iso.substring(0, 19)));
        } catch (Exception e) { return "nie"; }
    }

    static String severity(String s) {
        if (s == null) return "Info";
        switch (s) {
            case "Warning": return "Warnung";
            case "Error": return "Fehler";
            case "Critical": case "Fatal": return "Kritisch";
            case "Debug": case "Trace": return "Debug";
            default: return "Information".equals(s) ? "Info" : s;
        }
    }

    static boolean severe(String s) { return "Error".equals(s) || "Critical".equals(s) || "Fatal".equals(s); }

    /** Scheduled task line: "Läuft · 45 %", "Bereit · zuletzt erfolgreich (17.12. 03:00)". pct < 0 = unknown. */
    static String taskStatus(String state, double pct, String lastStatus, String lastEnd, TimeZone tz) {
        if ("Running".equals(state)) return pct >= 0 ? "Läuft · " + Math.round(pct) + " %" : "Läuft";
        if ("Cancelling".equals(state)) return "Wird abgebrochen";
        if (lastStatus == null || lastStatus.isEmpty()) return "Bereit · noch nie ausgeführt";
        String r;
        switch (lastStatus) {
            case "Completed": r = "erfolgreich"; break;
            case "Failed": r = "fehlgeschlagen"; break;
            default: r = "abgebrochen";
        }
        return "Bereit · zuletzt " + r + " (" + fmtDate(lastEnd, tz) + ")";
    }

    public static void main(String[] x) {
        assert "123456".equals(cleanCode(" 123456 ")) && cleanCode("12345") == null && cleanCode("1234567") == null
                && cleanCode("12a456") == null && cleanCode("") == null && cleanCode(null) == null && cleanCode("١٢٣٤٥٦") == null;
        assert isAdmin("{\"Name\":\"a\",\"Policy\":{\"IsAdministrator\": true,\"IsDisabled\":false}}");
        assert !isAdmin("{\"Policy\":{\"IsAdministrator\":false}}") && !isAdmin("{}") && !isAdmin(null);
        assert "Code ungültig oder abgelaufen".equals(quickError("HTTP 404")) && "Dafür fehlt die Berechtigung".equals(quickError("HTTP 403"))
                && "Server nicht erreichbar".equals(quickError("timeout")) && "Server nicht erreichbar".equals(quickError(null));
        assert "0:00".equals(fmtTime(-5)) && "1:05".equals(fmtTime(65_000)) && "1:01:01".equals(fmtTime(3_661_000));
        assert "1:00 / 2:00".equals(progress(600_000_000L, 1_200_000_000L)) && "1:00".equals(progress(600_000_000L, 0))
                && "2:00 / 2:00".equals(progress(9_000_000_000L, 1_200_000_000L));
        assert "Nichts".equals(nowPlaying("", null, null)) && "Serie – Folge".equals(nowPlaying("Folge", "Serie", null))
                && "Band – Lied".equals(nowPlaying("Lied", "", "Band")) && "Film".equals(nowPlaying("Film", null, null));
        assert "17.12. 13:05".equals(fmtDate("2026-12-17T13:05:42.1234567Z", TimeZone.getTimeZone("UTC")));
        assert "17.12. 14:05".equals(fmtDate("2026-12-17T13:05:42Z", TimeZone.getTimeZone("Europe/Berlin")));
        assert "nie".equals(fmtDate(null, TimeZone.getDefault())) && "nie".equals(fmtDate("kaputt", TimeZone.getDefault())) && "nie".equals(fmtDate("xxxx-xx-xxTxx:xx:xx", TimeZone.getDefault()));
        assert "Warnung".equals(severity("Warning")) && "Info".equals(severity("Information")) && "Fehler".equals(severity("Error")) && severe("Fatal") && !severe("Warning");
        TimeZone u = TimeZone.getTimeZone("UTC");
        assert "Läuft · 45 %".equals(taskStatus("Running", 44.6, "Completed", null, u)) && "Läuft".equals(taskStatus("Running", -1, null, null, u));
        assert "Bereit · noch nie ausgeführt".equals(taskStatus("Idle", -1, null, null, u));
        assert "Bereit · zuletzt erfolgreich (17.12. 13:05)".equals(taskStatus("Idle", -1, "Completed", "2026-12-17T13:05:00Z", u));
        assert taskStatus("Idle", -1, "Failed", "2026-12-17T13:05:00Z", u).contains("fehlgeschlagen");
        System.out.println("AdminLogic OK");
    }
}
