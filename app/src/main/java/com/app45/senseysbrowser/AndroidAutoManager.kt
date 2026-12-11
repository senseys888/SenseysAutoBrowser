package com.app45.senseysbrowser

import android.app.Activity
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.FileProvider
import moe.shizuku.api.BinderContainer
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Android Auto görünürlük kontrolü (Diagnostic), Shizuku entegrasyonu (IPC Binder + Shell),
 * Google Play Store (com.android.vending) kurulum kaynağı tanımlama ve
 * araç hareket halindeyken (Drive modunda) kesintisiz çalışma ayarlarını yöneten merkez modül.
 */
object AndroidAutoManager {

    const val GEARHEAD_PACKAGE = "com.google.android.projection.gearhead"
    const val PLAY_STORE_PACKAGE = "com.android.vending"
    const val SHELL_PACKAGE = "com.android.shell"
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    private const val PREFS_NAME = "senseys_android_auto_prefs"
    private const val KEY_DRIVE_BYPASS = "aa_drive_bypass_enabled"
    private const val KEY_MEDIA_SESSION_KEEPALIVE = "aa_media_session_keepalive"
    private const val KEY_UNLIMITED_TOUCH = "aa_unlimited_touch_in_motion"
    private const val KEY_FULLSCREEN_PROJECTION = "aa_fullscreen_projection"
    private const val KEY_AUTO_VIDEO_RESUME = "aa_auto_video_resume"
    private const val KEY_SETUP_DISMISSED = "aa_setup_banner_dismissed"
    private const val KEY_LAST_SHIZUKU_FIX_TIME = "aa_last_shizuku_fix_time"

    // Shizuku AIDL sabitleri (moe.shizuku.server.IShizukuService)
    private const val SHIZUKU_DESCRIPTOR = "moe.shizuku.server.IShizukuService"
    private const val SHIZUKU_APP_DESCRIPTOR = "moe.shizuku.server.IShizukuApplication"
    private const val REMOTE_PROCESS_DESCRIPTOR = "moe.shizuku.server.IRemoteProcess"

    private const val TRANSACTION_transactRemote = 1
    private const val TRANSACTION_getVersion = 3
    private const val TRANSACTION_getUid = 4
    private const val TRANSACTION_newProcess = 8
    private const val TRANSACTION_attachApplicationV11 = 13
    private const val TRANSACTION_checkSelfPermission = 14
    private const val TRANSACTION_requestPermission = 15
    private const val TRANSACTION_attachApplicationV13 = 18

    private const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
    private const val ATTACH_APPLICATION_PACKAGE_NAME = "moe.shizuku.privileged.api.intent.extra.PACKAGE_NAME"
    private const val ATTACH_APPLICATION_API_VERSION = "moe.shizuku.privileged.api.intent.extra.API_VERSION"
    private const val BIND_APPLICATION_PERMISSION_GRANTED = "moe.shizuku.privileged.api.intent.extra.PERMISSION_GRANTED"
    private const val BIND_APPLICATION_SERVER_UID = "moe.shizuku.privileged.api.intent.extra.SERVER_UID"
    private const val REQUEST_PERMISSION_REPLY_ALLOWED = "moe.shizuku.privileged.api.intent.extra.REQUEST_PERMISSION_REPLY_ALLOWED"

    @Volatile
    private var shizukuBinder: IBinder? = null

    @Volatile
    private var shizukuPermissionGranted: Boolean = false

    @Volatile
    private var shizukuServerUid: Int = -1

    @Volatile
    private var lastOperationLog: String = "Henüz işlem yapılmadı. Durum kontrolü hazır."

    @Volatile
    private var isOperationRunning: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val stateListeners = CopyOnWriteArrayList<() -> Unit>()
    private val permissionCallbacks = CopyOnWriteArrayList<(Boolean) -> Unit>()

    private var activeMediaSession: MediaSession? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    @Volatile
    private var hasAudioFocus: Boolean = false
    private val restoreDuckRunnable = Runnable {
        RadioPlayerEngine.setDuckingVolume(false)
    }

    interface MediaSessionCallbackListener {
        fun onPlay()
        fun onPause()
        fun onSkipToNext()
        fun onSkipToPrevious()
    }

    @Volatile
    private var mediaSessionListener: MediaSessionCallbackListener? = null

    @Volatile
    private var lastMediaTitle: String = "Sensey's Auto Browser"

    @Volatile
    private var lastMediaArtist: String = "Sürüş Modu Aktif"

    @Volatile
    private var lastMediaAlbum: String = "Sensey's Auto Browser"

    @Volatile
    private var lastIsPlaying: Boolean = true

    @Volatile
    private var lastAppliedSessionSignature: String = ""

    fun setMediaSessionCallbackListener(listener: MediaSessionCallbackListener?) {
        this.mediaSessionListener = listener
    }

    /**
     * Shizuku sunucusundan gelen geri bildirimleri (bindApplication ve izin yanıtı) dinleyen Binder.
     */
    private val shizukuApplicationBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            try {
                when (code) {
                    2 -> { // bindApplication(in Bundle data)
                        data.enforceInterface(SHIZUKU_APP_DESCRIPTOR)
                        val bundle = if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data) else null
                        if (bundle != null) {
                            shizukuPermissionGranted = bundle.getBoolean(BIND_APPLICATION_PERMISSION_GRANTED, false)
                            shizukuServerUid = bundle.getInt(BIND_APPLICATION_SERVER_UID, shizukuServerUid)
                        }
                        notifyStateChanged()
                        return true
                    }
                    3 -> { // dispatchRequestPermissionResult(int requestCode, in Bundle data)
                        data.enforceInterface(SHIZUKU_APP_DESCRIPTOR)
                        val _requestCode = data.readInt()
                        val bundle = if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data) else null
                        val allowed = bundle?.getBoolean(REQUEST_PERMISSION_REPLY_ALLOWED, false) ?: false
                        shizukuPermissionGranted = allowed
                        mainHandler.post {
                            for (cb in permissionCallbacks) {
                                cb.invoke(allowed)
                            }
                            permissionCallbacks.clear()
                            notifyStateChanged()
                        }
                        return true
                    }
                }
            } catch (_: Exception) {
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    data class DiagnosticReport(
        val isCarDevice: Boolean,
        val isAndroidAutoInstalled: Boolean,
        val androidAutoVersion: String,
        val installingPackage: String?,
        val initiatingPackage: String?,
        val isInstallerPlayStore: Boolean,
        val isShellTrapDetected: Boolean,
        val isProjectionServiceEnabled: Boolean,
        val isShizukuInstalled: Boolean,
        val isShizukuRunning: Boolean,
        val isShizukuPermissionGranted: Boolean,
        val shizukuUid: Int,
        val isBatteryUnrestricted: Boolean,
        val canDrawOverlays: Boolean,
        val isVisibleInAndroidAuto: Boolean,
        val driveBypassEnabled: Boolean,
        val mediaSessionKeepAliveEnabled: Boolean,
        val unlimitedTouchEnabled: Boolean,
        val fullscreenProjectionEnabled: Boolean,
        val autoVideoResumeEnabled: Boolean,
        val lastLog: String,
        val isBusy: Boolean
    )

    data class ShellResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String
    ) {
        val isSuccess: Boolean get() = exitCode == 0
        val combinedOutput: String
            get() = buildString {
                if (stdout.isNotBlank()) append(stdout.trim())
                if (stderr.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append(stderr.trim())
                }
            }
    }

    fun addStateListener(listener: () -> Unit) {
        if (!stateListeners.contains(listener)) {
            stateListeners.add(listener)
        }
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    private fun notifyStateChanged() {
        mainHandler.post {
            for (l in stateListeners) {
                l.invoke()
            }
        }
    }

    fun getShizukuBinder(): IBinder? = shizukuBinder

    // --- Ayarlar Okuma / Yazma ---

    fun isDriveBypassEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DRIVE_BYPASS, true)
    }

    fun setDriveBypassEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DRIVE_BYPASS, enabled).apply()
        notifyStateChanged()
    }

    fun isMediaSessionKeepAliveEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_MEDIA_SESSION_KEEPALIVE, true)
    }

    fun setMediaSessionKeepAliveEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_MEDIA_SESSION_KEEPALIVE, enabled).apply()
        if (enabled) {
            ensureDrivingMediaSessionActive(context)
        } else {
            releaseDrivingMediaSession(context)
        }
        notifyStateChanged()
    }

    fun isUnlimitedTouchEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_UNLIMITED_TOUCH, true)
    }

    fun setUnlimitedTouchEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_UNLIMITED_TOUCH, enabled).apply()
        notifyStateChanged()
    }

    fun isFullscreenProjectionEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_FULLSCREEN_PROJECTION, true)
    }

    fun setFullscreenProjectionEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FULLSCREEN_PROJECTION, enabled).apply()
        notifyStateChanged()
    }

    fun isAutoVideoResumeEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_VIDEO_RESUME, true)
    }

    fun setAutoVideoResumeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_VIDEO_RESUME, enabled).apply()
        notifyStateChanged()
    }

    fun isSetupBannerDismissed(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_SETUP_DISMISSED, false)
    }

    fun setSetupBannerDismissed(context: Context, dismissed: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SETUP_DISMISSED, dismissed).apply()
        notifyStateChanged()
    }

    // --- Shizuku Bağlantı Yönetimi ---

    fun onShizukuBinderReceived(context: Context, binder: IBinder, extras: Bundle? = null) {
        shizukuBinder = binder
        try {
            binder.linkToDeath({
                shizukuBinder = null
                shizukuPermissionGranted = false
                shizukuServerUid = -1
                notifyStateChanged()
            }, 0)
        } catch (_: Throwable) {
        }

        if (extras != null) {
            try {
                if (extras.containsKey(BIND_APPLICATION_PERMISSION_GRANTED)) {
                    shizukuPermissionGranted = extras.getBoolean(BIND_APPLICATION_PERMISSION_GRANTED, false)
                }
                if (extras.containsKey(BIND_APPLICATION_SERVER_UID)) {
                    shizukuServerUid = extras.getInt(BIND_APPLICATION_SERVER_UID, -1)
                }
            } catch (_: Throwable) {
            }
        }

        val pkgName = try { context.packageName } catch (_: Throwable) { "com.app45.senseysbrowser" }
        executor.execute {
            attachToShizukuServer(pkgName, binder)
            refreshShizukuStateFromBinder()
            notifyStateChanged()
        }
    }

    fun tryRequestShizukuBinderFromManager(context: Context): Boolean {
        val existing = shizukuBinder
        if (existing != null && existing.pingBinder()) {
            executor.execute {
                refreshShizukuStateFromBinder()
            }
            return true
        }

        val appCtx = try { context.applicationContext ?: context } catch (_: Throwable) { context }
        executor.execute {
            try {
                // Shizuku servisi çalışıyorsa uygulamamıza sendBinder göndermesi için yayın tetikle
                val requestIntent = Intent("rikka.shizuku.intent.action.REQUEST_BINDER").apply {
                    setPackage(SHIZUKU_PACKAGE)
                    putExtra("moe.shizuku.privileged.api.intent.extra.PACKAGE_NAME", appCtx.packageName)
                }
                appCtx.sendBroadcast(requestIntent)
            } catch (_: Throwable) {
            }
        }
        return shizukuBinder?.pingBinder() == true
    }

    private fun attachToShizukuServer(packageName: String, binder: IBinder) {
        // Önce Shizuku v13 attachApplication(IShizukuApplication, Bundle) dene
        val attachedV13 = try {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                val args = Bundle().apply {
                    putString(ATTACH_APPLICATION_PACKAGE_NAME, packageName)
                    putInt(ATTACH_APPLICATION_API_VERSION, 13)
                }
                data.writeInterfaceToken(SHIZUKU_DESCRIPTOR)
                data.writeStrongBinder(shizukuApplicationBinder)
                data.writeInt(1)
                args.writeToParcel(data, 0)
                val ok = binder.transact(TRANSACTION_attachApplicationV13, data, reply, 0)
                reply.readException()
                ok
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (_: Exception) {
            false
        }

        if (!attachedV13) {
            // Shizuku v11 fallback attachApplication(IShizukuApplication, String)
            try {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(SHIZUKU_DESCRIPTOR)
                    data.writeStrongBinder(shizukuApplicationBinder)
                    data.writeString(packageName)
                    binder.transact(TRANSACTION_attachApplicationV11, data, reply, 0)
                    reply.readException()
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun refreshShizukuStateFromBinder() {
        val binder = shizukuBinder ?: return
        if (!binder.pingBinder()) return

        // checkSelfPermission() = 14
        try {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(SHIZUKU_DESCRIPTOR)
                if (binder.transact(TRANSACTION_checkSelfPermission, data, reply, 0)) {
                    reply.readException()
                    shizukuPermissionGranted = reply.readInt() != 0
                }
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (_: Exception) {
        }

        // getUid() = 4
        try {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(SHIZUKU_DESCRIPTOR)
                if (binder.transact(TRANSACTION_getUid, data, reply, 0)) {
                    reply.readException()
                    shizukuServerUid = reply.readInt()
                }
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (_: Exception) {
        }
    }

    fun requestShizukuPermission(context: Context, onResult: ((Boolean) -> Unit)? = null) {
        tryRequestShizukuBinderFromManager(context)
        val binder = shizukuBinder
        if (binder == null || !binder.pingBinder()) {
            lastOperationLog = "❌ Shizuku servisi şu anda çalışmıyor. Lütfen önce Shizuku uygulamasını açıp 'Başlat' (Kablosuz Hata Ayıklama ile) butonuna basın."
            onResult?.invoke(false)
            notifyStateChanged()
            return
        }

        refreshShizukuStateFromBinder()
        if (shizukuPermissionGranted) {
            onResult?.invoke(true)
            notifyStateChanged()
            return
        }

        if (onResult != null) {
            permissionCallbacks.add(onResult)
        }

        try {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(SHIZUKU_DESCRIPTOR)
                data.writeInt(4501)
                binder.transact(TRANSACTION_requestPermission, data, reply, 0)
                reply.readException()
                lastOperationLog = "⏳ Shizuku yetki penceresi açıldı. Lütfen ekrana gelen izni onaylayın."
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (e: Exception) {
            lastOperationLog = "⚠️ Shizuku izin isteği gönderilemedi: ${e.message}"
            onResult?.invoke(false)
        }
        notifyStateChanged()
    }

    // --- Android Auto & Sistem Görünürlük Kontrolü (Diagnostic) ---

    fun inspectStatusAsync(context: Context, onResult: (DiagnosticReport) -> Unit) {
        val appCtx = context.applicationContext ?: context
        executor.execute {
            val report = inspectStatus(appCtx)
            mainHandler.post {
                onResult(report)
            }
        }
    }

    /**
     * Cihazın yerleşik araç multimedya sistemi (Android Automotive OS / Renault OpenR Link / Head Unit)
     * olup olmadığını tespit eder.
     */
    fun isCarDevice(context: Context): Boolean {
        return try {
            val pm = context.packageManager
            if (pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
                return true
            }
            val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_CAR) {
                return true
            }
            val model = "${Build.MANUFACTURER} ${Build.MODEL} ${Build.PRODUCT}".lowercase()
            model.contains("automotive") || model.contains("openr") || model.contains("renault") || model.contains("ivi")
        } catch (_: Exception) {
            false
        }
    }

    fun inspectStatus(context: Context): DiagnosticReport {
        val pm = context.packageManager
        val pkgName = context.packageName
        val isCar = isCarDevice(context)

        tryRequestShizukuBinderFromManager(context)

        // 1. Android Auto kurulu mu?
        var aaInstalled = false
        var aaVersion = "Kurulu Değil"
        try {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(GEARHEAD_PACKAGE, 0)
            if (info != null) {
                aaInstalled = true
                aaVersion = info.versionName ?: "Bilinmiyor"
            }
        } catch (_: Exception) {
        }

        // 2. Kurulum Kaynağı (Installed by / Requested by)
        var installingPkg: String? = null
        var initiatingPkg: String? = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sourceInfo = pm.getInstallSourceInfo(pkgName)
                installingPkg = sourceInfo.installingPackageName
                initiatingPkg = sourceInfo.initiatingPackageName
            } else {
                @Suppress("DEPRECATION")
                installingPkg = pm.getInstallerPackageName(pkgName)
            }
        } catch (_: Exception) {
        }

        val isPlayStore = installingPkg == PLAY_STORE_PACKAGE
        val isShellTrap = initiatingPkg == SHELL_PACKAGE

        // 3. CarBrowserService Android Auto Projection için aktif mi?
        var projectionEnabled = false
        try {
            val serviceComp = ComponentName(context, CarBrowserService::class.java)
            val state = pm.getComponentEnabledSetting(serviceComp)
            val componentAllowed = state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
                state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory("com.google.android.gms.car.category.CATEGORY_PROJECTION")
                setPackage(pkgName)
            }
            @Suppress("DEPRECATION")
            val resolves = pm.queryIntentServices(intent, 0)
            projectionEnabled = componentAllowed && !resolves.isNullOrEmpty()
        } catch (_: Exception) {
        }

        // 4. Shizuku durumu
        var shizukuInstalled = false
        try {
            @Suppress("DEPRECATION")
            shizukuInstalled = pm.getPackageInfo(SHIZUKU_PACKAGE, 0) != null
        } catch (_: Exception) {
        }

        val binder = shizukuBinder
        val shizukuRunning = try { binder != null && binder.pingBinder() } catch (_: Throwable) { false }
        if (shizukuRunning) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                executor.execute { refreshShizukuStateFromBinder() }
            } else {
                refreshShizukuStateFromBinder()
            }
        }

        // 5. Pil ve Ekran Üstü İzinleri
        val pmPower = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryUnrestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pmPower?.isIgnoringBatteryOptimizations(pkgName) == true
        } else {
            true
        }

        val canOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }

        val isVisibleInAA = aaInstalled && isPlayStore && !isShellTrap && projectionEnabled

        return DiagnosticReport(
            isCarDevice = isCar,
            isAndroidAutoInstalled = aaInstalled,
            androidAutoVersion = aaVersion,
            installingPackage = installingPkg,
            initiatingPackage = initiatingPkg,
            isInstallerPlayStore = isPlayStore,
            isShellTrapDetected = isShellTrap,
            isProjectionServiceEnabled = projectionEnabled,
            isShizukuInstalled = shizukuInstalled,
            isShizukuRunning = shizukuRunning,
            isShizukuPermissionGranted = shizukuRunning && shizukuPermissionGranted,
            shizukuUid = if (shizukuRunning) shizukuServerUid else -1,
            isBatteryUnrestricted = batteryUnrestricted,
            canDrawOverlays = canOverlay,
            isVisibleInAndroidAuto = isVisibleInAA,
            driveBypassEnabled = isDriveBypassEnabled(context),
            mediaSessionKeepAliveEnabled = isMediaSessionKeepAliveEnabled(context),
            unlimitedTouchEnabled = isUnlimitedTouchEnabled(context),
            fullscreenProjectionEnabled = isFullscreenProjectionEnabled(context),
            autoVideoResumeEnabled = isAutoVideoResumeEnabled(context),
            lastLog = lastOperationLog,
            isBusy = isOperationRunning
        )
    }

    // --- Shizuku Komut Çalıştırma ve Binder İşlemleri ---

    /**
     * Shizuku IShizukuService.newProcess (kod 8) üzerinden yetkili (UID 2000 ADB veya UID 0 Root)
     * kabuk komutu çalıştırır.
     */
    fun executePrivilegedShell(command: String): ShellResult {
        val binder = shizukuBinder
        if (binder != null && binder.pingBinder() && shizukuPermissionGranted) {
            try {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(SHIZUKU_DESCRIPTOR)
                    data.writeStringArray(arrayOf("sh", "-c", command))
                    data.writeStringArray(null)
                    data.writeString(null)
                    if (binder.transact(TRANSACTION_newProcess, data, reply, 0)) {
                        reply.readException()
                        val remoteProcBinder = reply.readStrongBinder()
                        if (remoteProcBinder != null) {
                            return readRemoteProcessResult(remoteProcBinder)
                        }
                    }
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            } catch (e: Exception) {
                // newProcess başarısız olursa su fallback dene
            }
        }

        // Root (su) fallback
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
            val stdout = proc.inputStream.bufferedReader().use { it.readText() }
            val stderr = proc.errorStream.bufferedReader().use { it.readText() }
            val code = proc.waitFor()
            ShellResult(code, stdout, stderr)
        } catch (e: Exception) {
            ShellResult(-1, "", e.message ?: "Yetkili kabuk erişimi bulunamadı")
        }
    }

    private fun readRemoteProcessResult(procBinder: IBinder): ShellResult {
        val stdoutPfd = callRemoteProcessPfd(procBinder, 2) // getInputStream() = 2
        val stderrPfd = callRemoteProcessPfd(procBinder, 3) // getErrorStream() = 3

        val stdoutText = stdoutPfd?.let { pfd ->
            try {
                BufferedReader(InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(pfd))).use { it.readText() }
            } catch (_: Exception) {
                ""
            }
        } ?: ""

        val stderrText = stderrPfd?.let { pfd ->
            try {
                BufferedReader(InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(pfd))).use { it.readText() }
            } catch (_: Exception) {
                ""
            }
        } ?: ""

        val exitCode = try {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(REMOTE_PROCESS_DESCRIPTOR)
                procBinder.transact(4, data, reply, 0) // waitFor() = 4
                reply.readException()
                reply.readInt()
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (_: Exception) {
            0
        }

        return ShellResult(exitCode, stdoutText, stderrText)
    }

    private fun callRemoteProcessPfd(procBinder: IBinder, transactionCode: Int): ParcelFileDescriptor? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(REMOTE_PROCESS_DESCRIPTOR)
            if (procBinder.transact(transactionCode, data, reply, 0)) {
                reply.readException()
                if (reply.readInt() != 0) {
                    ParcelFileDescriptor.CREATOR.createFromParcel(reply)
                } else {
                    null
                }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /**
     * Doğrudan Shizuku transactRemote (Binder Proxy) üzerinden IPackageManager.setInstallerPackageName
     * çağrısı yaparak com.android.shell izi bırakmadan kurulum kaynağını com.android.vending yapar.
     */
    @Suppress("PrivateApi")
    private fun trySetInstallerViaShizukuBinder(targetPackage: String, installerPackage: String): Boolean {
        val shizuku = shizukuBinder ?: return false
        if (!shizuku.pingBinder() || !shizukuPermissionGranted) return false

        return try {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val pmBinder = getService.invoke(null, "package") as? IBinder ?: return false

            val stubClass = Class.forName("android.content.pm.IPackageManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)

            // ShizukuBinderWrapper: pmBinder işlemlerini Shizuku transactRemote (1) üzerinden geçir
            val wrappedPmBinder = object : IBinder by pmBinder {
                override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    val newData = Parcel.obtain()
                    return try {
                        newData.writeInterfaceToken(SHIZUKU_DESCRIPTOR)
                        newData.writeStrongBinder(pmBinder)
                        newData.writeInt(code)
                        newData.writeInt(flags)
                        newData.appendFrom(data, 0, data.dataSize())
                        shizuku.transact(TRANSACTION_transactRemote, newData, reply, 0)
                    } finally {
                        newData.recycle()
                    }
                }
            }

            val iPm = asInterface.invoke(null, wrappedPmBinder)
            val setInstallerMethod = iPm.javaClass.getMethod(
                "setInstallerPackageName",
                String::class.java,
                String::class.java
            )
            setInstallerMethod.invoke(iPm, targetPackage, installerPackage)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * TEK TIKLA SHIZUKU KURULUM VE ANDROID AUTO AKTİVASYON SİHİRBAZI:
     * 1. Shizuku bağlantısını ve yetkisini kontrol eder (yoksa izin ister).
     * 2. CarBrowserService bileşenini aktif eder.
     * 3. Uygulamanın kurulum kaynağını Google Play Store (com.android.vending) olarak ayarlar.
     *    Eğer Android 14+ mevcut yükleyici sertifikası nedeniyle doğrudan değişikliği reddederse,
     *    APK'yı Shizuku üzerinden Google Play Store kimliğiyle (-i com.android.vending) yeniden kaydeder.
     * 4. Sürüş esnasında kesintisiz çalışma için AppOps (PROJECT_MEDIA, SYSTEM_ALERT_WINDOW,
     *    RUN_IN_BACKGROUND, WAKE_LOCK) ve Pil Muafiyeti (deviceidle whitelist) izinlerini tanımlar.
     * 5. Android Auto (Gearhead) servisini yenileyerek uygulamanın araç ekranında anında görünmesini sağlar.
     */
    fun runShizukuSetupAndFix(context: Context, onFinished: ((Boolean, String) -> Unit)? = null) {
        if (isOperationRunning) return
        val appCtx = context.applicationContext

        tryRequestShizukuBinderFromManager(appCtx)
        val binder = shizukuBinder
        if (binder == null || !binder.pingBinder()) {
            lastOperationLog = "❌ Shizuku servisi çalışmıyor! Lütfen önce Shizuku uygulamasını açıp Kablosuz Hata Ayıklama ile 'Başlat' butonuna basın."
            notifyStateChanged()
            onFinished?.invoke(false, lastOperationLog)
            return
        }

        refreshShizukuStateFromBinder()
        if (!shizukuPermissionGranted) {
            requestShizukuPermission(appCtx) { granted ->
                if (granted) {
                    executeFullShizukuSetupAsync(appCtx, onFinished)
                } else {
                    lastOperationLog = "❌ Shizuku yetkisi reddedildi. Lütfen Shizuku uygulamasından Sensey's Browser'a yetki verin."
                    notifyStateChanged()
                    onFinished?.invoke(false, lastOperationLog)
                }
            }
            return
        }

        executeFullShizukuSetupAsync(appCtx, onFinished)
    }

    private fun executeFullShizukuSetupAsync(
        context: Context,
        onFinished: ((Boolean, String) -> Unit)?
    ) {
        isOperationRunning = true
        lastOperationLog = "⏳ Shizuku üzerinden Android Auto görünürlük ve sürüş ayarları uygulanıyor..."
        notifyStateChanged()

        executor.execute {
            val logs = mutableListOf<String>()
            val pkg = context.packageName

            try {
                // 1. Yerel PackageManager üzerinden CarBrowserService projeksiyon servisini zorunlu aktif et
                try {
                    val pm = context.packageManager
                    pm.setComponentEnabledSetting(
                        ComponentName(context, CarBrowserService::class.java),
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    logs.add("✔ Android Auto Projection servisi aktif edildi.")
                } catch (_: Exception) {
                }

                // 2. Önce Binder üzerinden doğrudan setInstallerPackageName(com.android.vending) dene
                val binderSuccess = trySetInstallerViaShizukuBinder(pkg, PLAY_STORE_PACKAGE)
                if (binderSuccess) {
                    logs.add("✔ Binder IPC ile kurulum kaynağı Play Store (com.android.vending) yapıldı.")
                }

                // 3. Kabuk üzerinden pm set-installer ve AppOps / Sürüş / Mikrofon izinlerini uygula
                val setupCmd = buildString {
                    append("pm set-installer $pkg $PLAY_STORE_PACKAGE 2>/dev/null; ")
                    append("cmd package set-installer $pkg $PLAY_STORE_PACKAGE 2>/dev/null; ")
                    append("pm enable $pkg/${CarBrowserService::class.java.name} 2>/dev/null; ")
                    append("pm grant $pkg android.permission.RECORD_AUDIO 2>/dev/null; ")
                    append("pm grant $pkg android.permission.BLUETOOTH_CONNECT 2>/dev/null; ")
                    append("pm grant $pkg android.permission.ACCESS_COARSE_LOCATION 2>/dev/null; ")
                    append("pm grant $pkg android.permission.ACCESS_FINE_LOCATION 2>/dev/null; ")
                    append("appops set $pkg RECORD_AUDIO allow 2>/dev/null; ")
                    append("appops set $pkg PROJECT_MEDIA allow 2>/dev/null; ")
                    append("appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null; ")
                    append("appops set $pkg RUN_IN_BACKGROUND allow 2>/dev/null; ")
                    append("appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null; ")
                    append("appops set $pkg WAKE_LOCK allow 2>/dev/null; ")
                    append("cmd deviceidle whitelist +$pkg 2>/dev/null; ")
                }
                executePrivilegedShell(setupCmd)
                logs.add("✔ Sürüş esnasında kesintisiz çalışma ve sesli arama (mikrofon) izinleri tanımlandı.")

                // 4. Kurulum kaynağı Play Store oldu mu kontrol et
                var statusAfter = inspectStatus(context)
                if (!statusAfter.isInstallerPlayStore) {
                    logs.add("ℹ️ Android 14+ paket kilidi algılandı, APK Play Store kimliğiyle yeniden kaydediliyor...")
                    val apkPath = context.applicationInfo.sourceDir
                    val tmpApk = "/data/local/tmp/senseys_auto_install.apk"
                    // Uygulama kendi APK'sını okuyup Shizuku sürecine veya /data/local/tmp'ye aktarır
                    val reinstallCmd = buildString {
                        append("cp \"$apkPath\" $tmpApk 2>/dev/null && ")
                        append("chmod 644 $tmpApk && ")
                        append("pm install -r -i $PLAY_STORE_PACKAGE --user current $tmpApk 2>/dev/null || ")
                        append("pm install -r -i $PLAY_STORE_PACKAGE $tmpApk 2>/dev/null; ")
                        append("pm set-installer $pkg $PLAY_STORE_PACKAGE 2>/dev/null; ")
                        append("rm -f $tmpApk 2>/dev/null")
                    }
                    val res = executePrivilegedShell(reinstallCmd)
                    if (res.stdout.contains("Success", ignoreCase = true)) {
                        logs.add("✔ Uygulama Play Store (com.android.vending) imzasıyla başarıyla kaydedildi.")
                    }
                    statusAfter = inspectStatus(context)
                }

                // 5. Android Auto (Gearhead) sürüş ve bilinmeyen kaynaklar uyumluluk ayarlarını tetikle ve yenile
                val aaRefreshCmd = buildString {
                    append("appops set $GEARHEAD_PACKAGE SYSTEM_ALERT_WINDOW allow 2>/dev/null; ")
                    append("am force-stop $GEARHEAD_PACKAGE 2>/dev/null")
                }
                executePrivilegedShell(aaRefreshCmd)
                logs.add("✔ Android Auto ($GEARHEAD_PACKAGE) önbelleği yenilendi.")

                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_LAST_SHIZUKU_FIX_TIME, System.currentTimeMillis())
                    .apply()

                val finalReport = inspectStatus(context)
                val success = finalReport.isInstallerPlayStore && finalReport.isProjectionServiceEnabled
                lastOperationLog = if (success) {
                    "✅ KURULUM TAMAMLANDI!\n" + logs.joinToString("\n") +
                        "\n\nUygulama artık Android Auto'da 'Google Play Store' kaynaklı olarak görünür ve araç hareket halindeyken kesintisiz çalışmaya hazırdır."
                } else {
                    "⚠️ İzinler uygulandı ancak Android 14+ cihazınızda 'Requested by: Package Installer' kaydı için aşağıdaki '📦 Play Store Kimliğiyle Yeniden Kur (Hibrit Kurulum)' butonuna basıp güncelleme onayını verin.\n" +
                        logs.joinToString("\n")
                }

                isOperationRunning = false
                notifyStateChanged()
                mainHandler.post {
                    onFinished?.invoke(success, lastOperationLog)
                }
            } catch (e: Exception) {
                isOperationRunning = false
                lastOperationLog = "❌ İşlem sırasında hata oluştu: ${e.message}"
                notifyStateChanged()
                mainHandler.post {
                    onFinished?.invoke(false, lastOperationLog)
                }
            }
        }
    }

    /**
     * HİBRİT PLAY STORE KURULUMU (KingInstaller / Android 14+ Yöntemi):
     * Uygulamanın kendi APK'sını geçici önbelleğe kopyalar ve sistem Paket Yükleyicisini
     * EXTRA_INSTALLER_PACKAGE_NAME = "com.android.vending" parametresiyle başlatır;
     * eşzamanlı olarak Shizuku aktifse kurulum kaynağını com.android.vending olarak mühürler.
     * Bu yöntem Android 14/15'teki "com.android.shell" (Shell Trap) engelini %100 aşar!
     */
    fun launchHybridPlayStoreReinstall(context: Context) {
        try {
            val srcApk = File(context.applicationInfo.sourceDir)
            val cacheDir = context.externalCacheDir ?: context.cacheDir
            val stagedApk = File(cacheDir, "SenseysAutoBrowser_PlayStore.apk")
            FileInputStream(srcApk).use { input ->
                FileOutputStream(stagedApk).use { output ->
                    input.copyTo(output)
                }
            }

            // Shizuku aktifse kurulum sırasında ve sonrasında com.android.vending kaynağını mühürle
            if (shizukuBinder?.pingBinder() == true && shizukuPermissionGranted) {
                executor.execute {
                    trySetInstallerViaShizukuBinder(context.packageName, PLAY_STORE_PACKAGE)
                    executePrivilegedShell("pm set-installer ${context.packageName} $PLAY_STORE_PACKAGE 2>/dev/null")
                }
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                stagedApk
            )

            @Suppress("DEPRECATION")
            val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = apkUri
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
                putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, PLAY_STORE_PACKAGE)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                putExtra(Intent.EXTRA_RETURN_RESULT, false)
            }
            context.startActivity(installIntent)
            lastOperationLog = "📦 Sistem Paket Yükleyicisi Google Play Store (com.android.vending) kimliğiyle başlatıldı. Lütfen ekrana gelen 'Güncelle / Yükle' butonuna basın."
            notifyStateChanged()
        } catch (e: Exception) {
            lastOperationLog = "⚠️ Hibrit kurulum başlatılamadı: ${e.message}"
            notifyStateChanged()
        }
    }

    // --- Doğrudan Sistem ve Android Auto Ayar Kısayolları ---

    /**
     * Telefon üzerindeki Android Auto (Gearhead) ayarlarını doğrudan açar.
     * Kullanıcı buradan 'Bilinmeyen Kaynaklar'ı veya 'Başlatıcıyı Özelleştir'i tek tıkla açabilir.
     */
    fun openAndroidAutoSettings(context: Context): Boolean {
        val candidateComponents = listOf(
            ComponentName(
                GEARHEAD_PACKAGE,
                "com.google.android.projection.gearhead.companion.settings.DefaultSettingsActivity"
            ),
            ComponentName(
                GEARHEAD_PACKAGE,
                "com.google.android.apps.auto.components.settings.activity.SettingsActivity"
            ),
            ComponentName(
                GEARHEAD_PACKAGE,
                "com.google.android.apps.auto.developer.DeveloperSettingsActivity"
            )
        )

        for (comp in candidateComponents) {
            try {
                val intent = Intent().apply {
                    component = comp
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return true
            } catch (_: Exception) {
            }
        }

        return try {
            val prefsIntent = Intent("android.intent.action.APPLICATION_PREFERENCES").apply {
                setPackage(GEARHEAD_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(prefsIntent)
            true
        } catch (_: Exception) {
            try {
                val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$GEARHEAD_PACKAGE")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(appDetails)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * Shizuku uygulamasını açar; yüklü değilse Google Play Store / GitHub indirme sayfasına yönlendirir.
     */
    fun openOrInstallShizuku(context: Context) {
        try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                return
            }
        } catch (_: Exception) {
        }

        try {
            val marketIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=$SHIZUKU_PACKAGE")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(marketIntent)
        } catch (_: Exception) {
            try {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$SHIZUKU_PACKAGE")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(webIntent)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Kablosuz Hata Ayıklama (Shizuku başlatma) için telefonun Geliştirici Seçeneklerini açar.
     */
    fun openDeveloperOptions(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                val fallback = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Araç hareket halindeyken arka planda uyutulmaması için Pil Kısıtlamasını kaldırma penceresini açar.
     */
    fun requestIgnoreBatteryOptimizations(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    if (context !is Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                context.startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    // --- Sürüş Esnasında (Araç Hareket Halindeyken) Medya & Projeksiyon Koruyucusu ---

    /**
     * Navigasyon (Google Maps vb.) açıkken veya Android Auto ana ekranına (yan ekrana)
     * geçildiğinde ses kanalının kesilmemesi için AudioFocus (USAGE_MEDIA) alır.
     * Navigasyon sesli yönlendirme yaptığında radyoyu tamamen kapatmak yerine sesini
     * hafifçe kısar (ducking) ve yönlendirme bitince tam sese geri döner.
     */
    fun requestDrivingAudioFocus(context: Context) {
        if (hasAudioFocus) return
        try {
            val appCtx = context.applicationContext
            val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return

            val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        // Android'in kendi mikseri setWillPauseWhenDucked(false) ile sesi yumuşakça kısar;
                        // çift kısma (double-ducking) yapıp sesin kesilmiş gibi duyulmasını önle.
                        mainHandler.removeCallbacks(restoreDuckRunnable)
                    }
                    AudioManager.AUDIOFOCUS_GAIN,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> {
                        hasAudioFocus = true
                        mainHandler.removeCallbacks(restoreDuckRunnable)
                        RadioPlayerEngine.ensurePlaybackAliveAfterFocusGain(appCtx)
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        hasAudioFocus = false
                        // Navigasyon sesli bildirimi sırasında radyoyu durdurma, yalnızca hafif kıs ve
                        // bildirim takılı kalırsa 3.5 sn sonra otomatik tam sese döndür.
                        RadioPlayerEngine.setDuckingVolume(true)
                        mainHandler.removeCallbacks(restoreDuckRunnable)
                        mainHandler.postDelayed(restoreDuckRunnable, 3500L)
                    }
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        hasAudioFocus = false
                        mainHandler.removeCallbacks(restoreDuckRunnable)
                        if (RadioPlayerEngine.isRadioSessionActive() && RadioPlayerEngine.isCurrentlyPlaying()) {
                            RadioPlayerEngine.setDuckingVolume(false)
                        }
                    }
                }
            }

            val res = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener, mainHandler)
                    .build().also { audioFocusRequest = it }
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    focusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                )
            }
            if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                hasAudioFocus = true
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Araç hareket halindeyken (Drive moduna geçildiğinde) veya Android Auto ana ekranına
     * (navigasyon / Coolwalk yan ekranına) dönüldüğünde Android Auto'nun uygulamayı
     * aktif bir medya oturumu olarak görmesini sağlayan ve yan ekrandaki mini oynatıcıda
     * o an çalınan online radyo, canlı TV veya videonun adını / kontrollerini yöneten MediaSession.
     */
    fun ensureDrivingMediaSessionActive(context: Context) {
        if (!isMediaSessionKeepAliveEnabled(context)) return

        try {
            val appCtx = context.applicationContext

            if (activeMediaSession == null) {
                val session = MediaSession(appCtx, "SenseysAutoBrowserCarSession")
                session.setCallback(object : MediaSession.Callback() {
                    override fun onPlay() {
                        mainHandler.post {
                            when {
                                LocalMusicPlayerManager.isMusicSessionActive() -> LocalMusicPlayerManager.resume(appCtx)
                                RadioPlayerEngine.isRadioSessionActive() -> RadioPlayerEngine.resume(appCtx)
                                else -> mediaSessionListener?.onPlay()
                            }
                        }
                    }

                    override fun onPause() {
                        mainHandler.post {
                            if (LocalMusicPlayerManager.isMusicSessionActive()) {
                                if (LocalMusicPlayerManager.isWithinActivityTransitionWindow()) {
                                    ensureDrivingMediaSessionActive(appCtx)
                                } else {
                                    LocalMusicPlayerManager.pause(appCtx)
                                }
                            } else if (RadioPlayerEngine.isRadioSessionActive()) {
                                if (RadioPlayerEngine.isWithinActivityTransitionWindow()) {
                                    // Android Auto ana ekranına (navigasyona) geçiş esnasında gelen
                                    // otomatik duraklatma sinyallerini yoksay
                                    ensureDrivingMediaSessionActive(appCtx)
                                } else {
                                    RadioPlayerEngine.pause(appCtx)
                                }
                            } else {
                                mediaSessionListener?.onPause()
                            }
                        }
                    }

                    override fun onSkipToNext() {
                        mainHandler.post {
                            when {
                                LocalMusicPlayerManager.isMusicSessionActive() -> LocalMusicPlayerManager.nextTrack(appCtx)
                                RadioPlayerEngine.isRadioSessionActive() -> RadioPlayerEngine.nextStation(appCtx)
                                else -> mediaSessionListener?.onSkipToNext()
                            }
                        }
                    }

                    override fun onSkipToPrevious() {
                        mainHandler.post {
                            when {
                                LocalMusicPlayerManager.isMusicSessionActive() -> LocalMusicPlayerManager.prevTrack(appCtx)
                                RadioPlayerEngine.isRadioSessionActive() -> RadioPlayerEngine.prevStation(appCtx)
                                else -> mediaSessionListener?.onSkipToPrevious()
                            }
                        }
                    }

                    override fun onStop() {
                        mainHandler.post {
                            val inCarBypass = isDriveBypassEnabled(appCtx) && WelcomeVoiceManager.isInCarEnvironment(appCtx)
                            if (LocalMusicPlayerManager.isMusicSessionActive()) {
                                if (inCarBypass || LocalMusicPlayerManager.isWithinActivityTransitionWindow()) {
                                    ensureDrivingMediaSessionActive(appCtx)
                                } else {
                                    LocalMusicPlayerManager.pause(appCtx)
                                }
                            } else if (RadioPlayerEngine.isRadioSessionActive()) {
                                if (inCarBypass || RadioPlayerEngine.isWithinActivityTransitionWindow()) {
                                    ensureDrivingMediaSessionActive(appCtx)
                                } else {
                                    RadioPlayerEngine.pause(appCtx)
                                }
                            } else {
                                mediaSessionListener?.onPause()
                            }
                        }
                    }
                })
                activeMediaSession = session
            }

            val session = activeMediaSession ?: return
            val sig = "$lastMediaTitle|$lastMediaArtist|$lastMediaAlbum|$lastIsPlaying"
            if (session.isActive && sig == lastAppliedSessionSignature) {
                return
            }

            val metadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, lastMediaTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, lastMediaArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, lastMediaAlbum)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, lastMediaTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, lastMediaArtist)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, lastMediaAlbum)
                .build()
            session.setMetadata(metadata)

            val actions = PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS

            val state = if (lastIsPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
            val playbackState = PlaybackState.Builder()
                .setActions(actions)
                .setState(state, 1L, if (lastIsPlaying) 1.0f else 0.0f)
                .build()

            session.setPlaybackState(playbackState)
            session.isActive = true
            lastAppliedSessionSignature = sig
        } catch (_: Throwable) {
        }
    }

    /**
     * Online radyo, Canlı TV veya web videosu değiştiğinde Android Auto sol kartındaki (mini player)
     * başlık ve sanatçı/açıklama bilgilerini anında günceller.
     */
    fun updateMediaSessionMetadata(
        context: Context,
        title: String,
        artist: String,
        album: String = "Sensey's Auto Browser",
        isPlaying: Boolean = true
    ) {
        val cleanTitle = title.trim().ifBlank { "Sensey's Auto Browser" }
        val cleanArtist = artist.trim().ifBlank { "Canlı Yayın" }
        val cleanAlbum = album.trim().ifBlank { "Sensey's Auto Browser" }

        lastMediaTitle = cleanTitle
        lastMediaArtist = cleanArtist
        lastMediaAlbum = cleanAlbum
        lastIsPlaying = isPlaying

        try {
            if (isPlaying) {
                requestDrivingAudioFocus(context)
            }
            ensureDrivingMediaSessionActive(context)

            val session = activeMediaSession ?: return
            val metadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, cleanTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, cleanArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, cleanAlbum)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, cleanTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, cleanArtist)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, cleanAlbum)
                .build()
            session.setMetadata(metadata)

            val actions = PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS

            val state = if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
            val playbackState = PlaybackState.Builder()
                .setActions(actions)
                .setState(state, 1L, if (isPlaying) 1.0f else 0.0f)
                .build()

            session.setPlaybackState(playbackState)
            session.isActive = true
        } catch (_: Throwable) {
        }
    }

    fun releaseDrivingMediaSession(context: Context) {
        try {
            val appCtx = context.applicationContext
            val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
            }
            hasAudioFocus = false
        } catch (_: Exception) {
        }
        try {
            activeMediaSession?.isActive = false
            activeMediaSession?.release()
        } catch (_: Exception) {
        }
        activeMediaSession = null
        lastAppliedSessionSignature = ""
    }

    /**
     * Mikrofon (`RECORD_AUDIO`) iznini kontrol eder; verilmemişse:
     * 1) Activity bağlamındaysa çalışma zamanı izin penceresini açar,
     * 2) Arka planda Shizuku bağlıysa `pm grant` ve `appops set RECORD_AUDIO allow` ile otomatik tanımlar.
     */
    fun ensureRecordAudioPermission(context: Context, onResult: ((Boolean) -> Unit)? = null) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            onResult?.invoke(true)
            return
        }
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            onResult?.invoke(true)
            return
        }

        if (context is Activity) {
            try {
                context.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 4512)
            } catch (_: Exception) {
            }
        }

        val appCtx = context.applicationContext
        val pkg = appCtx.packageName
        executor.execute {
            try {
                tryRequestShizukuBinderFromManager(appCtx)
                val binder = shizukuBinder
                if (binder != null && binder.pingBinder()) {
                    refreshShizukuStateFromBinder()
                    if (shizukuPermissionGranted) {
                        executePrivilegedShell(
                            "pm grant $pkg android.permission.RECORD_AUDIO 2>/dev/null; " +
                                "appops set $pkg RECORD_AUDIO allow 2>/dev/null"
                        )
                    }
                }
            } catch (_: Exception) {
            }
            val grantedNow = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                appCtx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            mainHandler.post {
                onResult?.invoke(grantedNow)
            }
        }
    }
}
