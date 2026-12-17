package de.firefree.player;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Random;

/**
 * Minimal WebSocket client logic (RFC 6455) without Android classes: handshake strings, frames (7/16/64-bit length, masking,
 * continuation), ping -> pong, close echo. The socket itself is opened in Remote. Self-test: `java -ea de.firefree.player.RemoteWs`.
 */
final class RemoteWs {
    private RemoteWs() {}

    static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    static final int MAX = 1 << 20; // a message above 1 MiB is a protocol error (Jellyfin commands are tiny)
    static final int CONT = 0, TEXT = 1, BIN = 2, CLOSE = 8, PING = 9, PONG = 10;

    /** Own Base64: java.util.Base64 needs API 26, the app runs on 25. */
    static String b64(byte[] d) {
        final String t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int n = (d[i] & 255) << 16 | (i + 1 < d.length ? (d[i + 1] & 255) << 8 : 0) | (i + 2 < d.length ? d[i + 2] & 255 : 0);
            s.append(t.charAt(n >> 18 & 63)).append(t.charAt(n >> 12 & 63));
            s.append(i + 1 < d.length ? t.charAt(n >> 6 & 63) : '=').append(i + 2 < d.length ? t.charAt(n & 63) : '=');
        }
        return s.toString();
    }

    static String accept(String key) {
        try { return b64(MessageDigest.getInstance("SHA-1").digest((key + GUID).getBytes(StandardCharsets.US_ASCII))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    static String newKey(Random r) {
        byte[] k = new byte[16];
        r.nextBytes(k);
        return b64(k);
    }

    /** The upgrade request. `hostHeader` is host or host:port; `path` starts with / and carries the query. */
    static String request(String hostHeader, String path, String key) { return request(hostHeader, path, key, null); }

    /** auth: the Jellyfin Authorization header value (Jellyfin 10.11 refuses api_key in the URL); null = none. */
    static String request(String hostHeader, String path, String key, String auth) {
        return "GET " + path + " HTTP/1.1\r\nHost: " + hostHeader + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + (auth == null ? "" : "Authorization: " + auth.replace("\r", "").replace("\n", "") + "\r\n")
                + "Sec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
    }

    /** Reads the answer header byte by byte (nothing of the frames behind it is consumed) and checks 101 + Accept. */
    static void readUpgrade(InputStream in, String key) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int m = 0;
        while (m < 4) {
            int c = in.read();
            if (c < 0) throw new EOFException("handshake");
            b.write(c);
            if (b.size() > 8192) throw new IOException("handshake too long");
            m = (c == '\r' && (m == 0 || m == 2)) || (c == '\n' && (m == 1 || m == 3)) ? m + 1 : (c == '\r' ? 1 : 0);
        }
        String[] lines = new String(b.toByteArray(), StandardCharsets.ISO_8859_1).split("\r\n");
        if (lines.length == 0 || !lines[0].matches("HTTP/1\\.[01] 101\\b.*")) throw new IOException("no upgrade: " + (lines.length > 0 ? lines[0].replaceAll("[^ -~]", "") : ""));
        String want = accept(key);
        for (String l : lines) {
            int i = l.indexOf(':');
            if (i > 0 && l.substring(0, i).trim().equalsIgnoreCase("Sec-WebSocket-Accept") && l.substring(i + 1).trim().equals(want)) return;
        }
        throw new IOException("bad accept");
    }

    // ------------------------------------------------------------------ frames
    static final class Frame {
        boolean fin;
        int op;
        byte[] data;
    }

    /** One frame; mask = null sends it unmasked (servers do), else the 4 key bytes (clients must mask). */
    static byte[] frame(int op, byte[] data, byte[] mask) {
        int n = data.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream(n + 14);
        o.write(0x80 | op);
        int mb = mask != null ? 0x80 : 0;
        if (n < 126) o.write(mb | n);
        else if (n < 65536) { o.write(mb | 126); o.write(n >> 8); o.write(n); }
        else {
            o.write(mb | 127);
            for (int i = 7; i >= 0; i--) o.write(i >= 4 ? 0 : n >> (8 * i)); // lengths here fit an int
        }
        if (mask != null) {
            o.write(mask, 0, 4);
            for (int i = 0; i < n; i++) o.write(data[i] ^ mask[i & 3]);
        } else o.write(data, 0, n);
        return o.toByteArray();
    }

    private static void full(InputStream in, byte[] b, int len) throws IOException {
        for (int off = 0; off < len; ) {
            int r = in.read(b, off, len - off);
            if (r < 0) throw new EOFException("frame");
            off += r;
        }
    }

    static Frame read(InputStream in) throws IOException {
        int b0 = in.read(), b1 = in.read();
        if (b0 < 0 || b1 < 0) throw new EOFException("frame");
        if ((b0 & 0x70) != 0) throw new IOException("reserved bits");
        Frame f = new Frame();
        f.fin = (b0 & 0x80) != 0;
        f.op = b0 & 15;
        long len = b1 & 127;
        if (len == 126) { byte[] x = new byte[2]; full(in, x, 2); len = (x[0] & 255) << 8 | (x[1] & 255); }
        else if (len == 127) {
            byte[] x = new byte[8];
            full(in, x, 8);
            len = 0;
            for (int i = 0; i < 8; i++) len = len << 8 | (x[i] & 255);
            if (len < 0) throw new IOException("length");
        }
        if (len > MAX) throw new IOException("frame too large");
        if (f.op >= 8 && (len > 125 || !f.fin)) throw new IOException("bad control frame");
        byte[] mask = null;
        if ((b1 & 128) != 0) { mask = new byte[4]; full(in, mask, 4); }
        f.data = new byte[(int) len];
        full(in, f.data, (int) len);
        if (mask != null) for (int i = 0; i < f.data.length; i++) f.data[i] ^= mask[i & 3];
        return f;
    }

    interface Handler { void text(String message); }

    /** Client side write: every frame masked with a fresh key; the stream is locked because the keepalive thread writes too. */
    static void send(OutputStream out, int op, byte[] data, Random rnd) throws IOException {
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        byte[] f = frame(op, data, mask);
        synchronized (out) { out.write(f); out.flush(); }
    }

    /** Reads messages until the peer closes (answered with the same close code) or the stream ends. Returns the close code, 1005 = none, -1 = EOF. */
    static int pump(InputStream in, OutputStream out, Handler h, Random rnd) throws IOException {
        ByteArrayOutputStream part = null;
        boolean partText = false;
        while (true) {
            Frame f;
            try { f = read(in); } catch (EOFException e) { return -1; }
            switch (f.op) {
                case PING: send(out, PONG, f.data, rnd); break;
                case PONG: break;
                case CLOSE: {
                    int code = f.data.length >= 2 ? (f.data[0] & 255) << 8 | (f.data[1] & 255) : 1005;
                    try { send(out, CLOSE, f.data.length >= 2 ? new byte[] {f.data[0], f.data[1]} : new byte[0], rnd); } catch (IOException ignored) {}
                    return code;
                }
                case TEXT: case BIN: case CONT: {
                    if (f.op == CONT) { if (part == null) throw new IOException("unexpected continuation"); }
                    else { if (part != null) throw new IOException("interleaved message"); part = new ByteArrayOutputStream(); partText = f.op == TEXT; }
                    if (part.size() + f.data.length > MAX) throw new IOException("message too large");
                    part.write(f.data, 0, f.data.length);
                    if (f.fin) {
                        byte[] all = part.toByteArray();
                        part = null;
                        if (partText) h.text(new String(all, StandardCharsets.UTF_8));
                    }
                    break;
                }
                default: throw new IOException("opcode " + f.op);
            }
        }
    }

    // ------------------------------------------------------------------ self-test
    private static byte[] hex(String s) {
        s = s.replace(" ", "");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    private static byte[] text(int n) {
        byte[] d = new byte[n];
        for (int i = 0; i < n; i++) d[i] = (byte) ('a' + i % 26);
        return d;
    }

    public static void main(String[] a) throws Exception {
        // RFC 6455 vectors
        assert accept("dGhlIHNhbXBsZSBub25jZQ==").equals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=");
        assert hex(frame(TEXT, "Hello".getBytes(), null)).equals("810548656c6c6f");
        assert hex(frame(TEXT, "Hello".getBytes(), hex("37fa213d"))).equals("818537fa213d7f9f4d5158");
        assert b64("Man".getBytes()).equals("TWFu") && b64("Ma".getBytes()).equals("TWE=") && b64("M".getBytes()).equals("TQ==") && b64(new byte[0]).isEmpty();

        // lengths: 7 bit, 16 bit and 64 bit headers, masked and unmasked, round trip
        int[] sizes = {0, 1, 125, 126, 127, 65535, 65536, 70000};
        int[] header = {2, 2, 2, 4, 4, 4, 10, 10};
        Random rnd = new Random(7);
        for (int k = 0; k < sizes.length; k++) {
            byte[] d = text(sizes[k]);
            byte[] plain = frame(BIN, d, null);
            assert plain.length == header[k] + d.length : "header " + sizes[k];
            byte[] mask = {1, 2, 3, (byte) 0xFF};
            byte[] m = frame(BIN, d, mask);
            assert m.length == header[k] + 4 + d.length;
            assert (m[1] & 0x80) != 0 && (plain[1] & 0x80) == 0;
            Frame x = read(new ByteArrayInputStream(plain)), y = read(new ByteArrayInputStream(m));
            assert x.fin && y.fin && x.op == BIN && java.util.Arrays.equals(x.data, d) && java.util.Arrays.equals(y.data, d) : "round " + sizes[k];
        }
        assert (frame(BIN, text(125), null)[1] & 127) == 125 && (frame(BIN, text(126), null)[1] & 127) == 126 && (frame(BIN, text(65536), null)[1] & 127) == 127;
        // a 64-bit length with the top bit set, or above the cap, is refused
        byte[] bad = hex("827f8000000000000001");
        try { read(new ByteArrayInputStream(bad)); assert false; } catch (IOException expected) {}
        try { read(new ByteArrayInputStream(hex("827f0000000010000000"))); assert false; } catch (IOException expected) {}
        // control frames: no fragments, at most 125 bytes; reserved bits are refused
        try { read(new ByteArrayInputStream(hex("097e007e"))); assert false; } catch (IOException expected) {}
        try { read(new ByteArrayInputStream(hex("c10100"))); assert false; } catch (IOException expected) {}
        // cut off in the middle of a frame
        try { read(new ByteArrayInputStream(hex("810548656c"))); assert false; } catch (EOFException expected) {}

        // pump: fragments, ping -> pong with the same payload, pong ignored, close echoed
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(new byte[] {0x01, 0x03, 'H', 'e', 'l'});                  // text, not final
        wire.write(frame(PING, "pp".getBytes(), null));                       // control frame between the fragments
        wire.write(new byte[] {(byte) 0x80, 0x02, 'l', 'o'});                // continuation, final
        wire.write(frame(PONG, new byte[0], null));
        wire.write(frame(BIN, new byte[] {1, 2}, null));                      // binary: ignored
        byte[] umlaut = "Grüße €".getBytes(StandardCharsets.UTF_8);
        wire.write(frame(TEXT, umlaut, null));
        wire.write(frame(CLOSE, hex("03e8") , null));
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        final java.util.List<String> got = new java.util.ArrayList<>();
        int code = pump(new ByteArrayInputStream(wire.toByteArray()), sent, got::add, rnd);
        assert code == 1000 : code;
        assert got.size() == 2 && got.get(0).equals("Hello") && got.get(1).equals("Grüße €") : got;
        ByteArrayInputStream back = new ByteArrayInputStream(sent.toByteArray());
        Frame pong = read(back), close = read(back);
        assert pong.op == PONG && new String(pong.data).equals("pp") : "pong";
        assert close.op == CLOSE && hex(close.data).equals("03e8") : "close echo";
        byte[] first = sent.toByteArray();
        assert (first[1] & 0x80) != 0 : "client frames are masked";
        // close without code, and a stream that just ends
        sent.reset();
        assert pump(new ByteArrayInputStream(frame(CLOSE, new byte[0], null)), sent, got::add, rnd) == 1005;
        assert pump(new ByteArrayInputStream(new byte[0]), sent, got::add, rnd) == -1;
        // protocol errors
        try { pump(new ByteArrayInputStream(new byte[] {(byte) 0x80, 0x01, 'x'}), sent, got::add, rnd); assert false; } catch (IOException expected) {}
        try { pump(new ByteArrayInputStream(hex("0101 41 0101 41")), sent, got::add, rnd); assert false; } catch (IOException expected) {}

        // handshake answer
        String key = "dGhlIHNhbXBsZSBub25jZQ==";
        String ok = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nsec-websocket-accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n";
        ByteArrayInputStream hs = new ByteArrayInputStream((ok + "XYZ").getBytes(StandardCharsets.ISO_8859_1));
        readUpgrade(hs, key);
        assert hs.read() == 'X' : "frames behind the header must stay unread";
        try { readUpgrade(new ByteArrayInputStream(ok.replace("101", "200").getBytes()), key); assert false; } catch (IOException expected) {}
        try { readUpgrade(new ByteArrayInputStream(ok.replace("s3pP", "xxxx").getBytes()), key); assert false; } catch (IOException expected) {}
        assert request("h:8096", "/socket?x=1", key).startsWith("GET /socket?x=1 HTTP/1.1\r\nHost: h:8096\r\nUpgrade: websocket\r\n");
        assert newKey(rnd).length() == 24;
        System.out.println("RemoteWs: OK");
    }
}
