package de.firefree.player;

import android.media.browse.MediaBrowser;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.os.ResultReceiver;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The androidx MediaBrowserServiceCompat wire protocol (service version 2), answered by hand: Android Auto only offers its search
 * (keyboard and microphone) when the root carries this messenger. Once it does, Auto also browses through it, so subscriptions are
 * served here too (same tree as AutoService.onLoadChildren, with the page options applied). Constants match androidx
 * MediaBrowserProtocol; unknown messages are ignored, requests with a result receiver get an error.
 */
final class AutoCompat {
    static final String CLIENT_VERSION = "extra_client_version", SERVICE_VERSION = "extra_service_version", MESSENGER = "extra_messenger";
    private static final int ADD_SUB = 3, REMOVE_SUB = 4, GET_ITEM = 5, SEARCH = 8, CUSTOM = 9, ON_LOAD_CHILDREN = 3;

    private final BiConsumer<String, Consumer<List<MediaBrowser.MediaItem>>> children, search;
    private final Messenger messenger;

    AutoCompat(BiConsumer<String, Consumer<List<MediaBrowser.MediaItem>>> children, BiConsumer<String, Consumer<List<MediaBrowser.MediaItem>>> search) {
        this.children = children;
        this.search = search;
        messenger = new Messenger(new Handler(Looper.getMainLooper(), this::handle));
    }

    /** Adds the messenger to a root's extras when the client speaks the compat protocol. */
    void offer(Bundle hints, Bundle extras) {
        if (hints == null || hints.getInt(CLIENT_VERSION, 0) <= 0) return;
        extras.putInt(SERVICE_VERSION, 2);
        extras.putBinder(MESSENGER, messenger.getBinder());
        extras.putBoolean("android.media.browse.SEARCH_SUPPORTED", true);
    }

    private static final class Sub { String id; Bundle opts; Messenger to; }
    private final List<Sub> subs = new ArrayList<>(); // main thread

    /** Sends every open list again (the network is back). */
    void changed() { for (Sub s : new ArrayList<>(subs)) send(s); }

    private void send(Sub s) {
        children.accept(s.id, list -> {
            Message m = Message.obtain(null, ON_LOAD_CHILDREN, 2, 0);
            Bundle b = new Bundle();
            b.putString("data_media_item_id", s.id);
            if (s.opts != null) b.putBundle("data_options", s.opts);
            b.putParcelableArrayList("data_media_item_list", compat(page(list, s.opts)));
            m.setData(b);
            try { s.to.send(m); } catch (Exception e) { new Handler(Looper.getMainLooper()).post(() -> subs.remove(s)); } // that client is gone
        });
    }

    private boolean handle(Message msg) {
        try {
            Bundle d = msg.getData();
            d.setClassLoader(AutoCompat.class.getClassLoader());
            switch (msg.what) {
                case ADD_SUB: {
                    final Sub s = new Sub();
                    s.id = d.getString("data_media_item_id");
                    s.opts = d.getBundle("data_options");
                    s.to = msg.replyTo;
                    if (s.id == null || s.to == null) break;
                    drop(s.id, s.to);
                    subs.add(s);
                    send(s);
                    break;
                }
                case REMOVE_SUB: drop(d.getString("data_media_item_id"), msg.replyTo); break;
                case SEARCH: {
                    final ResultReceiver rr = d.getParcelable("data_result_receiver");
                    String q = d.getString("data_search_query");
                    if (rr == null) break;
                    if (q == null || q.trim().isEmpty()) { rr.send(-1, null); break; }
                    search.accept(q.trim(), list -> {
                        Bundle b = new Bundle();
                        b.putParcelableArray("search_results", compat(list).toArray(new MediaBrowserCompat.MediaItem[0])); // the client reads an array here (a list for subscriptions)
                        rr.send(0, b);
                    });
                    break;
                }
                case GET_ITEM: case CUSTOM: {
                    ResultReceiver rr = d.getParcelable("data_result_receiver");
                    if (rr != null) rr.send(-1, null); // not offered
                    break;
                }
                default: break; // (un)register callback messenger: nothing kept per client
            }
        } catch (Exception ignored) {}
        return true;
    }

    private void drop(String id, Messenger to) { subs.removeIf(s -> s.id.equals(id) && s.to.equals(to)); }

    private static ArrayList<MediaBrowserCompat.MediaItem> compat(List<MediaBrowser.MediaItem> l) {
        ArrayList<MediaBrowserCompat.MediaItem> out = new ArrayList<>();
        if (l != null) for (MediaBrowser.MediaItem it : l) out.add(new MediaBrowserCompat.MediaItem(it.getFlags(), it.getDescription()));
        return out;
    }

    /** androidx applyOptions: page / page size from the subscription options; none = the whole list. */
    static <T> List<T> page(List<T> l, Bundle o) {
        int p = o == null ? -1 : o.getInt(MediaBrowser.EXTRA_PAGE, -1), s = o == null ? -1 : o.getInt(MediaBrowser.EXTRA_PAGE_SIZE, -1);
        return slice(l, p, s);
    }

    static <T> List<T> slice(List<T> l, int p, int s) {
        if (p == -1 && s == -1) return l;
        int from = s * p;
        if (p < 0 || s < 1 || from >= l.size()) return new ArrayList<>();
        return new ArrayList<>(l.subList(from, Math.min(l.size(), from + s)));
    }

    public static void main(String[] a) {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < 25; i++) l.add(i);
        assert slice(l, -1, -1).size() == 25;
        assert slice(l, 0, 10).size() == 10 && slice(l, 0, 10).get(0) == 0;
        assert slice(l, 2, 10).size() == 5 && slice(l, 2, 10).get(0) == 20;
        assert slice(l, 3, 10).isEmpty() && slice(l, -2, 10).isEmpty() && slice(l, 0, 0).isEmpty();
        System.out.println("AutoCompat ok");
    }
}
