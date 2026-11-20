package com.app45.senseysbrowser

import com.google.android.apps.auto.sdk.CarActivity
import com.google.android.apps.auto.sdk.CarActivityService

/**
 * Android Auto Projection bağlantısını karşılayan ve CarBrowserActivity'yi başlatan servis.
 * Araç hareket ettiğinde (Drive modu), gece/gündüz geçişinde veya ekran/klavye yapılandırması
 * değiştiğinde servisin ve CarBrowserActivity'nin sıfırlanmaması için tüm yapılandırma
 * bayraklarını (0xFFFF) üstlenir.
 */
class CarBrowserService : CarActivityService() {
    override fun getCarActivity(): Class<out CarActivity> {
        return CarBrowserActivity::class.java
    }

    override fun getHandledConfigChanges(): Int {
        return 0xFFFF
    }
}
