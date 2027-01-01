package de.firefree.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * "Wecker" page of the phone (full-screen dialog, opened from the radio view: PhoneAlarm.open(activity, audioPlayer)). Time, weekdays and
 * source (Lieblingslieder / a playlist / a radio favourite); every change is stored and the system alarm is set again (AlarmReceiver).
 */
final class PhoneAlarm {
    private PhoneAlarm() {}

    private static final String[] DAYS = {"Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"};

    static void open(Activity a, AudioPlayer ap) { open(a, ap, null); }

    /** onClose runs when the page is dismissed (the TV settings row shows the new state). */
    static void open(Activity a, AudioPlayer ap, Runnable onClose) {
        SharedPreferences p = AlarmReceiver.prefs(a);
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ScrollView sv = new ScrollView(a);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        int e = Ui.dp(P.EDGE);
        col.setPadding(e, Ui.dp(PhoneActivity.isTv(a) ? Dim.S4 : 56), e, Ui.dp(Dim.S4)); // phone: clear of the camera cutout
        sv.addView(col, new ScrollView.LayoutParams(-1, -2));

        col.addView(Ui.text(a, "Wecker", Dim.T_PAGE, Ui.TEXT, Ui.BOLD));
        TextView next = Ui.text(a, "", Dim.T_BODY, MusicUi.INK2, Ui.REGULAR);
        col.addView(next, lp(Dim.S1, 0));

        TextView on = MusicUi.pill(a, "", false);
        col.addView(on, lp(Dim.S3, Dim.CTRL));
        TextView time = Ui.text(a, "", 64, Ui.TEXT, Ui.BOLD);
        time.setGravity(Gravity.CENTER);
        col.addView(time, lp(Dim.S3, 0));

        LinearLayout days = new LinearLayout(a);
        List<TextView> dv = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            TextView t = MusicUi.pill(a, DAYS[i], false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, 0, 0, 0); // 7 chips share one row: the pill padding wrapped "Mo" onto two lines
            t.setSingleLine(true);
            final int bit = 1 << i;
            Press.click(t, Focus.SCALE, .94f, () -> { p.edit().putInt("days", p.getInt("days", 31) ^ bit).apply(); refresh(a, p, next, on, time, dv, null, null); });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, Ui.dp(Dim.CTRL), 1f);
            if (i > 0) l.leftMargin = Ui.dp(Dim.S0);
            days.addView(t, l);
            dv.add(t);
        }
        col.addView(days, lp(Dim.S2, 0));

        TextView srcLbl = Ui.text(a, "Quelle", Dim.T_META, MusicUi.INK3, Ui.REGULAR);
        col.addView(srcLbl, lp(Dim.S3, 0));
        TextView liked = MusicUi.pill(a, "Favoriten", false), pl = MusicUi.pill(a, "Playlist", false), rad = MusicUi.pill(a, "Radio", false), dj = MusicUi.pill(a, "DJ", false);
        LinearLayout srcRow = new LinearLayout(a);
        for (TextView t : PhoneActivity.isTv(a) ? new TextView[] {liked, pl, rad} : new TextView[] {liked, pl, rad, dj}) {
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, Ui.dp(Dim.CTRL), 1f);
            if (t != liked) l.leftMargin = Ui.dp(Dim.S1);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, 0, 0, 0);
            t.setSingleLine(true);
            srcRow.addView(t, l);
        }
        col.addView(srcRow, lp(Dim.S1, 0));
        TextView pick = Ui.text(a, "", Dim.T_BODY, MusicUi.INK2, Ui.REGULAR);
        col.addView(pick, lp(Dim.S1, 0));
        TextView place = MusicUi.pill(a, "", false); // the greeting's weather
        place.setGravity(Gravity.CENTER);
        col.addView(place, lp(Dim.S1, Dim.CTRL));
        TextView[] ctl = {liked, pl, rad, pick, dj, place};

        Runnable r = () -> refresh(a, p, next, on, time, dv, ctl, null);
        Press.click(on, Focus.SCALE, .94f, () -> { p.edit().putBoolean("on", !p.getBoolean("on", false)).apply(); r.run(); });
        Focus.make(time, Dim.R_CARD); // D-pad focus ring on the TV
        // TV: the spinner variant (Holo) takes D-pad up / down; the clock face of the default theme does not
        Press.click(time, Focus.SCALE, .98f, () -> new TimePickerDialog(a, PhoneActivity.isTv(a) ? android.R.style.Theme_Holo_Dialog : R.style.PlayerDialog,
                (v, h, m) -> { p.edit().putInt("h", h).putInt("m", m).putBoolean("on", true).apply(); r.run(); },
                p.getInt("h", 7), p.getInt("m", 0), true).show());
        Press.click(liked, Focus.SCALE, .94f, () -> { p.edit().putInt("src", 0).apply(); r.run(); });
        Press.click(pl, Focus.SCALE, .94f, () -> pickPlaylist(a, ap, p, r));
        Press.click(dj, Focus.SCALE, .94f, () -> { p.edit().putInt("src", DjWake.SRC).apply(); r.run(); });
        Press.click(place, Focus.SCALE, .94f, () -> pickPlace(a, p, r));
        Press.click(rad, Focus.SCALE, .94f, () -> {
            List<RadioLogic.Station> f = Radio.favs(a);
            if (f.isEmpty()) { Toast.makeText(a, "Noch keine Radio-Favoriten.", Toast.LENGTH_SHORT).show(); return; }
            String[] n = new String[f.size()];
            for (int i = 0; i < n.length; i++) n[i] = f.get(i).name;
            new AlertDialog.Builder(a, R.style.PlayerDialog).setTitle("Radio-Favorit").setItems(n, (x, w) -> {
                List<RadioLogic.Station> one = new ArrayList<>();
                one.add(f.get(w));
                p.edit().putInt("src", 2).putString("radio", RadioLogic.toJson(one)).apply();
                r.run();
            }).show();
        });

        TextView close = MusicUi.pill(a, "Fertig", true);
        close.setGravity(Gravity.CENTER);
        Press.click(close, Focus.SCALE, .94f, d::dismiss);
        col.addView(close, lp(Dim.S4, Dim.CTRL));

        r.run();
        d.setContentView(sv);
        d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Ui.BG));
        if (android.os.Build.VERSION.SDK_INT >= 28) // draw into the camera cutout too, else the page behind shows in that strip
            d.getWindow().getAttributes().layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if (onClose != null) d.setOnDismissListener(x -> onClose.run());
        d.show();
    }

    private static LinearLayout.LayoutParams lp(int top, int h) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, h == 0 ? -2 : Ui.dp(h));
        l.topMargin = Ui.dp(top);
        return l;
    }

    /** Where the greeting's weather comes from; an empty name leaves it out. Only the name typed here goes to Open-Meteo. */
    private static void pickPlace(Activity a, SharedPreferences p, Runnable done) {
        android.widget.EditText in = new android.widget.EditText(a);
        in.setHint("Ort");
        in.setSingleLine(true);
        in.setText(p.getString("place", ""));
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        box.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), 0);
        box.addView(in);
        new AlertDialog.Builder(a, R.style.PlayerDialog).setTitle("Wetter in der Begrüßung").setView(box).setNegativeButton("Abbrechen", null).setPositiveButton("Speichern", (x, w) -> {
            String name = in.getText().toString().trim();
            if (name.isEmpty()) { p.edit().remove("place").apply(); DjWake.forget(a); done.run(); return; }
            new Thread(() -> {
                String say = null;
                try {
                    String[] f = DjWake.find(name);
                    if (f == null) say = "Ort nicht gefunden.";
                    else { p.edit().putString("place", f[0]).putString("lat", f[1]).putString("lon", f[2]).apply(); DjWake.forget(a); }
                } catch (Exception e) { say = "Keine Verbindung zum Wetterdienst."; }
                final String s = say;
                a.runOnUiThread(() -> { if (s != null) Toast.makeText(a, s, Toast.LENGTH_SHORT).show(); else done.run(); });
            }, "ff-alarm-place").start();
        }).show();
    }

    private static void pickPlaylist(Activity a, AudioPlayer ap, SharedPreferences p, Runnable done) {
        new Thread(() -> {
            try {
                List<JSONObject> l = new MusicApi(ap.jf).playlists(100);
                a.runOnUiThread(() -> {
                    if (a.isDestroyed()) return;
                    if (l.isEmpty()) { Toast.makeText(a, "Keine Playlists vorhanden.", Toast.LENGTH_SHORT).show(); return; }
                    String[] n = new String[l.size()];
                    for (int i = 0; i < n.length; i++) n[i] = l.get(i).optString("Name");
                    new AlertDialog.Builder(a, R.style.PlayerDialog).setTitle("Playlist").setItems(n, (x, w) -> {
                        p.edit().putInt("src", 1).putString("pl", l.get(w).optString("Id")).putString("plName", n[w]).apply();
                        done.run();
                    }).show();
                });
            } catch (Exception ex) { a.runOnUiThread(() -> Toast.makeText(a, "Keine Verbindung zum Server.", Toast.LENGTH_SHORT).show()); }
        }, "ff-alarm-lists").start();
    }

    private static void refresh(Activity a, SharedPreferences p, TextView next, TextView on, TextView time, List<TextView> dv, TextView[] ctl, Object unused) {
        boolean act = p.getBoolean("on", false);
        int mask = p.getInt("days", 31);
        on.setText(act ? "Wecker an" : "Wecker aus");
        MusicUi.style(on, act);
        time.setText(String.format(java.util.Locale.GERMANY, "%02d:%02d", p.getInt("h", 7), p.getInt("m", 0)));
        for (int i = 0; i < 7; i++) MusicUi.style(dv.get(i), (mask & (1 << i)) != 0);
        long t = AlarmReceiver.schedule(a);
        next.setText(t == 0 ? AlarmLogic.days(mask) : AlarmLogic.days(mask) + " · nächster Wecker "
                + new java.text.SimpleDateFormat("EEE, HH:mm", java.util.Locale.GERMANY).format(new java.util.Date(t)));
        if (ctl == null) return;
        int src = p.getInt("src", 0);
        for (int i = 0; i < 3; i++) MusicUi.style(ctl[i], i == src);
        MusicUi.style(ctl[4], src == DjWake.SRC);
        ctl[5].setVisibility(src == DjWake.SRC ? View.VISIBLE : View.GONE);
        ctl[5].setText(p.getString("place", "").isEmpty() ? "Wetter: Ort wählen" : "Wetter: " + p.getString("place", ""));
        ctl[3].setText(src == DjWake.SRC ? "Kurze Begrüßung, dann Lieblingslieder, erst ruhig, dann munterer" : src == 1 ? p.getString("plName", "Keine Playlist gewählt") : src == 2 ? sName(p) : "Deine Lieblingslieder, gemischt");
    }

    private static String sName(SharedPreferences p) {
        List<RadioLogic.Station> l = RadioLogic.parse(p.getString("radio", "[]"));
        return l.isEmpty() ? "Kein Sender gewählt" : l.get(0).name;
    }
}
