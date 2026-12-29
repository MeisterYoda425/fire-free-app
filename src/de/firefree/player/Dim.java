package de.firefree.player;

/** The one size system of the app. All values are dp before Ui.dp() (which applies density and Ui.SCALE). */
final class Dim {
    private Dim() {}

    // controls
    static final int CTRL = 36;      // tabs, round buttons, chips, segment, dropdown pills
    static final int FIELD = 44;     // search field
    static final int CTA = 44;       // main button (Abspielen)
    static final int ICON = 18;      // icon inside a CTRL
    static final int ICON_CTA = 20;  // icon inside a CTA

    // spacing grid
    static final int S1 = 8, S2 = 16, S3 = 24, S4 = 48;
    static final int EDGE = 48;      // page edge left and right
    static final int GAP = 16;       // between cards
    static final int ROW_TITLE_GAP = 8; // row title to cards
    static final int ROW_GAP = 24;   // row to row

    // header: bar (CTRL + 12) starts S2-2 below the top; HEADER is the container height, BAR_BOTTOM where the bar ends
    static final int BAR_TOP = S3, // overscan-safe: about 25 real dp from the top at SCALE 1.06
            BAR = CTRL + S1 + 4, BAR_BOTTOM = BAR_TOP + BAR, HEADER = BAR_BOTTOM + S1;

    // cards: only these three. At 1080p about 6.5 posters or 4.5 wide cards per screen width (calmer, Apple-TV-like)
    static final int POSTER_W = 108, POSTER_H = 162;   // 2:3
    static final int WIDE_W = 176, WIDE_H = 99;        // 16:9
    static final int SQUARE = 150;                     // music
    static final int COVER_PAGE = 196;                 // album and playlist page
    static final int COL_ALBUM = 230, COL_QUALITY = 104, COL_TIME = 56; // columns of the song table

    // radii (a pill is height / 2)
    static final int R_CARD = 10, R_PANEL = 14;

    // type (dp as text size)
    static final int T_PAGE = 30, T_ROW = 20, T_BODY = 14, T_META = 13, T_CAPTION = 13, T_TAG = 12, T_TAB = 14; // T_TAG: text inside small boxes (age rating, badges)
    /** Quiet second lines on the TV: lighter than Ui.INK3 of the phone, readable from the sofa (6:1 on a card). */
    static final int INK3 = 0xFF9A9AA4;

    // focus
    static final float FOCUS_SCALE = 1.05f;
    static final int RING = 2;

    // hairline / ring
    static final int HAIR = 1;

    // radii not tied to a card or panel
    static final int R_TAG = 4, R_SMALL = 8, R_BAR = 2;

    // named sizes
    static final int HERO_TEXT_W = 432, LOGO_W = 360, LOGO_H = 110, LOGO_MIN = 56;
    static final int PERSON = 90, BADGE = 20, SHUFFLE = 52, LOGIN_W = 420, PANEL_W = 240;
    static final int DOT = 5, DOT_BAR = 22, DOT_GAP = 6, DOTS_W = 140;

    // more type sizes
    static final int T_LEAD = 16, T_EPISODE = 26, T_HERO = 34, T_SERIES = 36, T_TITLE = 40, T_LOGIN = 44, T_DISPLAY = 72;

    /** Fine steps for details (offsets, paddings, thicknesses, layout anchors) that are not on the spacing grid; one value, one name. */
    static final int U3 = 3, U4 = 4, U5 = 5, U6 = 6, U7 = 7, U8 = 8, U10 = 10, U11 = 11, U12 = 12, U14 = 14, U16 = 16, U18 = 18, U20 = 20, U22 = 22, U24 = 24, U26 = 26, U28 = 28, U30 = 30, U31 = 31, U32 = 32, U35 = 35, U36 = 36, U38 = 38, U40 = 40, U44 = 44, U60 = 60, U62 = 62, U64 = 64, U84 = 84, U88 = 88, U100 = 100, U106 = 106, U110 = 110, U143 = 143, U148 = 148, U166 = 166, U180 = 180, U200 = 200, U204 = 204, U240 = 240, U280 = 280, U400 = 400;

    // ---- music and player screens (appended)
    /** Half steps of the spacing grid: 2, 4 and 12 (between S1 and S2). */
    static final int NUDGE = 2, S0 = 4, S1H = 12;
    /** Mini player height, and the room a music page keeps free at its bottom so the last row clears it. */
    static final int MINI_H = 56, MINI_CLEAR = MINI_H + S1 + S4;
    /** Title and artist line under a square card. */
    static final int CAPTION_H = 44;
    /** Cover on "Läuft gerade"; big outlined rank number of the Top 10 row; letter strip (A-Z) width; popup menu max height. */
    static final int NOW_COVER = 240, RANK_TEXT = 176, AZ_W = 24, MENU_MAX_H = 300;
    /** Player OSD: shade heights, side panel and its list height, time label widths, timeline bar height, volume slider (1 dp per percent). */
    static final int OSD_SHADE_TOP = 140, OSD_SHADE_BOTTOM = 240, OSD_PANEL_W = 320, OSD_LIST_H = 330, OSD_TIME_W = 52, OSD_END_W = 180, OSD_BAR_H = 20, OSD_SLIDER = 100;

    /** Columns of a card grid between the page edges. */
    static int cols(int cardW) { return Math.max(1, Math.round((Ui.W - 2 * EDGE + GAP) / (float) (cardW + GAP))); }
    /** Width of the cards in it: about `cardW`, but the row ends exactly at the right edge. */
    static float fit(int cardW) { int n = cols(cardW); return (Ui.W - 2 * EDGE - (n - 1) * GAP) / (float) n; }
}
