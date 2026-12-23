package de.firefree.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Parses what Jellyfin sends over the socket into a small command. Only what the app acts on gets through: unknown message types,
 * unknown commands and malformed values give null. Item ids must be GUIDs; nothing here ever yields a URL or a path.
 * Self-test: `java -ea de.firefree.player.RemoteMsg` (needs org.json on the class path).
 */
final class RemoteMsg {
    private RemoteMsg() {}

    static final int KEEPALIVE = 1, PLAY = 2, STATE = 3, DISPLAY = 4, AUDIO = 5, SUBTITLE = 6, VOL_UP = 7, VOL_DOWN = 8, VOL_SET = 9, KEY = 10, TEXT = 11;
    static final int MAX_IDS = 200;

    static final class Cmd {
        int kind;
        String name = "";          // Playstate command: Stop, Pause, Unpause, PlayPause, NextTrack, PreviousTrack, Seek, Rewind, FastForward
        List<String> ids = new ArrayList<>();
        long ticks;                // Play: StartPositionTicks, Seek: SeekPositionTicks
        int index, startIndex;     // stream index (subtitle -1 = off), Play: StartIndex
        int value;                 // KeepAlive seconds, SetVolume percent, KEY: Android key code
    }

    /** 32 hex digits (Jellyfin writes ids like that) or the dashed form 8-4-4-4-12. */
    static boolean validId(String s) {
        if (s == null) return false;
        if (s.length() == 32) return hexOnly(s, 0, 32);
        return s.length() == 36 && s.charAt(8) == '-' && s.charAt(13) == '-' && s.charAt(18) == '-' && s.charAt(23) == '-'
                && hexOnly(s, 0, 8) && hexOnly(s, 9, 13) && hexOnly(s, 14, 18) && hexOnly(s, 19, 23) && hexOnly(s, 24, 36);
    }

    private static boolean hexOnly(String s, int from, int to) {
        for (int i = from; i < to; i++) if (Character.digit(s.charAt(i), 16) < 0 || s.charAt(i) > 'f') return false;
        return true;
    }

    /** Id without dashes in lower case: the form the server routes accept either way, and one spelling for comparisons. */
    static String plain(String id) { return id.replace("-", "").toLowerCase(Locale.ROOT); }

    private static int intOf(Object o, int def) {
        try { return o instanceof Number ? ((Number) o).intValue() : Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }

    private static long longOf(Object o, long def) {
        try { return o instanceof Number ? ((Number) o).longValue() : Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }

    /** Arrow pad of a remote: command names and the key each one presses. */
    static final String[] KEYS = {"MoveUp", "MoveDown", "MoveLeft", "MoveRight", "Select", "Back"};
    private static final int[] CODES = {19, 20, 21, 22, 23, 4}; // KeyEvent.KEYCODE_DPAD_UP … DPAD_CENTER, KEYCODE_BACK

    static Cmd parse(String json) {
        try {
            JSONObject m = new JSONObject(json);
            String type = m.optString("MessageType", "");
            Object dataObj = m.opt("Data");
            JSONObject d = dataObj instanceof JSONObject ? (JSONObject) dataObj : new JSONObject();
            Cmd c = new Cmd();
            switch (type) {
                case "ForceKeepAlive":
                    c.kind = KEEPALIVE;
                    c.value = intOf(dataObj, 60);
                    if (c.value < 5 || c.value > 600) c.value = 60;
                    return c;
                case "Play": {
                    if (!"PlayNow".equals(d.optString("PlayCommand", "PlayNow"))) return null;
                    c.kind = PLAY;
                    JSONArray a = d.optJSONArray("ItemIds");
                    for (int i = 0; a != null && i < a.length() && c.ids.size() < MAX_IDS; i++) {
                        String id = a.optString(i, "");
                        if (validId(id)) c.ids.add(plain(id));
                    }
                    if (c.ids.isEmpty()) return null;
                    c.ticks = Math.max(0, longOf(d.opt("StartPositionTicks"), 0));
                    c.startIndex = Math.max(0, intOf(d.opt("StartIndex"), 0));
                    if (c.startIndex >= c.ids.size()) c.startIndex = 0;
                    return c;
                }
                case "Playstate": {
                    String n = d.optString("Command", "");
                    switch (n) {
                        case "Stop": case "Pause": case "Unpause": case "PlayPause": case "NextTrack": case "PreviousTrack": case "Rewind": case "FastForward": break;
                        case "Seek":
                            c.ticks = longOf(d.opt("SeekPositionTicks"), -1);
                            if (c.ticks < 0) return null;
                            break;
                        default: return null;
                    }
                    c.kind = STATE;
                    c.name = n;
                    return c;
                }
                case "GeneralCommand": {
                    String n = d.optString("Name", "");
                    JSONObject args = d.optJSONObject("Arguments");
                    if (args == null) args = new JSONObject();
                    switch (n) {
                        case "DisplayContent": {
                            String id = args.optString("ItemId", "");
                            if (!validId(id)) return null;
                            c.kind = DISPLAY;
                            c.ids.add(plain(id));
                            return c;
                        }
                        case "SetAudioStreamIndex": case "SetSubtitleStreamIndex": {
                            int i = intOf(args.opt("Index"), Integer.MIN_VALUE);
                            if (i == Integer.MIN_VALUE || i < -1 || i > 1000 || (i < 0 && n.equals("SetAudioStreamIndex"))) return null;
                            c.kind = n.equals("SetAudioStreamIndex") ? AUDIO : SUBTITLE;
                            c.index = i;
                            return c;
                        }
                        case "MoveUp": case "MoveDown": case "MoveLeft": case "MoveRight": case "Select": case "Back":
                            c.kind = KEY;
                            c.value = CODES[java.util.Arrays.asList(KEYS).indexOf(n)];
                            return c;
                        case "SendString": {
                            String t = args.optString("String").replaceAll("\\p{Cntrl}", " ").trim();
                            if (t.isEmpty() || t.length() > 200) return null;
                            c.kind = TEXT;
                            c.name = t;
                            return c;
                        }
                        case "VolumeUp": c.kind = VOL_UP; return c;
                        case "VolumeDown": c.kind = VOL_DOWN; return c;
                        case "SetVolume": {
                            int v = intOf(args.opt("Volume"), -1);
                            if (v < 0 || v > 100) return null;
                            c.kind = VOL_SET;
                            c.value = v;
                            return c;
                        }
                        default: return null;
                    }
                }
                default: return null;
            }
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ self-test
    public static void main(String[] args) {
        String g = "0123456789abcdef0123456789ABCDEF";
        assert validId(g) && validId("01234567-89ab-cdef-0123-456789abcdef") && plain("01234567-89AB-cdef-0123-456789abcdef").equals("0123456789abcdef0123456789abcdef");
        assert !validId(null) && !validId("") && !validId(g + "0") && !validId("0123456789abcdef0123456789abcdeg") && !validId("../../etc/passwd")
                && !validId("http://evil.example/x") && !validId("01234567-89ab-cdef-0123-456789abcde") && !validId("0123456789abcdef0123456789abcde٣");
        assert !validId("01234567_89ab_cdef_0123_456789abcdef");

        Cmd c = parse("{\"MessageType\":\"ForceKeepAlive\",\"Data\":60}");
        assert c != null && c.kind == KEEPALIVE && c.value == 60;
        assert parse("{\"MessageType\":\"ForceKeepAlive\",\"Data\":1}").value == 60;

        c = parse("{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[\"" + g + "\",\"x/../y\",\"01234567-89ab-cdef-0123-456789abcdef\"],\"StartPositionTicks\":123456,\"PlayCommand\":\"PlayNow\",\"StartIndex\":1}}");
        assert c != null && c.kind == PLAY && c.ids.size() == 2 && c.ids.get(0).equals(g.toLowerCase(Locale.ROOT)) && c.ticks == 123456 && c.startIndex == 1;
        assert parse("{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[\"http://x\"],\"PlayCommand\":\"PlayNow\"}}") == null;
        assert parse("{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[\"" + g + "\"],\"PlayCommand\":\"PlayLast\"}}") == null;
        assert parse("{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[]}}") == null;
        c = parse("{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[\"" + g + "\"],\"StartPositionTicks\":-5,\"StartIndex\":9}}");
        assert c.ticks == 0 && c.startIndex == 0;
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 500; i++) many.append(i > 0 ? "," : "").append('"').append(g).append('"');
        assert parse("{\"MessageType\":\"Play\",\"Data\":{\"ItemIds\":[" + many + "]}}").ids.size() == MAX_IDS;

        for (String n : new String[] {"Stop", "Pause", "Unpause", "PlayPause", "NextTrack", "PreviousTrack", "Rewind", "FastForward"}) {
            c = parse("{\"MessageType\":\"Playstate\",\"Data\":{\"Command\":\"" + n + "\"}}");
            assert c != null && c.kind == STATE && c.name.equals(n) : n;
        }
        c = parse("{\"MessageType\":\"Playstate\",\"Data\":{\"Command\":\"Seek\",\"SeekPositionTicks\":6000000000}}");
        assert c.kind == STATE && c.name.equals("Seek") && c.ticks == 6000000000L;
        assert parse("{\"MessageType\":\"Playstate\",\"Data\":{\"Command\":\"Seek\"}}") == null;
        assert parse("{\"MessageType\":\"Playstate\",\"Data\":{\"Command\":\"Format\"}}") == null;

        c = parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"DisplayContent\",\"Arguments\":{\"ItemId\":\"" + g + "\",\"ItemType\":\"Movie\"}}}");
        assert c.kind == DISPLAY && c.ids.get(0).equals(g.toLowerCase(Locale.ROOT));
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"DisplayContent\",\"Arguments\":{\"ItemId\":\"https://evil.example\"}}}") == null;
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"DisplayContent\"}}") == null;
        c = parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SetAudioStreamIndex\",\"Arguments\":{\"Index\":\"3\"}}}");
        assert c.kind == AUDIO && c.index == 3;
        c = parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SetSubtitleStreamIndex\",\"Arguments\":{\"Index\":\"-1\"}}}");
        assert c.kind == SUBTITLE && c.index == -1;
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SetAudioStreamIndex\",\"Arguments\":{\"Index\":\"-1\"}}}") == null;
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SetAudioStreamIndex\",\"Arguments\":{\"Index\":\"abc\"}}}") == null;
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"VolumeUp\"}}").kind == VOL_UP;
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"VolumeDown\"}}").kind == VOL_DOWN;
        c = parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"Back\"}}");
        assert c.kind == KEY && c.value == 4 && KEYS.length == CODES.length;
        c = parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SetVolume\",\"Arguments\":{\"Volume\":\"40\"}}}");
        assert c.kind == VOL_SET && c.value == 40;
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SetVolume\",\"Arguments\":{\"Volume\":\"400\"}}}") == null;
        c = parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SendString\",\"Arguments\":{\"String\":\" Star\\nTrek \"}}}");
        assert c.kind == TEXT && c.name.equals("Star Trek");
        assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"SendString\",\"Arguments\":{\"String\":\"" + "x".repeat(201) + "\"}}}") == null;
        for (String n : new String[] {"GoHome", "SendString", "DisplayMessage", "TakeScreenshot", "PlayMediaSource", "SetRepeatMode"})
            assert parse("{\"MessageType\":\"GeneralCommand\",\"Data\":{\"Name\":\"" + n + "\"}}") == null : n;

        for (String s : new String[] {"", "x", "[]", "{}", "null", "{\"MessageType\":\"Sessions\",\"Data\":[]}", "{\"MessageType\":\"UserDataChanged\"}",
                "{\"MessageType\":\"Play\"}", "{\"MessageType\":\"KeepAlive\"}", "{\"MessageType\":1}", "{\"MessageType\":\"Play\",\"Data\":\"x\"}",
                "{\"MessageType\":\"Playstate\",\"Data\":[1]}"})
            assert parse(s) == null : s;
        System.out.println("RemoteMsg: OK");
    }
}
