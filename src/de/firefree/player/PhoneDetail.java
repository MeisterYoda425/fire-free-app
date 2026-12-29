package de.firefree.player;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phone title page (derived from the TV's DetailView): backdrop up to the top edge, logo/title, meta with the FSK box, badges,
 * tagline, description ("Mehr"), Abspielen/Fortsetzen (+ Von vorn), favourite, watched, trailer; then season chips and episodes
 * (series), more episodes (episode), "In dieser Sammlung", bonus, cast, similar titles and the information block.
 */
final class PhoneDetail extends Screen {
    final PhoneActivity a;
    private final Jf jf;
    private final String id, preSeason; // preSeason: "Zur Staffel" opens the series with this season selected
    private final boolean spoilerOn;     // Spoilerschutz: unwatched episodes show a blurred still and no description
    private final Set<String> revealed = new HashSet<>();
    private boolean spoiledDesc;
    private List<Jf.Item> lastList;
    private String lastExcept;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3, r -> { Thread t = new Thread(r, "ff-net"); t.setDaemon(true); return t; });
    private final Page page;
    private final ImageView heroPic, logoView;
    private final LinearLayout txt, words, badges, progressRow, btns;
    final RoundImage poster; // films and series that have one, else GONE
    RoundImage from;         // the tapped card this page came from, or null
    private boolean withPoster;
    private final TextView title, epTitle, meta, tagline, desc, more, errorText;
    private LinearLayout errorBox;
    private TextView loadingTv; // shown until the first answer (PH-45)
    private final List<RoundImage> pics = new ArrayList<>(), epPics = new ArrayList<>();
    private final List<Jf.Item> seasons = new ArrayList<>();
    private boolean destroyed, loaded, wasResumed, expanded;
    private int heroH, season;

    private Jf.Item item;
    private JSONObject raw;
    private Jf.Item nextEp;
    private String trailerId;
    private TextView playText;
    private View restartBtn, dotsBtn;
    private IconView heartIcon, checkIcon;
    private LinearLayout epBox, chips;
    private TextView epHead;

    private static int d(float v) { return Ui.dp(v); }

    PhoneDetail(PhoneActivity a, String itemId) { this(a, itemId, null); }

    PhoneDetail(PhoneActivity a, String itemId, String preSeason) {
        super(a);
        this.a = a;
        this.jf = a.jf;
        this.id = itemId;
        this.preSeason = preSeason;
        this.spoilerOn = PhoneSettings.spoiler(a.jf);
        setBackgroundColor(Ui.BG);
        setClipChildren(false);

        page = new Page(a);
        page.setFillViewport(false);
        addView(page, new LayoutParams(-1, -1));
        View shade = new View(a); // like on the start page: text fades out before it runs into the clock and the back button
        shade.setBackground(Glass.fade(true));
        shade.setAlpha(0f);
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> { windowSoon(); shade.setAlpha(Math.max(0f, Math.min(1f, (y - heroH / 3f) / d(80)))); });

        int screenW = getResources().getDisplayMetrics().widthPixels, screenH = getResources().getDisplayMetrics().heightPixels;
        heroH = Math.round(screenH * .56f);

        // backdrop with scrims
        FrameLayout hero = new FrameLayout(a);
        hero.setClipChildren(false);
        page.content.addView(hero, new LinearLayout.LayoutParams(-1, heroH));
        heroPic = new ImageView(a);
        heroPic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        hero.addView(heroPic, new FrameLayout.LayoutParams(-1, -1));
        trailer = new TrailerBg(a, jf, true, false);
        hero.addView(trailer.box, new FrameLayout.LayoutParams(-1, -1));
        View topShade = new View(a);
        topShade.setBackground(Ui.fade(GradientDrawable.Orientation.TOP_BOTTOM, 0x8C000000, 0x00000000));
        hero.addView(topShade, new FrameLayout.LayoutParams(-1, P.top + d(110), Gravity.TOP));
        View scrim = new View(a);
        scrim.setBackground(Ui.fade(GradientDrawable.Orientation.BOTTOM_TOP, 0xFF000000, 0xC7000000, 0x00000000));
        hero.addView(scrim, new FrameLayout.LayoutParams(-1, Math.round(heroH * .66f), Gravity.BOTTOM));

        // text column: sits over the lower part of the backdrop
        txt = new LinearLayout(a);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setPadding(d(P.EDGE), 0, d(P.EDGE), 0);
        txt.setVisibility(INVISIBLE);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
        tp.topMargin = -d(150);
        page.content.addView(txt, tp);

        // films and series: poster in the middle, name and facts centred below it; everything else keeps the plain page
        poster = new RoundImage(a, d(P.R_CARD));
        poster.setVisibility(GONE);
        poster.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        PosterFly.shadow(poster);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(d(140), d(210));
        pp.gravity = Gravity.CENTER_HORIZONTAL;
        pp.bottomMargin = d(16);
        txt.addView(poster, pp);
        txt.setClipChildren(false); // its shadow
        txt.setClipToPadding(false);
        trailer.seen = on -> { if (shown) poster.animate().alpha(on ? 0f : 1f).setDuration(600).start(); }; // it would cover the video
        words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        txt.addView(words, new LinearLayout.LayoutParams(-1, -2));

        logoView = new ImageView(a);
        logoView.setScaleType(ImageView.ScaleType.FIT_XY);
        logoView.setVisibility(GONE);
        words.addView(logoView, new LinearLayout.LayoutParams(d(P.HERO_LOGO_W), d(80)));
        title = Ui.text(a, "", P.T_HERO, Ui.TEXT, Ui.BOLD);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(title, new LinearLayout.LayoutParams(-1, -2));
        epTitle = Ui.text(a, "", P.T_ROW + 2, Ui.TEXT, Ui.BOLD);
        epTitle.setMaxLines(2);
        epTitle.setEllipsize(TextUtils.TruncateAt.END);
        epTitle.setVisibility(GONE);
        LinearLayout.LayoutParams etp = new LinearLayout.LayoutParams(-1, -2);
        etp.topMargin = d(P.S1);
        words.addView(epTitle, etp);
        meta = Ui.text(a, "", P.T_META, Ui.META, Ui.REGULAR);
        meta.setMaxLines(2); // no ellipsize: it turns the FSK BoxSpan into OBJ glyphs
        meta.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2);
        mp.topMargin = d(10);
        words.addView(meta, mp);
        badges = new LinearLayout(a);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bgp = new LinearLayout.LayoutParams(-2, -2);
        bgp.topMargin = d(10);
        words.addView(badges, bgp);
        tagline = Ui.text(a, "", P.T_BODY, Ui.TEXT, Ui.BOLD);
        tagline.setLineSpacing(0, 1.3f);
        tagline.setVisibility(GONE);
        LinearLayout.LayoutParams tgp = new LinearLayout.LayoutParams(-1, -2);
        tgp.topMargin = d(P.S2);
        txt.addView(tagline, tgp);
        desc = Ui.text(a, "", P.T_BODY, 0xE6FFFFFF, Ui.REGULAR);
        desc.setMaxLines(3);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setLineSpacing(0, 1.4f);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-1, -2);
        dp.topMargin = d(P.S1);
        txt.addView(desc, dp);
        more = Ui.text(a, "Mehr", P.T_BODY, Ui.TEXT, Ui.BOLD);
        more.setPadding(0, d(6), d(P.S2), d(6));
        more.setVisibility(GONE);
        txt.addView(more, new LinearLayout.LayoutParams(-2, -2));
        PhoneLogin.tap(more, this::toggleDesc);
        desc.setOnClickListener(v -> { if (spoiledDesc) revealEpisode(); else toggleDesc(); });
        desc.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            android.text.Layout lay = desc.getLayout();
            if (expanded || lay == null || lay.getLineCount() == 0) return;
            boolean cut = lay.getEllipsisCount(lay.getLineCount() - 1) > 0;
            if (cut && more.getVisibility() != VISIBLE) more.setVisibility(VISIBLE);
        });

        progressRow = new LinearLayout(a);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        progressRow.setVisibility(GONE);
        LinearLayout.LayoutParams prp = new LinearLayout.LayoutParams(-1, -2);
        prp.topMargin = d(P.S2);
        txt.addView(progressRow, prp);

        btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = d(P.S2);
        txt.addView(btns, bp);

        errorText = Ui.text(a, "Konnte nicht geladen werden.", P.T_BODY, Ui.TEXT2, Ui.REGULAR);
        errorBox = new LinearLayout(a);
        errorBox.setOrientation(LinearLayout.VERTICAL);
        errorBox.setGravity(Gravity.CENTER_HORIZONTAL);
        errorBox.setVisibility(GONE);
        errorBox.addView(errorText, new LinearLayout.LayoutParams(-2, -2));
        TextView retry = Ui.text(a, "Erneut versuchen", P.T_BODY, Ui.TEXT, Ui.BOLD);
        retry.setGravity(Gravity.CENTER);
        retry.setPadding(d(20), 0, d(20), 0);
        retry.setBackground(Glass.panel(P.CTA / 2f));
        LinearLayout.LayoutParams rtl = new LinearLayout.LayoutParams(-2, d(P.CTA));
        rtl.topMargin = d(P.S2);
        errorBox.addView(retry, rtl);
        PhoneLogin.tap(retry, () -> { errorBox.setVisibility(GONE); loadingTv.setVisibility(VISIBLE); load(); });
        addView(errorBox, new LayoutParams(-2, -2, Gravity.CENTER));
        loadingTv = Ui.text(a, "Lädt …", P.T_BODY, Ui.TEXT2, Ui.REGULAR);
        addView(loadingTv, new LayoutParams(-2, -2, Gravity.CENTER));

        View tail = new View(a);
        page.content.addView(tail, new LinearLayout.LayoutParams(-1, P.pageEnd()));
        tail.setTag("tail");

        addView(shade, new LayoutParams(-1, P.topBar() + d(28), Gravity.TOP));
        // round back arrow, always on top
        IconView back = new IconView(a, IconView.BACK, 20);
        back.setBackground(Ui.oval(0x66000000, 0x26FFFFFF, Math.max(1, d(1))));
        back.setContentDescription("Zurück");
        PhoneLogin.tap(back, a::back);
        LayoutParams bl = new LayoutParams(d(40), d(40), Gravity.TOP | Gravity.START);
        bl.leftMargin = d(P.EDGE);
        bl.topMargin = P.top + d(P.TOP_GAP);
        addView(back, bl);

        load();
    }

    private static final String HIDDEN_TEXT = "Beschreibung ausgeblendet – tippen zum Anzeigen";

    /** Spoiler protection is on, the episode is unwatched, not started and not revealed by a tap. */
    private boolean hidden(Jf.Item e) { return spoilerOn && e.isEpisode() && !e.isPlayed && e.posTicks <= 0 && !revealed.contains(e.id); }

    /** Episode page: tap on the hidden description shows it and loads the real still. */
    private void revealEpisode() {
        if (item == null || destroyed) return;
        revealed.add(item.id);
        spoiledDesc = false;
        desc.setTypeface(Typeface.defaultFromStyle(Typeface.NORMAL));
        desc.setText(item.overview == null ? "" : item.overview.replace('\n', ' ').trim());
        heroPic.setBackground(null);
        Img.get(a, Jf.still(item, 1280).url, b -> { if (b != null && !destroyed) heroPic.setImageBitmap(b); });
    }

    private void toggleDesc() {
        expanded = !expanded;
        desc.setMaxLines(expanded ? Integer.MAX_VALUE : 3);
        more.setText(expanded ? "Weniger" : "Mehr");
        more.setVisibility(VISIBLE);
    }

    // ------------------------------------------------------------------ poster

    /** Opened from a poster: its picture is on the page from the first moment, the words follow with the answer. */
    void from(RoundImage card) {
        from = card;
        landed = false;
        poster.set(card.cur, false);
        layPoster();
        words.setVisibility(INVISIBLE);
        txt.setVisibility(VISIBLE);
    }

    private void layPoster() {
        if (withPoster) return;
        withPoster = true;
        poster.setVisibility(VISIBLE);
        pics.add(poster);
        LinearLayout.LayoutParams tp = (LinearLayout.LayoutParams) txt.getLayoutParams();
        tp.topMargin = -d(282);
        txt.setLayoutParams(tp);
        words.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        meta.setGravity(Gravity.CENTER_HORIZONTAL);
        tagline.setGravity(Gravity.CENTER_HORIZONTAL);
        ((LinearLayout.LayoutParams) desc.getLayoutParams()).topMargin = d(P.S2);
        badges.setMinimumHeight(d(20));
    }

    private void showPoster(Jf.Item it) {
        layPoster();
        Jf.Pic p = Jf.poster(it, Math.min(1080, d(P.POSTER_H))); // the address the cards use: mostly in memory already
        if (poster.cur == null) Img.into(poster, Img.MEM.get(p.url) != null ? p : sharp(it));
        else { poster.setTag(p.url); poster.hash = p.hash; }
        sharpen();
    }

    private static Jf.Pic sharp(Jf.Item it) { return Jf.poster(it, Math.min(1080, d(210))); }

    private boolean landed = true; // the poster is not on its way

    void landed() { landed = true; sharpen(); }

    /** The poster in the size it has here, faded over the one from the card; never while it travels. */
    private void sharpen() {
        if (!landed || !withPoster || item == null || destroyed || item.primaryTag == null) return;
        String url = sharp(item).url;
        if (url.equals(poster.getTag())) return;
        Img.get(a, url, () -> !destroyed, b -> {
            if (b == null || destroyed) return;
            poster.setTag(url);
            if (!poster.released && (poster.cur == null || b.getWidth() > poster.cur.getWidth())) poster.set(b, true);
        });
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        io.execute(() -> {
            try {
                JSONObject o = new JSONObject(jf.detail(id)).getJSONArray("Items").getJSONObject(0);
                Jf.Item it = Jf.item(o);
                ui.post(() -> awaitLogo(it, () -> built(it, o)));
            } catch (Exception e) {
                ui.post(() -> { if (!destroyed) { loadingTv.setVisibility(GONE); errorBox.setVisibility(VISIBLE); } });
            }
        });
    }

    /** Films and series with a poster on the page; all others keep the plain page. */
    private static boolean film(Jf.Item it) { return ("Movie".equals(it.type) || "Series".equals(it.type)) && it.primaryTag != null; }

    /** The height of the logo is only known with its picture: the page waits for it a moment, else everything below would jump. */
    private void awaitLogo(Jf.Item it, Runnable then) {
        Jf.Pic lg = film(it) ? Jf.logo(it) : null;
        if (destroyed || lg == null) { then.run(); return; }
        Img.get(a, Jf.backdrop(it, 1920).url, b -> { if (b != null && !destroyed) heroPic.setImageBitmap(b); });
        boolean[] ran = new boolean[1];
        Runnable once = () -> { if (!ran[0]) { ran[0] = true; then.run(); } };
        ui.postDelayed(once, 700);
        Img.get(a, lg.url, b -> once.run());
    }

    private void built(Jf.Item it, JSONObject o) {
        if (destroyed) return;
        item = it;
        raw = o;
        loaded = true;
        loadingTv.setVisibility(GONE);
        if (shown) { startTheme(); startTrailer(); }
        boolean series = "Series".equals(it.type), episode = it.isEpisode(), set = "BoxSet".equals(it.type);

        if (episode) { // 16:9 still across the top, the text starts right under it
            heroH = Math.round(getResources().getDisplayMetrics().widthPixels * 9f / 16f) + P.top / 2;
            View h = (View) heroPic.getParent();
            h.getLayoutParams().height = heroH;
            h.requestLayout();
            ((LinearLayout.LayoutParams) txt.getLayoutParams()).topMargin = -d(36);
        }
        Jf.Pic bg = episode ? Jf.still(it, 1280) : Jf.backdrop(it, 1920);
        if (episode && hidden(it)) { // spoiler: only the BlurHash of the still, the real picture is never requested
            Bitmap bl = Img.blur(it.blur("Primary", it.primaryTag));
            if (bl != null) heroPic.setImageBitmap(bl); else heroPic.setBackgroundColor(Ui.TILE);
        } else Img.get(a, bg.url, b -> { if (b != null && !destroyed) heroPic.setImageBitmap(b); });
        if (film(it)) showPoster(it); // before the logo, which is cut only on a page with a poster
        Jf.Pic lg = episode ? null : Jf.logo(it);
        if (lg != null && film(it) && Img.MEM.get(lg.url) == null) lg = null; // too late: the name stays
        if (lg != null) Img.get(a, lg.url, b -> { if (b != null && !destroyed) setLogo(b); });

        title.setText(episode && it.series != null ? it.series : it.name);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, d(episode ? P.T_BODY + 1 : P.T_HERO));
        if (episode) title.setTextColor(Ui.META);
        title.setVisibility(lg != null ? GONE : VISIBLE); // replaced by the logo once it is there
        if (episode) {
            epTitle.setText((it.episode > 0 ? it.episode + ". " : "") + it.name);
            epTitle.setVisibility(VISIBLE);
        }
        meta.setText(metaLine(it, series, episode, set));
        buildBadges(it, o);
        if (it.tagline != null && !it.tagline.isEmpty() && !episode) { tagline.setText(it.tagline); tagline.setVisibility(VISIBLE); }
        String ov = it.overview == null ? "" : it.overview.replace('\n', ' ').trim();
        spoiledDesc = episode && hidden(it) && !ov.isEmpty();
        desc.setText(spoiledDesc ? HIDDEN_TEXT : ov);
        desc.setTypeface(Typeface.defaultFromStyle(spoiledDesc ? Typeface.ITALIC : Typeface.NORMAL));
        desc.setVisibility(ov.isEmpty() ? GONE : VISIBLE);
        buildButtons(it, series, episode, set);
        showProgress(it);
        words.setVisibility(VISIBLE);
        txt.setVisibility(VISIBLE);

        if (series) loadSeries(it);
        else if (episode && it.seriesId != null) loadEpisodes(it.seriesId, it.seasonId, it.id);
        if (set) loadCollection(id, false);
        else if (!series) loadCollectionOfFilm();
        loadAdmin();
        loadBonus(); // episodes: only the series' theme songs come out of it
        if (!episode) { buildCast(o); loadSimilar(); }
        buildInfo(it, o);
    }

    private void setLogo(Bitmap b) {
        if (withPoster) { // without its empty border, which looked like a gap
            int[] px = new int[b.getWidth() * b.getHeight()];
            b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
            int[] in = Geom.ink(px, b.getWidth(), b.getHeight());
            b = Bitmap.createBitmap(b, in[0], in[1], in[2] - in[0], in[3] - in[1]);
        }
        float s = Math.min(d(P.HERO_LOGO_W) / (float) b.getWidth(), d(80) / (float) b.getHeight());
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) logoView.getLayoutParams();
        lp.width = Math.max(1, Math.round(b.getWidth() * s));
        lp.height = Math.max(1, Math.round(b.getHeight() * s));
        logoView.setLayoutParams(lp);
        logoView.setImageBitmap(b);
        logoView.setVisibility(VISIBLE);
        title.setVisibility(GONE);
    }

    private CharSequence metaLine(Jf.Item it, boolean series, boolean episode, boolean set) {
        List<String> p = new ArrayList<>();
        if (episode) {
            p.add(it.season == 0 ? "Extra" : "Staffel " + it.season);
            String dt = DetailView.germanDate(it.premiere);
            if (dt != null) p.add(dt);
            long min = it.runTicks / 600_000_000L;
            if (min > 0) p.add(min + " Min.");
            return Ui.joinMeta(p);
        }
        String fsk = ShowLogic.fsk(it.rating);
        if (series) {
            String end = it.endDate != null && it.endDate.length() >= 4 ? it.endDate.substring(0, 4) : null;
            if (it.year > 0) p.add(end != null && !end.equals(String.valueOf(it.year)) ? it.year + "–" + end : String.valueOf(it.year));
            if (fsk != null) p.add("\u0001" + fsk);
            if (it.childCount > 0) p.add(it.childCount + (it.childCount == 1 ? " Staffel" : " Staffeln"));
            if (it.unplayed > 0) p.add("noch " + it.unplayed + (it.unplayed == 1 ? " Folge" : " Folgen")); // what is left to watch
        } else if (set) {
            if (it.childCount > 0) p.add(it.childCount + (it.childCount == 1 ? " Film" : " Filme"));
        } else {
            if (it.year > 0) p.add(String.valueOf(it.year));
            if (fsk != null) p.add("\u0001" + fsk);
            long min = it.runTicks / 600_000_000L;
            if (min > 0) p.add(Ui.duration(min));
        }
        if (it.stars > 0) p.add(Ui.stars(it.stars));
        List<String> g = it.shownGenres();
        p.addAll(g.subList(0, Math.min(2, g.size())));
        return Ui.joinMeta(p);
    }

    // ------------------------------------------------------------------ badges from the media streams

    private static JSONObject stream(JSONObject o, String type) {
        JSONArray ms = o == null ? null : o.optJSONArray("MediaStreams");
        JSONObject best = null;
        for (int i = 0; ms != null && i < ms.length(); i++) {
            JSONObject s = ms.optJSONObject(i);
            if (s == null || !type.equals(s.optString("Type"))) continue;
            if (best == null || s.optBoolean("IsDefault") && !best.optBoolean("IsDefault")) best = s;
        }
        return best;
    }

    private void buildBadges(Jf.Item it, JSONObject o) {
        List<String> b = new ArrayList<>();
        JSONObject v = stream(o, "Video"), au = stream(o, "Audio");
        if (v != null) {
            int w = v.optInt("Width");
            if (w >= 3200) b.add("4K"); else if (w >= 1200) b.add("HD");
        }
        if (au != null) {
            String c = DetailView.codecName(au), ch = DetailView.channels(au);
            if (c != null) b.add(c);
            if (ch != null) b.add(ch);
        }
        if (it.isEpisode() && stream(o, "Subtitle") != null) b.add("CC");
        addBadges(b);
    }

    private void addBadges(List<String> list) {
        badges.removeAllViews();
        for (String s : list) {
            TextView t = Ui.text(a, s, P.T_CAPTION, 0xFFF0F0F2, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(d(6), 0, d(6), 0);
            t.setBackground(Ui.box(0, 4, 0x8CFFFFFF, Math.max(1, d(1))));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, d(20));
            if (badges.getChildCount() > 0) lp.leftMargin = d(6);
            badges.addView(t, lp);
        }
        badges.setVisibility(!list.isEmpty() ? VISIBLE : withPoster && item != null && "Series".equals(item.type) ? INVISIBLE : GONE); // a series gets them later from an episode: what is below must not move then
    }

    // ------------------------------------------------------------------ buttons

    private IconView round(int kind) {
        IconView v = new IconView(a, kind, 18);
        v.setBackground(Glass.circle());
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(d(P.CTA), d(P.CTA));
        rp.leftMargin = d(10);
        btns.addView(v, rp);
        return v;
    }

    /** The same air left and right of each round button, however many there are. */
    private void spread() {
        for (int i = btns.getChildCount() - 1; i >= 0; i--) {
            ((LinearLayout.LayoutParams) btns.getChildAt(i).getLayoutParams()).leftMargin = 0;
            btns.addView(new View(a), i + 1, new LinearLayout.LayoutParams(0, 1, 1f));
            btns.addView(new View(a), i, new LinearLayout.LayoutParams(0, 1, 1f));
        }
    }

    private void buildButtons(Jf.Item it, boolean series, boolean episode, boolean set) {
        if (!set) {
            LinearLayout pl = new LinearLayout(a);
            pl.setOrientation(LinearLayout.HORIZONTAL);
            pl.setGravity(Gravity.CENTER);
            pl.setBackground(Ui.box(0xFFFFFFFF, P.CTA / 2f, 0, 0));
            IconView pi = new IconView(a, IconView.PLAY, 16);
            pi.setColor(0xFF000000);
            pl.addView(pi, new LinearLayout.LayoutParams(d(16), d(16)));
            playText = Ui.text(a, series ? "Abspielen" : it.posTicks > 0 ? "Fortsetzen" : "Abspielen", P.T_BODY + 1, 0xFF000000, Ui.BOLD);
            playText.setSingleLine(true);
            LinearLayout.LayoutParams ptp = new LinearLayout.LayoutParams(-2, -2);
            ptp.leftMargin = d(P.S1);
            pl.addView(playText, ptp);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, d(P.CTA)), brp = (LinearLayout.LayoutParams) btns.getLayoutParams(); // a line of its own: next to four round buttons "Fortsetzen · S5 E12" has no room
            plp.topMargin = brp.topMargin;
            brp.topMargin = d(10);
            txt.addView(pl, txt.indexOfChild(btns), plp);
            PhoneLogin.tap(pl, () -> {
                if (series) {
                    if (nextEp != null) ThemeMusic.watch(a, nextEp.id, nextEp.posTicks); else { ThemeMusic.stop(); Play.next(a, jf, a, id); }
                } else ThemeMusic.watch(a, it.id, it.posTicks);
            });
            PhoneNowIcon cast = new PhoneNowIcon(a, PhoneNowIcon.CAST, 20); // "Abspielen auf ..." (Fire TV)
            cast.setColor(0xFFFFFFFF);
            cast.setBackground(Glass.circle());
            cast.setContentDescription("Abspielen auf …");
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(d(P.CTA), d(P.CTA));
            btns.addView(cast, cp);
            PhoneLogin.tap(cast, () -> PhoneRemote.castItem(a, it, series ? nextEp : null));
        } else btns.addView(new View(a), new LinearLayout.LayoutParams(0, d(P.CTA), 1f));
        heartIcon = round(IconView.HEART);
        checkIcon = round(IconView.CHECK);
        heartIcon.setContentDescription("Favorit");
        checkIcon.setContentDescription("Gesehen");
        paintFlag(heartIcon, it.isFav);
        paintFlag(checkIcon, it.isPlayed);
        PhoneLogin.tap(heartIcon, () -> flag(true));
        PhoneLogin.tap(checkIcon, () -> flag(false));
        dotsBtn = round(IconView.DOTS);
        dotsBtn.setContentDescription("Mehr");
        dotsBtn.setVisibility(VISIBLE); // "Teilen" is always there
        PhoneLogin.tap(dotsBtn, this::menu);
        if (withPoster) spread();

        // "Von vorn": a second, dark pill under the row, only while something is started
        if (!set) {
            TextView rs = Ui.text(a, series ? "Folge von vorn" : "Von vorn", P.T_BODY + 1, Ui.TEXT, Ui.BOLD);
            rs.setGravity(Gravity.CENTER);
            rs.setBackground(Glass.panel(P.CTA / 2f));
            rs.setVisibility(GONE);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, d(P.CTA));
            rl.topMargin = d(10);
            txt.addView(rs, rl);
            restartBtn = rs;
            PhoneLogin.tap(rs, () -> {
                if (series) { if (nextEp != null) ThemeMusic.watch(a, nextEp.id, 0); }
                else ThemeMusic.watch(a, it.id, 0);
            });
            updateRestart();
            if (series) { // "Automatisch laden": keep the next episodes downloaded (SmartDownloads)
                TextView auto = Ui.text(a, "Automatisch laden: " + SmartDownloads.label(a, it.id), P.T_BODY + 1, Ui.TEXT, Ui.BOLD);
                auto.setGravity(Gravity.CENTER);
                auto.setSingleLine(true);
                auto.setBackground(Glass.panel(P.CTA / 2f));
                LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, d(P.CTA));
                al.topMargin = d(10);
                txt.addView(auto, al);
                PhoneLogin.tap(auto, () -> autoMenu(it.id, auto));
            }
            if (!series) { // offline copy: "Herunterladen" / progress / "Heruntergeladen" (tap: start, cancel or remove)
                DlButton.Pill dl = new DlButton.Pill(a, it.id);
                dl.setBackground(Glass.panel(P.CTA / 2f));
                LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(-1, d(P.CTA));
                dp2.topMargin = d(10);
                txt.addView(dl, dp2);
                PhoneLogin.tap(dl, () -> DlButton.tap(a, it.name, java.util.Collections.singletonList(Downloads.of(it))));
            }
        }
    }

    /** Sheet "Automatisch laden": how many of the next episodes to keep downloaded, and whether watched ones are removed again. */
    private void autoMenu(String seriesId, TextView label) {
        int cur = SmartDownloads.count(a, seriesId);
        boolean del = SmartDownloads.deleteWatched(a, seriesId);
        java.util.List<Overlays.Row> rows = new java.util.ArrayList<>();
        for (int n : DownloadLogic.SMART_N) {
            rows.add(new Overlays.Row(n == 0 ? "Aus" : "Nächste " + n + " Folgen", null, () -> {
                SmartDownloads.set(a, seriesId, n, del);
                label.setText("Automatisch laden: " + SmartDownloads.label(a, seriesId));
            }).checked(n == cur));
        }
        rows.add(new Overlays.Row("Gesehene löschen", "Nur automatisch geladene", () -> {
            SmartDownloads.set(a, seriesId, cur, !del);
            label.setText("Automatisch laden: " + SmartDownloads.label(a, seriesId));
        }).checked(del));
        a.showOverlay(PhoneRows.sheet(a, "Automatisch laden", rows));
    }

    private void updateRestart() {
        if (restartBtn == null || item == null) return;
        boolean series = "Series".equals(item.type);
        long pos = series ? (nextEp == null ? 0 : nextEp.posTicks) : item.posTicks;
        restartBtn.setVisibility(pos > 0 ? VISIBLE : GONE);
    }

    private void paintFlag(IconView v, boolean on) {
        v.setBackground(on ? Ui.oval(0xFFFFFFFF, 0, 0) : Glass.circle());
        v.setColor(on ? 0xFF000000 : 0xFFF0F0F2);
        if (v == heartIcon) v.setFilled(on);
    }

    /** Favorite (fav) or watched through the server; the button flips only after the server said yes. */
    private void flag(boolean fav) {
        boolean want = fav ? !item.isFav : !item.isPlayed;
        if (!fav && ("Series".equals(item.type) || "BoxSet".equals(item.type))) { // one tap would change every episode / film: ask first
            java.util.List<Overlays.Row> rows = new java.util.ArrayList<>();
            rows.add(new Overlays.Row(want ? "Alles als gesehen markieren" : "Alles als nicht gesehen markieren", null, () -> applyFlag(false, want)));
            rows.add(new Overlays.Row("Abbrechen", null, null));
            a.showOverlay(PhoneRows.sheet(a, "Alle Folgen bzw. Filme ändern?", rows));
            return;
        }
        applyFlag(fav, want);
    }

    /** The button flips at once; when the server says no it flips back and a toast says so. */
    private void applyFlag(boolean fav, boolean want) {
        final boolean old = fav ? item.isFav : item.isPlayed;
        final long oldPos = item.posTicks;
        showFlag(fav, want);
        io.execute(() -> {
            try {
                if (fav) jf.setFavorite(item.id, want); else jf.setPlayed(item.id, want);
            } catch (Exception e) {
                ui.post(() -> {
                    if (destroyed) return;
                    showFlag(fav, old);
                    if (!fav) { item.posTicks = oldPos; showProgress(item); updateRestart(); if (!"Series".equals(item.type) && playText != null && oldPos > 0) playText.setText("Fortsetzen"); }
                    PhoneTrackMenu.say(a, fav ? "Favorit konnte nicht gespeichert werden." : "Gesehen konnte nicht gespeichert werden.");
                });
            }
        });
    }

    private void showFlag(boolean fav, boolean want) {
        if (fav) { item.isFav = want; paintFlag(heartIcon, want); }
        else { item.isPlayed = want; paintFlag(checkIcon, want); if (want) { item.posTicks = 0; showProgress(item); updateRestart(); if (!"Series".equals(item.type) && playText != null) playText.setText("Abspielen"); } }
    }

    private void showProgress(Jf.Item it) {
        progressRow.removeAllViews();
        if ("Series".equals(it.type) || it.posTicks <= 0 || it.runTicks <= 0) { progressRow.setVisibility(GONE); return; }
        LinearLayout bar = new LinearLayout(a);
        bar.setBackground(Ui.box(0x2EFFFFFF, 2, 0, 0));
        View fill = new View(a);
        fill.setBackground(Ui.box(0xFFFFFFFF, 2, 0, 0));
        float part = Math.max(.02f, Math.min(1f, it.posTicks / (float) it.runTicks));
        bar.setWeightSum(1f);
        bar.addView(fill, new LinearLayout.LayoutParams(0, -1, part));
        progressRow.addView(bar, withPoster ? new LinearLayout.LayoutParams(0, d(3), 1f) : new LinearLayout.LayoutParams(d(160), d(3)));
        String rest = Cards.remaining(it);
        TextView t = Ui.text(a, rest == null ? "" : rest, P.T_CAPTION, Ui.META, Ui.REGULAR);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = d(10);
        progressRow.addView(t, tl);
        progressRow.setVisibility(VISIBLE);
    }

    // ------------------------------------------------------------------ "···" menu (trailer)

    private void menu() {
        List<String[]> rows = new ArrayList<>();
        if (trailerId != null) rows.add(new String[] {"Trailer abspielen", "local"});
        else if (item != null && item.remoteTrailer != null && !item.remoteTrailer.isEmpty()) rows.add(new String[] {"Trailer ansehen", "remote"});
        if (item != null && "Series".equals(item.type)) rows.add(new String[] {"Zufällige Folge", "random"});
        if (item != null && item.isEpisode() && item.seriesId != null) {
            rows.add(new String[] {"Zur Serie", "series"});
            if (item.seasonId != null && !item.seasonId.isEmpty()) rows.add(new String[] {"Zur Staffel", "season"});
        }
        if (item != null) rows.add(new String[] {"Teilen", "share"});
        if (item != null && admin && !item.isEpisode()) rows.add(new String[] {"Zur Sammlung hinzufügen", "collect"});
        if (item != null && admin) rows.add(new String[] {"Bearbeiten", "edit"});
        if (rows.isEmpty()) return;
        a.showOverlay(new Sheet(a, rows));
    }

    /** Android share sheet with "Titel (Jahr)" only: no server address, no link, no token. */
    private void share() {
        if (item == null) return;
        String text = item.isEpisode() && item.series != null ? item.series + " – " + item.episodeLabel(" ") + " · " + item.name : item.name;
        if (item.year > 0 && !item.isEpisode()) text += " (" + item.year + ")";
        try {
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
            a.startActivity(Intent.createChooser(i, "Teilen"));
        } catch (Exception ignored) {}
    }

    private final class Sheet extends Overlay {
        Sheet(PhoneActivity act, List<String[]> rows) {
            super(act);
            setBackgroundColor(0x99000000);
            setOnClickListener(v -> act.closeOverlay());
            LinearLayout panel = new LinearLayout(act);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setClickable(true);
            panel.setPadding(d(P.EDGE), d(P.S2), d(P.EDGE), P.bottom + d(P.S2));
            GradientDrawable g = new GradientDrawable();
            g.setColor(0xFF1C1C1E);
            float r = d(P.R_PANEL + 6);
            g.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
            panel.setBackground(g);
            for (String[] row : rows) {
                TextView t = Ui.text(act, row[0], P.T_BODY + 2, Ui.TEXT, Ui.MEDIUM);
                t.setGravity(Gravity.CENTER_VERTICAL);
                PhoneLogin.tap(t, () -> {
                    act.closeOverlay();
                    if ("local".equals(row[1])) ThemeMusic.watch(act, trailerId, 0);
                    else if ("share".equals(row[1])) share();
                    else if ("collect".equals(row[1])) PhoneTrackMenu.pickCollection(act, item.id);
                    else if ("edit".equals(row[1])) ItemEdit.menu(act, item.id, item.name, item.type);
                    else if ("random".equals(row[1])) { ThemeMusic.stop(); Play.random(act, a.jf, item.id, () -> destroyed); }
                    else if ("series".equals(row[1])) act.openDetail(item.seriesId);
                    else if ("season".equals(row[1])) act.openDetail(item.seriesId, item.seasonId);
                    else try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(item.remoteTrailer))); } catch (Exception ignored) {}
                });
                panel.addView(t, new LinearLayout.LayoutParams(-1, d(52)));
            }
            addView(panel, new LayoutParams(-1, -2, Gravity.BOTTOM));
        }

        @Override boolean handleKey(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) { a.closeOverlay(); return true; }
            return false;
        }

        @Override View first() { return this; }
    }

    // ------------------------------------------------------------------ sections

    /** A titled block below the text column; blocks arrive in any order from the network and are put into their fixed order. */
    private LinearLayout section(String label, int rank) {
        LinearLayout sec = new LinearLayout(a);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setClipChildren(false);
        if (label != null) {
            TextView t = Ui.text(a, label, P.T_ROW, Ui.TEXT, Ui.BOLD);
            t.setPadding(d(P.EDGE), 0, d(P.EDGE), 0);
            sec.addView(t, new LinearLayout.LayoutParams(-1, -2));
        }
        sec.setTag(Integer.valueOf(rank));
        int at = 2; // 0 = backdrop, 1 = text column
        for (int i = 2; i < page.content.getChildCount() - 1; i++) {
            Object t = page.content.getChildAt(i).getTag();
            if (!(t instanceof Integer) || (Integer) t <= rank) at = i + 1; else break;
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = d(P.S4);
        page.content.addView(sec, at, lp);
        return sec;
    }

    /** Horizontal row of cards in a section. */
    private LinearLayout hrow(LinearLayout sec) {
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        hs.setOnScrollChangeListener((v, x, y, ox, oy) -> windowSoon());
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(d(P.EDGE), d(P.S2), d(P.EDGE), 0);
        hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
        sec.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private void posterRow(String label, int rank, List<Jf.Item> list) {
        if (destroyed || list.isEmpty()) return;
        LinearLayout row = hrow(section(label, rank));
        for (Jf.Item it : list) {
            Cards.C c = Cards.poster(a, it, P.POSTER_W, P.POSTER_H, 1, false, d(P.S2 - 2));
            PhoneLogin.tap(c.focus, () -> a.openDetail(it.id)); // poster tap = that title's page
            row.addView(c.wrap);
            pics.add(c.pic);
        }
        windowSoon();
    }

    private interface Job { void run() throws Exception; }

    /** Runs a load on the io pool; one automatic retry, then onFail on the UI thread. */
    private void tryIo(Job j, Runnable onFail) {
        io.execute(() -> {
            for (int n = 0; n < 2; n++) {
                try { j.run(); return; } catch (Exception e) {
                    try { Thread.sleep(800); } catch (InterruptedException ie) { break; }
                }
            }
            ui.post(() -> { if (!destroyed) onFail.run(); });
        });
    }

    /** "Konnte nicht geladen werden." + "Erneut versuchen" inside box (box is emptied first); retry runs when tapped. */
    private void failBox(LinearLayout box, Runnable retry) {
        box.removeAllViews();
        TextView msg = Ui.text(a, "Konnte nicht geladen werden.", P.T_BODY, Ui.TEXT2, Ui.REGULAR);
        msg.setPadding(d(P.EDGE), 0, d(P.EDGE), 0);
        box.addView(msg, new LinearLayout.LayoutParams(-2, -2));
        TextView r = Ui.text(a, "Erneut versuchen", P.T_BODY, Ui.TEXT, Ui.BOLD);
        r.setGravity(Gravity.CENTER);
        r.setPadding(d(20), 0, d(20), 0);
        r.setBackground(Glass.panel(P.CTA / 2f));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, d(P.CTA));
        rl.topMargin = d(P.S2);
        rl.leftMargin = d(P.EDGE);
        box.addView(r, rl);
        PhoneRows.tap(r, retry, null);
    }

    /** A whole section that only holds the failure box; tapping retry removes it and runs `again`. */
    private void failSection(String label, int rank, Runnable again) {
        LinearLayout sec = section(label, rank);
        failBox(sec, () -> { page.content.removeView(sec); again.run(); });
        if (label != null) { // failBox cleared the heading: put it back
            TextView t = Ui.text(a, label, P.T_ROW, Ui.TEXT, Ui.BOLD);
            t.setPadding(d(P.EDGE), 0, d(P.EDGE), 0);
            sec.addView(t, 0, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void loadSimilar() {
        tryIo(() -> {
            List<Jf.Item> list = Jf.parse(jf.similar(id));
            ui.post(() -> posterRow("Ähnliche Titel", 4, list));
        }, () -> failSection("Ähnliche Titel", 4, this::loadSimilar));
    }

    private void loadCollectionOfFilm() {
        io.execute(() -> {
            String[] c = jf.collectionOf(id);
            if (c != null) loadCollection(c[0], true);
        });
    }

    /** Members of a collection ("In dieser Sammlung"); the film's own page leaves itself out. */
    private void loadCollection(String setId, boolean skipSelf) {
        tryIo(() -> {
            List<Jf.Item> list = Jf.parse(jf.collection(setId));
            if (skipSelf) for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).id.equals(id)) list.remove(i);
            ui.post(() -> posterRow("In dieser Sammlung", 1, list));
        }, () -> failSection("In dieser Sammlung", 1, () -> loadCollection(setId, skipSelf)));
    }

    private static volatile boolean admin; // may edit titles; asked with every page, so a changed right shows

    private void loadAdmin() {
        tryIo(() -> { boolean ok = AdminLogic.isAdmin(jf.http("GET", "/Users/Me", null)); admin = ok; if (ok) ui.post(() -> dotsBtn.setVisibility(VISIBLE)); }, () -> {});
    }

    private void loadBonus() {
        tryIo(() -> {
            JSONArray arr = new JSONObject(jf.bonus(id)).optJSONArray("Items");
            List<Jf.Item> list = Jf.parse(new JSONObject().put("Items", arr).toString());
            JSONArray songs = jf.themeSongs(id);
            ui.post(() -> showBonus(list, arr, songs));
        }, () -> failSection("Bonusmaterial", 2, this::loadBonus));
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

    private void showBonus(List<Jf.Item> list, JSONArray arr, JSONArray songs) {
        if (destroyed || list.isEmpty() && songs.length() == 0 || arr == null) return;
        for (int i = 0; i < list.size() && trailerId == null; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && ("Trailer".equals(o.optString("Type")) || "Trailer".equals(o.optString("ExtraType")))) trailerId = list.get(i).id;
        }
        if (trailerId != null) dotsBtn.setVisibility(VISIBLE);
        LinearLayout row = hrow(section("Bonusmaterial", 2));
        for (int i = 0; i < list.size(); i++) {
            Jf.Item it = list.get(i);
            JSONObject o = arr.optJSONObject(i);
            long min = Math.max(1, it.runTicks / 600_000_000L);
            String label = extraLabel(o == null ? null : o.optString("ExtraType", "Trailer".equals(o.optString("Type")) ? "Trailer" : null));
            Cards.C c = Cards.landscape(a, it, Jf.still(it, 360), P.WIDE_W, P.WIDE_H, it.name, label + " · " + min + " Min.", d(P.S2 - 2));
            PhoneLogin.tap(c.focus, () -> ThemeMusic.watch(a, it.id, 0));
            row.addView(c.wrap);
            pics.add(c.pic);
        }
        List<JSONObject> sl = new ArrayList<>();
        for (int i = 0; i < songs.length(); i++) sl.add(songs.optJSONObject(i));
        for (int i = 0; i < sl.size(); i++) {
            final int at = i;
            Cards.C c = Cards.song(a, sl.get(i), P.WIDE_W, P.WIDE_H, 360, d(P.S2 - 2));
            PhoneLogin.tap(c.focus, () -> ThemeMusic.listen(a, jf, sl, at));
            row.addView(c.wrap);
            pics.add(c.pic);
        }
        windowSoon();
    }

    // ------------------------------------------------------------------ cast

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
        LinearLayout row = hrow(section("Besetzung und Team", 3));
        int dia = d(72);
        for (JSONObject p : list) {
            String name = p.optString("Name"), pid = p.optString("Id"), tag = p.optString("PrimaryImageTag", null);
            LinearLayout cm = new LinearLayout(a);
            cm.setOrientation(LinearLayout.VERTICAL);
            cm.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(d(88), -2);
            cl.rightMargin = d(P.S1);
            FrameLayout pf = new FrameLayout(a);
            if (tag != null && !tag.isEmpty()) {
                RoundImage img = new RoundImage(a, dia / 2f);
                Img.later(img, new Jf.Pic(Jf.person(pid, tag), null));
                pf.addView(img, new FrameLayout.LayoutParams(-1, -1));
                pics.add(img);
            } else {
                TextView in = Ui.text(a, initials(name), P.T_ROW, 0xFFD0D0D6, Ui.BOLD);
                in.setGravity(Gravity.CENTER);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
                g.setGradientCenter(.35f, .30f);
                g.setGradientRadius(d(P.S4));
                g.setColors(new int[] {0xFF6C6F7A, 0xFF34363E, 0xFF24262C});
                in.setBackground(g);
                pf.addView(in, new FrameLayout.LayoutParams(-1, -1));
            }
            PhoneLogin.tap(pf, () -> {
                Grid g = new Grid();
                g.title = name; g.types = "Movie,Series"; g.personId = pid; g.sortBy = "SortName"; g.ascending = true;
                a.openGrid(g);
            });
            cm.addView(pf, new LinearLayout.LayoutParams(dia, dia));
            TextView n = Ui.text(a, name, P.T_CAPTION, Ui.TEXT, Ui.BOLD);
            n.setMaxLines(2);
            n.setEllipsize(TextUtils.TruncateAt.END);
            n.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
            nl.topMargin = d(P.S1);
            cm.addView(n, nl);
            TextView rl = Ui.text(a, role(p), P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            rl.setMaxLines(2);
            rl.setEllipsize(TextUtils.TruncateAt.END);
            rl.setGravity(Gravity.CENTER_HORIZONTAL);
            cm.addView(rl, new LinearLayout.LayoutParams(-1, -2));
            row.addView(cm, cl);
        }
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

    // ------------------------------------------------------------------ information

    private static String join(List<String> l) { return TextUtils.join(", ", l); }

    private static String langName(String code) {
        if (code == null || code.isEmpty() || code.matches("(?i)und|zxx|mis|mul")) return null; // codes for "unknown", "none", "other", "several"
        String c = code.toLowerCase(Locale.ROOT);
        switch (c) { case "ger": c = "deu"; break; case "fre": c = "fra"; break; case "dut": c = "nld"; break; case "chi": c = "zho"; break; case "cze": c = "ces"; break; case "gre": c = "ell"; break; case "rum": c = "ron"; break; default: }
        String n = new Locale(c).getDisplayLanguage(Locale.GERMAN);
        return n == null || n.isEmpty() || n.equalsIgnoreCase(c) ? code.toUpperCase(Locale.ROOT) : n;
    }

    private void buildInfo(Jf.Item it, JSONObject o) {
        List<String[]> kv = new ArrayList<>();
        if (!it.genres.isEmpty()) kv.add(new String[] {"Genres", join(it.shownGenres())});
        String dt = DetailView.germanDate(it.premiere);
        if (dt != null) kv.add(new String[] {"Veröffentlicht", dt});
        long min = it.runTicks / 600_000_000L;
        if (min > 0 && !"Series".equals(it.type)) kv.add(new String[] {"Laufzeit", Ui.duration(min)});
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
        if (!dir.isEmpty()) kv.add(new String[] {"Regie", join(dir)});
        if (!pr.isEmpty()) kv.add(new String[] {"Mitgestaltet von", join(pr)});
        if (!wr.isEmpty()) kv.add(new String[] {"Drehbuch", join(wr)});
        List<String> au = new ArrayList<>(), su = new ArrayList<>();
        JSONArray ms = o.optJSONArray("MediaStreams");
        for (int i = 0; ms != null && i < ms.length(); i++) {
            JSONObject s = ms.optJSONObject(i);
            if (s == null) continue;
            String lang = langName(s.optString("Language", null));
            if ("Audio".equals(s.optString("Type"))) {
                String cn = DetailView.codecName(s), ch = DetailView.channels(s);
                String t = (lang == null ? "Audio" : lang) + (cn == null ? "" : " (" + cn + (ch == null ? "" : " " + ch) + ")");
                if (!au.contains(t) && au.size() < 4) au.add(t);
            } else if ("Subtitle".equals(s.optString("Type")) && lang != null && !su.contains(lang) && su.size() < 6) su.add(lang);
        }
        if (!au.isEmpty()) kv.add(new String[] {"Audio", join(au)});
        if (!su.isEmpty()) kv.add(new String[] {"Untertitel", join(su)});
        String fsk = ShowLogic.fsk(it.rating);
        if (fsk != null) kv.add(new String[] {"Altersfreigabe", fsk});
        JSONArray st = o.optJSONArray("Studios");
        List<String> studios = new ArrayList<>();
        for (int i = 0; st != null && i < st.length() && i < 3; i++) { JSONObject so = st.optJSONObject(i); if (so != null) studios.add(so.optString("Name")); }
        if (!studios.isEmpty()) kv.add(new String[] {"Studio", join(studios)});
        JSONArray tg = o.optJSONArray("Tags");
        if (kv.isEmpty() && (tg == null || tg.length() == 0)) return;

        LinearLayout sec = section("Informationen", 5);
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(d(P.EDGE), d(P.S2), d(P.EDGE), 0);
        for (int i = 0; i < kv.size(); i += 2) {
            LinearLayout line = new LinearLayout(a);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = i; j < i + 2; j++) {
                LinearLayout cell = new LinearLayout(a);
                cell.setOrientation(LinearLayout.VERTICAL);
                if (j < kv.size()) {
                    cell.addView(Ui.text(a, kv.get(j)[0], P.T_CAPTION, Ui.INK3, Ui.MEDIUM), new LinearLayout.LayoutParams(-1, -2));
                    TextView v = Ui.text(a, kv.get(j)[1], P.T_META, 0xFFF0F0F2, Ui.REGULAR);
                    v.setLineSpacing(0, 1.25f);
                    LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, -2);
                    vl.topMargin = d(2);
                    cell.addView(v, vl);
                }
                LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
                if (j == i) cl.rightMargin = d(P.S2);
                line.addView(cell, cl);
            }
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) ll.topMargin = d(P.S2);
            grid.addView(line, ll);
        }
        sec.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        if (tg != null && tg.length() > 0) { // keywords: each opens the library filtered by that tag
            HorizontalScrollView hs = new HorizontalScrollView(a);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setOverScrollMode(OVER_SCROLL_NEVER);
            LinearLayout row = new LinearLayout(a);
            row.setPadding(d(P.EDGE), d(P.S2), d(P.EDGE), 0);
            hs.addView(row, new FrameLayout.LayoutParams(-2, -2));
            for (int i = 0; i < tg.length() && i < 14; i++) {
                final String tag = tg.optString(i);
                TextView chip = Ui.text(a, tag, P.T_CAPTION, 0xFFF0F0F2, Ui.MEDIUM);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(d(12), 0, d(12), 0);
                chip.setBackground(Ui.box(0xFF1C1C1E, P.CTRL / 2f, 0xFF2A2A2C, Math.max(1, d(1))));
                PhoneLogin.tap(chip, () -> {
                    Grid g = new Grid();
                    g.title = tag; g.types = "Movie,Series"; g.tag = tag; g.sortBy = "SortName"; g.ascending = true;
                    a.openGrid(g);
                });
                LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, d(30));
                cl.rightMargin = d(6);
                row.addView(chip, cl);
            }
            sec.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    // ------------------------------------------------------------------ series: seasons and episodes

    private void loadSeries(Jf.Item it) {
        tryIo(() -> {
            {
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
                    if ("Series".equals(it.type)) meta.setText(metaLine(it, true, false, false));
                    nextEp = nx;
                    if (nx != null) { playText.setText((nx.posTicks > 0 ? "Fortsetzen \u00b7 " : "Abspielen \u00b7 ") + nx.episodeLabel(" ")); updateRestart(); badgesOfEpisode(nx.id); }
                    int pick = 0;
                    for (int i = 0; i < seasons.size(); i++) {
                        if (preSeason != null && seasons.get(i).id.equals(preSeason)) { pick = i; break; }
                        if (preSeason == null && nx != null && seasons.get(i).id.equals(nx.seasonId)) { pick = i; break; }
                        if (seasons.get(pick).episode == 0 && seasons.get(i).episode > 0) pick = i;
                    }
                    buildSeasons();
                    if (!seasons.isEmpty()) showSeason(pick);
                });
            }
        }, () -> failSection(null, 0, () -> loadSeries(it)));
    }

    /** A series has no streams of its own: HD/audio badges come from an episode. */
    private void badgesOfEpisode(String epId) {
        if (badges.getChildCount() > 0) return;
        io.execute(() -> {
            try {
                JSONObject e0 = new JSONObject(jf.detail(epId)).getJSONArray("Items").getJSONObject(0);
                ui.post(() -> { if (!destroyed) buildBadges(item, e0); });
            } catch (Exception ignored) {}
        });
    }

    private void buildSeasons() {
        LinearLayout sec = section(null, 0);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(OVER_SCROLL_NEVER);
        chips = new LinearLayout(a);
        chips.setPadding(d(P.EDGE), 0, d(P.EDGE), 0);
        hs.addView(chips, new FrameLayout.LayoutParams(-2, -2));
        sec.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        for (int i = 0; i < seasons.size(); i++) {
            final int idx = i;
            Jf.Item s = seasons.get(i);
            TextView t = Ui.text(a, s.episode == 0 ? "Extras" : "Staffel " + s.episode, P.T_META, 0xFFFFFFFF, Ui.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(d(16), 0, d(16), 0);
            PhoneRows.tap(t, () -> showSeason(idx), () -> seasonMenu(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, d(P.CTRL));
            lp.rightMargin = d(P.S1);
            chips.addView(t, lp);
        }
        TextView more = Ui.text(a, "\u00b7\u00b7\u00b7", P.T_META, 0xBFFFFFFF, Ui.BOLD); // visible way to the season actions (long press still works)
        more.setGravity(Gravity.CENTER);
        more.setPadding(d(16), 0, d(16), 0);
        more.setBackground(Ui.box(0xFF1C1C1E, P.CTRL / 2f, 0xFF2A2A2C, Math.max(1, d(1))));
        more.setContentDescription("Staffel-Aktionen");
        PhoneRows.tap(more, () -> seasonMenu(season), null);
        chips.addView(more, new LinearLayout.LayoutParams(-2, d(P.CTRL)));
        epBox = new LinearLayout(a);
        epBox.setOrientation(LinearLayout.VERTICAL);
        epBox.setPadding(d(P.EDGE - 8), d(P.S2), d(P.EDGE - 8), 0);
        sec.addView(epBox, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Long press on a season chip: mark the whole season watched / unwatched (the server flags every episode). */
    private void seasonMenu(int idx) {
        if (idx >= seasons.size()) return;
        Jf.Item s = seasons.get(idx);
        boolean want = !s.isPlayed;
        String name = s.episode == 0 ? "Extras" : "Staffel " + s.episode;
        List<Overlays.Row> rows = new ArrayList<>();
        rows.add(new Overlays.Row(name + (want ? " als gesehen markieren" : " als ungesehen markieren"), null, () -> {
            List<Overlays.Row> ask = new ArrayList<>();
            ask.add(new Overlays.Row(want ? "Alle Folgen als gesehen markieren" : "Alle Folgen als ungesehen markieren", null, () -> io.execute(() -> {
                try {
                    jf.setPlayed(s.id, want);
                    ui.post(() -> {
                        if (destroyed) return;
                        s.isPlayed = want;
                        showSeason(season);
                        refresh();
                    });
                } catch (Exception e) { ui.post(() -> PhoneTrackMenu.say(a, "Gesehen konnte nicht gespeichert werden.")); }
            })));
            ask.add(new Overlays.Row("Abbrechen", null, null));
            a.showOverlay(PhoneRows.sheet(a, name + ": alle Folgen ändern?", ask));
        }));
        rows.add(new Overlays.Row("Download: " + name, null, () -> io.execute(() -> {
            try {
                List<Jf.Item> eps = Jf.parse(jf.episodes(item.id, s.id));
                List<DownloadLogic.Entry> es = new ArrayList<>();
                for (Jf.Item e : eps) es.add(Downloads.of(e));
                ui.post(() -> { if (!destroyed) DlButton.tap(a, name, es); });
            } catch (Exception ignored) { ui.post(() -> PhoneTrackMenu.say(a, "Keine Verbindung zum Server.")); }
        })));
        a.showOverlay(PhoneRows.sheet(a, name, rows));
    }

    private void paintChips() {
        for (int i = 0; chips != null && i < chips.getChildCount(); i++) {
            TextView t = (TextView) chips.getChildAt(i);
            boolean on = i == season;
            t.setBackground(on ? Ui.box(0xFFFFFFFF, P.CTRL / 2f, 0, 0) : Ui.box(0xFF1C1C1E, P.CTRL / 2f, 0xFF2A2A2C, Math.max(1, d(1))));
            t.setTextColor(on ? 0xFF000000 : 0xBFFFFFFF);
        }
    }

    private void showSeason(int i) {
        season = i;
        paintChips();
        loadEpisodes(item.id, seasons.get(i).id, null);
    }

    /** Episodes of a season; `exceptId` = the episode page's own episode (not listed, the block is called "Weitere Folgen"). */
    private void loadEpisodes(String seriesId, String seasonId, String exceptId) {
        final int want = season;
        tryIo(() -> {
            List<Jf.Item> list = Jf.parse(jf.episodes(seriesId, seasonId));
            ui.post(() -> { if (!destroyed && (exceptId != null || want == season)) { gone = new ArrayList<>(); showEpisodes(list, exceptId); } });
            List<Jf.Item> miss;
            try { miss = jf.missingEpisodes(seriesId, seasonId, list); } catch (Exception e) { return; } // only an extra
            if (!miss.isEmpty()) ui.post(() -> { if (!destroyed && lastList == list) { gone = miss; addMissing(); } });
        }, () -> {
            if (epBox != null && (exceptId != null || want == season)) failBox(epBox, () -> loadEpisodes(seriesId, seasonId, exceptId));
            else if (epBox == null) failSection("Weitere Folgen", 0, () -> loadEpisodes(seriesId, seasonId, exceptId));
        });
    }

    private List<Jf.Item> gone = new ArrayList<>(); // aired episodes without a file, only shown

    /** Pale lines "Folge 7 fehlt" between the episodes: nothing to tap. */
    private void addMissing() {
        for (int i = 0; i < gone.size(); i++) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(d(P.S1), d(P.S1), d(P.S1), d(P.S1));
            row.setAlpha(.45f);
            View box = new View(a);
            box.setBackground(Ui.box(0, 8, 0x66FFFFFF, Math.max(1, d(1))));
            row.addView(box, new LinearLayout.LayoutParams(d(132), d(40)));
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
            tl.leftMargin = d(12);
            row.addView(Ui.text(a, "Folge " + gone.get(i).episode + " fehlt", P.T_BODY, Ui.TEXT, Ui.REGULAR), tl);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = d(4);
            epBox.addView(row, Math.min(epBox.getChildCount(), Jf.missingAt(lastList, lastExcept, gone.get(i)) + i), lp);
        }
    }

    private void showEpisodes(List<Jf.Item> list, String exceptId) {
        if (epBox == null) { // episode page
            LinearLayout sec = section("Weitere Folgen", 0);
            epBox = new LinearLayout(a);
            epBox.setOrientation(LinearLayout.VERTICAL);
            epBox.setPadding(d(P.EDGE - 8), d(P.S2), d(P.EDGE - 8), 0);
            sec.addView(epBox, new LinearLayout.LayoutParams(-1, -2));
        }
        lastList = list;
        lastExcept = exceptId;
        pics.removeAll(epPics);
        epPics.clear();
        epBox.removeAllViews();
        if (list.isEmpty()) return;
        boolean series = "Series".equals(item.type);
        if (series && nextEp == null) { // nothing started yet: the first episode of the shown season is what the button plays
            nextEp = list.get(0);
            playText.setText("Abspielen \u00b7 " + nextEp.episodeLabel(" "));
            badgesOfEpisode(nextEp.id);
        }
        for (Jf.Item e : list) {
            if (e.id.equals(exceptId)) continue;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = d(4);
            epBox.addView(episodeRow(e, series && nextEp != null && e.id.equals(nextEp.id), series), lp);
        }
        addMissing(); // drawn again (a hidden text was revealed)
        windowSoon();
    }

    private View episodeRow(Jf.Item e, boolean running, boolean playIt) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(d(P.S1), d(P.S1), d(P.S1), d(P.S1));
        if (running) row.setBackground(Ui.box(Ui.CARD, P.R_CARD, 0, 0));
        int tw = d(132), th = d(74);
        FrameLayout tb = new FrameLayout(a);
        RoundImage img = new RoundImage(a, d(8));
        tb.addView(img, new FrameLayout.LayoutParams(-1, -1));
        boolean hide = hidden(e);
        if (hide) { // blurred still from the BlurHash: not in `pics`, so the picture window never loads the real one
            Bitmap bl = Img.blur(e.blur("Primary", e.primaryTag));
            if (bl != null) img.set(bl, false);
        } else {
            Img.later(img, Jf.still(e, 360));
            pics.add(img);
            epPics.add(img);
        }
        float frac = e.runTicks > 0 && e.posTicks > 0 ? Math.min(1f, e.posTicks / (float) e.runTicks) : 0f;
        if (frac > 0.005f) {
            int w = tw - d(12);
            View track = new View(a);
            track.setBackground(Ui.box(0x40FFFFFF, 2, 0, 0));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(w, d(3), Gravity.BOTTOM | Gravity.START);
            tl.leftMargin = d(6);
            tl.bottomMargin = d(5);
            tb.addView(track, tl);
            View fill = new View(a);
            fill.setBackground(Ui.box(0xFFFFFFFF, 2, 0, 0));
            FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(Math.max(d(3), Math.round(w * frac)), d(3), Gravity.BOTTOM | Gravity.START);
            fl.leftMargin = d(6);
            fl.bottomMargin = d(5);
            tb.addView(fill, fl);
        } else if (e.isPlayed) tb.addView(Cards.seen(a));
        row.addView(tb, new LinearLayout.LayoutParams(tw, th));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = Ui.text(a, (e.episode > 0 ? e.episode + ". " : "") + e.name, P.T_BODY, Ui.TEXT, Ui.BOLD);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name, new LinearLayout.LayoutParams(-1, -2));
        long min = e.runTicks / 600_000_000L;
        String rest = Cards.remaining(e);
        if (rest != null || min > 0) {
            TextView small = Ui.text(a, rest != null ? rest : min + " Min.", P.T_CAPTION, Ui.INK3, Ui.REGULAR);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
            sl.topMargin = d(2);
            col.addView(small, sl);
        }
        if (e.overview != null && !e.overview.isEmpty()) {
            TextView p = Ui.text(a, hide ? HIDDEN_TEXT : e.overview.replace('\n', ' '), P.T_CAPTION, hide ? Ui.INK3 : 0xFFB0B0B0, Ui.REGULAR);
            if (hide) {
                p.setTypeface(Typeface.defaultFromStyle(Typeface.ITALIC));
                PhoneRows.tap(p, () -> { revealed.add(e.id); if (lastList != null && !destroyed) showEpisodes(lastList, lastExcept); }, null);
            }
            p.setMaxLines(2);
            p.setEllipsize(TextUtils.TruncateAt.END);
            p.setLineSpacing(0, 1.3f);
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
            pl.topMargin = d(4);
            col.addView(p, pl);
        }
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
        cl.leftMargin = d(12);
        row.addView(col, cl);
        DlButton edl = DlButton.button(a, 20); // per episode: arrow / ring / check
        edl.setContentDescription("Herunterladen");
        edl.bindOne(e.id);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(d(36), d(36));
        el.leftMargin = d(4);
        row.addView(edl, el);
        PhoneLogin.tap(edl, () -> DlButton.tap(a, e.name, java.util.Collections.singletonList(Downloads.of(e))));
        PhoneLogin.tap(row, playIt ? () -> ThemeMusic.watch(a, e.id, e.posTicks) : () -> a.openDetail(e.id));
        return row;
    }

    // ------------------------------------------------------------------ state after playing

    /** Back from the player: resume position, watched flag and "next episode" may have changed. */
    private void refresh() {
        io.execute(() -> {
            try {
                Jf.Item it = Jf.item(new JSONObject(jf.detail(id)).getJSONArray("Items").getJSONObject(0));
                Jf.Item next = null;
                if ("Series".equals(it.type)) { List<Jf.Item> n = Jf.parse(jf.nextUp(id)); if (!n.isEmpty()) next = n.get(0); }
                final Jf.Item nx = next;
                ui.post(() -> {
                    if (destroyed || item == null) return;
                    item.posTicks = it.posTicks;
                    item.isPlayed = it.isPlayed;
                    item.isFav = it.isFav;
                    paintFlag(heartIcon, item.isFav);
                    paintFlag(checkIcon, item.isPlayed);
                    if ("Series".equals(item.type)) {
                        if (nx != null) { nextEp = nx; playText.setText((nx.posTicks > 0 ? "Fortsetzen \u00b7 " : "Abspielen \u00b7 ") + nx.episodeLabel(" ")); }
                        if (season >= 0 && season < seasons.size()) loadEpisodes(item.id, seasons.get(season).id, null); // progress / watched marks of the rows (PH-46)
                    } else if (playText != null) {
                        playText.setText(item.posTicks > 0 ? "Fortsetzen" : "Abspielen");
                    }
                    showProgress(item);
                    updateRestart();
                });
            } catch (Exception ignored) {}
        });
    }

    // ------------------------------------------------------------------ lifecycle

    private final Runnable windowRun = this::runWindow;
    private void runWindow() { Windowing.run(pics, page); }
    private void windowSoon() { ui.removeCallbacks(windowRun); ui.post(windowRun); }

    @Override void trim() { for (RoundImage p : pics) p.release(); }
    private boolean shown; // between resume() and pause()
    private TrailerBg trailer; // local trailer over the hero picture
    private void startTrailer() { if (item != null) trailer.start(ThemeLogic.key(item.id, item.seriesId), () -> shown && !destroyed); }
    private void startTheme() { if (item != null) ThemeMusic.play(getContext(), jf, item.id, item.seriesId); }
    @Override void pause() { Press.reset(); shown = false; trailer.stop(); ThemeMusic.leave(); }
    @Override void resume() {
        if (id.equals(ItemEdit.changed)) { // edited just now: a fresh page
            ItemEdit.changed = null;
            ui.post(() -> { a.back(); a.openDetail(id); });
            return;
        }
        shown = true;
        poster.animate().cancel();
        poster.setAlpha(1f); // a trailer may have been cut off by the page above
        if (loaded) { startTheme(); startTrailer(); }
        windowSoon();
        if (loaded && wasResumed) refresh();
        if (wasResumed) SmartDownloads.sync(a, false); // back from playback: an episode may be watched now
        wasResumed = true;
    }
    @Override void destroy() { destroyed = true; trailer.stop(); ui.removeCallbacksAndMessages(null); io.shutdownNow(); }

    @Override boolean handleKey(KeyEvent e) { return false; }
}
