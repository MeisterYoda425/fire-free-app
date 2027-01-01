package de.firefree.player;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reader for the Jellyfin book library: EPUB (WebView, dark), PDF (PdfRenderer) and CBZ (image pages). Phone: touch; TV: D-pad. */
public final class BookReader extends Activity {
    static void open(Context c, String id) { c.startActivity(new Intent(c, BookReader.class).putExtra("id", id)); }

    private static final int PAPER = 0xFF121214, INK = 0xFFF0F0F2, ACCENT = Logo.ORANGE;
    private static final String CSS = "<meta charset=\"utf-8\"><style>html,body{background:#121214!important;color:#E8E8EC!important}"
            + "*{color:inherit!important;background-color:transparent!important}body{line-height:1.6;margin:0;padding:16px 18px 40px;overflow-wrap:anywhere}"
            + "a,a *{color:#8AB4FF!important}img,svg,video{max-width:100%!important;height:auto!important}</style>";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private String id;
    private File book;
    private boolean destroyed, ready;

    private LinearLayout bar, foot;
    private FrameLayout content;
    private TextView title, status, info, tocBtn, fontDown, fontUp;
    private ProgressBar bar0;

    // EPUB
    private Web web;
    private File root;
    private BookLogic.Opf opf;
    private List<String[]> toc = new ArrayList<>(); // {title, spine index}
    private int cur, zoom;
    private float pendingFrac = -1;

    // PDF / CBZ
    private Pages pages;
    private ListView list;
    private PageAdapter adapter;
    private final ExecutorService renderer = Executors.newSingleThreadExecutor();
    private volatile int first, visible = 2;

    private static final class Web extends WebView {
        Web(Context c) { super(c); }
        int range() { return computeVerticalScrollRange(); }
    }

    private interface Pages {
        int count();
        Bitmap render(int i, int w) throws Exception;
        void close();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        id = getIntent().getStringExtra("id");
        if (!DownloadLogic.safeId(id)) { finish(); return; }
        prefs = getSharedPreferences("jf", MODE_PRIVATE);
        zoom = prefs.getInt("book_zoom", 110);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.BAR);
        bar.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        title = Ui.text(this, "Buch", Dim.T_LEAD, Ui.TEXT, Ui.MEDIUM);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        tocBtn = btn("Inhalt", this::showToc);
        fontDown = btn("A−", () -> setZoom(zoom - 10));
        fontUp = btn("A+", () -> setZoom(zoom + 10));
        bar.addView(btn("‹", this::finish));
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        for (View v : new View[] {tocBtn, fontDown, fontUp}) { bar.addView(v); v.setVisibility(View.GONE); }
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        content = new FrameLayout(this);
        content.setFocusable(true); // focus sink: while it has focus the D-pad belongs to the reader, not to the top bar
        status = Ui.text(this, "Lade …", Dim.T_LEAD, Ui.META, Ui.REGULAR);
        Spinner.onLoadingText(status);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Ui.dp(Dim.S3), Ui.dp(Dim.S3), Ui.dp(Dim.S3), Ui.dp(Dim.S3));
        bar0 = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar0.setMax(1000);
        content.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        content.addView(bar0, new FrameLayout.LayoutParams(Ui.dp(240), -2, Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL));
        ((FrameLayout.LayoutParams) bar0.getLayoutParams()).topMargin = Ui.dp(Dim.S4);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        foot = new LinearLayout(this);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setBackgroundColor(Ui.BAR);
        foot.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        info = Ui.text(this, "", Dim.T_CAPTION, Ui.META, Ui.REGULAR);
        info.setGravity(Gravity.CENTER);
        foot.addView(btn("‹ Zurück", () -> step(-1)));
        foot.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        foot.addView(btn("Weiter ›", () -> step(1)));
        foot.setVisibility(View.GONE);
        root.addView(foot, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        String t = BookStore.title(this, id);
        if (!t.isEmpty()) title.setText(t);
        new Thread(this::load, "ff-book").start();
    }

    private TextView btn(String s, Runnable r) {
        TextView t = Ui.text(this, s, Dim.T_LEAD, Ui.TEXT, Ui.MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(Ui.dp(44));
        t.setMinWidth(Ui.dp(44));
        t.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[] {android.R.attr.state_focused}, Ui.box(Ui.CARD, P.R_CARD, Ui.TEXT, Ui.dp(2)));
        d.addState(new int[] {android.R.attr.state_pressed}, Ui.box(Ui.LINE, P.R_CARD, 0, 0));
        d.addState(new int[0], Ui.box(Ui.CARD, P.R_CARD, 0, 0));
        t.setBackground(d);
        t.setFocusable(true);
        t.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = Ui.dp(Dim.S0);
        lp.rightMargin = Ui.dp(Dim.S0);
        t.setLayoutParams(lp);
        return t;
    }

    // ---- loading (background thread)

    private void load() {
        try {
            File f = BookStore.cached(this, id);
            if (f == null) {
                f = BookStore.fetch(new Jf(this), id, (d, total) -> {
                    ui.post(() -> {
                        status.setText("Lade Buch …" + (total > 0 ? " " + (d * 100 / total) + " %" : ""));
                        bar0.setProgress(total > 0 ? (int) (d * 1000 / total) : 0);
                    });
                    return !destroyed;
                });
                if (f == null) return;
            }
            book = f;
            String ext = BookStore.ext(f.getName());
            if (ext.equals("epub")) prepareEpub(f);
            else if (ext.equals("pdf")) pages = pdf(f);
            else pages = cbz(f);
            ui.post(this::show);
        } catch (BookStore.Unsupported e) {
            fail("Format wird nicht unterstützt" + (e.getMessage().isEmpty() ? "" : " (." + e.getMessage() + ")"));
        } catch (Exception e) {
            fail(book == null ? "Buch konnte nicht geladen werden. Verbindung prüfen." : "Buch konnte nicht geöffnet werden.");
        }
    }

    private void fail(String msg) {
        ui.post(() -> { status.setText(msg); bar0.setVisibility(View.GONE); });
    }

    private void prepareEpub(File f) throws Exception {
        root = BookStore.unpack(f, new File(BookStore.dir(this), id));
        String opfPath = BookLogic.opfPath(Jf.read(new File(root, "META-INF/container.xml")));
        opf = BookLogic.parseOpf(Jf.read(new File(root, opfPath)), BookLogic.dirOf(opfPath));
        if (opf.spine.isEmpty()) throw new Exception("empty");
        if (opf.tocHref != null) {
            try { // a broken table of contents must not stop the reading
                for (String[] e : BookLogic.parseToc(Jf.read(new File(root, opf.tocHref)), opf.tocIsNav, BookLogic.dirOf(opf.tocHref))) {
                    int i = opf.spine.indexOf(e[1]);
                    if (i >= 0 && !e[0].isEmpty()) toc.add(new String[] {e[0], String.valueOf(i)});
                }
            } catch (Exception ignored) {}
        }
        if (toc.isEmpty()) for (int i = 0; i < opf.spine.size(); i++) toc.add(new String[] {"Kapitel " + (i + 1), String.valueOf(i)});
    }

    // ---- showing

    private void show() {
        if (destroyed) return;
        String t = BookStore.title(this, id);
        if (t.isEmpty() && opf != null) t = opf.title;
        if (!t.isEmpty()) title.setText(t);
        content.removeAllViews();
        foot.setVisibility(View.VISIBLE);
        float[] p = BookLogic.unpackPos(BookStore.pos(this, id));
        if (opf != null) {
            tocBtn.setVisibility(View.VISIBLE);
            fontDown.setVisibility(View.VISIBLE);
            fontUp.setVisibility(View.VISIBLE);
            showEpub((int) p[0], p[1]);
        } else showList((int) p[0]);
        ready = true;
        content.requestFocus();
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void showEpub(int chapter, float frac) {
        web = new Web(this);
        web.setBackgroundColor(PAPER);
        web.setFocusable(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(false);
        s.setBlockNetworkLoads(true);
        s.setAllowFileAccess(true); // the unpacked book lives in file://; nothing else is loaded
        s.setAllowContentAccess(false);
        s.setTextZoom(zoom);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                Uri u = Uri.parse(url);
                if ("file".equals(u.getScheme()) && u.getPath() != null) {
                    for (int i = 0; i < opf.spine.size(); i++) if (new File(root, opf.spine.get(i)).getPath().equals(u.getPath())) { showChapter(i, 0); break; }
                }
                return true; // web links are not opened
            }
            @Override public void onPageFinished(WebView v, String url) {
                if (pendingFrac < 0) return;
                final float fr = pendingFrac;
                pendingFrac = -1;
                v.postVisualStateCallback(0, new WebView.VisualStateCallback() {
                    @Override public void onComplete(long r) { v.post(() -> v.scrollTo(0, (int) (fr * Math.max(0, web.range() - v.getHeight())))); }
                });
            }
        });
        web.setOnScrollChangeListener((v, x, y, ox, oy) -> updateInfo());
        final GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (a == null || b == null) return false;
                float dx = b.getX() - a.getX(), dy = b.getY() - a.getY();
                if (Math.abs(dx) > Ui.dp(100) && Math.abs(dx) > Math.abs(dy) * 2) step(dx < 0 ? 1 : -1);
                return false;
            }
        });
        web.setOnTouchListener((v, e) -> { gd.onTouchEvent(e); return false; });
        content.addView(web, new FrameLayout.LayoutParams(-1, -1));
        showChapter(chapter, frac);
    }

    private void showChapter(int i, float frac) {
        if (i < 0 || i >= opf.spine.size()) return;
        if (ready) save();
        cur = i;
        pendingFrac = frac;
        try {
            File f = new File(root, opf.spine.get(i));
            web.loadDataWithBaseURL(Uri.fromFile(f.getParentFile()).toString() + "/", CSS + Jf.read(f), "text/html", "UTF-8", null);
        } catch (Exception e) {
            web.loadData("<p>Kapitel konnte nicht gelesen werden.</p>", "text/html", "UTF-8");
        }
        updateInfo();
    }

    private void showList(int page) {
        list = new ListView(this);
        list.setBackgroundColor(PAPER);
        list.setDivider(new ColorDrawable(PAPER));
        list.setDividerHeight(Ui.dp(6));
        list.setFocusable(false);
        adapter = new PageAdapter();
        list.setAdapter(adapter);
        list.setSelection(Math.min(page, pages.count() - 1));
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) {}
            @Override public void onScroll(AbsListView v, int f, int n, int t) { first = f; visible = n; updateInfo(); }
        });
        content.addView(list, new FrameLayout.LayoutParams(-1, -1));
        updateInfo();
    }

    private void updateInfo() {
        if (opf != null && web != null) {
            int n = opf.spine.size(), h = Math.max(1, web.range() - web.getHeight());
            float fr = Math.min(1f, Math.max(0f, web.getScrollY() / (float) h));
            info.setText("Kapitel " + (cur + 1) + " / " + n + " · " + Math.round((cur + fr) * 100f / n) + " %");
        } else if (pages != null && list != null) info.setText("Seite " + (list.getFirstVisiblePosition() + 1) + " / " + pages.count());
    }

    /** Footer buttons and swipes: EPUB = next/previous chapter, PDF/CBZ = next/previous page. */
    private void step(int d) {
        if (!ready) return;
        if (opf != null) showChapter(cur + d, d < 0 ? 1f : 0);
        else list.setSelection(Math.max(0, Math.min(pages.count() - 1, list.getFirstVisiblePosition() + d)));
    }

    private boolean atTop() { return opf != null ? web.getScrollY() <= 0 : list.getFirstVisiblePosition() == 0 && (list.getChildCount() == 0 || list.getChildAt(0).getTop() >= 0); }

    private boolean atBottom() {
        if (opf != null) return web.getScrollY() + web.getHeight() >= web.range() - 4;
        int n = list.getChildCount();
        return n == 0 || (list.getLastVisiblePosition() == pages.count() - 1 && list.getChildAt(n - 1).getBottom() <= list.getHeight());
    }

    private void scroll(float screens) {
        int h = opf != null ? web.getHeight() : list.getHeight();
        if (opf != null) web.scrollBy(0, (int) (h * screens)); else list.smoothScrollBy((int) (h * screens), 150);
    }

    private void pageNext() { if (atBottom()) { if (opf != null) step(1); } else scroll(.9f); }

    private void pagePrev() { if (atTop()) { if (opf != null) step(-1); } else scroll(-.9f); }

    private void setZoom(int z) {
        zoom = Math.max(70, Math.min(220, z));
        prefs.edit().putInt("book_zoom", zoom).apply();
        if (web != null) web.getSettings().setTextZoom(zoom);
    }

    private void showToc() {
        if (opf == null || !ready) return;
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ListView lv = new ListView(this);
        lv.setBackground(Ui.box(Ui.CARD, P.R_PANEL, Ui.LINE, Ui.dp(1)));
        lv.setDividerHeight(0);
        lv.setSelector(Ui.box(0x33FFFFFF, 10, 0, 0));
        int at = 0;
        for (int i = 0; i < toc.size(); i++) if (Integer.parseInt(toc.get(i)[1]) <= cur) at = i;
        final int here = at;
        lv.setAdapter(new ArrayAdapter<String[]>(this, 0, toc) {
            @Override public View getView(int i, View v, ViewGroup p) {
                TextView t = v instanceof TextView ? (TextView) v : Ui.text(getContext(), "", Dim.T_LEAD, INK, Ui.REGULAR);
                t.setText(getItem(i)[0]);
                t.setTextColor(i == here ? ACCENT : INK);
                t.setPadding(Ui.dp(Dim.S2), Ui.dp(Dim.S1H), Ui.dp(Dim.S2), Ui.dp(Dim.S1H));
                return t;
            }
        });
        lv.setSelection(at);
        lv.setOnItemClickListener((p, v, i, l) -> { d.dismiss(); showChapter(Integer.parseInt(toc.get(i)[1]), 0); });
        d.setContentView(lv);
        d.show();
        DisplayMetrics m = getResources().getDisplayMetrics();
        d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        d.getWindow().setLayout(Math.min(Ui.dp(460), m.widthPixels * 9 / 10), m.heightPixels * 8 / 10);
    }

    private void save() {
        if (opf != null && web != null) {
            int h = Math.max(1, web.range() - web.getHeight());
            BookStore.setPos(this, id, BookLogic.packPos(cur, Math.min(1f, Math.max(0f, web.getScrollY() / (float) h))));
        } else if (list != null) BookStore.setPos(this, id, BookLogic.packPos(list.getFirstVisiblePosition(), 0));
    }

    @Override protected void onPause() { if (ready) save(); super.onPause(); }

    @Override protected void onDestroy() {
        destroyed = true;
        renderer.shutdownNow();
        if (pages != null) pages.close();
        if (web != null) { content.removeView(web); web.destroy(); }
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (adapter != null) adapter.reset(); // row heights depend on the width
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean inBar = bar != null && bar.hasFocus(), on = e.getAction() == KeyEvent.ACTION_DOWN;
        if (!ready || (inBar && k != KeyEvent.KEYCODE_DPAD_DOWN)) return super.dispatchKeyEvent(e);
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (on) { if (inBar) content.requestFocus(); else scroll(.3f); }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (on) { if (atTop()) (opf != null ? tocBtn : bar.getChildAt(0)).requestFocus(); else scroll(-.3f); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_PAGE_DOWN: case KeyEvent.KEYCODE_MEDIA_NEXT:
                if (on) pageNext();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_PAGE_UP: case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (on) pagePrev();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (on) showToc();
                return true;
            default: return super.dispatchKeyEvent(e);
        }
    }

    // ---- PDF / CBZ page list

    private final class PageAdapter extends BaseAdapter {
        // Few bitmaps on purpose: a page is ~8 MB. Evicted ones are left to the GC (a recycled bitmap can still sit in a visible row).
        private final LruCache<Integer, Bitmap> cache = new LruCache<>(5);
        private final SparseRatios ratio = new SparseRatios();
        private final Set<Integer> busy = new HashSet<>();

        void reset() { cache.evictAll(); notifyDataSetChanged(); }

        @Override public int getCount() { return pages.count(); }
        @Override public Object getItem(int i) { return null; }
        @Override public long getItemId(int i) { return i; }

        private int width() { return list.getWidth() > 0 ? list.getWidth() : getResources().getDisplayMetrics().widthPixels; }

        @Override public View getView(int pos, View v, ViewGroup parent) {
            ImageView iv = v instanceof ImageView ? (ImageView) v : new ImageView(BookReader.this);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setBackgroundColor(Ui.CARD);
            iv.setLayoutParams(new AbsListView.LayoutParams(-1, (int) (width() * ratio.get(pos))));
            iv.setTag(pos);
            Bitmap b = cache.get(pos);
            iv.setImageBitmap(b);
            if (b == null && busy.add(pos)) request(pos, iv);
            return iv;
        }

        private void request(int pos, ImageView iv) {
            final int w = Math.min(width(), 1400);
            try {
                renderer.execute(() -> {
                    Bitmap b = null;
                    // skip pages the user already scrolled past: no backlog while flicking through a long book
                    if (!destroyed && pos >= first - 2 && pos <= first + visible + 2) {
                        try { b = pages.render(pos, w); } catch (Exception | OutOfMemoryError ignored) {}
                    }
                    final Bitmap r = b;
                    ui.post(() -> {
                        busy.remove(pos);
                        if (destroyed || r == null) return;
                        cache.put(pos, r);
                        float q = r.getHeight() / (float) r.getWidth();
                        if (Math.abs(q - ratio.get(pos)) > .01f) { ratio.put(pos, q); notifyDataSetChanged(); }
                        else if (Integer.valueOf(pos).equals(iv.getTag())) iv.setImageBitmap(r);
                    });
                });
            } catch (RuntimeException closed) { busy.remove(pos); }
        }
    }

    /** Page height/width per page; pages not rendered yet use the first known value (most books have one size). */
    private static final class SparseRatios {
        private final android.util.SparseArray<Float> m = new android.util.SparseArray<>();
        private float dflt = 1.414f;
        float get(int i) { Float f = m.get(i); return f != null ? f : dflt; }
        void put(int i, float f) { m.put(i, f); if (i == 0) dflt = f; }
    }

    private static Pages pdf(File f) throws Exception {
        final ParcelFileDescriptor fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        final PdfRenderer r;
        try { r = new PdfRenderer(fd); } catch (Exception e) { fd.close(); throw e; }
        return new Pages() {
            public int count() { return r.getPageCount(); }
            public synchronized Bitmap render(int i, int w) {
                try (PdfRenderer.Page p = r.openPage(i)) {
                    Bitmap b = Bitmap.createBitmap(w, Math.max(1, Math.round(w * (float) p.getHeight() / p.getWidth())), Bitmap.Config.ARGB_8888);
                    b.eraseColor(Color.WHITE); // the renderer draws on transparent
                    p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return b;
                }
            }
            public synchronized void close() { r.close(); try { fd.close(); } catch (Exception ignored) {} }
        };
    }

    private static Pages cbz(File f) throws Exception {
        final ZipFile z = new ZipFile(f);
        final List<ZipEntry> es = new ArrayList<>();
        for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            String n = e.getName().toLowerCase(Locale.ROOT);
            if (!e.isDirectory() && !n.contains("__macosx") && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif"))) es.add(e);
        }
        if (es.isEmpty()) { z.close(); throw new Exception("empty"); }
        Collections.sort(es, (a, b) -> a.getName().compareToIgnoreCase(b.getName())); // shortcut: plain name order, "page10" sorts before "page2" if unpadded
        return new Pages() {
            public int count() { return es.size(); }
            public Bitmap render(int i, int w) throws Exception {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                try (java.io.InputStream in = z.getInputStream(es.get(i))) { BitmapFactory.decodeStream(in, null, o); }
                int ss = 1;
                while (o.outWidth / (ss * 2) >= w) ss *= 2;
                o = new BitmapFactory.Options();
                o.inSampleSize = ss;
                try (java.io.InputStream in = z.getInputStream(es.get(i))) {
                    Bitmap b = BitmapFactory.decodeStream(in, null, o);
                    if (b == null) throw new Exception("decode");
                    return b;
                }
            }
            public void close() { try { z.close(); } catch (Exception ignored) {} }
        };
    }
}
