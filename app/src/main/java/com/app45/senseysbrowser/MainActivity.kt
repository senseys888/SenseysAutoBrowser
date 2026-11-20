package com.app45.senseysbrowser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.PowerManager
import android.view.LayoutInflater
import android.view.WindowManager

/**
 * Telefonda doğrudan kullanım, Renault OpenR Link (Android Automotive OS) üzerinde
 * doğrudan çalışma, Android Auto & Shizuku kurulum kontrolü ve MediaProjection (Ekran Yansıtma)
 * izni almak için Activity.
 * Araç hareket ettiğinde (onPause / onStop / onConfigurationChanged / onWindowFocusChanged)
 * medya oynatımının kesilmemesi için özel yaşam döngüsü koruması içerir.
 */
class MainActivity : Activity() {

    companion object {
        private const val REQUEST_CODE_MEDIA_PROJECTION = 4510
    }

    private var browserController: BrowserController? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        acquireWakeLock()

        val rootView = LayoutInflater.from(this).inflate(R.layout.activity_browser, null)
        setContentView(rootView)

        browserController = BrowserController(
            rootView = rootView,
            onRequestMirrorPermission = { requestMediaProjectionPermission() }
        )

        AndroidAutoManager.tryRequestShizukuBinderFromManager(this)
        AndroidAutoManager.ensureDrivingMediaSessionActive(this)
        AndroidAutoManager.ensureRecordAudioPermission(this)
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "SenseysAutoBrowser::MediaKeepAliveWakeLock"
                ).apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun requestMediaProjectionPermission() {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager ?: return
        @Suppress("DEPRECATION")
        startActivityForResult(mpManager.createScreenCaptureIntent(), REQUEST_CODE_MEDIA_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_MEDIA_PROJECTION && resultCode == RESULT_OK && data != null) {
            ScreenMirrorService.onPermissionGranted(this, resultCode, data)
            browserController?.startScreenMirroring()
        }
    }

    override fun onResume() {
        super.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        acquireWakeLock()
        AndroidAutoManager.tryRequestShizukuBinderFromManager(this)
        AndroidAutoManager.ensureDrivingMediaSessionActive(this)
        browserController?.onResume()
    }

    override fun onPause() {
        // Araç hareket ettiğinde veya park kamerası/sistem bildirimi açıldığında
        // medya oynatımını durdurma
        browserController?.onPause()
        super.onPause()
    }

    override fun onStop() {
        browserController?.onPause()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Pencere odağı sürüş uyarısı veya araç arayüzü nedeniyle değişse bile oynatımı sürdür
        browserController?.onResume()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Araç hareket moduna (Drive) geçtiğinde oluşan yapılandırma değişikliklerinde Activity'yi sıfırlama
        browserController?.onResume()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (browserController?.handleBackPress() == true) {
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        releaseWakeLock()
        browserController?.onDestroy()
        browserController = null
        super.onDestroy()
    }
}
