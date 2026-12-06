package com.app45.senseysbrowser

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Telefonda yüklü tüm başlatılabilir (Launcher) uygulamaları listeleyen, ikonlarını önbelleğe alan,
 * seçilen uygulamayı telefon ekranında başlatıp araç browser ekranına yansıtan, araç ekranındaki
 * dokunma / kaydırma / Geri / Ana Ekran hareketlerini telefona ileten ve sürüş boyunca telefonu
 * uyanık tutup isteğe bağlı ekran karartma (Cep Modu) uygulayan yönetici.
 */
object PhoneAppsManager {

    private const val PREFS_NAME = "senseys_phone_apps_prefs"
    private const val KEY_PINNED_PACKAGES = "pinned_app_packages"
    private const val KEY_RECENT_PACKAGES = "recent_app_packages"
    private const val KEY_POCKET_DIM_ENABLED = "pocket_dim_mode_enabled"
    private const val KEY_SAVED_BRIGHTNESS = "saved_orig_screen_brightness"
    private const val KEY_SAVED_BRIGHTNESS_MODE = "saved_orig_brightness_mode"
    private const val KEY_BRIGHTNESS_OVERRIDDEN = "is_brightness_currently_overridden"

    data class InstalledAppItem(
        val packageName: String,
        val label: String,
        val iconDataUri: String,
        val isPinned: Boolean,
        val isRecent: Boolean
    )

    private val iconCache = ConcurrentHashMap<String, String>()
    private val labelCache = ConcurrentHashMap<String, String>()
    private val inputExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mirrorSessionListeners = CopyOnWriteArraySet<(String?) -> Unit>()

    @Volatile
    private var keepAwakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var isMirrorAppSessionActive: Boolean = false

    @Volatile
    private var activeMirroredPackage: String? = null

    @Volatile
    private var shizukuStayOnApplied: Boolean = false

    fun addMirrorSessionListener(listener: (String?) -> Unit) {
        mirrorSessionListeners.add(listener)
    }

    fun removeMirrorSessionListener(listener: (String?) -> Unit) {
        mirrorSessionListeners.remove(listener)
    }

    private fun notifyMirrorAppStarted(pkg: String?) {
        mainHandler.post {
            for (l in mirrorSessionListeners) {
                l.invoke(pkg)
            }
        }
    }

    fun getActiveMirroredPackage(): String? = activeMirroredPackage

    fun getActiveMirroredAppLabel(context: Context): String {
        val pkg = activeMirroredPackage ?: return "Telefon Ekranı"
        labelCache[pkg]?.let { return it }
        return try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    // --- Yüklü Uygulamaları Listeleme, Favorileme ve Sesli Arama ---

    fun getPinnedPackages(context: Context): Set<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PINNED_PACKAGES, "") ?: ""
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toCollection(LinkedHashSet())
    }

    fun togglePinApp(context: Context, packageName: String): Boolean {
        val current = getPinnedPackages(context).toMutableSet()
        val nowPinned = if (current.contains(packageName)) {
            current.remove(packageName)
            false
        } else {
            current.add(packageName)
            true
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PINNED_PACKAGES, current.joinToString(","))
            .apply()
        return nowPinned
    }

    fun getRecentPackages(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RECENT_PACKAGES, "") ?: ""
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun recordRecentPackage(context: Context, packageName: String) {
        val updated = mutableListOf(packageName)
        for (p in getRecentPackages(context)) {
            if (p != packageName && updated.size < 10) {
                updated.add(p)
            }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECENT_PACKAGES, updated.joinToString(","))
            .apply()
    }

    fun queryInstalledLauncherApps(context: Context, includeIcons: Boolean = true): List<InstalledAppItem> {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val selfPkg = appCtx.packageName
        val pinnedSet = getPinnedPackages(appCtx)
        val recentsList = getRecentPackages(appCtx)
        val recentSet = recentsList.toSet()

        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolves = try {
            pm.queryIntentActivities(mainIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }

        val seenPackages = HashSet<String>()
        val items = ArrayList<InstalledAppItem>(resolves.size)
        val trCollator = java.text.Collator.getInstance(Locale.forLanguageTag("tr-TR"))

        for (ri in resolves) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == selfPkg || !seenPackages.add(pkg)) continue

            val label = try {
                ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
            } catch (_: Exception) {
                pkg
            }
            labelCache[pkg] = label

            val iconUri = if (includeIcons) {
                iconCache[pkg] ?: try {
                    val drawable = ri.loadIcon(pm)
                    encodeDrawableToDataUri(drawable).also { encoded ->
                        if (encoded.isNotEmpty()) {
                            iconCache[pkg] = encoded
                        }
                    }
                } catch (_: Exception) {
                    ""
                }
            } else {
                iconCache[pkg].orEmpty()
            }

            items.add(
                InstalledAppItem(
                    packageName = pkg,
                    label = label,
                    iconDataUri = iconUri,
                    isPinned = pinnedSet.contains(pkg),
                    isRecent = recentSet.contains(pkg)
                )
            )
        }

        items.sortWith { a, b ->
            when {
                a.isPinned != b.isPinned -> if (a.isPinned) -1 else 1
                else -> trCollator.compare(a.label, b.label)
            }
        }
        return items
    }

    fun buildAppsStateJson(context: Context): String {
        val appCtx = context.applicationContext
        restoreBrightnessIfCrashLeftover(appCtx)

        val apps = queryInstalledLauncherApps(appCtx, includeIcons = true)
        val recentOrder = getRecentPackages(appCtx)
        val arr = JSONArray()
        for (item in apps) {
            arr.put(
                JSONObject().apply {
                    put("pkg", item.packageName)
                    put("name", item.label)
                    put("icon", item.iconDataUri)
                    put("pinned", item.isPinned)
                    put("recentIdx", recentOrder.indexOf(item.packageName))
                }
            )
        }

        val shizukuDiag = AndroidAutoManager.inspectStatus(appCtx)
        val a11yActive = PhoneControlAccessibilityService.isRunning()
        val shizukuReady = shizukuDiag.isShizukuRunning && shizukuDiag.isShizukuPermissionGranted
        val touchReady = a11yActive || shizukuReady

        return JSONObject().apply {
            put("apps", arr)
            put("totalCount", apps.size)
            put("hasMirrorPermission", ScreenMirrorService.hasPermission())
            put("isCarHardware", ScreenMirrorService.isCarDevice(appCtx))
            put("isWirelessStreamReceiving", ScreenMirrorService.isPhoneStreamReceiving())
            put("touchReady", touchReady)
            put("a11yRunning", a11yActive)
            put("shizukuReady", shizukuReady)
            put("touchMethodLabel", getTouchControlMethodLabel(appCtx))
            put("pocketDimEnabled", isPocketDimEnabled(appCtx))
            put("canDimScreen", shizukuReady || canWriteSystemSettings(appCtx))
        }.toString()
    }

    /**
     * Sesli Asistan üzerinden "WhatsApp aç", "Yandex Navi aç", "E-Devlet aç" dendiğinde eşleşen uygulamayı bulur.
     */
    fun findInstalledAppByVoiceCommand(context: Context, normalizedCommand: String): InstalledAppItem? {
        val cleaned = normalizedCommand
            .replace(Regex("\\b(uygulamasini|uygulamasını|uygulama|programini|programi|telefondan|ac|aç|baslat|başlat|calistir|çalıştır)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.length < 2) return null

        val apps = queryInstalledLauncherApps(context, includeIcons = false)
        var bestMatch: InstalledAppItem? = null
        var bestScore = 0

        for (app in apps) {
            val appNorm = TurkeyLocationsData.normalizeSearchKey(app.label)
            if (appNorm.isEmpty()) continue
            val score = when {
                appNorm == cleaned -> 1000
                appNorm.replace(" ", "") == cleaned.replace(" ", "") -> 950
                cleaned.length >= 3 && appNorm.startsWith(cleaned) -> 800
                appNorm.length >= 4 && cleaned.contains(appNorm) -> 750
                cleaned.length >= 4 && appNorm.contains(cleaned) -> 650
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                bestMatch = app
            }
        }
        return if (bestScore >= 650) bestMatch else null
    }

    private fun encodeDrawableToDataUri(drawable: Drawable): String {
        val sizePx = 72
        val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
        } else {
            val created = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(created)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            created
        }
        val baos = ByteArrayOutputStream(2048)
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
        bmp.compress(format, 80, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        return "data:image/webp;base64,$b64"
    }

    // --- Uygulama Başlatma & Yansıtma Oturumu ---

    /**
     * Seçilen uygulamayı başlatır ve browser ekranında canlı yansıtma görünümüne geçirir.
     * Dönüş değeri:
     * - "MIRROR_STARTED": İzin hazır, yansıtma ve uygulama anında başlatıldı.
     * - "WAITING_PERMISSION": Telefonda tek seferlik MediaProjection onayı açıldı.
     * - "DIRECT_LAUNCHED": Doğrudan telefon ekranında (yansıtmasız) açıldı.
     * - "ERROR": Uygulama bulunamadı.
     */
    fun launchAppInBrowserMirror(
        context: Context,
        packageName: String,
        forceMirrorOnPhone: Boolean = true
    ): String {
        val appCtx = context.applicationContext
        recordRecentPackage(appCtx, packageName)
        activeMirroredPackage = packageName

        // Eğer AAOS (yerleşik araç multimedyası) üzerindeysek ve telefon kablosuz bağlıysa komutu telefona yolla
        if (ScreenMirrorService.isCarDevice(appCtx) && ScreenMirrorService.isPhoneStreamReceiving()) {
            ScreenMirrorService.sendRemoteControlCommand("LAUNCH $packageName")
            notifyMirrorAppStarted(packageName)
            return "MIRROR_STARTED"
        }

        val isProjectedCarActivity = context is CarBrowserActivity

        // Telefonda doğrudan test edilirken ve kullanıcı yansıtma istemediyse normal aç
        if (!isProjectedCarActivity && !forceMirrorOnPhone && !ScreenMirrorService.isPhoneSenderConnected()) {
            return if (startPackageOnDefaultDisplay(appCtx, packageName)) "DIRECT_LAUNCHED" else "ERROR"
        }

        // Yansıtma izni zaten alınmışsa hemen yakalamayı başlat ve hedef uygulamayı aç!
        if (ScreenMirrorService.hasPermission()) {
            startMirrorSessionAndLaunchPackage(appCtx, packageName)
            return "MIRROR_STARTED"
        }

        // İzin henüz verilmemişse telefon ekranında şeffaf izin penceresini aç
        MirrorPermissionActivity.launchOnPhoneDisplay(appCtx, packageName)
        return "WAITING_PERMISSION"
    }

    fun onMirrorPermissionGranted(context: Context, targetPackage: String?) {
        val appCtx = context.applicationContext
        val pkgToOpen = targetPackage ?: activeMirroredPackage
        startMirrorSessionAndLaunchPackage(appCtx, pkgToOpen)
    }

    private fun startMirrorSessionAndLaunchPackage(appCtx: Context, packageName: String?) {
        isMirrorAppSessionActive = true
        acquireMirrorKeepAwake(appCtx)
        ScreenMirrorService.ensureCaptureStarted(appCtx)

        if (isPocketDimEnabled(appCtx)) {
            mainHandler.postDelayed({
                if (isMirrorAppSessionActive) {
                    applyPhoneBrightnessDim(appCtx, dim = true)
                }
            }, 450L)
        }

        if (!packageName.isNullOrBlank()) {
            activeMirroredPackage = packageName
            mainHandler.postDelayed({
                startPackageOnDefaultDisplay(appCtx, packageName)
            }, 180L)
        }

        notifyMirrorAppStarted(packageName)
    }

    fun startPackageOnDefaultDisplay(context: Context, packageName: String): Boolean {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return false

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val opts = ActivityOptions.makeBasic()
                    .setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                appCtx.startActivity(launchIntent, opts.toBundle())
            } else {
                appCtx.startActivity(launchIntent)
            }
            true
        } catch (_: Exception) {
            // Shizuku yedek başlatma
            val res = AndroidAutoManager.executePrivilegedShell(
                "monkey -p ${ sanitizePkg(packageName) } -c android.intent.category.LAUNCHER 1"
            )
            res.isSuccess
        }
    }

    fun onMirrorViewClosed(context: Context) {
        val appCtx = context.applicationContext
        isMirrorAppSessionActive = false
        applyPhoneBrightnessDim(appCtx, dim = false)
        releaseMirrorKeepAwake()
    }

    // --- İki Yönlü Dokunmatik, Kaydırma ve Sistem Tuşu İletimi ---

    fun isTouchControlReady(context: Context): Boolean {
        if (PhoneControlAccessibilityService.isRunning()) return true
        val diag = AndroidAutoManager.inspectStatus(context)
        return diag.isShizukuRunning && diag.isShizukuPermissionGranted
    }

    fun getTouchControlMethodLabel(context: Context): String {
        if (PhoneControlAccessibilityService.isRunning()) {
            return "✅ Erişilebilirlik Dokunmatik Kontrolü Aktif"
        }
        val diag = AndroidAutoManager.inspectStatus(context)
        if (diag.isShizukuRunning && diag.isShizukuPermissionGranted) {
            return "✅ Shizuku Dokunmatik Kontrolü Aktif"
        }
        return "⚠️ Dokunmatik Kontrol İçin Erişilebilirlik veya Shizuku Açın"
    }

    fun openAccessibilitySettingsOnPhone(context: Context) {
        val appCtx = context.applicationContext
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                appCtx.startActivity(intent, opts.toBundle())
            } else {
                appCtx.startActivity(intent)
            }
            mainHandler.post {
                Toast.makeText(
                    appCtx,
                    "📱 Telefon ekranında 'İndirilen Uygulamalar ➔ Senseys-Auto' erişilebilirlik iznini açın.",
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (_: Exception) {
        }
    }

    fun injectTap(context: Context, phoneX: Int, phoneY: Int, durationMs: Long = 55L) {
        val appCtx = context.applicationContext
        if (ScreenMirrorService.isCarDevice(appCtx) && ScreenMirrorService.isPhoneStreamReceiving()) {
            ScreenMirrorService.sendRemoteControlCommand("TAP $phoneX $phoneY $durationMs")
            return
        }

        if (PhoneControlAccessibilityService.dispatchTap(phoneX.toFloat(), phoneY.toFloat(), durationMs)) {
            return
        }

        inputExecutor.execute {
            if (durationMs > 300L) {
                AndroidAutoManager.executePrivilegedShell("input swipe $phoneX $phoneY $phoneX $phoneY $durationMs")
            } else {
                AndroidAutoManager.executePrivilegedShell("input tap $phoneX $phoneY")
            }
        }
    }

    fun injectSwipe(
        context: Context,
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long = 220L
    ) {
        val appCtx = context.applicationContext
        val safeDur = durationMs.coerceIn(70L, 1200L)
        if (ScreenMirrorService.isCarDevice(appCtx) && ScreenMirrorService.isPhoneStreamReceiving()) {
            ScreenMirrorService.sendRemoteControlCommand("SWIPE $startX $startY $endX $endY $safeDur")
            return
        }

        if (PhoneControlAccessibilityService.dispatchSwipe(
                startX.toFloat(),
                startY.toFloat(),
                endX.toFloat(),
                endY.toFloat(),
                safeDur
            )
        ) {
            return
        }

        inputExecutor.execute {
            AndroidAutoManager.executePrivilegedShell("input swipe $startX $startY $endX $endY $safeDur")
        }
    }

    fun injectGlobalAction(context: Context, action: String) {
        val appCtx = context.applicationContext
        if (ScreenMirrorService.isCarDevice(appCtx) && ScreenMirrorService.isPhoneStreamReceiving()) {
            ScreenMirrorService.sendRemoteControlCommand("KEY $action")
            return
        }

        val handledByA11y = when (action) {
            "BACK" -> PhoneControlAccessibilityService.performBack()
            "HOME" -> PhoneControlAccessibilityService.performHome()
            "RECENTS" -> PhoneControlAccessibilityService.performRecents()
            else -> false
        }
        if (handledByA11y) return

        val keyCode = when (action) {
            "BACK" -> 4 // KEYCODE_BACK
            "HOME" -> 3 // KEYCODE_HOME
            "RECENTS" -> 187 // KEYCODE_APP_SWITCH
            else -> return
        }
        inputExecutor.execute {
            AndroidAutoManager.executePrivilegedShell("input keyevent $keyCode")
        }
    }

    // --- Sürüş Boyunca Uyanık Tutma (Keep Awake) & Cep / Ekran Karartma Modu ---

    fun isPocketDimEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_POCKET_DIM_ENABLED, false)
    }

    fun canWriteSystemSettings(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.System.canWrite(context)
        } else {
            true
        }
    }

    fun requestWriteSettingsPermissionOnPhone(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val appCtx = context.applicationContext
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${appCtx.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                appCtx.startActivity(intent, opts.toBundle())
            } else {
                appCtx.startActivity(intent)
            }
            mainHandler.post {
                Toast.makeText(
                    appCtx,
                    "📱 Cep Modu (Ekran Karartma) için telefondan 'Sistem Ayarlarını Değiştirme' iznini onaylayın.",
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (_: Exception) {
        }
    }

    fun setPocketDimEnabled(context: Context, enabled: Boolean): Boolean {
        val appCtx = context.applicationContext
        val diag = AndroidAutoManager.inspectStatus(appCtx)
        val shizukuReady = diag.isShizukuRunning && diag.isShizukuPermissionGranted
        if (enabled && !shizukuReady && !canWriteSystemSettings(appCtx)) {
            requestWriteSettingsPermissionOnPhone(appCtx)
            return false
        }

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_POCKET_DIM_ENABLED, enabled)
            .apply()

        if (isMirrorAppSessionActive) {
            applyPhoneBrightnessDim(appCtx, dim = enabled)
        } else if (!enabled) {
            applyPhoneBrightnessDim(appCtx, dim = false)
        }
        return true
    }

    fun togglePocketDimWhileMirroring(context: Context): Boolean {
        val next = !isPocketDimEnabled(context)
        val ok = setPocketDimEnabled(context, next)
        return if (ok) next else isPocketDimEnabled(context)
    }

    @Suppress("DEPRECATION")
    private fun acquireMirrorKeepAwake(appCtx: Context) {
        try {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (keepAwakeLock == null) {
                keepAwakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                    "SenseysAutoBrowser::PhoneAppMirrorKeepAwake"
                ).apply {
                    setReferenceCounted(false)
                }
            }
            if (keepAwakeLock?.isHeld == false) {
                keepAwakeLock?.acquire(4 * 60 * 60 * 1000L) // En fazla 4 saat sürüş emniyeti
            }
        } catch (_: Exception) {
        }

        inputExecutor.execute {
            val diag = AndroidAutoManager.inspectStatus(appCtx)
            if (diag.isShizukuRunning && diag.isShizukuPermissionGranted) {
                AndroidAutoManager.executePrivilegedShell("svc power stayon true")
                shizukuStayOnApplied = true
            }
        }
    }

    private fun releaseMirrorKeepAwake() {
        try {
            if (keepAwakeLock?.isHeld == true) {
                keepAwakeLock?.release()
            }
        } catch (_: Exception) {
        }
        if (shizukuStayOnApplied) {
            shizukuStayOnApplied = false
            inputExecutor.execute {
                AndroidAutoManager.executePrivilegedShell("svc power stayon false")
            }
        }
    }

    /**
     * Telefonun yalnızca fiziksel arka aydınlatmasını (backlight) en düşüğe indirir.
     * MediaProjection GPU kare tamponunu okuduğu için araç ekranındaki görüntü %100 parlak kalır!
     */
    private fun applyPhoneBrightnessDim(appCtx: Context, dim: Boolean) {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cr = appCtx.contentResolver

        if (dim) {
            if (!prefs.getBoolean(KEY_BRIGHTNESS_OVERRIDDEN, false)) {
                val origBrightness = try {
                    Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
                } catch (_: Exception) {
                    128
                }
                val origMode = try {
                    Settings.System.getInt(
                        cr,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    )
                } catch (_: Exception) {
                    Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                }
                prefs.edit()
                    .putInt(KEY_SAVED_BRIGHTNESS, origBrightness)
                    .putInt(KEY_SAVED_BRIGHTNESS_MODE, origMode)
                    .putBoolean(KEY_BRIGHTNESS_OVERRIDDEN, true)
                    .apply()
            }

            if (canWriteSystemSettings(appCtx)) {
                try {
                    Settings.System.putInt(
                        cr,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    )
                    Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, 1)
                } catch (_: Exception) {
                }
            }

            inputExecutor.execute {
                val diag = AndroidAutoManager.inspectStatus(appCtx)
                if (diag.isShizukuRunning && diag.isShizukuPermissionGranted) {
                    AndroidAutoManager.executePrivilegedShell(
                        "settings put system screen_brightness_mode 0; settings put system screen_brightness 1; cmd display set-brightness 0.001"
                    )
                }
            }
        } else {
            if (!prefs.getBoolean(KEY_BRIGHTNESS_OVERRIDDEN, false)) return
            val origBrightness = prefs.getInt(KEY_SAVED_BRIGHTNESS, 128).coerceIn(10, 255)
            val origMode = prefs.getInt(
                KEY_SAVED_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            )
            prefs.edit().putBoolean(KEY_BRIGHTNESS_OVERRIDDEN, false).apply()

            if (canWriteSystemSettings(appCtx)) {
                try {
                    Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, origBrightness)
                    Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, origMode)
                } catch (_: Exception) {
                }
            }

            inputExecutor.execute {
                val diag = AndroidAutoManager.inspectStatus(appCtx)
                if (diag.isShizukuRunning && diag.isShizukuPermissionGranted) {
                    val floatVal = (origBrightness / 255f).coerceIn(0.08f, 1.0f)
                    AndroidAutoManager.executePrivilegedShell(
                        "cmd display set-brightness $floatVal; settings put system screen_brightness $origBrightness; settings put system screen_brightness_mode $origMode"
                    )
                }
            }
        }
    }

    fun restoreBrightnessIfCrashLeftover(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!isMirrorAppSessionActive && prefs.getBoolean(KEY_BRIGHTNESS_OVERRIDDEN, false)) {
            applyPhoneBrightnessDim(appCtx, dim = false)
        }
    }

    private fun sanitizePkg(pkg: String): String {
        return pkg.replace(Regex("[^a-zA-Z0-9._]"), "")
    }
}
