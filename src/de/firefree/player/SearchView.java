package de.firefree.player;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Search (preview f-suchen): a field, genre tiles while it is empty, poster results while something is typed. */
final class SearchView extends Screen implements Zoner.Host {
    static final int MARGIN = Dim.EDGE;

    /** Saturated tile color of hue h: V is lowered until white text reaches contrast 4.5:1. */
    static int tileColor(float hue) {
        float v = .66f;
        int c = android.graphics.Color.HSVToColor(new float[] {hue, .72f, v});
        while (v > .3f && 1.05 / (lum(c) + .05) < 4.6) { v -= .02f; c = android.graphics.Color.HSVToColor(new float[] {hue, .72f, v}); }
        return c;
    }

    private static double lum(int c) {
        double[] ch = {android.graphics.Color.red(c) / 255.0, android.graphics.Color.green(c) / 255.0, android.graphics.Color.blue(c) / 255.0};
        for (int i = 0; i < 3; i++) ch[i] = ch[i] <= .03928 ? ch[i] / 12.92 : Math.pow((ch[i] + .055) / 1.055, 2.4);
        return .2126 * ch[0] + .7152 * ch[1] + .0722 * ch[2];
    }

    private static int mix(int a, int b, float t) {
        return android.graphics.Color.rgb(Math.round(android.graphics.Color.red(a) * (1 - t) + android.graphics.Color.red(b) * t),
                Math.round(android.graphics.Color.green(a) * (1 - t) + android.graphics.Color.green(b) * t),
                Math.round(android.graphics.Color.blue(a) * (1 - t) + android.graphics.Color.blue(b) * t));
    }

    private final Activity act;
    private final Jf jf;
    private final Nav nav;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final Zoner zoner = new Zoner(this);
    private final Page page;
    private final Header header;
    private final EditText input;

    /** Text typed on the phone. */
    void type(String text) { input.setText(text); input.setSelection(input.length()); }

    private final LinearLayout box;
    private final Zoner.Zone headerZone = new Zoner.Zone("header"), fieldZone = new Zoner.Zone("field"), listZone = new Zoner.Zone("list");
    private final Zoner.Zone chipZone = new Zoner.Zone("chips"); // recent searches / result filter (a row between the field and the list)
    private static final String[] FILTERS = {"Alle", "Filme", "Serien", "Personen", "Musik", "Neu", "Berater"};
    private static final String[] MUSIC = {"MusicArtist", "MusicAlbum", "Audio", "Playlist"};
    private static final int[] MAX = {4, 8, 30, 6};
    private final Zoner.Zone musicZone = new Zoner.Zone("music").cols(1); // the songs under the tiles
    private final List<Zoner.Zone> rowZones = new ArrayList<>(); // rows of tiles; tag = the FocusRow
    private final java.util.Map<View, String> ids = new java.util.HashMap<>(); // what a focusable result shows
    private String shownSig;
    private final Zoner.Zone askZone = new Zoner.Zone("advisor"); // its own row above the recent searches
    private Zoner.Zone into = listZone; // zone the next line() belongs to
    private int filter;
    private List<Jf.Item> lastItems = new ArrayList<>();
    private List<org.json.JSONObject> lastPeople = new ArrayList<>(), lastSongs = new ArrayList<>(), lastLyr = new ArrayList<>();
    private boolean offline; // the server did not answer: "Musik" shows the downloaded songs only
    private final List<RoundImage> pics = new ArrayList<>();
    private int run;
    private boolean destroyed;
    private View savedFocus;

    SearchView(Activity a, Jf jf, Nav nav) {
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
        pp.topMargin = Ui.dp(Dim.U204);
        addView(page, pp);
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.U12), Ui.dp(MARGIN), Ui.dp(Dim.U60));
        page.content.addView(box, new LinearLayout.LayoutParams(-1, -2));

        TextView t = Ui.text(a, "Suchen", Dim.T_PAGE, Ui.TEXT, Ui.BOLD);
        LayoutParams tl = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tl.topMargin = Ui.dp(Dim.U106);
        addView(t, tl);

        input = new EditText(a);
        input.setHint("Filme, Serien, Musik");
        input.setHintTextColor(Dim.INK3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(Dim.T_BODY));
        input.setSingleLine(true);
        input.setIncludeFontPadding(false);
        input.setPadding(Ui.dp(Dim.U20), 0, Ui.dp(Dim.U20), 0);
        input.setBackground(Ui.box(Ui.CARD, Dim.FIELD / 2f, 0xFFFFFFFF, 0));
        input.setOnFocusChangeListener((v, f) -> input.setBackground(Ui.box(Ui.CARD, Dim.FIELD / 2f, 0xFFFFFFFF, f && Focus.kb ? Math.max(1, Ui.dp(Dim.RING)) : 0)));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a1, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a1, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { ui.removeCallbacks(go); ui.postDelayed(go, 400); ui.removeCallbacks(loc); ui.postDelayed(loc, 150); }
        });
        TvKeyboard.bind(a, input);
        LayoutParams il = new LayoutParams(-1, Ui.dp(Dim.FIELD), Gravity.TOP | Gravity.START);
        il.leftMargin = Ui.dp(MARGIN);
        il.rightMargin = Ui.dp(MARGIN);
        il.topMargin = Ui.dp(Dim.U148);
        addView(input, il);
        fieldZone.v.add(input);

        header = new Header(a, false, -1, new Header.Cb() {
            @Override public void tab(int i) { nav.goTab(i); }
            @Override public boolean tabFocus(int i) { nav.goTab(i); return true; }
            @Override public void search() {}
            @Override public void avatar() { nav.showOverlay(Overlays.account(act, jf, nav)); }
            @Override public void back() { nav.back(); }
        });
        addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        header.bind(headerZone.v);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
        SearchIndex.Net.ensure(jf, () -> ui.post(() -> { if (!destroyed && filter != 6 && input.length() > 0 && (input.isFocused() || !inResults(null))) query(); })); // never rebuild the list under the focus
        showGenres();
    }

    private final Runnable go = this::query;
    private final Runnable loc = this::local;

    /** Fuzzy songs of the local index (downloaded ones when the server is out), as item JSON. */
    private List<org.json.JSONObject> musicHits(String term, boolean off) {
        List<org.json.JSONObject> out = new ArrayList<>(); // artists, albums, songs, playlists; each keeps its "Type"
        SearchIndex ix = off ? SearchIndex.Net.downloaded(act) : SearchIndex.Net.CUR;
        if (ix == null) return out;
        for (int t = 0; t < MUSIC.length; t++) for (SearchIndex.E e : ix.search(term, MUSIC[t], MAX[t])) try { out.add(new org.json.JSONObject(e.json)); } catch (Exception ignored) {}
        return out;
    }

    /** While typing (150 ms): only the Musik view changes, the films wait for the server. */
    private void local() {
        final String term = input.getText().toString().trim();
        if (term.isEmpty() || filter != 4) return;
        io.execute(() -> {
            List<org.json.JSONObject> songs = musicHits(term, offline);
            ui.post(() -> { if (!destroyed && term.equals(input.getText().toString().trim()) && filter == 4) { lastSongs = songs; showResults(lastItems); } });
        });
    }

    private void query() {
        String term = input.getText().toString().trim();
        final int g = ++run;
        if (filter == 6) { filter = 0; shownSig = null; } // the advisor answers one wish; typing goes back to the normal search
        shownTerm = "";
        if (term.isEmpty()) { showGenres(); return; }
        askScenes(term, g);
        io.execute(() -> {
            List<Jf.Item> items = new ArrayList<>();
            List<org.json.JSONObject> people = new ArrayList<>();
            boolean off = false;
            java.util.concurrent.Future<org.json.JSONArray> who = Jf.beside(() -> new org.json.JSONObject(jf.http("GET", "/Persons?userId=" + jf.user() + "&searchTerm=" + java.net.URLEncoder.encode(term, "UTF-8") + "&Limit=14", null)).optJSONArray("Items"));
            java.util.concurrent.Future<org.json.JSONArray> words = term.length() < 3 ? null : Jf.beside(() -> SearchIndex.Net.lyrics(jf, term)); // a section only when the server knows /lyrics/search
            List<org.json.JSONObject> late = new ArrayList<>();
            SearchIndex.Net.await(1500);
            try {
                boolean own = SearchIndex.Net.CUR != null;
                String raw = jf.search(term, !own);
                items = Jf.parse(raw);
                if (!own) { // no index yet: the server's own music hits, at once with the films
                    org.json.JSONArray a = new org.json.JSONObject(raw).optJSONArray("Items");
                    for (int i = 0; a != null && i < a.length(); i++) if (java.util.Arrays.asList(MUSIC).contains(a.getJSONObject(i).optString("Type"))) late.add(a.getJSONObject(i));
                    items.removeIf(it -> java.util.Arrays.asList(MUSIC).contains(it.type));
                }
                try {
                    org.json.JSONArray ps = who.get();
                    for (int i = 0; ps != null && i < ps.length(); i++) people.add(ps.getJSONObject(i));
                } catch (Exception ignored) {}
            } catch (Exception e) { off = true; } // any failure shows "Keine Verbindung", never a blank page (TV-47)
            List<org.json.JSONObject> songs = late.isEmpty() ? musicHits(term, off) : late, lyr = new ArrayList<>();
            org.json.JSONArray hits = null;
            if (!off && words != null) try { hits = words.get(); } catch (Exception ignored) {}
            SearchIndex ix = SearchIndex.Net.CUR;
            for (int i = 0; hits != null && ix != null && i < hits.length() && lyr.size() < 10; i++) {
                org.json.JSONObject h = hits.optJSONObject(i);
                SearchIndex.E e = h == null ? null : ix.match(h.optString("artist"), h.optString("title"), h.optString("file"));
                try { if (e != null) lyr.add(new org.json.JSONObject().put("title", e.name).put("artist", e.artist).put("snippet", h.optString("snippet")).put("_t", e.json)); } catch (Exception ignored) {}
            }
            final List<Jf.Item> fi = items;
            final boolean fo = off;
            StringBuilder sig = new StringBuilder(term).append(fo);
            for (Jf.Item it : fi) sig.append(it.id);
            for (List<org.json.JSONObject> l : java.util.Arrays.asList(songs, people, lyr)) for (org.json.JSONObject o : l) sig.append(o.optString("Id", o.optString("title")));
            ui.post(() -> {
                if (g != run || destroyed) return;
                shownTerm = term;
                if (sig.toString().equals(shownSig)) return; // the same hits again: nothing moves
                shownSig = sig.toString();
                lastItems = fi; lastPeople = people; lastSongs = songs; lastLyr = lyr; offline = fo;
                showResults(fi);
            });
        });
    }

    private Scenes scenes; // of one term; null = none or not asked yet
    private String said = ""; // the term being asked

    /** In a thread of its own: nothing waits for it. The row comes last, so nothing that is already there moves. */
    private void askScenes(String term, int g) {
        if (!Scenes.asks(term) || term.equals(said) || scenes != null && scenes.term.equals(term)) return;
        said = term;
        Thread t = new Thread(() -> {
            android.os.SystemClock.sleep(250);
            Scenes s = g == run ? Scenes.find(jf, term) : null;
            ui.post(() -> {
                if (term.equals(said)) said = "";
                if (s == null || destroyed || !term.equals(input.getText().toString().trim())) return;
                scenes = s;
                if (term.equals(shownTerm) && filter <= 2) { drawScenes(); windowSoon(); }
            });
        }, "ff-scenes");
        t.setDaemon(true);
        t.start();
    }
    private String shownTerm = ""; // the answer on screen belongs to it
    private Zoner.Zone sceneZone;

    private void drawScenes() {
        if (scenes == null || filter > 2 || !scenes.term.equals(input.getText().toString().trim())) return;
        List<Scenes.Hit> l = scenes.of(filter);
        scenes.correct(box, !l.isEmpty());
        if (l.isEmpty()) return;
        FocusRow fr = new FocusRow(act, Ui.dp(MARGIN), Ui.dp(MARGIN));
        fr.onMove = this::windowSoon;
        sceneZone = new Zoner.Zone(fr);
        for (Scenes.Hit h : l) {
            Cards.C c = Cards.landscape(act, h.item, Jf.still(h.item, Ui.dp(Dim.WIDE_W)), Dim.WIDE_W, Dim.WIDE_H, h.title(), h.quote(), 0);
            pics.add(c.pic);
            c.focus.setContentDescription(h.title() + ", " + h.quote());
            Press.click(c.focus, Focus.SCALE, .94f, () -> { remember(); ThemeMusic.watch(act, h.item.id, h.startMs * PlayerLogic.TICKS_PER_MS); });
            ids.put(c.focus, "scene" + h.item.id + h.startMs);
            c.wrap.setTag(c.focus);
            add(fr, sceneZone, headed(sceneZone.v.isEmpty() ? "Szenen" : "", c.wrap));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.leftMargin = lp.rightMargin = -Ui.dp(MARGIN);
        lp.topMargin = Ui.dp(Dim.U20);
        box.addView(fr, lp);
        if (scenes.partial) box.addView(Ui.text(act, Scenes.PARTIAL, Dim.T_CAPTION, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
    }

    private void reset() {
        sceneZone = null;
        box.removeAllViews();
        listZone.v.clear();
        musicZone.v.clear();
        rowZones.clear();
        ids.clear();
        into = listZone;
        chipZone.v.clear();
        chipZone.last = 0;
        askZone.v.clear();
        pics.clear();
    }

    // ---- recent searches (same pref as the phone) and chips
    private List<String> recents() {
        List<String> l = new ArrayList<>();
        try {
            org.json.JSONArray ja = new org.json.JSONArray(jf.prefs.getString("recentSearches", "[]"));
            for (int i = 0; i < ja.length() && l.size() < 8; i++) if (!ja.optString(i).isEmpty()) l.add(ja.optString(i));
        } catch (Exception ignored) {}
        return l;
    }

    /** Puts the current term at the front of the list (a result was opened). */
    private void remember() {
        String t = input.getText().toString().trim();
        if (t.length() < 2) return;
        List<String> l = recents();
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).equalsIgnoreCase(t)) l.remove(i);
        l.add(0, t);
        org.json.JSONArray ja = new org.json.JSONArray();
        for (int i = 0; i < l.size() && i < 8; i++) ja.put(l.get(i));
        jf.prefs.edit().putString("recentSearches", ja.toString()).apply();
    }

    /** A row of pill chips (focusable) added to the box and the chip zone; `active` is drawn white. */
    private void chips(List<String> labels, int active, java.util.function.IntConsumer pick) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        for (int i = 0; i < labels.size(); i++) {
            final int idx = i;
            boolean on = i == active;
            TextView c = Ui.text(act, labels.get(i), Dim.T_CAPTION, on ? 0xFF000000 : 0xFFF0F0F2, Ui.BOLD);
            c.setGravity(Gravity.CENTER);
            c.setPadding(Ui.dp(Dim.U14), 0, Ui.dp(Dim.U14), 0);
            if (labels.get(i).equals("Film-Berater")) KiLight.beside(c, 20, LoopLogic.SIGN, false);
            c.setBackground(Ui.box(on ? 0xFFFFFFFF : 0xFF1C1C1E, Dim.CTRL / 2f, on ? 0 : 0xFF2A2A2C, Math.max(1, Ui.dp(Dim.HAIR))));
            Focus.make(c, Dim.CTRL / 2f);
            Press.click(c, Focus.SCALE, .94f, () -> pick.accept(idx));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U30));
            cl.leftMargin = Ui.dp(i == 0 ? 0 : Dim.U8);
            row.addView(c, cl);
            chipZone.v.add(c);
        }
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
        rl.bottomMargin = Ui.dp(Dim.U12);
        box.addView(row, rl);
    }

    // ---- film advisor: asked only on an explicit OK, never while typing
    void askAdvisor() { TvKeyboard.ask(act, "Was möchtest du sehen?", "", this::advise); }

    private KiLight light; // thinks beside the note, then answers beside the headline

    private void advise(String wish) {
        if (wish.trim().isEmpty()) return;
        final int g = ++run;
        ui.removeCallbacks(go);
        ui.removeCallbacks(loc);
        filter = 6;
        input.requestFocus(); // the list below is rebuilt
        reset();
        light = KiLight.beside(note("Einen Moment …"), 24, LoopLogic.THINK, false);
        new Thread(() -> {
            Ai.Advice a = Ai.advise(jf, wish.trim());
            ui.post(() -> { if (g == run && !destroyed) showAdvice(wish.trim(), a); });
        }, "ff-advisor").start();
    }

    private void showAdvice(String wish, Ai.Advice a) {
        boolean stayed = act.getCurrentFocus() == input;
        reset();
        listZone.cols(1);
        TextView h = Ui.text(act, "Für „" + wish + "“", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        h.setSingleLine(true);
        h.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (!a.hits.isEmpty()) { light.to(h, false); light.answered(); }
        box.addView(h, new LinearLayout.LayoutParams(-1, -2));
        if (!a.note.isEmpty()) note(a.note);
        for (Ai.Hit hit : a.hits) line(hit.item.name, hit.why.isEmpty() ? hit.facts() : hit.facts() + " · " + hit.why, () -> nav.openDetail(hit.item.id));
        if (stayed && !listZone.v.isEmpty()) listZone.v.get(0).requestFocus();
    }

    private TextView note(String s) {
        TextView t = Ui.text(act, s, Dim.T_BODY, Ui.TEXT2, Ui.REGULAR);
        t.setPadding(0, Ui.dp(Dim.U8), 0, 0);
        t.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(t, new LinearLayout.LayoutParams(-2, -2));
        return t;
    }

    /** Empty field: the advisor, then genre tiles, 5 per line. */
    private void showGenres() {
        shownSig = null;
        reset();
        chips(java.util.Arrays.asList("Film-Berater"), -1, i -> askAdvisor());
        askZone.v.add(chipZone.v.remove(0));
        List<String> rec = recents();
        if (!rec.isEmpty()) {
            box.addView(Ui.text(act, "Zuletzt gesucht", Dim.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U10));
            box.addView(new View(act), gap);
            chips(rec, -1, i -> { input.setText(rec.get(i)); input.setSelection(input.getText().length()); ui.removeCallbacks(go); query(); });
        }
        TextView h = Ui.text(act, "Nach Genre durchsuchen", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        box.addView(h, new LinearLayout.LayoutParams(-2, -2));
        listZone.cols(5);
        final int gen = run; // two quick clears would otherwise add the tiles twice
        io.execute(() -> {
            List<String> gs = ShowLogic.menu(jf.genres(true));
            ui.post(() -> {
                if (destroyed || gen != run || !input.getText().toString().trim().isEmpty()) return;
                LinearLayout line = null;
                int w = Math.round((Ui.W - 2 * MARGIN - 4 * 12) / 5f);
                for (int i = 0; i < gs.size(); i++) {
                    if (i % 5 == 0) {
                        line = new LinearLayout(act);
                        line.setOrientation(LinearLayout.HORIZONTAL);
                        line.setClipChildren(false);
                        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
                        ll.topMargin = Ui.dp(Dim.U12);
                        box.addView(line, ll);
                    }
                    final String name = gs.get(i);
                    int col = tileColor((i * 137.5f) % 360f);
                    FrameLayout tile = new FrameLayout(act);
                    android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable(
                            android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[] {mix(col, 0xFFFFFFFF, .10f), mix(col, 0xFF000000, .14f)});
                    gd.setCornerRadius(Ui.dp(Dim.R_CARD));
                    tile.setBackground(gd);
                    GenreIcon gi = new GenreIcon(act, name, (mix(col, 0xFFFFFFFF, .55f) & 0x00FFFFFF) | 0x59000000); // lighter shade, ~35 % opacity
                    FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(Ui.dp(Dim.S4), Ui.dp(Dim.S4), Gravity.TOP | Gravity.END);
                    gl.rightMargin = Ui.dp(Dim.S1); // inside the tile: noClip() lets anything outside bleed onto the neighbours
                    gl.topMargin = Ui.dp(Dim.S1);
                    tile.addView(gi, gl);
                    TextView nm = Ui.text(act, name, Dim.T_BODY, Ui.TEXT, Ui.BOLD);
                    nm.setSingleLine(true);
                    nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.START);
                    nl.leftMargin = Ui.dp(Dim.U12);
                    nl.rightMargin = Ui.dp(Dim.S1);
                    nl.bottomMargin = Ui.dp(Dim.U10);
                    tile.addView(nm, nl);
                    Focus.make(tile, Dim.R_CARD);
                    Press.click(tile, Focus.SCALE, .94f, () -> {
                        Grid g = new Grid();
                        g.title = name; g.types = "Movie,Series"; g.genre = name; g.sortBy = "SortName"; g.ascending = true;
                        nav.openGrid(g);
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(w), Ui.dp(w * 9 / 16f));
                    if (i % 5 != 0) lp.leftMargin = Ui.dp(Dim.U12);
                    line.addView(tile, lp);
                    listZone.v.add(tile);
                }
            });
        });
    }

    /** Is v (null = any view) a result? */
    private boolean inResults(View v) {
        for (Zoner.Zone z : zones()) if (z == listZone || z == musicZone || z.tag instanceof FocusRow) if (v == null ? !z.v.isEmpty() : z.v.contains(v)) return true;
        return false;
    }

    /** BACK on a result goes to the search field first. */
    boolean backToField() {
        if (!inResults(act.getCurrentFocus())) return false;
        page.glideTo(0);
        input.requestFocus();
        return true;
    }

    /** New hits keep the focus on the same title. */
    private void showResults(List<Jf.Item> all) {
        View f = act.getCurrentFocus();
        String had = ids.get(f);
        boolean in = inResults(f);
        fillResults(all);
        drawScenes();
        if (!in) return;
        for (java.util.Map.Entry<View, String> e : ids.entrySet()) if (e.getValue().equals(had)) { e.getKey().requestFocus(); return; }
        input.requestFocus();
    }

    private void fillResults(List<Jf.Item> all) {
        boolean inChips = chipZone.v.contains(act.getCurrentFocus()); // the chip row is rebuilt: the focus must stay on it
        reset();
        listZone.cols(Dim.cols(Dim.POSTER_W));
        chips(java.util.Arrays.asList(FILTERS), filter, i -> { if (i == 6) { advise(input.getText().toString().trim()); return; } filter = i; showResults(lastItems); });
        if (inChips && filter < chipZone.v.size()) { chipZone.last = filter; chipZone.v.get(filter).requestFocus(); }
        if (filter == 3) { showPeople(); return; }
        if (filter == 5) { showFree(); return; }
        if (filter == 0 || filter == 4) { showTiles(filter == 0 ? all : new ArrayList<>()); return; }
        List<Jf.Item> items = new ArrayList<>();
        for (Jf.Item it : all) if (filter == 1 && "Movie".equals(it.type) || filter == 2 && ("Series".equals(it.type) || it.isEpisode())) items.add(it);
        if (items.isEmpty()) {
            TextView t = Ui.text(act, "Keine Treffer.", Dim.T_BODY, Ui.TEXT2, Ui.REGULAR);
            box.addView(t, new LinearLayout.LayoutParams(-2, -2));
            return;
        }
        LinearLayout line = null;
        for (int i = 0; i < items.size(); i++) {
            Jf.Item it = items.get(i);
            if (i % Dim.cols(Dim.POSTER_W) == 0) {
                line = new LinearLayout(act);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setClipChildren(false);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
                ll.topMargin = Ui.dp(i == 0 ? 0 : 26);
                box.addView(line, ll);
            }
            Cards.C c = Cards.poster(act, it, Dim.fit(Dim.POSTER_W), Dim.fit(Dim.POSTER_W) * 3 / 2, 2, true, i % Dim.cols(Dim.POSTER_W) == Dim.cols(Dim.POSTER_W) - 1 ? 0 : Ui.dp(Dim.GAP));
            Press.click(c.focus, Focus.SCALE, .94f, () -> { remember(); nav.openDetail(it.id); });
            line.addView(c.wrap);
            listZone.v.add(c.focus);
            ids.put(c.focus, it.id);
            pics.add(c.pic);
        }
        windowSoon();
    }

    /** Filters "Alle" and "Musik": the best hit large on the left, the other titles beside it and in rows below, each kind with its heading; then the songs as a list. */
    private void showTiles(List<Jf.Item> films) {
        List<Jf.Item> all = new ArrayList<>(films);
        java.util.Map<String, org.json.JSONObject> raw = new java.util.HashMap<>();
        for (org.json.JSONObject o : lastSongs) {
            Jf.Item it = Jf.item(o);
            if (it.type.isEmpty()) it.type = "Audio";
            raw.put(it.id, o);
            all.add(it);
        }
        List<String> types = new ArrayList<>(), names = new ArrayList<>();
        for (Jf.Item it : all) { types.add(it.type); names.add(it.name); }
        int b = filter == 0 ? ShowLogic.best(types, names, input.getText().toString()) : -1;
        View best = b < 0 ? null : bestCard(all.get(b), raw.get(all.get(b).id));
        String bestId = b < 0 ? null : all.get(b).id;
        List<List<View>> groups = new ArrayList<>();
        List<Integer> widths = new ArrayList<>();
        int gap = Ui.dp(Dim.GAP), room = Ui.dp(Ui.W - 2 * MARGIN);
        for (int k = 0; k < ShowLogic.TILES.length; k++) {
            List<View> g = new ArrayList<>();
            int w = -gap;
            for (Jf.Item it : all) if (it.type.equals(ShowLogic.TILES[k]) && !it.id.equals(bestId)) {
                View tile = tile(it, raw.get(it.id));
                g.add(headed(g.isEmpty() ? ShowLogic.HEADS[k] : "", tile));
                w += tile.getLayoutParams().width + gap;
            }
            if (!g.isEmpty()) { groups.add(g); widths.add(w); }
        }
        int[] ws = new int[widths.size()];
        for (int i = 0; i < ws.length; i++) ws[i] = widths.get(i);
        int[] at = ShowLogic.rows(best == null ? 0 : best.getLayoutParams().width, ws, gap, room);
        int n = best == null ? 0 : 1;
        for (int r : at) n = Math.max(n, r + 1);
        for (int r = 0; r < n; r++) {
            FocusRow fr = new FocusRow(act, Ui.dp(MARGIN), Ui.dp(MARGIN));
            fr.onMove = this::windowSoon;
            Zoner.Zone z = new Zoner.Zone(fr);
            if (r == 0 && best != null) add(fr, z, headed("Bester Treffer", best));
            for (int i = 0; i < at.length; i++) if (at[i] == r) for (View v : groups.get(i)) add(fr, z, v);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.leftMargin = lp.rightMargin = -Ui.dp(MARGIN); // the row runs to the screen edges
            box.addView(fr, lp);
            rowZones.add(z);
        }
        showSongs(bestId, n == 0);
        windowSoon();
    }

    /** Puts a headed tile into the row; its last child holds the focusable view as its tag. */
    private void add(FocusRow fr, Zoner.Zone z, View headed) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = Ui.dp(Dim.GAP);
        fr.items.addView(headed, lp);
        z.v.add((View) ((LinearLayout) headed).getChildAt(1).getTag());
    }

    /** A tile under a heading (the first of its kind) or under the same empty space, so all pictures of a row start at one height. */
    private View headed(String title, View tile) {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        TextView h = Ui.text(act, title, Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        h.setSingleLine(true);
        col.addView(h, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.S4 - Dim.S2)));
        col.addView(tile);
        return col;
    }

    /** Tile as on the other pages: poster, wide episode, round artist, square album or playlist. Its tag is the focusable view. */
    private View tile(Jf.Item it, org.json.JSONObject o) {
        View wrap, foc;
        if (o != null) {
            boolean ar = "MusicArtist".equals(it.type);
            Dpad.Cell c = MusicUi.card(act, it, Dim.SQUARE, ar ? Dim.SQUARE / 2f : Dim.R_CARD, it.name, "MusicAlbum".equals(it.type) ? it.artist : null);
            wrap = c.wrap;
            foc = c.foc;
            wrap.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(Dim.SQUARE), -2));
            Windowing.collect(wrap, pics);
        } else {
            Cards.C c = it.isEpisode() ? Cards.landscape(act, it, Jf.still(it, Ui.dp(Dim.WIDE_W)), Dim.WIDE_W, Dim.WIDE_H, it.name, (it.series == null ? "" : it.series + " · ") + it.episodeLabel(" · "), 0)
                    : Cards.poster(act, it, Dim.POSTER_W, Dim.POSTER_H, 2, true, 0);
            wrap = c.wrap;
            foc = c.focus;
            pics.add(c.pic);
        }
        Press.click(foc, Focus.SCALE, .94f, () -> open(it, o));
        ids.put(foc, it.id);
        wrap.setTag(foc);
        return wrap;
    }

    private void open(Jf.Item it, org.json.JSONObject o) {
        if ("Audio".equals(it.type)) { play(AudioPlayer.Track.of(o)); return; }
        remember();
        if (o == null) nav.openDetail(it.id);
        else ((MainActivity) act).openMusic("MusicArtist".equals(it.type) ? AlbumView.ARTIST : "MusicAlbum".equals(it.type) ? AlbumView.ALBUM : AlbumView.PLAYLIST, o);
    }

    /** The best hit: picture as high as a poster, name and kind beside it. */
    private View bestCard(Jf.Item it, org.json.JSONObject o) {
        LinearLayout r = new LinearLayout(act), text = new LinearLayout(act);
        r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        text.setOrientation(LinearLayout.VERTICAL);
        int h = Ui.dp(Dim.POSTER_H), w = o != null ? h : it.isEpisode() ? h * 16 / 9 : Ui.dp(Dim.POSTER_W), tw = Ui.dp(Dim.PANEL_W - Dim.S4);
        RoundImage pic = new RoundImage(act, "MusicArtist".equals(it.type) ? h / 2f : Ui.dp(Dim.R_CARD));
        Img.into(pic, it.isEpisode() ? Jf.still(it, w) : MusicUi.pic(it, Dim.POSTER_H));
        pics.add(pic);
        r.addView(pic, new LinearLayout.LayoutParams(w, h));
        TextView n = Ui.text(act, it.name, Dim.T_EPISODE, Ui.TEXT, Ui.BOLD);
        n.setMaxLines(3);
        String more = "Audio".equals(it.type) ? AudioPlayer.Track.of(o).artist : it.isEpisode() ? it.series : "MusicAlbum".equals(it.type) ? it.artist : o == null && it.year > 0 ? "" + it.year : "";
        TextView s = Ui.text(act, ShowLogic.kind(it.type) + ShowLogic.more(more), Dim.T_BODY, Ui.TEXT2, Ui.REGULAR);
        s.setMaxLines(2);
        for (TextView t : new TextView[] {n, s}) { t.setEllipsize(android.text.TextUtils.TruncateAt.END); text.addView(t, new LinearLayout.LayoutParams(-1, -2)); }
        text.setPadding(Ui.dp(Dim.S2), 0, Ui.dp(Dim.S1), 0);
        r.addView(text, new LinearLayout.LayoutParams(tw, -2));
        Focus.make(r, Dim.R_CARD);
        Press.click(r, Focus.SCALE, .94f, () -> open(it, o));
        r.setLayoutParams(new LinearLayout.LayoutParams(w + tw, h));
        ids.put(r, it.id);
        r.setTag(r);
        return r;
    }

    /** Songs (fuzzy, local index; downloaded ones offline) and "Songtexte", one per line; OK plays. */
    private void showSongs(String bestId, boolean alone) {
        into = musicZone;
        boolean head = false;
        for (org.json.JSONObject o : lastSongs) {
            if (!"Audio".equals(o.optString("Type", "Audio")) || o.optString("Id").equals(bestId)) continue;
            if (!head) box.addView(Ui.text(act, offline ? "Heruntergeladen" : "Lieder", Dim.T_ROW, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-2, -2));
            head = true;
            AudioPlayer.Track tr = AudioPlayer.Track.of(o);
            musicRow(tr, tr.title, tr.artist.isEmpty() ? tr.album : tr.album.isEmpty() ? tr.artist : tr.artist + " \u00b7 " + tr.album);
            ids.put(into.v.get(into.v.size() - 1), tr.it.id);
        }
        if (alone && !head && (lastLyr.isEmpty() || offline)) box.addView(Ui.text(act, "Keine Treffer.", Dim.T_BODY, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        if (!lastLyr.isEmpty() && !offline) {
            TextView h = Ui.text(act, "Songtexte", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2);
            hl.topMargin = Ui.dp(Dim.U20);
            box.addView(h, hl);
            for (org.json.JSONObject o : lastLyr) {
                try { musicRow(AudioPlayer.Track.of(new org.json.JSONObject(o.optString("_t"))), o.optString("title") + " \u00b7 " + o.optString("artist"), "\u201e" + o.optString("snippet") + "\u201c"); } catch (Exception ignored) {}
            }
        }
    }

    private FreeMusic.Res free; // null = the archive did not answer
    private String freeTerm, freeAsked;

    /** Filter "Neu": free music that is not on the server yet; OK offers to load it. Asked only here, once the typing rests. */
    private void showFree() {
        listZone.cols(1);
        String term = input.getText().toString().trim(), say = null;
        if (!term.equals(freeTerm)) {
            say = "Sucht kostenlose Musik im Internet \u2026";
            if (!term.equals(freeAsked)) {
                freeAsked = term;
                ui.postDelayed(() -> {
                    if (destroyed || !term.equals(freeAsked)) return;
                    new Thread(() -> {
                        FreeMusic.Res l = FreeMusic.find(jf, term);
                        ui.post(() -> { if (!destroyed && term.equals(freeAsked)) { free = l; freeTerm = term; freeAsked = null; if (filter == 5) showResults(lastItems); } });
                    }, "free").start();
                }, 600);
            }
        } else if (free == null) { say = "Das Internet Archive antwortet nicht."; freeTerm = null; }
        else if (free.songs.isEmpty() && free.albums.isEmpty()) say = "Nichts Kostenloses gefunden. Bekannte Hits gibt es dort selten, freie K\u00fcnstler und Konzerte schon.";
        if (say != null) { box.addView(Ui.text(act, say, Dim.T_BODY, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2)); return; }
        FreeMusic.Show show = (head, rows) -> nav.showOverlay(Overlays.menu(act, nav, rows, 520, 220, 0, 40, 460, head));
        for (int k = 0; k < 2; k++) {
            List<org.json.JSONObject> l = k == 0 ? free.songs : free.albums;
            if (l.isEmpty()) continue;
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2);
            hl.topMargin = Ui.dp(Dim.U20);
            box.addView(Ui.text(act, k == 0 ? "Lieder" : "Alben und Konzerte", Dim.T_ROW, Ui.TEXT, Ui.BOLD), hl);
            for (org.json.JSONObject h : l) line(FreeMusic.row(act, h, Dim.T_BODY, Dim.T_CAPTION), () -> FreeMusic.open(act, jf, h, show));
        }
    }

    private void musicRow(AudioPlayer.Track t, String title, String sub) {
        line(t.it, title, sub, () -> play(t));
    }

    private void play(AudioPlayer.Track t) {
        remember();
        SearchIndex.Net.full(act, jf, t, f -> { List<AudioPlayer.Track> one = new ArrayList<>(); one.add(f); AudioPlayer.get(act, jf).playList(one, 0, false); });
    }

    /** With the cover of the song, album or artist in front. */
    private void line(Jf.Item it, String title, String sub, Runnable ok) {
        LinearLayout r = new LinearLayout(act), text = text(title, sub);
        r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int d = Ui.dp(Dim.U40);
        RoundImage pic = new RoundImage(act, "MusicArtist".equals(it.type) ? d / 2f : Ui.dp(6));
        Img.into(pic, MusicUi.pic(it, 80));
        pics.add(pic);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(d, d);
        lp.rightMargin = Ui.dp(Dim.U12);
        r.addView(pic, lp);
        r.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        line(r, ok);
    }

    private void line(String title, String sub, Runnable ok) { line(text(title, sub), ok); }

    private LinearLayout text(String title, String sub) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.VERTICAL);
        TextView a1 = Ui.text(act, title, Dim.T_BODY, Ui.TEXT, Ui.BOLD), a2 = Ui.text(act, sub, Dim.T_CAPTION, Ui.TEXT2, Ui.REGULAR);
        a1.setSingleLine(true); a1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        a2.setSingleLine(true); a2.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(a1, new LinearLayout.LayoutParams(-1, -2));
        r.addView(a2, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private void line(LinearLayout r, Runnable ok) {
        r.setPadding(Ui.dp(Dim.U14), Ui.dp(Dim.U8), Ui.dp(Dim.U14), Ui.dp(Dim.U8));
        Focus.make(r, Dim.U8, 1f, true); // as wide as the page: grown, it would stick out
        Press.click(r, 1f, .98f, ok);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
        rl.topMargin = Ui.dp(Dim.U8);
        box.addView(r, rl);
        into.v.add(r);
    }

    /** Filter "Personen": round photos with names, 7 per line; OK opens the filmography grid. */
    private void showPeople() {
        listZone.cols(7);
        if (lastPeople.isEmpty()) {
            box.addView(Ui.text(act, "Keine Treffer.", Dim.T_BODY, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
            return;
        }
        LinearLayout line = null;
        for (int i = 0; i < lastPeople.size(); i++) {
            org.json.JSONObject p = lastPeople.get(i);
            if (i % 7 == 0) {
                line = new LinearLayout(act);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setClipChildren(false);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
                ll.topMargin = Ui.dp(i == 0 ? 0 : 22);
                box.addView(line, ll);
            }
            final String name = p.optString("Name"), pid = p.optString("Id"), tag = p.optString("PrimaryImageTag", null);
            LinearLayout cm = new LinearLayout(act);
            cm.setOrientation(LinearLayout.VERTICAL);
            cm.setGravity(Gravity.CENTER_HORIZONTAL);
            cm.setClipChildren(false);
            FrameLayout pf = new FrameLayout(act);
            pf.setClipChildren(false);
            if (tag != null && !tag.isEmpty()) {
                RoundImage img = new RoundImage(act, Ui.dp(Dim.PERSON / 2));
                Img.later(img, new Jf.Pic(Jf.person(pid, tag), null));
                pf.addView(img, new FrameLayout.LayoutParams(-1, -1));
                pics.add(img);
            } else {
                TextView in = Ui.text(act, name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(), Dim.T_LEAD, 0xFFD0D0D6, Ui.BOLD);
                in.setGravity(Gravity.CENTER);
                in.setBackground(Ui.oval(0xFF34363E, 0, 0));
                pf.addView(in, new FrameLayout.LayoutParams(-1, -1));
            }
            Focus.make(pf, Dim.PERSON / 2f);
            Press.click(pf, Focus.SCALE, .94f, () -> {
                remember();
                Grid g = new Grid();
                g.title = name; g.types = "Movie,Series"; g.personId = pid; g.sortBy = "SortName"; g.ascending = true;
                nav.openGrid(g);
            });
            cm.addView(pf, new LinearLayout.LayoutParams(Ui.dp(Dim.PERSON), Ui.dp(Dim.PERSON)));
            TextView n = Ui.text(act, name, Dim.T_CAPTION, Ui.TEXT, Ui.BOLD);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            n.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
            nl.topMargin = Ui.dp(Dim.S1);
            cm.addView(n, nl);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(Dim.PERSON + Dim.U30), -2);
            line.addView(cm, cl);
            listZone.v.add(pf);
        }
        windowSoon();
    }

    private final Runnable windowRun = this::runWindow;
    private void runWindow() { Windowing.run(pics, page); }
    void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

    @Override void trim() { for (RoundImage p : pics) p.release(); }
    @Override void pause() { Press.reset(); }
    @Override void resume() { windowSoon(); }
    @Override void destroy() { destroyed = true; ui.removeCallbacksAndMessages(null); io.shutdownNow(); }
    @Override void rememberFocus() { savedFocus = act.getCurrentFocus(); }
    @Override void restoreFocus() {
        if (savedFocus != null && savedFocus.isAttachedToWindow() && savedFocus.getVisibility() == VISIBLE) savedFocus.requestFocus();
        else input.requestFocus();
    }

    void focusStart() {
        input.requestFocus();
    }

    /** Once the page is at rest the Alexa key dictates a search from anywhere on it. */
    private final Runnable ear = this::listen;
    private void listen() { if (!destroyed && isShown()) TvKeyboard.standby(act, input, this::type); }
    private void rest() { ui.removeCallbacks(ear); ui.postDelayed(ear, 250); }
    private final android.view.ViewTreeObserver.OnGlobalFocusChangeListener moved = (from, to) -> rest();
    private final android.view.ViewTreeObserver.OnWindowFocusChangeListener front = f -> { if (f) rest(); };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalFocusChangeListener(moved);
        getViewTreeObserver().addOnWindowFocusChangeListener(front);
        rest();
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalFocusChangeListener(moved);
        getViewTreeObserver().removeOnWindowFocusChangeListener(front);
        ui.removeCallbacks(ear);
        super.onDetachedFromWindow();
    }

    @Override
    public List<Zoner.Zone> zones() {
        List<Zoner.Zone> out = new ArrayList<>();
                out.add(headerZone);
        out.add(fieldZone);
        if (!askZone.v.isEmpty()) out.add(askZone);
        if (!chipZone.v.isEmpty()) out.add(chipZone);
        out.addAll(rowZones);
        out.add(listZone);
        out.add(musicZone);
        if (sceneZone != null) out.add(sceneZone);
        return out;
    }

    @Override
    public void reveal(Zoner.Zone z, int idx, boolean vertical) {
        boolean row = z.tag instanceof FocusRow;
        if (z != listZone && z != musicZone && !row) { if (vertical) page.glideTo(0); return; }
        if (idx < 0) return;
        View v = z.v.get(idx), c = v;
        if (row) { // the whole row with its headings
            FocusRow fr = (FocusRow) z.tag;
            View card = v;
            while (card.getParent() != fr.items) card = (View) card.getParent();
            fr.scrollToCard(card, Ui.dp(MARGIN));
            if (!vertical) return;
            if (!rowZones.isEmpty() && z == rowZones.get(0)) { page.glideTo(0); return; }
            v = c = fr;
        }
        int top = 0;
        while (c != page.content) { top += c.getTop(); c = (View) c.getParent(); }
        int y = page.getScrollY(), h = page.getHeight();
        if (top - y < Ui.dp(Dim.U10)) page.glideTo(Math.max(0, top - Ui.dp(Dim.U10)));
        else if (top + v.getHeight() + Ui.dp(Dim.U40) - y > h) page.glideTo(top + v.getHeight() + Ui.dp(Dim.U40) - h);
    }

    @Override
    boolean handleKey(KeyEvent e) {
        return zoner.handleKey(e, act.getCurrentFocus());
    }
}
