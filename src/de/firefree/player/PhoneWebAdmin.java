package de.firefree.player;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The Jellyfin web dashboard (or a plugin's own settings page) inside the app, signed in with the app's token.
 * The web client reads its login from localStorage "jellyfin_credentials": it is written on the Jellyfin origin (a small same-origin
 * page loads first), then the target opens. The token only goes into that script, never into a URL or a log; navigation stays on the
 * Jellyfin origin (everything else opens in the browser); on close the credentials and the web storage are wiped again.
 */
final class PhoneWebAdmin extends Screen {
    private final PhoneActivity a;
    private final Jf jf;
    private final String target;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView wv;
    private final TextView state;
    private final FrameLayout holder;
    private int stage; // 0 = loading the blank origin page, 1 = writing the login, 2 = target shown
    private boolean destroyed;

    private static int d(float v) { return Ui.dp(v); }

    PhoneWebAdmin(PhoneActivity act, String title, String targetUrl) {
        super(act);
        this.a = act;
        this.jf = act.jf;
        this.target = targetUrl;
        setBackgroundColor(Ui.BG);
        int top = P.top + d(P.TOP_GAP + P.CTRL + 8);
        holder = new FrameLayout(act);
        addView(holder, new LayoutParams(-1, -1));
        ((LayoutParams) holder.getLayoutParams()).topMargin = top;
        state = Ui.text(act, "Dashboard wird geladen …", P.T_BODY, Ui.INK3, Ui.REGULAR);
        state.setGravity(Gravity.CENTER);
        addView(state, new LayoutParams(-1, -2, Gravity.CENTER));

        TextView t = Ui.text(act, title, P.T_ROW, Ui.TEXT, Ui.BOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LayoutParams tl = new LayoutParams(-1, d(P.CTRL), Gravity.TOP | Gravity.START);
        tl.leftMargin = d(P.EDGE + P.CTRL + 12);
        tl.rightMargin = d(P.EDGE);
        tl.topMargin = P.top + d(P.TOP_GAP);
        t.setGravity(Gravity.CENTER_VERTICAL);
        addView(t, tl);
        View back = PhoneRows.roundButton(act, IconView.BACK, 0xB31E1E20);
        LayoutParams bl = new LayoutParams(d(P.CTRL), d(P.CTRL), Gravity.TOP | Gravity.START);
        bl.leftMargin = d(P.EDGE);
        bl.topMargin = P.top + d(P.TOP_GAP);
        addView(back, bl);
        PhoneRows.tap(back, () -> {
            if (wv != null && wv.copyBackForwardList().getCurrentIndex() > 1 && wv.canGoBack()) wv.goBack(); else a.back();
        }, null);

        // server id for the credentials record (public endpoint)
        new Thread(() -> {
            String id = "";
            try { id = new JSONObject(jf.http("GET", "/System/Info/Public", null)).optString("Id", ""); } catch (Exception ignored) { /* shown below */ }
            final String sid = id;
            ui.post(() -> { if (!destroyed) start(sid); });
        }, "ff-webadmin").start();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void start(String serverId) {
        final String base = jf.server();
        final String token = jf.prefs.getString("token", null);
        if (serverId.isEmpty() || token == null || !AdminLogic.sameOrigin(base, target)) {
            state.setText("Das Dashboard konnte nicht vorbereitet werden (Server nicht erreichbar).");
            return;
        }
        WebStorage.getInstance().deleteAllData(); // nothing of an earlier session stays
        wv = new WebView(a);
        wv.setBackgroundColor(Ui.BG);
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSaveFormData(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        wv.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (AdminLogic.sameOrigin(base, u)) return false;
                String sch = r.getUrl().getScheme();
                if ("http".equals(sch) || "https".equals(sch)) {
                    try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); } catch (Exception ignored) { /* no browser */ }
                }
                return true;
            }
            @Override public void onPageFinished(WebView v, String url) {
                if (destroyed) return;
                if (stage == 0 && AdminLogic.sameOrigin(base, url)) {
                    stage = 1;
                    try {
                        JSONObject srv = new JSONObject().put("Id", serverId).put("Name", "Jellyfin").put("ManualAddress", base).put("LastConnectionMode", 2)
                                .put("UserId", jf.user()).put("AccessToken", token).put("DateLastAccessed", System.currentTimeMillis());
                        String js = "localStorage.setItem('jellyfin_credentials'," + JSONObject.quote(new JSONObject().put("Servers", new JSONArray().put(srv)).toString()) + ");";
                        v.evaluateJavascript(js, r -> { stage = 2; if (!destroyed) v.loadUrl(target); });
                    } catch (Exception e) { state.setText("Anmeldung im Dashboard fehlgeschlagen."); }
                } else if (stage == 2) state.setVisibility(View.GONE);
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) { state.setVisibility(View.VISIBLE); state.setText("Seite nicht erreichbar."); }
            }
            @Override public void onPageStarted(WebView v, String url, Bitmap f) { }
        });
        holder.addView(wv, new FrameLayout.LayoutParams(-1, -1));
        wv.loadUrl(base.replaceAll("/+$", "") + "/web/manifest.json");
    }

    @Override void destroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        final WebView w = wv;
        wv = null;
        if (w == null) return;
        holder.removeView(w);
        w.evaluateJavascript("localStorage.removeItem('jellyfin_credentials');", r -> {
            WebStorage.getInstance().deleteAllData();
            CookieManager.getInstance().removeAllCookies(null);
            w.destroy();
        });
    }

    @Override void pause() { if (wv != null) wv.onPause(); }
    @Override void resume() { if (wv != null) wv.onResume(); }
    @Override boolean handleKey(KeyEvent e) { return false; }
}
