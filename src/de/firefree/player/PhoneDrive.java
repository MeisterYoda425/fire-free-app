package de.firefree.player;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.speech.RecognizerIntent;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Driving mode: black page, very large buttons (back, pause, next, speak, DJ), cover and title. Nothing to read beyond that;
 * the screen stays on and the page turns with the phone. Opened from Music, from Läuft gerade or by DriveReceiver.
 */
final class PhoneDrive extends Screen implements AudioPlayer.Listener {
    static final int VOICE_REQUEST = 4713; // PhoneActivity.onActivityResult
    private final PhoneActivity a;
    private final AudioPlayer ap;
    private final LinearLayout col, info, controls;
    private final RoundImage cover;
    private final TextView title, artist, dj;
    private final Ico play;
    private String shown = "";

    PhoneDrive(PhoneActivity a) {
        super(a);
        this.a = a;
        ap = AudioPlayer.get(a, a.jf);
        setBackgroundColor(0xFF000000);
        setClickable(true); // nothing below reacts
        setKeepScreenOn(true);

        col = new LinearLayout(a);
        addView(col, new LayoutParams(-1, -1));
        info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.CENTER);
        cover = new RoundImage(a, Ui.dp(P.R_PANEL));
        info.addView(cover, new LinearLayout.LayoutParams(Ui.dp(200), Ui.dp(200)));
        title = big("", 30, 0xFFFFFFFF, 2);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = Ui.dp(P.S2);
        info.addView(title, tl);
        artist = big("", 20, 0xFFE0E0E6, 1);
        info.addView(artist, new LinearLayout.LayoutParams(-1, -2));

        controls = new LinearLayout(a);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER);
        round(row, Ico.PREV, "Zurück", 88, false, ap::prev);
        play = round(row, Ico.PLAY, "Wiedergabe oder Pause", 120, true, () -> { if (ap.hasTrack()) ap.toggle(); });
        round(row, Ico.NEXT, "Weiter", 88, false, ap::next);
        controls.addView(row, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout two = new LinearLayout(a);
        pill(two, "Sprechen", this::speak);
        dj = pill(two, "DJ", this::startDj);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
        pl.topMargin = Ui.dp(P.S3);
        controls.addView(two, pl);

        Ico back = new Ico(a, Ico.LEFT, 28);
        back.setContentDescription("Fahrmodus beenden");
        back.setColor(0xFFFFFFFF);
        back.setBackground(Ui.oval(0xFF26262A, 0, 0));
        PhoneNowPlaying.tap(back, a::back);
        LayoutParams bl = new LayoutParams(Ui.dp(56), Ui.dp(56), Gravity.TOP | Gravity.START);
        bl.leftMargin = Ui.dp(P.EDGE);
        bl.topMargin = P.top + Ui.dp(P.TOP_GAP);
        addView(back, bl);
        ap.addListener(this);
    }

    private TextView big(String s, int size, int color, int lines) {
        TextView t = Ui.text(a, s, size, color, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(lines);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    private Ico round(LinearLayout row, int icon, String says, int dp, boolean main, Runnable go) {
        Ico v = new Ico(a, icon, dp * 2 / 5);
        v.setContentDescription(says);
        v.setColor(main ? 0xFF000000 : 0xFFFFFFFF);
        v.setBackground(Ui.oval(main ? 0xFFFFFFFF : 0xFF26262A, 0, 0));
        PhoneNowPlaying.tap(v, go);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(dp), Ui.dp(dp));
        l.leftMargin = l.rightMargin = Ui.dp(P.S1 / 2);
        row.addView(v, l);
        return v;
    }

    private TextView pill(LinearLayout row, String label, Runnable go) {
        TextView t = big(label, 22, 0xFFFFFFFF, 1);
        t.setBackground(Ui.box(0xFF26262A, 36, 0, 0));
        PhoneNowPlaying.tap(t, go);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, Ui.dp(72), 1f);
        if (row.getChildCount() > 0) l.leftMargin = Ui.dp(P.GAP);
        row.addView(t, l);
        return t;
    }

    /** Say what to play; the words go to the same search as "spiel … auf Fire Free" in the car. */
    private void speak() {
        try {
            a.startActivityForResult(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE").putExtra(RecognizerIntent.EXTRA_PROMPT, "Was soll laufen?"), VOICE_REQUEST);
        } catch (Exception e) { PhoneTrackMenu.say(a, "Auf diesem Gerät gibt es keine Spracheingabe"); }
    }

    private void startDj() {
        Dj d = Dj.of(a, a.jf);
        if (!d.active()) d.start(); // he stays in the background: this page is the one for the road
        paint();
    }

    private void paint() {
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
        dj.setTextColor(Dj.on() ? 0xFF1ED760 : 0xFFFFFFFF);
        AudioPlayer.Track t = ap.current();
        String key = t == null ? "" : t.id() + '\n' + t.title;
        if (t != null && key.equals(shown)) return;
        shown = key;
        cover.setVisibility(t == null ? INVISIBLE : VISIBLE);
        title.setText(t == null ? "Nichts spielt" : t.title);
        artist.setText(t == null ? "" : t.artist.isEmpty() ? t.album : t.artist);
        if (t != null) PhoneNowPlaying.art(cover, t, MusicUi.pic(t.it, 300));
    }

    /** Upright: title above the buttons. Lying: side by side. */
    private void arrange(int w, int h) {
        boolean lies = w > h;
        android.view.WindowInsets in = getRootWindowInsets(); // lying, the buttons of the system may be at the side
        col.setPadding(Ui.dp(P.EDGE) + (in == null ? 0 : in.getSystemWindowInsetLeft()), P.top + Ui.dp(lies ? P.S1 : 72), Ui.dp(P.EDGE) + (in == null ? 0 : in.getSystemWindowInsetRight()), P.bottom + Ui.dp(lies ? P.S1 : P.S3));
        col.setOrientation(lies ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        col.removeAllViews();
        info.setPadding(lies ? Ui.dp(64) : 0, 0, 0, 0); // beside the back button
        col.addView(info, lies ? new LinearLayout.LayoutParams(0, -1, 40) : new LinearLayout.LayoutParams(-1, 0, 1));
        col.addView(controls, lies ? new LinearLayout.LayoutParams(0, -1, 60) : new LinearLayout.LayoutParams(-1, -2));
        int side = Math.max(Ui.dp(96), lies ? Math.min(w * 40 / 100 - Ui.dp(96), h - Ui.dp(180)) : Math.min(w - Ui.dp(2 * P.EDGE), h - Ui.dp(490)));
        cover.setLayoutParams(new LinearLayout.LayoutParams(side, side));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        post(() -> arrange(w, h)); // not while this layout pass runs
    }

    @Override public void changed(int what) { paint(); }

    @Override boolean handleKey(android.view.KeyEvent e) { return false; } // Back leaves the page

    @Override void resume() {
        a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR);
        paint();
    }

    @Override void pause() {} // also the speech dialog pauses the app: turning back here would flip the page; push() and destroy() do it

    @Override void destroy() {
        a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        ap.removeListener(this);
    }
}
