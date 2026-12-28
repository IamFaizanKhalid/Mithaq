package com.iamfaizankhalid.mithaq.sdk;

import android.os.Parcel;
import android.os.Parcelable;

/** Small parcelable envelope for operations that return a status plus data. */
public final class MithaqResult implements Parcelable {
    public final int status;
    public final int handle;
    public final byte[] data;

    public MithaqResult(int status, int handle, byte[] data) {
        this.status = status;
        this.handle = handle;
        this.data = data;
    }

    private MithaqResult(Parcel in) {
        status = in.readInt();
        handle = in.readInt();
        data = in.createByteArray();
    }

    @Override
    public void writeToParcel(Parcel out, int flags) {
        out.writeInt(status);
        out.writeInt(handle);
        out.writeByteArray(data);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<MithaqResult> CREATOR = new Creator<MithaqResult>() {
        @Override
        public MithaqResult createFromParcel(Parcel in) {
            return new MithaqResult(in);
        }

        @Override
        public MithaqResult[] newArray(int size) {
            return new MithaqResult[size];
        }
    };
}
