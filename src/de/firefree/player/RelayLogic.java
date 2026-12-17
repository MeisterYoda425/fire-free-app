package de.firefree.player;

import java.util.Locale;

/**
 * Pure rules for handing a video Play command to the Fire Free launcher while no player screen is open (Android 10+ blocks activity
 * starts from the background; the launcher is the home app and may start them). Only a plain item id and a start position travel in the
 * broadcast, never a token or a URL. Self-test: `java -ea de.firefree.player.RelayLogic`.
 */
final class RelayLogic {
    private RelayLogic() {}

    static final String LAUNCHER = "de.firefree.launcher", ACTION = "de.firefree.launcher.PLAY";
    /** Three days in 100 ns ticks: nothing sane starts later than that. */
    static final long MAX_TICKS = 3L * 24 * 3600 * 10_000_000L;

    /** 32 hex digits, lower case (dashes removed), or null. */
    static String cleanId(String id) {
        if (id == null) return null;
        String s = id.replace("-", "").toLowerCase(Locale.ROOT);
        if (s.length() != 32) return null;
        for (int i = 0; i < 32; i++) if (Character.digit(s.charAt(i), 16) < 0 || s.charAt(i) > 'f') return null;
        return s;
    }

    static long cleanTicks(long t) { return Math.max(0, Math.min(MAX_TICKS, t)); }

    /** Direct start only while the app has a screen (activity owner); else the launcher does it, if it is installed. */
    static boolean useLauncher(boolean activityShown, boolean launcherInstalled) { return !activityShown && launcherInstalled; }

    public static void main(String[] args) {
        String g = "0123456789ABCDEF0123456789abcdef";
        assert cleanId(g).equals("0123456789abcdef0123456789abcdef");
        assert cleanId("01234567-89ab-cdef-0123-456789abcdef").equals("0123456789abcdef0123456789abcdef");
        assert cleanId(null) == null && cleanId("") == null && cleanId(g + "0") == null && cleanId("../../etc/passwd") == null
                && cleanId("0123456789abcdef0123456789abcdeg") == null && cleanId("http://evil.example/0123456789abcdef") == null;
        assert cleanTicks(-5) == 0 && cleanTicks(123) == 123 && cleanTicks(Long.MAX_VALUE) == MAX_TICKS;
        assert useLauncher(false, true) && !useLauncher(true, true) && !useLauncher(false, false) && !useLauncher(true, false);
        System.out.println("RelayLogic: OK");
    }
}
