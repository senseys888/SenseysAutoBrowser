package com.app45.senseysbrowser

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

/**
 * Telefonda doğrudan kullanım, Renault OpenR Link (Android Automotive OS) üzerinde
 * doğrudan çalışma ve Android Auto & Shizuku kurulum kontrolü için Activity.
 * Araç hareket ettiğinde (onPause / onStop / onConfigurationChanged / onWindowFocusChanged)
 * medya oynatımının kesilmemesi için özel yaşam döngüsü koruması içerir.
 */
class MainActivity : Activity() {

    private var browserController: BrowserController? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isImmersiveVideoFullscreen: Boolean = false

    fun setSystemImmersiveFullscreen(fullscreen: Boolean) {
        isImmersiveVideoFullscreen = fullscreen
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val lp = window.attributes
                val desiredMode = if (fullscreen) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
                if (lp.layoutInDisplayCutoutMode != desiredMode) {
                    lp.layoutInDisplayCutoutMode = desiredMode
                    window.attributes = lp
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(!fullscreen)
                val controller = window.insetsController
                if (controller != null) {
                    if (fullscreen) {
                        controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                        controller.systemBarsBehavior =
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    } else {
                        controller.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (fullscreen) {
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                        View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                } else {
                    View.SYSTEM_UI_FLAG_VISIBLE
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        acquireWakeLock()

        val rootView = LayoutInflater.from(this).inflate(R.layout.activity_browser, null)
        setContentView(rootView)

        browserController = BrowserController(rootView = rootView)

        // İlk ekran çizimini bekletmemek için arka plan servis, Shizuku, izin ve karşılama kontrollerini ilk kareden sonraya ertele
        rootView.postDelayed({
            if (!isFinishing && !isDestroyed) {
                AndroidAutoManager.tryRequestShizukuBinderFromManager(this)
                AndroidAutoManager.ensureDrivingMediaSessionActive(this)
                AndroidAutoManager.ensureRecordAudioPermission(this) { _ ->
                    if (WelcomeVoiceManager.hasAnyWeatherAddonEnabled(this) &&
                        SmartWeatherHelper.getLocationMode(this) == SmartWeatherHelper.LOC_MODE_AUTO &&
                        !SmartWeatherHelper.hasLocationPermission(this)
                    ) {
                        SmartWeatherHelper.requestLocationPermission(this)
                    } else {
                        SmartWeatherHelper.refreshWeatherAsync(this)
                    }
                }
                WelcomeVoiceManager.onMainActivityStarted(this)
            }
        }, 700L)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4519) {
            SmartWeatherHelper.refreshWeatherAsync(this, force = true) {
                runOnUiThread {
                    browserController?.onLocationOrWeatherUpdated()
                }
            }
        }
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

    override fun onResume() {
        super.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        acquireWakeLock()
        browserController?.onResume()
        window.decorView.postDelayed({
            if (!isFinishing && !isDestroyed) {
                AndroidAutoManager.tryRequestShizukuBinderFromManager(this)
                AndroidAutoManager.ensureDrivingMediaSessionActive(this)
                WelcomeVoiceManager.onMainActivityStarted(this)
            }
        }, 500L)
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
        if (hasFocus && isImmersiveVideoFullscreen) {
            setSystemImmersiveFullscreen(true)
        }
        // Pencere odağı sürüş uyarısı veya araç arayüzü nedeniyle değişse bile oynatımı sürdür
        browserController?.onResume()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Araç hareket moduna (Drive) geçtiğinde oluşan yapılandırma değişikliklerinde Activity'yi sıfırlama
        browserController?.onResume()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        browserController?.onTrimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        browserController?.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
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
        WelcomeVoiceManager.onMainActivityDestroyed(this)
        browserController?.onDestroy()
        browserController = null
        super.onDestroy()
    }
}
