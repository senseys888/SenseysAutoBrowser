package com.app45.senseysbrowser

import android.Manifest
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * Telefondaki tüm müzikleri (MediaStore) ve kullanıcının seçtiği klasörleri (otomatik klasör gruplama
 * + Android SAF Özel Klasör Seçici) tarayan, "Tüm Müzikler" veya "Sadece Seçili Klasör" modunda
 * ExoPlayer + 5 Bant Süper Bass Ekolayzer + Arka Plan Servisi + Direksiyon Kumandası uyumuyla çalan motor.
 */
object LocalMusicPlayerManager {

    private const val PREFS_NAME = "senseys_local_music_prefs"
    private const val KEY_FAVORITE_IDS = "fav_track_ids"
    private const val KEY_CUSTOM_SAF_FOLDERS = "custom_saf_tree_uris"
    private const val KEY_SHUFFLE = "music_shuffle_enabled"
    private const val KEY_REPEAT_MODE = "music_repeat_mode" // "ALL", "ONE", "OFF"
    private const val KEY_LAST_TRACK_ID = "last_played_track_id"
    private const val KEY_LAST_SCOPE = "last_played_scope" // "ALL", "FAVS", "FOLDER:<id>"
    private const val KEY_ID3_META_CACHE = "saf_id3_meta_cache_v2"
    private const val KEY_DURATION_CACHE = "saf_duration_cache_v1"
    private const val ART_URL_PREFIX = "https://senseys.auto.local/music-art?id="
    private val NO_ART_BYTES = ByteArray(0)

    const val SCOPE_ALL = "ALL"
    const val SCOPE_FAVS = "FAVS"
    const val REPEAT_ALL = "ALL"
    const val REPEAT_ONE = "ONE"
    const val REPEAT_OFF = "OFF"

    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr"
    )

    private data class CachedId3Meta(
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long
    )

    data class MusicTrack(
        val id: String,
        val uriString: String,
        var title: String,
        var artist: String,
        var album: String,
        var albumArtUri: String,
        var durationMs: Long,
        val folderId: String,
        val folderName: String,
        val folderPath: String,
        val isCustomSaf: Boolean = false,
        val displayName: String = "",
        var needsId3Check: Boolean = false
    ) {
        fun toJson(isFav: Boolean): JSONObject {
            return JSONObject().apply {
                put("id", id)
                put("title", title)
                put("artist", artist)
                put("album", album)
                put("art", ART_URL_PREFIX + Uri.encode(id))
                put("durMs", durationMs)
                put("folderId", folderId)
                put("folderName", folderName)
                put("folderPath", folderPath)
                put("fav", isFav)
            }
        }
    }

    data class MusicFolder(
        val id: String,
        val name: String,
        val pathDisplay: String,
        val trackCount: Int,
        val isCustomSaf: Boolean,
        val safTreeUri: String = ""
    ) {
        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("id", id)
                put("name", name)
                put("path", pathDisplay)
                put("count", trackCount)
                put("isCustom", isCustomSaf)
                put("safUri", safTreeUri)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanExecutor = Executors.newSingleThreadExecutor()
    private val durationExecutor = Executors.newSingleThreadExecutor()
    private val safDurationCache = ConcurrentHashMap<String, Long>()
    private val id3MetaCache = ConcurrentHashMap<String, CachedId3Meta>()
    private val coverArtCache = object : LruCache<String, ByteArray>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int {
            return value.size.coerceAtLeast(16)
        }
    }

    /**
     * Düşük RAM veya manuel bellek temizleme sırasında aktif müzik çalımı bozmadan
     * kapak resmi ve ID3 önbelleklerini boşaltır; serbest bırakılan bayt miktarını döndürür.
     */
    fun trimMemoryCaches(): Long {
        var freedBytes = 0L
        try {
            freedBytes += coverArtCache.size().toLong().coerceAtLeast(0L)
            coverArtCache.evictAll()
        } catch (_: Throwable) {
        }
        try {
            freedBytes += (id3MetaCache.size * 256L) + (safDurationCache.size * 64L)
            id3MetaCache.clear()
            safDurationCache.clear()
        } catch (_: Throwable) {
        }
        return freedBytes
    }

    fun getCoverArtBytes(context: Context, trackId: String): ByteArray? {
        val cached = coverArtCache.get(trackId)
        if (cached != null) {
            return if (cached === NO_ART_BYTES) null else cached
        }

        val track = allTracks.firstOrNull { it.id == trackId }
            ?: currentTrack?.takeIf { it.id == trackId }
        if (track == null) {
            return null
        }

        // 1) Öncelik: MP3 dosyasının kendi içine gömülü ID3 kapak resmi (Senseys Music Player ile birebir aynı!)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, Uri.parse(track.uriString))
            val embeddedArt = retriever.embeddedPicture
            if (embeddedArt != null && embeddedArt.isNotEmpty()) {
                coverArtCache.put(trackId, embeddedArt)
                return embeddedArt
            }
        } catch (_: Exception) {
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        // 2) Yedek: ContentResolver loadThumbnail (Android 10+ MediaStore parçaları)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && track.uriString.startsWith("content://")) {
            try {
                val uri = Uri.parse(track.uriString)
                val bitmap = context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
                val baos = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                val bytes = baos.toByteArray()
                if (bytes.isNotEmpty()) {
                    coverArtCache.put(trackId, bytes)
                    return bytes
                }
            } catch (_: Exception) {
            }
        }

        // 3) Yedek: MediaStore albumArtUri (content://media/external/audio/albumart/<albumId>)
        if (track.albumArtUri.isNotBlank()) {
            try {
                val uri = Uri.parse(track.albumArtUri)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val bytes = stream.readBytes()
                    if (bytes.isNotEmpty()) {
                        coverArtCache.put(trackId, bytes)
                        return bytes
                    }
                }
            } catch (_: Exception) {
            }
        }

        coverArtCache.put(trackId, NO_ART_BYTES)
        return null
    }

    private val allTracks = CopyOnWriteArrayList<MusicTrack>()
    private val folderList = CopyOnWriteArrayList<MusicFolder>()
    private val activeQueue = CopyOnWriteArrayList<MusicTrack>()
    private val shuffleHistory = ArrayList<String>()

    @Volatile
    private var exoPlayer: ExoPlayer? = null

    @Volatile
    private var currentTrack: MusicTrack? = null

    @Volatile
    private var activeScope: String = SCOPE_ALL

    @Volatile
    private var isMusicActiveSession: Boolean = false

    @Volatile
    private var isPlayingState: Boolean = false

    @Volatile
    private var currentVolume: Float = 1.0f

    @Volatile
    private var lastActivityBackgroundTransitionTime: Long = 0L

    @Volatile
    private var attachedWebViewRef: WeakReference<WebView>? = null

    @Volatile
    private var hasScannedOnce: Boolean = false

    private val progressTickerRunnable = object : Runnable {
        override fun run() {
            pushProgressToWebView()
            if (isMusicActiveSession && isPlayingState && attachedWebViewRef?.get() != null) {
                mainHandler.postDelayed(this, 750L)
            }
        }
    }

    private val spectrumProcessor = SpectrumAudioProcessor()

    @Volatile
    private var isMusicHubVisible: Boolean = false

    @Volatile
    private var cachedAudioLatencyMs: Long = 45L

    @Volatile
    private var lastLatencyCheckMs: Long = 0L

    @Volatile
    private var isNoisyReceiverRegistered: Boolean = false

    @Volatile
    private var isAudioDeviceCallbackRegistered: Boolean = false

    private var registeredMonitorContext: Context? = null

    private fun isMediaHeadsetOrBtSinkType(type: Int): Boolean {
        return when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            26, // TYPE_BLE_HEADSET
            27, // TYPE_BLE_SPEAKER
            30, // TYPE_BLE_BROADCAST
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            22, // TYPE_USB_HEADSET
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            23  // TYPE_HEARING_AID
            -> true
            else -> false
        }
    }

    /**
     * Kablosuz Android Auto el sıkışmasında araç Bluetooth A2DP'den Android Auto Wi-Fi (REMOTE_SUBMIX)
     * ses kanalına geçerken müziğin kesilmemesi, ancak bunun dışındaki tüm kulaklık / Bluetooth kopmalarında
     * telefon hoparlörüne ses sızmadan anında duraklatılması için aktif AA ses kanalını kontrol eder.
     */
    private fun isAndroidAutoProjectionAudioActive(context: Context): Boolean {
        return try {
            if (!WelcomeVoiceManager.isInCarEnvironment(context)) return false
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                    it.isSink && it.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX
                }
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun hasAnyExternalMediaHeadsetConnected(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                    it.isSink && (isMediaHeadsetOrBtSinkType(it.type) || it.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX)
                }
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun pauseOnExternalAudioDisconnect(context: Context) {
        val appCtx = context.applicationContext
        lastLatencyCheckMs = 0L
        val action = Runnable {
            if (!isMusicActiveSession) return@Runnable
            val ep = exoPlayer
            val activelyPlaying = isPlayingState || ep?.isPlaying == true || ep?.playWhenReady == true
            if (!activelyPlaying) return@Runnable
            if (isAndroidAutoProjectionAudioActive(appCtx)) return@Runnable

            // Telefon hoparlörüne tek milisaniye bile ses kaçmaması için önce anında sessize alıp duraklat
            try {
                ep?.volume = 0f
                ep?.pause()
            } catch (_: Throwable) {
            }
            pause(appCtx)
            mainHandler.postDelayed({
                if (!isPlayingState) {
                    try {
                        exoPlayer?.volume = currentVolume
                    } catch (_: Throwable) {
                    }
                }
            }, 200L)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            mainHandler.post(action)
        }
    }

    private val audioBecomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && context != null) {
                pauseOnExternalAudioDisconnect(context)
            }
        }
    }

    private val audioOutputDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            lastLatencyCheckMs = 0L
            val ctx = registeredMonitorContext ?: return
            exoPlayer?.setHandleAudioBecomingNoisy(!isAndroidAutoProjectionAudioActive(ctx))
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
            lastLatencyCheckMs = 0L
            val ctx = registeredMonitorContext ?: return
            var mediaHeadsetRemoved = false
            var btScoRemoved = false
            for (dev in removedDevices) {
                if (!dev.isSink) continue
                if (isMediaHeadsetOrBtSinkType(dev.type)) {
                    mediaHeadsetRemoved = true
                    break
                } else if (dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    btScoRemoved = true
                }
            }
            if (mediaHeadsetRemoved || (btScoRemoved && !hasAnyExternalMediaHeadsetConnected(ctx))) {
                pauseOnExternalAudioDisconnect(ctx)
            }
        }
    }

    private fun ensureAudioDisconnectMonitorsRegistered(context: Context) {
        val appCtx = context.applicationContext
        registeredMonitorContext = appCtx
        if (!isNoisyReceiverRegistered) {
            try {
                val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(audioBecomingNoisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    appCtx.registerReceiver(audioBecomingNoisyReceiver, filter)
                }
                isNoisyReceiverRegistered = true
            } catch (_: Throwable) {
            }
        }
        if (!isAudioDeviceCallbackRegistered) {
            try {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null) {
                    am.registerAudioDeviceCallback(audioOutputDeviceCallback, mainHandler)
                    isAudioDeviceCallbackRegistered = true
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterAudioDisconnectMonitors(context: Context) {
        val appCtx = context.applicationContext
        if (isNoisyReceiverRegistered) {
            try {
                appCtx.unregisterReceiver(audioBecomingNoisyReceiver)
            } catch (_: Throwable) {
            }
            isNoisyReceiverRegistered = false
        }
        if (isAudioDeviceCallbackRegistered) {
            try {
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.unregisterAudioDeviceCallback(audioOutputDeviceCallback)
            } catch (_: Throwable) {
            }
            isAudioDeviceCallbackRegistered = false
        }
    }

    fun isMusicHubCurrentlyVisible(): Boolean = isMusicHubVisible

    fun setMusicHubVisible(visible: Boolean) {
        isMusicHubVisible = visible
        mainHandler.post {
            if (visible && isMusicActiveSession && isPlayingState) {
                mainHandler.removeCallbacks(spectrumTickerRunnable)
                mainHandler.post(spectrumTickerRunnable)
            } else if (!visible) {
                mainHandler.removeCallbacks(spectrumTickerRunnable)
            }
        }
    }

    /**
     * DefaultAudioSink.getCurrentPositionUs() zaten AudioTrack PCM tamponunu (250-750 ms) ve
     * Android Audio HAL zaman damgasını hesaba kattığı için yalnızca HAL sonrası kalan fiziksel
     * iletim farkını (Android Auto araç tamponu, Bluetooth sink DSP veya hoparlör çıkışı) döndürür.
     */
    private fun resolveAudioOutputDelayMs(context: Context?): Long {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLatencyCheckMs < 3000L) {
            return cachedAudioLatencyMs
        }
        lastLatencyCheckMs = now
        val ctx = context?.applicationContext ?: return cachedAudioLatencyMs
        cachedAudioLatencyMs = try {
            val isNativeAutomotive = try {
                ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)
            } catch (_: Exception) {
                false
            }
            val uiModeMgr = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            val isCarProjectionMode = !isNativeAutomotive &&
                (uiModeMgr?.currentModeType == Configuration.UI_MODE_TYPE_CAR)

            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            var hasRemoteSubmix = false
            var hasBtOutput = false

            if (am != null) {
                @Suppress("DEPRECATION")
                if (am.isBluetoothA2dpOn || am.isBluetoothScoOn) {
                    hasBtOutput = true
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                    for (dev in outs) {
                        when (dev.type) {
                            android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> hasRemoteSubmix = true
                            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                            26, // TYPE_BLE_HEADSET
                            27, // TYPE_BLE_SPEAKER
                            30  // TYPE_BLE_BROADCAST
                            -> hasBtOutput = true
                        }
                    }
                }
            }

            when {
                isCarProjectionMode || hasRemoteSubmix -> 115L
                hasBtOutput -> 85L
                isNativeAutomotive || AndroidAutoManager.isCarDevice(ctx) -> 45L
                else -> 25L
            }
        } catch (_: Exception) {
            45L
        }
        return cachedAudioLatencyMs
    }

    private val spectrumTickerRunnable = object : Runnable {
        override fun run() {
            if (!isMusicHubVisible) return
            pushSpectrumToWebView()
            if (isMusicHubVisible && isMusicActiveSession && isPlayingState && attachedWebViewRef?.get() != null) {
                mainHandler.postDelayed(this, 24L)
            }
        }
    }

    private fun pushSpectrumToWebView() {
        if (!isMusicHubVisible) return
        val wv = attachedWebViewRef?.get() ?: return

        val (lv, pulse) = if (isPlayingState) {
            SpectrumAudioProcessor.getSynchronizedSnapshot(resolveAudioOutputDelayMs(wv.context))
        } else {
            FloatArray(SpectrumAudioProcessor.BANDS) to 0f
        }
        val sb = StringBuilder("[")
        for (i in lv.indices) {
            if (i > 0) sb.append(',')
            sb.append((lv[i] * 100).toInt() / 100f)
        }
        sb.append(']')
        val pulseRounded = (pulse * 100).toInt() / 100f
        try {
            wv.evaluateJavascript(
                "if(typeof window.__onLocalMusicSpectrum==='function'){window.__onLocalMusicSpectrum($sb,$pulseRounded);}",
                null
            )
        } catch (_: Exception) {
        }
    }

    // --- İzin Kontrolü ---

    fun hasAudioPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    }

    fun requestAudioPermission(context: Context) {
        val appCtx = context.applicationContext
        // Shizuku aktifse sessizce izni tanımlamayı dene, değilse yardımcı ekranı aç
        val diag = AndroidAutoManager.inspectStatus(appCtx)
        if (diag.isShizukuRunning && diag.isShizukuPermissionGranted) {
            scanExecutor.execute {
                val pkg = appCtx.packageName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    AndroidAutoManager.executePrivilegedShell("pm grant $pkg android.permission.READ_MEDIA_AUDIO")
                } else {
                    AndroidAutoManager.executePrivilegedShell("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE")
                }
                if (hasAudioPermission(appCtx)) {
                    onPermissionOrFolderChanged(appCtx)
                } else {
                    MusicPermissionActivity.launchAudioPermissionOnPhone(appCtx)
                }
            }
        } else {
            MusicPermissionActivity.launchAudioPermissionOnPhone(appCtx)
        }
    }

    fun openSystemFolderPicker(context: Context) {
        MusicPermissionActivity.launchFolderPickerOnPhone(context.applicationContext)
    }

    fun onPermissionOrFolderChanged(context: Context) {
        scanLibraryAsync(context.applicationContext, forceRescan = true) {
            pushFullLibraryToWebView(context.applicationContext)
        }
    }

    fun attachWebView(context: Context, webView: WebView) {
        attachedWebViewRef = WeakReference(webView)
        isMusicHubVisible = true
        if (isMusicActiveSession && isPlayingState) {
            mainHandler.removeCallbacks(progressTickerRunnable)
            mainHandler.post(progressTickerRunnable)
            mainHandler.removeCallbacks(spectrumTickerRunnable)
            mainHandler.post(spectrumTickerRunnable)
        }
    }

    fun isMusicSessionActive(): Boolean = isMusicActiveSession

    fun isCurrentlyPlaying(): Boolean = isPlayingState

    fun markActivityBackgroundTransition(context: Context) {
        lastActivityBackgroundTransitionTime = SystemClock.elapsedRealtime()
        if (isMusicActiveSession && isPlayingState) {
            val tr = currentTrack ?: return
            AndroidAutoManager.requestDrivingAudioFocus(context)
            AndroidAutoManager.updateMediaSessionMetadata(
                context,
                tr.title,
                tr.artist,
                getActiveScopeDisplayLabel(context),
                true
            )
            RadioPlaybackService.startOrUpdate(
                context,
                tr.title,
                "${tr.artist} • ${getActiveScopeDisplayLabel(context)}",
                true
            )
        }
    }

    fun isWithinActivityTransitionWindow(): Boolean {
        val elapsed = SystemClock.elapsedRealtime() - lastActivityBackgroundTransitionTime
        return elapsed in 0..1100L
    }

    fun setDuckingVolume(duck: Boolean) {
        val target = if (duck) 0.55f else 1.0f
        currentVolume = target
        mainHandler.post {
            try {
                exoPlayer?.volume = target
            } catch (_: Throwable) {
            }
        }
    }

    // --- Ayarlar (Karışık Çal, Tekrar, Favoriler, Özel SAF Klasörleri) ---

    fun isShuffleEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHUFFLE, false)
    }

    fun toggleShuffle(context: Context): Boolean {
        val next = !isShuffleEnabled(context)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHUFFLE, next).apply()
        shuffleHistory.clear()
        pushPlaybackStateToWebView(context)
        return next
    }

    fun getRepeatMode(context: Context): String {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_REPEAT_MODE, REPEAT_ALL) ?: REPEAT_ALL
        return when (raw) {
            REPEAT_ALL, REPEAT_ONE, REPEAT_OFF -> raw
            else -> REPEAT_ALL
        }
    }

    fun cycleRepeatMode(context: Context): String {
        val next = when (getRepeatMode(context)) {
            REPEAT_ALL -> REPEAT_ONE
            REPEAT_ONE -> REPEAT_OFF
            else -> REPEAT_ALL
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_REPEAT_MODE, next).apply()
        mainHandler.post {
            applyPlayerRepeatMode(context)
            pushPlaybackStateToWebView(context)
        }
        return next
    }

    fun getFavoriteIds(context: Context): Set<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_FAVORITE_IDS, "") ?: ""
        return raw.split('|').map { it.trim() }.filter { it.isNotEmpty() }.toCollection(LinkedHashSet())
    }

    fun toggleFavoriteTrack(context: Context, trackId: String): Boolean {
        val favs = getFavoriteIds(context).toMutableSet()
        val nowFav = if (favs.contains(trackId)) {
            favs.remove(trackId)
            false
        } else {
            favs.add(trackId)
            true
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_FAVORITE_IDS, favs.joinToString("|")).apply()
        if (activeScope == SCOPE_FAVS) {
            rebuildActiveQueueForScope(context, SCOPE_FAVS)
        }
        pushPlaybackStateToWebView(context)
        return nowFav
    }

    private fun getSavedCustomSafUris(context: Context): MutableList<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_SAF_FOLDERS, "") ?: ""
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().toMutableList()
    }

    fun addCustomSafFolder(context: Context, treeUri: Uri) {
        val appCtx = context.applicationContext
        val uriStr = treeUri.toString()
        val list = getSavedCustomSafUris(appCtx)
        if (!list.contains(uriStr)) {
            list.add(0, uriStr)
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_CUSTOM_SAF_FOLDERS, list.joinToString("\n")).apply()
        }
        val targetFolderId = "SAF:$uriStr"
        scanLibraryAsync(appCtx, forceRescan = true) {
            mainHandler.post {
                playFolder(appCtx, targetFolderId, startTrackId = null, forceShuffle = null)
                pushFullLibraryToWebView(appCtx, autoSelectFolderId = targetFolderId)
            }
        }
    }

    fun removeCustomSafFolder(context: Context, safUriStr: String) {
        val appCtx = context.applicationContext
        val list = getSavedCustomSafUris(appCtx)
        if (list.remove(safUriStr)) {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_CUSTOM_SAF_FOLDERS, list.joinToString("\n")).apply()
        }
        if (activeScope == "FOLDER:SAF:$safUriStr") {
            activeScope = SCOPE_ALL
        }
        scanLibraryAsync(appCtx, forceRescan = true) {
            pushFullLibraryToWebView(appCtx)
        }
    }

    // --- Müzik Arşivi ve Klasör Tarama (MediaStore + SAF Klasörleri) ---

    fun scanLibraryAsync(
        context: Context,
        forceRescan: Boolean = false,
        onComplete: (() -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        if (!forceRescan && hasScannedOnce && allTracks.isNotEmpty()) {
            onComplete?.invoke()
            return
        }

        scanExecutor.execute {
            if (forceRescan) {
                id3MetaCache.clear()
                coverArtCache.evictAll()
            }
            loadPersistedDurationCache(appCtx)
            loadPersistedId3MetaCache(appCtx)
            val scannedTracks = ArrayList<MusicTrack>()
            val foldersMap = LinkedHashMap<String, MutableList<MusicTrack>>()
            val customSafMeta = LinkedHashMap<String, Pair<String, String>>() // folderId -> (name, safUri)
            val mediaMetaByTitleNorm = HashMap<String, Pair<Long, String>>()

            // 1) Önce MediaStore üzerinden telefondaki müzikleri tara (süre ve kapak eşleşmesi için)
            val mediaTracks = if (hasAudioPermission(appCtx)) {
                try {
                    queryMediaStoreAudio(appCtx)
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }

            for (mt in mediaTracks) {
                if (mt.durationMs > 0L) {
                    mediaMetaByTitleNorm[mt.title.lowercase(Locale.ROOT).trim()] = mt.durationMs to mt.albumArtUri
                }
            }

            // 2) Kullanıcının özel seçtiği SAF klasörlerini tara ve sürelerini eşleştir
            val unresolvedSafTracks = ArrayList<MusicTrack>()
            for (safUriStr in getSavedCustomSafUris(appCtx)) {
                try {
                    val treeUri = Uri.parse(safUriStr)
                    val folderName = resolveSafTreeDisplayName(treeUri)
                    val folderId = "SAF:$safUriStr"
                    val safTracks = scanSingleSafTree(appCtx, treeUri, folderId, folderName, mediaMetaByTitleNorm)
                    if (safTracks.isNotEmpty()) {
                        customSafMeta[folderId] = folderName to safUriStr
                        foldersMap.getOrPut(folderId) { ArrayList() }.addAll(safTracks)
                        scannedTracks.addAll(safTracks)
                        for (st in safTracks) {
                            if (st.needsId3Check || st.durationMs <= 0L) unresolvedSafTracks.add(st)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            // 3) MediaStore klasörlerini ekle
            for (t in mediaTracks) {
                foldersMap.getOrPut(t.folderId) { ArrayList() }.add(t)
                scannedTracks.add(t)
            }

            val trCollator = java.text.Collator.getInstance(Locale.forLanguageTag("tr-TR"))
            scannedTracks.sortWith { a, b -> trCollator.compare(a.title, b.title) }

            val builtFolders = ArrayList<MusicFolder>()
            for ((fId, list) in foldersMap) {
                if (list.isEmpty()) continue
                val safInfo = customSafMeta[fId]
                if (safInfo != null) {
                    builtFolders.add(
                        MusicFolder(
                            id = fId,
                            name = safInfo.first,
                            pathDisplay = "Özel Seçilen Klasör",
                            trackCount = list.size,
                            isCustomSaf = true,
                            safTreeUri = safInfo.second
                        )
                    )
                } else {
                    val sample = list.first()
                    builtFolders.add(
                        MusicFolder(
                            id = fId,
                            name = sample.folderName,
                            pathDisplay = sample.folderPath,
                            trackCount = list.size,
                            isCustomSaf = false
                        )
                    )
                }
            }

            builtFolders.sortWith { a, b ->
                when {
                    a.isCustomSaf != b.isCustomSaf -> if (a.isCustomSaf) -1 else 1
                    else -> trCollator.compare(a.name, b.name)
                }
            }

            allTracks.clear()
            allTracks.addAll(scannedTracks)
            folderList.clear()
            folderList.addAll(builtFolders)
            hasScannedOnce = true

            restoreLastSessionIfIdle(appCtx)
            rebuildActiveQueueForScope(appCtx, activeScope)

            mainHandler.post {
                onComplete?.invoke()
            }

            if (unresolvedSafTracks.isNotEmpty()) {
                resolveMissingSafMetaInBackground(appCtx, unresolvedSafTracks)
            }
        }
    }

    private fun loadPersistedDurationCache(appCtx: Context) {
        if (safDurationCache.isNotEmpty()) return
        try {
            val raw = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DURATION_CACHE, null) ?: return
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optLong(k, 0L)
                if (v > 0L) safDurationCache[k] = v
            }
        } catch (_: Exception) {
        }
    }

    private fun savePersistedDurationCache(appCtx: Context) {
        try {
            val obj = JSONObject()
            for ((k, v) in safDurationCache) {
                if (v > 0L) obj.put(k, v)
            }
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_DURATION_CACHE, obj.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun loadPersistedId3MetaCache(appCtx: Context) {
        if (id3MetaCache.isNotEmpty()) return
        try {
            val raw = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ID3_META_CACHE, null) ?: return
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val uri = keys.next()
                val obj = root.optJSONObject(uri) ?: continue
                val title = obj.optString("title", "")
                val artist = obj.optString("artist", "")
                val album = obj.optString("album", "")
                val dur = obj.optLong("dur", 0L)
                if (title.isNotBlank()) {
                    id3MetaCache[uri] = CachedId3Meta(title, artist, album, dur)
                    if (dur > 0L) {
                        safDurationCache[uri] = dur
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun savePersistedId3MetaCache(appCtx: Context) {
        try {
            val root = JSONObject()
            for ((uri, meta) in id3MetaCache) {
                val obj = JSONObject().apply {
                    put("title", meta.title)
                    put("artist", meta.artist)
                    put("album", meta.album)
                    put("dur", meta.durationMs)
                }
                root.put(uri, obj)
            }
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_ID3_META_CACHE, root.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun resolveMissingSafMetaInBackground(appCtx: Context, tracksToResolve: List<MusicTrack>) {
        durationExecutor.execute {
            val updatedBatch = JSONObject()
            var countSincePush = 0
            val retriever = MediaMetadataRetriever()
            try {
                for (tr in tracksToResolve) {
                    val cachedMeta = id3MetaCache[tr.uriString]
                    if (cachedMeta != null && cachedMeta.title.isNotBlank()) {
                        tr.title = cachedMeta.title
                        tr.artist = cachedMeta.artist
                        tr.album = cachedMeta.album
                        if (cachedMeta.durationMs > 0L) tr.durationMs = cachedMeta.durationMs
                        val trackObj = JSONObject().apply {
                            put("durMs", tr.durationMs)
                            put("title", tr.title)
                            put("artist", tr.artist)
                            put("album", tr.album)
                        }
                        updatedBatch.put(tr.id, trackObj)
                        continue
                    }
                    try {
                        retriever.setDataSource(appCtx, Uri.parse(tr.uriString))
                        val titleTag = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
                        val artistTag = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
                        val albumTag = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()
                        val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        val dur = durStr?.toLongOrNull() ?: 0L

                        var metaChanged = false
                        if (!titleTag.isNullOrBlank()) {
                            tr.title = titleTag
                            metaChanged = true
                        }
                        if (!artistTag.isNullOrBlank() && !artistTag.equals("<unknown>", ignoreCase = true)) {
                            tr.artist = artistTag
                            metaChanged = true
                        }
                        if (!albumTag.isNullOrBlank()) {
                            tr.album = albumTag
                            metaChanged = true
                        }
                        if (dur > 0L) {
                            tr.durationMs = dur
                            safDurationCache[tr.uriString] = dur
                            metaChanged = true
                        }

                        if (metaChanged) {
                            id3MetaCache[tr.uriString] = CachedId3Meta(tr.title, tr.artist, tr.album, tr.durationMs)
                            val trackObj = JSONObject().apply {
                                put("durMs", tr.durationMs)
                                put("title", tr.title)
                                put("artist", tr.artist)
                                put("album", tr.album)
                            }
                            updatedBatch.put(tr.id, trackObj)
                            countSincePush++
                            if (countSincePush >= 10) {
                                countSincePush = 0
                                pushResolvedDurationsToWebView(updatedBatch.toString())
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }
            if (updatedBatch.length() > 0) {
                savePersistedDurationCache(appCtx)
                savePersistedId3MetaCache(appCtx)
                try {
                    val trCollator = Collator.getInstance(Locale.forLanguageTag("tr-TR"))
                    val resorted = ArrayList(allTracks)
                    resorted.sortWith { a, b -> trCollator.compare(a.title, b.title) }
                    allTracks.clear()
                    allTracks.addAll(resorted)
                    rebuildActiveQueueForScope(appCtx, activeScope)
                } catch (_: Exception) {
                }
                pushResolvedDurationsToWebView(updatedBatch.toString())
                pushPlaybackStateToWebView(appCtx)
            }
        }
    }

    private fun pushResolvedDurationsToWebView(batchJsonStr: String) {
        val wv = attachedWebViewRef?.get() ?: return
        val quoted = JSONObject.quote(batchJsonStr)
        mainHandler.post {
            try {
                wv.evaluateJavascript(
                    "if(typeof window.__onTrackDurationsResolved==='function'){window.__onTrackDurationsResolved($quoted);}",
                    null
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun queryMediaStoreAudio(appCtx: Context): List<MusicTrack> {
        val list = ArrayList<MusicTrack>()
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val hasRelPath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (hasRelPath) {
            cols.add(MediaStore.Audio.Media.RELATIVE_PATH)
        } else {
            @Suppress("DEPRECATION")
            cols.add(MediaStore.Audio.Media.DATA)
        }

        val selection = "${MediaStore.Audio.Media.DURATION} >= 8000"
        appCtx.contentResolver.query(
            uri,
            cols.toTypedArray(),
            selection,
            null,
            "${MediaStore.Audio.Media.TITLE} ASC"
        )?.use { cursor ->
            val idxId = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val idxTitle = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val idxArtist = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val idxAlbum = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val idxAlbumId = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val idxDur = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val idxDisp = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val idxPath = if (hasRelPath) {
                cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
            }

            val artBase = Uri.parse("content://media/external/audio/albumart")

            while (cursor.moveToNext()) {
                val mediaId = cursor.getLong(idxId)
                val dispName = cursor.getString(idxDisp).orEmpty()
                val rawTitle = cursor.getString(idxTitle).orEmpty().trim()
                val rawArtist = cursor.getString(idxArtist).orEmpty().trim()
                val rawAlbum = cursor.getString(idxAlbum).orEmpty().trim()
                val albumId = cursor.getLong(idxAlbumId)
                val durMs = cursor.getLong(idxDur)
                val rawPath = if (idxPath >= 0) cursor.getString(idxPath).orEmpty() else ""

                val (folderName, folderPath) = extractFolderFromPath(rawPath, hasRelPath)
                // Zil sesi / bildirim sesi sistem klasörlerini atla
                val lowerPath = folderPath.lowercase(Locale.ROOT)
                if (lowerPath.contains("ringtones") ||
                    lowerPath.contains("notifications") ||
                    lowerPath.contains("alarms") ||
                    lowerPath.contains("whatsapp voice notes")
                ) {
                    continue
                }

                val cleanTitle = rawTitle.ifBlank {
                    dispName.substringBeforeLast('.').ifBlank { "Bilinmeyen Şarkı" }
                }
                val cleanArtist = if (rawArtist.isBlank() || rawArtist.equals("<unknown>", ignoreCase = true)) {
                    folderName
                } else {
                    rawArtist
                }
                val trackUri = ContentUris.withAppendedId(uri, mediaId).toString()
                val artUri = if (albumId > 0L) ContentUris.withAppendedId(artBase, albumId).toString() else ""
                val folderId = "MS:${folderPath.lowercase(Locale.forLanguageTag("tr-TR"))}"

                list.add(
                    MusicTrack(
                        id = "ms_$mediaId",
                        uriString = trackUri,
                        title = cleanTitle,
                        artist = cleanArtist,
                        album = rawAlbum,
                        albumArtUri = artUri,
                        durationMs = durMs,
                        folderId = folderId,
                        folderName = folderName,
                        folderPath = folderPath,
                        isCustomSaf = false
                    )
                )
            }
        }
        return list
    }

    private fun extractFolderFromPath(rawPath: String, isRelativePath: Boolean): Pair<String, String> {
        if (rawPath.isBlank()) return "Müzikler" to "Dahili Hafıza"
        return if (isRelativePath) {
            val trimmed = rawPath.trim('/').trim('\\')
            if (trimmed.isEmpty()) {
                "Dahili Hafıza" to "Dahili Hafıza"
            } else {
                val name = trimmed.substringAfterLast('/').substringAfterLast('\\').ifBlank { trimmed }
                name to trimmed
            }
        } else {
            val parent = File(rawPath).parentFile
            val name = parent?.name?.takeIf { it.isNotBlank() } ?: "Müzikler"
            val displayPath = parent?.absolutePath
                ?.replace("/storage/emulated/0/", "")
                ?.trim('/')
                .orEmpty()
                .ifBlank { name }
            name to displayPath
        }
    }

    private fun resolveSafTreeDisplayName(treeUri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val afterColon = docId.substringAfter(':', docId).trim('/')
            if (afterColon.isBlank()) {
                "Ana Hafıza"
            } else {
                afterColon.substringAfterLast('/').ifBlank { afterColon }
            }
        } catch (_: Exception) {
            "Seçilen Klasör"
        }
    }

    private fun scanSingleSafTree(
        appCtx: Context,
        treeUri: Uri,
        folderId: String,
        folderName: String,
        mediaMetaByTitleNorm: Map<String, Pair<Long, String>>
    ): List<MusicTrack> {
        val results = ArrayList<MusicTrack>()
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            return results
        }
        walkSafDirectory(appCtx, treeUri, rootDocId, folderId, folderName, mediaMetaByTitleNorm, depth = 0, out = results)
        return results
    }

    private fun walkSafDirectory(
        appCtx: Context,
        treeUri: Uri,
        parentDocId: String,
        folderId: String,
        folderName: String,
        mediaMetaByTitleNorm: Map<String, Pair<Long, String>>,
        depth: Int,
        out: MutableList<MusicTrack>
    ) {
        if (depth > 3 || out.size >= 1500) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        try {
            appCtx.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val dispName = cursor.getString(1).orEmpty()
                    val mime = cursor.getString(2).orEmpty()

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walkSafDirectory(appCtx, treeUri, docId, folderId, folderName, mediaMetaByTitleNorm, depth + 1, out)
                    } else {
                        val ext = dispName.substringAfterLast('.', "").lowercase(Locale.US)
                        if (mime.startsWith("audio/") || ext in AUDIO_EXTENSIONS) {
                            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            val uriStr = fileUri.toString()
                            val cachedMeta = id3MetaCache[uriStr]

                            val finalTitle: String
                            val finalArtist: String
                            val finalAlbum: String
                            val finalDur: Long
                            val needsCheck: Boolean

                            if (cachedMeta != null && cachedMeta.title.isNotBlank()) {
                                finalTitle = cachedMeta.title
                                finalArtist = cachedMeta.artist
                                finalAlbum = cachedMeta.album
                                finalDur = cachedMeta.durationMs
                                needsCheck = false
                            } else {
                                val rawBase = dispName.substringBeforeLast('.').ifBlank { dispName }
                                val (parsedArtist, parsedTitle) = splitArtistAndTitleFromFileName(rawBase, folderName)
                                val matchedMeta = mediaMetaByTitleNorm[parsedTitle.lowercase(Locale.ROOT).trim()]
                                    ?: mediaMetaByTitleNorm[rawBase.lowercase(Locale.ROOT).trim()]
                                finalTitle = parsedTitle
                                finalArtist = parsedArtist
                                finalAlbum = folderName
                                finalDur = safDurationCache[uriStr] ?: matchedMeta?.first ?: 0L
                                needsCheck = true
                            }

                            val matchedMeta = mediaMetaByTitleNorm[finalTitle.lowercase(Locale.ROOT).trim()]
                                ?: mediaMetaByTitleNorm[dispName.substringBeforeLast('.').lowercase(Locale.ROOT).trim()]
                            val matchedArt = matchedMeta?.second.orEmpty()
                            out.add(
                                MusicTrack(
                                    id = "saf_${docId.hashCode()}_${dispName.hashCode()}",
                                    uriString = uriStr,
                                    title = finalTitle,
                                    artist = finalArtist,
                                    album = finalAlbum,
                                    albumArtUri = matchedArt,
                                    durationMs = finalDur,
                                    folderId = folderId,
                                    folderName = folderName,
                                    folderPath = "Seçilen Klasör: $folderName",
                                    isCustomSaf = true,
                                    displayName = dispName,
                                    needsId3Check = needsCheck
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun splitArtistAndTitleFromFileName(baseName: String, fallbackArtist: String): Pair<String, String> {
        val cleaned = baseName.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
        val dashIdx = cleaned.indexOf(" - ")
        return if (dashIdx in 2..(cleaned.length - 3)) {
            val artist = cleaned.substring(0, dashIdx).trim()
            val title = cleaned.substring(dashIdx + 3).trim()
            artist to title
        } else {
            fallbackArtist to cleaned
        }
    }

    private fun restoreLastSessionIfIdle(appCtx: Context) {
        if (currentTrack != null || allTracks.isEmpty()) return
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedScope = prefs.getString(KEY_LAST_SCOPE, SCOPE_ALL) ?: SCOPE_ALL
        val savedTrackId = prefs.getString(KEY_LAST_TRACK_ID, null)
        activeScope = savedScope
        rebuildActiveQueueForScope(appCtx, activeScope)
        currentTrack = activeQueue.firstOrNull { it.id == savedTrackId }
            ?: allTracks.firstOrNull { it.id == savedTrackId }
            ?: activeQueue.firstOrNull()
    }

    private fun rebuildActiveQueueForScope(context: Context, scope: String) {
        val chosen = when {
            scope == SCOPE_ALL -> allTracks.toList()
            scope == SCOPE_FAVS -> {
                val favs = getFavoriteIds(context)
                allTracks.filter { favs.contains(it.id) }
            }
            scope.startsWith("FOLDER:") -> {
                val fId = scope.removePrefix("FOLDER:")
                allTracks.filter { it.folderId == fId }
            }
            else -> allTracks.toList()
        }
        activeQueue.clear()
        if (chosen.isNotEmpty()) {
            activeQueue.addAll(chosen)
        } else {
            activeScope = SCOPE_ALL
            activeQueue.addAll(allTracks)
        }
    }

    fun getActiveScopeDisplayLabel(context: Context): String {
        return when {
            activeScope == SCOPE_ALL -> "Tüm Müzikler (${activeQueue.size})"
            activeScope == SCOPE_FAVS -> "Favori Şarkılar (${activeQueue.size})"
            activeScope.startsWith("FOLDER:") -> {
                val fId = activeScope.removePrefix("FOLDER:")
                val fName = folderList.firstOrNull { it.id == fId }?.name
                    ?: activeQueue.firstOrNull()?.folderName
                    ?: "Klasör"
                "Klasör: $fName (${activeQueue.size})"
            }
            else -> "Müzik Çalar"
        }
    }

    // --- Oynatma Kontrolleri (Tüm Müzikler / Sadece Seçili Klasör / Favoriler) ---

    fun playAll(context: Context, startTrackId: String? = null, forceShuffle: Boolean? = null) {
        playInScope(context, SCOPE_ALL, startTrackId, forceShuffle)
    }

    fun playFolder(
        context: Context,
        folderId: String,
        startTrackId: String? = null,
        forceShuffle: Boolean? = null
    ) {
        playInScope(context, "FOLDER:$folderId", startTrackId, forceShuffle)
    }

    fun playFavorites(context: Context, startTrackId: String? = null) {
        playInScope(context, SCOPE_FAVS, startTrackId, null)
    }

    fun playInScope(
        context: Context,
        scope: String,
        startTrackId: String? = null,
        forceShuffle: Boolean? = null
    ) {
        val appCtx = context.applicationContext
        if (forceShuffle != null) {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SHUFFLE, forceShuffle).apply()
        }
        activeScope = scope
        rebuildActiveQueueForScope(appCtx, scope)
        if (activeQueue.isEmpty()) return

        val target = when {
            !startTrackId.isNullOrBlank() -> activeQueue.firstOrNull { it.id == startTrackId } ?: activeQueue.first()
            isShuffleEnabled(appCtx) -> activeQueue[Random.nextInt(activeQueue.size)]
            else -> activeQueue.first()
        }
        startTrackPlayback(appCtx, target)
    }

    @OptIn(UnstableApi::class)
    private fun ensureExoPlayerOnMain(appCtx: Context): ExoPlayer {
        exoPlayer?.let { return it }
        val audioAttrs = Media3AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val renderersFactory = object : DefaultRenderersFactory(appCtx) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val baseSink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(spectrumProcessor))
                    .build()
                return object : ForwardingAudioSink(baseSink) {
                    override fun handleBuffer(
                        buffer: ByteBuffer,
                        presentationTimeUs: Long,
                        encodedAccessUnitCount: Int
                    ): Boolean {
                        spectrumProcessor.onSinkInputBuffer(buffer, presentationTimeUs)
                        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                    }

                    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                        val posUs = super.getCurrentPositionUs(sourceEnded)
                        if (posUs != AudioSink.CURRENT_POSITION_NOT_SET) {
                            SpectrumAudioProcessor.updateAudiblePositionUs(posUs)
                        }
                        return posUs
                    }

                    override fun play() {
                        super.play()
                        SpectrumAudioProcessor.onSinkPlay()
                    }

                    override fun pause() {
                        SpectrumAudioProcessor.onSinkPause()
                        super.pause()
                    }

                    override fun flush() {
                        super.flush()
                        SpectrumAudioProcessor.onSinkFlush()
                    }

                    override fun reset() {
                        super.reset()
                        SpectrumAudioProcessor.onSinkReset()
                    }
                }
            }
        }

        val player = ExoPlayer.Builder(appCtx, renderersFactory)
            .setAudioAttributes(audioAttrs, false)
            .setHandleAudioBecomingNoisy(!isAndroidAutoProjectionAudioActive(appCtx))
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    onCurrentTrackEnded(appCtx)
                } else if (playbackState == Player.STATE_READY) {
                    val cur = currentTrack
                    val pDur = player.duration
                    if (cur != null && cur.durationMs <= 0L && pDur != C.TIME_UNSET && pDur > 0L) {
                        cur.durationMs = pDur
                        safDurationCache[cur.uriString] = pDur
                    }
                    pushPlaybackStateToWebView(appCtx)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) {
                    try {
                        player.volume = currentVolume
                    } catch (_: Throwable) {
                    }
                }
                if (isMusicActiveSession) {
                    isPlayingState = isPlaying
                    syncSystemMediaAndService(appCtx)
                    pushPlaybackStateToWebView(appCtx)
                    if (isPlaying) {
                        mainHandler.removeCallbacks(progressTickerRunnable)
                        mainHandler.post(progressTickerRunnable)
                        mainHandler.removeCallbacks(spectrumTickerRunnable)
                        mainHandler.post(spectrumTickerRunnable)
                    } else {
                        mainHandler.removeCallbacks(spectrumTickerRunnable)
                        pushSpectrumToWebView()
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // Bozuk bir ses dosyasına denk gelirse sonraki şarkıya geç
                if (isMusicActiveSession && activeQueue.size > 1) {
                    mainHandler.postDelayed({ nextTrack(appCtx) }, 250L)
                }
            }
        })

        exoPlayer = player
        applyPlayerRepeatMode(appCtx)
        return player
    }

    private fun applyPlayerRepeatMode(context: Context) {
        val ep = exoPlayer ?: return
        ep.repeatMode = if (getRepeatMode(context) == REPEAT_ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
    }

    private fun startTrackPlayback(appCtx: Context, track: MusicTrack) {
        mainHandler.post {
            // Online radyo çalıyorsa çakışmaması için kapat
            if (RadioPlayerEngine.isRadioSessionActive() || RadioPlayerEngine.isCurrentlyPlaying()) {
                RadioPlayerEngine.stop(appCtx)
            }

            currentTrack = track
            isMusicActiveSession = true
            isPlayingState = true
            shuffleHistory.remove(track.id)
            shuffleHistory.add(track.id)
            if (shuffleHistory.size > 100) {
                shuffleHistory.removeAt(0)
            }

            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_TRACK_ID, track.id)
                .putString(KEY_LAST_SCOPE, activeScope)
                .apply()

            ensureAudioDisconnectMonitorsRegistered(appCtx)
            AndroidAutoManager.requestDrivingAudioFocus(appCtx)
            val player = ensureExoPlayerOnMain(appCtx)
            player.setHandleAudioBecomingNoisy(!isAndroidAutoProjectionAudioActive(appCtx))
            applyPlayerRepeatMode(appCtx)
            player.volume = currentVolume
            player.setMediaItem(MediaItem.fromUri(Uri.parse(track.uriString)))
            player.prepare()
            player.play()

            syncSystemMediaAndService(appCtx)
            pushPlaybackStateToWebView(appCtx)
            mainHandler.removeCallbacks(progressTickerRunnable)
            mainHandler.post(progressTickerRunnable)
            mainHandler.removeCallbacks(spectrumTickerRunnable)
            mainHandler.post(spectrumTickerRunnable)
        }
    }

    private fun onCurrentTrackEnded(appCtx: Context) {
        val rep = getRepeatMode(appCtx)
        if (rep == REPEAT_ONE) {
            exoPlayer?.seekTo(0L)
            exoPlayer?.play()
            return
        }
        if (activeQueue.isEmpty()) return
        val cur = currentTrack
        val curIdx = activeQueue.indexOfFirst { it.id == cur?.id }
        if (!isShuffleEnabled(appCtx) && rep == REPEAT_OFF && curIdx == activeQueue.lastIndex) {
            isPlayingState = false
            syncSystemMediaAndService(appCtx)
            pushPlaybackStateToWebView(appCtx)
            return
        }
        nextTrack(appCtx)
    }

    fun togglePlayPause(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            val ep = exoPlayer
            if (ep != null && isMusicActiveSession && currentTrack != null) {
                if (ep.isPlaying) {
                    pause(appCtx)
                } else {
                    resume(appCtx)
                }
            } else {
                val target = currentTrack ?: activeQueue.firstOrNull() ?: allTracks.firstOrNull()
                if (target != null) {
                    startTrackPlayback(appCtx, target)
                }
            }
        }
    }

    fun resume(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            val tr = currentTrack ?: activeQueue.firstOrNull() ?: allTracks.firstOrNull() ?: return@post
            if (RadioPlayerEngine.isRadioSessionActive()) {
                RadioPlayerEngine.stop(appCtx)
            }
            isMusicActiveSession = true
            isPlayingState = true
            val ep = exoPlayer
            if (ep != null && ep.mediaItemCount > 0) {
                ensureAudioDisconnectMonitorsRegistered(appCtx)
                AndroidAutoManager.requestDrivingAudioFocus(appCtx)
                ep.setHandleAudioBecomingNoisy(!isAndroidAutoProjectionAudioActive(appCtx))
                ep.volume = currentVolume
                ep.play()
                syncSystemMediaAndService(appCtx)
                pushPlaybackStateToWebView(appCtx)
                mainHandler.removeCallbacks(progressTickerRunnable)
                mainHandler.post(progressTickerRunnable)
                mainHandler.removeCallbacks(spectrumTickerRunnable)
                mainHandler.post(spectrumTickerRunnable)
            } else {
                startTrackPlayback(appCtx, tr)
            }
        }
    }

    fun pause(context: Context) {
        val appCtx = context.applicationContext
        val doPause = Runnable {
            isPlayingState = false
            exoPlayer?.pause()
            mainHandler.removeCallbacks(spectrumTickerRunnable)
            pushSpectrumToWebView()
            syncSystemMediaAndService(appCtx)
            pushPlaybackStateToWebView(appCtx)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            doPause.run()
        } else {
            mainHandler.post(doPause)
        }
    }

    fun stop(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            val wasActive = isMusicActiveSession
            isMusicActiveSession = false
            isPlayingState = false
            unregisterAudioDisconnectMonitors(appCtx)
            mainHandler.removeCallbacks(progressTickerRunnable)
            mainHandler.removeCallbacks(spectrumTickerRunnable)
            pushSpectrumToWebView()
            try {
                exoPlayer?.stop()
                exoPlayer?.release()
            } catch (_: Throwable) {
            }
            exoPlayer = null
            if (wasActive && !RadioPlayerEngine.isRadioSessionActive()) {
                RadioPlaybackService.stopService(appCtx)
            }
            pushPlaybackStateToWebView(appCtx)
        }
    }

    fun nextTrack(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            if (activeQueue.isEmpty()) {
                rebuildActiveQueueForScope(appCtx, activeScope)
            }
            if (activeQueue.isEmpty()) return@post

            val curId = currentTrack?.id
            val next = if (isShuffleEnabled(appCtx) && activeQueue.size > 1) {
                val candidates = activeQueue.filter { it.id != curId && !shuffleHistory.takeLast(minOf(8, activeQueue.size - 1)).contains(it.id) }
                val pool = candidates.ifEmpty { activeQueue.filter { it.id != curId } }
                pool[Random.nextInt(pool.size)]
            } else {
                val idx = activeQueue.indexOfFirst { it.id == curId }
                val nextIdx = if (idx < 0 || idx >= activeQueue.lastIndex) 0 else idx + 1
                activeQueue[nextIdx]
            }
            startTrackPlayback(appCtx, next)
        }
    }

    fun prevTrack(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            val ep = exoPlayer
            // Şarkının 4. saniyesini geçtiyse başa sar; başındaysa önceki şarkıya dön
            if (ep != null && ep.currentPosition > 4000L) {
                ep.seekTo(0L)
                pushProgressToWebView()
                return@post
            }
            if (activeQueue.isEmpty()) {
                rebuildActiveQueueForScope(appCtx, activeScope)
            }
            if (activeQueue.isEmpty()) return@post

            val curId = currentTrack?.id
            val idx = activeQueue.indexOfFirst { it.id == curId }
            val prevIdx = if (idx <= 0) activeQueue.lastIndex else idx - 1
            startTrackPlayback(appCtx, activeQueue[prevIdx])
        }
    }

    fun seekToMs(context: Context, positionMs: Long) {
        mainHandler.post {
            val ep = exoPlayer ?: return@post
            val dur = ep.duration.takeIf { it > 0L } ?: (currentTrack?.durationMs ?: 0L)
            val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            ep.seekTo(clamped)
            pushProgressToWebView()
        }
    }

    fun findAndPlayByVoiceQuery(context: Context, normalizedQuery: String): MusicTrack? {
        val cleaned = normalizedQuery
            .replace(Regex("\\b(muzik|müzik|sarki|şarkı|parca|parça|cal|çal|oynat|baslat|başlat|ac|aç)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.length < 2 || allTracks.isEmpty()) return null

        // Önce klasör adı eşleşmesi var mı bak (Örn: "Arabesk klasörünü çal")
        for (folder in folderList) {
            val fNorm = TurkeyLocationsData.normalizeSearchKey(folder.name)
            if (fNorm.isNotEmpty() && (fNorm == cleaned || cleaned.contains(fNorm))) {
                playFolder(context, folder.id)
                return activeQueue.firstOrNull()
            }
        }

        // Şarkı veya sanatçı eşleşmesi
        var best: MusicTrack? = null
        var bestScore = 0
        for (tr in allTracks) {
            val tNorm = TurkeyLocationsData.normalizeSearchKey(tr.title)
            val aNorm = TurkeyLocationsData.normalizeSearchKey(tr.artist)
            val combined = "$aNorm $tNorm"
            val score = when {
                tNorm == cleaned || aNorm == cleaned -> 1000
                tNorm.contains(cleaned) -> 850
                aNorm.contains(cleaned) -> 800
                combined.contains(cleaned) -> 720
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                best = tr
            }
        }
        if (best != null && bestScore >= 700) {
            playAll(context, startTrackId = best.id)
            return best
        }
        return null
    }

    private fun syncSystemMediaAndService(appCtx: Context) {
        val tr = currentTrack ?: return
        val scopeLabel = getActiveScopeDisplayLabel(appCtx)
        AndroidAutoManager.updateMediaSessionMetadata(
            appCtx,
            tr.title,
            tr.artist,
            scopeLabel,
            isPlayingState
        )
        RadioPlaybackService.startOrUpdate(
            appCtx,
            tr.title,
            "${tr.artist} • $scopeLabel",
            isPlayingState
        )
    }

    // --- WebView JSON Köprüsü ve Canlı Durum İletimi ---

    fun buildPlaybackStateJson(context: Context): JSONObject {
        val ep = exoPlayer
        val tr = currentTrack
        val favs = getFavoriteIds(context)
        val posMs = try { ep?.currentPosition?.coerceAtLeast(0L) ?: 0L } catch (_: Exception) { 0L }
        val durMs = try {
            val playerDur = ep?.duration ?: C.TIME_UNSET
            if (playerDur != C.TIME_UNSET && playerDur > 0L) playerDur else (tr?.durationMs ?: 0L)
        } catch (_: Exception) {
            tr?.durationMs ?: 0L
        }

        return JSONObject().apply {
            put("isActive", isMusicActiveSession)
            put("isPlaying", isPlayingState)
            put("activeScope", activeScope)
            put("scopeLabel", getActiveScopeDisplayLabel(context))
            put("shuffle", isShuffleEnabled(context))
            put("repeat", getRepeatMode(context))
            put("posMs", posMs)
            put("durMs", durMs)
            if (tr != null) {
                put("currentTrack", tr.toJson(favs.contains(tr.id)))
            } else {
                put("currentTrack", JSONObject.NULL)
            }
        }
    }

    private fun buildFullLibraryJson(context: Context, autoSelectFolderId: String? = null): String {
        val favs = getFavoriteIds(context)
        val tracksArr = JSONArray()
        for (t in allTracks) {
            tracksArr.put(t.toJson(favs.contains(t.id)))
        }
        val foldersArr = JSONArray()
        for (f in folderList) {
            foldersArr.put(f.toJson())
        }
        return JSONObject().apply {
            put("hasPermission", hasAudioPermission(context))
            put("tracks", tracksArr)
            put("folders", foldersArr)
            put("state", buildPlaybackStateJson(context))
            if (!autoSelectFolderId.isNullOrBlank()) {
                put("autoSelectFolderId", autoSelectFolderId)
            }
        }.toString()
    }

    private fun pushFullLibraryToWebView(context: Context, autoSelectFolderId: String? = null) {
        val wv = attachedWebViewRef?.get() ?: return
        scanExecutor.execute {
            val jsonStr = buildFullLibraryJson(context, autoSelectFolderId)
            val quoted = JSONObject.quote(jsonStr)
            mainHandler.post {
                try {
                    wv.evaluateJavascript(
                        "if(typeof window.__onLocalMusicLibraryLoaded==='function'){window.__onLocalMusicLibraryLoaded($quoted);}",
                        null
                    )
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun pushPlaybackStateToWebView(context: Context) {
        val wv = attachedWebViewRef?.get() ?: return
        mainHandler.post {
            try {
                val jsonStr = buildPlaybackStateJson(context).toString()
                val quoted = JSONObject.quote(jsonStr)
                wv.evaluateJavascript(
                    "if(typeof window.__onLocalMusicStateUpdated==='function'){window.__onLocalMusicStateUpdated($quoted);}",
                    null
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun pushProgressToWebView() {
        val wv = attachedWebViewRef?.get() ?: return
        val ep = exoPlayer ?: return
        val pos = ep.currentPosition.coerceAtLeast(0L)
        val dur = ep.duration.let { if (it != C.TIME_UNSET && it > 0L) it else (currentTrack?.durationMs ?: 0L) }
        val playing = isPlayingState
        try {
            wv.evaluateJavascript(
                "if(typeof window.__onLocalMusicProgress==='function'){window.__onLocalMusicProgress($pos,$dur,$playing);}",
                null
            )
        } catch (_: Exception) {
        }
    }

    class MusicBridge(
        private val context: Context,
        private val webView: WebView,
        private val onOpenInAppKeyboard: () -> Unit
    ) {
        @JavascriptInterface
        fun loadLibraryAsync(forceRescan: Boolean) {
            val appCtx = context.applicationContext
            attachWebView(appCtx, webView)
            scanLibraryAsync(appCtx, forceRescan = forceRescan) {
                pushFullLibraryToWebView(appCtx)
            }
        }

        @JavascriptInterface
        fun requestPermission() {
            requestAudioPermission(context)
        }

        @JavascriptInterface
        fun pickFolder() {
            openSystemFolderPicker(context)
        }

        @JavascriptInterface
        fun removeCustomFolder(safUriStr: String) {
            removeCustomSafFolder(context, safUriStr)
        }

        @JavascriptInterface
        fun playAllTracks(startTrackId: String, shuffle: Boolean, applyShuffle: Boolean) {
            playAll(
                context,
                startTrackId = startTrackId.takeIf { it.isNotBlank() },
                forceShuffle = if (applyShuffle) shuffle else null
            )
        }

        @JavascriptInterface
        fun playFolderTracks(folderId: String, startTrackId: String, shuffle: Boolean, applyShuffle: Boolean) {
            playFolder(
                context,
                folderId = folderId,
                startTrackId = startTrackId.takeIf { it.isNotBlank() },
                forceShuffle = if (applyShuffle) shuffle else null
            )
        }

        @JavascriptInterface
        fun playFavoriteTracks(startTrackId: String) {
            playFavorites(context, startTrackId.takeIf { it.isNotBlank() })
        }

        @JavascriptInterface
        fun togglePlayPauseAction() {
            togglePlayPause(context)
        }

        @JavascriptInterface
        fun nextAction() {
            nextTrack(context)
        }

        @JavascriptInterface
        fun prevAction() {
            prevTrack(context)
        }

        @JavascriptInterface
        fun seekToAction(posMs: Long) {
            seekToMs(context, posMs)
        }

        @JavascriptInterface
        fun toggleShuffleAction(): Boolean {
            return toggleShuffle(context)
        }

        @JavascriptInterface
        fun cycleRepeatAction(): String {
            return cycleRepeatMode(context)
        }

        @JavascriptInterface
        fun toggleFavoriteAction(trackId: String): Boolean {
            return toggleFavoriteTrack(context, trackId)
        }

        @JavascriptInterface
        fun openKeyboard() {
            mainHandler.post { onOpenInAppKeyboard.invoke() }
        }

        @JavascriptInterface
        fun stopMusicAction() {
            stop(context)
        }

        @JavascriptInterface
        fun isMusicPlayingNow(): Boolean {
            return isCurrentlyPlaying()
        }
    }
}
