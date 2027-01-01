package de.firefree.player;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.util.Log;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Everything the player asks of Jellyfin: item details, PlaybackInfo with the device's own DeviceProfile (direct play or HLS
 * transcode), session reports, played mark, subtitle text, next episode. All calls block: never call from the UI thread.
 * Own small HTTP helper (longer timeouts than Jf.http: PlaybackInfo can take a while while the server probes a file).
 */
final class Playback {
    static final String TAG = "ffplay";

    static final class Stream {
        int index, channels, height, width;
        long bitrate;
        float fps;
        String type, codec, lang, title, display, range, profile;
        String path; // a downloaded subtitle file (offline), else null
        boolean isDefault, external, text, forced;
    }

    static final class Chapter {
        long ticks;
        String name, tag;
        int index;
    }

    /** What to play and how. */
    static final class Plan {
        String url, playSessionId, mediaSourceId, reasons;
        boolean direct, local, ahead; // ahead: its start lies in the cache of Ahead; local: a downloaded file (no transcode, reports only when online)
        String container = "", tcVideo = "", tcAudio = ""; // tc*: codecs of the transcode (from the TranscodingUrl)
        long bitrate, tcBitrate;
        Stream video;
        long runTicks, baseTicks; // baseTicks: the transcode starts here, the player clock starts at 0
        int defaultAudio = -1, sourceHeight, burnt = -1; // burnt: the subtitle track the server draws into this picture
        final List<Stream> audio = new ArrayList<>(), subs = new ArrayList<>();
    }

    static final class Opts {
        boolean allowDirect = true;
        long maxBitrate = 80_000_000L;
        int audioIndex = -1, subtitleIndex = -1; // audio: -1 = server default; subtitles: -1 = none (always sent)
        boolean audioKeepsDirect; // audioIndex is only a default from the settings: direct play stays allowed (the player picks the track)
        boolean exo; // the DeviceProfile for ExoPlayer (MKV with Dolby audio, AV1, VP9 in mp4) instead of the MediaPlayer one
        int capW, capH; // screen size: a transcode that encodes the video anyway is not made bigger than this
    }

    /** Item data the OSD needs. */
    static final class Info {
        String title, sub, seriesId, seasonId, overview = "";
        long runTicks, posTicks; // posTicks: the saved resume position on the server
        Trick trick; // trickplay thumbnails (Jellyfin 10.9+), null if the server has none
        boolean episode, film;
        boolean blocked; // child mode: the title is above the limit
        boolean failed; // placeholder after a failed request: the player asks again later
        final List<Chapter> chapters = new ArrayList<>();
        final List<Stream> audio = new ArrayList<>(), subs = new ArrayList<>(); // from the item, for the default tracks of the settings
    }

    /** One trickplay resolution: thumbnails of width x height in tile sheets of tileW x tileH, one every `interval` ms. */
    static final class Trick {
        int width, height, tileW, tileH, count, interval;
    }

    private final Jf jf;
    private final DeviceProfile.Caps caps;
    private static volatile DeviceProfile.Caps capsCache; // the codec list does not change while the process lives

    Playback(Jf jf) {
        this.jf = jf;
        DeviceProfile.Caps c = capsCache;
        if (c == null) {
            c = deviceCaps();
            capsCache = c;
            Log.i(TAG, "caps video=" + names(c.video) + (c.dolbyVision ? ",dolby-vision" : "") + " audio=" + c.audio + " channels=" + c.maxChannels);
        }
        caps = c;
    }

    private static String names(List<DeviceProfile.Video> l) {
        StringBuilder b = new StringBuilder();
        for (DeviceProfile.Video v : l) b.append(b.length() > 0 ? "," : "").append(v.codec).append(':').append(v.maxW).append('x').append(v.maxH);
        return b.toString();
    }

    // ---- what this device can decode
    static DeviceProfile.Caps deviceCaps() {
        DeviceProfile.Caps caps = new DeviceProfile.Caps();
        Map<String, int[]> video = new LinkedHashMap<>(); // codec -> {maxW, maxH, levelMask, profileMask}
        try {
            for (MediaCodecInfo ci : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (ci.isEncoder()) continue;
                String n = ci.getName().toLowerCase(java.util.Locale.ROOT);
                boolean soft = n.startsWith("omx.google.") || n.startsWith("c2.android.");
                for (String type : ci.getSupportedTypes()) {
                    if (type.equalsIgnoreCase("video/dolby-vision") && !soft) caps.dolbyVision = true;
                    String codec = DeviceProfile.codecName(type);
                    if (codec == null) continue;
                    try {
                        MediaCodecInfo.CodecCapabilities cc = ci.getCapabilitiesForType(type);
                        if (type.startsWith("video/")) {
                            if (soft) continue; // software decoders are too slow to count
                            MediaCodecInfo.VideoCapabilities vc = cc.getVideoCapabilities();
                            int[] m = video.get(codec);
                            if (m == null) { m = new int[4]; video.put(codec, m); }
                            m[0] = Math.max(m[0], vc.getSupportedWidths().getUpper());
                            m[1] = Math.max(m[1], vc.getSupportedHeights().getUpper());
                            for (MediaCodecInfo.CodecProfileLevel pl : cc.profileLevels) {
                                m[2] = Math.max(m[2], pl.level);
                                m[3] |= pl.profile;
                            }
                        } else {
                            caps.audio.add(codec);
                            caps.maxChannels = Math.max(caps.maxChannels, cc.getAudioCapabilities().getMaxInputChannelCount());
                        }
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "MediaCodecList: " + e);
        }
        // No decoder for DTS / TrueHD here, but the TV or soundbar may take the bitstream over HDMI (ExoPlayer passes it through).
        if (android.os.Build.VERSION.SDK_INT >= 29) try {
            android.media.AudioAttributes aa = new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build();
            int[][] enc = {{android.media.AudioFormat.ENCODING_DTS, 0}, {android.media.AudioFormat.ENCODING_DOLBY_TRUEHD, 1}};
            for (int[] e : enc) {
                android.media.AudioFormat f = new android.media.AudioFormat.Builder().setEncoding(e[0]).setSampleRate(48000)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_5POINT1).build();
                if (android.media.AudioTrack.isDirectPlaybackSupported(f, aa)) { caps.audio.add(e[1] == 0 ? "dts" : "truehd"); caps.maxChannels = Math.max(caps.maxChannels, 6); }
            }
        } catch (Exception e) {
            Log.w(TAG, "passthrough: " + e);
        }
        for (Map.Entry<String, int[]> e : video.entrySet()) {
            int[] m = e.getValue();
            caps.video.add(new DeviceProfile.Video(e.getKey(), m[0], m[1], m[2], m[3]));
        }
        return caps;
    }

    // ---- HTTP
    String call(String method, String path, String body, int readMs) throws Exception {
        return jf.http(method, path, body, readMs); // longer read timeouts than the default: PlaybackInfo can take a while while the server probes a file
    }

    // ---- item + plan
    Info info(String id) throws Exception {
        JSONObject o = new JSONObject(call("GET", "/Items/" + id + "?userId=" + jf.user(), null, 10_000));
        Info i = new Info();
        Jf.Item it = Jf.item(o);
        i.runTicks = it.runTicks;
        i.blocked = RatingFilter.max < RatingFilter.ALL && RatingFilter.filter(java.util.Collections.singletonList(it)).isEmpty();
        i.posTicks = it.posTicks;
        i.seriesId = it.seriesId;
        i.seasonId = it.seasonId;
        i.overview = it.overview == null ? "" : it.overview;
        i.trick = trick(o.optJSONObject("Trickplay"));
        Log.i(TAG, "trickplay " + (o.has("Trickplay") ? i.trick != null ? i.trick.width + " px, " + i.trick.count + " pictures" : "field empty" : "field missing"));
        i.episode = it.isEpisode();
        i.film = "Movie".equals(it.type);
        if (i.episode) {
            i.title = it.series != null && !it.series.isEmpty() ? it.series : it.name;
            i.sub = it.episodeLabel(":") + " - " + it.name;
        } else {
            i.title = it.name;
            i.sub = "";
        }
        JSONArray ch = o.optJSONArray("Chapters");
        for (int k = 0; ch != null && k < ch.length(); k++) {
            JSONObject c = ch.getJSONObject(k);
            Chapter x = new Chapter();
            x.ticks = c.optLong("StartPositionTicks");
            x.name = c.optString("Name", "");
            x.tag = c.optString("ImageTag", null);
            x.index = k;
            if (x.name.isEmpty()) x.name = "Kapitel " + (k + 1);
            Chapter last = i.chapters.isEmpty() ? null : i.chapters.get(i.chapters.size() - 1);
            if (last == null || PlayerLogic.newChapter(last.name, last.ticks, x.name, x.ticks)) i.chapters.add(x);
        }
        JSONArray st = o.optJSONArray("MediaStreams");
        for (int k = 0; st != null && k < st.length(); k++) {
            Stream x = stream(st.getJSONObject(k));
            if (x.type.equals("Audio")) i.audio.add(x);
            else if (x.type.equals("Subtitle")) i.subs.add(x);
        }
        return i;
    }

    /** Trickplay field {mediaSourceId: {width: {...}}}: the first source, the width closest above 320 px. */
    static Trick trick(JSONObject t) {
        if (t == null) return null;
        java.util.Iterator<String> ks = t.keys();
        if (!ks.hasNext()) return null;
        JSONObject bySize = t.optJSONObject(ks.next());
        if (bySize == null || bySize.length() == 0) return null;
        List<String> names = new ArrayList<>();
        for (java.util.Iterator<String> w = bySize.keys(); w.hasNext(); ) names.add(w.next());
        int[] ws = new int[names.size()];
        for (int k = 0; k < ws.length; k++) try { ws[k] = Integer.parseInt(names.get(k)); } catch (NumberFormatException e) { ws[k] = -1; }
        int pick = PlayerLogic.pickTrickWidth(ws, 320);
        JSONObject o = pick > 0 ? bySize.optJSONObject(String.valueOf(pick)) : null;
        if (o == null) return null;
        Trick x = new Trick();
        x.width = o.optInt("Width", pick); x.height = o.optInt("Height");
        x.tileW = o.optInt("TileWidth"); x.tileH = o.optInt("TileHeight");
        x.count = o.optInt("ThumbnailCount"); x.interval = o.optInt("Interval");
        return x.height > 0 && x.tileW > 0 && x.tileH > 0 && x.count > 0 && x.interval > 0 ? x : null;
    }

    /** One trickplay tile sheet (JPEG bytes); needs the auth header. Worker thread. */
    byte[] trickTile(String itemId, String mediaSourceId, int width, int index) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(jf.server() + "/Videos/" + itemId + "/Trickplay/" + width + "/" + index + ".jpg"
                + (mediaSourceId != null ? "?MediaSourceId=" + mediaSourceId : "")).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(4000);
        c.setReadTimeout(10_000);
        c.setRequestProperty("Authorization", jf.auth());
        try {
            int code = c.getResponseCode();
            if (code >= 300) throw new Exception("HTTP " + code);
            try (java.io.InputStream in = c.getInputStream()) { return Jf.readAll(in); }
        } finally { c.disconnect(); }
    }

    /** True if the device has a decoder for this audio codec (Jellyfin name, e.g. "ac3", "dts"). */
    boolean decodesAudio(String codec) {
        if (codec == null || codec.isEmpty()) return true;
        String c = codec.toLowerCase(java.util.Locale.ROOT);
        for (String a : caps.audio) if (a.equalsIgnoreCase(c) || c.startsWith(a.toLowerCase(java.util.Locale.ROOT))) return true;
        return false;
    }

    /** Seasons of a series (episode panel). */
    List<Jf.Item> seasons(String seriesId) throws Exception {
        return Jf.seasonList(call("GET", "/Shows/" + seriesId + "/Seasons?userId=" + jf.user() + "&IsMissing=false&Fields=UserData&EnableImageTypes=Primary&ImageTypeLimit=1", null, 10_000));
    }

    /** Episodes of one season with overview and watched state (episode panel). */
    List<Jf.Item> episodes(String seriesId, String seasonId) throws Exception {
        return Jf.parse(call("GET", "/Shows/" + seriesId + "/Episodes?userId=" + jf.user() + "&IsMissing=false&SeasonId=" + seasonId
                + "&Fields=Overview,UserData&EnableImageTypes=Primary,Thumb&ImageTypeLimit=1", null, 15_000));
    }

    /** A downloaded file: played as it is, the item's own tracks. */
    static Plan local(java.io.File f, String itemId, Info i) {
        Plan p = new Plan();
        p.direct = true;
        p.local = true;
        p.url = f.getAbsolutePath();
        p.mediaSourceId = itemId;
        p.playSessionId = "";
        p.reasons = "";
        if (i != null) { p.runTicks = i.runTicks; p.audio.addAll(i.audio); p.subs.addAll(i.subs); }
        return p;
    }

    private static Stream stream(JSONObject m) {
        Stream x = new Stream();
        x.index = m.optInt("Index");
        x.type = m.optString("Type");
        x.codec = m.optString("Codec", "").toLowerCase(java.util.Locale.ROOT);
        x.lang = m.optString("Language", null);
        x.title = m.optString("Title", null);
        x.display = m.optString("DisplayTitle", null);
        x.isDefault = m.optBoolean("IsDefault");
        x.external = m.optBoolean("IsExternal");
        x.forced = m.optBoolean("IsForced") || x.title != null && x.title.toLowerCase(java.util.Locale.ROOT).contains("forced");
        x.channels = m.optInt("Channels");
        x.height = m.optInt("Height");
        x.width = m.optInt("Width");
        x.bitrate = m.optLong("BitRate");
        x.fps = (float) m.optDouble("RealFrameRate", m.optDouble("AverageFrameRate", 0));
        x.range = m.optString("VideoRangeType", m.optString("VideoRange", ""));
        x.profile = m.optString("Profile", "");
        x.text = m.optBoolean("IsTextSubtitleStream");
        return x;
    }

    /** Asks the server how to play `id` from startTicks. Logs the decision (tag ffplay) without any URL or token. */
    Plan open(String id, long startTicks, Opts o) throws Exception {
        JSONObject body = new JSONObject()
                .put("UserId", jf.user())
                .put("StartTimeTicks", startTicks)
                .put("MaxStreamingBitrate", o.maxBitrate)
                .put("EnableDirectPlay", o.allowDirect && (o.audioIndex < 0 || o.audioKeepsDirect) && o.subtitleIndex < 0)
                .put("EnableDirectStream", false) // the server-side remux (stream.mkv) once restarted Jellyfin: direct play or HLS only
                .put("EnableTranscoding", true)
                .put("AllowVideoStreamCopy", true)
                .put("AllowAudioStreamCopy", true)
                .put("AutoOpenLiveStream", false)
                .put("DeviceProfile", new JSONObject(DeviceProfile.build(caps, o.maxBitrate, o.exo)));
        for (Map.Entry<String, Object> e : PlayerLogic.trackChoice(id, o.audioIndex, o.subtitleIndex).entrySet()) body.put(e.getKey(), e.getValue());
        JSONObject r = new JSONObject(call("POST", "/Items/" + id + "/PlaybackInfo?userId=" + jf.user(), body.toString(), 30_000));
        JSONArray ms = r.optJSONArray("MediaSources");
        if (ms == null || ms.length() == 0) throw new Exception(r.optString("ErrorCode", "keine Quelle"));
        JSONObject s = ms.getJSONObject(0);
        Plan p = new Plan();
        p.playSessionId = r.optString("PlaySessionId", "");
        p.mediaSourceId = s.optString("Id", id);
        p.runTicks = s.optLong("RunTimeTicks");
        p.defaultAudio = s.optInt("DefaultAudioStreamIndex", -1);
        JSONArray st = s.optJSONArray("MediaStreams");
        for (int k = 0; st != null && k < st.length(); k++) {
            Stream x = stream(st.getJSONObject(k));
            if (x.type.equals("Audio")) p.audio.add(x);
            else if (x.type.equals("Subtitle")) p.subs.add(x);
            else if (x.type.equals("Video") && p.sourceHeight == 0) { p.sourceHeight = x.height; p.video = x; }
        }
        p.container = s.optString("Container", "");
        p.bitrate = s.optLong("Bitrate");
        String turl = s.optString("TranscodingUrl", "");
        if (o.allowDirect && s.optBoolean("SupportsDirectPlay") && (o.audioIndex < 0 || o.audioKeepsDirect) && o.subtitleIndex < 0) {
            p.direct = true;
            p.url = jf.server() + "/Videos/" + id + "/stream?static=true&MediaSourceId=" + p.mediaSourceId + "&PlaySessionId=" + p.playSessionId;
            p.reasons = "";
            Log.i(TAG, "direct play: the device decodes this file as it is (" + p.container + ", audio " + audioCodecs(p) + ")");
        } else if (!turl.isEmpty()) {
            p.url = jf.server() + (turl.startsWith("/") ? "" : "/") + turl; // used as the server sends it: segment requests may not carry our header
            // The HLS timeline only starts at startTicks when the URL really says so; otherwise it runs from 0 and the caller seeks.
            boolean carries = turl.toLowerCase(java.util.Locale.ROOT).contains("starttimeticks=");
            p.baseTicks = carries ? startTicks : 0;
            p.reasons = reasons(s, turl);
            p.tcVideo = PlayerLogic.query(turl, "VideoCodec");
            p.tcAudio = PlayerLogic.query(turl, "AudioCodec");
            p.burnt = PlayerLogic.burnt(turl);
            try { p.tcBitrate = Long.parseLong(PlayerLogic.query(turl, "VideoBitrate")); } catch (NumberFormatException ignored) {}
            boolean encodes = PlayerLogic.videoReencoded(p.reasons) || p.burnt >= 0; // burnt-in subtitles always encode
            if (encodes) p.url = PlayerLogic.capSize(p.url, o.capW, o.capH); // no 4K encode for a 1080p screen: cheaper for the server, smaller stream
            Log.i(TAG, "transcode (hls): " + (o.allowDirect ? "" : "direct play off, ") + (p.reasons.isEmpty() ? "no reason given" : p.reasons)
                    + (o.audioIndex >= 0 ? ", audio track chosen (server url " + (turl.contains("AudioStreamIndex=" + o.audioIndex) ? "has it" : "IGNORES it") + ")" : "") + (p.burnt >= 0 ? ", subtitles burnt in" : "")
                    + (carries ? ", stream starts at the resume point" : startTicks > 0 ? ", stream starts at 0, resume by seek" : ""));
        } else {
            throw new Exception(s.optBoolean("SupportsDirectPlay") ? "Direktwiedergabe ist abgeschaltet" : r.optString("ErrorCode", "Server findet kein passendes Format"));
        }
        return p;
    }

    /** Transcode reasons: the field on the source if the server sends it, else the TranscodeReasons query parameter (no secrets in it). */
    private static String reasons(JSONObject s, String url) {
        JSONArray a = s.optJSONArray("TranscodeReasons");
        if (a != null && a.length() > 0) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < a.length(); i++) b.append(i > 0 ? "," : "").append(a.optString(i));
            return b.toString();
        }
        int i = url.indexOf("TranscodeReasons=");
        if (i < 0) return "";
        int e = url.indexOf('&', i);
        return url.substring(i + 17, e < 0 ? url.length() : e);
    }

    // ---- reports (the caller runs these on one single-thread executor, so they arrive in order)
    private boolean report(String path, String id, Plan p, long posTicks, boolean paused, String event, int audio, int sub) {
        try {
            JSONObject b = new JSONObject()
                    .put("ItemId", id)
                    .put("MediaSourceId", p.mediaSourceId)
                    .put("PlaySessionId", p.playSessionId)
                    .put("PositionTicks", Math.max(0, posTicks))
                    .put("IsPaused", paused)
                    .put("CanSeek", true)
                    .put("PlayMethod", p.direct ? "DirectPlay" : "Transcode");
            if (event != null) b.put("EventName", event);
            if (audio >= 0) b.put("AudioStreamIndex", audio);
            if (sub >= -1) b.put("SubtitleStreamIndex", sub); // -1 = off: left out, the server keeps the track it remembered for this title
            call("POST", path, b.toString(), 8000);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "report " + path + ": " + e.getMessage());
            return false; // the caller queues the position for later
        }
    }

    boolean started(String id, Plan p, long posTicks, int audio, int sub) { return report("/Sessions/Playing", id, p, posTicks, false, null, audio, sub); }
    boolean progress(String id, Plan p, long posTicks, boolean paused, String event, int audio, int sub) { return report("/Sessions/Playing/Progress", id, p, posTicks, paused, event, audio, sub); }
    /** Ends the server's transcode of a plan that never played, without a Stopped report (that would store position 0 as the resume point). */
    void dropEncoding(Plan p) {
        try { call("DELETE", "/Videos/ActiveEncodings?deviceId=" + jf.deviceId + "&playSessionId=" + p.playSessionId, null, 8000); } catch (Exception ignored) {}
    }

    boolean stopped(String id, Plan p, long posTicks) {
        boolean ok = report("/Sessions/Playing/Stopped", id, p, posTicks, false, null, -1, -2);
        if (ok && jf.ctx != null) ResumeWidget.played(jf.ctx); // the home screen widget shows the new position
        return ok;
    }

    /** A position that waited in ProgressQueue (no session any more): a played item is marked played, else a Stopped report stores the position. Throws on failure. */
    void late(String id, long posTicks, boolean played) throws Exception {
        if (played) { jf.setPlayed(id, true); return; }
        JSONObject b = new JSONObject().put("ItemId", id).put("MediaSourceId", id).put("PositionTicks", Math.max(0, posTicks)).put("PlayMethod", "DirectPlay");
        call("POST", "/Sessions/Playing/Stopped", b.toString(), 8000);
    }

    /** Intro/Recap/Outro/Preview segments (Jellyfin 10.10+). Empty when the server has none or no such endpoint (404). */
    List<PlayerLogic.Segment> segments(String itemId) {
        List<PlayerLogic.Segment> out = new ArrayList<>();
        try {
            String raw;
            try {
                raw = call("GET", "/MediaSegments/" + itemId, null, 10_000);
                if (raw.contains("StartTicks")) jf.prefs.edit().putString("seg_" + itemId, raw).apply();
            } catch (Exception e) { raw = jf.prefs.getString("seg_" + itemId, null); if (raw == null) throw e; }
            JSONArray a = new JSONObject(raw).optJSONArray("Items");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                long st = o.optLong("StartTicks") / PlayerLogic.TICKS_PER_MS, en = o.optLong("EndTicks") / PlayerLogic.TICKS_PER_MS;
                if (en > st) out.add(new PlayerLogic.Segment(o.optString("Type", ""), st, en));
            }
        } catch (Exception e) {
            if (!String.valueOf(e.getMessage()).contains("HTTP 404")) Log.w(TAG, "segments: " + e.getMessage());
        }
        return out;
    }

    /** Subtitle text as SRT (Jellyfin converts text formats such as ASS on the way), parsed. */
    List<PlayerLogic.Cue> subtitle(String itemId, Plan p, int index) throws Exception {
        // 60 s: an embedded track of a big file is extracted by the server first (that alone can take half a minute)
        String txt = call("GET", "/Videos/" + itemId + "/" + p.mediaSourceId + "/Subtitles/" + index + "/0/Stream.srt", null, 60_000);
        return PlayerLogic.parseSrt(txt);
    }

    /** The episode after `itemId` in its series (StartItemId lists the item itself first), or null; throws when the server could not be asked. */
    Jf.Item nextEpisode(String seriesId, String itemId) throws Exception {
        List<Jf.Item> l = Jf.parse(call("GET", "/Shows/" + seriesId + "/Episodes?userId=" + jf.user() + "&IsMissing=false&StartItemId=" + itemId + "&Limit=2", null, 10_000));
        return l.size() > 1 && !l.get(1).id.equals(itemId) ? l.get(1) : null;
    }

    /** The episode before this one, with description and watch state; null = none. */
    JSONObject previousEpisode(String seriesId, String itemId) {
        try {
            JSONArray a = new JSONObject(call("GET", "/Shows/" + seriesId + "/Episodes?userId=" + jf.user() + "&IsMissing=false&AdjacentTo=" + itemId + "&Fields=Overview", null, 10_000)).optJSONArray("Items");
            for (int i = 1; a != null && i < a.length(); i++) if (itemId.equals(a.getJSONObject(i).optString("Id"))) return a.getJSONObject(i - 1);
        } catch (Exception e) { Log.w(TAG, "previous: " + e.getMessage()); }
        return null;
    }

    static final class Remote {
        String id, name, provider, format, lang;
    }

    /** Subtitle search results of the server's providers (one language, ISO 639-2 code); throws if the server cannot search. */
    List<Remote> searchSubtitles(String itemId, String lang) throws Exception {
        JSONArray a = new JSONArray(call("GET", "/Items/" + itemId + "/RemoteSearch/Subtitles/" + lang, null, 30_000));
        List<Remote> out = new ArrayList<>();
        for (int i = 0; i < a.length() && out.size() < 30; i++) {
            JSONObject o = a.getJSONObject(i);
            Remote r = new Remote();
            r.id = o.optString("Id");
            r.name = o.optString("Name", "");
            r.provider = o.optString("ProviderName", "");
            r.format = o.optString("Format", "");
            r.lang = lang;
            if (!r.id.isEmpty()) out.add(r);
        }
        return out;
    }

    void downloadSubtitle(String itemId, String subtitleId) throws Exception {
        call("POST", "/Items/" + itemId + "/RemoteSearch/Subtitles/" + subtitleId, null, 60_000);
    }

    String chapterImage(String itemId, Chapter c) { return chapterImage(itemId, c, 160); }

    String chapterImage(String itemId, Chapter c, int w) {
        return c.tag == null ? null : jf.server() + "/Items/" + itemId + "/Images/Chapter/" + c.index + "?maxWidth=" + w + "&quality=70&tag=" + c.tag;
    }

    private static String audioCodecs(Plan p) {
        StringBuilder b = new StringBuilder();
        for (Stream x : p.audio) b.append(b.length() == 0 ? "" : ",").append(x.codec);
        return b.toString();
    }
}
