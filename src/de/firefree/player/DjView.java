package de.firefree.player;

import android.app.Activity;
import android.content.Intent;
import android.speech.RecognizerIntent;
import android.text.Spannable;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.List;

/**
 * The DJ's page on TV and phone: his light, what he says (word by word while he speaks), the song and what can be asked of him.
 * Leaving it keeps the DJ going; it closes by itself when the DJ ends.
 */
final class DjView extends Screen implements AudioPlayer.Listener {
    private static final int DIM = 0x59FFFFFF, TV_LEFT = 430; // TV: width of the left side; the light's layer beside it lies over everything
    private final Activity act;
    private final boolean tv;
    private final Dj dj;
    private final AudioPlayer ap;
    private final Runnable close;
    private final KiLight light;
    private final View orb; // only as large as the light: a whole page redrawn 60 times a second is too much for the Fire TV
    private final TextView title, said, song, artist, voice;
    private final RoundImage cover;
    private final LinearLayout songRow;
    private final Ico play;
    private LinearLayout col, left, right; // phone: left = head and light, right = the rest; one above the other, side by side when it lies
    private View slot;                     // phone: the light's own place, nothing else is drawn there
    private PhoneNowPlaying.Seek seek;     // phone only
    private TextView now, total;
    private final Dpad.Line songLine = new Dpad.Line(), askLine = new Dpad.Line();
    private final ForegroundColorSpan rest = new ForegroundColorSpan(DIM);
    private String shownText, shownId = "";
    private int lit = -1;
    private boolean on;
    private View savedFocus;

    /** `player` opens the full player, `close` leaves the page. */
    DjView(Activity a, Jf jf, Runnable player, Runnable close) {
        super(a);
        act = a;
        tv = a instanceof MainActivity;
        this.close = close;
        dj = Dj.of(a, jf);
        ap = AudioPlayer.get(a, jf);
        setBackgroundColor(0xFF000000);
        setClickable(true);
        setClipChildren(false);

        light = new KiLight(a, LoopLogic.BIG, dj::level);
        orb = new View(a);
        orb.setBackground(light);
        addView(orb, new LayoutParams(0, 0));

        int edge = tv ? Dim.EDGE : P.EDGE;
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setPadding(Ui.dp(edge), tv ? Ui.dp(Dim.BAR_TOP + Dim.S1) : P.top + Ui.dp(P.TOP_GAP), Ui.dp(edge), tv ? Ui.dp(Dim.U40) : P.bottom + Ui.dp(P.S3));
        addView(col, new LayoutParams(-1, -1));
        left = right = col;
        if (!tv) {
            for (int i = 0; i < 2; i++) {
                LinearLayout l = new LinearLayout(a);
                l.setOrientation(LinearLayout.VERTICAL);
                l.setClipChildren(false);
                col.addView(l);
                if (i == 0) left = l; else right = l;
            }
        }

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        if (!tv) {
            Ico down = new Ico(a, Ico.DOWN, 24);
            down.setContentDescription("Schließen");
            PhoneNowPlaying.tap(down, close);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44));
            dl.leftMargin = -Ui.dp(Dim.S1H);
            head.addView(down, dl);
        }
        TextView name = Ui.text(a, "DJ", tv ? Dim.T_ROW : P.T_ROW, Ui.TEXT, Ui.BOLD);
        head.addView(name, new LinearLayout.LayoutParams(-2, -2));
        title = MusicUi.text(a, "", tv ? Dim.T_ROW : P.T_ROW, 0xB3FFFFFF, Ui.MEDIUM);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S1H);
        head.addView(title, tl);
        left.addView(head, new LinearLayout.LayoutParams(tv ? Ui.dp(TV_LEFT) : -1, -2));
        if (!tv) {
            left.addView(slot = new View(a), new LinearLayout.LayoutParams(-1, 0, 1f));
            slot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> post(this::placeOrb));
        }

        said = Ui.text(a, "", Dim.T_PAGE, Ui.TEXT, Ui.BOLD);
        said.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        if (!tv && android.os.Build.VERSION.SDK_INT >= 26) said.setAutoSizeTextTypeUniformWithConfiguration(Ui.dp(13), Ui.dp(27), Ui.dp(1), android.util.TypedValue.COMPLEX_UNIT_PX); // its place is fixed, so the words give way
        said.setLineSpacing(0, 1.12f);
        said.setEllipsize(TextUtils.TruncateAt.END);
        said.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(tv ? Ui.dp(TV_LEFT) : -1, 0, 1f);
        sl.bottomMargin = Ui.dp(tv ? Dim.S2 : P.S3);
        right.addView(said, sl);

        // ---- the song
        LinearLayout row = songRow = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        LinearLayout open = new LinearLayout(a);
        open.setGravity(Gravity.CENTER_VERTICAL);
        open.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(tv ? 16 : 4), Ui.dp(Dim.S1));
        cover = new RoundImage(a, Ui.dp(Dim.R_SMALL));
        int cs = tv ? 52 : 56;
        open.addView(cover, new LinearLayout.LayoutParams(Ui.dp(cs), Ui.dp(cs)));
        LinearLayout tt = new LinearLayout(a);
        tt.setOrientation(LinearLayout.VERTICAL);
        song = MusicUi.text(a, "", tv ? Dim.T_LEAD : P.T_LEAD, Ui.TEXT, Ui.BOLD);
        artist = MusicUi.text(a, "", tv ? Dim.T_BODY : P.T_BODY, 0xB3FFFFFF, Ui.REGULAR);
        tt.addView(song);
        tt.addView(artist);
        LinearLayout.LayoutParams ttl = new LinearLayout.LayoutParams(0, -2, 1f);
        ttl.leftMargin = Ui.dp(Dim.S1H);
        open.addView(tt, ttl);
        open.setContentDescription("Player öffnen");
        button(open, Dim.R_CARD, 1.02f, player);
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(tv ? Ui.dp(TV_LEFT - 106) : 0, -2, tv ? 0 : 1f);
        ol.leftMargin = -Ui.dp(Dim.S1);
        row.addView(open, ol);
        play = MusicUi.round(a, Ico.PAUSE, 44, 20, true);
        Ico next = MusicUi.round(a, Ico.NEXT, 44, 20, false);
        next.setContentDescription("Nächstes Lied");
        button(play, 22, Focus.SCALE, ap::toggle);
        button(next, 22, Focus.SCALE, ap::next);
        Ico prev = null;
        if (!tv) {
            prev = MusicUi.round(a, Ico.PREV, 44, 20, false);
            prev.setContentDescription("Vorheriges Lied");
            button(prev, 22, Focus.SCALE, ap::prev);
        }
        for (View b : new View[] {prev, play, next}) {
            if (b == null) continue;
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44));
            bl.leftMargin = Ui.dp(tv ? 12 : 8);
            row.addView(b, bl);
        }
        songLine.add(open).add(play).add(next);
        right.addView(row, new LinearLayout.LayoutParams(-1, -2));
        if (!tv) addSeek(line(right, 4));

        // ---- what can be asked of him
        LinearLayout asks = line(right, tv ? 18 : 8);
        Intent mic = mic();
        if (!tv && mic.resolveActivity(a.getPackageManager()) != null) {
            pill(asks, "Wunsch sprechen", true, () -> { try { a.startActivityForResult(mic, MusicExtras.VOICE_REQUEST); } catch (Exception ignored) {} });
            pill(asks, "Tippen", false, this::typeWish);
        } else pill(asks, "Wunsch", true, this::typeWish);
        if (!tv) asks = line(right, 10);
        pill(asks, "Mehr davon", false, dj::more);
        pill(asks, "Andere Richtung", false, () -> dj.other(false));
        if (!tv) asks = line(right, 10);
        voice = pill(asks, "", false, () -> dj.setVoice(!dj.voice()));
        pill(asks, "Beenden", false, dj::stop);
    }

    /** The full player's bar, with the time on both sides. */
    private void addSeek(LinearLayout l) {
        l.setGravity(Gravity.CENTER_VERTICAL);
        now = Ui.text(act, "0:00", Dim.T_TAG, 0xB8FFFFFF, Ui.REGULAR);
        total = Ui.text(act, "0:00", Dim.T_TAG, 0xB8FFFFFF, Ui.REGULAR);
        total.setGravity(Gravity.END);
        seek = new PhoneNowPlaying.Seek(act);
        l.addView(now, new LinearLayout.LayoutParams(Ui.dp(40), -2));
        l.addView(seek, new LinearLayout.LayoutParams(0, Ui.dp(28), 1f));
        l.addView(total, new LinearLayout.LayoutParams(Ui.dp(40), -2));
        seek.listener = new PhoneNowPlaying.Seek.Listener() {
            @Override public void scrub(float f) { now.setText(AudioLogic.clock((long) (f * ap.durationMs()))); }
            @Override public void commit(float f) { ap.seekTo((long) (f * ap.durationMs())); }
        };
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            removeCallbacks(this);
            if (!on) return;
            long pos = ap.positionMs(), dur = ap.durationMs();
            if (!seek.scrubbing()) { seek.set(dur > 0 ? (float) pos / dur : 0); now.setText(AudioLogic.clock(pos)); }
            total.setText(AudioLogic.clock(dur));
            if (ap.wantsPlay()) postDelayed(this, 250);
        }
    };

    private static Intent mic() {
        return new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE").putExtra(RecognizerIntent.EXTRA_PROMPT, "Worauf hast du Lust?");
    }

    private void typeWish() {
        if (tv) TvKeyboard.ask(act, "Worauf hast du Lust?", "", dj::wish);
        else PhoneTrackMenu.askLine((PhoneActivity) act, "Worauf hast du Lust?", "z. B. ruhiger Rap aus den 2000ern", "Los", dj::wish);
    }

    private LinearLayout line(LinearLayout col, int top) {
        LinearLayout l = new LinearLayout(act);
        l.setClipChildren(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(top);
        col.addView(l, lp);
        return l;
    }

    private TextView pill(LinearLayout parent, String s, boolean white, Runnable go) {
        TextView t = MusicUi.pill(act, s, white);
        int h = tv ? Dim.CTRL : P.CTA;
        if (!tv) t.setBackground(white ? Ui.box(0xFFFFFFFF, h / 2f, 0, 0) : Glass.panel(h / 2f));
        button(t, h / 2f, Focus.SCALE, go);
        LinearLayout.LayoutParams lp = tv ? new LinearLayout.LayoutParams(-2, Ui.dp(h)) : new LinearLayout.LayoutParams(0, Ui.dp(h), 1f);
        if (parent.getChildCount() > 0) lp.leftMargin = Ui.dp(Dim.S1H);
        parent.addView(t, lp);
        askLine.add(t);
        return t;
    }

    private void button(View v, float radius, float scale, Runnable go) {
        Focus.make(v, radius, scale, true);
        if (tv) Press.click(v, scale, .94f, go); else PhoneNowPlaying.tap(v, go);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (!tv) { post(() -> arrange(w > h, w, h)); return; }
        float r = h * .30f;
        LayoutParams lp = new LayoutParams(Math.round(r / .375f), Math.round(r / .375f)); // the threads keep inside it, however loud
        lp.leftMargin = Math.round(w * .765f) - lp.width / 2;
        lp.topMargin = Math.round(h * .42f) - lp.height / 2;
        post(() -> { orb.setLayoutParams(lp); light.raise(this, new LayoutParams(lp), 0, 0); }); // the layer keeps it at 4K
    }

    /** Phone. Upright: light, words, song, buttons, the words in a fixed height. Lying: light and song on the left, the rest on the right. */
    private void arrange(boolean lies, int w, int h) {
        cover.setVisibility(lies && w < Ui.dp(760) ? GONE : VISIBLE); // else no room for the title
        android.view.WindowInsets in = getRootWindowInsets(); // lying, the buttons of the system may be at the side
        col.setPadding(Ui.dp(P.EDGE) + (in == null ? 0 : in.getSystemWindowInsetLeft()), P.top + Ui.dp(P.TOP_GAP), Ui.dp(P.EDGE) + (in == null ? 0 : in.getSystemWindowInsetRight()), P.bottom + Ui.dp(lies ? P.S1 : P.S3));
        col.setOrientation(lies ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        left.setLayoutParams(lies ? new LinearLayout.LayoutParams(0, -1, 45) : new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout.LayoutParams rp = lies ? new LinearLayout.LayoutParams(0, -1, 55) : new LinearLayout.LayoutParams(-1, -2);
        if (lies) rp.leftMargin = Ui.dp(P.S3);
        right.setLayoutParams(rp);
        LinearLayout.LayoutParams sl = lies ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(-1, Math.min(Ui.dp(150), Math.round(h * .16f)));
        sl.bottomMargin = Ui.dp(lies ? 0 : P.S1);
        said.setLayoutParams(sl);
        LinearLayout home = lies ? left : right;
        if (songRow.getParent() != home) {
            ((LinearLayout) songRow.getParent()).removeView(songRow);
            home.addView(songRow, lies ? 2 : 1);
        }
    }

    /** The light's square is as large as its place allows; the threads keep inside it, however loud. */
    private void placeOrb() {
        int size = Math.min(slot.getWidth(), slot.getHeight());
        android.graphics.Rect at = new android.graphics.Rect(0, 0, slot.getWidth(), slot.getHeight());
        offsetDescendantRectToMyCoords(slot, at);
        LayoutParams lp = new LayoutParams(size, size), was = (LayoutParams) orb.getLayoutParams();
        lp.leftMargin = at.centerX() - size / 2;
        lp.topMargin = at.centerY() - size / 2;
        if (lp.width != was.width || lp.leftMargin != was.leftMargin || lp.topMargin != was.topMargin) orb.setLayoutParams(lp);
    }

    // ------------------------------------------------------------------ what is shown

    private void sync() {
        if (!on) return;
        if (!dj.active()) { on = false; post(close); return; }
        title.setText(dj.title);
        voice.setText(dj.voice() ? "Stimme an" : "Stimme aus");
        AudioPlayer.Track t = ap.current();
        boolean ours = t != null && Dj.NAME.equals(ap.journey);
        if (!tv) { ((View) seek.getParent()).setVisibility(ours ? VISIBLE : INVISIBLE); clock.run(); }
        songRow.setVisibility(ours ? VISIBLE : INVISIBLE); // not a song of someone else's queue while he is still choosing
        play.setKind(ap.wantsPlay() ? Ico.PAUSE : Ico.PLAY);
        play.setContentDescription(ap.wantsPlay() ? "Pause" : "Abspielen");
        if (ours && !t.id().equals(shownId)) {
            shownId = t.id();
            song.setText(t.title);
            artist.setText(t.artist);
            PhoneNowPlaying.art(cover, t, MusicUi.pic(t.it, 56));
        }
        if (!dj.text.equals(shownText)) {
            shownText = dj.text;
            int n = shownText.length();
            float size = tv ? n < 90 ? 32 : n < 190 ? 25 : n < 330 ? 20 : 17 : n < 90 ? 22 : n < 190 ? 18 : 15; // phone: only below Android 8, else it fits itself
            if (tv || android.os.Build.VERSION.SDK_INT < 26) said.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(size));
            said.setText(shownText, TextView.BufferType.SPANNABLE);
            lit = -1;
            said.setAlpha(0f);
            said.animate().alpha(1f).setDuration(260).start();
        }
        light.set(dj.busy() ? LoopLogic.THINK : LoopLogic.ANSWER);
        light.rest(!ap.wantsPlay() && !dj.speaking() && !dj.busy());
        words.run();
    }

    /** The words light up as they are spoken. */
    private final Runnable words = new Runnable() {
        @Override public void run() {
            removeCallbacks(this);
            if (!on || shownText == null) return;
            int n = Math.min(shownText.length(), TasteLogic.spoken(shownText, dj.part()));
            if (n != lit) {
                lit = n;
                Spannable s = (Spannable) said.getText();
                if (n >= s.length()) s.removeSpan(rest); else s.setSpan(rest, n, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (dj.speaking()) postDelayed(this, 60);
        }
    };

    @Override public void changed(int what) { sync(); }

    // ------------------------------------------------------------------ Screen

    @Override void resume() {
        on = true;
        dj.page = this::sync;
        ap.addListener(this);
        post(this::sync); // may close the page: not while the activity is still putting it on
    }

    @Override void pause() {
        on = false;
        dj.page = null;
        dj.still();
        ap.removeListener(this);
        light.rest(true);
    }

    void firstFocus() { askLine.enter(true, 0); }

    @Override void rememberFocus() { savedFocus = act.getCurrentFocus(); }
    @Override void restoreFocus() { if (savedFocus != null && savedFocus.isShown()) savedFocus.requestFocus(); else firstFocus(); }

    @Override boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (!Dpad.isArrow(k)) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        View f = act.getCurrentFocus();
        List<Dpad.Block> blocks = Arrays.asList(songLine, askLine);
        if (f == null || !Dpad.dispatch(blocks, k, f)) firstFocus();
        return true;
    }
}
