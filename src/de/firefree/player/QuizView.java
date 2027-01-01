package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Music quiz (TV and phone). The clips play in a MediaPlayer of their own that reports nothing to the server: no play counts, no
 * listening log, and the music player's queue stays where it was, paused.
 */
final class QuizView extends Screen {
    private final Activity a;
    private final Jf jf;
    private final boolean tv;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout col;
    private final Random random = new Random();
    private final AudioManager audio;

    private int players = 1;
    private boolean everything; // all songs instead of the often heard and favourite ones
    private List<QuizLogic.Question> left = new ArrayList<>(); // still to ask; the spares at the end replace songs that do not play
    private int turns, turn;
    private int[] score;
    private QuizLogic.Question q;
    private MediaPlayer mp;
    private long startedAt; // 0: the clip does not sound yet
    private boolean answered, destroyed, resumed, waiting; // waiting: the next turn is due
    private int load; // a newer start makes older answers void
    private final List<TextView> answers = new ArrayList<>();
    private View first;
    private final AudioPlayer ap;
    /** The notification or a headset must not start the music under a question. */
    private final AudioPlayer.Listener quiet = what -> hush();

    QuizView(Activity a, Jf jf) {
        super(a);
        this.a = a;
        this.jf = jf;
        tv = PhoneActivity.isTv(a);
        audio = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
        setBackgroundColor(0xFF000000);
        setClickable(true);
        setKeepScreenOn(true);
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(Ui.dp(P.EDGE), Ui.dp(P.EDGE), Ui.dp(P.EDGE), Ui.dp(P.EDGE));
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.setFillViewport(true);
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));
        ap = AudioPlayer.get(a, jf);
        ap.pause();
        ap.addListener(quiet);
        setup();
    }

    private void hush() { if (resumed && ap.wantsPlay()) ap.pause(); }

    // ------------------------------------------------------------------ pages (each one rebuilds the column)
    private void page() {
        col.removeAllViews();
        answers.clear();
        first = null;
    }

    private TextView line(String s, int size, int color) {
        TextView t = Ui.text(a, s, size, color, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(3);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.bottomMargin = Ui.dp(P.S2);
        col.addView(t, l);
        return t;
    }

    private TextView button(LinearLayout row, String s, boolean chosen, int width, Runnable go) {
        TextView t = Ui.text(a, s, 18, chosen ? 0xFF000000 : 0xFFFFFFFF, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(Ui.dp(P.S2), Ui.dp(P.S1), Ui.dp(P.S2), Ui.dp(P.S1));
        t.setBackground(Ui.box(chosen ? 0xFFFFFFFF : 0xFF1C1C1E, P.R_CARD, 0, 0));
        t.setMinHeight(Ui.dp(56));
        Focus.make(t, P.R_CARD, Focus.SCALE, true);
        if (tv) Press.click(t, Focus.SCALE, .94f, go); else PhoneNowPlaying.tap(t, go);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(width), -2);
        l.setMargins(Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1), Ui.dp(P.S1));
        row.addView(t, l);
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER);
        r.setClipChildren(false);
        col.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private void focus(View v) {
        first = v;
        v.post(v::requestFocus);
    }

    private void setup() {
        page();
        line("Musik-Quiz", P.T_HERO, 0xFFFFFFFF);
        line("Spieler", P.T_BODY, 0xFF9A9AA4);
        LinearLayout r = row();
        for (int i = 1; i <= 4; i++) {
            final int n = i;
            TextView t = button(r, String.valueOf(i), i == players, 64, () -> { players = n; setup(); });
            if (i == players) focus(t);
        }
        button(row(), everything ? "Alle Lieder" : "Oft gehört und Favoriten", false, 280, () -> { everything = !everything; setup(); });
        button(row(), "Start", true, 280, this::start);
    }

    private void message(String s) {
        page();
        line(s, P.T_ROW, 0xFFFFFFFF);
        focus(button(row(), "Zurück", false, 200, this::setup));
    }

    private void start() {
        final int g = ++load;
        page();
        line("Lädt …", P.T_ROW, 0xFF9A9AA4);
        final boolean all = everything;
        final int count = players * QuizLogic.ROUNDS;
        Img.POOL.execute(() -> {
            try {
                String base = "/Items?userId=" + jf.user() + "&IncludeItemTypes=Audio&Recursive=true&Fields=Genres&EnableImages=false" + jf.musicScope();
                List<QuizLogic.Song> any = songs(base + "&SortBy=Random&Limit=600", 0), pool = any;
                if (!all) {
                    Map<String, QuizLogic.Song> m = new HashMap<>();
                    for (QuizLogic.Song s : songs(base + "&Filters=IsFavorite&SortBy=Random&Limit=400", 0)) m.put(s.id, s);
                    for (QuizLogic.Song s : songs(base + "&Filters=IsPlayed&SortBy=PlayCount&SortOrder=Descending&Limit=400", 2)) m.put(s.id, s);
                    pool = new ArrayList<>(m.values());
                }
                List<QuizLogic.Question> qs = QuizLogic.questions(pool, any, count + 5, Calendar.getInstance().get(Calendar.YEAR), new Random());
                ui.post(() -> {
                    if (destroyed || g != load) return;
                    if (qs.size() < players) { message(all ? "Zu wenige Lieder für ein Quiz." : "Noch zu wenige oft gehörte Lieder. Nimm „Alle Lieder“."); return; }
                    left = qs;
                    turns = Math.min(count, qs.size() / players * players); // everybody gets the same number
                    turn = 0;
                    score = new int[players];
                    next();
                });
            } catch (Exception e) { ui.post(() -> { if (!destroyed && g == load) message("Keine Verbindung zum Server."); }); }
        });
    }

    /** Songs with at least `plays` plays. */
    private List<QuizLogic.Song> songs(String path, int plays) throws Exception {
        JSONArray items = new JSONObject(jf.http("GET", path, null, 20_000)).optJSONArray("Items");
        List<QuizLogic.Song> out = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject o = items.getJSONObject(i), u = o.optJSONObject("UserData");
            String title = o.optString("Name").trim();
            if (title.isEmpty() || plays > 0 && (u == null || u.optInt("PlayCount") < plays)) continue;
            out.add(new QuizLogic.Song(o.getString("Id"), title, strings(o.optJSONArray("Artists")), o.optInt("ProductionYear"), strings(o.optJSONArray("Genres"))));
        }
        return out;
    }

    private static List<String> strings(JSONArray a) {
        List<String> l = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) if (!a.optString(i).isEmpty()) l.add(a.optString(i));
        return l;
    }

    private final Runnable advance = this::next;

    private void next() {
        waiting = false;
        ui.removeCallbacks(advance);
        stopClip();
        if (turn >= turns || left.isEmpty()) { end(); return; }
        if (players == 1) { ask(); return; }
        page();
        line("Runde " + (turn / players + 1) + " von " + turns / players, P.T_BODY, 0xFF9A9AA4);
        focus(button(row(), "Spieler " + (turn % players + 1), true, 280, this::ask));
    }

    private void ask() {
        q = left.remove(0);
        answered = false;
        page();
        line((players > 1 ? "Spieler " + (turn % players + 1) + " · " : "") + (turn / players + 1) + " von " + turns / players + " · " + score[turn % players] + " Punkte", P.T_BODY, 0xFF9A9AA4);
        line(q.kind == QuizLogic.TITLE ? "Wie heißt das Lied?" : q.kind == QuizLogic.ARTIST ? "Wer singt das?" : "Aus welchem Jahr ist das?", P.T_HERO, 0xFFFFFFFF);
        LinearLayout r = null;
        int per = tv ? 2 : 1;
        for (int i = 0; i < q.answers.length; i++) {
            if (i % per == 0) r = row();
            final int n = i;
            answers.add(button(r, q.answers[i], false, tv ? 360 : 300, () -> answer(n)));
        }
        focus(answers.get(0));
        play();
    }

    private void play() {
        stopClip();
        if (!resumed) return; // resume() starts it
        final MediaPlayer p = new MediaPlayer();
        if (android.util.Log.isLoggable("ffleise", android.util.Log.DEBUG)) p.setVolume(.03f, .03f); // as in AudioPlayer.setVol
        mp = p;
        p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        Map<String, String> h = new HashMap<>();
        h.put("Authorization", jf.auth()); // header only: the token is in no address
        h.put("android-allow-cross-domain-redirect", "0");
        p.setOnPreparedListener(x -> { // past the intro; the clock starts when it sounds, not while it still seeks
            if (mp != p) return;
            if (p.getDuration() > 60_000) p.seekTo(p.getDuration() * 3 / 10); else sound(p);
        });
        p.setOnSeekCompleteListener(x -> sound(p));
        p.setOnErrorListener((x, w, e) -> { if (mp == p) failed.run(); return true; });
        try {
            p.setDataSource(a, Uri.parse(Jf.base + "/Audio/" + q.song.id + "/universal?userId=" + jf.user() + "&deviceId=" + jf.deviceId + "-quiz"
                    + "&container=mp3,aac,m4a,flac,ogg,wav&audioCodec=mp3&transcodingContainer=mp3&transcodingProtocol=http&maxStreamingBitrate=320000"), h);
            p.prepareAsync();
            ui.postDelayed(failed, 12_000);
        } catch (Exception e) { ui.post(failed); }
    }

    private void sound(MediaPlayer p) {
        if (mp != p || startedAt != 0) return;
        ui.removeCallbacks(failed); // until here a hanging load or jump gives the turn a spare song
        audio.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        p.start();
        startedAt = SystemClock.elapsedRealtime();
        ui.postDelayed(late, QuizLogic.LIMIT_MS);
    }

    private final Runnable late = () -> answer(-1);

    /** The song does not play: a spare takes its place, the turn stays. */
    private final Runnable failed = () -> {
        stopClip();
        if (destroyed || answered) return;
        if (!left.isEmpty()) ask(); else if (turn > 0) end(); else message("Das Lied lässt sich nicht abspielen.");
    };

    private void answer(int i) {
        if (answered || i >= 0 && startedAt == 0) return; // nothing heard yet: no points for a blind tap
        answered = true;
        score[turn % players] += QuizLogic.points(i == q.right, SystemClock.elapsedRealtime() - startedAt);
        stopClip();
        for (int k = 0; k < answers.size(); k++) {
            if (k != q.right && k != i) continue;
            answers.get(k).setBackground(Ui.box(k == q.right ? 0xFF1ED760 : 0xFFC0362C, P.R_CARD, 0, 0));
            answers.get(k).setTextColor(k == q.right ? 0xFF000000 : 0xFFFFFFFF);
        }
        turn++;
        waiting = true;
        ui.postDelayed(advance, 1800);
    }

    private void end() {
        page();
        line("Ergebnis", P.T_HERO, 0xFFFFFFFF);
        int place = 1;
        for (int p : QuizLogic.ranking(score)) line((players > 1 ? place++ + ". Spieler " + (p + 1) + " · " : "") + score[p] + " Punkte", P.T_ROW, 0xFFFFFFFF);
        LinearLayout r = row();
        focus(button(r, "Nochmal", true, 140, this::start));
        button(r, "Fertig", false, 140, ((Nav) a)::back);
    }

    private void stopClip() {
        ui.removeCallbacks(late);
        ui.removeCallbacks(failed);
        startedAt = 0;
        MediaPlayer p = mp;
        mp = null;
        if (p == null) return;
        Img.POOL.execute(p::release); // waits about 0.1 s for the media server: never on the main thread
        audio.abandonAudioFocus(null);
    }

    // ------------------------------------------------------------------ page life
    @Override boolean handleKey(KeyEvent e) {
        switch (e.getKeyCode()) { // no transport key may start or move the music under the quiz
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_MEDIA_PLAY: case KeyEvent.KEYCODE_MEDIA_PAUSE: case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_MEDIA_PREVIOUS: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_HEADSETHOOK: return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT: { // stays in its row (Right on "Start" jumped up to the player count)
                View f = a.getCurrentFocus();
                if (f == null || !(f.getParent() instanceof LinearLayout)) return false;
                LinearLayout r = (LinearLayout) f.getParent();
                View n = r.getChildAt(r.indexOfChild(f) + (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1));
                if (e.getAction() == KeyEvent.ACTION_DOWN && n != null && n.isFocusable()) n.requestFocus();
                return true;
            }
            default: return false;
        }
    }

    /** Back in front in the middle of a question: the clip starts again. */
    @Override void resume() {
        resumed = true;
        hush();
        if (waiting) next();
        else if (q != null && !answered && !answers.isEmpty() && mp == null) play();
    }

    @Override void pause() {
        resumed = false;
        ui.removeCallbacks(advance);
        stopClip();
    }

    void firstFocus() { if (first != null) first.requestFocus(); }

    @Override void restoreFocus() { firstFocus(); }

    @Override void destroy() {
        destroyed = true;
        ap.removeListener(quiet);
        ui.removeCallbacksAndMessages(null);
        stopClip();
    }
}
