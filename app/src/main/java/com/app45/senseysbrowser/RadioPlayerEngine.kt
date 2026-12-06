package com.app45.senseysbrowser

import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android Auto ana ekranında (navigasyon açıkken yan ekranda / Coolwalk widget'ında)
 * ve uygulama arka plandayken kesintisiz çalışan Native Online Radyo Motoru.
 *
 * Neden Gerekli?
 * - WebView içindeki `<audio>` elementi Android Auto ana ekranına (navigasyona) dönüldüğünde
 *   Chromium pencere görünürlüğü ve arka plan autoplay kısıtlamaları nedeniyle duraklar ve
 *   yan ekrandan kanal değiştirildiğinde (`evaluateJavascript` kullanıcı dokunuşu sayılmadığı için)
 *   yeni kanalı başlatamaz.
 * - `RadioPlayerEngine` tüm radyo yayınlarını doğrudan Android'in yerleşik `MediaPlayer` motoru,
 *   `RadioPlaybackService` (MediaPlayback Foreground Service), `AudioFocus` ve `WakeLock` ile
 *   Kotlin katmanında oynatır. Böylece navigasyona geçildiğinde müzik hiç kesilmez ve
 *   yan ekrandan ileri/geri kanal değiştirildiğinde anında yeni radyo kanalı çalmaya başlar.
 */
object RadioPlayerEngine {

    private const val PREFS_NAME = "senseys_native_radio_prefs"
    private const val KEY_LAST_STATION_JSON = "last_station_json"
    private const val KEY_LAST_STATIONS_LIST_JSON = "last_stations_list_json"
    private const val RADIO_PROXY_PORT = 4549
    private const val STREAM_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private val API_MIRRORS = listOf(
        "https://de1.api.radio-browser.info",
        "https://fi1.api.radio-browser.info",
        "https://at1.api.radio-browser.info"
    )

    data class RadioStation(
        val id: String,
        val name: String,
        val cat: String,
        val desc: String,
        val badge: String,
        val color: String,
        val searchQuery: String,
        val streams: MutableList<String>,
        var apiResolved: Boolean = false,
        val logo: String = ""
    ) {
        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("id", id)
                put("name", name)
                put("cat", cat)
                put("desc", desc)
                put("badge", badge)
                put("color", color)
                put("searchQuery", searchQuery)
                put("logo", logo)
                val arr = JSONArray()
                for (s in streams) arr.put(s)
                put("streams", arr)
            }
        }

        companion object {
            fun fromJson(obj: JSONObject): RadioStation? {
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) return null
                val streamsArr = obj.optJSONArray("streams")
                val streamList = mutableListOf<String>()
                if (streamsArr != null) {
                    for (i in 0 until streamsArr.length()) {
                        val u = streamsArr.optString(i).trim()
                        if (u.isNotEmpty() && !streamList.contains(u)) {
                            streamList.add(u)
                        }
                    }
                }
                return RadioStation(
                    id = id,
                    name = name,
                    cat = obj.optString("cat", "pop"),
                    desc = obj.optString("desc", "Canlı Radyo"),
                    badge = obj.optString("badge", name.take(3).uppercase()),
                    color = obj.optString("color", "linear-gradient(135deg, #ff6d00, #c62828)"),
                    searchQuery = obj.optString("searchQuery", name),
                    streams = streamList,
                    apiResolved = obj.optBoolean("__apiResolved", false),
                    logo = obj.optString("logo", "")
                )
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool()
    private val playbackGeneration = AtomicInteger(0)

    private val stationList = CopyOnWriteArrayList<RadioStation>()

    @Volatile
    private var currentStation: RadioStation? = null

    @Volatile
    private var currentCandidateList: List<String> = emptyList()

    @Volatile
    private var currentCandidateIndex: Int = 0

    @Volatile
    private var exoPlayer: ExoPlayer? = null

    @Volatile
    private var isPlayingState: Boolean = false

    @Volatile
    private var isRadioActiveSession: Boolean = false

    @Volatile
    private var currentUiStatus: String = "paused" // "playing", "loading", "paused"

    @Volatile
    private var currentStatusSubText: String = "Kesintisiz sürüş modu aktif • Dokun ve hemen dinle"

    @Volatile
    private var currentVolume: Float = 1.0f

    @Volatile
    private var lastActivityBackgroundTransitionTime: Long = 0L

    @Volatile
    private var attachedWebViewRef: WeakReference<WebView>? = null

    private var connectTimeoutRunnable: Runnable? = null

    @Volatile
    private var sameStreamRetryCount: Int = 0

    init {
        stationList.addAll(buildDefaultStations())
    }

    fun attachWebView(context: Context, webView: WebView) {
        attachedWebViewRef = WeakReference(webView)
        ensureInitializedFromPrefs(context)
    }

    fun isRadioSessionActive(): Boolean = isRadioActiveSession

    fun isCurrentlyPlaying(): Boolean = isPlayingState

    fun getCurrentStation(): RadioStation? = currentStation

    /**
     * CarBrowserActivity veya MainActivity arka plana geçtiğinde (kullanıcı Android Auto
     * ana ekranına / navigasyona döndüğünde) sistemin gönderebileceği otomatik duraklatma
     * sinyallerini yoksaymak için geçiş zamanını işaretler.
     */
    fun markActivityBackgroundTransition(context: Context) {
        lastActivityBackgroundTransitionTime = SystemClock.elapsedRealtime()
        if (isRadioActiveSession && isPlayingState) {
            val st = currentStation
            if (st != null) {
                AndroidAutoManager.requestDrivingAudioFocus(context)
                AndroidAutoManager.updateMediaSessionMetadata(
                    context,
                    st.name,
                    st.desc.ifBlank { "Canlı Online Radyo" },
                    "Online Radyo",
                    true
                )
                RadioPlaybackService.startOrUpdate(
                    context,
                    st.name,
                    st.desc.ifBlank { "Canlı Online Radyo" },
                    true
                )
            }
        }
    }

    fun isWithinActivityTransitionWindow(): Boolean {
        val elapsed = SystemClock.elapsedRealtime() - lastActivityBackgroundTransitionTime
        return elapsed in 0..1100L
    }

    fun setDuckingVolume(duck: Boolean) {
        val target = if (duck) 0.60f else 1.0f
        currentVolume = target
        mainHandler.post {
            try {
                exoPlayer?.volume = target
            } catch (_: Throwable) {
            }
        }
    }

    fun ensurePlaybackAliveAfterFocusGain(context: Context) {
        setDuckingVolume(false)
        if (!isRadioActiveSession || !isPlayingState) return
        mainHandler.post {
            val st = currentStation ?: return@post
            try {
                val ep = exoPlayer
                if (ep != null && !ep.isPlaying && currentUiStatus == "playing") {
                    ep.play()
                } else if (ep == null) {
                    startStationPlayback(context.applicationContext, st)
                }
            } catch (_: Throwable) {
                startStationPlayback(context.applicationContext, st)
            }
        }
    }

    private fun ensureInitializedFromPrefs(context: Context) {
        if (currentStation != null) return
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedListJson = prefs.getString(KEY_LAST_STATIONS_LIST_JSON, null)
            if (!savedListJson.isNullOrBlank()) {
                val arr = JSONArray(savedListJson)
                val parsed = mutableListOf<RadioStation>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val st = RadioStation.fromJson(obj)
                    if (st != null) parsed.add(st)
                }
                if (parsed.isNotEmpty()) {
                    stationList.clear()
                    stationList.addAll(parsed)
                }
            }
            val savedStJson = prefs.getString(KEY_LAST_STATION_JSON, null)
            if (!savedStJson.isNullOrBlank()) {
                val st = RadioStation.fromJson(JSONObject(savedStJson))
                if (st != null) {
                    currentStation = st
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveCurrentStateToPrefs(context: Context) {
        executor.execute {
            try {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val edit = prefs.edit()
                currentStation?.let {
                    edit.putString(KEY_LAST_STATION_JSON, it.toJson().toString())
                }
                if (stationList.isNotEmpty()) {
                    val arr = JSONArray()
                    for (st in stationList) {
                        arr.put(st.toJson())
                    }
                    edit.putString(KEY_LAST_STATIONS_LIST_JSON, arr.toString())
                }
                edit.apply()
            } catch (_: Throwable) {
            }
        }
    }

    fun syncStationsFromJson(context: Context, stationsJson: String) {
        try {
            val arr = JSONArray(stationsJson)
            val parsed = mutableListOf<RadioStation>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val st = RadioStation.fromJson(obj)
                if (st != null) {
                    parsed.add(st)
                }
            }
            if (parsed.isNotEmpty()) {
                stationList.clear()
                stationList.addAll(parsed)
                saveCurrentStateToPrefs(context)
            }
        } catch (_: Throwable) {
        }
    }

    fun playStationFromJson(context: Context, stationJson: String) {
        try {
            val obj = JSONObject(stationJson)
            val st = RadioStation.fromJson(obj) ?: return
            playStation(context.applicationContext, st)
        } catch (_: Throwable) {
        }
    }

    fun playStationById(context: Context, stationId: String) {
        val appCtx = context.applicationContext
        ensureInitializedFromPrefs(appCtx)
        val found = stationList.firstOrNull { it.id == stationId }
            ?: buildDefaultStations().firstOrNull { it.id == stationId }
            ?: return
        playStation(appCtx, found)
    }

    fun findAndPlayStationByVoiceQuery(context: Context, voiceQuery: String): RadioStation? {
        val appCtx = context.applicationContext
        ensureInitializedFromPrefs(appCtx)
        val list = if (stationList.isNotEmpty()) stationList else buildDefaultStations()
        val normQuery = normalizeVoiceText(voiceQuery)
        if (normQuery.isBlank()) return null

        val aliasMap = mapOf(
            "baba" to "babaradyo",
            "babaradyo" to "babaradyo",
            "powerturk" to "powerturk",
            "powerturkakustik" to "powerturkakustik",
            "powerturk90" to "powerturk90lar",
            "powerlove" to "slowturk",
            "powerfm" to "powerfm",
            "kralpop" to "kralpop",
            "kralfm" to "kralfm",
            "kral" to "kralfm",
            "superfm" to "superfm",
            "fenomenturk" to "fenomenturk",
            "fenomen2000" to "fenomen2000ler",
            "fenomen" to "fenomen",
            "joyturkakustik" to "joyturkakustik",
            "joyturkrock" to "joyturkrock",
            "joyturk" to "joyturk",
            "joyfm" to "joyfm",
            "trtfm" to "trtfm",
            "trtradyo1" to "trtradyo1",
            "trtradyobir" to "trtradyo1",
            "trtturku" to "trtturku",
            "trtnagme" to "trtnagme",
            "trtradyo3" to "trtradyo3",
            "trtradyouc" to "trtradyo3",
            "metrofm" to "metrofm",
            "metro" to "metrofm",
            "virgin" to "virginradio",
            "bestfm" to "bestfm",
            "alemfm" to "alemfm",
            "alem" to "alemfm",
            "showradyo" to "showradyo",
            "radyoviva" to "radyoviva",
            "viva" to "radyoviva",
            "radyod" to "radyod",
            "kafaradyo" to "kafaradyo",
            "kafa" to "kafaradyo",
            "ntvradyo" to "ntvradyo",
            "haberturkradyo" to "haberturkradyo",
            "ahaberradyo" to "ahaberradyo",
            "asporradyo" to "asporradyo",
            "seymen" to "seymen",
            "radyoseymen" to "seymen",
            "lofi" to "lofigirl",
            "number1turk" to "number1turk",
            "numberoneturk" to "number1turk",
            "number1" to "number1fm",
            "numberone" to "number1fm",
            "slowturk" to "slowturkradyo",
            "radyo7" to "radyo7",
            "radyoyedi" to "radyo7",
            "nightdrive" to "nightdrive",
            "synthwave" to "nightdrive"
        )

        for ((key, stId) in aliasMap) {
            if (normQuery.contains(key)) {
                val found = list.firstOrNull { it.id == stId }
                    ?: buildDefaultStations().firstOrNull { it.id == stId }
                if (found != null) {
                    playStation(appCtx, found)
                    return found
                }
            }
        }

        val matched = list.firstOrNull { st ->
            val nName = normalizeVoiceText(st.name)
            val nId = normalizeVoiceText(st.id)
            val nSearch = normalizeVoiceText(st.searchQuery)
            (nName.isNotEmpty() && (normQuery.contains(nName) || nName.contains(normQuery))) ||
                (nId.isNotEmpty() && normQuery.contains(nId)) ||
                (nSearch.isNotEmpty() && normQuery.contains(nSearch))
        }

        if (matched != null) {
            playStation(appCtx, matched)
            return matched
        }
        return null
    }

    private fun normalizeVoiceText(input: String): String {
        return input.lowercase(java.util.Locale("tr", "TR"))
            .replace('ç', 'c')
            .replace('ğ', 'g')
            .replace('ı', 'i')
            .replace('i', 'i')
            .replace('ö', 'o')
            .replace('ş', 's')
            .replace('ü', 'u')
            .replace(Regex("[^a-z0-9]"), "")
    }

    fun playStation(context: Context, station: RadioStation) {
        val appCtx = context.applicationContext
        if (LocalMusicPlayerManager.isMusicSessionActive() || LocalMusicPlayerManager.isCurrentlyPlaying()) {
            LocalMusicPlayerManager.stop(appCtx)
        }
        val existingIdx = stationList.indexOfFirst { it.id == station.id }
        if (existingIdx == -1) {
            stationList.add(0, station)
        } else if (station.streams.isNotEmpty()) {
            stationList[existingIdx] = station
        }

        currentStation = station
        isRadioActiveSession = true
        isPlayingState = true
        saveCurrentStateToPrefs(appCtx)

        val candidates = buildCandidateStreamList(station.streams)
        currentCandidateList = candidates
        currentCandidateIndex = 0

        startStationPlayback(appCtx, station)
    }

    fun togglePlayPause(context: Context) {
        val appCtx = context.applicationContext
        ensureInitializedFromPrefs(appCtx)
        if (isPlayingState) {
            pause(appCtx)
        } else {
            resume(appCtx)
        }
    }

    fun resume(context: Context) {
        val appCtx = context.applicationContext
        if (LocalMusicPlayerManager.isMusicSessionActive() || LocalMusicPlayerManager.isCurrentlyPlaying()) {
            LocalMusicPlayerManager.stop(appCtx)
        }
        ensureInitializedFromPrefs(appCtx)
        val st = currentStation ?: stationList.firstOrNull() ?: buildDefaultStations().first()
        currentStation = st
        isRadioActiveSession = true
        isPlayingState = true
        if (currentCandidateList.isEmpty()) {
            currentCandidateList = buildCandidateStreamList(st.streams)
            currentCandidateIndex = 0
        }
        startStationPlayback(appCtx, st)
    }

    fun pause(context: Context) {
        val appCtx = context.applicationContext
        val gen = playbackGeneration.incrementAndGet()
        cancelConnectTimeout()
        isPlayingState = false
        currentUiStatus = "paused"
        val st = currentStation
        currentStatusSubText = (st?.desc?.let { "$it • " } ?: "") + "Duraklatıldı"

        releaseCurrentPlayer()

        if (st != null) {
            AndroidAutoManager.updateMediaSessionMetadata(
                appCtx,
                st.name,
                "Duraklatıldı",
                "Online Radyo",
                false
            )
            RadioPlaybackService.startOrUpdate(appCtx, st.name, "Duraklatıldı", false)
        }
        notifyWebViewState(gen)
    }

    /**
     * Kullanıcı YouTube, Canlı TV veya Ekran Yansıtma gibi başka bir ses/video
     * özelliğine geçtiğinde radyoyu tamamen kapatır.
     */
    fun stop(context: Context) {
        val appCtx = context.applicationContext
        val gen = playbackGeneration.incrementAndGet()
        cancelConnectTimeout()
        val wasActive = isRadioActiveSession || isPlayingState
        isPlayingState = false
        isRadioActiveSession = false
        currentUiStatus = "paused"
        releaseCurrentPlayer()
        RadioPlaybackService.stopService(appCtx)
        if (wasActive) {
            try {
                AndroidAutoManager.updateMediaSessionMetadata(
                    appCtx,
                    "Sensey's Browser",
                    "Hazır",
                    "Sensey's Auto",
                    false
                )
            } catch (_: Throwable) {
            }
        }
        notifyWebViewState(gen)
    }

    fun nextStation(context: Context) {
        val appCtx = context.applicationContext
        ensureInitializedFromPrefs(appCtx)
        val list = if (stationList.isNotEmpty()) stationList else buildDefaultStations()
        if (list.isEmpty()) return

        val cur = currentStation
        val idx = if (cur != null) list.indexOfFirst { it.id == cur.id } else -1
        val nextIdx = if (idx >= 0) (idx + 1) % list.size else 0
        playStation(appCtx, list[nextIdx])
    }

    fun prevStation(context: Context) {
        val appCtx = context.applicationContext
        ensureInitializedFromPrefs(appCtx)
        val list = if (stationList.isNotEmpty()) stationList else buildDefaultStations()
        if (list.isEmpty()) return

        val cur = currentStation
        val idx = if (cur != null) list.indexOfFirst { it.id == cur.id } else 0
        val prevIdx = if (idx >= 0) (idx - 1 + list.size) % list.size else 0
        playStation(appCtx, list[prevIdx])
    }

    private fun buildCandidateStreamList(rawStreams: List<String>): List<String> {
        val result = mutableListOf<String>()
        for (raw in rawStreams) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (!result.contains(trimmed)) {
                result.add(trimmed)
            }
        }
        return result
    }

    private fun startStationPlayback(context: Context, station: RadioStation) {
        val appCtx = context.applicationContext
        val gen = playbackGeneration.incrementAndGet()
        cancelConnectTimeout()

        isRadioActiveSession = true
        isPlayingState = true
        currentUiStatus = "loading"
        currentStatusSubText = "${station.desc.ifBlank { "Canlı yayın" }} • Bağlanıyor..."

        AndroidAutoManager.requestDrivingAudioFocus(appCtx)
        AndroidAutoManager.updateMediaSessionMetadata(
            appCtx,
            station.name,
            station.desc.ifBlank { "Canlı Online Radyo" },
            "Online Radyo",
            true
        )
        RadioPlaybackService.startOrUpdate(
            appCtx,
            station.name,
            station.desc.ifBlank { "Canlı Online Radyo" },
            true
        )
        notifyWebViewState(gen)

        val candidates = currentCandidateList
        val startIdx = currentCandidateIndex

        if (startIdx >= candidates.size) {
            resolveFromRadioBrowserAndPlay(appCtx, station, gen)
            return
        }

        // İstasyonun tüm aday linklerini arka planda PARALEL olarak sorgulayarak
        // ilk canlı yanıt veren adresi anında seçer (Fast Candidate Race).
        executor.execute {
            var chosenUrl: String? = null
            var chosenIndex = startIdx

            if (candidates.size - startIdx == 1) {
                chosenUrl = candidates[startIdx]
                chosenIndex = startIdx
            } else {
                val remaining = candidates.subList(startIdx, candidates.size)
                for (i in remaining.indices) {
                    if (playbackGeneration.get() != gen || !isPlayingState) return@execute
                    val raw = remaining[i]
                    val lower = raw.substringBefore("?").lowercase()
                    if (lower.endsWith(".m3u8") || lower.endsWith(".pls")) {
                        chosenUrl = resolvePlayableStreamUrl(raw)
                        chosenIndex = startIdx + i
                        break
                    }
                    if (probeUrlQuick(raw)) {
                        chosenUrl = raw
                        chosenIndex = startIdx + i
                        break
                    }
                }
            }

            if (playbackGeneration.get() != gen || !isPlayingState) return@execute

            val finalUrl = chosenUrl
            if (finalUrl == null) {
                currentCandidateIndex = candidates.size
                resolveFromRadioBrowserAndPlay(appCtx, station, gen)
                return@execute
            }

            currentCandidateIndex = chosenIndex
            mainHandler.post {
                if (playbackGeneration.get() != gen || !isPlayingState) return@post
                prepareAndStartExoPlayer(appCtx, station, finalUrl, gen)
            }
        }
    }

    private fun probeUrlQuick(urlStr: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 1800
                readTimeout = 2200
                setRequestProperty("User-Agent", STREAM_USER_AGENT)
                setRequestProperty("Icy-MetaData", "0")
                setRequestProperty("Accept", "*/*")
            }
            conn.responseCode in 200..399
        } catch (_: Throwable) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    @OptIn(UnstableApi::class)
    private fun prepareAndStartExoPlayer(
        appCtx: Context,
        station: RadioStation,
        streamUrl: String,
        gen: Int
    ) {
        releaseCurrentPlayer()

        val timeoutTask = Runnable {
            if (playbackGeneration.get() == gen && isPlayingState) {
                tryNextCandidateStream(appCtx, station, gen)
            }
        }
        connectTimeoutRunnable = timeoutTask
        mainHandler.postDelayed(timeoutTask, 7000L)

        try {
            // Hızlı başlatma (bufferForPlaybackMs küçük) + geniş tampon (min/max büyük).
            // Eskiden maxBuffer 2 sn idi: Android Auto yan ekranına geçildiğinde süreç arka plan
            // önceliğine düşüp CPU/ağ kısıldığında tampon hemen boşalıyor ve ses
            // "3 sn çal - takıl - devam et" şeklinde kesiliyordu.
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    20000, // minBufferMs: tampon 20 sn'nin altına düşünce hemen indirmeye devam et
                    60000, // maxBufferMs: 60 sn'ye kadar önden tampon biriktir
                    500,   // bufferForPlaybackMs: başlangıçta 0.5 sn ses gelince çalmaya başla
                    3000   // bufferForPlaybackAfterRebufferMs: takılma sonrası 3 sn biriktir (tekrar takılmasın)
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()

            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setUserAgent(STREAM_USER_AGENT)
                .setConnectTimeoutMs(4000)
                .setReadTimeoutMs(5000)
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(
                    mapOf(
                        "Icy-MetaData" to "0",
                        "Accept" to "*/*"
                    )
                )

            val mediaSourceFactory = DefaultMediaSourceFactory(httpDataSourceFactory)

            val media3AudioAttributes = Media3AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()

            val player = ExoPlayer.Builder(appCtx)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(media3AudioAttributes, false) // AudioFocus'u AndroidAutoManager yönetiyor
                .setHandleAudioBecomingNoisy(false)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()

            exoPlayer = player
            player.volume = currentVolume

            try {
                SoundEqualizerManager.attachAudioSession(appCtx, player.audioSessionId)
            } catch (_: Throwable) {
            }

            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackGeneration.get() != gen || !isPlayingState) return
                    when (playbackState) {
                        Player.STATE_READY -> {
                            cancelConnectTimeout()
                            currentUiStatus = "playing"
                            currentStatusSubText = "${station.desc.ifBlank { "Canlı Yayın" }} • Kesintisiz Sürüş Modu"
                            AndroidAutoManager.requestDrivingAudioFocus(appCtx)
                            AndroidAutoManager.updateMediaSessionMetadata(
                                appCtx,
                                station.name,
                                station.desc.ifBlank { "Canlı Online Radyo" },
                                "Online Radyo",
                                true
                            )
                            RadioPlaybackService.startOrUpdate(
                                appCtx,
                                station.name,
                                station.desc.ifBlank { "Canlı Online Radyo" },
                                true
                            )
                            notifyWebViewState(gen)
                        }
                        Player.STATE_BUFFERING -> {
                            currentStatusSubText = "${station.desc.ifBlank { "Canlı Yayın" }} • Tamponlanıyor..."
                            notifyWebViewState(gen)
                        }
                        Player.STATE_ENDED -> {
                            cancelConnectTimeout()
                            mainHandler.postDelayed({
                                if (playbackGeneration.get() == gen && isPlayingState) {
                                    startStationPlayback(appCtx, station)
                                }
                            }, 300L)
                        }
                        Player.STATE_IDLE -> {}
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (playbackGeneration.get() != gen) return
                    cancelConnectTimeout()
                    if (isPlayingState) {
                        if (sameStreamRetryCount < 2) {
                            sameStreamRetryCount++
                            mainHandler.postDelayed({
                                if (playbackGeneration.get() == gen && isPlayingState) {
                                    startStationPlayback(appCtx, station)
                                }
                            }, 300L)
                        } else {
                            sameStreamRetryCount = 0
                            tryNextCandidateStream(appCtx, station, gen)
                        }
                    }
                }
            })

            val mediaItem = MediaItem.fromUri(Uri.parse(streamUrl))
            player.setMediaItem(mediaItem)
            player.prepare()
            player.playWhenReady = true
        } catch (_: Throwable) {
            cancelConnectTimeout()
            tryNextCandidateStream(appCtx, station, gen)
        }
    }

    private fun cancelConnectTimeout() {
        connectTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        connectTimeoutRunnable = null
    }

    private fun tryNextCandidateStream(appCtx: Context, station: RadioStation, gen: Int) {
        if (playbackGeneration.get() != gen || !isPlayingState) return
        currentCandidateIndex += 1
        startStationPlayback(appCtx, station)
    }

    private fun resolveFromRadioBrowserAndPlay(
        appCtx: Context,
        station: RadioStation,
        gen: Int
    ) {
        if (station.apiResolved) {
            currentUiStatus = "paused"
            currentStatusSubText = "Yayın şu anda yanıt vermiyor. Başka bir istasyon seçebilirsiniz."
            notifyWebViewState(gen)
            return
        }
        station.apiResolved = true

        executor.execute {
            val query = try {
                URLEncoder.encode(station.searchQuery.ifBlank { station.name }, "UTF-8")
            } catch (_: Exception) {
                station.name
            }
            val path = "/json/stations/search?name=$query&hidebroken=true&order=clickcount&reverse=true&limit=6"
            val resolvedStreams = mutableListOf<String>()

            for (mirror in API_MIRRORS) {
                if (playbackGeneration.get() != gen || !isPlayingState) return@execute
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(mirror + path).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 4000
                        setRequestProperty("User-Agent", "SenseysAutoBrowser/1.0")
                        setRequestProperty("Accept", "application/json")
                    }
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val arr = JSONArray(body)
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val url = item.optString("url_resolved").ifBlank { item.optString("url") }.trim()
                            if (url.isNotEmpty() && !resolvedStreams.contains(url)) {
                                resolvedStreams.add(url)
                            }
                        }
                        if (resolvedStreams.isNotEmpty()) break
                    }
                } catch (_: Throwable) {
                } finally {
                    try { conn?.disconnect() } catch (_: Throwable) {}
                }
            }

            mainHandler.post {
                if (playbackGeneration.get() != gen || !isPlayingState) return@post
                if (resolvedStreams.isNotEmpty()) {
                    station.streams.clear()
                    station.streams.addAll(resolvedStreams)
                    currentCandidateList = buildCandidateStreamList(resolvedStreams)
                    currentCandidateIndex = 0
                    startStationPlayback(appCtx, station)
                } else {
                    currentUiStatus = "paused"
                    currentStatusSubText = "Yayın bağlantısı kurulamadı. Lütfen başka bir istasyon deneyin."
                    notifyWebViewState(gen)
                }
            }
        }
    }

    private fun resolvePlayableStreamUrl(rawUrl: String): String {
        val lowerBeforeQuery = rawUrl.substringBefore("?").lowercase()
        if (!lowerBeforeQuery.endsWith(".pls")) {
            return rawUrl
        }

        var currentUrl = rawUrl
        var redirects = 0
        while (redirects < 5) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 3000
                    readTimeout = 3000
                    setRequestProperty("User-Agent", STREAM_USER_AGENT)
                    setRequestProperty("Icy-MetaData", "0")
                    setRequestProperty("Accept", "*/*")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) return currentUrl
                    currentUrl = try {
                        URL(URL(currentUrl), location).toString()
                    } catch (_: Throwable) {
                        location
                    }
                    redirects++
                    continue
                }

                val contentType = (conn.contentType ?: "").lowercase()
                if (currentUrl.lowercase().endsWith(".pls") || contentType.contains("scpls")) {
                    val plsText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    conn.disconnect()
                    for (line in plsText.lines()) {
                        val trimmed = line.trim()
                        if (trimmed.startsWith("File", ignoreCase = true) && trimmed.contains("=")) {
                            val candidate = trimmed.substringAfter("=").trim()
                            if (candidate.startsWith("http://", ignoreCase = true) ||
                                candidate.startsWith("https://", ignoreCase = true)
                            ) {
                                return candidate
                            }
                        }
                    }
                }
                conn.disconnect()
                return currentUrl
            } catch (_: Throwable) {
                try { conn?.disconnect() } catch (_: Throwable) {}
                return currentUrl
            }
        }
        return currentUrl
    }

    private fun releaseCurrentPlayer() {
        val old = exoPlayer
        exoPlayer = null
        if (old != null) {
            mainHandler.post {
                try {
                    old.stop()
                    old.clearMediaItems()
                    old.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun buildStateJson(): String {
        val st = currentStation
        return JSONObject().apply {
            put("active", isRadioActiveSession)
            put("isPlaying", isPlayingState)
            put("status", currentUiStatus)
            put("subText", currentStatusSubText)
            if (st != null) {
                put("stationId", st.id)
                put("stationName", st.name)
                put("stationDesc", st.desc)
                put("stationBadge", st.badge)
                put("stationColor", st.color)
                put("station", st.toJson())
            } else {
                put("stationId", "")
            }
        }.toString()
    }

    private fun notifyWebViewState(gen: Int) {
        if (gen != playbackGeneration.get()) return
        val payload = buildStateJson()
        val quoted = JSONObject.quote(payload)
        mainHandler.post {
            val webView = attachedWebViewRef?.get() ?: return@post
            try {
                webView.evaluateJavascript(
                    "if (typeof window.__onNativeRadioStateChanged === 'function') window.__onNativeRadioStateChanged($quoted);",
                    null
                )
            } catch (_: Throwable) {
            }
        }
    }

    class RadioBridge(
        private val context: Context,
        private val webView: WebView
    ) {
        init {
            attachWebView(context.applicationContext, webView)
        }

        @JavascriptInterface
        fun syncStations(stationsJson: String) {
            executor.execute {
                syncStationsFromJson(context.applicationContext, stationsJson)
            }
        }

        @JavascriptInterface
        fun playStation(stationJson: String) {
            mainHandler.post {
                playStationFromJson(context.applicationContext, stationJson)
            }
        }

        @JavascriptInterface
        fun togglePlayPause() {
            mainHandler.post {
                togglePlayPause(context.applicationContext)
            }
        }

        @JavascriptInterface
        fun pause() {
            mainHandler.post {
                pause(context.applicationContext)
            }
        }

        @JavascriptInterface
        fun resume() {
            mainHandler.post {
                resume(context.applicationContext)
            }
        }

        @JavascriptInterface
        fun nextStation() {
            mainHandler.post {
                nextStation(context.applicationContext)
            }
        }

        @JavascriptInterface
        fun prevStation() {
            mainHandler.post {
                prevStation(context.applicationContext)
            }
        }

        @JavascriptInterface
        fun getState(): String {
            ensureInitializedFromPrefs(context.applicationContext)
            return buildStateJson()
        }
    }

    private fun buildDefaultStations(): List<RadioStation> {
        return listOf(
            RadioStation(
                id = "powerturk",
                name = "PowerTürk FM",
                cat = "pop",
                desc = "Önce Müzik • Türkçe Pop Hit",
                badge = "PT",
                color = "linear-gradient(135deg, #d32f2f, #7f0000)",
                searchQuery = "PowerTurk",
                streams = mutableListOf(
                    "https://live.powerapp.com.tr/powerturk/mpeg/icecast.audio",
                    "https://listen.powerapp.com.tr/powerturk/mpeg/icecast.audio",
                    "https://live.powerapp.com.tr/powerturk/abr/powerturk/128/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "kralpop",
                name = "Kral Pop Radyo",
                cat = "pop",
                desc = "Türkçe Pop Müziğin Kralı",
                badge = "KP",
                color = "linear-gradient(135deg, #e65100, #b71c1c)",
                searchQuery = "Kral Pop",
                streams = mutableListOf(
                    "http://46.20.3.204:80/;",
                    "https://dygedge.radyotvonline.net/kralpop/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "superfm",
                name = "Süper FM",
                cat = "pop",
                desc = "Süper Hit Türkçe Pop",
                badge = "SFM",
                color = "linear-gradient(135deg, #f57c00, #e65100)",
                searchQuery = "Super FM",
                streams = mutableListOf(
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/SUPER_FM.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/SUPER_FMAAC.aac"
                )
            ),
            RadioStation(
                id = "fenomen",
                name = "Radyo Fenomen",
                cat = "pop",
                desc = "Maksimum Hit Müzik",
                badge = "FNM",
                color = "linear-gradient(135deg, #c2185b, #880e4f)",
                searchQuery = "Radyo Fenomen",
                streams = mutableListOf(
                    "https://live.radyofenomen.com/fenomen/128/icecast.audio"
                )
            ),
            RadioStation(
                id = "fenomenturk",
                name = "Fenomen Türk",
                cat = "pop",
                desc = "Türkçe Rap & Pop Hitleri",
                badge = "FTR",
                color = "linear-gradient(135deg, #ad1457, #4a148c)",
                searchQuery = "Fenomen Turk",
                streams = mutableListOf(
                    "https://live.radyofenomen.com/fenomenturk/128/icecast.audio"
                )
            ),
            RadioStation(
                id = "slowturk",
                name = "Power Love Slow",
                cat = "slow",
                desc = "En İyi Türkçe & Yabancı Slow Şarkılar",
                badge = "SLW",
                color = "linear-gradient(135deg, #7b1fa2, #4a148c)",
                searchQuery = "Power Love",
                streams = mutableListOf(
                    "https://live.powerapp.com.tr/powerlove/mpeg/icecast.audio",
                    "https://listen.powerapp.com.tr/powerlove/abr/powerlove/128/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "joyturk",
                name = "JoyTürk",
                cat = "slow",
                desc = "Türkçe Slow & Akustik Klasiği",
                badge = "JT",
                color = "linear-gradient(135deg, #8e24aa, #311b92)",
                searchQuery = "JoyTurk",
                streams = mutableListOf(
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_TURK.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_TURKAAC.aac"
                )
            ),
            RadioStation(
                id = "joyturkakustik",
                name = "JoyTürk Akustik",
                cat = "slow",
                desc = "En Sevilen Akustik Yorumlar",
                badge = "JTA",
                color = "linear-gradient(135deg, #5e35b1, #1a237e)",
                searchQuery = "JoyTurk Akustik",
                streams = mutableListOf(
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOYTURK_AKUSTIK.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOYTURK_AKUSTIKAAC.aac"
                )
            ),
            RadioStation(
                id = "kralfm",
                name = "Kral FM",
                cat = "arabesk",
                desc = "İlaç Gibi Radyo • Arabesk & Fantezi",
                badge = "KFM",
                color = "linear-gradient(135deg, #b71c1c, #4a0000)",
                searchQuery = "Kral FM",
                streams = mutableListOf(
                    "http://46.20.3.201:80/;",
                    "https://dygedge.radyotvonline.net/kralfm/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "trtfm",
                name = "TRT FM",
                cat = "trt",
                desc = "Uzaktan Yakına Türkiye’nin Radyosu",
                badge = "TRT",
                color = "linear-gradient(135deg, #c62828, #8e0000)",
                searchQuery = "TRT FM",
                streams = mutableListOf(
                    "https://radio-trtfm.live.trt.com.tr/master.m3u8",
                    "https://trtcanlitv-lh.akamaihd.net/i/TRTFM_1@181846/master.m3u8",
                    "http://trtcanlifm-lh.akamaihd.net/i/TRTFM_1@181846/master.m3u8"
                )
            ),
            RadioStation(
                id = "trtradyo1",
                name = "TRT Radyo 1",
                cat = "trt",
                desc = "Haber, Kültür, Eğitim ve Spor",
                badge = "TR1",
                color = "linear-gradient(135deg, #1565c0, #0d47a1)",
                searchQuery = "TRT Radyo 1",
                streams = mutableListOf(
                    "https://radio-trtradyo1.live.trt.com.tr/master.m3u8",
                    "https://trtcanlitv-lh.akamaihd.net/i/TRTRADYO1_1@181845/master.m3u8"
                )
            ),
            RadioStation(
                id = "trtturku",
                name = "TRT Türkü",
                cat = "trt",
                desc = "Türkülerin Özü ve Halk Müziği",
                badge = "TRK",
                color = "linear-gradient(135deg, #2e7d32, #1b5e20)",
                searchQuery = "TRT Turku",
                streams = mutableListOf(
                    "https://radio-trtturku.live.trt.com.tr/master.m3u8",
                    "https://trtcanlitv-lh.akamaihd.net/i/TRTTURKU_1@182246/master.m3u8"
                )
            ),
            RadioStation(
                id = "trtnagme",
                name = "TRT Nağme",
                cat = "trt",
                desc = "Türk Sanat Müziği Seçkisi",
                badge = "NĞM",
                color = "linear-gradient(135deg, #00695c, #004d40)",
                searchQuery = "TRT Nagme",
                streams = mutableListOf(
                    "https://radio-trtnagme.live.trt.com.tr/master.m3u8",
                    "https://trtcanlitv-lh.akamaihd.net/i/TRTNAGME_1@182244/master.m3u8"
                )
            ),
            RadioStation(
                id = "trtradyo3",
                name = "TRT Radyo 3",
                cat = "trt",
                desc = "Klasik, Caz ve Dünya Müziği",
                badge = "TR3",
                color = "linear-gradient(135deg, #283593, #1a237e)",
                searchQuery = "TRT Radyo 3",
                streams = mutableListOf(
                    "https://radio-trtradyo3.live.trt.com.tr/master.m3u8",
                    "https://trtcanlitv-lh.akamaihd.net/i/TRTRADYO3_1@181947/master.m3u8"
                )
            ),
            RadioStation(
                id = "metrofm",
                name = "Metro FM",
                cat = "world",
                desc = "Yabancı Hit Müziğin Kalbi",
                badge = "MTR",
                color = "linear-gradient(135deg, #0277bd, #01579b)",
                searchQuery = "Metro FM",
                streams = mutableListOf(
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/METRO_FM.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/METRO_FMAAC.aac"
                )
            ),
            RadioStation(
                id = "powerfm",
                name = "Power FM",
                cat = "world",
                desc = "Uninterrupted Hit Music",
                badge = "PFM",
                color = "linear-gradient(135deg, #1e88e5, #0d47a1)",
                searchQuery = "Power FM",
                streams = mutableListOf(
                    "https://live.powerapp.com.tr/powerfm/mpeg/icecast.audio",
                    "https://listen.powerapp.com.tr/powerfm/abr/powerfm/128/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "virginradio",
                name = "Virgin Radio Türkiye",
                cat = "world",
                desc = "Yabancı Hit & Dance Music",
                badge = "VRG",
                color = "linear-gradient(135deg, #d81b60, #880e4f)",
                searchQuery = "Virgin Radio Turkiye",
                streams = mutableListOf(
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/VIRGIN_RADIO.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/VIRGIN_RADIOAAC.aac"
                )
            ),
            RadioStation(
                id = "joyfm",
                name = "Joy FM",
                cat = "world",
                desc = "Yabancı Slow & Soft Pop",
                badge = "JOY",
                color = "linear-gradient(135deg, #3949ab, #1a237e)",
                searchQuery = "Joy FM",
                streams = mutableListOf(
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_FM.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_FMAAC.aac"
                )
            ),
            RadioStation(
                id = "bestfm",
                name = "Best FM",
                cat = "pop",
                desc = "Radyonuz Açık Olsun • Canlı Yayın",
                badge = "BST",
                color = "linear-gradient(135deg, #00838f, #004d40)",
                searchQuery = "Best FM",
                streams = mutableListOf(
                    "http://46.20.7.125/listen.pls",
                    "http://46.20.7.126/;stream.mp3"
                )
            ),
            RadioStation(
                id = "alemfm",
                name = "Alem FM",
                cat = "pop",
                desc = "Türkçe Pop & Sohbet Programları",
                badge = "ALM",
                color = "linear-gradient(135deg, #ef6c00, #bf360c)",
                searchQuery = "Alem FM",
                streams = mutableListOf(
                    "https://turkmedya.radyotvonline.net/alemfmaac",
                    "http://turkmedya.radyotvonline.com/turkmedya/alemfm.stream/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "showradyo",
                name = "Show Radyo",
                cat = "pop",
                desc = "Türkçe Popun Efsane Frekansı",
                badge = "SHW",
                color = "linear-gradient(135deg, #f4511e, #b71c1c)",
                searchQuery = "Show Radyo",
                streams = mutableListOf(
                    "http://46.20.3.229/;",
                    "http://showradyo.radyotvonline.net/showradyoaac/"
                )
            ),
            RadioStation(
                id = "radyoviva",
                name = "Radyo Viva",
                cat = "pop",
                desc = "Türkçe Müziğin Keyfi",
                badge = "VVA",
                color = "linear-gradient(135deg, #fb8c00, #e65100)",
                searchQuery = "Radyo Viva",
                streams = mutableListOf(
                    "http://46.20.3.231/;"
                )
            ),
            RadioStation(
                id = "radyod",
                name = "Radyo D",
                cat = "pop",
                desc = "Müziğin D Hali • Türkçe Pop",
                badge = "RD",
                color = "linear-gradient(135deg, #039be5, #01579b)",
                searchQuery = "Radyo D",
                streams = mutableListOf(
                    "https://radyo.duhnet.tv/radyod"
                )
            ),
            RadioStation(
                id = "kafaradyo",
                name = "Kafa Radyo",
                cat = "news",
                desc = "Konuşan Türkiye • Kültür & Sohbet",
                badge = "KFA",
                color = "linear-gradient(135deg, #fbc02d, #f57f17)",
                searchQuery = "Kafa Radyo",
                streams = mutableListOf(
                    "https://moondigitalmaster.radyotvonline.net/kafaradyo/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "ntvradyo",
                name = "NTV Radyo",
                cat = "news",
                desc = "Canlı Haber, Ekonomi ve Kültür",
                badge = "NTV",
                color = "linear-gradient(135deg, #1976d2, #0d47a1)",
                searchQuery = "NTV Radyo",
                streams = mutableListOf(
                    "https://dygedge.radyotvonline.net/ntvradyo/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "haberturkradyo",
                name = "Habertürk Radyo",
                cat = "news",
                desc = "7/24 Sıcak Gündem ve Haber",
                badge = "HT",
                color = "linear-gradient(135deg, #d32f2f, #8e0000)",
                searchQuery = "Haberturk Radyo",
                streams = mutableListOf(
                    "https://haberturkradyo.radyotvonline.net/haberturkradyo"
                )
            ),
            RadioStation(
                id = "ahaberradyo",
                name = "A Haber Radyo",
                cat = "news",
                desc = "Canlı Haber Yayını",
                badge = "AHB",
                color = "linear-gradient(135deg, #c62828, #680909)",
                searchQuery = "A Haber Radyo",
                streams = mutableListOf(
                    "https://trkvz-radyolar.ercdn.net/ahaberradyo/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "asporradyo",
                name = "A Spor Radyo",
                cat = "news",
                desc = "Canlı Maç ve Spor Gündemi",
                badge = "ASP",
                color = "linear-gradient(135deg, #2e7d32, #004d40)",
                searchQuery = "A Spor Radyo",
                streams = mutableListOf(
                    "https://trkvz-radyolar.ercdn.net/asporradyo/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "babaradyo",
                name = "Baba Radyo",
                cat = "arabesk",
                desc = "En Baba Şarkılar • Arabesk & Fantezi",
                badge = "BBA",
                color = "linear-gradient(135deg, #6d4c41, #3e2723)",
                searchQuery = "Baba Radyo",
                streams = mutableListOf(
                    "http://officialbabaradyo.radyotvonline.net/babaofficial",
                    "https://babaradyo.turkhosted.com/best/babaradyo.stream/playlist.m3u8"
                )
            ),
            RadioStation(
                id = "seymen",
                name = "Radyo Seymen",
                cat = "arabesk",
                desc = "Oyun Havaları & Ankara Türküleri",
                badge = "SYM",
                color = "linear-gradient(135deg, #00897b, #004d40)",
                searchQuery = "Radyo Seymen",
                streams = mutableListOf(
                    "https://yayin.radyoseymen.com.tr:1070/stream"
                )
            ),
            RadioStation(
                id = "lofigirl",
                name = "Lofi Chill & Drive",
                cat = "world",
                desc = "Sürüş İçin Rahatlatıcı Lofi Beats",
                badge = "LOFI",
                color = "linear-gradient(135deg, #5c6bc0, #283593)",
                searchQuery = "Lofi",
                streams = mutableListOf(
                    "https://play.streamafrica.net/lofiradio",
                    "https://streams.ilovemusic.de/iloveradio17.mp3"
                )
            ),
            RadioStation(
                id = "number1turk",
                name = "Number1 Türk FM",
                cat = "pop",
                desc = "Bir Numaralı Türkçe Hit Müzik",
                badge = "NR1",
                color = "linear-gradient(135deg, #e53935, #1e88e5)",
                searchQuery = "Number 1 Turk",
                streams = mutableListOf(
                    "https://n10101m.mediatriple.net/numberoneturk"
                )
            ),
            RadioStation(
                id = "powerturkakustik",
                name = "PowerTürk Akustik",
                cat = "slow",
                desc = "Canlı Akustik Performanslar",
                badge = "PTA",
                color = "linear-gradient(135deg, #6a1b9a, #283593)",
                searchQuery = "PowerTurk Akustik",
                streams = mutableListOf(
                    "https://live.powerapp.com.tr/powerturkakustik/mpeg/icecast.audio"
                )
            ),
            RadioStation(
                id = "slowturkradyo",
                name = "Slow Türk",
                cat = "slow",
                desc = "Aşkın Frekansı • Türkçe Slow",
                badge = "SLT",
                color = "linear-gradient(135deg, #ad1457, #311b92)",
                searchQuery = "Slow Turk",
                streams = mutableListOf(
                    "https://radyo.duhnet.tv/slowturk"
                )
            ),
            RadioStation(
                id = "radyo7",
                name = "Radyo 7",
                cat = "arabesk",
                desc = "Hayata Müzik Katın • Türkü & Özgün",
                badge = "R7",
                color = "linear-gradient(135deg, #d84315, #4e342e)",
                searchQuery = "Radyo 7",
                streams = mutableListOf(
                    "https://radyo7.radyotvonline.net/radyo7"
                )
            ),
            RadioStation(
                id = "powerturk90lar",
                name = "PowerTürk 90'lar",
                cat = "nostalji",
                desc = "90'lar Türkçe Pop Efsaneleri",
                badge = "90S",
                color = "linear-gradient(135deg, #ec407a, #7b1fa2)",
                searchQuery = "PowerTurk",
                streams = mutableListOf(
                    "https://live.powerapp.com.tr/powerturk90lar/mpeg/icecast.audio"
                )
            ),
            RadioStation(
                id = "fenomen2000ler",
                name = "Fenomen 2000'ler",
                cat = "nostalji",
                desc = "2000'lerin Unutulmaz Hitleri",
                badge = "2000",
                color = "linear-gradient(135deg, #ab47bc, #4527a0)",
                searchQuery = "Fenomen 2000",
                streams = mutableListOf(
                    "https://live.radyofenomen.com/fenomen2000ler/128/icecast.audio"
                )
            ),
            RadioStation(
                id = "joyturkrock",
                name = "JoyTürk Rock",
                cat = "nostalji",
                desc = "Türkçe Rock Klasikleri & Efsaneler",
                badge = "RCK",
                color = "linear-gradient(135deg, #37474f, #212121)",
                searchQuery = "JoyTurk Rock",
                streams = mutableListOf(
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOYTURK_ROCK.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/JOYTURK_ROCKAAC.aac"
                )
            ),
            RadioStation(
                id = "number1fm",
                name = "Number1 FM",
                cat = "world",
                desc = "Only Number One Hits",
                badge = "N1",
                color = "linear-gradient(135deg, #1565c0, #b71c1c)",
                searchQuery = "Number 1 FM",
                streams = mutableListOf(
                    "https://n10101m.mediatriple.net/numberone"
                )
            ),
            RadioStation(
                id = "nightdrive",
                name = "Synthwave Night Drive",
                cat = "world",
                desc = "Gece Sürüşü • Retrowave & Synthwave",
                badge = "SNTH",
                color = "linear-gradient(135deg, #ff007f, #5900ff)",
                searchQuery = "Nightride FM",
                streams = mutableListOf(
                    "https://stream.nightride.fm/nightride.m4a",
                    "https://stream.nightride.fm/chillsynth.m4a"
                )
            )
        ).sortedWith(
            compareBy(java.text.Collator.getInstance(java.util.Locale("tr", "TR"))) { it.name }
        )
    }
}
