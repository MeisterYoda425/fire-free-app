package de.firefree.player;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * "DJ weckt dich": puts the greeting and the first song on the device the evening before, where they can be read before the phone is
 * unlocked. AlarmReceiver plays them; whatever is missing then is left out, so nothing here can keep the alarm from ringing.
 */
public final class DjWake extends JobService {
    static final int SRC = 3; // "src" of the alarm settings
    static final String SONG = "song.mp3";
    private static final int JOB = 79;

    private static File dir(Context c) { return new File(c.getApplicationContext().createDeviceProtectedStorageContext().getFilesDir(), "wecker"); }
    static File song(Context c) { return new File(dir(c), SONG); }
    /** The greeting for the alarm at t; it names the time and the weather, so it is good for no other. */
    static File hello(Context c, long t) { return new File(dir(c), "hello-" + t + ".wav"); }
    private static File restFile(Context c) { return new File(c.getApplicationContext().getFilesDir(), "wecker-rest.json"); } // needs the sign-in anyway

    /** The songs after the first one; empty when none are prepared. */
    static List<JSONObject> rest(Context c) {
        try (InputStream in = new FileInputStream(restFile(c))) { return MusicApi.items(new JSONArray(new String(Jf.readAll(in), "UTF-8"))); }
        catch (Exception e) { return new ArrayList<>(); }
    }

    /** The place changed: the greeting is made again (AlarmReceiver.schedule asks for it). */
    static void forget(Context c) {
        AlarmReceiver.prefs(c).edit().remove("prep").apply();
        File[] l = dir(c).listFiles((d, n) -> n.startsWith("hello-"));
        if (l != null) for (File f : l) f.delete();
    }

    /** Has the alarm at t prepared (0 = there is none). Only after the first unlock. */
    static void plan(Context c, long t) {
        if (!AlarmReceiver.unlocked(c)) return;
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        SharedPreferences p = AlarmReceiver.prefs(c);
        if (js == null) return;
        if (t <= 0 || p.getInt("src", 0) != SRC || p.getLong("prep", 0) == t) { js.cancel(JOB); return; }
        JobInfo old = js.getPendingJob(JOB);
        if (old != null && old.getExtras().getLong("t") == t) return;
        PersistableBundle b = new PersistableBundle();
        b.putLong("t", t);
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, DjWake.class)).setExtras(b).setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(AlarmLogic.prepareIn(System.currentTimeMillis(), t)).setBackoffCriteria(10 * 60_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build());
    }

    private volatile JobParameters run;

    @Override public boolean onStartJob(JobParameters j) {
        run = j;
        new Thread(() -> {
            boolean ok = false;
            try { ok = prepare(j.getExtras().getLong("t"), () -> run == j); } catch (Exception ignored) {} // asked again later
            final boolean done = ok;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (run != j) return;
                jobFinished(j, !done);
                if (done) AlarmReceiver.schedule(this);
            });
        }, "ff-alarm-dj").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters j) { run = null; return true; }

    /** False = try again later. */
    private boolean prepare(long t, BooleanSupplier on) throws Exception {
        SharedPreferences p = AlarmReceiver.prefs(this);
        if (System.currentTimeMillis() >= t) return true; // too late: the next alarm gets its own job
        dir(this).mkdirs();
        Jf jf = new Jf(this);
        if (!hello(this, t).isFile()) greet(jf, p, t, on);
        if (!on.getAsBoolean() || !songs(jf, on)) return false;
        p.edit().putLong("prep", t).apply();
        return true;
    }

    // ------------------------------------------------------------------ the greeting

    private void greet(Jf jf, SharedPreferences p, long t, BooleanSupplier on) {
        String weather = "", waiting = "";
        try { if (!p.getString("place", "").isEmpty()) weather = weather(p.getString("lat", ""), p.getString("lon", ""), t); } catch (Exception ignored) {} // said without it
        try {
            JSONArray l = new JSONObject(PhoneNextUp.fetch(jf)).optJSONArray("Items");
            if (l != null && l.length() > 0) waiting = l.getJSONObject(0).optString("Type");
        } catch (Exception ignored) {}
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        String text = AlarmLogic.greeting(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), weather, waiting);
        DjVoice v = new DjVoice(this);
        try {
            long end = SystemClock.elapsedRealtime() + 4 * 60_000L; // the system gives a job ten minutes, the song needs some
            DjHome home = new DjHome(this, jf);
            String own = DjVoice.own(jf.prefs) ? home.voice() : "", key = Lyrics.geminiKey(jf.prefs);
            DjVoice.Clip s = own.isEmpty() ? null : v.own(text, home, own, true, () -> on.getAsBoolean() && SystemClock.elapsedRealtime() < end);
            if (s == null && on.getAsBoolean() && !key.isEmpty() && p.getLong("asked", 0) != t) {
                p.edit().putLong("asked", t).commit(); // before asking: one request per alarm, whatever happens
                boolean[] asked = new boolean[1];
                s = v.gemini(Collections.singletonList(text), DjVoice.SOUNDS[DjVoice.gemini(jf.prefs)], key, true, () -> { boolean first = !asked[0]; asked[0] = true; return first; })[0];
            }
            if (s == null && on.getAsBoolean()) s = v.device(text);
            if (s == null) return;
            File part = new File(dir(this), "hello.part");
            try (InputStream in = new FileInputStream(s.file)) { write(part, in); }
            File[] old = dir(this).listFiles((d, n) -> n.startsWith("hello-"));
            if (!plays(part, 1000) || !part.renameTo(hello(this, t))) return;
            if (old != null) for (File f : old) if (!f.equals(hello(this, t))) f.delete();
        } catch (Exception ignored) { // the alarm starts with the song
        } finally { v.close(); }
    }

    /** {name, latitude, longitude} of a place, null = unknown. Open-Meteo, no key. */
    static String[] find(String name) throws Exception {
        JSONArray r = new JSONObject(Podcasts.get("https://geocoding-api.open-meteo.com/v1/search?count=1&language=de&name=" + URLEncoder.encode(name, "UTF-8"))).optJSONArray("results");
        JSONObject o = r == null ? null : r.optJSONObject(0);
        return o == null ? null : new String[] {o.optString("name", name), String.valueOf(o.getDouble("latitude")), String.valueOf(o.getDouble("longitude"))};
    }

    /** The forecast for the hour of the alarm. */
    private static String weather(String lat, String lon, long t) throws Exception {
        JSONObject h = new JSONObject(Podcasts.get("https://api.open-meteo.com/v1/forecast?hourly=temperature_2m,weather_code&timeformat=unixtime&forecast_days=3&latitude=" + lat + "&longitude=" + lon)).getJSONObject("hourly");
        JSONArray at = h.getJSONArray("time");
        for (int i = 0; i < at.length(); i++) if (at.getLong(i) <= t / 1000 && t / 1000 < at.getLong(i) + 3600)
            return AlarmLogic.weather(h.getJSONArray("temperature_2m").getDouble(i), h.getJSONArray("weather_code").getInt(i));
        return "";
    }

    // ------------------------------------------------------------------ the music

    /** Favourites, the first hour from calm to lively. The calmest one that loads is kept here as a file. */
    private boolean songs(Jf jf, BooleanSupplier on) throws Exception {
        MusicApi api = new MusicApi(jf);
        List<JSONObject> all = new ArrayList<>(MusicApi.items(new JSONObject(api.pageJson(PhoneAlbum.LIKED, "liked")).optJSONArray("t")));
        if (all.isEmpty()) all.addAll(Taste.mix(api, jf, "calm"));
        Collections.shuffle(all);
        all = new ArrayList<>(all.subList(0, Math.min(60, all.size())));
        List<AudioPlayer.Track> t = new ArrayList<>();
        for (JSONObject o : all) t.add(AudioPlayer.Track.of(o));
        Fits.measure(jf, t);
        int hour = Math.min(16, all.size());
        List<JSONObject> l = AlarmLogic.rising(all.subList(0, hour), o -> Fits.bpm(o.optString("Id")));
        l.addAll(all.subList(hour, all.size()));
        int tries = 0;
        for (int i = 0; i < l.size() && tries < 3 && on.getAsBoolean(); i++) {
            long ms = l.get(i).optLong("RunTimeTicks") / 10_000;
            if (ms < 90_000 || ms > 7 * 60_000) continue; // a sketch or a whole concert
            tries++;
            File part = new File(dir(this), "song.part");
            try {
                HttpURLConnection c = Downloads.open(jf, "/Audio/" + l.get(i).optString("Id") + "/universal?userId=" + jf.user() + "&deviceId=" + jf.deviceId
                        + "&container=mp3&audioCodec=mp3&transcodingContainer=mp3&transcodingProtocol=http&maxStreamingBitrate=192000&audioBitRate=192000", 0);
                try {
                    if (c.getResponseCode() != 200) continue;
                    try (InputStream in = c.getInputStream()) { write(part, in); }
                } finally { c.disconnect(); }
                if (!plays(part, ms * 9 / 10)) continue; // cut off on the way
            } catch (Exception e) { continue; }
            l.remove(i);
            File rest = new File(restFile(this).getPath() + ".part");
            write(rest, new java.io.ByteArrayInputStream(new JSONArray(l).toString().getBytes("UTF-8")));
            return part.renameTo(song(this)) && rest.renameTo(restFile(this));
        }
        return false;
    }

    private static void write(File f, InputStream in) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            out.getFD().sync();
        }
    }

    /** True if the device can read it as sound of at least that length. */
    private static boolean plays(File f, long ms) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getPath());
            return Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) >= ms;
        } catch (Exception e) { return false; }
        finally { try { r.release(); } catch (Exception ignored) {} }
    }
}
