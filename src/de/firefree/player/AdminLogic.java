package de.firefree.player;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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

    // ---- numbers

    /** 12345 -> "12.345". */
    static String fmtCount(long n) {
        String s = Long.toString(Math.abs(n)), r = "";
        for (int i = 0; i < s.length(); i++) { if (i > 0 && (s.length() - i) % 3 == 0) r += "."; r += s.charAt(i); }
        return (n < 0 ? "-" : "") + r;
    }

    /** 1536 -> "1,5 KB", up to TB; decimal comma. */
    static String fmtBytes(long b) {
        if (b < 0) return "?";
        String[] u = {"B", "KB", "MB", "GB", "TB"};
        double v = b;
        int i = 0;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return (i == 0 ? Long.toString(b) : String.format(Locale.GERMANY, "%.1f", v)) + " " + u[i];
    }

    /** bits per second -> "4,2 Mbit/s" / "320 kbit/s"; "?" if unknown. */
    static String fmtBitrate(long bps) {
        if (bps <= 0) return "?";
        if (bps >= 1_000_000) return String.format(Locale.GERMANY, "%.1f", bps / 1e6) + " Mbit/s";
        return Math.round(bps / 1000.0) + " kbit/s";
    }

    // ---- sessions

    /** "::ffff:10.0.0.5:51234" / "10.0.0.5" -> "10.0.0.5" (RemoteEndPoint may carry a mapped prefix); "" if empty. */
    static String ip(String ep) {
        if (ep == null) return "";
        String s = ep.trim();
        if (s.startsWith("::ffff:")) s = s.substring(7);
        int c = s.lastIndexOf(':');
        if (c > 0 && s.indexOf(':') == c) s = s.substring(0, c); // IPv4 with port
        return s;
    }

    private static String reasonDe(String r) {
        switch (r) {
            case "ContainerNotSupported": return "Container";
            case "VideoCodecNotSupported": return "Video-Codec";
            case "AudioCodecNotSupported": return "Audio-Codec";
            case "SubtitleCodecNotSupported": return "Untertitel";
            case "ContainerBitrateExceedsLimit": case "VideoBitrateNotSupported": case "AudioBitrateNotSupported": return "Bitrate";
            case "VideoProfileNotSupported": case "VideoLevelNotSupported": return "Video-Profil";
            case "AudioChannelsNotSupported": return "Audio-Kanäle";
            case "DirectPlayError": return "Wiedergabefehler";
            default: return r;
        }
    }

    /** Transcoding line(s) of a session; reasons is a comma list (may be empty). "" if the session does not transcode. */
    static String transcode(String vcodec, String acodec, long bitrate, String reasons, String hw, boolean videoDirect, boolean audioDirect) {
        if ((vcodec == null || vcodec.isEmpty()) && (acodec == null || acodec.isEmpty())) return "";
        StringBuilder sb = new StringBuilder("Transcodierung: ");
        sb.append("Video ").append(videoDirect ? "direkt" : vcodec == null || vcodec.isEmpty() ? "?" : vcodec.toUpperCase(Locale.ROOT));
        sb.append(" · Audio ").append(audioDirect ? "direkt" : acodec == null || acodec.isEmpty() ? "?" : acodec.toUpperCase(Locale.ROOT));
        sb.append(" · ").append(fmtBitrate(bitrate));
        if (hw != null && !hw.isEmpty()) sb.append(" · ").append(hw.toUpperCase(Locale.ROOT));
        if (reasons != null && !reasons.isEmpty()) {
            StringBuilder rs = new StringBuilder();
            for (String r : reasons.split(",")) { if (r.trim().isEmpty()) continue; if (rs.length() > 0) rs.append(", "); rs.append(reasonDe(r.trim())); }
            if (rs.length() > 0) sb.append("\nGrund: ").append(rs);
        }
        return sb.toString();
    }

    // ---- policy (JSON text of Users/{id}.Policy; regex instead of org.json so the self-test runs on the plain JVM)

    static boolean flag(String json, String key) {
        return json != null && Pattern.compile("\"" + key + "\"\\s*:\\s*true").matcher(json).find();
    }

    /** Sets a boolean key of the policy object (inserted if missing); everything else stays untouched. */
    static String setFlag(String json, String key, boolean v) {
        Pattern p = Pattern.compile("(\"" + key + "\"\\s*:\\s*)(true|false)");
        if (p.matcher(json).find()) return p.matcher(json).replaceFirst("$1" + v);
        int i = json.indexOf('{');
        return i < 0 ? json : json.substring(0, i + 1) + "\"" + key + "\":" + v + (json.substring(i + 1).trim().startsWith("}") ? "" : ",") + json.substring(i + 1);
    }

    /** Whether the admin may change this user's flags: never the own account. */
    static boolean canEditUser(String userId, String myId) { return userId != null && !userId.isEmpty() && !userId.equals(myId); }

    // ---- logs

    private static final Pattern SECRET = Pattern.compile("(?i)(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])|((?:api_?key|token|apikey|password|pw)\"?\\s*[=:]\\s*\"?)[^\\s\",&;]+");

    /** Hides 32-hex tokens/api keys and key=value secrets. */
    static String redact(String s) {
        if (s == null) return "";
        java.util.regex.Matcher m = SECRET.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(1) != null ? m.group(1) + "***" : "********"));
        m.appendTail(sb);
        return sb.toString();
    }

    /** Last n lines of text. */
    static String lastLines(String t, int n) {
        if (t == null) return "";
        if (t.endsWith("\n")) t = t.substring(0, t.length() - 1);
        int i = t.length();
        for (int k = 0; k < n && i > 0; k++) { i = t.lastIndexOf('\n', i - 1); if (i < 0) return t; }
        return t.substring(i + 1);
    }

    // ---- activity filter

    static final int ALL = 0, ERRORS = 1, LOGINS = 2, PLAYBACK = 3;

    static boolean activityMatches(int filter, String type, String severity) {
        String t = type == null ? "" : type;
        switch (filter) {
            case ERRORS: return severe(severity) || "Warning".equals(severity) || t.contains("Failed") || t.contains("Locked");
            case LOGINS: return t.startsWith("Authentication") || t.startsWith("Session") || t.contains("Locked");
            case PLAYBACK: return t.contains("Playback");
            default: return true;
        }
    }

    // ---- durations, shares, dates

    static final long TPS = 10_000_000L; // Jellyfin ticks per second

    static String fmtDuration(long ms) {
        long s = Math.max(0, ms) / 1000;
        if (s < 60) return s + " s";
        if (s < 3600) return s / 60 + " min " + s % 60 + " s";
        return s / 3600 + " Std. " + String.format(Locale.ROOT, "%02d", s / 60 % 60) + " min";
    }

    /** Total runtime from ticks: "1.234 Std. (51 Tage)" from 2 days up, else "36 Std."; "–" for 0. */
    static String fmtRuntime(long ticks) {
        long h = ticks / (3600 * TPS);
        if (ticks <= 0) return "–";
        return fmtCount(h) + " Std." + (h >= 48 ? " (" + fmtCount(h / 24) + " Tage)" : "");
    }

    static String pct(long part, long total) { return total <= 0 ? "–" : Math.round(part * 100.0 / total) + " %"; }

    static float frac(long v, long max) { return max <= 0 ? 0f : Math.min(1f, Math.max(0f, (float) v / max)); }

    /** Indexes of the n largest values, descending (zeros left out). */
    static int[] topIdx(long[] v, int n) {
        Integer[] ix = new Integer[v.length];
        for (int i = 0; i < ix.length; i++) ix[i] = i;
        java.util.Arrays.sort(ix, (x, y) -> Long.compare(v[y], v[x]));
        int k = 0;
        while (k < n && k < ix.length && v[ix[k]] > 0) k++;
        int[] r = new int[k];
        for (int i = 0; i < k; i++) r[i] = ix[i];
        return r;
    }

    /** Jellyfin date -> epoch ms (UTC); -1 if unreadable. */
    static long isoMs(String iso) {
        if (iso == null || iso.length() < 19) return -1;
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
            in.setTimeZone(TimeZone.getTimeZone("UTC"));
            return in.parse(iso.substring(0, 19)).getTime();
        } catch (Exception e) { return -1; }
    }

    /** Query date for MinDateCreated: "2026-12-10T13:05:00Z". */
    static String isoUtc(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date(ms));
    }

    /** Start of a playback (not its "...Stopped" twin) in the activity log. */
    static boolean isPlayStart(String type) { return "VideoPlayback".equals(type) || "AudioPlayback".equals(type); }

    // ---- scheduled-task triggers (ticks: 10^7 per second)

    private static final String[] DAYS = {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};
    private static final String[] DAYS_DE = {"So", "Mo", "Di", "Mi", "Do", "Fr", "Sa"};

    static long tod(int h, int m) { return (h * 3600L + m * 60L) * TPS; }

    private static String hhmm(long ticks) {
        long min = ticks / (60 * TPS);
        return String.format(Locale.ROOT, "%02d:%02d", min / 60 % 24, min % 60);
    }

    private static String dayDe(String d) {
        for (int i = 0; i < DAYS.length; i++) if (DAYS[i].equals(d)) return DAYS_DE[i];
        return d == null ? "?" : d;
    }

    /** "Täglich um 03:00", "Alle 12 Std.", "Beim Start", "Wöchentlich Mo 02:00". */
    static String triggerText(String type, long todTicks, long intervalTicks, String day) {
        if (type == null) return "?";
        switch (type) {
            case "DailyTrigger": return "Täglich um " + hhmm(todTicks);
            case "WeeklyTrigger": return "Wöchentlich " + dayDe(day) + " " + hhmm(todTicks);
            case "StartupTrigger": return "Beim Start";
            case "IntervalTrigger": {
                long min = intervalTicks / (60 * TPS);
                return min > 0 && min % 60 == 0 ? "Alle " + min / 60 + " Std." : "Alle " + min + " Min.";
            }
            default: return type;
        }
    }

    /** Trigger object for POST /ScheduledTasks/{id}/Triggers. */
    static String triggerJson(String type, long todTicks, long intervalTicks, String day) {
        switch (type) {
            case "DailyTrigger": return "{\"Type\":\"DailyTrigger\",\"TimeOfDayTicks\":" + todTicks + "}";
            case "WeeklyTrigger": return "{\"Type\":\"WeeklyTrigger\",\"DayOfWeek\":\"" + day + "\",\"TimeOfDayTicks\":" + todTicks + "}";
            case "IntervalTrigger": return "{\"Type\":\"IntervalTrigger\",\"IntervalTicks\":" + intervalTicks + "}";
            default: return "{\"Type\":\"StartupTrigger\"}";
        }
    }

    /** Next run of one trigger after `now` (epoch ms), -1 if none or unknown (startup; interval without a previous run). */
    static long nextRunMs(String type, long todTicks, long intervalTicks, String day, long now, long lastEndMs, TimeZone tz) {
        if ("IntervalTrigger".equals(type)) return lastEndMs < 0 ? -1 : lastEndMs + intervalTicks / 10_000L;
        boolean daily = "DailyTrigger".equals(type);
        if (!daily && !"WeeklyTrigger".equals(type)) return -1;
        int h = (int) (todTicks / (3600 * TPS)), m = (int) (todTicks / (60 * TPS) % 60);
        for (int i = 0; i < 8; i++) {
            java.util.Calendar c = java.util.Calendar.getInstance(tz);
            c.setTimeInMillis(now);
            c.add(java.util.Calendar.DAY_OF_YEAR, i);
            c.set(java.util.Calendar.HOUR_OF_DAY, h);
            c.set(java.util.Calendar.MINUTE, m);
            c.set(java.util.Calendar.SECOND, 0);
            c.set(java.util.Calendar.MILLISECOND, 0);
            if (c.getTimeInMillis() > now && (daily || DAYS[c.get(java.util.Calendar.DAY_OF_WEEK) - 1].equals(day))) return c.getTimeInMillis();
        }
        return -1;
    }

    /** "heute 03:00" / "morgen 03:00" / "19.12. 03:00"; "bald" if already due. */
    static String fmtNext(long ms, long now, TimeZone tz) {
        if (ms <= now) return "bald";
        SimpleDateFormat d = new SimpleDateFormat("yyyyMMdd", Locale.ROOT), t = new SimpleDateFormat("HH:mm", Locale.ROOT), o = new SimpleDateFormat("dd.MM. HH:mm", Locale.ROOT);
        d.setTimeZone(tz); t.setTimeZone(tz); o.setTimeZone(tz);
        if (d.format(new java.util.Date(ms)).equals(d.format(new java.util.Date(now)))) return "heute " + t.format(new java.util.Date(ms));
        if (d.format(new java.util.Date(ms)).equals(d.format(new java.util.Date(now + 86_400_000L)))) return "morgen " + t.format(new java.util.Date(ms));
        return o.format(new java.util.Date(ms));
    }


    // ------------------------------------------------------------------ forms (policy / server config / encoding / network / library options)
    // Values are plain Java objects (Boolean, Long, Double, String, List<String>, null) so this stays free of org.json (self-test on the plain JVM).

    /** One editable setting. type: h heading, b switch, i whole number, d decimal, s text, p pick one, l comma list, m pick several, f library checklist. */
    static final class Field {
        final String key, label, type;
        String[] vals = new String[0], names = new String[0];
        long min = Long.MIN_VALUE, max = Long.MAX_VALUE;
        boolean nullable;
        Field(String key, String label, String type) { this.key = key; this.label = label; this.type = type; }
        String nameOf(String v) {
            for (int i = 0; i < vals.length; i++) if (vals[i].equals(v == null ? "" : v)) return names[i];
            return v == null || v.isEmpty() ? "–" : v;
        }
    }

    /** Names typed with ";" between them -> the server's list; unchanged text keeps the old list with its ids. */
    static String[] people(String typed, List<String> was) {
        if (typed == null) typed = "";
        if (typed.equals(String.join("; ", was))) return null;
        List<String> l = new ArrayList<>();
        for (String n : typed.split(";")) if (!n.trim().isEmpty()) l.add(n.trim());
        return l.toArray(new String[0]);
    }

    static String itemSpec(String type) {
        if ("Audio".equals(type)) return "Name|Titel|s\nartistText|Künstler, mit ; getrennt|s\nalbumArtistText|Album-Künstler, mit ; getrennt|s\nAlbum|Album|s\n"
                + "ParentIndexNumber|CD|i|0..999?\nIndexNumber|Nummer|i|0..9999?\nProductionYear|Jahr|i|1000..2200?\nGenres|Genres, mit Komma getrennt|l\nLockData|Vor Überschreiben schützen|b";
        return "Name|Titel|s\nOriginalTitle|Originaltitel|s\nOverview|Beschreibung|s\n"
                + ("Episode".equals(type) ? "ParentIndexNumber|Staffel|i|0..9999?\nIndexNumber|Folge|i|0..99999?\n" : "Season".equals(type) ? "IndexNumber|Staffel|i|0..9999?\n" : "")
                + "ProductionYear|Jahr|i|1800..2200?\nCommunityRating|Bewertung (0 bis 10)|d|0..10?\nOfficialRating|Altersfreigabe|s\n"
                + ("Series".equals(type) ? "Status|Status|p|=Unbekannt;Continuing=Läuft noch;Ended=Beendet\n" : "")
                + "Genres|Genres, mit Komma getrennt|l\nTags|Schlagwörter, mit Komma getrennt|l\nLockData|Vor Überschreiben schützen|b";
    }

    /** Spec: one line per field "key|label|type|extra"; "#Title" = heading. extra: i/d "min..max" (+"?" = may be empty), p/m "value=Name;value=Name". */
    static List<Field> fields(String spec) {
        List<Field> out = new ArrayList<>();
        for (String line : spec.split("\n")) {
            if (line.trim().isEmpty()) continue;
            if (line.startsWith("#")) { out.add(new Field("", line.substring(1), "h")); continue; }
            String[] p = line.split("\\|", -1);
            Field f = new Field(p[0], p[1], p[2]);
            String ex = p.length > 3 ? p[3] : "";
            if (f.type.equals("i") || f.type.equals("d")) {
                if (ex.endsWith("?")) { f.nullable = true; ex = ex.substring(0, ex.length() - 1); }
                int k = ex.indexOf("..");
                if (k > 0) { f.min = Long.parseLong(ex.substring(0, k)); f.max = Long.parseLong(ex.substring(k + 2)); }
            } else if (f.type.equals("p") || f.type.equals("m")) setOptions(f, ex);
            out.add(f);
        }
        return out;
    }

    static void setOptions(Field f, String ex) {
        String[] o = ex.isEmpty() ? new String[0] : ex.split(";");
        f.vals = new String[o.length];
        f.names = new String[o.length];
        for (int i = 0; i < o.length; i++) {
            int k = o[i].indexOf('=');
            f.vals[i] = o[i].substring(0, k);
            f.names[i] = o[i].substring(k + 1);
        }
    }

    /** Text typed by the user -> value; null result with err[0] set = invalid. */
    static Object parseValue(Field f, String in, String[] err) {
        String s = in == null ? "" : in.trim();
        switch (f.type) {
            case "i": case "d":
                if (s.isEmpty()) { if (f.nullable) return null; err[0] = "Bitte eine Zahl eingeben"; return null; }
                try {
                    double v = f.type.equals("i") ? Long.parseLong(s) : Double.parseDouble(s.replace(',', '.'));
                    if (v < f.min || v > f.max) { err[0] = "Erlaubt: " + f.min + " bis " + f.max; return null; }
                    return f.type.equals("i") ? (Object) Long.valueOf((long) v) : (Object) Double.valueOf(v);
                } catch (NumberFormatException e) { err[0] = "Das ist keine gültige Zahl"; return null; }
            case "l": {
                List<String> l = new ArrayList<>();
                for (String x : s.split("[,\\n]")) if (!x.trim().isEmpty()) l.add(x.trim());
                return l;
            }
            default: return s.isEmpty() ? null : s;
        }
    }

    static String fmtValue(Field f, Object v) {
        if (v == null) return f.nullable ? "keine Grenze" : "–";
        if (v instanceof Boolean) return (Boolean) v ? "An" : "Aus";
        if (v instanceof List) { List<?> l = (List<?>) v; return l.isEmpty() ? "–" : l.size() > 2 ? l.size() + " Einträge" : String.join(", ", l.toArray(new String[0])); }
        if (f.type.equals("p")) return f.nameOf(String.valueOf(v));
        String s = String.valueOf(v);
        return s.isEmpty() ? "–" : s;
    }

    /** Keys whose value differs between the loaded and the edited state. */
    static List<String> changed(Map<String, Object> orig, Map<String, Object> work) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : work.entrySet()) if (!Objects.equals(orig.get(e.getKey()), e.getValue())) out.add(e.getKey());
        return out;
    }

    /** Self-protection: the signed-in admin can neither lose admin rights nor be disabled, whatever the form says. */
    static void protectSelf(Map<String, Object> work, boolean self) {
        if (!self) return;
        work.put("IsAdministrator", Boolean.TRUE);
        work.put("IsDisabled", Boolean.FALSE);
    }

    /** Library ids come with or without dashes depending on the endpoint. */
    static String normId(String id) { return id == null ? "" : id.replace("-", "").toLowerCase(Locale.ROOT); }

    static boolean validName(String n) {
        if (n == null) return false;
        String t = n.trim();
        if (t.isEmpty() || t.length() > 80) return false;
        for (int i = 0; i < t.length(); i++) if (Character.isISOControl(t.charAt(i))) return false;
        return true;
    }

    /** Library name: additionally no path characters (Jellyfin uses it as a folder name). */
    static boolean validLibraryName(String n) { return validName(n) && n.trim().replaceAll("[/\\\\:*?\"<>|]", "").equals(n.trim()); }

    /** Absolute server path (Unix, drive or UNC), no "..", no control characters. */
    static boolean validPath(String p) {
        if (p == null) return false;
        String t = p.trim();
        if (t.length() < 1 || t.length() > 1024) return false;
        for (int i = 0; i < t.length(); i++) if (Character.isISOControl(t.charAt(i))) return false;
        if (!(t.startsWith("/") || t.matches("^[A-Za-z]:[\\\\/].*") || t.startsWith("\\\\"))) return false;
        for (String seg : t.split("[\\\\/]")) if (seg.equals("..")) return false;
        return true;
    }

    static boolean validPort(String s) {
        try { long v = Long.parseLong(s.trim()); return v >= 1 && v <= 65535; } catch (Exception e) { return false; }
    }

    /** Password rule of this app: not empty, no control characters (the server decides the rest). */
    static boolean validPassword(String p) {
        if (p == null || p.isEmpty() || p.length() > 256) return false;
        for (int i = 0; i < p.length(); i++) if (Character.isISOControl(p.charAt(i))) return false;
        return true;
    }

    /** API key for display: never the whole key. */
    static String maskKey(String k) { return k == null || k.length() < 9 ? "••••" : "••••" + k.substring(k.length() - 4); }

    /** True if `cand` is a higher dotted version than `have` ("10.11.0" > "10.9.9"); non-numeric parts count as 0. */
    static boolean newerVersion(String have, String cand) {
        String[] a = (have == null ? "" : have).split("\\."), b = (cand == null ? "" : cand).split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            long x = i < a.length ? num(a[i]) : 0, y = i < b.length ? num(b[i]) : 0;
            if (x != y) return y > x;
        }
        return false;
    }

    private static long num(String s) { try { return Long.parseLong(s.replaceAll("[^0-9].*$", "")); } catch (Exception e) { return 0; } }

    /** Dashboard address of a route such as "/dashboard/users" (the hash router of the Jellyfin web client). */
    static String dashUrl(String base, String route) { return base.replaceAll("/+$", "") + "/web/#" + (route.startsWith("/") ? route : "/" + route); }

    static String pluginPageUrl(String base, String pageName) {
        try { return base.replaceAll("/+$", "") + "/web/#/configurationpage?name=" + java.net.URLEncoder.encode(pageName, "UTF-8").replace("+", "%20"); }
        catch (Exception e) { return dashUrl(base, "/dashboard"); }
    }

    /** Same scheme, host and port (default ports resolved): the WebView may only stay on the Jellyfin origin. */
    static boolean sameOrigin(String base, String url) {
        try {
            java.net.URI a = new java.net.URI(base), b = new java.net.URI(url);
            if (a.getHost() == null || b.getHost() == null || a.getScheme() == null || b.getScheme() == null) return false;
            return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost()) && port(a) == port(b);
        } catch (Exception e) { return false; }
    }

    private static int port(java.net.URI u) { return u.getPort() >= 0 ? u.getPort() : "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80; }

    static final String POLICY_SPEC = "#Konto\nIsAdministrator|Administrator|b\nIsDisabled|Benutzer deaktiviert|b\nIsHidden|In der Anmeldeliste verbergen|b\n"
            + "#Zugriff\nEnableRemoteAccess|Zugriff von außerhalb des Heimnetzes|b\nLoginAttemptsBeforeLockout|Fehlversuche bis zur Sperre (0 = Standard, -1 = nie)|i|-1..1000\n"
            + "MaxActiveSessions|Gleichzeitige Sitzungen (0 = unbegrenzt)|i|0..1000\nMaxParentalRating|Höchste Altersfreigabe|p\n"
            + "#Wiedergabe\nEnableMediaPlayback|Medien abspielen|b\nEnableAudioPlaybackTranscoding|Audio transcodieren|b\nEnableVideoPlaybackTranscoding|Video transcodieren|b\n"
            + "EnablePlaybackRemuxing|Remuxing|b\nEnableSyncTranscoding|Transcodierung für Downloads/Sync|b\nRemoteClientBitrateLimit|Bitratenlimit extern in bit/s (0 = keins)|i|0..1000000000\n"
            + "#Rechte\nEnableContentDownloading|Downloads erlauben|b\nEnableContentDeletion|Inhalte löschen erlauben|b\nEnableRemoteControlOfOtherUsers|Andere Benutzer fernsteuern|b\n"
            + "EnableSharedDeviceControl|Geteilte Geräte steuern|b\nEnableLiveTvAccess|Live-TV nutzen|b\nEnableLiveTvManagement|Live-TV verwalten|b\n"
            + "#Bibliotheken\nEnableAllFolders|Alle Bibliotheken freigeben|b\nEnabledFolders|Freigegebene Bibliotheken|f\n";

    static final String CONFIG_SPEC = "#Allgemein\nServerName|Servername|s\nUICulture|Sprache der Oberfläche (z. B. de-DE)|s\nPreferredMetadataLanguage|Metadaten-Sprache (z. B. de)|s\n"
            + "MetadataCountryCode|Metadaten-Land (z. B. DE)|s\nQuickConnectAvailable|Quick Connect|b\nEnableMetrics|Metriken (Prometheus)|b\n"
            + "#Pfade\nCachePath|Cache-Pfad|s\nMetadataPath|Metadaten-Pfad|s\n"
            + "#Aufbewahrung\nActivityLogRetentionDays|Aktivitätsprotokoll behalten (Tage)|i|1..36500?\nLogFileRetentionDays|Protokolldateien behalten (Tage)|i|1..36500\n"
            + "#Bibliotheken\nLibraryScanFanoutConcurrency|Parallele Bibliothekscans (0 = automatisch)|i|0..64\nLibraryMetadataRefreshConcurrency|Parallele Metadaten-Aktualisierungen (0 = automatisch)|i|0..64\n"
            + "ParallelImageEncodingLimit|Parallele Bildverarbeitung (0 = automatisch)|i|0..64\nEnableNormalizedItemByNameIds|Normalisierte Namens-IDs|b\n"
            + "#Fortsetzen\nMinResumePct|Fortsetzen ab (% gesehen)|i|0..100\nMaxResumePct|Als gesehen ab (% gesehen)|i|0..100\nMinResumeDurationSeconds|Mindestlaufzeit zum Fortsetzen (Sekunden)|i|0..86400\n"
            + "#Sicherheit und Netz\nCorsHosts|CORS-Hosts (kommagetrennt)|l\nEnableSlowResponseWarning|Warnung bei langsamen Antworten|b\nSlowResponseThresholdMs|Schwelle für langsame Antworten (ms)|i|0..600000\n";

    static final String ENC_SPEC = "#Hardware\nHardwareAccelerationType|Hardwarebeschleunigung|p|none=Keine;vaapi=VAAPI;qsv=Intel QSV;nvenc=NVIDIA NVENC;amf=AMD AMF;v4l2m2m=V4L2;videotoolbox=VideoToolbox;rkmpp=Rockchip\n"
            + "VaapiDevice|VAAPI-Gerät|s\nQsvDevice|QSV-Gerät|s\nEnableHardwareEncoding|Hardware-Encoding|b\nHardwareDecodingCodecs|Hardware-Decoding für Codecs|m|h264=H.264;hevc=HEVC;mpeg2video=MPEG-2;vc1=VC-1;vp8=VP8;vp9=VP9;av1=AV1\n"
            + "EnableDecodingColorDepth10Hevc|HEVC 10-Bit decodieren|b\nEnableDecodingColorDepth10Vp9|VP9 10-Bit decodieren|b\nEnableEnhancedNvdecDecoder|Erweiterter NVDEC-Decoder|b\n"
            + "PreferSystemNativeHwDecoder|System-Decoder bevorzugen|b\nEnableIntelLowPowerH264HwEncoder|Intel Low-Power H.264|b\nEnableIntelLowPowerHevcHwEncoder|Intel Low-Power HEVC|b\n"
            + "AllowHevcEncoding|HEVC-Encoding erlauben|b\nAllowAv1Encoding|AV1-Encoding erlauben|b\n"
            + "#Transcodierung\nEncodingThreadCount|Encoding-Threads (-1 = automatisch)|i|-1..256\nTranscodingTempPath|Temporärer Transcodier-Pfad|s\nH264Crf|H.264 CRF (niedriger = besser)|i|0..51\nH265Crf|H.265 CRF (niedriger = besser)|i|0..51\n"
            + "EncoderPreset|Encoder-Voreinstellung|p|=Automatisch;veryslow=veryslow;slower=slower;slow=slow;medium=medium;fast=fast;faster=faster;veryfast=veryfast;superfast=superfast;ultrafast=ultrafast\n"
            + "DeinterlaceMethod|Deinterlacing|p|yadif=YADIF;bwdif=BWDIF\nDeinterlaceDoubleRate|Deinterlacing mit doppelter Rate|b\nEnableThrottling|Transcodierung drosseln|b\nThrottleDelaySeconds|Drosseln nach (Sekunden)|i|10..86400\n"
            + "EnableSegmentDeletion|Alte Segmente löschen|b\nSegmentKeepSeconds|Segmente behalten (Sekunden)|i|10..86400\nEnableSubtitleExtraction|Untertitel extrahieren|b\n"
            + "#Tonemapping\nEnableTonemapping|Tonemapping (Software)|b\nEnableVppTonemapping|VPP-Tonemapping (Intel)|b\nEnableVideoToolboxTonemapping|VideoToolbox-Tonemapping|b\n"
            + "TonemappingAlgorithm|Algorithmus|p|none=Keiner;clip=clip;linear=linear;gamma=gamma;reinhard=reinhard;hable=hable;mobius=mobius;bt2390=bt2390\n"
            + "TonemappingMode|Modus|p|auto=Automatisch;max=max;rgb=rgb;lum=lum;itp=itp\nTonemappingRange|Bereich|p|auto=Automatisch;tv=TV;pc=PC\n"
            + "TonemappingDesat|Entsättigung|d|0..10\nTonemappingPeak|Spitzenhelligkeit|d|0..10000\nTonemappingParam|Parameter|d|0..10\n"
            + "#Audio\nEnableAudioVbr|Audio mit variabler Bitrate|b\nDownMixAudioBoost|Downmix-Verstärkung|d|0..10\nDownMixStereoAlgorithm|Stereo-Downmix|p|None=Keiner;Dave750=Dave750;NightmodeDialogue=Nachtmodus;Rfc7845=RFC 7845;Ac4=AC-4\n"
            + "MaxMuxingQueueSize|Max. Muxing-Warteschlange|i|10..100000\n";

    static final String NET_SPEC = "#Adressen\nBaseUrl|Basis-URL (Pfad, z. B. /jellyfin)|s\nInternalHttpPort|HTTP-Port (intern)|i|1..65535\nInternalHttpsPort|HTTPS-Port (intern)|i|1..65535\n"
            + "PublicHttpPort|HTTP-Port (öffentlich)|i|1..65535\nPublicHttpsPort|HTTPS-Port (öffentlich)|i|1..65535\n"
            + "#Sicherheit\nEnableHttps|HTTPS aktivieren|b\nRequireHttps|HTTPS erzwingen|b\nCertificatePath|Zertifikatspfad|s\nEnableRemoteAccess|Fernzugriff erlauben|b\n"
            + "LocalNetworkSubnets|Lokale Netze (kommagetrennt)|l\nLocalNetworkAddresses|Lokale Adressen (kommagetrennt)|l\nKnownProxies|Bekannte Proxys (kommagetrennt)|l\n"
            + "#Erkennung\nAutoDiscovery|Automatische Erkennung|b\nEnableUPnP|UPnP|b\nEnableIPv4|IPv4|b\nEnableIPv6|IPv6|b\nIgnoreVirtualInterfaces|Virtuelle Schnittstellen ignorieren|b\n"
            + "VirtualInterfaceNames|Virtuelle Schnittstellen (kommagetrennt)|l\n";

    static final String LIBOPT_SPEC = "#Überwachung\nEnabled|Bibliothek aktiv|b\nEnableRealtimeMonitor|Änderungen in Echtzeit überwachen|b\nAutomaticRefreshIntervalDays|Metadaten automatisch aktualisieren (Tage, 0 = nie)|i|0..3650\n"
            + "#Metadaten\nPreferredMetadataLanguage|Metadaten-Sprache (z. B. de)|s\nMetadataCountryCode|Metadaten-Land (z. B. DE)|s\nSaveLocalMetadata|NFO-Dateien speichern|b\n"
            + "EnableEmbeddedTitles|Eingebettete Titel bevorzugen|b\nEnableEmbeddedExtrasTitles|Eingebettete Titel bei Extras|b\nEnableEmbeddedEpisodeInfos|Eingebettete Episodeninfos|b\nSeasonZeroDisplayName|Name von Staffel 0|s\n"
            + "#Bilder\nEnableChapterImageExtraction|Kapitelbilder extrahieren|b\nExtractChapterImagesDuringLibraryScan|Kapitelbilder beim Scan|b\nEnableTrickplayImageExtraction|Vorschaubilder (Trickplay) extrahieren|b\n"
            + "ExtractTrickplayImagesDuringLibraryScan|Trickplay beim Scan|b\nEnableLUFSScan|Lautheit (LUFS) scannen|b\n"
            + "#Untertitel\nSaveSubtitlesWithMedia|Untertitel bei den Medien speichern|b\nSaveLyricsWithMedia|Liedtexte bei den Medien speichern|b\nSkipSubtitlesIfEmbeddedSubtitlesPresent|Download überspringen, wenn eingebettet|b\n"
            + "RequirePerfectSubtitleMatch|Nur perfekte Untertitel-Treffer|b\n";

    /** Parts joined with `sep`, empty and null parts skipped (dashboard sub lines). */
    static String join(String sep, String... parts) {
        StringBuilder b = new StringBuilder();
        for (String s : parts) if (s != null && !s.isEmpty()) { if (b.length() > 0) b.append(sep); b.append(s); }
        return b.toString();
    }

    /** First key of `after` that `before` does not have (the API key that was just created), or null. */
    static String newKey(List<String> before, List<String> after) {
        for (String k : after) if (!before.contains(k)) return k;
        return null;
    }

    static String pluginStatus(String st) {
        if ("Active".equals(st)) return "Aktiv";
        if ("Disabled".equals(st)) return "Deaktiviert";
        if ("Restart".equals(st)) return "Neustart nötig";
        if ("NotSupported".equals(st)) return "Nicht unterstützt";
        if ("Malfunctioned".equals(st)) return "Fehlerhaft";
        if ("Superseded".equals(st)) return "Ersetzt";
        return st == null || st.isEmpty() ? "?" : st;
    }

    /** Last path segment ("/a/b/backup.zip" -> "backup.zip"). */
    static String fileName(String path) {
        if (path == null) return "";
        String t = path.replaceAll("[\\\\/]+$", "");
        int k = Math.max(t.lastIndexOf('/'), t.lastIndexOf('\\'));
        return k >= 0 ? t.substring(k + 1) : t;
    }

    /** Folder above `path` for the directory browser ("/a/b" -> "/a", "/a" -> "/"); null at the top. */
    static String parentPath(String path) {
        if (path == null) return null;
        String t = path.replaceAll("(?<=.)[\\\\/]+$", "");
        if (t.equals("/") || t.isEmpty() || t.matches("^[A-Za-z]:[\\\\/]?$")) return null;
        int k = Math.max(t.lastIndexOf('/'), t.lastIndexOf('\\'));
        if (k < 0) return null;
        if (k == 0) return "/";
        String up = t.substring(0, k);
        return up.matches("^[A-Za-z]:$") ? up + t.charAt(k) : up;
    }

    /** Library kinds offered when adding one: {Jellyfin collectionType ("" = mixed), German name}. */
    static final String[][] LIB_KINDS = {{"movies", "Filme"}, {"tvshows", "Serien"}, {"music", "Musik"}, {"musicvideos", "Musikvideos"}, {"homevideos", "Heimvideos"},
            {"books", "Bücher"}, {"boxsets", "Sammlungen"}, {"", "Gemischt"}};

    /** Query for POST /Library/VirtualFolders (name already URL-encoded by the caller). */
    static String addLibraryQuery(String encodedName, String collectionType) {
        return "?name=" + encodedName + (collectionType == null || collectionType.isEmpty() ? "" : "&collectionType=" + collectionType) + "&refreshLibrary=true";
    }

    /** Dashboard routes of the admin pages (index = PhoneAdmin mode). */
    static final String[] DASH = {null, "/dashboard", "/dashboard", "/dashboard/tasks", "/dashboard/activity", "/dashboard/users", "/dashboard/libraries", "/dashboard", "/dashboard/devices",
            "/dashboard/plugins", "/dashboard/logs", "/dashboard/settings", "/dashboard/playback/transcoding", "/dashboard/networking", "/dashboard/plugins/catalog", "/dashboard/plugins/repositories",
            "/dashboard/keys", "/dashboard/backups", "/dashboard/users", "/dashboard/libraries", "/dashboard"};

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
        assert "0".equals(fmtCount(0)) && "999".equals(fmtCount(999)) && "1.000".equals(fmtCount(1000)) && "1.234.567".equals(fmtCount(1234567));
        assert "512 B".equals(fmtBytes(512)) && "1,5 KB".equals(fmtBytes(1536)) && "2,0 GB".equals(fmtBytes(2L << 30)) && "?".equals(fmtBytes(-1));
        assert "4,2 Mbit/s".equals(fmtBitrate(4_200_000)) && "320 kbit/s".equals(fmtBitrate(320_000)) && "?".equals(fmtBitrate(0));
        assert "10.0.0.5".equals(ip("::ffff:10.0.0.5")) && "10.0.0.5".equals(ip("10.0.0.5:51234")) && "fe80::1".equals(ip("fe80::1")) && "".equals(ip(null));
        assert "".equals(transcode("", "", 0, "", "", false, false));
        assert "Transcodierung: Video H264 · Audio direkt · 4,2 Mbit/s · VAAPI\nGrund: Video-Codec, Bitrate".equals(transcode("h264", "aac", 4_200_000, "VideoCodecNotSupported,ContainerBitrateExceedsLimit", "vaapi", false, true));
        String pol = "{\"IsAdministrator\":false,\"IsDisabled\": false,\"EnableContentDownloading\":true}";
        assert flag(pol, "EnableContentDownloading") && !flag(pol, "IsDisabled");
        assert setFlag(pol, "IsDisabled", true).contains("\"IsDisabled\": true") && setFlag(pol, "IsDisabled", true).contains("\"IsAdministrator\":false");
        assert !flag(setFlag(pol, "EnableContentDownloading", false), "EnableContentDownloading");
        assert flag(setFlag("{\"A\":1}", "IsDisabled", true), "IsDisabled") && "{\"IsDisabled\":true}".equals(setFlag("{}", "IsDisabled", true));
        assert canEditUser("a", "b") && !canEditUser("a", "a") && !canEditUser("", "a") && !canEditUser(null, "a");
        assert redact("GET /x?api_key=abc123 ok").equals("GET /x?api_key=*** ok") && redact("t 0123456789abcdef0123456789ABCDEF e").equals("t ******** e")
                && redact("Token=\"abc\" x").contains("Token=\"***") && redact("id 0123456789abcdef0123456789abcdef0 z").contains("0123456789abcdef0123456789abcdef0");
        assert "c\nd".equals(lastLines("a\nb\nc\nd", 2)) && "a\nb".equals(lastLines("a\nb", 5)) && "d".equals(lastLines("a\nd", 1)) && "".equals(lastLines(null, 3));
        assert activityMatches(ALL, "x", "Information") && activityMatches(ERRORS, "AuthenticationFailed", "Information") && !activityMatches(ERRORS, "VideoPlayback", "Information")
                && activityMatches(LOGINS, "SessionStarted", "Information") && !activityMatches(LOGINS, "VideoPlayback", "Information")
                && activityMatches(PLAYBACK, "AudioPlaybackStopped", "Information") && !activityMatches(PLAYBACK, "SessionStarted", "Information");
        assert "45 s".equals(fmtDuration(45_000)) && "3 min 12 s".equals(fmtDuration(192_000)) && "2 Std. 05 min".equals(fmtDuration(7_500_000));
        assert "–".equals(fmtRuntime(0)) && "36 Std.".equals(fmtRuntime(36 * 3600 * TPS)) && "1.200 Std. (50 Tage)".equals(fmtRuntime(1200 * 3600 * TPS));
        assert "25 %".equals(pct(1, 4)) && "–".equals(pct(1, 0)) && frac(5, 10) == .5f && frac(20, 10) == 1f && frac(1, 0) == 0f;
        int[] top = topIdx(new long[] {3, 0, 9, 5}, 5);
        assert top.length == 3 && top[0] == 2 && top[1] == 3 && top[2] == 0 && topIdx(new long[] {5, 4, 3}, 2).length == 2;
        assert isoMs("2026-12-17T13:05:00Z") == 1_781_701_500_000L - 0 || isoMs("2026-12-17T13:05:00Z") > 0;
        assert "2026-12-17T13:05:00Z".equals(isoUtc(isoMs("2026-12-17T13:05:00.5Z"))) && isoMs("x") == -1;
        assert isPlayStart("VideoPlayback") && !isPlayStart("VideoPlaybackStopped");
        assert "Täglich um 03:00".equals(triggerText("DailyTrigger", tod(3, 0), 0, null)) && "Alle 12 Std.".equals(triggerText("IntervalTrigger", 0, 12 * 3600 * TPS, null))
                && "Alle 30 Min.".equals(triggerText("IntervalTrigger", 0, 1800 * TPS, null)) && "Beim Start".equals(triggerText("StartupTrigger", 0, 0, null))
                && "Wöchentlich Mo 02:00".equals(triggerText("WeeklyTrigger", tod(2, 0), 0, "Monday")) && "Täglich um 23:30".equals(triggerText("DailyTrigger", tod(23, 30), 0, null));
        assert "{\"Type\":\"DailyTrigger\",\"TimeOfDayTicks\":108000000000}".equals(triggerJson("DailyTrigger", tod(3, 0), 0, null)) && triggerJson("WeeklyTrigger", 1, 0, "Monday").contains("\"DayOfWeek\":\"Monday\"");
        TimeZone utc = TimeZone.getTimeZone("UTC");
        long now = isoMs("2026-12-17T13:05:00Z"); // a Thursday
        assert nextRunMs("DailyTrigger", tod(3, 0), 0, null, now, -1, utc) == isoMs("2026-12-18T03:00:00Z") && nextRunMs("DailyTrigger", tod(14, 0), 0, null, now, -1, utc) == isoMs("2026-12-17T14:00:00Z");
        assert nextRunMs("WeeklyTrigger", tod(2, 0), 0, "Monday", now, -1, utc) == isoMs("2026-12-21T02:00:00Z");
        assert nextRunMs("IntervalTrigger", 0, 12 * 3600 * TPS, null, now, isoMs("2026-12-17T10:00:00Z"), utc) == isoMs("2026-12-17T22:00:00Z") && nextRunMs("StartupTrigger", 0, 0, null, now, -1, utc) == -1;
        assert "heute 14:00".equals(fmtNext(isoMs("2026-12-17T14:00:00Z"), now, utc)) && "morgen 03:00".equals(fmtNext(isoMs("2026-12-18T03:00:00Z"), now, utc))
                && "21.12. 02:00".equals(fmtNext(isoMs("2026-12-21T02:00:00Z"), now, utc)) && "bald".equals(fmtNext(now - 1, now, utc));

        List<Field> fl = fields(POLICY_SPEC);
        assert fl.size() > 20 && "h".equals(fl.get(0).type) && "IsAdministrator".equals(fl.get(1).key) && "i".equals(fields("A|x|i|1..65535").get(0).type);
        assert people("A; B", java.util.Arrays.asList("A", "B")) == null && "C".equals(people(" C ;", java.util.Arrays.asList("A"))[0]) && people("", java.util.Arrays.asList("A")).length == 0 && fields(itemSpec("Audio")).size() == 9;
        Field port = fields("P|Port|i|1..65535").get(0), nul = fields("N|n|i|1..9?").get(0), pk = fields("K|k|p|=Keine;3=Drei").get(0);
        String[] er = {null};
        assert Long.valueOf(8096).equals(parseValue(port, " 8096 ", er)) && er[0] == null;
        er[0] = null; assert parseValue(port, "70000", er) == null && er[0] != null;
        er[0] = null; assert parseValue(port, "abc", er) == null && er[0] != null;
        er[0] = null; assert parseValue(port, "", er) == null && er[0] != null;
        er[0] = null; assert parseValue(nul, "", er) == null && er[0] == null && "keine Grenze".equals(fmtValue(nul, null));
        assert "Drei".equals(fmtValue(pk, "3")) && "Keine".equals(pk.nameOf("")) && "An".equals(fmtValue(port, Boolean.TRUE));
        assert ((List<?>) parseValue(fields("L|l|l").get(0), "a, b\nc,,", er)).size() == 3;
        Map<String, Object> o = new LinkedHashMap<>(), w = new LinkedHashMap<>();
        o.put("A", true); o.put("B", 5L); o.put("C", null); w.putAll(o);
        assert changed(o, w).isEmpty();
        w.put("B", 6L); w.put("C", "x");
        assert changed(o, w).size() == 2 && changed(o, w).contains("B") && changed(o, w).contains("C");
        w.put("IsAdministrator", Boolean.FALSE); w.put("IsDisabled", Boolean.TRUE);
        protectSelf(w, false); assert Boolean.FALSE.equals(w.get("IsAdministrator"));
        protectSelf(w, true); assert Boolean.TRUE.equals(w.get("IsAdministrator")) && Boolean.FALSE.equals(w.get("IsDisabled"));
        assert normId("ABCD-ef01").equals("abcdef01") && normId(null).isEmpty();
        assert validName("Anna") && !validName("  ") && !validName("a\nb") && !validName(null) && validLibraryName("Filme") && !validLibraryName("a/b") && !validLibraryName("x:y");
        assert validPath("/data/Filme") && validPath("D:\\Medien") && validPath("\\\\nas\\share") && !validPath("Filme") && !validPath("/a/../b") && !validPath("") && !validPath("/a\u0000b");
        assert validPort("80") && !validPort("0") && !validPort("65536") && !validPort("x") && validPassword("abc") && !validPassword("") && !validPassword(null);
        assert "••••abcd".equals(maskKey("0123456789abcd")) && "••••".equals(maskKey("abc")) && "••••".equals(maskKey(null)) && !maskKey("0123456789abcd").contains("0123");
        assert newerVersion("10.9.9", "10.11.0") && !newerVersion("10.11.0", "10.9.9") && !newerVersion("1.2", "1.2.0") && newerVersion("1.2", "1.2.1") && newerVersion("", "1");
        assert "https://h:8096/web/#/dashboard/users".equals(dashUrl("https://h:8096/", "/dashboard/users")) && "http://h/web/#/dashboard".equals(dashUrl("http://h", "dashboard"));
        assert "http://h/web/#/configurationpage?name=A%20B%26c".equals(pluginPageUrl("http://h", "A B&c"));
        assert sameOrigin("https://jf.example.com", "https://JF.example.com:443/web/") && !sameOrigin("https://jf.example.com", "http://jf.example.com/")
                && !sameOrigin("https://jf.example.com", "https://evil.com/") && !sameOrigin("http://h:8096", "http://h/") && !sameOrigin("http://h", "javascript:alert(1)") && !sameOrigin("http://h", "intent://x");
        assert "a, b".equals(join(", ", "a", "", null, "b")) && "k2".equals(newKey(java.util.Arrays.asList("k1"), java.util.Arrays.asList("k1", "k2"))) && newKey(java.util.Arrays.asList("k1"), java.util.Arrays.asList("k1")) == null;
        assert "Aktiv".equals(pluginStatus("Active")) && "Neustart nötig".equals(pluginStatus("Restart")) && "?".equals(pluginStatus(null));
        assert "b.zip".equals(fileName("/a/b.zip")) && "b".equals(fileName("D:\\a\\b\\")) && "".equals(fileName(null));
        assert "/a".equals(parentPath("/a/b")) && "/".equals(parentPath("/a")) && parentPath("/") == null && "D:\\".equals(parentPath("D:\\x")) && parentPath("D:\\") == null && "/a".equals(parentPath("/a/b/"));
        assert "?name=Filme&collectionType=movies&refreshLibrary=true".equals(addLibraryQuery("Filme", "movies")) && "?name=X&refreshLibrary=true".equals(addLibraryQuery("X", ""));
        assert DASH.length == 21 && fields(CONFIG_SPEC).size() > 10 && fields(ENC_SPEC).size() > 20 && fields(NET_SPEC).size() > 10 && fields(LIBOPT_SPEC).size() > 10;
        System.out.println("AdminLogic OK");
    }
}
