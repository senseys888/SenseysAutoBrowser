package com.app45.senseysbrowser

import android.webkit.WebSettings
import com.google.android.apps.auto.sdk.CarActivity
import com.google.android.apps.auto.sdk.CarActivityService

/**
 * Android Auto Projection bağlantısını karşılayan ve CarBrowserActivity'yi başlatan servis.
 * Araç hareket ettiğinde (Drive modu), gece/gündüz geçişinde veya ekran/klavye yapılandırması
 * değiştiğinde servisin ve CarBrowserActivity'nin sıfırlanmaması için tüm yapılandırma
 * bayraklarını (0xFFFF) üstlenir.
 */
class CarBrowserService : CarActivityService() {
    override fun onCreate() {
        super.onCreate()
        // Araç bağlantısı kurulduğu anda Chromium WebView motorunu arka planda önceden ısıt;
        // böylece kullanıcı uygulamayı açtığında soğuk başlangıç (cold-start) gecikmesi yaşanmaz.
        Thread {
            try {
                WebSettings.getDefaultUserAgent(applicationContext)
            } catch (_: Throwable) {
            }
        }.start()
        WelcomeVoiceManager.onProjectionServiceCreated(this)
    }

    override fun onDestroy() {
        WelcomeVoiceManager.onProjectionServiceDestroyed(this)
        super.onDestroy()
    }

    override fun getCarActivity(): Class<out CarActivity> {
        return CarBrowserActivity::class.java
    }

    override fun getHandledConfigChanges(): Int {
        return 0xFFFF
    }
}
