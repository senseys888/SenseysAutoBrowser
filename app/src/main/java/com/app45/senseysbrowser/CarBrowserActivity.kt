package com.app45.senseysbrowser

import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.WindowManager
import com.google.android.apps.auto.sdk.CarActivity

/**
 * Android Auto araç ekranında (Projection) çalışan CarActivity sınıfı.
 * MainActivity ile aynı activity_browser.xml arayüzünü ve BrowserController'ı paylaşır.
 * Araç hareket ettiğinde (Park -> Drive geçişi) oynatımın ve etkileşimin kesilmemesi için
 * setIgnoreConfigChanges(0xFFFF), MediaSession koruyucusu ve yaşam döngüsü kalkanı içerir.
 */
class CarBrowserActivity : CarActivity() {

    private var browserController: BrowserController? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isHostDestroyed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isHostDestroyed = false

        // Araç hareket ettiğinde veya hız/gece-gündüz/klavye durumu değiştiğinde
        // Android Auto'nun CarBrowserActivity'yi yeniden başlatmasını engelle
        try {
            setIgnoreConfigChanges(0xFFFF)
        } catch (_: Exception) {
        }

        try {
            c()?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Exception) {
        }

        applyAndroidAutoUiSettings()

        // CarActivity projeksiyon el sıkışması (onCreate -> onStart -> onResume) sırasında
        // gerçek görünüm ağacını senkron bağla; arka plan medya/sesli karşılama işlerini ilk kare sonrasına ertele.
        val rootView = LayoutInflater.from(this).inflate(R.layout.activity_browser, null)
        setContentView(rootView)

        browserController = BrowserController(
            rootView = rootView,
            onRequestMirrorPermission = { MirrorPermissionActivity.launchOnPhoneDisplay(this, null) }
        )

        mainHandler.postDelayed({
            if (!isHostDestroyed) {
                AndroidAutoManager.ensureDrivingMediaSessionActive(this)
                WelcomeVoiceManager.onCarConnectedOrOpened(this, source = "car_activity_create")
            }
        }, 350L)
    }

    private fun applyAndroidAutoUiSettings() {
        try {
            val statusBar = carUiController?.statusBarController
            statusBar?.hideTitle()
            carUiController?.menuController?.hideMenuButton()
            if (AndroidAutoManager.isFullscreenProjectionEnabled(this)) {
                statusBar?.hideAppHeader()
                statusBar?.hideMicButton()
                statusBar?.hideClock()
                statusBar?.hideBatteryLevel()
                statusBar?.hideConnectivityLevel()
                statusBar?.setAppBarAlpha(0f)
            }
        } catch (_: Exception) {
        }
    }

    override fun onStart() {
        super.onStart()
        if (browserController != null) {
            AndroidAutoManager.ensureDrivingMediaSessionActive(this)
            WelcomeVoiceManager.onCarConnectedOrOpened(this, source = "car_activity_start")
            browserController?.onResume()
        }
    }

    override fun onResume() {
        super.onResume()
        applyAndroidAutoUiSettings()
        if (browserController != null) {
            AndroidAutoManager.ensureDrivingMediaSessionActive(this)
            browserController?.onResume()
        }
    }

    override fun onPause() {
        RadioPlayerEngine.markActivityBackgroundTransition(this)
        LocalMusicPlayerManager.markActivityBackgroundTransition(this)
        if (AndroidAutoManager.isDriveBypassEnabled(this)) {
            // Araç hareket halindeyken veya Android Auto ana ekranına (navigasyona) dönüldüğünde
            // gelen sürüş/arka plan duraklatma sinyallerini yoksay
            AndroidAutoManager.ensureDrivingMediaSessionActive(this)
            browserController?.onPause()
        } else {
            browserController?.onPause()
        }
        super.onPause()
    }

    override fun onStop() {
        RadioPlayerEngine.markActivityBackgroundTransition(this)
        LocalMusicPlayerManager.markActivityBackgroundTransition(this)
        if (AndroidAutoManager.isDriveBypassEnabled(this)) {
            AndroidAutoManager.ensureDrivingMediaSessionActive(this)
            browserController?.onPause()
        } else {
            browserController?.onPause()
        }
        super.onStop()
    }

    override fun onPowerStateChange(state: Int) {
        super.onPowerStateChange(state)
        if (AndroidAutoManager.isDriveBypassEnabled(this)) {
            browserController?.onResume()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean, isInTouchMode: Boolean) {
        super.onWindowFocusChanged(hasFocus, isInTouchMode)
        browserController?.onResume()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyAndroidAutoUiSettings()
        browserController?.onResume()
    }

    override fun onBackPressed() {
        if (browserController?.handleBackPress() == true) {
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        isHostDestroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        browserController?.onDestroy()
        browserController = null
        super.onDestroy()
    }
}
