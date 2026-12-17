package android.support.v4.os;

import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

/**
 * Wire twin of androidx's compat ResultReceiver (same class name, same parcel: one binder), so the Android Auto search request can be
 * read without androidx. send() calls the client's IResultReceiver.send (oneway, first transaction). Used by AutoCompat only.
 */
public class ResultReceiver implements Parcelable {
    private final IBinder binder;

    protected ResultReceiver(IBinder b) { binder = b; }

    public void send(int code, Bundle data) {
        if (binder == null) return;
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken("android.support.v4.os.IResultReceiver");
            p.writeInt(code);
            if (data != null) { p.writeInt(1); data.writeToParcel(p, 0); } else p.writeInt(0);
            binder.transact(IBinder.FIRST_CALL_TRANSACTION, p, null, IBinder.FLAG_ONEWAY);
        } catch (Exception ignored) {
        } finally { p.recycle(); }
    }

    @Override public int describeContents() { return 0; }
    @Override public void writeToParcel(Parcel out, int flags) { out.writeStrongBinder(binder); }

    public static final Creator<ResultReceiver> CREATOR = new Creator<ResultReceiver>() {
        @Override public ResultReceiver createFromParcel(Parcel in) { return new ResultReceiver(in.readStrongBinder()); }
        @Override public ResultReceiver[] newArray(int n) { return new ResultReceiver[n]; }
    };
}
