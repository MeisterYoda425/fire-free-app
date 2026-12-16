package de.firefree.player;

import java.util.Calendar;
import java.util.TimeZone;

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
        }
        return -1;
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
        System.out.println("AlarmLogic OK");
    }
}
