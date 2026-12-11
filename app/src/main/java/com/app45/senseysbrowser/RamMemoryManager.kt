package com.app45.senseysbrowser

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.webkit.WebView
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 2 GB ve düşük RAM'li araç multimedya üniteleri (Android Head Unit / AAOS / Telefon) için
 * canlı sistem belleği izleme, tek dokunuşla önbellek & arka plan bellek rahatlatma ve
 * otomatik onTrimMemory koruma yöneticisi.
 */
object RamMemoryManager {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val cleanExecutor = Executors.newSingleThreadExecutor()
    private val isCleaning = AtomicBoolean(false)

    data class RamSnapshot(
        val totalMb: Long,
        val availMb: Long,
        val usedMb: Long,
        val usedPercent: Int,
        val lowMemory: Boolean,
        val isLowRamDevice: Boolean,
        val appHeapMb: Long,
        val statusLevel: String
    ) {
        val usedGbText: String
            get() = String.format(Locale.US, "%.1f", usedMb / 1024.0)

        val totalGbText: String
            get() = String.format(Locale.US, "%.1f", totalMb / 1024.0)

        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("totalMb", totalMb)
                put("availMb", availMb)
                put("usedMb", usedMb)
                put("usedPercent", usedPercent)
                put("usedGbText", usedGbText)
                put("totalGbText", totalGbText)
                put("lowMemory", lowMemory)
                put("isLowRamDevice", isLowRamDevice)
                put("appHeapMb", appHeapMb)
                put("statusLevel", statusLevel)
            }
        }
    }

    data class CleanResult(
        val before: RamSnapshot,
        val after: RamSnapshot,
        val freedSystemMb: Long,
        val freedAppAndCacheMb: Long,
        val effectiveFreedMb: Long,
        val trimmedBgAppsCount: Int
    ) {
        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("before", before.toJson())
                put("after", after.toJson())
                put("freedSystemMb", freedSystemMb)
                put("freedAppAndCacheMb", freedAppAndCacheMb)
                put("effectiveFreedMb", effectiveFreedMb)
                put("trimmedBgAppsCount", trimmedBgAppsCount)
            }
        }
    }

    fun getRamSnapshot(context: Context): RamSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        try {
            am?.getMemoryInfo(memInfo)
        } catch (_: Throwable) {
        }

        val totalMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(512L)
        val availMb = (memInfo.availMem / (1024L * 1024L)).coerceIn(0L, totalMb)
        val usedMb = (totalMb - availMb).coerceAtLeast(0L)
        val usedPercent = ((usedMb * 100L) / totalMb).toInt().coerceIn(1, 99)

        val runtime = Runtime.getRuntime()
        val javaUsedBytes = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
        val nativeUsedBytes = try {
            Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L)
        } catch (_: Throwable) {
            0L
        }
        val appHeapMb = ((javaUsedBytes + nativeUsedBytes) / (1024L * 1024L)).coerceAtLeast(1L)

        val isLowRamHw = try {
            (am?.isLowRamDevice == true) || totalMb <= 2600L
        } catch (_: Throwable) {
            totalMb <= 2600L
        }

        val isCritical = memInfo.lowMemory || usedPercent >= 85
        val statusLevel = when {
            isCritical -> "critical"
            usedPercent >= 72 -> "warn"
            else -> "good"
        }

        return RamSnapshot(
            totalMb = totalMb,
            availMb = availMb,
            usedMb = usedMb,
            usedPercent = usedPercent,
            lowMemory = memInfo.lowMemory,
            isLowRamDevice = isLowRamHw,
            appHeapMb = appHeapMb,
            statusLevel = statusLevel
        )
    }

    /**
     * Sistem RAM darboğazına girdiğinde (onTrimMemory / onLowMemory) aktif oynatımı bozmadan
     * uygulama içi önbellekleri ve WebView RAM önbelleğini sessizce boşaltır.
     */
    fun onSystemTrimMemory(context: Context, webView: WebView?, level: Int) {
        try {
            LocalMusicPlayerManager.trimMemoryCaches()
        } catch (_: Throwable) {
        }

        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            mainHandler.post {
                try {
                    // false = yalnızca RAM üzerindeki çözülmüş görsel/script önbelleğini boşalt
                    webView?.clearCache(false)
                } catch (_: Throwable) {
                }
            }
            cleanExecutor.execute {
                try {
                    System.gc()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Kullanıcı üst bardaki veya ana ekrandaki "RAM & Önbellek Temizle" butonuna dokunduğunda
     * WebView önbelleğini, uygulama içi kapak/ikon belleklerini, geçici önbellek dosyalarını
     * ve arka planda uyuyan gereksiz 3. parti süreçleri güvenli şekilde temizler.
     */
    fun boostAndCleanMemory(
        context: Context,
        webView: WebView?,
        clearDiskCache: Boolean = true,
        onComplete: ((CleanResult) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext ?: context
        if (!isCleaning.compareAndSet(false, true)) {
            val snap = getRamSnapshot(appCtx)
            onComplete?.invoke(
                CleanResult(
                    before = snap,
                    after = snap,
                    freedSystemMb = 0L,
                    freedAppAndCacheMb = 0L,
                    effectiveFreedMb = 0L,
                    trimmedBgAppsCount = 0
                )
            )
            return
        }

        val beforeSnap = getRamSnapshot(appCtx)
        val beforeAppHeapBytes = measureCurrentAppHeapBytes()

        // 1. Ana iş parçacığında WebView RAM + Disk önbelleği ve pasif DOM/geçmiş temizliği
        mainHandler.post {
            try {
                webView?.clearCache(clearDiskCache)
                webView?.clearFormData()
                val curUrl = webView?.url.orEmpty()
                if (curUrl.isBlank() || curUrl.startsWith(BrowserController.HOME_BASE_URL)) {
                    // Ana ekrandayken geri-ileri geçmişinde (BFCache) tutulan ağır YouTube/Web sayfalarını serbest bırak
                    webView?.clearHistory()
                }
                // Aktif çalan video/ses elementlerine dokunmadan yalnızca kopuk medya tamponlarını serbest bırak
                webView?.evaluateJavascript(
                    """
                    (function() {
                        try {
                            var els = document.querySelectorAll('video, audio');
                            for (var i = 0; i < els.length; i++) {
                                var m = els[i];
                                if (m.paused && m.ended && m.currentTime > 0) {
                                    m.preload = 'none';
                                }
                            }
                            if (typeof window.gc === 'function') { window.gc(); }
                        } catch (e) {}
                    })();
                    """.trimIndent(),
                    null
                )
            } catch (_: Throwable) {
            }
        }

        // 2. Arka plan iş parçacığında bellek önbellekleri, geçici dosyalar, arka plan süreçleri ve GC
        cleanExecutor.execute {
            var deletedCacheBytes = 0L
            var trimmedApps = 0
            try {
                val musicFreedBytes = LocalMusicPlayerManager.trimMemoryCaches()
                deletedCacheBytes += musicFreedBytes

                deletedCacheBytes += cleanSafeTempCacheDirs(appCtx)
                trimmedApps = trimSafeBackgroundPackages(appCtx)

                Runtime.getRuntime().gc()
                System.runFinalization()
                System.gc()

                try {
                    Thread.sleep(220L)
                } catch (_: InterruptedException) {
                }
            } catch (_: Throwable) {
            } finally {
                val afterSnap = getRamSnapshot(appCtx)
                val afterAppHeapBytes = measureCurrentAppHeapBytes()

                val freedSysMb = (afterSnap.availMb - beforeSnap.availMb).coerceAtLeast(0L)
                val freedHeapBytes = (beforeAppHeapBytes - afterAppHeapBytes).coerceAtLeast(0L)
                val freedAppCacheMb = ((freedHeapBytes + deletedCacheBytes) / (1024L * 1024L)).coerceAtLeast(0L)
                val effectiveFreed = maxOf(freedSysMb, freedAppCacheMb)

                isCleaning.set(false)
                val result = CleanResult(
                    before = beforeSnap,
                    after = afterSnap,
                    freedSystemMb = freedSysMb,
                    freedAppAndCacheMb = freedAppCacheMb,
                    effectiveFreedMb = effectiveFreed,
                    trimmedBgAppsCount = trimmedApps
                )
                mainHandler.post {
                    onComplete?.invoke(result)
                }
            }
        }
    }

    private fun measureCurrentAppHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        val javaUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val nativeUsed = try {
            Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L)
        } catch (_: Throwable) {
            0L
        }
        return javaUsed + nativeUsed
    }

    /**
     * Aktif WebView/Chromium kilit dosyalarına dokunmadan uygulamanın kendi geçici önbellek
     * dosyalarını temizler.
     */
    private fun cleanSafeTempCacheDirs(context: Context): Long {
        var freedBytes = 0L
        val dirs = listOfNotNull(context.cacheDir, context.externalCacheDir)
        for (dir in dirs) {
            freedBytes += deleteSafeChildren(dir, isRootCacheDir = true)
        }
        return freedBytes
    }

    private fun deleteSafeChildren(dir: File?, isRootCacheDir: Boolean): Long {
        if (dir == null || !dir.exists() || !dir.isDirectory) return 0L
        val children = dir.listFiles() ?: return 0L
        var freed = 0L
        for (child in children) {
            val nameLower = child.name.lowercase(Locale.ROOT)
            // Aktif Chromium/WebView soket ve profil kilit klasörlerini atla (webView.clearCache zaten güvenli temizler)
            if (isRootCacheDir && (nameLower.contains("webview") || nameLower.contains("chromium") || nameLower.contains("crashpad"))) {
                continue
            }
            if (child.isDirectory) {
                freed += deleteSafeChildren(child, isRootCacheDir = false)
                try {
                    child.delete()
                } catch (_: Throwable) {
                }
            } else {
                val len = child.length().coerceAtLeast(0L)
                try {
                    if (child.delete()) {
                        freed += len
                    }
                } catch (_: Throwable) {
                }
            }
        }
        return freed
    }

    /**
     * 2 GB RAM'li araç multimedya ünitelerinde arka planda önbellekte (cached) bekleyen
     * üçüncü parti uygulamaların boşta tuttukları belleği serbest bırakır.
     * Sistem, araç MCU/CAN, navigasyon, harita, klavye, ses/TTS, Bluetooth, Android Auto ve Shizuku
     * süreçlerine kesinlikle dokunmaz.
     */
    private fun trimSafeBackgroundPackages(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0
        val pm = context.packageManager ?: return 0
        val myPkg = context.packageName

        val defaultLauncherPkg = try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            resolveInfo?.activityInfo?.packageName.orEmpty()
        } catch (_: Throwable) {
            ""
        }

        val defaultImePkg = try {
            val imeId = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
            imeId.substringBefore('/')
        } catch (_: Throwable) {
            ""
        }

        val protectedKeywords = listOf(
            "com.android.",
            "android",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.projection.gearhead",
            "com.google.android.tts",
            "com.google.android.webview",
            "com.google.android.inputmethod",
            "com.google.android.apps.maps",
            "com.waze",
            "yandex.navi",
            "yandex.maps",
            "moe.shizuku",
            "com.samsung.SMT",
            "launcher",
            "car",
            "auto",
            "mcu",
            "canbus",
            "bluetooth",
            "radio",
            "navi",
            "gps",
            "dsp",
            "audio",
            "inputmethod",
            "keyboard"
        )

        val apps = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        } catch (_: Throwable) {
            emptyList()
        }

        var count = 0
        for (app in apps) {
            val pkg = app.packageName ?: continue
            if (pkg == myPkg || pkg == defaultLauncherPkg || pkg == defaultImePkg) {
                continue
            }
            val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (isSystem) continue
            if ((app.flags and ApplicationInfo.FLAG_STOPPED) != 0) continue

            val lowPkg = pkg.lowercase(Locale.ROOT)
            if (protectedKeywords.any { kw -> lowPkg == kw || lowPkg.contains(kw) }) {
                continue
            }

            try {
                am.killBackgroundProcesses(pkg)
                count++
            } catch (_: Throwable) {
            }
        }
        return count
    }
}
