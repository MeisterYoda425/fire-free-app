package android.support.v4.media;

import android.media.MediaDescription;
import android.os.Parcel;
import android.os.Parcelable;

/** Wire twin of androidx's MediaBrowserCompat.MediaItem (class name and parcel: flags, then the framework MediaDescription). */
public final class MediaBrowserCompat {
    private MediaBrowserCompat() {}

    // The client parcels its receivers under these subclass names; Parcel finds the inherited ResultReceiver.CREATOR.
    public static class SearchResultReceiver extends android.support.v4.os.ResultReceiver { SearchResultReceiver() { super(null); } }
    public static class ItemReceiver extends android.support.v4.os.ResultReceiver { ItemReceiver() { super(null); } }
    public static class CustomActionResultReceiver extends android.support.v4.os.ResultReceiver { CustomActionResultReceiver() { super(null); } }

    public static final class MediaItem implements Parcelable {
        final int flags;
        final MediaDescription desc;

        public MediaItem(int flags, MediaDescription desc) { this.flags = flags; this.desc = desc; }

        @Override public int describeContents() { return 0; }
        @Override public void writeToParcel(Parcel out, int f) { out.writeInt(flags); desc.writeToParcel(out, f); }

        public static final Creator<MediaItem> CREATOR = new Creator<MediaItem>() {
            @Override public MediaItem createFromParcel(Parcel in) { int fl = in.readInt(); return new MediaItem(fl, MediaDescription.CREATOR.createFromParcel(in)); }
            @Override public MediaItem[] newArray(int n) { return new MediaItem[n]; }
        };
    }
}
