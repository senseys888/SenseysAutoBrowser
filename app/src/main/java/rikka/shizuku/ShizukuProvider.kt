package rikka.shizuku

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.app45.senseysbrowser.AndroidAutoManager
import moe.shizuku.api.BinderContainer

/**
 * Shizuku (moe.shizuku.privileged.api) tarafından uygulama başlatıldığında
 * sendBinder çağrısı ile yetkili IBinder nesnesini teslim alan ContentProvider.
 */
class ShizukuProvider : ContentProvider() {

    companion object {
        const val METHOD_SEND_BINDER = "sendBinder"
        const val METHOD_GET_BINDER = "getBinder"
        const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
    }

    override fun onCreate(): Boolean {
        // ContentProvider.onCreate() sırasında ContentResolver çağrısı yapmak
        // ActivityThread provider kilidi nedeniyle uygulamayı başlangıçta kilitler (beyaz ekran / çökme).
        // Bu nedenle onCreate() yalnızca true döndürmelidir.
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (extras == null) return Bundle()
        val reply = Bundle()
        try {
            extras.classLoader = BinderContainer::class.java.classLoader
            when (method) {
                METHOD_SEND_BINDER -> {
                    @Suppress("DEPRECATION")
                    val container = extras.getParcelable<BinderContainer>(EXTRA_BINDER)
                    val binder = container?.binder
                    if (binder != null && binder.pingBinder()) {
                        context?.let { ctx ->
                            AndroidAutoManager.onShizukuBinderReceived(ctx.applicationContext, binder, extras)
                        }
                    }
                }
                METHOD_GET_BINDER -> {
                    val binder = AndroidAutoManager.getShizukuBinder()
                    if (binder != null && binder.pingBinder()) {
                        reply.putParcelable(EXTRA_BINDER, BinderContainer(binder))
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return reply
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
