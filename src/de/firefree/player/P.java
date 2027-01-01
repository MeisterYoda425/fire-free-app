package de.firefree.player;

/**
 * Phone sizes in dp, taken from the phone frames of `player/vorschau/index.html` (375 x 812 screen) and
 * `handy-player-varianten.html`. Phone code uses these and Ui.dp() (Ui.SCALE is 1 on the phone), never Dim or Ui.W/H:
 * those are the TV's 960 x 540 layout.
 */
final class P {
    private P() {}

    // spacing
    static final int EDGE = 20, GAP = 12, S1 = 8, S2 = 16, S3 = 24, S4 = 32, BLOCK = GAP; // GAP, BLOCK: between cards and tiles that belong together; a new section starts S3 below
    // cards
    static final int WIDE_W = 176, WIDE_H = 99, POSTER_W = 112, POSTER_H = 168, SQUARE = 144;
    // radii (a pill or round button is height / 2): small tags, cards, panels/hero cards, sheets from the bottom, the tab bar
    static final int R_SMALL = 8, R_CARD = 12, R_PANEL = 16, R_SHEET = 22;
    /** Dim layer under a sheet or menu. */
    static final int SCRIM = 0x8C000000;
    // start hero
    static final int HERO_H = 470, HERO_LOGO_H = 56, HERO_LOGO_W = 250;
    // controls
    static final int CTRL = 36, CTA = 44, ICON = 20, TOP_GAP = 10, ROW_H = 52; // ROW_H: one line of a sheet / settings list // TOP_GAP: top bar sits this far under the status bar
    // bottom: pill tab bar + floating mini player above it
    static final int BAR_H = 56, BAR_SIDE = 12, MINI_H = 56, MINI_GAP = 8;
    // type
    static final int T_HERO = 26, T_PAGE = 28, T_ROW = 18, T_BODY = 14, T_META = 13, T_CAPTION = 12, T_TAB = 11, T_LEAD = 15;

    /** Height of the glass top bar under the status bar (logo, avatar, search): P.top + this. */
    static int topBar() { return P.top + Ui.dp(TOP_GAP + CTRL + TOP_GAP); }

    /** System bar insets in px, filled by PhoneActivity before the first screen is built. */
    static int top, bottom;

    /** Space a scrolling page needs at its end so its last row is not hidden under the bar (+ mini player). */
    static int pageEnd() { return bottom + Ui.dp(BAR_SIDE + BAR_H + MINI_GAP + MINI_H + S3); }
}
