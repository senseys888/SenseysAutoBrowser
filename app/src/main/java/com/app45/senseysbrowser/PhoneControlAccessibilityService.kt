package com.app45.senseysbrowser

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Araç ekranından (Android Auto veya kablosuz AAOS yansıtma) gelen dokunma, kaydırma,
 * uzun basma ve Geri / Ana Ekran / Son Uygulamalar komutlarını telefon üzerindeki
 * uygulamalara Root veya Shizuku gerektirmeden ileten Erişilebilirlik Servisi.
 */
class PhoneControlAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        private var activeInstance: PhoneControlAccessibilityService? = null

        fun isRunning(): Boolean = activeInstance != null

        fun isEnabledInSettings(context: Context): Boolean {
            if (activeInstance != null) return true
            return try {
                val expected = ComponentName(context, PhoneControlAccessibilityService::class.java)
                val enabledServices = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                enabledServices.split(':').any { entry ->
                    val cn = ComponentName.unflattenFromString(entry)
                    cn == expected
                }
            } catch (_: Exception) {
                false
            }
        }

        fun dispatchTap(x: Float, y: Float, durationMs: Long = 55L): Boolean {
            val service = activeInstance ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            return try {
                val safeX = x.coerceAtLeast(1f)
                val safeY = y.coerceAtLeast(1f)
                val path = Path().apply { moveTo(safeX, safeY) }
                val stroke = GestureDescription.StrokeDescription(
                    path,
                    0L,
                    durationMs.coerceIn(30L, 1200L)
                )
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                service.dispatchGesture(gesture, null, null)
            } catch (_: Exception) {
                false
            }
        }

        fun dispatchSwipe(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            durationMs: Long = 220L
        ): Boolean {
            val service = activeInstance ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            return try {
                val path = Path().apply {
                    moveTo(startX.coerceAtLeast(1f), startY.coerceAtLeast(1f))
                    lineTo(endX.coerceAtLeast(1f), endY.coerceAtLeast(1f))
                }
                val stroke = GestureDescription.StrokeDescription(
                    path,
                    0L,
                    durationMs.coerceIn(60L, 1500L)
                )
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                service.dispatchGesture(gesture, null, null)
            } catch (_: Exception) {
                false
            }
        }

        fun performBack(): Boolean {
            val service = activeInstance ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_BACK)
            } catch (_: Exception) {
                false
            }
        }

        fun performHome(): Boolean {
            val service = activeInstance ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_HOME)
            } catch (_: Exception) {
                false
            }
        }

        fun performRecents(): Boolean {
            val service = activeInstance ?: return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_RECENTS)
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Pencere içeriği okunmaz; yalnızca araçtan gelen dokunma hareketlerini iletir.
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }
}
