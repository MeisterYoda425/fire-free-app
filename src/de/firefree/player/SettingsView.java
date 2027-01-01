package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Settings on the TV. Same options and the same preference keys as PhoneSettings (constants there): one column of rows under the
 * header, D-pad only. OK on a choice row opens a menu, OK on a switch flips it, on a start-page row OK shows / hides it and
 * left / right move it up / down in the list. Everything is stored at once in Jf.prefs.
 */
final class SettingsView extends Screen implements Zoner.Host {
    private final Activity act;
    private final Jf jf;
    private final Nav nav;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final Zoner zoner = new Zoner(this);
    private final Page page;
    private final Header header;
    private final LinearLayout box;
    private final Zoner.Zone headerZone = new Zoner.Zone("header"), listZone = new Zoner.Zone("list").cols(1);
    private final List<Runnable> painters = new ArrayList<>();
    private final int rowW = Ui.dp(Math.min(Ui.W - 2 * Dim.EDGE, 2 * Dim.U280));
    private LinearLayout rowsBox;
    private int rowsAt; // index in listZone.v of the first start-page row
    private TextView cacheV;
    private boolean destroyed;
    private View savedFocus;

    /** Marks a start-page row: the key it stands for. */
    private static final class RowTag { final String key; RowTag(String k) { key = k; } }

    SettingsView(Activity a, Jf jf, Nav nav) {
        super(a);
        this.act = a;
        this.jf = jf;
        this.nav = nav;
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        page = new Page(a);
        page.viewport = true;
        page.setFillViewport(false);
        LayoutParams pp = new LayoutParams(-1, -1);
        pp.topMargin = Ui.dp(Dim.U148);
        addView(page, pp);
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(Ui.dp(Dim.EDGE), Ui.dp(Dim.S1), Ui.dp(Dim.EDGE), Ui.dp(Dim.U60));
        page.content.addView(box, new LinearLayout.LayoutParams(-1, -2));

        TextView t = Ui.text(a, "Einstellungen", Dim.T_PAGE, Ui.TEXT, Ui.BOLD);
        LayoutParams tl = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tl.topMargin = Ui.dp(Dim.U100);
        addView(t, tl);

        header = new Header(a, true, -1, new Header.Cb() {
            @Override public void tab(int i) { nav.goTab(i); }
            @Override public boolean tabFocus(int i) { return false; }
            @Override public void search() { nav.openSearch(); }
            @Override public void avatar() { nav.showOverlay(Overlays.account(act, jf, nav)); }
            @Override public void back() { nav.back(); }
        });
        addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        header.bind(headerZone.v);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> header.setScrolled(y > 0));

        // ---- app update (GitHub release): value = "Update verfügbar · x" / status, OK checks or opens the install menu
        label("App");
        choice("Updates", () -> PlayerUpdater.summary(act), this::updateTap);
        TextView updNote = Ui.text(act, "", Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
        updNote.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.S0), Ui.dp(Dim.S2), 0);
        box.addView(updNote, new LinearLayout.LayoutParams(rowW, -2));
        painters.add(() -> { updNote.setText(PlayerUpdater.desc); updNote.setVisibility(PlayerUpdater.desc.isEmpty() ? GONE : VISIBLE); });
        PlayerUpdater.hook = () -> ui.post(() -> { if (!destroyed) paint(); });
        choice("Einstellungen abgleichen", () -> Sync.on(jf) ? "An" : "Aus", () -> Sync.toggle(act, jf, () -> { if (!destroyed) paint(); }));
        Sync.hook = () -> { if (destroyed) return; paint(); View f = act.getCurrentFocus(); buildRows(f != null && f.getTag() instanceof RowTag ? ((RowTag) f.getTag()).key : null); };

        // ---- playback
        label("Wiedergabe");
        choice("Standardqualität", () -> {
            int q = jf.prefs.getInt(PhoneSettings.QUALITY, 0);
            return q == 0 ? PhoneSettings.QUALITY_NAMES[0] : q == 1 ? PhoneSettings.QUALITY_NAMES[1] : q + "p";
        }, () -> pickInt("Standardqualität", PhoneSettings.QUALITY_NAMES, PhoneSettings.QUALITY_VALUES, PhoneSettings.QUALITY, 0));
        choice("Untertitel", () -> PhoneSettings.SUBS_NAMES[clamp(jf.prefs.getInt(PhoneSettings.SUBS, 0), 2)],
                () -> pickInt("Untertitel", PhoneSettings.SUBS_NAMES, null, PhoneSettings.SUBS, 0));
        choice("Audiosprache", () -> PhoneSettings.langLabel(jf.prefs.getString(PhoneSettings.AUDIO_LANG, "")), () -> pickLang(PhoneSettings.AUDIO_LANG, "Audiosprache"));
        choice("Untertitelsprache", () -> PhoneSettings.langLabel(jf.prefs.getString(PhoneSettings.SUB_LANG, "")), () -> pickLang(PhoneSettings.SUB_LANG, "Untertitelsprache"));
        toggle("Nächste Folge automatisch", PhoneSettings.AUTOPLAY_NEXT, true);
        choice("„Schaust du noch?“", () -> PhoneSettings.STILL_NAMES[PhoneSettings.indexOf(PhoneSettings.STILL_VALUES, jf.prefs.getInt(PhoneSettings.STILL, 4))],
                () -> pickInt("„Schaust du noch?“", PhoneSettings.STILL_NAMES, PhoneSettings.STILL_VALUES, PhoneSettings.STILL, 4));
        choice("Springen im Film", () -> jf.prefs.getInt(PhoneSettings.JUMP, 10) + " Sekunden",
                () -> pickInt("Springen im Film", PhoneSettings.JUMP_NAMES, PhoneSettings.JUMP_VALUES, PhoneSettings.JUMP, 10));
        toggle("Untertitel beim Zurückspringen", PhoneSettings.ECHO, true);
        choice("Intro überspringen", () -> PhoneSettings.INTRO_NAMES[clamp(jf.prefs.getInt(PhoneSettings.SKIP_INTRO, 0), 2)],
                () -> pickInt("Intro überspringen", PhoneSettings.INTRO_NAMES, null, PhoneSettings.SKIP_INTRO, 0));

        // ---- music
        label("Musik");
        choice("Überblenden", () -> PhoneSettings.CROSSFADE_NAMES[PhoneSettings.indexOf(PhoneSettings.CROSSFADE_VALUES, jf.prefs.getInt(PhoneSettings.CROSSFADE, 0))],
                () -> pickInt("Überblenden", PhoneSettings.CROSSFADE_NAMES, PhoneSettings.CROSSFADE_VALUES, PhoneSettings.CROSSFADE, 0));
        choice("Gleiche Lautstärke", () -> PhoneSettings.RG_NAMES[PhoneSettings.indexOf(PhoneSettings.RG_VALUES, jf.prefs.getInt(AudioPlayer.RG, 2))],
                () -> pickInt("Gleiche Lautstärke", PhoneSettings.RG_NAMES, PhoneSettings.RG_VALUES, AudioPlayer.RG, 2));
        choice("Springen im Hörbuch", () -> jf.prefs.getInt(AudioPlayer.JUMP_BOOK, 30) + " Sekunden",
                () -> pickInt("Springen im Hörbuch und im Podcast", PhoneSettings.JUMP_BOOK_NAMES, PhoneSettings.JUMP_BOOK_VALUES, AudioPlayer.JUMP_BOOK, 30));
        toggle("Künstler gut mischen", AudioPlayer.SMART_SHUFFLE, true);
        toggle("Lückenlos", PhoneSettings.GAPLESS, true);
        toggle("Danach ähnliche Titel", PhoneSettings.AUTOMIX, true);
        toggle("Neues von deinen Künstlern", Fresh.ON, true);
        choice("Stimme des DJs", () -> DjVoice.label(jf.prefs),
                this::pickVoice);
        choice("DJ erzählt", () -> TasteLogic.TELLS[clamp(jf.prefs.getInt(Dj.TELLS, 0), TasteLogic.TELLS.length - 1)],
                () -> pickInt("DJ erzählt etwas zum Lied", TasteLogic.TELLS, null, Dj.TELLS, 0));
        choice("Wecker", () -> {
            android.content.SharedPreferences ap = AlarmReceiver.prefs(act);
            return ap.getBoolean("on", false) ? String.format(Locale.GERMANY, "%02d:%02d", ap.getInt("h", 7), ap.getInt("m", 0)) : "Aus";
        }, () -> PhoneAlarm.open(act, AudioPlayer.get(act, jf), this::paint));
        choice("Einschlaftimer", () -> PhoneSettings.SLEEP_NAMES[PhoneSettings.indexOf(PhoneSettings.SLEEP_VALUES, jf.prefs.getInt(PhoneSettings.SLEEP_DEFAULT, 0))],
                () -> pickInt("Einschlaftimer", PhoneSettings.SLEEP_NAMES, PhoneSettings.SLEEP_VALUES, PhoneSettings.SLEEP_DEFAULT, 0));

        // ---- Gemini (film advisor, questions, subtitle and lyrics translation)
        label("Gemini");
        choice("Gemini-Schlüssel", () -> Lyrics.geminiKey(jf.prefs).isEmpty() ? "Aus" : "An", // never shown; OK with an empty line removes it
                () -> TvKeyboard.ask(act, "Gemini-API-Schlüssel (aistudio.google.com)", "", k -> { jf.prefs.edit().putString(Lyrics.GEMINI_KEY, k.trim()).apply(); paint(); }));
        TextView gemNote = Ui.text(act, "Für Liedtexte, Untertitel, Film-Berater, Fragen und den DJ. An Google gehen dafür der Text selbst und Angaben zum Titel; beim DJ, was du ihm sagst, die Genres "
                + "und bis zu 250 Künstler deiner Sammlung, das laufende Lied und, wenn Gemini spricht, der Text der Ansagen. Mit der eigenen Stimme bleiben sie auf deinem Server. Für Hintergründe zu Liedern gehen Titel und Künstler an Wikipedia, dazu kurze Auszüge der Artikel an Google.", Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
        gemNote.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.S0), Ui.dp(Dim.S2), 0);
        box.addView(gemNote, new LinearLayout.LayoutParams(rowW, -2));

        // ---- title pages
        label("Titelseiten");
        toggle("Titelmusik", ThemeMusic.ON, true);
        choice("Lautstärke Titelmusik", () -> ThemeLogic.LEVEL_NAMES[ThemeLogic.nearestLevel(ThemeMusic.volume(jf))], this::pickThemeVolume);
        toggle("Trailer im Hintergrund", TrailerBg.ON, true);
        toggle("Trailer mit Ton", TrailerBg.SOUND, true);

        // ---- look
        label("Darstellung");
        toggle("Titelbild wechselt automatisch", PhoneSettings.HERO_AUTOPLAY, true);
        toggle("Spoiler ausblenden", PhoneSettings.SPOILER, false);

        // ---- child mode
        label("Kindersicherung");
        choice("Maximale Altersfreigabe", () -> RatingFilter.name(jf.prefs.getInt(RatingFilter.PREF, RatingFilter.ALL)), this::pickMaxRating);
        choice("PIN", () -> RatingFilter.hasPin(jf) ? "Gesetzt" : "Nicht gesetzt", this::pinMenu);

        // ---- start page rows
        label("Reihen der Startseite");
        rowsBox = new LinearLayout(a);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        rowsBox.setClipChildren(false);
        box.addView(rowsBox, new LinearLayout.LayoutParams(rowW, -2));
        rowsAt = listZone.v.size();
        buildRows(null);

        // ---- Top 10 + storage
        label("Top 10");
        choice("TMDB-API-Schlüssel", () -> Top10.key(jf).isEmpty() ? "Nicht gesetzt" : "Gesetzt", this::tmdbDialog);
        label("Speicher und Info");
        cacheV = choice("Bild-Cache leeren", null, this::clearCache);
        TextView ver = choice("Version", null, null);
        ver.setText(version());

        paint();
        windowSoonSize();
    }

    private static int clamp(int v, int max) { return Math.max(0, Math.min(max, v)); }

    // ------------------------------------------------------------------ building blocks

    private void label(String text) {
        TextView v = Ui.text(act, text, Dim.T_CAPTION, Dim.INK3, Ui.BOLD);
        v.setAllCaps(true);
        v.setLetterSpacing(.06f);
        v.setPadding(Ui.dp(Dim.S0), Ui.dp(Dim.S3), 0, Ui.dp(Dim.S1));
        box.addView(v, new LinearLayout.LayoutParams(rowW, -2));
    }

    /** A focusable card row, title on the left; the caller fills the right side. OK runs `action` (null = not selectable). */
    private LinearLayout rowShell(String title, Runnable action) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(Dim.S2), 0, Ui.dp(Dim.S2), 0);
        r.setBackground(Ui.box(Ui.CARD, Dim.R_CARD, 0, 0));
        TextView t = Ui.text(act, title, Dim.T_BODY, Ui.TEXT, Ui.MEDIUM);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        Focus.make(r, Dim.R_CARD, 1f, true);
        if (action != null) Press.click(r, 1f, .97f, action);
        return r;
    }

    private void add(LinearLayout r, LinearLayout parent, List<View> zone, int at) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(rowW, Ui.dp(Dim.U44));
        lp.bottomMargin = Ui.dp(Dim.S0);
        parent.addView(r, lp);
        if (at < 0) zone.add(r); else zone.add(at, r);
    }

    /** Row with the current value on the right; returns the value view. */
    private TextView choice(String title, java.util.function.Supplier<String> value, Runnable action) {
        LinearLayout r = rowShell(title, action);
        TextView v = Ui.text(act, "", Dim.T_META, Dim.INK3, Ui.REGULAR);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(Ui.dp(Dim.U200));
        r.addView(v, new LinearLayout.LayoutParams(-2, -2));
        if (action != null) {
            IconView ch = new IconView(act, IconView.CHEVRON, Dim.U16);
            ch.setColor(Dim.INK3);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(Dim.U16), Ui.dp(Dim.U16));
            cl.leftMargin = Ui.dp(Dim.S0);
            r.addView(ch, cl);
        }
        add(r, box, listZone.v, -1);
        if (value != null) painters.add(() -> v.setText(value.get()));
        return v;
    }

    private void toggle(String title, String key, boolean def) {
        Switch sw = new Switch(act, jf.prefs.getBoolean(key, def));
        LinearLayout r = rowShell(title, () -> { boolean on = !sw.on; sw.set(on); jf.prefs.edit().putBoolean(key, on).apply(); });
        r.addView(sw, new LinearLayout.LayoutParams(Ui.dp(Dim.U44), Ui.dp(Dim.U24)));
        painters.add(() -> { boolean on = jf.prefs.getBoolean(key, def); if (on != sw.on) sw.set(on); });
        add(r, box, listZone.v, -1);
    }

    /** Switch, 44 x 24 dp: white track with a black knob when on, dark track with a grey knob when off. */
    private static final class Switch extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        boolean on;
        private float x;
        Switch(Context c, boolean on) { super(c); this.on = on; x = on ? 1f : 0f; }
        void set(boolean v) {
            on = v;
            android.animation.ValueAnimator an = android.animation.ValueAnimator.ofFloat(x, v ? 1f : 0f).setDuration(160);
            an.addUpdateListener(u -> { x = (float) u.getAnimatedValue(); invalidate(); });
            an.start();
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setColor(x > .5f ? 0xFFFFFFFF : 0xFF3A3A3E);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            float pad = h * .12f, kd = h - 2 * pad;
            p.setColor(x > .5f ? 0xFF000000 : 0xFFB0B0B0);
            c.drawCircle(pad + kd / 2 + (w - 2 * pad - kd) * x, h / 2, kd / 2, p);
        }
    }

    // ------------------------------------------------------------------ start-page rows

    private String[] defaultKeys() {
        HomeView.RowDef[] base = HomeView.rowsOf(0);
        String[] k = new String[base.length];
        for (int i = 0; i < base.length; i++) k[i] = base[i].key;
        return k;
    }

    /** (Re)builds the row list; `focusKey` = the row that gets the focus afterwards. */
    private void buildRows(String focusKey) {
        for (int i = listZone.v.size() - 1; i >= rowsAt; i--) if (listZone.v.get(i).getTag() instanceof RowTag) listZone.v.remove(i);
        rowsBox.removeAllViews();
        List<RowPrefs.Entry> list = RowPrefs.parse(jf.prefs.getString(RowPrefs.PREF, ""), defaultKeys());
        View focus = null;
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            RowPrefs.Entry e = list.get(i);
            Switch sw = new Switch(act, e.visible);
            LinearLayout r = rowShell(RowPrefs.name(e.key), () -> {
                list.set(idx, new RowPrefs.Entry(e.key, !e.visible));
                store(list);
                buildRows(e.key);
            });
            r.setTag(new RowTag(e.key));
            TextView arrows = Ui.text(act, "‹ ›", Dim.T_BODY, Dim.INK3, Ui.MEDIUM);
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-2, -2);
            al.rightMargin = Ui.dp(Dim.S2);
            r.addView(arrows, al);
            r.addView(sw, new LinearLayout.LayoutParams(Ui.dp(Dim.U44), Ui.dp(Dim.U24)));
            ((TextView) r.getChildAt(0)).setTextColor(e.visible ? Ui.TEXT : Dim.INK3);
            add(r, rowsBox, listZone.v, rowsAt + i);
            if (e.key.equals(focusKey)) focus = r;
        }
        if (focus != null) { final View f = focus; f.requestFocus(); }
    }

    private void store(List<RowPrefs.Entry> list) { jf.prefs.edit().putString(RowPrefs.PREF, RowPrefs.serialize(list)).apply(); }

    /** Left / right on a start-page row: one place up / down. */
    private void moveRow(String key, int by) {
        List<RowPrefs.Entry> list = RowPrefs.parse(jf.prefs.getString(RowPrefs.PREF, ""), defaultKeys());
        int i = -1;
        for (int j = 0; j < list.size(); j++) if (list.get(j).key.equals(key)) i = j;
        if (i < 0 || i + by < 0 || i + by >= list.size()) return;
        list.add(i + by, list.remove(i));
        store(list);
        buildRows(key);
    }

    // ------------------------------------------------------------------ choices

    private void updateTap() {
        if (PlayerUpdater.busy) return;
        String v = PlayerUpdater.pending(act);
        if (v == null) { PlayerUpdater.check(act, true); return; }
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Update " + v));
        rows.add(new Overlays.Row("Jetzt installieren", null, () -> PlayerUpdater.install(act)).first());
        rows.add(new Overlays.Row("Später", null, null));
        String log = PlayerUpdater.changelog(act);
        if (!log.isEmpty()) {
            rows.add(Overlays.Row.head("Neu"));
            for (String l : log.split("\n")) rows.add(new Overlays.Row(l, null, null).color(Ui.TEXT2));
        }
        menu(rows);
    }

    private void paint() { for (Runnable r : painters) r.run(); }

    private void windowSoonSize() {
        io.execute(() -> {
            long n = size(new File(act.getCacheDir(), "img"));
            ui.post(() -> { if (!destroyed) cacheV.setText(mb(n)); });
        });
    }

    private void menu(List<Overlays.Row> rows) {
        nav.showOverlay(Overlays.menu(act, nav, rows, Dim.U400, (Ui.W - Dim.U400) / 2, -1, Dim.U88, Dim.MENU_MAX_H));
    }

    /** Menu for an Int pref: values[i] is stored for names[i]; values == null = the index itself. */
    private void pickVoice() {
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Stimme des DJs"));
        for (String n : DjVoice.labels(jf.prefs)) rows.add(new Overlays.Row(n, null, () -> { DjVoice.choose(jf.prefs, n); paint(); }).checked(n.equals(DjVoice.label(jf.prefs))));
        menu(rows);
    }

    private void pickInt(String title, String[] names, int[] values, String key, int def) {
        int cur = jf.prefs.getInt(key, def);
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head(title));
        for (int i = 0; i < names.length; i++) {
            final int v = values == null ? i : values[i];
            rows.add(new Overlays.Row(names[i], null, () -> { jf.prefs.edit().putInt(key, v).apply(); paint(); }).checked(v == cur));
        }
        menu(rows);
    }

    private void pickThemeVolume() {
        int cur = ThemeLogic.nearestLevel(ThemeMusic.volume(jf));
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Lautstärke Titelmusik"));
        for (int i = 0; i < ThemeLogic.LEVELS.length; i++) {
            final float v = ThemeLogic.LEVELS[i];
            rows.add(new Overlays.Row(ThemeLogic.LEVEL_NAMES[i], null, () -> { jf.prefs.edit().putFloat(ThemeMusic.VOLUME, v).apply(); paint(); }).checked(i == cur));
        }
        menu(rows);
    }

    private void pickLang(String key, String title) {
        io.execute(() -> {
            List<String[]> list = PhoneSettings.loadCultures(jf);
            ui.post(() -> {
                if (destroyed) return;
                String cur = jf.prefs.getString(key, "");
                List<Overlays.Row> rows = new ArrayList<>();
                rows.add(Overlays.Row.head(title));
                rows.add(new Overlays.Row("Automatisch", null, () -> { jf.prefs.edit().putString(key, "").apply(); paint(); }).checked(cur.isEmpty()));
                for (String[] c : list) rows.add(new Overlays.Row(c[1], c[0].toUpperCase(Locale.ROOT), () -> { jf.prefs.edit().putString(key, c[0]).apply(); paint(); }).checked(c[0].equals(cur)));
                menu(rows);
            });
        });
    }

    // ------------------------------------------------------------------ child mode: age limit + PIN

    private void pickMaxRating() {
        int cur = jf.prefs.getInt(RatingFilter.PREF, RatingFilter.ALL);
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(Overlays.Row.head("Maximale Altersfreigabe"));
        for (int i = 0; i < RatingFilter.LEVELS.length; i++) {
            final int lv = RatingFilter.LEVELS[i];
            rows.add(new Overlays.Row(RatingFilter.NAMES[i], null, () -> applyRating(cur, lv)).checked(lv == cur));
        }
        menu(rows);
    }

    /** Tightening is free, loosening needs the PIN (if one is set); a new limit without a PIN offers to set one. */
    private void applyRating(int from, int to) {
        if (from == to) return;
        if (RatingFilter.loosens(from, to) && RatingFilter.hasPin(jf)) { askPin("Altersfreigabe ändern", () -> { RatingFilter.set(jf, to); paint(); }); return; }
        RatingFilter.set(jf, to);
        paint();
        if (to < RatingFilter.ALL && !RatingFilter.hasPin(jf)) newPin("Schütze die Einstellung mit einer PIN", null);
    }

    /** Asks for the current PIN (lock-out after five wrong tries), then runs `ok`. */
    private void askPin(String title, Runnable ok) {
        PinDialog.ask(act, nav, title, "Aktuelle PIN eingeben.", pin -> {
            int l = RatingFilter.locked(jf);
            if (l > 0) return "Zu viele Versuche. Gesperrt für " + l + " s.";
            if (RatingFilter.verify(jf, pin)) return null;
            l = RatingFilter.locked(jf);
            return l > 0 ? "Zu viele Versuche. Gesperrt für " + l + " s." : "Falsche PIN.";
        }, pin -> ok.run());
    }

    /** Two entries of a new 4-digit PIN, then it is stored. */
    private void newPin(String title, Runnable then) {
        PinDialog.ask(act, nav, title, "Neue PIN aus 4 Ziffern.", pin -> RatingFilter.validPin(pin) ? null : "Die PIN braucht genau 4 Ziffern.", first ->
                PinDialog.ask(act, nav, "PIN wiederholen", "Zur Bestätigung noch einmal eingeben.", again -> again.equals(first) ? null : "Die Eingaben sind verschieden.", again -> {
                    RatingFilter.setPin(jf, again);
                    paint();
                    if (then != null) then.run();
                }));
    }

    private void pinMenu() {
        List<Overlays.Row> rows = new ArrayList<>();
        final boolean has = RatingFilter.hasPin(jf);
        rows.add(Overlays.Row.head("PIN"));
        rows.add(new Overlays.Row(has ? "PIN ändern" : "PIN festlegen", null, () -> { if (has) askPin("PIN ändern", () -> newPin("Neue PIN", null)); else newPin("PIN festlegen", null); }));
        if (has) rows.add(new Overlays.Row("PIN entfernen", null, () -> askPin("PIN entfernen", () -> { RatingFilter.setPin(jf, ""); paint(); })));
        menu(rows);
    }

    // ------------------------------------------------------------------ TMDB key

    private void tmdbDialog() {
        final List<View> foc = new ArrayList<>();
        Overlay o = new Overlay(act) {
            @Override boolean handleKey(KeyEvent e) {
                int k = e.getKeyCode();
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (e.getAction() == KeyEvent.ACTION_DOWN) {
                        int i = foc.indexOf(act.getCurrentFocus()) + (k == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                        if (i >= 0 && i < foc.size()) foc.get(i).requestFocus();
                    }
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) return PinDialog.sideKey(k, foc, act.getCurrentFocus());
                return false;
            }
            @Override View first() { return foc.isEmpty() ? null : foc.get(0); }
        };
        o.setBackgroundColor(0xCC000000);
        o.setClickable(true);
        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(Ui.dp(Dim.S3), Ui.dp(Dim.S3), Ui.dp(Dim.S3), Ui.dp(Dim.S3));
        panel.setBackground(Glass.menu(Dim.R_PANEL));
        panel.addView(Ui.text(act, "TMDB-API-Schlüssel", Dim.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
        TextView sub = Ui.text(act, "Für die Reihen „Top 10 dieser Woche“. Der Schlüssel bleibt nur auf diesem Gerät; leer speichern entfernt ihn.", Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
        sub.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = Ui.dp(Dim.S1);
        panel.addView(sub, sl);
        EditText in = new EditText(act);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        in.setSingleLine(true);
        in.setHint(Top10.key(jf).isEmpty() ? "Schlüssel einfügen" : "Neuen Schlüssel einfügen");
        in.setHintTextColor(Dim.INK3);
        in.setTextColor(Ui.TEXT);
        in.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(Dim.T_BODY));
        in.setIncludeFontPadding(false);
        in.setPadding(Ui.dp(Dim.S2), 0, Ui.dp(Dim.S2), 0);
        in.setBackground(Ui.box(0xFF000000, Dim.FIELD / 2f, 0xFFFFFFFF, 0));
        in.setOnFocusChangeListener((v, f) -> in.setBackground(Ui.box(0xFF000000, Dim.FIELD / 2f, 0xFFFFFFFF, f && Focus.kb ? Math.max(1, Ui.dp(Dim.RING)) : 0)));
        TvKeyboard.bind(act, in);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.FIELD));
        il.topMargin = Ui.dp(Dim.S2);
        panel.addView(in, il);
        foc.add(in);
        Runnable close = () -> {
            nav.closeOverlay();
        };
        for (int i = 0; i < 2; i++) {
            final boolean save = i == 0;
            TextView b = Ui.text(act, save ? "Speichern" : "Abbrechen", Dim.T_BODY, save ? 0xFF000000 : Ui.TEXT, Ui.BOLD);
            b.setGravity(Gravity.CENTER);
            b.setBackground(Ui.box(save ? 0xFFFFFFFF : 0xFF2A2A2C, Dim.CTA / 2f, 0, 0));
            Focus.make(b, Dim.CTA / 2f);
            Press.click(b, Focus.SCALE, .94f, () -> {
                if (save) {
                    jf.prefs.edit().putString(Top10.PREF_KEY, in.getText().toString().trim()).apply();
                    io.execute(() -> { jf.cacheFile(Top10.rowKey(true)).delete(); jf.cacheFile(Top10.rowKey(false)).delete(); });
                    paint();
                }
                close.run();
            });
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, Ui.dp(Dim.CTA));
            bl.topMargin = Ui.dp(Dim.S1);
            panel.addView(b, bl);
            foc.add(b);
        }
        LayoutParams pl = new LayoutParams(Ui.dp(Dim.U400), -2, Gravity.CENTER);
        o.addView(panel, pl);
        nav.showOverlay(o);
    }

    // ------------------------------------------------------------------ cache + version

    private void clearCache() {
        Img.MEM.evictAll();
        cacheV.setText("wird geleert …");
        io.execute(() -> {
            File[] fs = new File(act.getCacheDir(), "img").listFiles();
            if (fs != null) for (File f : fs) f.delete();
            ui.post(() -> { if (!destroyed) cacheV.setText(mb(0)); });
        });
    }

    private static long size(File dir) {
        long n = 0;
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) n += f.isDirectory() ? size(f) : f.length();
        return n;
    }

    private static String mb(long bytes) { return String.format(Locale.GERMANY, "%.1f MB", bytes / 1048576.0); }

    private String version() {
        try { return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    // ------------------------------------------------------------------ lifecycle + keys

    @Override void pause() { Press.reset(); }
    @Override void resume() {
        paint();
        post(() -> { if (!destroyed && (act.getCurrentFocus() == null || !listZone.v.contains(act.getCurrentFocus()) && !headerZone.v.contains(act.getCurrentFocus())) && !listZone.v.isEmpty()) listZone.v.get(0).requestFocus(); });
    }
    @Override void destroy() { destroyed = true; PlayerUpdater.hook = null; Sync.hook = null; ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override void rememberFocus() { savedFocus = act.getCurrentFocus(); }
    @Override void restoreFocus() {
        if (savedFocus != null && savedFocus.isAttachedToWindow() && savedFocus.getVisibility() == VISIBLE) savedFocus.requestFocus();
        else if (!listZone.v.isEmpty()) listZone.v.get(0).requestFocus();
    }

    @Override public List<Zoner.Zone> zones() {
        List<Zoner.Zone> out = new ArrayList<>();
        out.add(headerZone);
        out.add(listZone);
        return out;
    }

    @Override public void reveal(Zoner.Zone z, int idx, boolean vertical) {
        if (z != listZone) { if (vertical) page.glideTo(0); return; }
        View v = z.v.get(idx), c = v;
        int top = 0;
        while (c != page.content) { top += c.getTop(); c = (View) c.getParent(); }
        int y = page.getScrollY(), h = page.getHeight();
        if (idx == 0) page.glideTo(0);
        else if (top - y < Ui.dp(Dim.U10)) page.glideTo(Math.max(0, top - Ui.dp(Dim.U10)));
        else if (top + v.getHeight() + Ui.dp(Dim.U40) - y > h) page.glideTo(top + v.getHeight() + Ui.dp(Dim.U40) - h);
    }

    @Override boolean handleKey(KeyEvent e) {
        View f = act.getCurrentFocus();
        int k = e.getKeyCode();
        if (f != null && f.getTag() instanceof RowTag && (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) moveRow(((RowTag) f.getTag()).key, k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
            return true;
        }
        return zoner.handleKey(e, f);
    }
}
