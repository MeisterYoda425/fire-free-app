package de.firefree.player;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phone search (like the TV's SearchView): a field at the top with the system keyboard (opens by itself, ~300 ms after the
 * last letter it searches), while it is empty "Zuletzt gesucht" (last 10 terms) above the genre tiles in 2 columns, result groups as
 * rows (Filme, Serien, Folgen, Songs, Alben, Künstler, Menschen). Songs: tap plays, swipe right adds to the queue, long press opens the
 * track menu; Alben and Künstler open their page.
 */
final class PhoneSearch extends Screen {
    final PhoneActivity a;
    private final Jf jf;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final Page page;
    private final LinearLayout box;
    private final EditText input;
    private final List<RoundImage> pics = new ArrayList<>();
    private LinearLayout recentBox;
    private int run, lastOver;
    private android.view.ViewTreeObserver.OnGlobalLayoutListener layoutWatch;
    private boolean destroyed, opened;
    // results per source: server (srv*), local fuzzy index (loc*), downloads (dl), lyrics server (lyr); a source counts only for the term it answered
    private volatile boolean offline;
    private String srvTerm = "", locTerm = "", lyrTerm = "";
    private List<Jf.Item> srvItems = new ArrayList<>();
    private List<JSONObject> srvPeople = new ArrayList<>(), srvSongs = new ArrayList<>(), srvAlbums = new ArrayList<>(), srvArtists = new ArrayList<>();
    private List<JSONObject> locSongs = new ArrayList<>(), locAlbums = new ArrayList<>(), locArtists = new ArrayList<>(), locLists = new ArrayList<>();
    private List<JSONObject> dlSongs = new ArrayList<>(), lyr = new ArrayList<>(), curLists = new ArrayList<>(), curLyr = new ArrayList<>();
    private MicView mic;
    private android.speech.SpeechRecognizer sr;
    private boolean listening;

    private static int mix(int x, int y, float t) {
        return Color.rgb(Math.round(Color.red(x) * (1 - t) + Color.red(y) * t), Math.round(Color.green(x) * (1 - t) + Color.green(y) * t),
                Math.round(Color.blue(x) * (1 - t) + Color.blue(y) * t));
    }

    /** Searches for a text that comes from somewhere else (a song kept from the radio). */
    void type(String text) { wishMode(false); input.setText(text); input.setSelection(input.length()); }

    PhoneSearch(PhoneActivity a) {
        super(a);
        this.a = a;
        this.jf = a.jf;
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        int top = P.top + Ui.dp(P.TOP_GAP), barH = Ui.dp(44);
        page = new Page(a);
        page.setFillViewport(false);
        LayoutParams pp = new LayoutParams(-1, -1);
        pp.topMargin = top + barH + Ui.dp(P.S2);
        addView(page, pp);
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setPadding(0, Ui.dp(P.S1), 0, P.pageEnd());
        page.content.addView(box, new LinearLayout.LayoutParams(-1, -2));
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
        page.setOnTouchListener((v, e) -> { if (e.getActionMasked() == MotionEvent.ACTION_MOVE) hideKeyboard(); return false; });

        // top row: round back arrow, then the field as a pill
        IconView back = new IconView(a, IconView.BACK, 20);
        back.setBackground(Glass.circle());
        back.setContentDescription("Zurück");
        PhoneLogin.tap(back, a::back);
        LayoutParams bl = new LayoutParams(barH, barH, Gravity.TOP | Gravity.START);
        bl.leftMargin = Ui.dp(P.EDGE);
        bl.topMargin = top;
        addView(back, bl);

        FrameLayout fw = new FrameLayout(a);
        fw.setBackground(Ui.box(Ui.CARD, P.R_SHEET, 0, 0));
        IconView mag = new IconView(a, IconView.SEARCH, 18);
        mag.setColor(Ui.INK3);
        fw.addView(mag, new FrameLayout.LayoutParams(Ui.dp(40), -1, Gravity.START));
        input = new EditText(a);
        input.setHint("Filme, Serien, Musik …");
        input.setHintTextColor(Ui.INK3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.dp(P.T_BODY + 1));
        input.setSingleLine(true);
        input.setIncludeFontPadding(false);
        input.setBackground(null);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(Ui.dp(40), 0, Ui.dp(44), 0);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int x, int y, int z) {}
            @Override public void onTextChanged(CharSequence s, int x, int y, int z) {}
            @Override public void afterTextChanged(Editable s) { ui.removeCallbacks(go); ui.removeCallbacks(loc); if (wishing) return; ui.postDelayed(go, 300); ui.postDelayed(loc, 150); }
        });
        input.setOnEditorActionListener((v, act, e) -> { ui.removeCallbacks(go); if (wishing) { advise(input.getText().toString().trim()); return true; } query(); runLocal(); remember(); hideKeyboard(); return true; });
        fw.addView(input, new FrameLayout.LayoutParams(-1, -1));
        if (android.speech.SpeechRecognizer.isRecognitionAvailable(a)) { // no recognizer on the device: no button
            mic = new MicView(a);
            mic.setContentDescription("Spracheingabe");
            PhoneLogin.tap(mic, this::micTap);
            fw.addView(mic, new FrameLayout.LayoutParams(Ui.dp(44), -1, Gravity.END));
        }
        LayoutParams il = new LayoutParams(-1, barH, Gravity.TOP | Gravity.START);
        il.leftMargin = Ui.dp(P.EDGE + 44 + P.S1);
        il.rightMargin = Ui.dp(P.EDGE);
        il.topMargin = top;
        addView(fw, il);

        // keep the last results above the keyboard
        layoutWatch = () -> {
            Rect r = new Rect();
            getWindowVisibleDisplayFrame(r);
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            int over = Math.max(0, loc[1] + getHeight() - r.bottom);
            if (over != lastOver) { lastOver = over; page.setPadding(0, 0, 0, over); }
        };
        getViewTreeObserver().addOnGlobalLayoutListener(layoutWatch);
        SearchIndex.Net.ensure(jf, () -> ui.post(() -> { if (!destroyed && input.length() > 0 && !wishing && run != advisedRun) { query(); runLocal(); } }));
        showGenres();
    }

    private final Runnable go = this::query;
    private final Runnable loc = this::runLocal;

    // ------------------------------------------------------------------ voice input (offline recognizer preferred)
    /** A microphone drawn by hand (no icon of it exists); while listening the light takes its place and follows the voice. */
    private static final class MicView extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        float level;
        KiLight light;
        MicView(Context c) { super(c); fresh(); }
        private void fresh() {
            light = new KiLight(getContext(), LoopLogic.TINY, () -> level);
            light.setBounds(0, 0, getWidth(), getHeight());
            light.setCallback(this);
        }
        /** The light runs from here along the words in the field; the microphone is back at once. */
        void leaveTo(EditText in, View page) {
            if (light.shown() < 1 || in.getLayout() == null) return;
            int[] f = new int[2], at = new int[2], own = new int[2];
            in.getLocationOnScreen(f);
            page.getLocationOnScreen(at);
            getLocationOnScreen(own);
            light.setBounds(own[0] - at[0], own[1] - at[1], own[0] - at[0] + getWidth(), own[1] - at[1] + getHeight());
            light.fly(page, f[0] - at[0] + in.getTotalPaddingLeft(), f[1] - at[1] + in.getHeight() / 2f + in.getTextSize() * .72f,
                    Math.min(in.getWidth() - in.getTotalPaddingLeft() - in.getTotalPaddingRight(), in.getLayout().getLineWidth(0)));
            fresh();
            invalidate();
        }
        @Override protected boolean verifyDrawable(android.graphics.drawable.Drawable d) { return d == light || super.verifyDrawable(d); }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { light.setBounds(0, 0, w, h); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            light.draw(c);
            if (light.shown() == 1) return;
            float w = getWidth(), h = getHeight(), u = Ui.dp(1), cx = w / 2;
            p.setColor(Ui.INK3);
            p.setAlpha(Math.round(p.getAlpha() * (1 - light.shown())));
            p.setStyle(android.graphics.Paint.Style.FILL);
            c.drawRoundRect(cx - 3.5f * u, h / 2 - 9 * u, cx + 3.5f * u, h / 2 + 2 * u, 3.5f * u, 3.5f * u, p);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(1.6f * u);
            p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            c.drawArc(cx - 7 * u, h / 2 - 8 * u, cx + 7 * u, h / 2 + 6 * u, 0, 180, false, p);
            c.drawLine(cx, h / 2 + 6 * u, cx, h / 2 + 10 * u, p);
        }
    }

    private void micTap() {
        if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, 4711);
            return;
        }
        if (listening) { if (sr != null) sr.stopListening(); return; }
        try {
            if (sr == null) {
                sr = android.speech.SpeechRecognizer.createSpeechRecognizer(a);
                sr.setRecognitionListener(new android.speech.RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle b) {}
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float v) { mic.level = Math.max(.01f, Math.min(1, (v + 2) / 12)); } // -2 to 10 dB
                    @Override public void onBufferReceived(byte[] b) {}
                    @Override public void onEndOfSpeech() { mic.level = 0; mic.light.set(LoopLogic.THINK); }
                    @Override public void onEvent(int t, Bundle b) {}
                    @Override public void onError(int e) { mic.light.set(LoopLogic.ERROR); micState(false); }
                    @Override public void onPartialResults(Bundle b) { heard(b, false); }
                    @Override public void onResults(Bundle b) { heard(b, true); micState(false); }
                });
            }
            hideKeyboard();
            Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "de-DE")
                    .putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            micState(true);
            sr.startListening(i);
        } catch (Exception e) { micState(false); }
    }

    private void micState(boolean on) { listening = on; if (mic != null) { mic.level = 0; mic.light.set(on ? LoopLogic.LISTEN : LoopLogic.DONE); } }

    private void heard(Bundle b, boolean fin) {
        ArrayList<String> l = b == null ? null : b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
        if (l == null || l.isEmpty() || destroyed) return;
        input.setText(l.get(0));
        input.setSelection(input.getText().length());
        if (fin) mic.leaveTo(input, a.getWindow().getDecorView());
        if (fin && wishing) advise(input.getText().toString().trim());
        else if (fin) { ui.removeCallbacks(go); query(); runLocal(); remember(); }
    }

    /** PhoneActivity.onRequestPermissionsResult hands the microphone answer here. */
    void onPermission(boolean granted) { if (granted) micTap(); }

    private void showKeyboard() {
        input.requestFocus();
        InputMethodManager m = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.showSoftInput(input, 0);
    }

    private void hideKeyboard() {
        InputMethodManager m = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private void query() {
        String term = input.getText().toString().trim();
        final int g = ++run;
        if (term.isEmpty()) { showGenres(); return; }
        askScenes(term, g);
        final String key = DataCache.key(jf.user(), "search", term.toLowerCase(java.util.Locale.ROOT));
        // the last answer for the same term shows at once (any age); the server is always asked again, a differing answer replaces it
        io.execute(() -> { if (g != run) return; DataCache.of(jf.ctx.getFilesDir()).swr(key, "search", 0, () -> searchJson(term), new DataCache.Sink() { // a query already replaced by a newer one is dropped before it starts (PH-41)
            @Override public void data(String json, boolean cached) {
                try {
                    JSONObject o = new JSONObject(json);
                    List<Jf.Item> items = Jf.parse(o.optJSONArray("i") == null ? null : o.optJSONArray("i").toString());
                    List<JSONObject> people = MusicApi.items(o.optJSONArray("p")), albums = MusicApi.items(o.optJSONArray("al")), artists = MusicApi.items(o.optJSONArray("ar")), songs = MusicApi.items(o.optJSONArray("s"));
                    ui.post(() -> {
                        if (g != run || destroyed) return;
                        srvItems = items; srvPeople = people; srvSongs = songs; srvAlbums = albums; srvArtists = artists; srvTerm = term; offline = false;
                        render();
                    });
                } catch (Exception ignored) {}
            }

            @Override public void fail(boolean hadCache) {
                if (hadCache) return; // the cached answer stays on screen
                ui.post(() -> { if (g == run && !destroyed) { offline = true; render(); } });
            }
        }); });
        if (term.length() >= 3) io.execute(() -> { if (g != run) return; // lyrics: a section only when the server knows /lyrics/search and a hit is a song of the index
            org.json.JSONArray hits = SearchIndex.Net.lyrics(jf, term);
            SearchIndex ix = SearchIndex.Net.CUR;
            List<JSONObject> out = new ArrayList<>();
            for (int i = 0; hits != null && ix != null && i < hits.length() && out.size() < 10; i++) {
                JSONObject h = hits.optJSONObject(i);
                if (h == null) continue;
                SearchIndex.E e = ix.match(h.optString("artist"), h.optString("title"), h.optString("file"));
                try { if (e != null) out.add(new JSONObject().put("title", e.name).put("artist", e.artist).put("snippet", h.optString("snippet")).put("_t", e.json)); } catch (Exception ignored) {}
            }
            ui.post(() -> { if (g == run && !destroyed) { lyr = out; lyrTerm = term; render(); } });
        });
    }

    /** Instant results while typing: the local fuzzy index (songs, albums, artists, playlists) and the downloaded songs. */
    private void runLocal() {
        final String term = input.getText().toString().trim();
        if (term.isEmpty()) return;
        io.execute(() -> {
            List<JSONObject> s1 = new ArrayList<>(), al = new ArrayList<>(), ar = new ArrayList<>(), pl = new ArrayList<>(), dl = new ArrayList<>();
            SearchIndex ix = SearchIndex.Net.CUR;
            if (ix != null) {
                objs(ix.search(term, "Audio", 8), s1); objs(ix.search(term, "MusicAlbum", 12), al);
                objs(ix.search(term, "MusicArtist", 12), ar); objs(ix.search(term, "Playlist", 8), pl);
            }
            objs(SearchIndex.Net.downloaded(a).search(term, "Audio", 30), dl);
            ui.post(() -> {
                if (destroyed || !term.equals(input.getText().toString().trim())) return;
                locSongs = s1; locAlbums = al; locArtists = ar; locLists = pl; dlSongs = dl; locTerm = term;
                render();
            });
        });
    }

    private static void objs(List<SearchIndex.E> l, List<JSONObject> out) {
        for (SearchIndex.E e : l) try { out.add(new JSONObject(e.json)); } catch (Exception ignored) {}
    }

    private static List<JSONObject> merge(List<JSONObject> first, List<JSONObject> then) {
        java.util.LinkedHashMap<String, JSONObject> m = new java.util.LinkedHashMap<>();
        for (JSONObject o : first) m.put(o.optString("Id"), o);
        for (JSONObject o : then) if (!m.containsKey(o.optString("Id"))) m.put(o.optString("Id"), o);
        return new ArrayList<>(m.values());
    }

    /** Local fuzzy hits first (they come at once), the server's after them without doubles. Offline only the downloaded songs count. */
    private void render() {
        String term = input.getText().toString().trim();
        if (term.isEmpty() || destroyed || run == advisedRun) return;
        boolean s = srvTerm.equals(term), l = locTerm.equals(term);
        if (!s && !l) return;
        if (offline && !l) return;
        List<JSONObject> songs, albums, artists;
        if (offline) { songs = dlSongs; albums = artists = new ArrayList<>(); curLists = new ArrayList<>(); curLyr = new ArrayList<>(); }
        else {
            songs = merge(l ? locSongs : new ArrayList<>(), s ? srvSongs : new ArrayList<>());
            albums = merge(l ? locAlbums : new ArrayList<>(), s ? srvAlbums : new ArrayList<>());
            artists = merge(l ? locArtists : new ArrayList<>(), s ? srvArtists : new ArrayList<>());
            curLists = l ? locLists : new ArrayList<>();
            curLyr = lyrTerm.equals(term) ? lyr : new ArrayList<>();
        }
        List<AudioPlayer.Track> tr = new ArrayList<>();
        for (JSONObject o : songs) tr.add(AudioPlayer.Track.of(o));
        showResults(s && !offline ? srvItems : new ArrayList<>(), s && !offline ? srvPeople : new ArrayList<>(), tr, albums, artists);
    }

    /** All searches of one term as one document (the cache stores this); throws when every request failed, so nothing half is stored. */
    private String searchJson(String term) throws Exception {
        JSONObject o = new JSONObject();
        boolean ok = false;
        MusicApi api = new MusicApi(jf);
        String enc = URLEncoder.encode(term, "UTF-8"), u = "userId=" + jf.user() + "&searchTerm=" + enc;
        // five questions at the same time: the answer is there after the slowest one, not after all of them
        java.util.concurrent.Future<List<JSONObject>> fp = Jf.beside(() -> api.list("/Persons?" + u + "&Limit=12")),
                fs = Jf.beside(() -> api.list("/Items?" + u + "&IncludeItemTypes=Audio&Recursive=true&Limit=8&Fields=MediaSources,Genres" + MusicApi.ART)),
                fl = Jf.beside(() -> api.list("/Items?" + u + "&IncludeItemTypes=MusicAlbum&Recursive=true&Limit=12" + jf.musicScope() + "&Fields=ChildCount" + MusicApi.ART)),
                fr = Jf.beside(() -> api.list("/Artists/AlbumArtists?" + u + "&Limit=12" + jf.musicScope() + MusicApi.ART));
        try { o.put("i", new JSONObject(jf.search(term, false)).optJSONArray("Items")); ok = true; } catch (Exception ignored) {}
        JSONArray people = new JSONArray(), songs = new JSONArray(), albums = new JSONArray(), artists = new JSONArray();
        try { for (JSONObject t : fp.get()) people.put(t); ok = true; } catch (Exception ignored) {}
        o.put("p", people);
        try { for (JSONObject t : fs.get()) songs.put(t); ok = true; } catch (Exception ignored) {}
        try { for (JSONObject t : fl.get()) albums.put(t); ok = true; } catch (Exception ignored) {}
        try { for (JSONObject t : fr.get()) artists.put(t); ok = true; } catch (Exception ignored) {}
        if (!ok) throw new Exception("offline");
        return o.put("s", songs).put("al", albums).put("ar", artists).toString();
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
                if (term.equals(srvTerm) && !offline && run != advisedRun) { drawScenes(); windowSoon(); }
            });
        }, "ff-scenes");
        t.setDaemon(true);
        t.start();
    }

    private void drawScenes() {
        String term = input.getText().toString().trim();
        if (scenes == null || filter > 2 || offline || !scenes.term.equals(term) || !srvTerm.equals(term)) return; // after the server's own hits, or they would push it down
        List<Scenes.Hit> l = scenes.of(filter);
        scenes.correct(box, !l.isEmpty());
        if (l.isEmpty()) return;
        shared = null; // a row of its own
        LinearLayout row = strip("Szenen", l.size(), P.WIDE_W + P.S1 + 4);
        for (Scenes.Hit h : l) {
            Cards.C c = Cards.landscape(a, h.item, Jf.still(h.item, 360), P.WIDE_W, P.WIDE_H, h.title(), h.quote(), Ui.dp(P.S1 + 4));
            c.focus.setContentDescription(h.title() + ", " + h.quote());
            PhoneLogin.tap(c.focus, () -> { remember(); ThemeMusic.watch(a, h.item.id, h.startMs * PlayerLogic.TICKS_PER_MS); });
            row.addView(c.wrap);
            pics.add(c.pic);
        }
        if (!scenes.partial) return;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = Ui.dp(P.EDGE);
        lp.topMargin = Ui.dp(P.S1);
        box.addView(Ui.text(a, Scenes.PARTIAL, P.T_META, Ui.TEXT2, Ui.REGULAR), lp);
    }

    private void reset() {
        box.removeAllViews();
        pics.clear();
    }

    private TextView heading(String s, int topDp) {
        TextView h = Ui.text(a, s, P.T_ROW, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = Ui.dp(P.EDGE);
        lp.topMargin = Ui.dp(topDp);
        box.addView(h, lp);
        return h;
    }

    // ------------------------------------------------------------------ "Zuletzt gesucht": the last 10 terms, in the prefs
    private List<String> recents() {
        List<String> l = new ArrayList<>();
        try {
            JSONArray ja = new JSONArray(jf.prefs.getString("recentSearches", "[]"));
            for (int i = 0; i < ja.length() && l.size() < 10; i++) if (!ja.optString(i).isEmpty()) l.add(ja.optString(i));
        } catch (Exception ignored) {}
        return l;
    }

    private void saveRecents(List<String> l) {
        JSONArray ja = new JSONArray();
        for (String s : l) ja.put(s);
        jf.prefs.edit().putString("recentSearches", ja.toString()).apply();
    }

    /** Puts the current term at the front of the list (a search that was sent or a result that was opened). */
    private void remember() {
        String t = input.getText().toString().trim();
        if (t.isEmpty()) return;
        List<String> l = recents();
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).equalsIgnoreCase(t)) l.remove(i);
        l.add(0, t);
        while (l.size() > 10) l.remove(l.size() - 1);
        saveRecents(l);
    }

    private void fillRecents() {
        if (recentBox == null) return;
        recentBox.removeAllViews();
        List<String> l = recents();
        if (l.isEmpty()) return;
        TextView h = Ui.text(a, "Zuletzt gesucht", P.T_ROW, Ui.TEXT, Ui.BOLD);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.leftMargin = Ui.dp(P.EDGE);
        hp.topMargin = Ui.dp(P.S1);
        recentBox.addView(h, hp);
        for (String term : l) {
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.S1), 0);
            IconView mag = new IconView(a, IconView.SEARCH, 18);
            mag.setColor(Ui.INK3);
            r.addView(mag, new LinearLayout.LayoutParams(Ui.dp(24), Ui.dp(24)));
            TextView t = Ui.text(a, term, P.T_LEAD, Ui.TEXT, Ui.REGULAR);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
            tl.leftMargin = Ui.dp(P.GAP);
            r.addView(t, tl);
            PhoneNowIcon x = new PhoneNowIcon(a, PhoneNowIcon.CLOSE, 18);
            x.setColor(Ui.INK3);
            x.setContentDescription("Entfernen");
            PhoneNowPlaying.tap(x, () -> {
                List<String> cur = recents();
                for (int i = cur.size() - 1; i >= 0; i--) if (cur.get(i).equalsIgnoreCase(term)) cur.remove(i);
                saveRecents(cur);
                fillRecents();
            });
            r.addView(x, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(48)));
            PhoneNowPlaying.tap(r, () -> {
                wishMode(false);
                input.setText(term);
                input.setSelection(term.length());
                ui.removeCallbacks(go); // setText started the delayed search: do it now instead
                query();
                remember();
                hideKeyboard();
            });
            recentBox.addView(r, new LinearLayout.LayoutParams(-1, Ui.dp(48)));
        }
    }

    /** Empty field: the last searches, then genre tiles, 2 per line. */
    // ------------------------------------------------------------------ film advisor: asked only on a tap, Enter or a spoken wish
    private boolean wishing; // the field holds a wish: no search while typing
    private int advisedRun = -1; // while run is this one, the advice stays: late search answers must not replace it

    private void wishMode(boolean on) {
        wishing = on;
        input.setHint(on ? "Was möchtest du sehen?" : "Filme, Serien, Musik …");
        input.setImeOptions(on ? EditorInfo.IME_ACTION_SEND : EditorInfo.IME_ACTION_SEARCH);
    }

    private void advise(String wish) {
        if (wish.isEmpty()) return;
        final int g = advisedRun = ++run;
        ui.removeCallbacks(go);
        ui.removeCallbacks(loc);
        wishMode(false);
        hideKeyboard();
        reset();
        KiLight light = KiLight.beside(advisorText("Einen Moment …", Ui.TEXT2), 26, LoopLogic.THINK, false);
        new Thread(() -> {
            Ai.Advice r = Ai.advise(jf, wish);
            ui.post(() -> {
                if (g != run || destroyed) return;
                reset();
                TextView h = heading("Für „" + wish + "“", P.S1);
                if (!r.hits.isEmpty()) { light.to(h, false); light.answered(); }
                if (!r.note.isEmpty()) advisorText(r.note, Ui.TEXT2);
                for (Ai.Hit hit : r.hits) {
                    LinearLayout row = new LinearLayout(a);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setBackground(Ui.box(Ui.CARD, P.R_CARD, 0, 0));
                    row.setPadding(Ui.dp(P.S2), Ui.dp(P.GAP), Ui.dp(P.S2), Ui.dp(P.GAP));
                    row.addView(Ui.text(a, hit.item.name, P.T_BODY, Ui.TEXT, Ui.BOLD), new LinearLayout.LayoutParams(-1, -2));
                    row.addView(Ui.text(a, hit.facts(), P.T_CAPTION, Ui.INK3, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
                    if (!hit.why.isEmpty()) row.addView(Ui.text(a, hit.why, P.T_META, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
                    PhoneLogin.tap(row, () -> a.openDetail(hit.item.id));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                    lp.setMargins(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), 0);
                    box.addView(row, lp);
                }
            });
        }, "ff-advisor").start();
    }

    private TextView advisorText(String s, int color) {
        TextView t = Ui.text(a, s, P.T_BODY, color, Ui.REGULAR);
        t.setPadding(Ui.dp(P.EDGE), Ui.dp(P.GAP), Ui.dp(P.EDGE), 0);
        t.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(t, new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    private void showGenres() {
        reset();
        TextView ask = Ui.text(a, "Film-Berater", P.T_BODY, Ui.TEXT, Ui.MEDIUM);
        ask.setGravity(Gravity.CENTER);
        ask.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
        KiLight.beside(ask, 22, LoopLogic.SIGN, false);
        ask.setBackground(Ui.box(0xFF1C1C1E, P.CTRL / 2f, Ui.LINE, Math.max(1, Ui.dp(1))));
        PhoneLogin.tap(ask, () -> { wishMode(!wishing); if (wishing) showKeyboard(); else hideKeyboard(); });
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-2, Ui.dp(36));
        al.setMargins(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), Ui.dp(P.S1));
        box.addView(ask, al);
        recentBox = new LinearLayout(a);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(recentBox, new LinearLayout.LayoutParams(-1, -2));
        fillRecents();
        heading("Nach Genre durchsuchen", recents().isEmpty() ? P.S1 : P.S3);
        final int gen = run; // two quick clears would otherwise add the tiles twice
        io.execute(() -> {
            List<String> gs = ShowLogic.menu(jf.genres(true));
            ui.post(() -> {
                if (destroyed || gen != run || !input.getText().toString().trim().isEmpty()) return;
                int gap = Ui.dp(12);
                int w = (getResources().getDisplayMetrics().widthPixels - 2 * Ui.dp(P.EDGE) - gap) / 2;
                LinearLayout line = null;
                for (int i = 0; i < gs.size(); i++) {
                    if (i % 2 == 0) {
                        line = new LinearLayout(a);
                        line.setOrientation(LinearLayout.HORIZONTAL);
                        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
                        ll.topMargin = gap;
                        ll.leftMargin = ll.rightMargin = Ui.dp(P.EDGE);
                        box.addView(line, ll);
                    }
                    final String name = gs.get(i);
                    int col = SearchView.tileColor((i * 137.5f) % 360f); // golden angle, same colours as the TV
                    FrameLayout tile = new FrameLayout(a);
                    GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {mix(col, 0xFFFFFFFF, .10f), mix(col, 0xFF000000, .14f)});
                    gd.setCornerRadius(Ui.dp(P.R_CARD));
                    tile.setBackground(gd);
                    GenreIcon gi = new GenreIcon(a, name, (mix(col, 0xFFFFFFFF, .55f) & 0x00FFFFFF) | 0x59000000);
                    FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(Ui.dp(P.S4), Ui.dp(P.S4), Gravity.TOP | Gravity.END);
                    gl.rightMargin = gl.topMargin = Ui.dp(P.S1);
                    tile.addView(gi, gl);
                    TextView nm = Ui.text(a, name, P.T_BODY, Ui.TEXT, Ui.BOLD);
                    nm.setSingleLine(true);
                    nm.setEllipsize(TextUtils.TruncateAt.END);
                    FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.START);
                    nl.leftMargin = Ui.dp(P.GAP);
                    nl.rightMargin = Ui.dp(P.S1);
                    nl.bottomMargin = Ui.dp(P.GAP);
                    tile.addView(nm, nl);
                    PhoneLogin.tap(tile, () -> {
                        Grid g = new Grid();
                        g.title = name; g.types = "Movie,Series"; g.genre = name; g.sortBy = "SortName"; g.ascending = true;
                        a.openGrid(g);
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, Ui.dp(84));
                    if (i % 2 == 0) lp.rightMargin = gap;
                    line.addView(tile, lp);
                }
            });
        });
    }

    private LinearLayout shared; // the last row of tiles
    private int left; // dp still free in it

    /** A horizontal row of n tiles (dp wide, gap included) under a heading; returns the strip the cards go into. Few tiles go beside the ones before them. */
    private LinearLayout strip(String title, int n, int dp) {
        LinearLayout group = new LinearLayout(a), tiles = new LinearLayout(a);
        group.setOrientation(LinearLayout.VERTICAL);
        TextView h = Ui.text(a, title, P.T_ROW, Ui.TEXT, Ui.BOLD);
        h.setSingleLine(true);
        group.addView(h, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = Ui.dp(P.GAP);
        group.addView(tiles, tl);
        int w = Math.max(n * dp, title.length() * 12);
        boolean beside = shared != null && box.getChildCount() > 0 && box.getChildAt(box.getChildCount() - 1) == shared.getParent() && w <= left;
        if (!beside) {
            newStrip();
            android.util.DisplayMetrics m = getResources().getDisplayMetrics();
            left = (int) (m.widthPixels / m.density) - 2 * P.EDGE + P.GAP; // the last tile's gap may hang over
        }
        left -= w;
        shared.addView(group, new LinearLayout.LayoutParams(-2, -2));
        return tiles;
    }

    private void newStrip() {
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        hs.setClipToPadding(false);
        hs.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S3), Ui.dp(P.EDGE), 0);
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        box.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        shared = row;
    }

    private static final String[] FILTERS = {"Alle", "Filme", "Serien", "Musik", "Personen", "Neu", "Berater"};
    private int filter; // index in FILTERS
    private Runnable reshow;

    /** Row of filter chips above the results: tapping one shows only that kind of result (the answer is kept, nothing is asked again). */
    private void addChips() {
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), 0);
        for (int i = 0; i < FILTERS.length; i++) {
            final int idx = i;
            boolean on = i == filter;
            TextView c = Ui.text(a, FILTERS[i], P.T_BODY, on ? 0xFF000000 : Ui.TEXT, Ui.MEDIUM);
            c.setGravity(Gravity.CENTER);
            c.setPadding(Ui.dp(P.S2), 0, Ui.dp(P.S2), 0);
            c.setBackground(Ui.box(on ? 0xFFFFFFFF : 0xFF1C1C1E, P.CTRL / 2f, on ? 0 : Ui.LINE, Math.max(1, Ui.dp(1))));
            PhoneLogin.tap(c, () -> {
                if (idx == 6) advise(input.getText().toString().trim());
                else if (filter != idx) { filter = idx; if (reshow != null) reshow.run(); }
            });
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, Ui.dp(36));
            cl.rightMargin = Ui.dp(P.S1);
            row.addView(c, cl);
            if (on) hs.post(() -> hs.scrollTo(Math.max(0, c.getRight() + Ui.dp(P.EDGE) - hs.getWidth()), 0)); // the chosen one stays in view
        }
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        box.addView(hs, new LinearLayout.LayoutParams(-1, -2));
    }

    private void showResults(List<Jf.Item> items0, List<JSONObject> people0, List<AudioPlayer.Track> songs0, List<JSONObject> albums0, List<JSONObject> artists0) {
        reshow = () -> showResults(items0, people0, songs0, albums0, artists0);
        reset();
        boolean any = !items0.isEmpty() || !people0.isEmpty() || !songs0.isEmpty() || !albums0.isEmpty() || !artists0.isEmpty() || !curLists.isEmpty() || !curLyr.isEmpty();
        addChips();
        if (filter == 5) { freePage(); return; }
        final String best = filter == 0 ? showBest(items0, songs0, albums0, artists0) : null; // not listed again below
        List<Jf.Item> items = new ArrayList<>();
        for (Jf.Item it : items0) if (!it.id.equals(best)) if (filter == 0 || filter == 1 && "Movie".equals(it.type) || filter == 2 && ("Series".equals(it.type) || it.isEpisode())) items.add(it);
        List<JSONObject> people = filter == 0 || filter == 4 ? people0 : new ArrayList<>();
        boolean music = filter == 0 || filter == 3;
        List<AudioPlayer.Track> songs = music ? new ArrayList<>(songs0) : new ArrayList<>();
        List<JSONObject> albums = music ? new ArrayList<>(albums0) : new ArrayList<>(), artists = music ? new ArrayList<>(artists0) : new ArrayList<>(), lists = new ArrayList<>(curLists);
        if (best != null) {
            songs.removeIf(t -> best.equals(t.it.id));
            for (List<JSONObject> l : java.util.Arrays.asList(albums, artists, lists)) l.removeIf(o -> best.equals(o.optString("Id")));
        }
        List<Jf.Item> films = new ArrayList<>(), series = new ArrayList<>(), eps = new ArrayList<>();
        for (Jf.Item it : items) {
            if ("Movie".equals(it.type)) films.add(it);
            else if ("Series".equals(it.type)) series.add(it);
            else if (it.isEpisode()) eps.add(it);
        }
        if (best == null && films.isEmpty() && series.isEmpty() && eps.isEmpty() && people.isEmpty() && songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && curLists.isEmpty() && curLyr.isEmpty()) {
            TextView t = Ui.text(a, offline ? "Keine Verbindung zum Server." : "Keine Treffer.", P.T_BODY, Ui.TEXT2, Ui.REGULAR);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = Ui.dp(P.EDGE);
            lp.topMargin = Ui.dp(P.S2);
            box.addView(t, lp);
            drawScenes();
            windowSoon();
            return;
        }
        posters("Filme", films);
        posters("Serien", series);
        if (!eps.isEmpty()) {
            LinearLayout row = strip("Folgen", eps.size(), P.WIDE_W + P.S1 + 4);
            for (Jf.Item e : eps) {
                String sub = (e.series == null ? "" : e.series + " · ") + e.episodeLabel(" · ");
                Cards.C c = Cards.landscape(a, e, Jf.still(e, 360), P.WIDE_W, P.WIDE_H, e.name, sub, Ui.dp(P.S1 + 4));
                PhoneLogin.tap(c.focus, () -> { remember(); if ("Book".equals(e.type)) { BookReader.open(a, e.id); return; } a.openDetail(e.id); });
                row.addView(c.wrap);
                pics.add(c.pic);
            }
        }
        musicTiles(albums, artists, lists);
        if (!people.isEmpty()) {
            LinearLayout row = strip("Menschen", people.size(), 84 + P.S1);
            int d = Ui.dp(72);
            for (JSONObject p : people) {
                String name = p.optString("Name"), pid = p.optString("Id"), tag = p.optString("PrimaryImageTag", null);
                LinearLayout cm = new LinearLayout(a);
                cm.setOrientation(LinearLayout.VERTICAL);
                cm.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(84), -2);
                cl.rightMargin = Ui.dp(P.S1);
                FrameLayout pf = new FrameLayout(a);
                if (tag != null && !tag.isEmpty()) {
                    RoundImage img = new RoundImage(a, d / 2f);
                    Img.later(img, new Jf.Pic(Jf.person(pid, tag), null));
                    pf.addView(img, new FrameLayout.LayoutParams(-1, -1));
                    pics.add(img);
                } else {
                    TextView in = Ui.text(a, initials(name), P.T_ROW, 0xFFD0D0D6, Ui.BOLD);
                    in.setGravity(Gravity.CENTER);
                    in.setBackground(Ui.oval(0xFF34363E, 0, 0));
                    pf.addView(in, new FrameLayout.LayoutParams(-1, -1));
                }
                PhoneLogin.tap(pf, () -> {
                    Grid g = new Grid();
                    g.title = name; g.types = "Movie,Series"; g.personId = pid; g.sortBy = "SortName"; g.ascending = true;
                    a.openGrid(g);
                });
                cm.addView(pf, new LinearLayout.LayoutParams(d, d));
                TextView n = Ui.text(a, name, P.T_CAPTION, Ui.TEXT, Ui.MEDIUM);
                n.setMaxLines(2);
                n.setEllipsize(TextUtils.TruncateAt.END);
                n.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
                nl.topMargin = Ui.dp(P.S1);
                cm.addView(n, nl);
                row.addView(cm, cl);
            }
        }
        songs(songs); // a list, below all the tiles
        if (music && !offline) { lyricsSection(); }
        drawScenes();
        windowSoon();
    }

    private void play(AudioPlayer ap, AudioPlayer.Track t) {
        remember();
        SearchIndex.Net.full(a, jf, t, f -> { List<AudioPlayer.Track> one = new ArrayList<>(); one.add(f); ap.playList(one, 0, false); });
    }

    /** One large line above the rest when a name is what was typed, or begins with it; returns its id or null. */
    private String showBest(List<Jf.Item> items, List<AudioPlayer.Track> songs, List<JSONObject> albums, List<JSONObject> artists) {
        List<String> types = new ArrayList<>(), names = new ArrayList<>();
        List<Object> all = new ArrayList<>();
        for (Jf.Item it : items) { all.add(it); types.add(it.type); names.add(it.name); }
        for (AudioPlayer.Track t : songs) { all.add(t); types.add("Audio"); names.add(t.title); }
        for (JSONObject o : artists) { all.add(o); types.add("MusicArtist"); names.add(o.optString("Name")); }
        for (JSONObject o : albums) { all.add(o); types.add("MusicAlbum"); names.add(o.optString("Name")); }
        for (JSONObject o : curLists) { all.add(o); types.add("Playlist"); names.add(o.optString("Name")); }
        int b = ShowLogic.best(types, names, input.getText().toString());
        if (b < 0) return null;
        Object hit = all.get(b);
        String type = types.get(b);
        AudioPlayer.Track tr = hit instanceof AudioPlayer.Track ? (AudioPlayer.Track) hit : null;
        JSONObject o = hit instanceof JSONObject ? (JSONObject) hit : null;
        Jf.Item it = tr != null ? tr.it : o != null ? Jf.item(o) : (Jf.Item) hit;
        boolean film = tr == null && o == null;
        LinearLayout r = new LinearLayout(a), text = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        text.setOrientation(LinearLayout.VERTICAL);
        int h = Ui.dp(88), w = !film ? h : it.isEpisode() ? h * 16 / 9 : h * 2 / 3;
        RoundImage pic = new RoundImage(a, "MusicArtist".equals(type) ? h / 2f : Ui.dp(P.R_CARD));
        Img.into(pic, film && it.isEpisode() ? Jf.still(it, w) : MusicUi.pic(it, 88));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(w, h);
        pl.rightMargin = Ui.dp(P.S2);
        r.addView(pic, pl);
        TextView n = Ui.text(a, names.get(b), P.T_HERO, Ui.TEXT, Ui.BOLD);
        n.setMaxLines(2);
        n.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(n, new LinearLayout.LayoutParams(-1, -2));
        String more = tr != null ? tr.artist : o != null ? it.artist : it.isEpisode() ? it.series : it.year > 0 ? "" + it.year : "";
        text.addView(MusicUi.text(a, ShowLogic.kind(type) + ShowLogic.more(more), P.T_BODY, Ui.TEXT2, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        r.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        PhoneLogin.tap(r, () -> {
            if (tr != null) { play(AudioPlayer.get(a, jf), tr); return; }
            remember();
            if (film) a.openDetail(it.id);
            else a.push(new PhoneAlbum(a, "MusicArtist".equals(type) ? PhoneAlbum.ARTIST : "MusicAlbum".equals(type) ? PhoneAlbum.ALBUM : PhoneAlbum.PLAYLIST, o));
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(P.S2);
        box.addView(r, lp);
        return it.id;
    }

    private void posters(String title, List<Jf.Item> list) {
        if (list.isEmpty()) return;
        LinearLayout row = strip(title, list.size(), P.POSTER_W + P.S1 + 4);
        for (Jf.Item it : list) {
            Cards.C c = Cards.poster(a, it, P.POSTER_W, P.POSTER_H, 1, true, Ui.dp(P.S1 + 4));
            PhoneLogin.tap(c.focus, () -> { remember(); if ("Book".equals(it.type)) { BookReader.open(a, it.id); return; } a.openDetail(it.id); });
            row.addView(c.wrap);
            pics.add(c.pic);
        }
    }

    // ------------------------------------------------------------------ music: Songs, Alben, Künstler
    private void songs(List<AudioPlayer.Track> songs) {
        AudioPlayer ap = AudioPlayer.get(a, jf);
        if (!songs.isEmpty()) {
            heading(offline ? "Heruntergeladen" : "Lieder", P.S3);
            LinearLayout list = new LinearLayout(a);
            list.setOrientation(LinearLayout.VERTICAL);
            for (AudioPlayer.Track t : songs) list.addView(songRow(ap, t), new LinearLayout.LayoutParams(-1, Ui.dp(56)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(P.S1);
            box.addView(list, lp);
        }
    }

    private void musicTiles(List<JSONObject> albums, List<JSONObject> artists, List<JSONObject> lists) {
        albumStrip("Alben", albums, PhoneAlbum.ALBUM);
        albumStrip("Playlists", lists, PhoneAlbum.PLAYLIST);
        if (!artists.isEmpty()) {
            LinearLayout row = strip("Künstler", artists.size(), 104 + 12);
            int d = 104;
            for (JSONObject ar : artists) {
                Jf.Item it = Jf.item(ar);
                LinearLayout card = new LinearLayout(a);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER_HORIZONTAL);
                FrameLayout pf = new FrameLayout(a);
                if (it.primaryTag != null) {
                    RoundImage c = new RoundImage(a, Ui.dp(d / 2f));
                    Img.into(c, MusicUi.pic(it, d * 2));
                    pf.addView(c, new FrameLayout.LayoutParams(-1, -1));
                } else {
                    TextView ini = Ui.text(a, MusicUi.initials(it.name), P.T_PAGE, Ui.INK3, Ui.BOLD);
                    ini.setGravity(Gravity.CENTER);
                    ini.setBackground(Ui.oval(Ui.TILE, 0, 0));
                    pf.addView(ini, new FrameLayout.LayoutParams(-1, -1));
                }
                card.addView(pf, new LinearLayout.LayoutParams(Ui.dp(d), Ui.dp(d)));
                TextView n = MusicUi.text(a, it.name, P.T_BODY - 1, Ui.TEXT, Ui.MEDIUM);
                n.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(Ui.dp(d), -2);
                nl.topMargin = Ui.dp(P.S1);
                card.addView(n, nl);
                PhoneNowPlaying.tap(card, () -> { remember(); a.push(new PhoneAlbum(a, PhoneAlbum.ARTIST, ar)); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = Ui.dp(P.GAP);
                row.addView(card, lp);
            }
        }
    }

    private void albumStrip(String title, List<JSONObject> albums, int kind) {
        if (!albums.isEmpty()) {
            LinearLayout row = strip(title, albums.size(), 132 + 12);
            int size = 132;
            for (JSONObject al : albums) {
                Jf.Item it = Jf.item(al);
                LinearLayout card = new LinearLayout(a);
                card.setOrientation(LinearLayout.VERTICAL);
                RoundImage c = new RoundImage(a, Ui.dp(P.R_CARD));
                Img.into(c, MusicUi.pic(it, size * 2));
                card.addView(c, new LinearLayout.LayoutParams(Ui.dp(size), Ui.dp(size)));
                LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(Ui.dp(size), -2);
                nl.topMargin = Ui.dp(P.S1);
                card.addView(MusicUi.text(a, it.name, P.T_BODY - 1, Ui.TEXT, Ui.MEDIUM), nl);
                String sub = it.artist != null && !it.artist.isEmpty() ? it.artist : it.year > 0 ? String.valueOf(it.year) : "";
                if (!sub.isEmpty()) card.addView(MusicUi.text(a, sub, P.T_CAPTION, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(Ui.dp(size), -2));
                PhoneNowPlaying.tap(card, () -> { remember(); a.push(new PhoneAlbum(a, kind, al)); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = Ui.dp(P.GAP);
                row.addView(card, lp);
            }
        }
    }

    /** "Songtexte": songs whose lyrics contain the words; the matching line is the second line of the row. */
    private FreeMusic.Res free; // null = the archive did not answer
    private String freeTerm, freeAsked;

    /** Filter "Neu": free music that is not on the server yet; a tap offers to load it. Asked only here, once the typing rests. */
    private void freePage() {
        String term = input.getText().toString().trim();
        if (!term.equals(freeTerm)) {
            box.addView(freeNote("Sucht kostenlose Musik im Internet \u2026"));
            if (!term.equals(freeAsked)) {
                freeAsked = term;
                ui.postDelayed(() -> {
                    if (destroyed || !term.equals(freeAsked)) return;
                    new Thread(() -> {
                        FreeMusic.Res l = FreeMusic.find(jf, term);
                        ui.post(() -> { if (!destroyed && term.equals(freeAsked)) { free = l; freeTerm = term; freeAsked = null; if (filter == 5 && reshow != null) reshow.run(); } });
                    }, "free").start();
                }, 600);
            }
            return;
        }
        if (free == null) { freeTerm = null; box.addView(freeNote("Das Internet Archive antwortet nicht.")); return; }
        if (free.songs.isEmpty() && free.albums.isEmpty()) { box.addView(freeNote("Nichts Kostenloses gefunden. Bekannte Hits gibt es dort selten, freie K\u00fcnstler und Konzerte schon.")); return; }
        FreeMusic.Show show = (head, rows) -> {
            PhoneSheet s = PhoneSheet.of(a);
            if (head != null) s.top(head);
            for (Overlays.Row r : rows) if (r.header) s.title(r.label); else s.row(-1, r.label, r.small, r.action);
            s.show();
        };
        for (int k = 0; k < 2; k++) {
            List<JSONObject> l = k == 0 ? free.songs : free.albums;
            if (l.isEmpty()) continue;
            heading(k == 0 ? "Lieder" : "Alben und Konzerte", P.S3);
            for (JSONObject h : l) {
                LinearLayout r = FreeMusic.row(a, h, P.T_BODY + 1, P.T_META);
                r.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), Ui.dp(P.S1));
                PhoneNowPlaying.tap(r, () -> FreeMusic.open(a, jf, h, show));
                box.addView(r, new LinearLayout.LayoutParams(-1, -2));
            }
        }
    }

    private TextView freeNote(String s) {
        TextView t = Ui.text(a, s, P.T_BODY, Ui.TEXT2, Ui.REGULAR);
        t.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S3), Ui.dp(P.EDGE), 0);
        return t;
    }

    private void lyricsSection() {
        if (curLyr.isEmpty()) return;
        heading("Songtexte", P.S3);
        AudioPlayer ap = AudioPlayer.get(a, jf);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        for (JSONObject h : curLyr) {
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.dp(P.EDGE), Ui.dp(P.S1), Ui.dp(P.EDGE), Ui.dp(P.S1));
            String who = h.optString("artist");
            r.addView(MusicUi.text(a, h.optString("title") + (who.isEmpty() ? "" : " \u00b7 " + who), P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
            r.addView(MusicUi.text(a, "\u201e" + h.optString("snippet") + "\u201c", P.T_META, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
            PhoneNowPlaying.tap(r, () -> {
                remember();
                try {
                    AudioPlayer.Track t = AudioPlayer.Track.of(new JSONObject(h.optString("_t")));
                    SearchIndex.Net.full(a, jf, t, f -> { List<AudioPlayer.Track> one = new ArrayList<>(); one.add(f); ap.playList(one, 0, false); });
                } catch (Exception ignored) {}
            });
            list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(P.S1);
        box.addView(list, lp);
    }

    /** A song: tap plays it (similar tracks follow), swipe right puts it in the queue, long press opens the track menu. */
    private View songRow(AudioPlayer ap, AudioPlayer.Track t) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(P.EDGE), 0, Ui.dp(P.EDGE), 0);
        RoundImage pic = new RoundImage(a, Ui.dp(P.R_SMALL));
        Img.into(pic, MusicUi.pic(t.it, 88));
        r.addView(pic, new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(MusicUi.text(a, t.title, P.T_BODY + 1, Ui.TEXT, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
        String sub = t.artist.isEmpty() ? t.album : t.album.isEmpty() ? t.artist : t.artist + " · " + t.album;
        tx.addView(MusicUi.text(a, sub, P.T_META, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(0, -2, 1f);
        xl.leftMargin = Ui.dp(P.GAP);
        r.addView(tx, xl);
        r.addView(Ui.text(a, t.runMs > 0 ? AudioLogic.clock(t.runMs) : "", P.T_META, Ui.INK3, Ui.REGULAR), new LinearLayout.LayoutParams(-2, -2));
        PhoneNowPlaying.tap(r, () -> play(ap, t));
        PhoneSwipe.queue(r, () -> SearchIndex.Net.full(a, jf, t, f -> {
            if (ap.hasTrack()) ap.addToQueue(f);
            else { List<AudioPlayer.Track> one = new ArrayList<>(); one.add(f); ap.playList(one, 0, false); }
        }));
        r.setOnLongClickListener(v -> {
            r.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            SearchIndex.Net.full(a, jf, t, f -> PhoneTrackMenu.show(a, f, true, null, null));
            return true;
        });
        return r;
    }

    private static String initials(String name) {
        String[] w = name.trim().split("\\s+");
        String s = w.length == 0 || w[0].isEmpty() ? "" : w[0].substring(0, 1);
        if (w.length > 1) s += w[w.length - 1].substring(0, 1);
        return s.toUpperCase(java.util.Locale.ROOT);
    }

    private final Runnable windowRun = this::runWindow;
    private void runWindow() { Windowing.run(pics, page); }
    private void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

    @Override void trim() { for (RoundImage p : pics) p.release(); }
    @Override void pause() { hideKeyboard(); if (sr != null && listening) sr.cancel(); micState(false); }
    @Override void resume() {
        windowSoon();
        if (!opened) { opened = true; ui.postDelayed(this::showKeyboard, 250); } // opens by itself, once
    }
    @Override void destroy() {
        destroyed = true;
        if (sr != null) { try { sr.destroy(); } catch (Exception ignored) {} sr = null; }
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        hideKeyboard();
        android.view.ViewTreeObserver vto = getViewTreeObserver();
        if (layoutWatch != null && vto.isAlive()) vto.removeOnGlobalLayoutListener(layoutWatch);
        layoutWatch = null;
        Windowing.releaseAll(this);
    }

    @Override boolean handleKey(KeyEvent e) { return false; }
}
