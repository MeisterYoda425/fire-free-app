package de.firefree.player;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.List;
import java.util.TimeZone;
import java.util.function.ToDoubleFunction;

/** Pure logic of the alarm clock and the radio sleep timer (no Android classes, self-test below). */
final class AlarmLogic {
    private AlarmLogic() {}

    static final long RAMP_MS = 30_000, FADE_MS = 30_000;
    static final int[] SLEEP_MIN = {0, 15, 30, 60};

    /** Next trigger after `now` for hour:minute on the weekdays of `mask` (bit 0 = Monday ... bit 6 = Sunday; 0 = any day, once). */
    static long next(long now, int hour, int min, int mask, TimeZone tz) {
        int m = mask == 0 ? 127 : mask & 127;
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, min);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        for (int i = 0; i < 9; i++) {
            int bit = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7; // Monday (2) -> 0 ... Sunday (1) -> 6
            if (c.getTimeInMillis() > now && (m & (1 << bit)) != 0) return c.getTimeInMillis();
            c.add(Calendar.DAY_OF_YEAR, 1);
            c.set(Calendar.HOUR_OF_DAY, hour); // again: 02:30 becomes 03:30 on the day the clocks go forward, and would stay it
            c.set(Calendar.MINUTE, min);
        }
        return -1;
    }

    /**
     * What sounds at the alarm, in this order; each step stands in for the one before when that fails. The last one always makes a sound.
     * live = the phone was unlocked since its start (before that there is no sign-in) and its media volume is not 0.
     */
    static String chain(boolean dj, boolean live, boolean hello, boolean song) {
        return (dj && hello ? "hello " : "") + (dj && song ? "song " : "") + (live ? "music " : "") + (dj && song ? "again " : "") + "tone";
    }

    /** "DJ weckt dich": what is said. weather = weather(), waiting = the type of the first title in "Weiterschauen"; "" = left out. */
    static String greeting(int h, int m, String weather, String waiting) {
        String s = (h < 11 ? "Guten Morgen" : h < 18 ? "Guten Tag" : "Guten Abend") + ", es ist " + (h == 1 ? "ein" : String.valueOf(h)) + " Uhr" + (m == 0 ? "" : " " + m) + ".";
        if (!weather.isEmpty()) s += " Draußen sind es " + weather + ".";
        if (h < 17 && "Episode".equals(waiting)) s += " Heute Abend wartet noch eine Folge auf dich.";
        if (h < 17 && "Movie".equals(waiting)) s += " Heute Abend wartet noch ein angefangener Film auf dich.";
        return s;
    }

    /** "4 Grad und Regen" from a temperature and a WMO weather code. */
    static String weather(double temp, int c) {
        long t = Math.round(temp);
        String w = c == 0 ? "klar" : c == 1 || c == 2 ? "heiter" : c == 3 ? "bedeckt" : c == 45 || c == 48 ? "neblig" : c >= 51 && c <= 57 ? "Nieselregen"
                : c >= 61 && c <= 67 || c >= 80 && c <= 82 ? "Regen" : c >= 71 && c <= 77 || c == 85 || c == 86 ? "Schnee" : c >= 95 ? "Gewitter" : "";
        return (t < 0 ? "minus " : "") + (Math.abs(t) == 1 ? "ein" : String.valueOf(Math.abs(t))) + " Grad" + (w.isEmpty() ? "" : " und " + w);
    }

    static final long AHEAD = 10 * 3_600_000L;

    /** How long to wait before the greeting is prepared: the evening before, never at once (the settings are often changed several times). */
    static long prepareIn(long now, long t) { return Math.max(3 * 60_000L, t - AHEAD - now); }

    /** From calm to lively; songs without a measured tempo last. */
    static <T> List<T> rising(List<T> l, ToDoubleFunction<T> bpm) {
        List<T> r = new ArrayList<>(l);
        r.sort(Comparator.comparingDouble(x -> { double b = bpm.applyAsDouble(x); return b > 0 ? b : 1e9; }));
        return r;
    }

    /** Volume factor of the alarm after `elapsed` ms of `total`: quiet start (2 %), then rising, 1 at the end. */
    static float ramp(long elapsed, long total) {
        if (total <= 0 || elapsed >= total) return 1f;
        float x = Math.max(0, elapsed) / (float) total;
        return Math.max(.02f, x * x);
    }

    /** Sleep timer fade: 1 until `fadeMs` before the end, then falling to 0. */
    static float sleepFade(long leftMs, long fadeMs) {
        if (leftMs <= 0) return 0f;
        return leftMs >= fadeMs ? 1f : leftMs / (float) fadeMs;
    }

    /** Sleep timer button: Aus -> 15 -> 30 -> 60 -> Aus. */
    static int nextSleep(int cur) {
        for (int i = 0; i < SLEEP_MIN.length; i++) if (SLEEP_MIN[i] == cur) return SLEEP_MIN[(i + 1) % SLEEP_MIN.length];
        return SLEEP_MIN[1];
    }

    private static final String[] DAYS = {"Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"};

    static String days(int mask) {
        int m = mask & 127;
        if (m == 0) return "Einmalig";
        if (m == 127) return "Täglich";
        if (m == 31) return "Mo–Fr";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 7; i++) if ((m & (1 << i)) != 0) b.append(b.length() > 0 ? ", " : "").append(DAYS[i]);
        return b.toString();
    }

    public static void main(String[] a) {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Calendar c = Calendar.getInstance(utc);
        c.clear();
        c.set(2026, Calendar.DECEMBER, 16, 10, 0, 0); // a Wednesday
        long now = c.getTimeInMillis(), h = 3_600_000L;
        assert next(now, 7, 0, 31, utc) == now + 21 * h : "Mo-Fr: Thursday 07:00";
        assert next(now, 11, 0, 127, utc) == now + h : "today later";
        assert next(now, 10, 0, 127, utc) == now + 24 * h : "same minute = tomorrow";
        assert next(now, 9, 0, 4, utc) == now + 167 * h : "Wednesday only, already past: next week";
        assert next(now, 7, 0, 0, utc) == now + 21 * h : "once: next 07:00";
        assert next(now, 7, 0, 64, utc) == now + 4 * 24 * h - 3 * h : "Sunday 07:00";
        assert ramp(0, RAMP_MS) == .02f && ramp(RAMP_MS, RAMP_MS) == 1f && ramp(RAMP_MS / 2, RAMP_MS) == .25f && ramp(-5, RAMP_MS) == .02f;
        assert sleepFade(FADE_MS, FADE_MS) == 1f && sleepFade(FADE_MS / 2, FADE_MS) == .5f && sleepFade(0, FADE_MS) == 0f;
        assert nextSleep(0) == 15 && nextSleep(60) == 0 && nextSleep(7) == 15;
        assert days(31).equals("Mo–Fr") && days(0).equals("Einmalig") && days(5).equals("Mo, Mi");
        // the clocks change in the night to Sunday 28 March and to Sunday 31 October 2027
        TimeZone de = TimeZone.getTimeZone("Europe/Berlin");
        Calendar b = Calendar.getInstance(de);
        b.clear();
        b.set(2027, Calendar.MARCH, 27, 10, 0, 0); // a Saturday
        long sat = b.getTimeInMillis();
        assert next(sat, 7, 0, 127, de) == sat + 20 * h : "one hour less";
        assert next(sat, 2, 30, 127, de) == sat + 16 * h + h / 2 : "02:30 does not exist: 03:30 summer time";
        assert next(sat, 2, 30, 1, de) == sat + 39 * h + h / 2 : "Monday 02:30 stays 02:30";
        b.clear();
        b.set(2027, Calendar.OCTOBER, 30, 10, 0, 0);
        sat = b.getTimeInMillis();
        assert next(sat, 7, 0, 127, de) == sat + 22 * h : "one hour more";
        long twice = next(sat, 2, 30, 127, de);
        assert next(twice, 2, 30, 127, de) == twice + 24 * h : "02:30 comes twice, the alarm once";

        for (int i = 0; i < 16; i++) assert chain((i & 1) > 0, (i & 2) > 0, (i & 4) > 0, (i & 8) > 0).endsWith("tone") : "always a sound";
        assert chain(true, true, true, true).equals("hello song music again tone");
        assert chain(true, false, false, true).equals("song again tone") : "restarted and locked, greeting too old";
        assert chain(false, false, true, true).equals("tone") : "another source needs the sign-in";
        assert greeting(7, 0, weather(3.6, 61), "Episode").equals("Guten Morgen, es ist 7 Uhr. Draußen sind es 4 Grad und Regen. Heute Abend wartet noch eine Folge auf dich.");
        assert greeting(1, 5, "", "").equals("Guten Morgen, es ist ein Uhr 5.") && greeting(18, 30, "", "Movie").equals("Guten Abend, es ist 18 Uhr 30.");
        assert weather(-1.2, 0).equals("minus ein Grad und klar") && weather(-.3, 44).equals("0 Grad");
        assert prepareIn(0, 21 * h) == 11 * h && prepareIn(0, h) == 180_000L;
        assert rising(java.util.Arrays.asList(120, 0, 80), x -> x).equals(java.util.Arrays.asList(80, 120, 0));
        System.out.println("AlarmLogic OK");
    }
}
