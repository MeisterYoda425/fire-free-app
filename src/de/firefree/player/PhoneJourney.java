package de.firefree.player;

import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** "Klang-Reise" on the phone: a card in the Musik tab opens a sheet (mood, energy, decades, length); the result is a local queue, no server playlist. */
final class PhoneJourney {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ff-journey"); t.setDaemon(true); return t; });
    private static final int TEAL = 0xFF5FD4C4;

    private final PhoneActivity a;
    private int mood = 2, len = 1;
    private final boolean[] dec = new boolean[JourneyLogic.DECADES.length];

    private PhoneJourney(PhoneActivity a) { this.a = a; }

    /** The line in the Musik tab (same shape as the year card). */
    static View card(PhoneActivity a) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {0xFF0B2E33, 0xFF161616});
        g.setCornerRadius(Ui.dp(P.R_PANEL));
        g.setStroke(Math.max(1, Ui.dp(1) / 2), 0xFF2A2A2C);
        row.setBackground(g);
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(0, Ui.dp(P.S2), 0, Ui.dp(P.S2));
        TextView k = Ui.text(a, "KLANG-REISE", P.T_TAB, TEAL, Ui.BOLD);
        k.setLetterSpacing(.2f);
        tx.addView(k, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = Ui.dp(Dim.S0);
        tx.addView(Ui.text(a, "Musik nach Stimmung", P.T_LEAD, Ui.TEXT, Ui.BOLD), tl);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.topMargin = Ui.dp(Dim.NUDGE);
        tx.addView(Ui.text(a, "Stimmung, Energie, Zeitraum und Länge wählen", P.T_META, Ui.TEXT2, Ui.REGULAR), sl);
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(Ui.text(a, "›", 30, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        PhoneNowPlaying.tap(row, () -> open(a));
        return row;
    }

    static void open(PhoneActivity a) { new PhoneJourney(a).show(); }

    private void show() {
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(P.EDGE), Ui.dp(Dim.S0), Ui.dp(P.EDGE), Ui.dp(P.GAP));
        final List<View> parts = new ArrayList<>();

        // mood: two rows of three, one chosen
        final TextView[] moods = new TextView[JourneyLogic.MOODS.length];
        final SeekBar sb = new SeekBar(a);
        sb.setMax(100);
        sb.setProgress((int) Math.round(JourneyLogic.BASE[mood] * 100));
        sb.setProgressTintList(ColorStateList.valueOf(0xFFFFFFFF));
        sb.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FFFFFF));
        for (int i = 0; i < moods.length; i++) {
            final int m = i;
            moods[i] = MusicUi.pill(a, JourneyLogic.MOODS[i], i == mood);
            PhoneNowPlaying.tap(moods[i], () -> {
                mood = m;
                for (int j = 0; j < moods.length; j++) MusicUi.style(moods[j], j == m);
                // the slider glides to the mood's usual energy; the user can move it afterwards
                android.animation.ObjectAnimator.ofInt(sb, "progress", (int) Math.round(JourneyLogic.BASE[m] * 100)).setDuration(320).start();
            });
        }
        parts.add(section("STIMMUNG", pillRows(moods, 3)));

        LinearLayout en = new LinearLayout(a);
        en.setOrientation(LinearLayout.VERTICAL);
        en.addView(sb, new LinearLayout.LayoutParams(-1, Ui.dp(32)));
        LinearLayout ends = new LinearLayout(a);
        ends.addView(Ui.text(a, "Sanft", P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView hard = Ui.text(a, "Kraftvoll", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
        hard.setGravity(Gravity.END);
        ends.addView(hard, new LinearLayout.LayoutParams(0, -2, 1f));
        en.addView(ends, new LinearLayout.LayoutParams(-1, -2));
        parts.add(section("ENERGIE", en));

        // decades: any number, none = every year
        final TextView[] decs = new TextView[dec.length];
        for (int i = 0; i < decs.length; i++) {
            final int d = i;
            decs[i] = MusicUi.pill(a, JourneyLogic.DECADES[i], false);
            PhoneNowPlaying.tap(decs[i], () -> { dec[d] = !dec[d]; MusicUi.style(decs[d], dec[d]); });
        }
        parts.add(section("ZEITRAUM", pillRows(decs, 4)));

        final TextView[] lens = new TextView[JourneyLogic.LENGTHS.length];
        for (int i = 0; i < lens.length; i++) {
            final int l = i;
            lens[i] = MusicUi.pill(a, JourneyLogic.LENGTHS[i] + " Min.", i == len);
            PhoneNowPlaying.tap(lens[i], () -> { len = l; for (int j = 0; j < lens.length; j++) MusicUi.style(lens[j], j == l); });
        }
        parts.add(section("LÄNGE", pillRows(lens, 3)));

        TextView go = Ui.text(a, "Reise starten", P.T_LEAD, 0xFF000000, Ui.BOLD);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.box(0xFFFFFFFF, 25, 0, 0));
        PhoneNowPlaying.tap(go, () -> start(sb.getProgress()));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, Ui.dp(50));
        gl.topMargin = Ui.dp(P.S3);
        parts.add(go);

        for (View v : parts) body.addView(v, v == go ? gl : new LinearLayout.LayoutParams(-1, -2));
        // calm entrance: the blocks drift up one after the other while the sheet slides in
        for (int i = 0; i < parts.size(); i++) {
            View v = parts.get(i);
            v.setAlpha(0f);
            v.setTranslationY(Ui.dp(10));
            v.animate().alpha(1f).translationY(0).setStartDelay(140 + 60L * i).setDuration(280).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        }
        PhoneSheet.of(a).header(null, "Klang-Reise", "Eine Reise durch deine Musik").body(body).show();
    }

    private View section(String label, View content) {
        LinearLayout s = new LinearLayout(a);
        s.setOrientation(LinearLayout.VERTICAL);
        TextView k = Ui.text(a, label, P.T_TAB, Ui.INK3, Ui.BOLD);
        k.setLetterSpacing(.12f);
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-2, -2);
        kl.topMargin = Ui.dp(P.S2);
        kl.bottomMargin = Ui.dp(P.S1);
        s.addView(k, kl);
        s.addView(content, new LinearLayout.LayoutParams(-1, -2));
        return s;
    }

    /** Pills in rows of `per`, equal widths; the last row keeps the same pill width. */
    private LinearLayout pillRows(TextView[] pills, int per) {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < pills.length; i += per) {
            LinearLayout r = new LinearLayout(a);
            for (int j = 0; j < per; j++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(38), 1f);
                if (j < per - 1) lp.rightMargin = Ui.dp(P.S1);
                r.addView(i + j < pills.length ? pills[i + j] : new View(a), lp);
            }
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rl.topMargin = Ui.dp(P.S1);
            col.addView(r, rl);
        }
        return col;
    }

    private void start(int slider) {
        final int minutes = JourneyLogic.LENGTHS[len], m = mood;
        final String years = JourneyLogic.yearsQuery(dec);
        a.closeOverlay();
        PhoneTrackMenu.say(a, "Klang-Reise wird zusammengestellt …");
        IO.execute(() -> {
            try {
                List<JSONObject> items = new MusicApi(a.jf).list("/Items?userId=" + a.jf.user() + "&IncludeItemTypes=Audio&Recursive=true&SortBy=Random&Limit=600"
                        + years + a.jf.musicScope() + MusicApi.TRACKS);
                List<JourneyLogic.Cand> pool = new ArrayList<>();
                Map<String, JSONObject> byId = new HashMap<>();
                for (JSONObject o : items) {
                    JSONArray ar = o.optJSONArray("Artists"), g = o.optJSONArray("Genres");
                    StringBuilder gs = new StringBuilder();
                    for (int i = 0; g != null && i < g.length(); i++) gs.append(g.optString(i)).append(' ');
                    String id = o.optString("Id");
                    byId.put(id, o);
                    pool.add(new JourneyLogic.Cand(id, ar != null && ar.length() > 0 ? ar.optString(0) : o.optString("AlbumArtist", ""), gs.toString(),
                            o.optInt("ProductionYear"), o.optLong("RunTimeTicks") / 10_000L));
                }
                List<JourneyLogic.Cand> j = JourneyLogic.build(pool, m, slider, minutes, new Random());
                List<AudioPlayer.Track> tracks = new ArrayList<>();
                for (JourneyLogic.Cand c : j) tracks.add(AudioPlayer.Track.of(byId.get(c.id)));
                final String title = JourneyLogic.title(m, minutes);
                a.runOnUiThread(() -> {
                    if (a.isDestroyed()) return;
                    if (tracks.size() < 5) { PhoneTrackMenu.say(a, "Dazu gibt es nicht genug Musik. Wähle weniger Zeiträume."); return; }
                    AudioPlayer.get(a, a.jf).playJourney(tracks, title);
                });
            } catch (Exception e) {
                a.runOnUiThread(() -> PhoneTrackMenu.say(a, "Keine Verbindung zum Server."));
            }
        });
    }
}
