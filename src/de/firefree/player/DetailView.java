package de.firefree.player;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Title page of a film, a series or an episode (preview frames f-titel-film, f-titel-serie, f-folge): full-screen hero with
 * logo, meta, technical badges, tagline, description and buttons, then (as far as the server has them) bonus material, season
 * choice with episode list, cast, similar titles and information.
 */
final class DetailView extends Screen implements Zoner.Host {
    static final int MARGIN = Dim.EDGE, ANCHOR = 130, HERO_H = Ui.H;

    private final Activity act;
    private final Jf jf;
    private final Nav nav;
    private final String id;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final ExecutorService heroExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "ff-detail");
        t.setDaemon(true);
        return t;
    });
    private final Zoner zoner = new Zoner(this);

    private final Page page;
    private final Header header;
    private final Zoner.Zone headerZone = new Zoner.Zone("header"), heroZone = new Zoner.Zone("hero").first();
    private final List<Zoner.Zone> content = new ArrayList<>(); // zones below the hero, top to bottom
    private final List<RoundImage> pics = new ArrayList<>();
    private boolean destroyed, loaded, navigated, wasResumed;

    // hero
    private final ImageView heroPic, logoView;
    private final LinearLayout htxt;
    private final TextView title, epTitle, meta, tagline, desc;
    private final LinearLayout badges, btns;
    private final View errorText;
    private final TextView retry, btnHint; // retry button of the error state; name of the focused icon button
    private final Zoner.Zone retryZone = new Zoner.Zone("retry");

    private Jf.Item item;
    private JSONObject raw;
    private IconView playIcon, heartIcon, checkIcon;
    private TextView playText;
    private View play, heart, check, dots, restart;
    private Jf.Item nextEp;          // series: the episode the main button plays
    private String trailerId;
    private final List<Jf.Item> seasons = new ArrayList<>();
    private int season;
    private LinearLayout eps, seasonHead;
    private Zoner.Zone seasonZone, epZone;
    private TextView seasonTitle;
    private final List<View> epRows = new ArrayList<>();
    private View savedFocus;
    private View progressRow;       // episode page: resume bar under the buttons
    private TextView facts;         // "Endet um 22:41 · Kritiker 92 % · Regie ..."
    private IconView laterIcon;
    private boolean later;
    private TextView seasonAll;     // "Alle als gesehen markieren" next to the season choice
    private boolean seasonAllPlayed;

    DetailView(Activity a, Jf jf, Nav nav, String id) {
        super(a);
        this.act = a;
        this.jf = jf;
        this.nav = nav;
        this.id = id;
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        page = new Page(a);
        addView(page, new LayoutParams(-1, -1));

        FrameLayout hero = new FrameLayout(a);
        hero.setClipChildren(false);
        page.content.addView(hero, new LinearLayout.LayoutParams(-1, Ui.dp(HERO_H)));
        heroPic = new ImageView(a);
        heroPic.setScaleType(ImageView.ScaleType.FIT_XY);
        hero.addView(heroPic, new LayoutParams(-1, -1));
        trailer = new TrailerBg(a, jf, false, true);
        hero.addView(trailer.box, new LayoutParams(-1, -1));

        htxt = new LinearLayout(a);
        htxt.setOrientation(LinearLayout.VERTICAL);
        htxt.setClipChildren(false);
        htxt.setClipToPadding(false);
        htxt.setVisibility(INVISIBLE);
        LayoutParams tp = new LayoutParams(Ui.dp(Dim.HERO_TEXT_W), -2, Gravity.BOTTOM | Gravity.START);
        tp.leftMargin = Ui.dp(MARGIN);
        tp.bottomMargin = Ui.dp(Dim.U64);
        hero.addView(htxt, tp);

        logoView = new ImageView(a);
        logoView.setScaleType(ImageView.ScaleType.FIT_XY);
        logoView.setVisibility(GONE);
        htxt.addView(logoView, new LinearLayout.LayoutParams(Ui.dp(Dim.U100), Ui.dp(Dim.U84)));
        title = Ui.text(a, "", Dim.T_TITLE, Ui.TEXT, Ui.BOLD);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        htxt.addView(title, new LinearLayout.LayoutParams(-1, -2));
        epTitle = Ui.text(a, "", Dim.T_EPISODE, Ui.TEXT, Ui.BOLD);
        epTitle.setMaxLines(2);
        epTitle.setEllipsize(TextUtils.TruncateAt.END);
        epTitle.setVisibility(GONE);
        LinearLayout.LayoutParams etp = new LinearLayout.LayoutParams(-1, -2);
        etp.topMargin = Ui.dp(Dim.S1);
        htxt.addView(epTitle, etp);
        meta = Ui.text(a, "", Dim.T_META, Ui.META, Ui.REGULAR);
        meta.setSingleLine(true);
        // no ellipsize: it turns the age-rating box (BoxSpan) into "OBJ"
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2);
        mp.topMargin = Ui.dp(Dim.S1);
        meta.setPadding(0, Ui.dp(Dim.RING), 0, Ui.dp(Dim.RING));
        htxt.addView(meta, mp);
        badges = new LinearLayout(a);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bgp = new LinearLayout.LayoutParams(-2, -2);
        bgp.topMargin = Ui.dp(Dim.S1);
        htxt.addView(badges, bgp);
        facts = Ui.text(a, "", Dim.T_CAPTION, Ui.META, Ui.REGULAR);
        facts.setSingleLine(true);
        facts.setEllipsize(TextUtils.TruncateAt.END); // no age box in this line
        facts.setVisibility(GONE);
        LinearLayout.LayoutParams fcp = new LinearLayout.LayoutParams(-1, -2);
        fcp.topMargin = Ui.dp(Dim.S1);
        htxt.addView(facts, fcp);
        tagline = Ui.text(a, "", Dim.T_BODY, Ui.TEXT, Ui.BOLD);
        tagline.setLineSpacing(0, 1.3f);
        tagline.setVisibility(GONE);
        LinearLayout.LayoutParams tgp = new LinearLayout.LayoutParams(-1, -2);
        tgp.topMargin = Ui.dp(Dim.S1H);
        htxt.addView(tagline, tgp);
        desc = Ui.text(a, "", Dim.T_BODY, 0xE6FFFFFF, Ui.REGULAR);
        desc.setMaxLines(3);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-1, -2);
        dp.topMargin = Ui.dp(Dim.S1);
        htxt.addView(desc, dp);
        HeroFit.attach(htxt, logoView, desc, 64);
        btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setClipChildren(false);
        btns.setClipToPadding(false);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = Ui.dp(Dim.S2);
        htxt.addView(btns, bp);
        btnHint = Ui.text(a, "", Dim.T_CAPTION, Ui.META, Ui.MEDIUM);
        btnHint.setMinHeight(Ui.dp(Dim.U20));
        LinearLayout.LayoutParams bhp = new LinearLayout.LayoutParams(-2, -2);
        bhp.topMargin = Ui.dp(Dim.S1);
        htxt.addView(btnHint, bhp);

        errorText = Ui.text(a, "Konnte nicht geladen werden.", Dim.T_BODY, Ui.TEXT2, Ui.REGULAR);
        errorText.setVisibility(GONE);
        LayoutParams ep = new LayoutParams(-2, -2, Gravity.CENTER);
        hero.addView(errorText, ep);
        retry = Ui.text(a, "Erneut versuchen", Dim.T_BODY, Ui.TEXT, Ui.BOLD);
        retry.setGravity(Gravity.CENTER);
        retry.setPadding(Ui.dp(Dim.U28), 0, Ui.dp(Dim.U28), 0);
        retry.setBackground(Glass.pill(Dim.CTA));
        Focus.make(retry, Dim.CTA / 2f);
        Press.click(retry, Focus.SCALE, .94f, () -> { errorText.setVisibility(GONE); retry.setVisibility(GONE); load(); });
        retry.setVisibility(GONE);
        retryZone.v.add(retry);
        LayoutParams rtp = new LayoutParams(-2, Ui.dp(Dim.CTA), Gravity.CENTER);
        rtp.topMargin = Ui.dp(Dim.U84);
        hero.addView(retry, rtp);

        View tail = new View(a);
        page.content.addView(tail, new LinearLayout.LayoutParams(-1, Ui.dp(Dim.U200)));

        header = new Header(a, true, -1, new Header.Cb() {
            @Override public void tab(int i) { nav.goTab(i); }
            @Override public boolean tabFocus(int i) { nav.goTab(i); return true; }
            @Override public void search() { nav.openSearch(); }
            @Override public void avatar() { nav.showOverlay(Overlays.account(act, jf, nav)); }
            @Override public void back() { nav.back(); }
        });
        addView(header, new LayoutParams(-1, Ui.dp(Dim.HEADER), Gravity.TOP));
        header.bind(headerZone.v);

        page.setOnScrollChangeListener((v, x, y, ox, oy) -> { header.setScrollY(y); windowSoon(); });
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> windowSoon());
        load();
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        io.execute(() -> {
            try {
                JSONObject o = new JSONObject(jf.detail(id)).getJSONArray("Items").getJSONObject(0);
                Jf.Item it = Jf.item(o);
                ui.post(() -> built(it, o));
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed) { errorText.setVisibility(VISIBLE); retry.setVisibility(VISIBLE); if (!navigated) retry.requestFocus(); } });
            }
        });
    }

    private void built(Jf.Item it, JSONObject o) {
        if (destroyed) return;
        item = it;
        raw = o;
        loaded = true;
        if (shown) { startTheme(); startTrailer(); }
        boolean series = "Series".equals(it.type), episode = it.isEpisode();

        // hero picture (baked scrim) and logo
        Jf.Pic bg = episode ? Jf.still(it, Math.min(1920, Ui.dp(Ui.W))) : Jf.backdrop(it, Math.min(1920, Ui.dp(Ui.W)));
        Img.get(act, bg.url, src -> {
            if (src == null || destroyed) return;
            heroExec.execute(() -> {
                Bitmap b = null;
                try { b = Img.heroScrim(src, Math.min(1920, Ui.dp(Ui.W)), Ui.dp(HERO_H), false); } catch (Throwable ignored) {}
                final Bitmap fb = b;
                ui.post(() -> { if (!destroyed && fb != null) { heroPic.setImageBitmap(fb); } });
            });
        });
        Jf.Pic lg = Jf.logo(it);
        if (lg != null) Img.get(act, lg.url, b -> { if (b != null && !destroyed) setLogo(b, episode ? 36 : 130); });

        title.setText(episode && it.series != null ? it.series : it.name);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(episode ? Dim.T_ROW : series ? Dim.T_SERIES : Dim.T_TITLE));
        title.setVisibility(lg != null && !episode ? GONE : VISIBLE); // replaced by the logo once it is there
        if (episode) {
            epTitle.setText((it.episode > 0 ? it.episode + ". " : "") + it.name);
            epTitle.setVisibility(VISIBLE);
        }
        meta.setText(metaLine(it, series, episode));
        buildBadges(it, o);
        later = o.optJSONObject("UserData") != null && o.optJSONObject("UserData").optBoolean("Likes");
        buildFacts(it, o);
        if (it.tagline != null && !it.tagline.isEmpty() && !episode) { tagline.setText(it.tagline); tagline.setVisibility(VISIBLE); }
        desc.setText(it.overview == null ? "" : it.overview.replace('\n', ' ').trim());
        if (episode && (it.overview == null || it.overview.isEmpty())) desc.setVisibility(GONE);
        buildButtons(it, series, episode);
        if (episode && it.posTicks > 0 && it.runTicks > 0) addProgress(it);
        htxt.setVisibility(VISIBLE);
        if (!navigated) play.requestFocus();

        if (series) loadSeries(it);
        else if (episode && it.seriesId != null) loadEpisodes(it.seriesId, it.seasonId, it.id);
        if (!episode && !series) buildRest();
        if (episode) loadBonus(); // theme songs of the series
    }

    private void setLogo(Bitmap b, int maxH) {
        if (maxH > 60) HeroFit.setLogo(logoView, desc, b.getWidth(), b.getHeight());
        else {
            float s = Math.min(Ui.dp(Dim.LOGO_W) / (float) b.getWidth(), Ui.dp(maxH) / (float) b.getHeight());
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) logoView.getLayoutParams();
            lp.width = Math.max(1, Math.round(b.getWidth() * s));
            lp.height = Math.max(1, Math.round(b.getHeight() * s));
            logoView.setLayoutParams(lp);
        }
        logoView.setImageBitmap(b);
        logoView.setVisibility(VISIBLE);
        if (!item.isEpisode()) title.setVisibility(GONE);
    }

    private CharSequence metaLine(Jf.Item it, boolean series, boolean episode) {
        List<String> p = new ArrayList<>();
        if (episode) {
            p.add(it.season == 0 ? "Extra" : "Staffel " + it.season);
            String d = germanDate(it.premiere);
            if (d != null) p.add(d);
            long min = it.runTicks / 600_000_000L;
            if (min > 0) p.add(min + " Min.");
            return Ui.joinMeta(p);
        }
        if (series) {
            String end = it.endDate != null && it.endDate.length() >= 4 ? it.endDate.substring(0, 4) : null;
            if (it.year > 0) p.add(end != null && !end.equals(String.valueOf(it.year)) ? it.year + "–" + end : String.valueOf(it.year));
            if (it.childCount > 0) p.add(it.childCount + (it.childCount == 1 ? " Staffel" : " Staffeln"));
            if (it.unplayed > 0) p.add("noch " + it.unplayed + (it.unplayed == 1 ? " Folge" : " Folgen")); // what is left to watch
        } else {
            if (it.year > 0) p.add(String.valueOf(it.year));
            long min = it.runTicks / 600_000_000L;
            if (min > 0) p.add(Ui.duration(min));
        }
        if (it.stars > 0) p.add(Ui.stars(it.stars));
        List<String> g = it.shownGenres();
        p.addAll(g.subList(0, Math.min(2, g.size())));
        return Ui.joinMeta(p);
    }

    private static final String[] MONTHS = {"Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"};

    /** "2009-05-07T00:00:00.0000000Z" -> "7. Mai 2009", or null. */
    static String germanDate(String iso) {
        try {
            if (iso == null || iso.length() < 10) return null;
            int y = Integer.parseInt(iso.substring(0, 4)), m = Integer.parseInt(iso.substring(5, 7)), d = Integer.parseInt(iso.substring(8, 10));
            return d + ". " + MONTHS[m - 1] + " " + y;
        } catch (Exception e) { return null; }
    }

    // ------------------------------------------------------------------ badges from the media streams

    private JSONObject stream(JSONObject o, String type) {
        JSONArray ms = o == null ? null : o.optJSONArray("MediaStreams");
        JSONObject best = null;
        for (int i = 0; ms != null && i < ms.length(); i++) {
            JSONObject s = ms.optJSONObject(i);
            if (s == null || !type.equals(s.optString("Type"))) continue;
            if (best == null || s.optBoolean("IsDefault") && !best.optBoolean("IsDefault")) best = s;
        }
        return best;
    }

    static String codecName(JSONObject a) {
        String c = a.optString("Codec").toLowerCase(Locale.ROOT), prof = a.optString("Profile");
        switch (c) {
            case "ac3": return "Dolby Digital";
            case "eac3": return "Dolby Digital+";
            case "truehd": return "Dolby TrueHD";
            case "dts": return prof.contains("MA") ? "DTS-HD MA" : prof.contains("HRA") ? "DTS-HD HRA" : prof.contains("DTS:X") ? "DTS:X" : "DTS";
            case "aac": return "AAC";
            case "flac": return "FLAC";
            case "opus": return "Opus";
            case "mp3": return "MP3";
            case "vorbis": return "Vorbis";
            default: return c.isEmpty() ? null : c.toUpperCase(Locale.ROOT);
        }
    }

    static String channels(JSONObject a) {
        int n = a.optInt("Channels");
        return n == 1 ? "1.0" : n == 2 ? "2.0" : n == 6 ? "5.1" : n == 8 ? "7.1" : n > 0 ? String.valueOf(n) : null;
    }

    private void buildBadges(Jf.Item it, JSONObject o) {
        badges.removeAllViews();
        List<String> b = new ArrayList<>();
        String fsk = ShowLogic.fsk(it.rating);
        if (fsk != null && !it.isEpisode()) b.add(fsk);
        b.addAll(Badges.of(it, o)); // 4K / HDR10 / Dolby Vision / Dolby Atmos / 5.1 ...
        if (it.isEpisode() && stream(o, "Subtitle") != null) b.add("CC");
        addBadges(b);
    }

    /** One quiet line under the badges: "Endet um 22:41" (films and episodes, now + what is left), critic score, director, studio. */
    private void buildFacts(Jf.Item it, JSONObject o) {
        List<String> p = new ArrayList<>();
        String end = "Series".equals(it.type) ? null : Badges.endsAt(System.currentTimeMillis(), it.runTicks, it.posTicks, java.util.TimeZone.getDefault());
        if (end != null) p.add(end);
        String cr = Badges.critic(o);
        if (cr != null) p.add("Kritiker " + cr);
        JSONArray ps = o.optJSONArray("People");
        for (int i = 0; ps != null && i < ps.length(); i++) {
            JSONObject pp = ps.optJSONObject(i);
            if (pp != null && "Director".equals(pp.optString("Type"))) { p.add("Regie " + pp.optString("Name")); break; }
        }
        JSONArray st = o.optJSONArray("Studios");
        if (st != null && st.length() > 0 && !it.isEpisode()) p.add(st.optJSONObject(0).optString("Name"));
        facts.setText(TextUtils.join(" · ", p));
        facts.setVisibility(p.isEmpty() ? GONE : VISIBLE);
    }

    private void addBadges(List<String> list) {
        badges.removeAllViews();
        for (String s : list) {
            TextView t = Ui.text(act, s, Dim.T_TAG, 0xFFF0F0F2, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S1), 0, Ui.dp(Dim.S1), 0);
            t.setBackground(Ui.box(0, Dim.R_TAG, 0x8CFFFFFF, Math.max(1, Ui.dp(Dim.HAIR))));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U20));
            if (badges.getChildCount() > 0) lp.leftMargin = Ui.dp(Dim.S1);
            badges.addView(t, lp);
        }
        badges.setVisibility(list.isEmpty() ? GONE : VISIBLE);
    }

    // ------------------------------------------------------------------ buttons

    private IconView round(int kind) {
        IconView v = new IconView(act, kind, 18);
        v.setBackground(Glass.circle());
        Focus.make(v, Dim.CTA / 2f);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(Dim.U44), Ui.dp(Dim.U44));
        rp.leftMargin = Ui.dp(Dim.S1H);
        btns.addView(v, rp);
        return v;
    }

    /** Icon-only button: its name shows under the buttons while it has the focus (and is its accessibility label). */
    private void labelOnFocus(View v, String text) {
        v.setContentDescription(text);
        final View.OnFocusChangeListener old = v.getOnFocusChangeListener();
        v.setOnFocusChangeListener((x, f) -> {
            if (old != null) old.onFocusChange(x, f);
            if (f && Focus.kb) btnHint.setText(text); else if (!f && text.contentEquals(btnHint.getText())) btnHint.setText("");
        });
    }

    private void buildButtons(Jf.Item it, boolean series, boolean episode) {
        LinearLayout pl = new LinearLayout(act);
        pl.setOrientation(LinearLayout.HORIZONTAL);
        pl.setGravity(Gravity.CENTER);
        pl.setClipChildren(false);
        pl.setPadding(Ui.dp(Dim.U28), 0, Ui.dp(Dim.U28), 0);
        pl.setBackground(Ui.box(0xFFFFFFFF, Dim.CTA / 2f, 0, 0));
        IconView pi = new IconView(act, IconView.PLAY, 16);
        pi.setColor(0xFF000000);
        pl.addView(pi, new LinearLayout.LayoutParams(Ui.dp(Dim.S2), Ui.dp(Dim.S2)));
        playText = Ui.text(act, series ? "Abspielen" : it.posTicks > 0 ? "Fortsetzen" : "Abspielen", Dim.T_BODY, 0xFF000000, Ui.BOLD);
        LinearLayout.LayoutParams ptp = new LinearLayout.LayoutParams(-2, -2);
        ptp.leftMargin = Ui.dp(Dim.S1);
        pl.addView(playText, ptp);
        play = pl;
        btns.addView(play, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U44)));
        Focus.make(play, Dim.CTA / 2f);
        Press.click(play, Focus.SCALE, .94f, () -> {
            if (series) {
                if (nextEp != null) ThemeMusic.watch(act, nextEp.id, nextEp.posTicks); else { ThemeMusic.stop(); Play.next(act, jf, nav, id); }
            } else ThemeMusic.watch(act, item.id, item.posTicks); // `item` is refreshed on return, `it` would be the old state
        });
        heroZone.v.add(play);
        if (episode) {
            restart = round(IconView.RESET);
            labelOnFocus(restart, "Von vorn");
            Press.click(restart, Focus.SCALE, .94f, () -> ThemeMusic.watch(act, it.id, 0));
            heroZone.v.add(restart);
        }
        heart = round(IconView.HEART);
        heartIcon = (IconView) heart;
        labelOnFocus(heart, "Favorit");
        check = round(IconView.CHECK);
        labelOnFocus(check, "Gesehen");
        checkIcon = (IconView) check;
        paintFlag(heartIcon, it.isFav);
        paintFlag(checkIcon, it.isPlayed);
        Press.click(heart, Focus.SCALE, .94f, () -> flag(true));
        Press.click(check, Focus.SCALE, .94f, () -> flag(false));
        heroZone.v.add(heart);
        heroZone.v.add(check);
        // "Später ansehen": the Jellyfin like flag of the title (of the series on an episode page); plus -> check when set
        final String laterId = Browse.laterId(it);
        laterIcon = round(IconView.PLUS);
        labelOnFocus(laterIcon, "Merken");
        paintLater();
        Press.click(laterIcon, Focus.SCALE, .94f, () -> {
            boolean want = !later;
            io.execute(() -> {
                try { Browse.setLater(jf, laterId, want); ui.post(() -> { if (!destroyed) { later = want; paintLater(); } }); } catch (Exception ignored) { if (!destroyed) toast("Das hat nicht geklappt"); }
            });
        });
        heroZone.v.add(laterIcon);
        if (series) { // a random episode (the player goes on in order from there)
            IconView rnd = round(IconView.SHUFFLE);
            labelOnFocus(rnd, "Zufällige Folge");
            Press.click(rnd, Focus.SCALE, .94f, this::playRandomEpisode);
            heroZone.v.add(rnd);
        }
        if (item != null && !item.isEpisode()) io.execute(() -> {
            try { if (AdminLogic.isAdmin(jf.http("GET", "/Users/Me", null))) ui.post(() -> { if (!destroyed) { admin = true; addDots(); } }); } catch (Exception ignored) {} // offline: no menu entry
        });
    }

    private void paintLater() {
        laterIcon.setKind(later ? IconView.CHECK : IconView.PLUS);
        laterIcon.setBackground(later ? Ui.oval(0xFFFFFFFF, 0, 0) : Glass.circle());
        laterIcon.setColor(later ? 0xFF000000 : 0xFFF0F0F2);
    }

    /** Picks a random regular episode of the series (specials excluded) and plays it. */
    private void playRandomEpisode() { ThemeMusic.stop(); Play.random(act, jf, item.id, () -> destroyed); }

    /** Active state of ♡ / ✓: white disc with a black symbol (the heart solid). */
    private void paintFlag(IconView v, boolean on) {
        v.setBackground(on ? Ui.oval(0xFFFFFFFF, 0, 0) : Glass.circle());
        v.setColor(on ? 0xFF000000 : 0xFFF0F0F2);
        if (v == heartIcon) v.setFilled(on);
    }

    /** Sets favorite (fav = true) or watched through the server, flips the button only after the server said yes. */
    private void flag(boolean fav) {
        boolean want = fav ? !item.isFav : !item.isPlayed;
        if (fav) applyFlag(true, want); else Overlays.all(act, nav, item, want, () -> applyFlag(false, want));
    }

    private void applyFlag(boolean fav, boolean want) {
        io.execute(() -> {
            try {
                if (fav) jf.setFavorite(item.id, want); else jf.setPlayed(item.id, want);
                ui.post(() -> {
                    if (destroyed) return;
                    if (fav) { item.isFav = want; paintFlag(heartIcon, want); } else { item.isPlayed = want; paintFlag(checkIcon, want); if (want) item.posTicks = 0; }
                });
            } catch (Exception e) {
                if (!destroyed) toast("Das hat nicht geklappt"); // the icon keeps showing the real value
            }
        });
    }

    private void addProgress(Jf.Item it) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout bar = new FrameLayout(act);
        bar.setBackground(Ui.box(0x2EFFFFFF, Dim.R_BAR, 0, 0));
        View fill = new View(act);
        fill.setBackground(Ui.box(0xFFFFFFFF, Dim.R_BAR, 0, 0));
        int w = Ui.dp(Dim.U200 + Dim.U30) /* progress bar: 330 - 100 */;
        bar.addView(fill, new FrameLayout.LayoutParams(Math.max(Ui.dp(Dim.U3), Math.round(w * Math.min(1f, it.posTicks / (float) it.runTicks))), -1));
        row.addView(bar, new LinearLayout.LayoutParams(w, Ui.dp(Dim.U3)));
        String rest = Cards.remaining(it);
        TextView t = Ui.text(act, rest == null ? "" : rest, Dim.T_CAPTION, Ui.META, Ui.REGULAR);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = Ui.dp(Dim.S1H);
        row.addView(t, tl);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dp(Dim.S1H);
        htxt.addView(row, lp);
        progressRow = row;
    }

    /** Back from the player: resume position, watched flag and "next episode" may have changed. */
    private void refresh() {
        io.execute(() -> {
            try {
                Jf.Item fresh = Jf.item(new JSONObject(jf.detail(id)).getJSONArray("Items").getJSONObject(0));
                Jf.Item next = null;
                if ("Series".equals(fresh.type)) { List<Jf.Item> n = Jf.parse(jf.nextUp(id)); if (!n.isEmpty()) next = n.get(0); }
                final Jf.Item nx = next;
                ui.post(() -> {
                    if (destroyed || item == null) return;
                    item.posTicks = fresh.posTicks;
                    item.isPlayed = fresh.isPlayed;
                    item.isFav = fresh.isFav;
                    if (raw != null) buildFacts(item, raw);
                    paintFlag(heartIcon, item.isFav);
                    paintFlag(checkIcon, item.isPlayed);
                    if ("Series".equals(item.type)) {
                        if (nx != null) { nextEp = nx; playText.setText(nx.episodeLabel(" ") + (nx.posTicks > 0 ? " fortsetzen" : " abspielen")); }
                        if (season >= 0 && season < seasons.size()) loadEpisodes(item.id, seasons.get(season).id, null); // watched marks and resume bars of the list
                    } else {
                        playText.setText(item.posTicks > 0 ? "Fortsetzen" : "Abspielen");
                        if (item.isEpisode()) {
                            if (progressRow != null) { htxt.removeView(progressRow); progressRow = null; }
                            if (item.posTicks > 0 && item.runTicks > 0) addProgress(item);
                        }
                    }
                });
            } catch (Exception ignored) {}
        });
    }

    // ------------------------------------------------------------------ sections

    /** A titled block below the hero (label 20/800 like the rows); returns the block. */
    private LinearLayout section(String label, int rank) {
        LinearLayout sec = new LinearLayout(act);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setClipChildren(false);
        if (label != null) {
            TextView t = Ui.text(act, label, Dim.T_ROW, Ui.TEXT, Ui.BOLD);
            t.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S1), Ui.dp(MARGIN), 0);
            sec.addView(t, new LinearLayout.LayoutParams(-1, -2));
        }
        sec.setTag(Integer.valueOf(rank)); // blocks arrive in any order from the network: they are put in their fixed order
        int at = 1;
        for (int i = 1; i < page.content.getChildCount() - 1; i++) {
            Object t = page.content.getChildAt(i).getTag();
            if (!(t instanceof Integer) || (Integer) t <= rank) at = i + 1; else break;
        }
        page.content.addView(sec, at, new LinearLayout.LayoutParams(-1, -2));
        return sec;
    }

    private FocusRow row(LinearLayout sec, int top, int bottom) {
        FocusRow r = new FocusRow(act, Ui.dp(MARGIN), Ui.dp(MARGIN));
        r.items.setPadding(Ui.dp(MARGIN), Ui.dp(top), Ui.dp(MARGIN), Ui.dp(bottom));
        r.onMove = this::windowSoon;
        sec.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    /** Zones are kept in page order: `at` = child index of the section in the page content decides where. */
    private Zoner.Zone zone(LinearLayout sec, FocusRow r) {
        Zoner.Zone z = new Zoner.Zone(new Object[] {sec, r});
        int pos = 0;
        for (int i = 0; i < content.size(); i++) {
            View other = (View) ((Object[]) content.get(i).tag)[0];
            if (page.content.indexOfChild(other) < page.content.indexOfChild(sec)) pos = i + 1;
        }
        content.add(pos, z);
        return z;
    }

    private void loadBonus() {
        io.execute(() -> {
            try {
                JSONObject b = new JSONObject(jf.bonus(id));
                JSONArray arr = b.optJSONArray("Items");
                List<Jf.Item> list = Jf.parse(b.toString());
                JSONArray songs = jf.themeSongs(id);
                ui.post(() -> showBonus(list, arr, songs));
            } catch (Exception ignored) {}
        });
    }

    private static String extraLabel(String extra) {
        if (extra == null) return "Bonus";
        switch (extra) {
            case "Trailer": return "Trailer";
            case "BehindTheScenes": return "Hinter den Kulissen";
            case "DeletedScene": return "Entfallene Szene";
            case "Featurette": return "Featurette";
            case "Interview": return "Interview";
            case "Clip": return "Clip";
            case "Scene": return "Szene";
            case "Sample": return "Ausschnitt";
            default: return "Bonus";
        }
    }

    private static JSONObject bonusObj(JSONArray arr, String id) {
        for (int i = 0; arr != null && i < arr.length(); i++) { JSONObject o = arr.optJSONObject(i); if (o != null && id.equals(o.optString("Id"))) return o; }
        return null;
    }

    private boolean admin;

    /** "···" beside the round buttons: the trailer, and for administrators the collections. */
    private void addDots() {
        if (dots != null) return;
        dots = round(IconView.DOTS);
        labelOnFocus(dots, "Mehr");
        Press.click(dots, Focus.SCALE, .94f, () -> {
            List<Overlays.Row> rows = new ArrayList<>();
            if (trailerId != null) rows.add(new Overlays.Row("Trailer", null, () -> ThemeMusic.watch(act, trailerId, 0)));
            if (admin) rows.add(new Overlays.Row("Zur Sammlung hinzufügen", null, this::pickCollection));
            nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, 190 + MARGIN, 0, 300, 160));
        });
        heroZone.v.add(dots);
    }

    private void pickCollection() {
        io.execute(() -> {
            try {
                JSONArray l = new JSONObject(jf.http("GET", PhoneTrackMenu.collections(jf), null)).optJSONArray("Items");
                ui.post(() -> {
                    if (destroyed) return;
                    List<Overlays.Row> rows = new ArrayList<>();
                    rows.add(new Overlays.Row("Neue Sammlung", "+", () -> TvKeyboard.ask(act, "Name der Sammlung", "", n -> { if (!n.trim().isEmpty()) PhoneTrackMenu.collect(jf, PhoneTrackMenu.newCollection(n.trim(), item.id), n.trim(), this::toast); })));
                    for (int i = 0; l != null && i < l.length(); i++) {
                        JSONObject o = l.optJSONObject(i);
                        rows.add(new Overlays.Row(o.optString("Name"), null, () -> PhoneTrackMenu.collect(jf, "/Collections/" + o.optString("Id") + "/Items?ids=" + item.id, o.optString("Name"), this::toast)));
                    }
                    nav.showOverlay(Overlays.menu(act, nav, rows, Dim.PANEL_W, 190 + MARGIN, 0, Dim.U88, Dim.MENU_MAX_H));
                });
            } catch (Exception e) { toast("Keine Verbindung zum Server."); }
        });
    }

    private void toast(String m) { ui.post(() -> android.widget.Toast.makeText(act, m, android.widget.Toast.LENGTH_SHORT).show()); }

    private void showBonus(List<Jf.Item> list, JSONArray arr, JSONArray songs) {
        if (destroyed || list.isEmpty() && songs.length() == 0) return;
        // the first local trailer is also what "···" plays
        for (int i = 0; i < list.size() && trailerId == null; i++) { JSONObject bo = bonusObj(arr, list.get(i).id); if (bo != null && ("Trailer".equals(bo.optString("Type")) || "Trailer".equals(bo.optString("ExtraType")))) trailerId = list.get(i).id; } // by id: the rating filter can shorten `list` (TV-31)
        if (trailerId != null) addDots();
        LinearLayout sec = section("Bonusmaterial", 0);
        FocusRow r = row(sec, 12, 28);
        Zoner.Zone z = zone(sec, r);
        for (int i = 0; i < list.size(); i++) {
            Jf.Item it = list.get(i);
            JSONObject o = bonusObj(arr, it.id);
            long min = Math.max(1, it.runTicks / 600_000_000L);
            String label = extraLabel(o == null ? null : o.optString("ExtraType", "Trailer".equals(o.optString("Type")) ? "Trailer" : null));
            Cards.C c = Cards.landscape(act, it, Jf.still(it, Dim.WIDE_W * 2), Dim.WIDE_W, Dim.WIDE_H, it.name, label + " · " + min + " Min.", Ui.dp(Dim.GAP));
            Press.click(c.focus, Focus.SCALE, .94f, () -> ThemeMusic.watch(act, it.id, 0));
            r.items.addView(c.wrap);
            z.v.add(c.focus);
            pics.add(c.pic);
        }
        List<JSONObject> sl = new ArrayList<>();
        for (int i = 0; i < songs.length(); i++) sl.add(songs.optJSONObject(i));
        for (int i = 0; i < sl.size(); i++) {
            final int at = i;
            Cards.C c = Cards.song(act, sl.get(i), Dim.WIDE_W, Dim.WIDE_H, Dim.WIDE_W * 2, Ui.dp(Dim.GAP));
            Press.click(c.focus, Focus.SCALE, .94f, () -> ThemeMusic.listen(act, jf, sl, at));
            r.items.addView(c.wrap);
            z.v.add(c.focus);
            pics.add(c.pic);
        }
        z.tag = new Object[] {sec, r};
        windowSoon();
    }

    private static final String[] ROLE_DE = {"Director", "Regie", "Writer", "Drehbuch", "Producer", "Produzent", "Composer", "Musik", "Creator", "Idee"};

    private void buildCast(JSONObject o) {
        JSONArray ps = o.optJSONArray("People");
        if (ps == null || ps.length() == 0) return;
        List<JSONObject> list = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++)
            for (int i = 0; i < ps.length() && list.size() < 24; i++) {
                JSONObject p = ps.optJSONObject(i);
                boolean actor = p != null && "Actor".equals(p.optString("Type"));
                if (p != null && (pass == 0) == actor && (pass == 0 || "Director".equals(p.optString("Type")) || "Writer".equals(p.optString("Type")))) list.add(p);
            }
        if (list.isEmpty()) return;
        LinearLayout sec = section("Besetzung und Team", 1);
        FocusRow r = row(sec, 18, 40);
        Zoner.Zone z = zone(sec, r);
        for (JSONObject p : list) {
            LinearLayout cm = new LinearLayout(act);
            cm.setOrientation(LinearLayout.VERTICAL);
            cm.setGravity(Gravity.CENTER_HORIZONTAL);
            cm.setClipChildren(false);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(Dim.PERSON), -2);
            cl.rightMargin = Ui.dp(Dim.S3);
            cm.setLayoutParams(cl);
            String name = p.optString("Name"), tag = p.optString("PrimaryImageTag", null);
            View photo;
            FrameLayout pf = new FrameLayout(act);
            pf.setClipChildren(false);
            if (tag != null && !tag.isEmpty()) {
                RoundImage img = new RoundImage(act, Ui.dp(Dim.PERSON / 2));
                Img.later(img, new Jf.Pic(Jf.person(p.optString("Id"), tag), null));
                pf.addView(img, new FrameLayout.LayoutParams(-1, -1));
                pics.add(img);
            } else {
                TextView in = Ui.text(act, initials(name), Dim.T_LEAD, 0xFFD0D0D6, Ui.BOLD);
                in.setGravity(Gravity.CENTER);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
                g.setDither(true);
                g.setGradientCenter(.35f, .30f);
                g.setGradientRadius(Ui.dp(Dim.S4));
                g.setColors(new int[] {0xFF6C6F7A, 0xFF34363E, 0xFF24262C});
                in.setBackground(g);
                pf.addView(in, new FrameLayout.LayoutParams(-1, -1));
            }
            photo = pf;
            Focus.make(pf, Dim.PERSON / 2f);
            final String pid = p.optString("Id");
            Press.click(pf, Focus.SCALE, .94f, () -> {
                Grid g = new Grid();
                g.title = name; g.types = "Movie,Series"; g.personId = pid; g.sortBy = "SortName"; g.ascending = true;
                nav.openGrid(g);
            });
            cm.addView(photo, new LinearLayout.LayoutParams(Ui.dp(Dim.PERSON), Ui.dp(Dim.PERSON)));
            TextView n = Ui.text(act, name, Dim.T_CAPTION, Ui.TEXT, Ui.BOLD);
            n.setSingleLine(true);
            n.setEllipsize(TextUtils.TruncateAt.END);
            n.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
            nl.topMargin = Ui.dp(Dim.S1);
            cm.addView(n, nl);
            TextView rl = Ui.text(act, role(p), Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
            rl.setSingleLine(true);
            rl.setEllipsize(TextUtils.TruncateAt.END);
            rl.setGravity(Gravity.CENTER_HORIZONTAL);
            cm.addView(rl, new LinearLayout.LayoutParams(-1, -2));
            r.items.addView(cm);
            z.v.add(pf);
        }
        // the wrap of a cast member is the LinearLayout; scrolling uses it through its photo's parent
        windowSoon();
    }

    private static String role(JSONObject p) {
        String t = p.optString("Type");
        if ("Actor".equals(t)) { String r = p.optString("Role"); return r.isEmpty() ? "Darsteller" : r; }
        for (int i = 0; i < ROLE_DE.length; i += 2) if (ROLE_DE[i].equals(t)) return ROLE_DE[i + 1];
        return t;
    }

    private static String initials(String name) {
        String[] w = name.trim().split("\\s+");
        String s = w.length == 0 || w[0].isEmpty() ? "" : w[0].substring(0, 1);
        if (w.length > 1) s += w[w.length - 1].substring(0, 1);
        return s.toUpperCase(Locale.ROOT);
    }

    private void loadSimilar() {
        io.execute(() -> {
            try {
                String json = jf.similar(id);
                List<Jf.Item> list = Jf.parse(json);
                ui.post(() -> showSimilar(list));
            } catch (Exception ignored) {}
        });
    }

    private void showSimilar(List<Jf.Item> list) {
        if (destroyed || list.isEmpty()) return;
        LinearLayout sec = section("Ähnliche Titel", 2);
        FocusRow r = row(sec, 12, 28);
        Zoner.Zone z = zone(sec, r);
        for (Jf.Item it : list) {
            Cards.C c = Cards.poster(act, it, Dim.POSTER_W, Dim.POSTER_H, 1, false, Ui.dp(Dim.GAP));
            Press.click(c.focus, Focus.SCALE, .94f, () -> nav.openDetail(it.id));
            r.items.addView(c.wrap);
            z.v.add(c.focus);
            pics.add(c.pic);
        }
        windowSoon();
    }

    // ------------------------------------------------------------------ information (three columns + keywords)

    private static String join(List<String> l) { return TextUtils.join(", ", l); }

    private static String langName(String code) {
        if (code == null || code.isEmpty() || code.matches("(?i)und|zxx|mis|mul")) return null; // codes for "unknown", "none", "other", "several"
        String c = code.toLowerCase(Locale.ROOT);
        switch (c) { case "ger": c = "deu"; break; case "fre": c = "fra"; break; case "dut": c = "nld"; break; case "chi": c = "zho"; break; case "cze": c = "ces"; break; case "gre": c = "ell"; break; case "rum": c = "ron"; break; default: }
        String n = new Locale(c).getDisplayLanguage(Locale.GERMAN);
        return n == null || n.isEmpty() || n.equalsIgnoreCase(c) ? code.toUpperCase(Locale.ROOT) : n;
    }

    private void buildInfo(Jf.Item it, JSONObject o) {
        List<String[]> c1 = new ArrayList<>(), c2 = new ArrayList<>(), c3 = new ArrayList<>();
        if (!it.genres.isEmpty()) c1.add(new String[] {"Genres", join(it.shownGenres())});
        String d = germanDate(it.premiere);
        if (d != null) c1.add(new String[] {"Veröffentlicht", d});
        long min = it.runTicks / 600_000_000L;
        if (min > 0 && !"Series".equals(it.type)) c1.add(new String[] {"Laufzeit", Ui.duration(min)});
        List<String> dir = new ArrayList<>(), wr = new ArrayList<>(), pr = new ArrayList<>();
        JSONArray ps = o.optJSONArray("People");
        for (int i = 0; ps != null && i < ps.length(); i++) {
            JSONObject p = ps.optJSONObject(i);
            if (p == null) continue;
            String t = p.optString("Type"), n = p.optString("Name");
            if (t.equals("Director") && dir.size() < 3) dir.add(n);
            else if (t.equals("Writer") && wr.size() < 3) wr.add(n);
            else if ((t.equals("Producer") || t.equals("Composer")) && pr.size() < 3) pr.add(n);
        }
        if (!dir.isEmpty()) c2.add(new String[] {"Regie", join(dir)});
        if (!pr.isEmpty()) c2.add(new String[] {"Mitgestaltet von", join(pr)});
        if (!wr.isEmpty()) c2.add(new String[] {"Drehbuch", join(wr)});
        List<String> au = new ArrayList<>(), su = new ArrayList<>();
        JSONArray ms = o.optJSONArray("MediaStreams");
        for (int i = 0; ms != null && i < ms.length(); i++) {
            JSONObject s = ms.optJSONObject(i);
            if (s == null) continue;
            String lang = langName(s.optString("Language", null));
            if ("Audio".equals(s.optString("Type"))) {
                String cn = codecName(s), ch = channels(s);
                String t = (lang == null ? "Audio" : lang) + (cn == null ? "" : " (" + cn + (ch == null ? "" : " " + ch) + ")");
                if (!au.contains(t) && au.size() < 4) au.add(t);
            } else if ("Subtitle".equals(s.optString("Type")) && lang != null && !su.contains(lang) && su.size() < 6) su.add(lang);
        }
        if (!au.isEmpty()) c3.add(new String[] {"Audio", join(au)});
        if (!su.isEmpty()) c3.add(new String[] {"Untertitel", join(su)});
        String fsk = ShowLogic.fsk(it.rating);
        if (fsk != null) c3.add(new String[] {"Altersfreigabe", fsk});
        JSONArray st = o.optJSONArray("Studios");
        List<String> studios = new ArrayList<>();
        for (int i = 0; st != null && i < st.length() && i < 3; i++) { JSONObject so = st.optJSONObject(i); if (so != null) studios.add(so.optString("Name")); }
        if (!studios.isEmpty()) c3.add(new String[] {"Studio", join(studios)});
        if (c1.isEmpty() && c2.isEmpty() && c3.isEmpty()) return;

        LinearLayout sec = section("Informationen", 3);
        LinearLayout grid = new LinearLayout(act);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        grid.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S2), Ui.dp(MARGIN), Ui.dp(Dim.S3));
        for (List<String[]> col : java.util.Arrays.asList(c1, c2, c3)) {
            LinearLayout cv = new LinearLayout(act);
            cv.setOrientation(LinearLayout.VERTICAL);
            boolean first = true;
            for (String[] kv : col) {
                TextView k = Ui.text(act, kv[0], Dim.T_CAPTION, Dim.INK3, Ui.MEDIUM);
                LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-1, -2);
                kl.topMargin = Ui.dp(first ? 0 : 12);
                cv.addView(k, kl);
                TextView v = Ui.text(act, kv[1], Dim.T_CAPTION, 0xFFF0F0F2, Ui.REGULAR);
                v.setLineSpacing(0, 1.3f);
                LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, -2);
                vl.topMargin = Ui.dp(Dim.RING);
                cv.addView(v, vl);
                first = false;
            }
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
            cl.rightMargin = Ui.dp(Dim.U20);
            grid.addView(cv, cl);
        }
        sec.addView(grid, new LinearLayout.LayoutParams(-1, -2));

        // keywords: each opens the library filtered by that tag; the last zone of the page (scrolls Informationen into view)
        JSONArray tg = o.optJSONArray("Tags");
        FocusRow r = row(sec, 10, 24);
        Zoner.Zone z = zone(sec, r);
        // genres first: each opens that genre as a grid (films or series, like this title)
        final List<String> genres = it.shownGenres();
        for (int i = 0; i < genres.size() && i < 4; i++) {
            final String genre = genres.get(i);
            TextView chip = Ui.text(act, genre, Dim.T_CAPTION, 0xFFFFFFFF, Ui.BOLD);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            chip.setBackground(Ui.box(0xFF2A2A2C, Dim.CTRL / 2f, 0, 0));
            Focus.make(chip, Dim.CTRL / 2f);
            Press.click(chip, Focus.SCALE, .94f, () -> {
                Grid g = new Grid();
                g.title = genre; g.types = "Series".equals(it.type) ? "Series" : "Movie"; g.genre = genre; g.sortBy = "SortName"; g.ascending = true;
                nav.openGrid(g);
            });
            LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U26));
            gl.rightMargin = Ui.dp(Dim.S1);
            r.items.addView(chip, gl);
            z.v.add(chip);
        }
        for (int i = 0; tg != null && i < tg.length() && i < 14; i++) {
            final String tag = tg.optString(i);
            TextView chip = Ui.text(act, tag, Dim.T_CAPTION, 0xFFF0F0F2, Ui.MEDIUM);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            chip.setBackground(Ui.box(0xFF1C1C1E, Dim.CTRL / 2f, 0xFF2A2A2C, Math.max(1, Ui.dp(Dim.HAIR))));
            Focus.make(chip, Dim.CTRL / 2f);
            Press.click(chip, Focus.SCALE, .94f, () -> {
                Grid g = new Grid();
                g.title = tag; g.types = "Movie,Series"; g.tag = tag; g.sortBy = "SortName"; g.ascending = true;
                nav.openGrid(g);
            });
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.U26));
            cl.rightMargin = Ui.dp(Dim.S1);
            r.items.addView(chip, cl);
            z.v.add(chip);
        }
        if (z.v.isEmpty()) { // nothing to pick: the block itself takes the focus so the page can scroll to it
            sec.removeView(r);
            content.remove(z);
            grid.setFocusable(true);
            z = zone(sec, null);
            z.v.add(grid);
            z.tag = new Object[] {sec, null};
        }
        windowSoon();
    }

    // ------------------------------------------------------------------ series: seasons and episodes

    private void loadSeries(Jf.Item it) { loadSeries(it, true); }

    private void loadSeries(Jf.Item it, boolean again) {
        io.execute(() -> {
            try {
                java.util.concurrent.Future<List<Jf.Item>> up = Jf.beside(() -> Jf.parse(jf.nextUp(it.id))); // seasons and next episode at the same time
                List<Jf.Item> ss = Jf.seasonList(jf.seasons(it.id));
                Jf.Item next = null;
                try { List<Jf.Item> n = up.get(); if (!n.isEmpty()) next = n.get(0); } catch (java.util.concurrent.ExecutionException ignored) {}
                final Jf.Item nx = next;
                ui.post(() -> {
                    if (destroyed) return;
                    seasons.clear();
                    seasons.addAll(ss);
                    it.childCount = 0;
                    for (Jf.Item s : ss) if (s.episode > 0) it.childCount++; // without extras and empty seasons
                    if ("Series".equals(it.type)) meta.setText(metaLine(it, true, false));
                    nextEp = nx;
                    if (nx != null) {
                        playText.setText(nx.episodeLabel(" ") + (nx.posTicks > 0 ? " fortsetzen" : " abspielen"));
                    }
                    int pick = 0;
                    for (int i = 0; i < seasons.size(); i++) {
                        if (nx != null && seasons.get(i).id.equals(nx.seasonId)) { pick = i; break; }
                        if (seasons.get(pick).episode == 0 && seasons.get(i).episode > 0) pick = i;
                    }
                    buildSeasonHeader();
                    if (!seasons.isEmpty()) showSeason(pick);
                    buildRest();
                });
            } catch (Exception e) { // a short network gap must not leave a series without episodes
                if (again) ui.postDelayed(() -> { if (!destroyed) loadSeries(it, false); }, 1500); else ui.post(this::buildRest);
            }
        });
    }

    /** Bonus material, cast, similar titles and information (below the episodes on a series page). */
    private void buildRest() {
        if (destroyed) return;
        loadBonus();
        buildCast(raw);
        loadSimilar();
        buildInfo(item, raw);
    }

    private void buildSeasonHeader() {
        seasonHead = new LinearLayout(act);
        seasonHead.setOrientation(LinearLayout.HORIZONTAL);
        seasonHead.setGravity(Gravity.CENTER_VERTICAL);
        seasonHead.setClipChildren(false);
        seasonHead.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S2), Ui.dp(MARGIN), 0);
        seasonTitle = Ui.text(act, "Staffel", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
        seasonHead.addView(seasonTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout sn = new LinearLayout(act);
        sn.setOrientation(LinearLayout.HORIZONTAL);
        sn.setClipChildren(false);
        sn.setPadding(Ui.dp(Dim.U3), Ui.dp(Dim.U3), Ui.dp(Dim.U3), Ui.dp(Dim.U3));
        sn.setBackground(Ui.box(Ui.BAR, Dim.CTRL / 2f, Ui.BAR_LINE, Math.max(1, Ui.dp(Dim.HAIR))));
        seasonZone = new Zoner.Zone(new Object[] {seasonHead, null});
        for (int i = 0; i < seasons.size(); i++) {
            final int idx = i;
            Jf.Item s = seasons.get(i);
            TextView t = Ui.text(act, s.episode == 0 ? "Extras" : String.valueOf(s.episode), Dim.T_CAPTION, 0xBFFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnFocusChangeListener((v, f) -> { float sc = f && Focus.kb ? Focus.SCALE : 1f; v.animate().scaleX(sc).scaleY(sc).setDuration(Focus.MS).start(); paintSeasons(); });
            Press.click(t, Focus.SCALE, .94f, () -> showSeason(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.S3));
            if (i > 0) lp.leftMargin = Ui.dp(Dim.S0);
            sn.addView(t, lp);
            seasonZone.v.add(t);
        }
        seasonHead.addView(sn, new LinearLayout.LayoutParams(-2, -2));
        // whole season watched / not watched: last stop of the season row
        seasonAll = Ui.text(act, "Alle als gesehen markieren", Dim.T_CAPTION, 0xBFFFFFFF, Ui.BOLD);
        seasonAll.setGravity(Gravity.CENTER);
        seasonAll.setPadding(Ui.dp(Dim.S1H), 0, Ui.dp(Dim.S1H), 0);
        seasonAll.setBackground(Ui.box(Ui.BAR, Dim.CTRL / 2f, Ui.BAR_LINE, Math.max(1, Ui.dp(Dim.HAIR))));
        seasonAll.setFocusable(true);
        seasonAll.setClickable(true);
        seasonAll.setOnFocusChangeListener((v, f) -> { float sc = f && Focus.kb ? Focus.SCALE : 1f; v.animate().scaleX(sc).scaleY(sc).setDuration(Focus.MS).start(); paintSeasons(); });
        Press.click(seasonAll, Focus.SCALE, .94f, () -> {
            if (seasons.isEmpty()) return;
            final boolean want = !seasonAllPlayed;
            final String sid = seasons.get(season).id;
            Overlays.confirm(act, nav, "Alle Folgen dieser Staffel ändern?", want ? "Alle als gesehen markieren" : "Alle als ungesehen markieren", () -> io.execute(() -> {
                try { Browse.setSeasonPlayed(jf, sid, want); ui.post(() -> { if (!destroyed) { loadEpisodes(item.id, sid, null); refresh(); } }); } catch (Exception ignored) { if (!destroyed) toast("Das hat nicht geklappt"); }
            }));
        });
        LinearLayout.LayoutParams sap = new LinearLayout.LayoutParams(-2, Ui.dp(Dim.S3 + Dim.U6));
        sap.leftMargin = Ui.dp(Dim.S1);
        seasonHead.addView(seasonAll, sap);
        seasonZone.v.add(seasonAll);
        page.content.addView(seasonHead, 1, new LinearLayout.LayoutParams(-1, -2));
        eps = new LinearLayout(act);
        eps.setOrientation(LinearLayout.VERTICAL);
        eps.setClipChildren(false);
        eps.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S1H), Ui.dp(MARGIN), Ui.dp(Dim.U40));
        page.content.addView(eps, 2, new LinearLayout.LayoutParams(-1, -2));
        epZone = new Zoner.Zone(new Object[] {eps, null}).cols(1);
        content.add(0, seasonZone);
        content.add(1, epZone);
        paintSeasons();
    }

    private void paintSeasons() {
        for (int i = 0; i < seasonZone.v.size(); i++) {
            TextView t = (TextView) seasonZone.v.get(i);
            if (t == seasonAll) { t.setTextColor(t.isFocused() && Focus.kb ? 0xFFFFFFFF : 0xBFFFFFFF); continue; }
            boolean on = i == season, f = t.isFocused() && Focus.kb;
            t.setBackground(on ? Ui.box(0xFFFFFFFF, Dim.R_CARD, 0, 0) : f ? Ui.box(0x38FFFFFF, Dim.R_CARD, 0, 0) : null);
            t.setTextColor(on ? 0xFF000000 : f ? 0xFFFFFFFF : 0xBFFFFFFF);
        }
    }

    private void showSeason(int i) {
        season = i;
        Jf.Item s = seasons.get(i);
        seasonTitle.setText(s.episode == 0 ? "Extras" : "Staffel " + s.episode);
        paintSeasons();
        loadEpisodes(item.id, s.id, null);
    }

    private String epSeason; // season of the drawn list
    private int epShown; // counts the drawn episode lists: late missing episodes only go into the one they belong to

    /** Pale line for an episode the server knows but has no file for: not focusable, nothing plays. */
    private View missingRow(Jf.Item m) {
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        row.setAlpha(.45f);
        View box = new View(act);
        box.setBackground(Ui.box(0, Dim.S1, 0x66FFFFFF, Math.max(1, Ui.dp(Dim.HAIR))));
        row.addView(box, new LinearLayout.LayoutParams(Ui.dp(Dim.WIDE_W / 2), Ui.dp(Dim.U40)));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Ui.dp(Dim.S1H);
        row.addView(Ui.text(act, "Folge " + m.episode + " fehlt", Dim.T_BODY, Ui.TEXT, Ui.REGULAR), tl);
        return row;
    }

    /** Episode list of a season; `exceptId` = the episode page's own episode (not listed). */
    private void loadEpisodes(String seriesId, String seasonId, String exceptId) {
        final int want = season;
        io.execute(() -> {
            try {
                List<Jf.Item> list = Jf.parse(jf.episodes(seriesId, seasonId));
                final int[] n = {-1};
                ui.post(() -> { if (!destroyed && want == season) { showEpisodes(list, exceptId); epSeason = seasonId; n[0] = ++epShown; } });
                List<Jf.Item> gone;
                try { gone = jf.missingEpisodes(seriesId, seasonId, list); } catch (Exception e) { return; } // only an extra
                if (!gone.isEmpty()) ui.post(() -> {
                    if (destroyed || n[0] != epShown || eps == null) return;
                    for (int i = 0; i < gone.size(); i++) {
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                        lp.topMargin = Ui.dp(Dim.S1);
                        eps.addView(missingRow(gone.get(i)), Math.min(eps.getChildCount(), Jf.missingAt(list, exceptId, gone.get(i)) + i), lp);
                    }
                    windowSoon();
                });
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed && want == season && eps != null && !seasonId.equals(epSeason)) failEpisodes(seriesId, seasonId, exceptId); });
            }
        });
    }

    /** The list did not come: never leave the rows of another season under this heading. */
    private void failEpisodes(String seriesId, String seasonId, String exceptId) {
        boolean had = epRows.contains(act.getCurrentFocus());
        epShown++;
        epSeason = null;
        if (seasonAll != null) seasonAllPlayed = false;
        epZone.v.removeAll(epRows);
        for (View v : epRows) pics.remove(v.getTag());
        epRows.clear();
        eps.removeAllViews();
        TextView t = Ui.text(act, "Konnte nicht geladen werden. Erneut versuchen", Dim.T_BODY, Ui.TEXT, Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(Dim.U28), 0, Ui.dp(Dim.U28), 0);
        t.setBackground(Glass.pill(Dim.CTA));
        Focus.make(t, Dim.CTA / 2f);
        Press.click(t, Focus.SCALE, .94f, () -> loadEpisodes(seriesId, seasonId, exceptId));
        eps.addView(t, new LinearLayout.LayoutParams(-2, Ui.dp(Dim.CTA)));
        epZone.v.add(t);
        epRows.add(t);
        if (had) t.requestFocus();
        windowSoon();
    }

    private void showEpisodes(List<Jf.Item> list, String exceptId) {
        if (eps == null) { // episode page: list is "Weitere Folgen"
            TextView h = Ui.text(act, "Weitere Folgen", Dim.T_ROW, Ui.TEXT, Ui.BOLD);
            seasonHead = new LinearLayout(act);
            seasonHead.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S2), Ui.dp(MARGIN), 0);
            seasonHead.addView(h);
            page.content.addView(seasonHead, 1, new LinearLayout.LayoutParams(-1, -2));
            eps = new LinearLayout(act);
            eps.setOrientation(LinearLayout.VERTICAL);
            eps.setClipChildren(false);
            eps.setPadding(Ui.dp(MARGIN), Ui.dp(Dim.S1H), Ui.dp(MARGIN), Ui.dp(Dim.U40));
            page.content.addView(eps, 2, new LinearLayout.LayoutParams(-1, -2));
            epZone = new Zoner.Zone(new Object[] {eps, null}).cols(1);
            content.add(0, epZone);
        }
        if (seasonAll != null) {
            boolean all = !list.isEmpty();
            for (Jf.Item e : list) all &= e.isPlayed;
            seasonAllPlayed = all;
            seasonAll.setText(all ? "Alle als ungesehen markieren" : "Alle als gesehen markieren");
        }
        View cf = act.getCurrentFocus();
        final int fi = epRows.indexOf(cf); // focused episode row: refocus the same index after the rebuild (TV-30)
        for (View v : epRows) { epZone.v.remove(v); }
        for (View v : epRows) pics.remove(v.getTag());
        epRows.clear();
        eps.removeAllViews();
        if (list.isEmpty()) return;
        // the running row: the one the main button plays (series) / none (episode page)
        if (nextEp == null && item.type.equals("Series") && !list.isEmpty()) {
            nextEp = list.get(0);
            playText.setText(nextEp.episodeLabel(" ") + " abspielen");
        }
        if (item.type.equals("Series") && nextEp != null && badges.getChildCount() == 0) {
            // series badges come from the first episode's streams
            io.execute(() -> {
                try {
                    JSONObject e0 = new JSONObject(jf.detail(nextEp.id)).getJSONArray("Items").getJSONObject(0);
                    ui.post(() -> { if (!destroyed) buildBadgesFromSeries(e0); });
                } catch (Exception ignored) {}
            });
        }
        for (Jf.Item e : list) {
            if (e.id.equals(exceptId)) continue;
            View row = episodeRow(e, nextEp != null && e.id.equals(nextEp.id));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.dp(Dim.S1);
            eps.addView(row, lp);
            epZone.v.add(row);
            epRows.add(row);
        }
        if (fi >= 0 && !epRows.isEmpty()) { View t = epRows.get(Math.min(fi, epRows.size() - 1)); t.requestFocus(); epZone.last = epRows.indexOf(t); }
        windowSoon();
    }

    private void buildBadgesFromSeries(JSONObject e0) {
        List<String> b = new ArrayList<>();
        String fsk = ShowLogic.fsk(item.rating);
        if (fsk != null) b.add(fsk);
        b.addAll(Badges.of(item, e0));
        addBadges(b);
    }

    private View episodeRow(Jf.Item e, boolean running) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1), Ui.dp(Dim.S1));
        row.setBackground(running ? Ui.box(Ui.CARD, Dim.R_CARD, 0, 0) : null);
        FrameLayout tb = new FrameLayout(act);
        RoundImage img = new RoundImage(act, Ui.dp(Dim.S1));
        tb.addView(img, new FrameLayout.LayoutParams(-1, -1));
        Img.later(img, Jf.still(e, 256));
        row.setTag(img);
        pics.add(img);
        float frac = e.runTicks > 0 && e.posTicks > 0 ? Math.min(1f, e.posTicks / (float) e.runTicks) : 0f;
        if (frac > 0.005f) {
            int w = Ui.dp(Dim.WIDE_W / 2 - Dim.U12);
            View track = new View(act);
            track.setBackground(Ui.box(0x40FFFFFF, Dim.R_BAR, 0, 0));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(w, Ui.dp(Dim.U3), Gravity.BOTTOM | Gravity.START);
            tl.leftMargin = Ui.dp(Dim.S1);
            tl.bottomMargin = Ui.dp(Dim.S0);
            tb.addView(track, tl);
            View fill = new View(act);
            fill.setBackground(Ui.box(0xFFFFFFFF, Dim.R_BAR, 0, 0));
            FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(Math.max(Ui.dp(Dim.U3), Math.round(w * frac)), Ui.dp(Dim.U3), Gravity.BOTTOM | Gravity.START);
            fl.leftMargin = Ui.dp(Dim.S1);
            fl.bottomMargin = Ui.dp(Dim.S0);
            tb.addView(fill, fl);
        } else if (e.isPlayed) {
            tb.addView(Cards.seen(act));
        }
        row.addView(tb, new LinearLayout.LayoutParams(Ui.dp(Dim.WIDE_W / 2), Ui.dp(Dim.WIDE_H / 2)));
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        long min = e.runTicks / 600_000_000L;
        String rest = Cards.remaining(e);
        TextView small = Ui.text(act, "Folge " + e.episode + (min > 0 ? " · " + (rest != null ? rest : min + " Min.") : ""), Dim.T_CAPTION, Dim.INK3, Ui.REGULAR);
        col.addView(small, new LinearLayout.LayoutParams(-2, -2));
        TextView name = Ui.text(act, e.name, Dim.T_BODY, Ui.TEXT, Ui.BOLD);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
        nl.topMargin = Ui.dp(Dim.RING);
        col.addView(name, nl);
        if (e.overview != null && !e.overview.isEmpty()) {
            TextView p = Ui.text(act, e.overview.replace('\n', ' '), Dim.T_CAPTION, 0xFFB0B0B0, Ui.REGULAR);
            p.setMaxLines(2);
            p.setEllipsize(TextUtils.TruncateAt.END);
            p.setLineSpacing(0, 1.4f);
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
            pl.topMargin = Ui.dp(Dim.S0);
            col.addView(p, pl);
        }
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
        cl.leftMargin = Ui.dp(Dim.S1H);
        row.addView(col, cl);
        row.setFocusable(true);
        row.setClickable(true);
        row.setOnFocusChangeListener((v, f) -> v.setBackground(f ? ring(running) : running ? Ui.box(Ui.CARD, Dim.R_CARD, 0, 0) : null));
        // OK plays (like the phone); long press opens the episode page
        Press.click(row, 1f, .98f, () -> ThemeMusic.watch(act, e.id, e.posTicks));
        row.setOnLongClickListener(v -> { ItemMenu.show(act, nav, jf, e, () -> { if (!destroyed) refresh(); }); return true; });
        return row;
    }

    /** Focused episode row: card background, and the white inner ring once the keyboard look is on. */
    private GradientDrawable ring(boolean running) {
        return Ui.box(Ui.CARD, Dim.R_CARD, 0xFFFFFFFF, Focus.kb ? Math.max(1, Ui.dp(Dim.RING)) : 0);
    }

    // ------------------------------------------------------------------ picture window

    private final Runnable windowRun = this::runWindow;
    private void runWindow() { Windowing.run(pics, page); }

    void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

    @Override void trim() { for (RoundImage p : pics) p.release(); }

    // ------------------------------------------------------------------ lifecycle and zones

    @Override void destroy() {
        destroyed = true;
        trailer.stop();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        heroExec.shutdownNow();
    }

    private boolean shown; // between resume() and pause()
    private TrailerBg trailer; // local trailer over the backdrop

    private void startTrailer() { if (item != null) trailer.start(ThemeLogic.key(item.id, item.seriesId), () -> shown && !destroyed); }

    private void startTheme() { if (item != null) ThemeMusic.play(act, jf, item.id, item.seriesId); }

    @Override void pause() { Press.reset(); shown = false; trailer.stop(); ThemeMusic.leave(); }

    @Override void resume() {
        shown = true;
        if (loaded) { startTheme(); startTrailer(); }
        windowSoon();
        if (loaded && wasResumed) refresh();
        else if (loaded && raw != null) buildFacts(item, raw); // "Endet um" moves with the clock
        wasResumed = true;
    }

    @Override void rememberFocus() { savedFocus = act.getCurrentFocus(); }

    /** MENU on a focused episode row: the same menu as long press. */
    @Override boolean menuOnFocus() {
        View f = act.getCurrentFocus();
        if (f == null || !epRows.contains(f)) return false;
        return f.performLongClick();
    }

    @Override void restoreFocus() {
        if (savedFocus != null && savedFocus.isAttachedToWindow() && savedFocus.getVisibility() == VISIBLE) savedFocus.requestFocus();
        else zoner.focusFirst(1);
    }

    @Override
    public List<Zoner.Zone> zones() {
        List<Zoner.Zone> out = new ArrayList<>();
        out.add(headerZone);
        if (loaded) out.add(heroZone);
        else if (retry.getVisibility() == VISIBLE) out.add(retryZone);
        out.addAll(content);
        return out;
    }

    @Override
    public void reveal(Zoner.Zone z, int idx, boolean vertical) {
        if (z == headerZone || z == heroZone || z == retryZone) { header.setHidden(false); if (vertical) page.glideTo(0); return; }
        header.setHidden(true);
        View v = z.v.get(idx);
        Object[] t = (Object[]) z.tag;
        View sec = (View) t[0];
        FocusRow r = (FocusRow) t[1];
        if (z == epZone) { ensureVisible(v); return; }
        if (vertical) page.scrollToSection(sec, Ui.dp(ANCHOR));
        if (r != null) {
            View card = v;
            while (card.getParent() != r.items) card = (View) card.getParent();
            r.scrollToCard(card, Ui.dp(MARGIN));
        }
    }

    /** Scrolls the page just enough to show `v` (an episode row) with room above and below. */
    private void ensureVisible(View v) {
        int top = 0;
        View c = v;
        while (c != page.content) { top += c.getTop(); c = (View) c.getParent(); }
        int y = page.getScrollY(), h = page.getHeight();
        int upper = Ui.dp(Dim.U110), lower = Ui.dp(Dim.U30);
        if (top - y < upper) page.glideTo(Math.max(0, top - upper));
        else if (top + v.getHeight() - y > h - lower) page.glideTo(top + v.getHeight() - h + lower);
    }

    @Override
    boolean handleKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) navigated = true;
        return zoner.handleKey(e, act.getCurrentFocus());
    }
}
