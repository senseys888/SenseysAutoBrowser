package moe.shizuku.api

import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable

/**
 * Shizuku sunucusunun (shizuku_server) ContentProvider üzerinden IBinder gönderirken
 * Bundle içerisine sardığı Parcelable sınıfı.
 * Paket ve sınıf adı (moe.shizuku.api.BinderContainer) Shizuku protokolü ile birebir aynı olmalıdır.
 */
class BinderContainer : Parcelable {
    @JvmField
    var binder: IBinder? = null

    constructor(binder: IBinder?) {
        this.binder = binder
    }

    protected constructor(parcel: Parcel) {
        this.binder = parcel.readStrongBinder()
    }

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeStrongBinder(binder)
    }

    override fun describeContents(): Int = 0

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<BinderContainer> = object : Parcelable.Creator<BinderContainer> {
            override fun createFromParcel(source: Parcel): BinderContainer {
                return BinderContainer(source)
            }

            override fun newArray(size: Int): Array<BinderContainer?> {
                return arrayOfNulls(size)
            }
        }
    }
}
