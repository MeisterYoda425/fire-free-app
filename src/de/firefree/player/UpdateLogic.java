package de.firefree.player;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Update logic without Android imports (runs on the JVM: java -ea de.firefree.player.UpdateLogic): version compare, GitHub release
 * parsing and the asset choice per build variant, SHA256SUMS, the once-a-day throttle, host allowlist and the guarded download.
 * Source: the public GitHub release of fire-free-app. No token or cookie is ever sent. Ported from the launcher's UpdateCheck.
 */
final class UpdateLogic {
    static final String URL = "https://api.github.com/repos/MeisterYoda425/fire-free-app/releases/latest";
    static final long MAX_APK = 200L << 20, DAY = 24L * 3600 * 1000;
    /** The only hosts a download may touch, including every redirect hop (https, port 443). */
    static final String[] GH_HOSTS = {"github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"};
    private static final Pattern TAG = Pattern.compile("\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern DL = Pattern.compile("\"browser_download_url\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern SIZE = Pattern.compile("\"size\"\\s*:\\s*(\\d+)");
    private static final Pattern DIGEST = Pattern.compile("\"digest\"\\s*:\\s*\"sha256:([0-9a-fA-F]{64})\"");

    /** The release for this variant: version, changelog, the apk asset and where its checksum may come from. */
    static final class Release {
        String version, body, url, file, sha, sums;
        long size;
    }

    /** Asset file name of a build variant (Variant.NAME): tv, phone, all. */
    static String assetName(String variant) {
        return "tv".equals(variant) ? "fire-free-player-tv.apk" : "phone".equals(variant) ? "fire-free-player-phone.apk" : "fire-free-player.apk";
    }

    /** Check at most once a day; a clock that went backwards counts as due. */
    static boolean due(long last, long now) { return last <= 0 || now < last || now - last >= DAY; }

    // ---------------------------------------------------------------- versions

    /** Numeric, part by part ("1.0.10" > "1.0.9", "2.0" == "2.0.0"); anything after the numbers (-beta) is ignored. */
    static boolean newer(String remote, String own) {
        if (remote == null || own == null) return false;
        int[] r = nums(remote), o = nums(own);
        for (int i = 0; i < Math.max(r.length, o.length); i++) {
            int x = i < r.length ? r[i] : 0, y = i < o.length ? o[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] nums(String v) {
        Matcher m = Pattern.compile("^[vV]?(\\d+(?:\\.\\d+)*)").matcher(v.trim());
        if (!m.find()) return new int[0];
        String[] p = m.group(1).split("\\.");
        int[] out = new int[p.length];
        for (int i = 0; i < p.length; i++) { try { out[i] = Integer.parseInt(p[i]); } catch (NumberFormatException e) { out[i] = 0; } }
        return out;
    }

    static String tag(String json) {
        Matcher m = TAG.matcher(json);
        if (!m.find()) return null;
        String t = m.group(1).trim();
        return t.matches("[vV]?\\d+(\\.\\d+)*.*") ? t.replaceFirst("^[vV]", "") : null;
    }

    // ---------------------------------------------------------------- hosts

    /** Download allowed? https on a GitHub host only. No user info, no other port. */
    static boolean hostOk(String url) {
        try {
            URL u = new URL(url);
            if (u.getUserInfo() != null) return false;
            String p = u.getProtocol().toLowerCase(Locale.ROOT), h = u.getHost().toLowerCase(Locale.ROOT);
            if (!p.equals("https") || (u.getPort() != -1 && u.getPort() != 443)) return false;
            for (String g : GH_HOSTS) if (g.equals(h)) return true;
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- parsing

    /**
     * GitHub "latest release" JSON -> Release for `variant`, or null when the tag or the variant's apk asset is missing.
     * The asset list sits between "assets" and "zipball_url"; the body (changelog) comes after "zipball_url".
     */
    static Release parse(String json, String variant) {
        String t = tag(json);
        int a = json.indexOf("\"assets\""), z = json.indexOf("\"zipball_url\"");
        if (t == null || a < 0) return null;
        Release r = new Release();
        r.version = t;
        String s = json.substring(a, z > a ? z : json.length());
        Matcher m = DL.matcher(s);
        int from = 0;
        String want = assetName(variant);
        while (m.find()) { // an asset's fields (name, size, digest) come before its browser_download_url
            String chunk = s.substring(from, m.start()), url = m.group(1);
            from = m.end();
            if (!hostOk(url)) continue;
            String name = last(NAME, chunk);
            if (name == null) continue;
            if (name.equalsIgnoreCase(want) && r.url == null) {
                r.url = url;
                r.file = name;
                String sz = last(SIZE, chunk);
                r.size = sz == null ? 0 : Long.parseLong(sz);
                String dg = last(DIGEST, chunk);
                r.sha = dg == null ? null : dg.toLowerCase(Locale.ROOT);
            } else if (name.equalsIgnoreCase("SHA256SUMS") || name.equalsIgnoreCase("SHA256SUMS.txt")) {
                r.sums = url;
            }
        }
        if (r.url == null) return null;
        int b = json.indexOf("\"body\"", z > 0 ? z : a);
        if (b >= 0) r.body = jsonString(json, b + 6);
        return r;
    }

    private static String last(Pattern p, String s) {
        Matcher m = p.matcher(s);
        String r = null;
        while (m.find()) r = m.group(1);
        return r;
    }

    /** The JSON string literal after `from` (past `"key"`): skips ':' and blanks, decodes the escapes; null if it is not a string. */
    static String jsonString(String j, int from) {
        int i = from;
        while (i < j.length() && (j.charAt(i) == ':' || Character.isWhitespace(j.charAt(i)))) i++;
        if (i >= j.length() || j.charAt(i) != '"') return null;
        StringBuilder sb = new StringBuilder();
        for (i++; i < j.length(); i++) {
            char c = j.charAt(i);
            if (c == '"') return sb.toString();
            if (c != '\\' || i + 1 >= j.length()) { sb.append(c); continue; }
            char e = j.charAt(++i);
            switch (e) {
                case 'n': sb.append('\n'); break;
                case 'r': break;
                case 't': sb.append(' '); break;
                case 'u':
                    try { sb.append((char) Integer.parseInt(j.substring(i + 1, i + 5), 16)); i += 4; } catch (Exception x) { sb.append('?'); }
                    break;
                default: sb.append(e); // \" \\ \/
            }
        }
        return null; // unterminated
    }

    /** First `max` non-empty lines of the release text as plain text (Markdown marks of headings, bullets, bold removed). */
    static String changelog(String body, int max) {
        if (body == null) return "";
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String l : body.split("\\n")) {
            String x = l.replaceFirst("^\\s*(#{1,6}\\s+|[-*+]\\s+)", "").replace("**", "").replace("`", "").trim();
            if (x.isEmpty()) continue;
            if (n++ >= max) break;
            sb.append(sb.length() == 0 ? "" : "\n").append(n > 0 && l.matches("^\\s*[-*+]\\s+.*") ? "• " : "").append(x);
        }
        return sb.toString();
    }

    /** Hash of `file` from a SHA256SUMS text ("hex  name" or "hex *name"). */
    static String sumFor(String text, String file) {
        if (text == null) return null;
        Pattern p = Pattern.compile("^([0-9a-fA-F]{64})\\s+\\*?(.+)$");
        for (String l : text.split("\\r?\\n")) {
            Matcher m = p.matcher(l.trim());
            if (m.matches() && m.group(2).trim().equals(file)) return m.group(1).toLowerCase(Locale.ROOT);
        }
        return null;
    }

    // ---------------------------------------------------------------- network

    interface Progress { void at(long done, long total); }

    /** Latest release JSON. Blocking, not on the UI thread. Throws with a German reason (offline, rate limit, no release). */
    static String latestJson() throws IOException {
        HttpURLConnection c;
        int code;
        try {
            c = (HttpURLConnection) new URL(URL).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", "FireFree");
            c.setRequestProperty("Accept", "application/vnd.github+json");
            code = c.getResponseCode();
        } catch (IOException e) {
            throw new IOException("Keine Verbindung");
        }
        if (code == 403 || code == 429) throw new IOException("GitHub lässt gerade keine Abfragen zu. Später erneut versuchen.");
        if (code == 404) throw new IOException("Es gibt noch keine veröffentlichte Version.");
        if (code != 200) throw new IOException("GitHub antwortet mit " + code);
        return read(c.getInputStream(), 262144);
    }

    private static String read(InputStream in, int max) throws IOException {
        try (InputStream i = in) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = i.read(buf)) > 0 && o.size() < max; ) o.write(buf, 0, n);
            return new String(o.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** GET with redirects followed by hand (max 5); every hop must pass `ok` (production: hostOk). */
    static HttpURLConnection open(String url, java.util.function.Predicate<String> ok) throws IOException {
        for (int hop = 0; hop <= 5; hop++) {
            if (!ok.test(url)) throw new IOException("Adresse nicht erlaubt");
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "FireFree");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Weiterleitung ohne Ziel");
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOException("Zu viele Weiterleitungen");
    }

    static String getText(String url, int max) throws IOException {
        HttpURLConnection c = open(url, UpdateLogic::hostOk);
        if (c.getResponseCode() != 200) { c.disconnect(); return null; }
        return read(c.getInputStream(), max);
    }

    static String download(String url, File dest, long expect, Progress p) throws Exception {
        return download(url, UpdateLogic::hostOk, dest, MAX_APK, expect, p);
    }

    /** Streams to `dest`, hashing while writing; stops over `cap` bytes (header and running count). Returns the SHA-256 hex. */
    static String download(String url, java.util.function.Predicate<String> ok, File dest, long cap, long expect, Progress p) throws Exception {
        HttpURLConnection c = open(url, ok);
        if (c.getResponseCode() != 200) { c.disconnect(); throw new IOException("Server antwortet mit " + c.getResponseCode()); }
        long total = c.getContentLengthLong();
        if (total > cap) { c.disconnect(); throw new IOException("Datei zu groß"); }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long done = 0;
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[32768];
            for (int n; (n = in.read(buf)) > 0; ) {
                done += n;
                if (done > cap) throw new IOException("Datei zu groß");
                out.write(buf, 0, n);
                md.update(buf, 0, n);
                if (p != null) p.at(done, total);
            }
            out.getFD().sync();
        } finally {
            c.disconnect();
        }
        if (done == 0 || (total > 0 && done != total) || (expect > 0 && done != expect)) throw new IOException("Download unvollständig");
        return hex(md.digest());
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    // ---------------------------------------------------------------- self-test

    public static void main(String[] a) throws Exception {
        assert newer("0.4.1", "0.4.0") && !newer("0.4.0", "0.4.1") && !newer("0.4.0", "0.4.0");
        assert newer("0.10.0", "0.9.9") && newer("1.0", "0.9.9") && !newer("2.0", "2.0.0") && newer("v2.0.1", "2.0");
        assert !newer("0.5.0-beta", "0.5.0") && !newer(null, "1") && !newer("1", null) && !newer("abc", "1.0");
        assert "0.5.0".equals(tag("{\"tag_name\": \"v0.5.0\"}")) && tag("{\"message\":\"Not Found\"}") == null && tag("{\"tag_name\":\"latest\"}") == null;

        assert "fire-free-player-tv.apk".equals(assetName("tv")) && "fire-free-player-phone.apk".equals(assetName("phone"));
        assert "fire-free-player.apk".equals(assetName("all")) && "fire-free-player.apk".equals(assetName(null));

        long now = 1_000_000_000_000L;
        assert due(0, now) && due(now - DAY, now) && due(now - DAY - 1, now) && !due(now - DAY + 1, now) && !due(now, now) && due(now + 5000, now);

        assert hostOk("https://github.com/MeisterYoda425/fire-free-app/releases/download/v1/x.apk");
        assert hostOk("https://objects.githubusercontent.com/x?y=1") && hostOk("https://release-assets.githubusercontent.com/x");
        assert !hostOk("http://github.com/x") && !hostOk("https://github.com.evil.com/x") && !hostOk("https://evilgithub.com/x");
        assert !hostOk("https://github.com@evil.com/x") && !hostOk("https://user:pw@github.com/x") && !hostOk("https://github.com:8443/x");
        assert !hostOk("https://raw.githubusercontent.com/x") && !hostOk("ftp://github.com/x") && !hostOk("nonsense");

        // release JSON in the order the API writes it: assets before zipball_url, body last (it may contain quotes and key-like text)
        String base = "https://github.com/o/r/releases/download/v0.5.0/";
        String gh = "{\"url\":\"u\",\"tag_name\":\"v0.5.0\",\"name\":\"Fire Free Player 0.5.0\",\"assets\":["
                + asset("fire-free-player.apk", 9000, "a", base) + ","
                + asset("fire-free-player-tv.apk", 7000, "B", base) + ","
                + asset("fire-free-player-phone.apk", 8000, null, base) + ","
                + asset("SHA256SUMS", 300, null, base)
                + "],\"tarball_url\":\"t\",\"zipball_url\":\"z\",\"body\":\"## Neu\\r\\n- **Updates** per App\\r\\n- \\\"Name\\\": test \\u00e4\\n\\nEnde\"}";
        Release tv = parse(gh, "tv"), ph = parse(gh, "phone"), al = parse(gh, "all");
        assert tv != null && "0.5.0".equals(tv.version) && tv.url.endsWith("fire-free-player-tv.apk") && tv.size == 7000 && ("b".repeat(64)).equals(tv.sha) && tv.sums.endsWith("SHA256SUMS");
        assert ph != null && ph.url.endsWith("fire-free-player-phone.apk") && ph.sha == null && ph.size == 8000;
        assert al != null && al.url.endsWith("/fire-free-player.apk") && al.size == 9000 && ("a".repeat(64)).equals(al.sha);
        assert tv.body.contains("\"Name\": test ä") && !tv.body.contains("\r");
        assert "Neu\n• Updates per App\n• \"Name\": test ä\nEnde".equals(changelog(tv.body, 10)) && changelog(tv.body, 2).split("\n").length == 2 && changelog(null, 5).isEmpty();
        assert parse(gh.replace("fire-free-player-tv.apk", "other.apk"), "tv") == null;                 // no asset for the variant
        assert parse("{\"tag_name\":\"v1\",\"assets\":[]}", "all") == null && parse("{\"message\":\"Not Found\"}", "all") == null;
        assert parse(gh.replace(base + "fire-free-player-tv.apk", "https://evil.com/a.apk"), "tv") == null; // off-GitHub url ignored
        assert parse(gh.replace("\"zipball_url\"", "\"zip\""), "tv") != null;                             // no zipball_url: still parses

        String sums = "6eeb58eb4dadbf0b42dead76b6d459c79e93a5216882663609c7fa6ef9f7a611  fire-free-player.apk\r\n93fffa8ad3df9eb6fa15c9b6811e1932e05458408d9422095cea63e6ae8be4f6 *fire-free-player-tv.apk\n";
        assert sumFor(sums, "fire-free-player-tv.apk").startsWith("93fffa8a") && sumFor(sums, "fire-free-player.apk").startsWith("6eeb58eb");
        assert sumFor(sums, "fire-free-player-phone.apk") == null && sumFor("", "x") == null && sumFor(null, "x") == null && sumFor("deadbeef  x.apk", "x.apk") == null;

        // guarded download against a local server: ok, too big, wrong size, redirect to another host, 404
        com.sun.net.httpserver.HttpServer s = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        byte[] body = new byte[1000];
        for (int i = 0; i < body.length; i++) body[i] = (byte) i;
        s.createContext("/ok", x -> { x.sendResponseHeaders(200, body.length); x.getResponseBody().write(body); x.close(); });
        s.createContext("/chunk", x -> { x.sendResponseHeaders(200, 0); x.getResponseBody().write(body); x.close(); }); // no length: running count must stop it
        s.createContext("/redir", x -> { x.getResponseHeaders().add("Location", "http://example.com/x.apk"); x.sendResponseHeaders(302, -1); x.close(); });
        s.createContext("/same", x -> { x.getResponseHeaders().add("Location", "/ok"); x.sendResponseHeaders(302, -1); x.close(); });
        s.createContext("/gone", x -> { x.sendResponseHeaders(404, -1); x.close(); });
        s.start();
        String origin = "http://127.0.0.1:" + s.getAddress().getPort();
        java.util.function.Predicate<String> ok = u -> u.startsWith(origin + "/");
        File f = File.createTempFile("ffupd", ".apk");
        try {
            String want = hex(MessageDigest.getInstance("SHA-256").digest(body));
            assert want.equals(download(origin + "/ok", ok, f, 5000, 1000, null)) && f.length() == 1000;
            assert want.equals(download(origin + "/same", ok, f, 5000, 0, null));
            assert fails(() -> download(origin + "/ok", ok, f, 500, 0, null));     // header over the cap
            assert fails(() -> download(origin + "/chunk", ok, f, 500, 0, null));  // running count over the cap
            assert fails(() -> download(origin + "/ok", ok, f, 5000, 999, null));  // not the announced size
            assert fails(() -> download(origin + "/redir", ok, f, 5000, 0, null)); // redirect leaves the allowed hosts
            assert fails(() -> download(origin + "/gone", ok, f, 5000, 0, null));
            assert fails(() -> download(origin + "/ok", UpdateLogic::hostOk, f, 5000, 0, null)); // production check: 127.0.0.1 is not GitHub
        } finally {
            s.stop(0);
            f.delete();
        }
        System.out.println("UpdateLogic OK");
    }

    private static String asset(String name, long size, String digestChar, String base) {
        return "{\"url\":\"u\",\"id\":1,\"name\":\"" + name + "\",\"label\":null,\"uploader\":{\"login\":\"x\",\"id\":2},\"content_type\":\"x\",\"size\":" + size
                + ",\"digest\":" + (digestChar == null ? "null" : "\"sha256:" + digestChar.repeat(64) + "\"") + ",\"download_count\":0,\"browser_download_url\":\"" + base + name + "\"}";
    }

    private interface Thrower { void run() throws Exception; }

    private static boolean fails(Thrower t) {
        try { t.run(); return false; } catch (Exception e) { return true; }
    }
}
