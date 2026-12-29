package de.firefree.player;

import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;

/** One full-screen page on the back stack of MainActivity. */
abstract class Screen extends FrameLayout {
    Screen(Context c) { super(c); }

    /** Page transition (TV and phone): every page fades in over ENTER_MS when it is put on screen, drawn through one hardware layer. */
    static final int ENTER_MS = 200;

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getVisibility() != VISIBLE) return;
        setAlpha(0f);
        animate().alpha(1f).setDuration(ENTER_MS).setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f)).withLayer().start();
    }

    /** D-pad handling; true = consumed. Back is handled by MainActivity. */
    abstract boolean handleKey(KeyEvent e);
    void resume() {}
    void pause() {}
    void destroy() {}
    void trim() {}
    /** Called after the screen was shown again from the back stack: put the focus back where it was. */
    void restoreFocus() {}
    /** Called before another screen is stacked on top of this one: remember the focused view. */
    void rememberFocus() {}
    /** MENU on a focused item: opens its item menu. False = nothing focused that has one. */
    boolean menuOnFocus() { return false; }
}

/** What the screens can ask of the host (MainActivity). */
interface Nav {
    void openDetail(String itemId);
    void openGrid(Grid spec);
    void back();
    /** Back to the start screen and switch its tab. */
    void goTab(int tab);
    void logout();
    void showOverlay(Overlay o);
    void closeOverlay();
    void openSearch();
    /** The search with this text already typed in. */
    default void searchFor(String text) {}
    void addServer();
}

/** Query of a library grid ("Alle anzeigen"): server-side filter, or a fixed list of items. */
final class Grid {
    String title = "";
    String types = "Movie";       // Jellyfin IncludeItemTypes
    String parentId, personId, genre, tag;
    String staticJson;            // fixed item list (e.g. a row that is no library)
    String search;                // search term
    String sortBy = "DateCreated";
    boolean ascending;
    double minRating;
    int tab = -1;                  // header tab shown as active
    boolean video;                // music videos: 16:9 cards, 4 columns, shuffle button
    boolean resume, uhd;          // filters (Finder): only started, only 4K
    int decade;                   // 1990 = 1990 to 1999, 0 = all
    String audio;                 // language codes of a sound track, comma separated
    int fsk = RatingFilter.ALL;

    /** Own copy for a grid screen: it changes sort/filter while the user browses, which must not leak into the row's spec. */
    Grid copy() {
        Grid g = new Grid();
        g.title = title; g.types = types; g.parentId = parentId; g.personId = personId; g.genre = genre; g.tag = tag;
        g.staticJson = staticJson; g.search = search; g.sortBy = sortBy; g.ascending = ascending; g.minRating = minRating;
        g.tab = tab; g.video = video;
        g.resume = resume; g.uhd = uhd; g.decade = decade; g.audio = audio; g.fsk = fsk;
        return g;
    }
}

/** A panel above the screen (menus). Handles its own keys while shown. */
abstract class Overlay extends FrameLayout {
    Overlay(Context c) { super(c); }
    abstract boolean handleKey(KeyEvent e);
    /** Focus to take over when shown. */
    abstract View first();
}
