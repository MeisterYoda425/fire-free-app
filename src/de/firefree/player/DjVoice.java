package de.firefree.player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The DJ's voice. A sentence becomes a sound file first: by a Gemini speech model with the user's key, else by the device's German
 * voice. Both are played the same way, so the music is turned down and the light moves alike. Never asks for the audio focus:
 * that would pause our own music.
 */
final class DjVoice {
    static final class Clip {
        final File file;
        final float[] levels; // loudness per AudioLogic.LEVEL_MS
        String by = "gemini (kept)"; // for the log
        Clip(File f, float[] l) { file = f; levels = l; }
        String said; // what is heard in it, when that is not simply the text of the talk
        int ms() { return levels.length * AudioLogic.LEVEL_MS; }
    }

    /** Which voice speaks: OWN = the user's own service, free and the usual one where it can speak, else an index into SOUNDS (Gemini, all female, the first low and calm). */
    private static final String SOUND = "djSound2", OLD = "djSound";
    private static final int OWN = -1;
    static final String[] SOUNDS = {"Laomedeia", "Pulcherrima", "Gacrux", "Despina", "Kore", "Sulafat"}, SOUND_NAMES = {"Tief und sanft", "Femme fatale", "Tief und rauchig", "Samtig", "Klar und fest", "Warm"};
    private static final String STYLE = "confident, charismatic radio host, clear full voice, slightly low pitch, lively and upbeat pace, a little playful";
    private static final String[] MODELS = {"gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts"}; // the quicker one first
    private static final int KEEP = 40;
    static final int MAX_SOUND = 8 << 20; // 600 characters in the service's voice are about 4 MB
    private static final String GAP = "\n<short pause> <short pause> <short pause>\n"; // between two texts of one request

    static boolean own(android.content.SharedPreferences p) { return p.getInt(SOUND, OWN) == OWN; }

    /** Index into SOUNDS: Gemini's voice, also where the own one was chosen but cannot speak. */
    static int gemini(android.content.SharedPreferences p) { int v = p.getInt(SOUND, OWN); return Math.max(0, Math.min(SOUNDS.length - 1, v == OWN ? p.getInt(OLD, 0) : v)); }

    static String label(android.content.SharedPreferences p) { return own(p) && DjHome.seen(p) ? OWN_NAME : SOUND_NAMES[gemini(p)]; }

    static void choose(android.content.SharedPreferences p, String label) {
        int i = Arrays.asList(SOUND_NAMES).indexOf(label);
        p.edit().putInt(SOUND, i < 0 ? OWN : i).apply();
    }

    /** What the settings offer. */
    static List<String> labels(android.content.SharedPreferences p) {
        List<String> l = new ArrayList<>(Arrays.asList(SOUND_NAMES));
        if (DjHome.seen(p)) l.add(0, OWN_NAME);
        return l;
    }

    private static final String OWN_NAME = "Eigene Stimme (kostenlos)";

    private final Context app;
    private final File dir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final android.content.SharedPreferences marks; // per speech model: not before this time (a restart must not ask again); the engine that speaks German
    private final java.util.concurrent.locks.ReentrantLock line = new java.util.concurrent.locks.ReentrantLock(); // one request at a time: three at once are a whole minute's quota
    volatile String state = ""; // why there was no sound the last time, for the log
    private volatile int uncut; // recordings in a row that could not be cut

    DjVoice(Context c) {
        app = c;
        dir = new File(c.getCacheDir(), "dj");
        marks = c.getSharedPreferences("djvoice", Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ making the sound (blocking, never on the main thread)

    /**
     * Texts spoken by Gemini, all in one request, because only a few are free per day; null for each that has no sound (no key, quota,
     * refused, too slow, not to be cut). `urgent`: the music already plays, so no waiting for the next minute.
     */
    Clip[] gemini(List<String> texts, String sound, String key, boolean urgent, java.util.function.BooleanSupplier wanted) {
        Clip[] out = new Clip[texts.size()];
        List<Integer> open = new ArrayList<>();
        for (int i = 0; i < out.length; i++) if (!texts.get(i).isEmpty() && (out[i] = load(file(sound, texts.get(i)))) == null) open.add(i);
        if (key.isEmpty()) state = "no key";
        if (key.isEmpty() || open.isEmpty()) return out;
        if (uncut > 1) open = open.subList(0, 1); // this voice makes no clear pauses: better one sentence than none
        StringBuilder all = new StringBuilder();
        int[] chars = new int[open.size()];
        for (int i = 0; i < chars.length; i++) { String t = texts.get(open.get(i)); chars[i] = t.length(); all.append(i == 0 ? "" : GAP).append(t); }
        for (int round = 0; round < 3; round++) {
            long soon = Long.MAX_VALUE;
            for (int k = 0; k < MODELS.length; k++) {
                String model = MODELS[k];
                boolean mine = false;
                long t0 = System.currentTimeMillis();
                try {
                    if (urgent) { if (!(mine = line.tryLock(10, TimeUnit.SECONDS))) { state = "gemini busy"; return out; } } else { line.lock(); mine = true; }
                    if (!wanted.getAsBoolean()) return out;
                    long from = from(model, key), t = t0 = System.currentTimeMillis();
                    if (from > t) { state = "gemini quota or key"; soon = Math.min(soon, from); continue; }
                    byte[] wav = Lyrics.geminiSpeech(all.toString(), STYLE, sound, key, model, urgent ? 9000 : 30_000 + 60 * all.length());
                    float[] l = AudioLogic.speech(wav);
                    int[][] at = l == null ? null : AudioLogic.cuts(l, chars);
                    Log.i("ffdj", "voice=gemini " + model + " " + (System.currentTimeMillis() - t) + " ms, " + chars.length + " texts, " + (l == null ? "unusable" : l.length * AudioLogic.LEVEL_MS + " ms long"
                            + (chars.length == 1 ? "" : (at == null ? ", NOT cut" : ", cut") + ", pauses " + AudioLogic.gaps(l, chars.length + 2))));
                    if (l == null) continue;
                    if (chars.length > 1) uncut = at == null ? uncut + 1 : 0;
                    if (at == null && chars.length > 1) { state = "gemini not cut"; return out; } // never the wrong words to a song
                    for (int i = 0; i < chars.length; i++) out[open.get(i)] = store(file(sound, texts.get(open.get(i))), at == null ? wav : AudioLogic.piece(wav, at[i][0], at[i][1]));
                    for (int i : open) if (out[i] != null) out[i].by = model.contains("lite") ? "gemini-lite" : "gemini";
                    return out;
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage()), why = "";
                    boolean http = m.startsWith("HTTP "), no = m.endsWith(" key") || m.startsWith("HTTP 401") || m.startsWith("HTTP 403");
                    long t = System.currentTimeMillis();
                    String what = http ? m : e.getClass().getSimpleName() + (e instanceof java.io.IOException ? " " + m.replaceAll("\\S*[/.:@]\\S*", "…") : ""); // no address; other exceptions may quote the key
                    state = "gemini " + what;
                    if (no) for (String x : MODELS) hold(x, key, t + 60 * 60_000L, false);
                    else if (m.startsWith("HTTP 429")) {
                        TasteLogic.Quota q = TasteLogic.Quota.of(e instanceof Lyrics.Refused ? ((Lyrics.Refused) e).body : "", t);
                        hold(model, key, q.from, q.day);
                        soon = Math.min(soon, q.from);
                        why = " quotaId=" + q.id + " quotaValue=" + q.value + " again in " + (q.from - t) / 1000 + " s";
                    }
                    Log.i("ffdj", "voice=gemini " + model + " failed after " + (t - t0) + " ms, " + chars.length + " texts, " + all.length() + " characters: " + what + why);
                    if (no || urgent && !http) return out; // too slow once: no time for a second try
                } finally { if (mine) line.unlock(); }
            }
            long wait = soon == Long.MAX_VALUE ? soon : soon - System.currentTimeMillis();
            if (urgent || wait > 90_000) return out;
            try { Thread.sleep(Math.max(500, wait)); } catch (InterruptedException e) { return out; } // the minute's quota: there is time, the song before still plays
        }
        return out;
    }

    private final java.util.concurrent.locks.ReentrantLock turn = new java.util.concurrent.locks.ReentrantLock(true); // the service speaks one text at a time; fair, so that the song that plays now gets its turn

    /** A song in the voice of the own service: its name, then the story where that is spoken already (`waitStory`: or will be). Null = not even the name. */
    Clip song(String intro, String story, String shown, DjHome home, String version, boolean wait, boolean waitStory, java.util.function.BooleanSupplier wanted) {
        Clip a = own(intro, home, version, wait, wanted);
        if (a == null) return null;
        a.said = intro;
        Clip b = story == null || story.isEmpty() ? null : own(story, home, version, waitStory, wanted);
        if (b == null) return a;
        try {
            byte[] w = AudioLogic.join(bytes(a.file), bytes(b.file));
            Clip c = w == null ? null : store(file(version, intro + "\n" + story), w);
            if (c == null) return a;
            c.by = "own";
            c.said = intro + " " + shown;
            return c;
        } catch (Exception e) { return a; }
    }

    /** One text in the voice of the user's own service (`version` from DjHome.voice()), or null. `wait`: asks again until it is spoken or no longer `wanted`. */
    Clip own(String text, DjHome home, String version, boolean wait, java.util.function.BooleanSupplier wanted) {
        File f = file(version, text);
        Clip c = load(f);
        if (c != null) { c.by = "own (kept)"; return c; }
        long end = android.os.SystemClock.elapsedRealtime() + 1_200_000; // nothing waits longer than a few songs
        while (wanted.getAsBoolean() && android.os.SystemClock.elapsedRealtime() < end) {
            try {
                c = store(f, home.say(text));
                if (c != null) c.by = "own"; else state = "own unusable";
                return c;
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                state = "own " + (m.startsWith("HTTP ") ? m : e.getClass().getSimpleName()); // no address
                boolean later = m.equals("HTTP 202") || m.equals("HTTP 429");
                if (!later || !wait) { if (!later) Log.i("ffdj", "voice=" + state); return null; }
            }
            try { Thread.sleep(5000); } catch (InterruptedException e) { return null; }
        }
        return null;
    }

    private File file(String sound, String text) { return new File(dir, Img.sha1(sound + STYLE + text) + ".wav"); }

    private long from(String model, String key) { return Img.sha1(key).equals(marks.getString("key", "")) ? marks.getLong(model, 0) : 0; }

    private void hold(String model, String key, long until, boolean day) {
        android.content.SharedPreferences.Editor e = marks.edit();
        String id = Img.sha1(key);
        if (!id.equals(marks.getString("key", ""))) for (String m : MODELS) e.remove(m).remove(m + "+day");
        e.putString("key", id).putLong(model, until).putBoolean(model + "+day", day).apply();
    }

    /** Why Gemini's voice is gone for longer, once per time; "" = it is not, or that was said. */
    String why(String key) {
        long now = System.currentTimeMillis(), from = Long.MAX_VALUE;
        boolean day = false;
        if (key.isEmpty()) return "";
        for (String m : MODELS) { long f = from(m, key); if (f < now + 5 * 60_000L) return ""; if (f < from) { from = f; day = marks.getBoolean(m + "+day", false); } }
        if (from == marks.getLong("told", 0)) return "";
        marks.edit().putLong("told", from).apply();
        return day ? "Die KI-Stimme hat für heute ihr Gratis-Kontingent verbraucht, ab " + new java.text.SimpleDateFormat("HH:mm", Locale.GERMANY).format(new java.util.Date(from)) + " Uhr wieder."
                : "Google nimmt den Gemini-Schlüssel für die KI-Stimme gerade nicht an.";
    }

    private Clip load(File f) {
        if (!f.isFile() || f.length() > MAX_SOUND) return null;
        try {
            float[] l = AudioLogic.speech(bytes(f));
            f.setLastModified(System.currentTimeMillis()); // still in use: the oldest go first
            return l == null ? null : new Clip(f, l);
        } catch (Exception e) { return null; }
    }

    private static byte[] bytes(File f) throws Exception {
        byte[] b = new byte[(int) Math.min(f.length(), MAX_SOUND)];
        try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) { in.readFully(b); }
        return b;
    }

    private Clip store(File f, byte[] wav) throws Exception {
        float[] l = AudioLogic.speech(wav);
        if (l == null || l.length < 5) return null;
        dir.mkdirs();
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(wav); }
        if (!tmp.renameTo(f)) return null;
        File[] all = dir.listFiles();
        if (all != null && all.length > KEEP) {
            Arrays.sort(all, Comparator.comparingLong(File::lastModified));
            for (int i = 0; i < all.length - KEEP; i++) all[i].delete();
        }
        return new Clip(f, l);
    }

    // ---- the device's own voice
    private TextToSpeech tts;
    private String name = ""; // of the voice that speaks
    private long mute; // no engine speaks German: not looked for again before this time
    private CountDownLatch done;
    private volatile boolean spoken;

    private static final String GOOGLE = "com.google.android.tts"; // the best one where it is installed

    /** Finds an engine that speaks German: Google's, the default one, then every other. Takes seconds, so the DJ calls it ahead. */
    synchronized boolean ready() {
        if (tts != null) return true;
        if (System.currentTimeMillis() < mute) return false;
        List<String> names = new ArrayList<>(Arrays.asList(GOOGLE, ""));
        for (int i = 0; i < names.size(); i++) {
            String engine = names.get(i);
            if (engine.equals(GOOGLE)) try { app.getPackageManager().getPackageInfo(GOOGLE, 0); } catch (Exception e) { continue; }
            final CountDownLatch up = new CountDownLatch(1);
            final int[] status = {TextToSpeech.ERROR};
            final TextToSpeech[] t = {null};
            main.post(() -> t[0] = new TextToSpeech(app, s -> { status[0] = s; up.countDown(); }, engine.isEmpty() ? null : engine));
            int german = -9;
            String voice = "";
            try {
                if (up.await(8, TimeUnit.SECONDS) && status[0] == TextToSpeech.SUCCESS) {
                    german = t[0].setLanguage(Locale.GERMANY);
                    if (german < TextToSpeech.LANG_AVAILABLE) german = t[0].setLanguage(Locale.GERMAN);
                    android.speech.tts.Voice best = best(t[0]);
                    if (best != null && t[0].setVoice(best) == TextToSpeech.SUCCESS) { german = TextToSpeech.LANG_AVAILABLE; voice = best.getName(); }
                }
                if (t[0] != null) for (TextToSpeech.EngineInfo e : t[0].getEngines()) if (!names.contains(e.name) && !e.name.equals(t[0].getDefaultEngine())) names.add(e.name);
            } catch (Exception e) { german = -9; }
            Log.i("ffdj", "voice=device " + (engine.isEmpty() ? "default" : engine) + " German=" + german + " " + voice); // -1 = data missing, -2 = not supported, -9 = did not start
            if (german < TextToSpeech.LANG_AVAILABLE) { if (t[0] != null) t[0].shutdown(); continue; }
            t[0].setPitch(1f); // as it is: turned down it sounds distorted
            t[0].setSpeechRate(1f);
            t[0].setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { spoken = true; done.countDown(); }
                @Override public void onError(String id) { done.countDown(); }
            });
            tts = t[0];
            name = (engine.isEmpty() ? "default" : engine) + " " + voice;
            return true;
        }
        mute = System.currentTimeMillis() + 60 * 60_000L;
        return false;
    }

    /** The best installed German voice, or null when the engine does not list any. */
    private static android.speech.tts.Voice best(TextToSpeech t) {
        android.speech.tts.Voice best = null;
        java.util.Set<android.speech.tts.Voice> all = t.getVoices();
        if (all != null) for (android.speech.tts.Voice v : all) {
            java.util.Set<String> f = v.getFeatures();
            if (!v.getLocale().getLanguage().matches("de|deu|ger") || f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
            if (best == null || rank(v) > rank(best)) best = v;
        }
        return best;
    }

    private static int rank(android.speech.tts.Voice v) { return TasteLogic.voiceRank(v.getQuality(), v.isNetworkConnectionRequired(), v.getName()); }

    /** Spoken by the device, or null (no German voice, or it takes too long). */
    synchronized Clip device(String text) {
        try {
            if (!ready()) return null;
            dir.mkdirs();
            File raw = new File(dir, "device.tmp");
            done = new CountDownLatch(1);
            spoken = false;
            if (tts.synthesizeToFile(text, new Bundle(), raw, "dj") != TextToSpeech.SUCCESS || !done.await(12, TimeUnit.SECONDS) || !spoken) return null;
            byte[] wav = bytes(raw);
            raw.delete();
            Clip c = store(new File(dir, "device-" + System.currentTimeMillis() + ".wav"), wav);
            Log.i("ffdj", c == null ? "voice=device unusable" : "voice=device " + c.ms() + " ms long");
            if (c != null) c.by = "device " + name;
            return c;
        } catch (Exception e) { Log.i("ffdj", "voice=device failed: " + e.getClass().getSimpleName()); return null; }
    }

    /** Lets go of the device's voice (the DJ ended). */
    void close() {
        TextToSpeech t = tts;
        tts = null;
        if (t != null) t.shutdown();
    }

    // ------------------------------------------------------------------ playing it (main thread)
    private MediaPlayer mp;
    private Clip playing;
    private long from; // when it started, 0 = not yet; asking the player itself in every frame would be a call into another process

    boolean speaking() { return mp != null; }

    /** Plays `c`; `end` runs exactly once when it is over or fails, not after stop(). */
    void play(Clip c, Runnable end) {
        stop();
        final MediaPlayer p = mp = new MediaPlayer();
        playing = c;
        from = 0;
        Runnable over = () -> { if (mp == p) { stop(); end.run(); } };
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            p.setDataSource(c.file.getPath());
            p.setOnCompletionListener(x -> over.run());
            p.setOnErrorListener((x, w, e) -> { over.run(); return true; });
            p.setOnPreparedListener(x -> { if (mp == p) { p.start(); from = android.os.SystemClock.elapsedRealtime(); } });
            p.prepareAsync();
        } catch (Exception e) { main.post(over); }
    }

    void stop() {
        MediaPlayer p = mp;
        mp = null;
        playing = null;
        if (p != null) p.release();
    }

    private int at() { return from == 0 ? 0 : (int) (android.os.SystemClock.elapsedRealtime() - from); }

    /** Loudness right now, 0..1. */
    float level() {
        if (playing == null) return 0;
        int i = at() / AudioLogic.LEVEL_MS;
        return i <= 0 || i >= playing.levels.length ? 0 : playing.levels[i];
    }

    /** How much of the sentence is spoken, 0..1. */
    float part() { return playing == null ? 1 : Math.min(1, (float) at() / playing.ms()); }
}
