package de.firefree.player;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Checks a typed server address without touching the active server and without any token: plain header, redirects only by hand
 * and only inside the same host (http to https behind a proxy). Pure Java, self-test with a local HttpServer.
 */
final class ServerProbe {
    static final String TAIL = "/System/Info/Public";

    static boolean hasScheme(String u) { return u.matches("(?i)^https?://.*"); }

    /**
     * What was typed or pasted from the browser, cleaned: no #fragment or ?query, no trailing slashes, and no "/web" or "/web/index.html"
     * at the end of the path (the web client's URL). The scheme is left alone (may be missing).
     */
    static String strip(String url) {
        String u = url.trim();
        int cut = u.length();
        for (char c : new char[] {'#', '?'}) { int i = u.indexOf(c); if (i >= 0 && i < cut) cut = i; }
        u = u.substring(0, cut);
        int s = u.indexOf("://");
        int ps = u.indexOf('/', s < 0 ? 0 : s + 3);
        if (ps >= 0) u = u.substring(0, ps) + u.substring(ps).replaceFirst("(?i)/web(/.*)?$", "");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /** "host:port" or a full address -> "http(s)://host[:port][/path]" without trailing slashes (a missing scheme becomes http). */
    static String normalize(String url) {
        String u = strip(url);
        return hasScheme(u) ? u : "http://" + u;
    }

    /** Host part of an address with or without scheme, without user info and port; IPv6 keeps its brackets. */
    static String hostOf(String u) {
        int s = u.indexOf("://");
        String h = s < 0 ? u : u.substring(s + 3);
        int slash = h.indexOf('/');
        if (slash >= 0) h = h.substring(0, slash);
        int at = h.lastIndexOf('@');
        if (at >= 0) h = h.substring(at + 1);
        if (h.startsWith("[")) { int e = h.indexOf(']'); return e < 0 ? h : h.substring(0, e + 1); }
        int colon = h.indexOf(':');
        return colon < 0 ? h : h.substring(0, colon);
    }

    /** Home network: 10.x, 172.16-31.x, 192.168.x, 127.x, *.local, a bare name without a dot (and the IPv6 loopback/private ranges). */
    static boolean isPrivate(String host) {
        String h = host.toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("[")) {
            String v6 = h.length() > 2 ? h.substring(1, h.endsWith("]") ? h.length() - 1 : h.length()) : "";
            return v6.equals("::1") || v6.startsWith("fe80:") || v6.startsWith("fc") || v6.startsWith("fd");
        }
        if (h.endsWith(".local") || h.indexOf('.') < 0) return !h.isEmpty();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}$").matcher(h);
        if (!m.matches()) return false;
        int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
        return a == 10 || a == 127 || a == 192 && b == 168 || a == 172 && b >= 16 && b <= 31 || a == 100 && b >= 64 && b <= 127; // last: CGNAT / Tailscale
    }

    /**
     * Returns the address to store (the final URL minus the probe path, so a proxy sub-path survives) or throws.
     * Without a scheme https is tried first; http only follows for a home-network address, so the login token never travels in the clear
     * to a public host by accident.
     */
    static String probe(String candidate) throws Exception {
        String u = strip(candidate);
        if (hasScheme(u)) return probeUrl(u);
        try {
            return probeUrl("https://" + u);
        } catch (java.io.IOException noHttps) { // no TLS answer (refused, timeout, plain-http server, unknown host)
            if (!isPrivate(hostOf(u))) throw new Exception("Nur mit https erreichbar");
            return probeUrl("http://" + u);
        }
    }

    /** The Location target of a redirect, or an exception: only the same host, and never from https down to http. */
    static String redirect(String from, String loc) throws Exception {
        URL cur = new URL(from), next = new URL(cur, loc);
        if (!next.getHost().equalsIgnoreCase(cur.getHost())) throw new Exception("redirect to another host");
        if (cur.getProtocol().equalsIgnoreCase(next.getProtocol()) && (next.getPort() < 0 ? next.getDefaultPort() : next.getPort()) != (cur.getPort() < 0 ? cur.getDefaultPort() : cur.getPort())) throw new Exception("redirect to another port");
        if (cur.getProtocol().equalsIgnoreCase("https") && !next.getProtocol().equalsIgnoreCase("https")) throw new Exception("redirect from https to http");
        return next.toString();
    }

    private static String probeUrl(String address) throws Exception {
        String url = normalize(address) + TAIL;
        for (int hop = 0; hop < 3; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            c.setRequestProperty("Authorization", "MediaBrowser Client=\"Fire Free\", Device=\"Fire TV\", Version=\"1.0\"");
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                if (loc == null) throw new Exception("redirect without target");
                c.disconnect();
                url = redirect(url, loc);
                continue;
            }
            if (code >= 300) throw new Exception("HTTP " + code);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) { byte[] b = new byte[4096]; for (int n; (n = in.read(b)) > 0 && bo.size() < 65536; ) bo.write(b, 0, n); }
            if (!new String(bo.toByteArray(), StandardCharsets.UTF_8).contains("\"Version\"")) throw new Exception("not jellyfin");
            return baseOf(url);
        }
        throw new Exception("too many redirects");
    }

    static String baseOf(String probeUrl) throws Exception {
        int q = probeUrl.indexOf('?');
        String u = q < 0 ? probeUrl : probeUrl.substring(0, q);
        if (!u.endsWith(TAIL)) throw new Exception("redirect leaves the server path");
        return u.substring(0, u.length() - TAIL.length());
    }

    // ---- self-test: java -ea de.firefree.player.ServerProbe
    public static void main(String[] a) throws Exception {
        com.sun.net.httpserver.HttpServer s = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        int port = s.getAddress().getPort();
        String[] seenAuth = {null};
        s.createContext("/jellyfin" + TAIL, x -> { seenAuth[0] = x.getRequestHeaders().getFirst("Authorization"); byte[] b = "{\"Version\":\"10.9\"}".getBytes(); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
        s.createContext(TAIL, x -> { byte[] b = "{\"Version\":\"10.9\"}".getBytes(); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
        s.createContext("/moved" + TAIL, x -> { x.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/jellyfin" + TAIL); x.sendResponseHeaders(302, -1); x.close(); });
        s.createContext("/away" + TAIL, x -> { x.getResponseHeaders().add("Location", "http://localhost:" + port + TAIL); x.sendResponseHeaders(302, -1); x.close(); });
        s.createContext("/html" + TAIL, x -> { byte[] b = "<html>".getBytes(); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
        s.start();
        try {
            assert probe("127.0.0.1:" + port).equals("http://127.0.0.1:" + port);
            assert probe("http://127.0.0.1:" + port + "/jellyfin/").equals("http://127.0.0.1:" + port + "/jellyfin");
            assert seenAuth[0] != null && !seenAuth[0].contains("Token") : seenAuth[0];
            assert probe("127.0.0.1:" + port + "/moved").equals("http://127.0.0.1:" + port + "/jellyfin") : "same-host redirect keeps the sub-path";
            for (String bad : new String[] {"/away", "/html", "/nothing"}) {
                try { probe("127.0.0.1:" + port + bad); assert false : bad; } catch (Exception expected) {}
            }
            assert normalize(" Example.org:8096// ").equals("http://Example.org:8096");
            // browser URLs: fragment, query and the web client's /web part are cut, a sub-path stays
            assert normalize("https://nas.example.org:8920/web/index.html#!/home?startId=1").equals("https://nas.example.org:8920");
            assert normalize("https://example.org/jellyfin/web/").equals("https://example.org/jellyfin");
            assert normalize("example.org/web").equals("http://example.org");
            assert normalize("http://web/").equals("http://web") : "a host called web is no path";
            assert normalize("http://example.org/webinar").equals("http://example.org/webinar");
            assert strip("example.org?x=1").equals("example.org");
            // https must never be left for http, other hosts never followed, relative and http->https fine
            try { redirect("https://h.example/System/Info/Public", "http://h.example/System/Info/Public"); assert false; } catch (Exception expected) {}
            try { redirect("https://h.example/a", "http://other.example/a"); assert false; } catch (Exception expected) {}
            try { redirect("http://h.example/a", "http://h.example:9999/a"); assert false; } catch (Exception expected) {}
            assert redirect("http://h.example/a", "https://h.example/a").equals("https://h.example/a");
            assert redirect("https://h.example/a", "/b").equals("https://h.example/b");
            // home network only: http fallback
            for (String ok : new String[] {"10.0.0.5", "172.16.0.10", "172.31.255.1", "192.168.1.2", "127.0.0.1", "nas.local", "nas", "localhost", "[::1]", "[fd12::1]", "100.100.1.1"}) assert isPrivate(ok) : ok;
            for (String no : new String[] {"8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "jellyfin.example.org", "11.0.0.1", "[2001:db8::1]", "100.128.0.1", "[", "["}) assert !isPrivate(no) : no;
            assert hostOf("http://user:pw@nas.local:8096/jellyfin").equals("nas.local") && hostOf("[::1]:8096").equals("[::1]") && hostOf("10.0.0.1:8096/x").equals("10.0.0.1");
            // a public name without a scheme and without TLS is refused (no http fallback)
            try { probe("no-such-host.invalid"); assert false; } catch (Exception expected) { assert "Nur mit https erreichbar".equals(expected.getMessage()) : expected.getMessage(); }
        } finally { s.stop(0); }
        System.out.println("ServerProbe OK");
    }
}
