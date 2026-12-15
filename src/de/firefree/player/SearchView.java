package de.firefree.player;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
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
    private final LinearLayout box;
    private final Zoner.Zone headerZone = new Zoner.Zone("header"), fieldZone = new Zoner.Zone("field"), listZone = new Zoner.Zone("list");
    private final Zoner.Zone chipZone = new Zoner.Zone("chips"); // recent searches / result filter (a row between the field and the list)
    private static final String[] FILTERS = {"Alle", "Filme", "Serien", "Personen"};
    private int filter;
    private List<Jf.Item> lastItems = new ArrayList<>();
    private List<org.json.JSONObject> lastPeople = new ArrayList<>();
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
        page.setFillViewport(false);
        LayoutParams pp = new LayoutParams(-1, -1);
        pp.topMargin = Ui.dp(Dim.U204);
        addView(page, pp);
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.U12), Ui.dp(MARGIN), Ui.dp(Dim.U60));
        page.content.addView(box, new LinearLayout.LayoutParams(-1, -2));

        TextView t = Ui.text(a, "Suchen", Dim.T_PAGE, Ui.TEXT, Ui.BOLD);
        LayoutParams tl = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        tl.leftMargin = Ui.dp(MARGIN);
        tl.topMargin = Ui.dp(Dim.U106);
        addView(t, tl);

        input = new EditText(a);
        input.setHint("Filme, Serien");
        input.setHintTextColor(Ui.INK3);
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
            @Override public void afterTextChanged(Editable s) { ui.removeCallbacks(go); ui.postDelayed(go, 400); }
        });
        // OK on the field opens the keyboard (the field takes focus, but Fire TV only shows the keyboard on a click)
        input.setOnClickListener(v -> ((InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(input, 0));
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
        headerZone.v.addAll(header.focusables);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
        showGenres();
    }

    private final Runnable go = this::query;

    private void query() {
        String term = input.getText().toString().trim();
        final int g = ++run;
        if (term.isEmpty()) { showGenres(); return; }
        io.execute(() -> {
            try {
                List<Jf.Item> items = Jf.parse(jf.search(term, false));
                List<org.json.JSONObject> people = new ArrayList<>();
                try {
                    org.json.JSONArray ps = new org.json.JSONObject(jf.http("GET", "/Persons?userId=" + jf.user() + "&searchTerm=" + java.net.URLEncoder.encode(term, "UTF-8") + "&Limit=14", null)).optJSONArray("Items");
                    for (int i = 0; ps != null && i < ps.length(); i++) people.add(ps.getJSONObject(i));
                } catch (Exception ignored) {}
                ui.post(() -> { if (g == run && !destroyed) { lastItems = items; lastPeople = people; showResults(items); } });
            } catch (Exception ignored) {}
        });
    }

    private void reset() {
        box.removeAllViews();
        listZone.v.clear();
        chipZone.v.clear();
        chipZone.last = 0;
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
            TextView c = Ui.text(act, labels.get(i), Dim.T_CAPTION, on ? 0xFF000000 : 0xFFE8E8EA, Ui.BOLD);
            c.setGravity(Gravity.CENTER);
            c.setPadding(Ui.dp(Dim.U14), 0, Ui.dp(Dim.U14), 0);
            c.setBackground(Ui.box(on ? 0xFFFFFFFF : 0xFF1C1C1E, Dim.CTRL / 2f, on ? 0 : 0xFF2A2A2C, Math.max(1, Ui.dp(Dim.HAIR))));
            Focus.make(c, Dim.CTRL / 2f);
            Press.click(c, Focus.SCALE, .94f, () -> pick.accept(idx));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U30));
            cl.rightMargin = Ui.dp(Dim.U8);
            row.addView(c, cl);
            chipZone.v.add(c);
        }
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
        rl.bottomMargin = Ui.dp(Dim.U12);
        box.addView(row, rl);
    }

    /** Empty field: genre tiles, 5 per line. */
    private void showGenres() {
        reset();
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
            List<String> gs = jf.genres(true);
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

    private void showResults(List<Jf.Item> all) {
        reset();
        listZone.cols(Dim.cols(Dim.POSTER_W));
        if (!all.isEmpty() || !lastPeople.isEmpty()) chips(java.util.Arrays.asList(FILTERS), filter, i -> { filter = i; showResults(lastItems); });
        if (filter == 3) { showPeople(); return; }
        List<Jf.Item> items = new ArrayList<>();
        for (Jf.Item it : all) if (filter == 0 || filter == 1 && "Movie".equals(it.type) || filter == 2 && ("Series".equals(it.type) || it.isEpisode())) items.add(it);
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
            Cards.C c = Cards.poster(act, it, Dim.POSTER_W, Dim.POSTER_H, 2, true, i % Dim.cols(Dim.POSTER_W) == Dim.cols(Dim.POSTER_W) - 1 ? 0 : Ui.dp(Dim.GAP));
            Press.click(c.focus, Focus.SCALE, .94f, () -> { remember(); nav.openDetail(it.id); });
            line.addView(c.wrap);
            listZone.v.add(c.focus);
            pics.add(c.pic);
        }
        windowSoon();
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
                TextView in = Ui.text(act, name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(), Dim.T_LEAD, 0xFFD8D8DC, Ui.BOLD);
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

    void focusStart() { input.requestFocus(); }

    @Override
    public List<Zoner.Zone> zones() {
        List<Zoner.Zone> out = new ArrayList<>();
                out.add(headerZone);
        out.add(fieldZone);
        if (!chipZone.v.isEmpty()) out.add(chipZone);
        out.add(listZone);
        return out;
    }

    @Override
    public void reveal(Zoner.Zone z, int idx, boolean vertical) {
        if (z != listZone) { if (vertical) page.glideTo(0); return; }
        if (idx < 0) return;
        View v = z.v.get(idx), c = v;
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
