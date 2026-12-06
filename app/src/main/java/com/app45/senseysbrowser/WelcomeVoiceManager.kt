package com.app45.senseysbrowser

import android.Manifest
import android.app.Activity
import android.app.UiModeManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import java.util.Locale

/**
 * Arabaya binildiğinde (Android Auto projeksiyonu, Renault OpenR Link / AAOS araç ekranı
 * veya Araç Bluetooth bağlantısı kurulduğunda) kullanıcının belirlediği karşılama metnini
 * Türkçe TextToSpeech (TTS) ile araç hoparlörlerinden seslendiren yönetici modül.
 */
object WelcomeVoiceManager {

    private const val PREFS_NAME = "senseys_welcome_voice_prefs"
    private const val KEY_ENABLED = "welcome_voice_enabled"
    private const val KEY_MESSAGE = "welcome_voice_message"
    private const val KEY_TRIGGER_MODE = "welcome_voice_trigger_mode"
    private const val KEY_DELAY_SEC = "welcome_voice_delay_sec"
    private const val KEY_SMART_TIME_GREETING = "welcome_smart_time_greeting"
    private const val KEY_USER_TITLE = "welcome_user_title"
    private const val KEY_GREETING_TEMPLATE = "welcome_greeting_template_v2"
    private const val KEY_WEATHER_MASTER_ENABLED = "welcome_weather_master_enabled"
    private const val KEY_CURRENT_WEATHER = "welcome_current_weather_enabled"
    private const val KEY_RAIN_FORECAST = "welcome_rain_forecast_enabled"
    private const val KEY_DAILY_SUMMARY = "welcome_daily_summary_enabled"

    const val DEFAULT_WELCOME_MESSAGE = "Ooo Şevki Abi hoş geldin"
    const val DEFAULT_USER_TITLE = "Şevki Abi"
    const val DEFAULT_GREETING_TEMPLATE =
        "{hitap} {isim}, Bugün {tarih}, Hava {konum} şu an {derece} derece, gün içerisinde en düşük sıcaklık {min}, en yüksek sıcaklık {max} derece olacak. {yagis} İyi ve dikkatli sürüşler"

    /** Sadece araç ortamında (Android Auto / AAOS araç ekranı) seslendir */
    const val MODE_CAR_ONLY = "car_only"

    /** Android Auto, AAOS veya Araç Bluetooth bağlantısı kurulduğunda seslendir */
    const val MODE_BT_OR_CAR = "bt_or_car"

    /** Hem araç bağlantısında hem de telefonda uygulama açıldığında seslendir */
    const val MODE_ALWAYS = "always"

    private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
    private val CAR_CONNECTION_URI: Uri = Uri.parse("content://androidx.car.app.connection")
    private const val CAR_CONNECTION_COLUMN = "CarConnectionState"

    // Aynı sürüş içinde tekrar tekrar konuşmasını önleyen oturum bayrakları
    @Volatile
    private var hasGreetedInCurrentCarSession: Boolean = false

    @Volatile
    private var hasGreetedInCurrentAppLaunch: Boolean = false

    @Volatile
    private var isProjectionServiceAlive: Boolean = false

    @Volatile
    private var lastSpeechTimestampMs: Long = 0L

    @Volatile
    private var lastCarScreenOffElapsedMs: Long = 0L

    // AAOS (yerleşik araç multimedyası) park sonrası ekran kapalı kalma eşiği (3 dakika)
    private const val AAOS_PARK_RESET_MS = 3 * 60 * 1000L
    private const val MIN_REPEAT_COOLDOWN_MS = 12_000L
    // Kilitli/dondurulmuş arka plan sürecinde bekleyen konuşmaların sonradan evde okunmasını önleyen tazelik sınırı
    private const val MAX_PENDING_SPEECH_AGE_MS = 25_000L

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var ttsEngine: TextToSpeech? = null

    @Volatile
    private var isTtsInitializing: Boolean = false

    @Volatile
    private var isTtsReady: Boolean = false

    @Volatile
    private var triedGoogleTtsFallback: Boolean = false

    @Volatile
    private var pendingUtterance: PendingSpeech? = null

    @Volatile
    private var activeCompletionCallback: (() -> Unit)? = null

    @Volatile
    private var activeUtteranceId: String? = null

    private var transientFocusRequest: AudioFocusRequest? = null
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { }

    private data class PendingSpeech(
        val text: String,
        val isManualTest: Boolean,
        val isAutoCarGreeting: Boolean,
        val createdAtElapsedMs: Long,
        val onComplete: (() -> Unit)?
    )

    private val scheduledGreetingRunnable = object : Runnable {
        override fun run() {
            val ctx = appContextRef ?: return
            if (!isEnabled(ctx)) return
            speakComposedGreetingNow(ctx, isManualTest = false, onComposed = null)
        }
    }

    private val safetyReleaseFocusRunnable = Runnable {
        val ctx = appContextRef
        if (ctx != null) {
            releaseSpeechAudioFocus(ctx)
        }
    }

    @Volatile
    private var appContextRef: Context? = null

    // --- Ayarlar Okuma / Yazma ---

    fun isEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (!enabled) {
            mainHandler.removeCallbacks(scheduledGreetingRunnable)
            stopSpeaking(context)
        }
    }

    fun getMessage(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_MESSAGE, DEFAULT_WELCOME_MESSAGE)
        return if (raw == null) DEFAULT_WELCOME_MESSAGE else raw
    }

    fun setMessage(context: Context, message: String) {
        val cleaned = message.trim().ifEmpty { DEFAULT_WELCOME_MESSAGE }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MESSAGE, cleaned)
            .apply()
    }

    fun getTriggerMode(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val mode = prefs.getString(KEY_TRIGGER_MODE, MODE_CAR_ONLY) ?: MODE_CAR_ONLY
        return when (mode) {
            MODE_CAR_ONLY, MODE_BT_OR_CAR, MODE_ALWAYS -> mode
            else -> MODE_CAR_ONLY
        }
    }

    fun setTriggerMode(context: Context, mode: String) {
        val valid = when (mode) {
            MODE_CAR_ONLY, MODE_BT_OR_CAR, MODE_ALWAYS -> mode
            else -> MODE_CAR_ONLY
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TRIGGER_MODE, valid)
            .apply()
    }

    fun getDelaySeconds(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_DELAY_SEC, 2).coerceIn(0, 10)
    }

    fun setDelaySeconds(context: Context, seconds: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DELAY_SEC, seconds.coerceIn(0, 10))
            .apply()
    }

    fun isSmartTimeGreetingEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_SMART_TIME_GREETING, true)
    }

    fun setSmartTimeGreetingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SMART_TIME_GREETING, enabled)
            .apply()
    }

    fun getUserTitle(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_USER_TITLE, DEFAULT_USER_TITLE) ?: DEFAULT_USER_TITLE
        return if (stored == "Şevki abi") DEFAULT_USER_TITLE else stored
    }

    fun setUserTitle(context: Context, title: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_USER_TITLE, title.trim())
            .apply()
    }

    fun getGreetingTemplate(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_GREETING_TEMPLATE, DEFAULT_GREETING_TEMPLATE)
        return if (raw.isNullOrBlank()) DEFAULT_GREETING_TEMPLATE else raw
    }

    fun setGreetingTemplate(context: Context, template: String) {
        val cleaned = template.trim().ifEmpty { DEFAULT_GREETING_TEMPLATE }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GREETING_TEMPLATE, cleaned)
            .apply()
    }

    fun resetGreetingTemplate(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GREETING_TEMPLATE, DEFAULT_GREETING_TEMPLATE)
            .putString(KEY_USER_TITLE, DEFAULT_USER_TITLE)
            .putBoolean(KEY_SMART_TIME_GREETING, true)
            .apply()
    }

    fun isCurrentWeatherEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_CURRENT_WEATHER, true)
    }

    fun setCurrentWeatherEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CURRENT_WEATHER, enabled)
            .apply()
    }

    fun isRainForecastEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_RAIN_FORECAST, true)
    }

    fun setRainForecastEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RAIN_FORECAST, enabled)
            .apply()
    }

    fun isDailySummaryEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DAILY_SUMMARY, true)
    }

    fun setDailySummaryEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DAILY_SUMMARY, enabled)
            .apply()
    }

    fun isWeatherMasterEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val master = prefs.getBoolean(KEY_WEATHER_MASTER_ENABLED, true)
        if (!master) return false
        return isCurrentWeatherEnabled(context) ||
            isRainForecastEnabled(context) ||
            isDailySummaryEnabled(context)
    }

    fun setWeatherMasterEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit().putBoolean(KEY_WEATHER_MASTER_ENABLED, enabled)
        if (enabled &&
            !prefs.getBoolean(KEY_CURRENT_WEATHER, true) &&
            !prefs.getBoolean(KEY_RAIN_FORECAST, true) &&
            !prefs.getBoolean(KEY_DAILY_SUMMARY, true)
        ) {
            editor.putBoolean(KEY_CURRENT_WEATHER, true)
            editor.putBoolean(KEY_RAIN_FORECAST, true)
            editor.putBoolean(KEY_DAILY_SUMMARY, true)
        }
        editor.apply()
    }

    fun hasAnyWeatherAddonEnabled(context: Context): Boolean {
        return isWeatherMasterEnabled(context)
    }

    fun ensureBluetoothPermissionIfNeeded(activity: Activity?) {
        if (activity == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                try {
                    activity.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 4518)
                } catch (_: Exception) {
                }
            }
        }
    }

    // --- Araç Bağlantısı ve Oturum Algılama ---

    /**
     * Cihazın o an Android Auto projeksiyonunda veya yerleşik araç multimedya sisteminde (AAOS)
     * olup olmadığını kontrol eder.
     */
    fun isInCarEnvironment(context: Context): Boolean {
        if (isProjectionServiceAlive) return true
        if (ScreenMirrorService.isCarDevice(context)) return true

        try {
            val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_CAR) {
                return true
            }
        } catch (_: Exception) {
        }

        // Jetpack / Gearhead CarConnection ContentProvider sorgusu (0 = bağlı değil, 1 = AAOS, 2 = Android Auto)
        try {
            context.contentResolver.query(
                CAR_CONNECTION_URI,
                arrayOf(CAR_CONNECTION_COLUMN),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val colIdx = cursor.getColumnIndex(CAR_CONNECTION_COLUMN)
                    if (colIdx >= 0 && cursor.getInt(colIdx) > 0) {
                        return true
                    }
                }
            }
        } catch (_: Throwable) {
        }

        return false
    }

    /**
     * Bağlı olan Bluetooth cihazının araç ses/eller serbest sistemi (veya ses profili) olup olmadığını kontrol eder.
     */
    fun isCarBluetoothDevice(context: Context, device: BluetoothDevice?): Boolean {
        if (device == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                // İzin yoksa bile genel ses yönlendirmesi A2DP/SCO aktif mi kontrol et
                return isBluetoothAudioRouted(context)
            }
        }
        return try {
            val btClass = device.bluetoothClass
            val devClass = btClass?.deviceClass ?: -1
            val majorClass = btClass?.majorDeviceClass ?: -1
            val devName = (device.name ?: "").lowercase(Locale.ROOT)

            val isCarByName = devName.contains("car") ||
                devName.contains("auto") ||
                devName.contains("renault") ||
                devName.contains("openr") ||
                devName.contains("r-link") ||
                devName.contains("fiat") ||
                devName.contains("uconnect") ||
                devName.contains("vw") ||
                devName.contains("myvw") ||
                devName.contains("ford") ||
                devName.contains("sync") ||
                devName.contains("toyota") ||
                devName.contains("hyundai") ||
                devName.contains("kia") ||
                devName.contains("peugeot") ||
                devName.contains("citroen") ||
                devName.contains("opel") ||
                devName.contains("honda") ||
                devName.contains("bmw") ||
                devName.contains("mb ") ||
                devName.contains("mercedes") ||
                devName.contains("audi") ||
                devName.contains("skoda") ||
                devName.contains("seat") ||
                devName.contains("dacia") ||
                devName.contains("nissan") ||
                devName.contains("chery") ||
                devName.contains("togg") ||
                devName.contains("tesla") ||
                devName.contains("multimedia") ||
                devName.contains("handsfree") ||
                devName.contains("bt_audio")

            val isAudioVideo = devClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO ||
                devClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE ||
                majorClass == BluetoothClass.Device.Major.AUDIO_VIDEO

            isCarByName || isAudioVideo
        } catch (_: SecurityException) {
            isBluetoothAudioRouted(context)
        } catch (_: Exception) {
            false
        }
    }

    private fun isBluetoothAudioRouted(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            @Suppress("DEPRECATION")
            if (am.isBluetoothA2dpOn || am.isBluetoothScoOn) return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                outputs.any {
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isEligibleForAutoGreetingNow(context: Context): Boolean {
        val mode = getTriggerMode(context)
        if (mode == MODE_ALWAYS) return true
        if (isInCarEnvironment(context)) return true
        if (mode == MODE_BT_OR_CAR && isBluetoothAudioRouted(context)) return true
        return false
    }

    fun onProjectionServiceCreated(context: Context) {
        appContextRef = context.applicationContext
        isProjectionServiceAlive = true
        onCarConnectedOrOpened(context, source = "projection_service")
    }

    fun onProjectionServiceDestroyed(context: Context) {
        isProjectionServiceAlive = false
        // Android Auto bağlantısı tamamen kapandıysa bir sonraki binişte tekrar karşılaması için sıfırla
        // ve asılı kalmış otomatik araç karşılama kuyruğunu temizle
        mainHandler.postDelayed({
            if (!isProjectionServiceAlive && !isInCarEnvironment(context)) {
                hasGreetedInCurrentCarSession = false
                mainHandler.removeCallbacks(scheduledGreetingRunnable)
                if (pendingUtterance?.isAutoCarGreeting == true) {
                    pendingUtterance = null
                }
            }
        }, 2500L)
    }

    /**
     * Android Auto bağlandığında, CarBrowserActivity açıldığında veya Car Mode aktifleştiğinde çağrılır.
     */
    fun onCarConnectedOrOpened(context: Context, source: String = "car") {
        val appCtx = context.applicationContext
        appContextRef = appCtx

        if (!isEnabled(appCtx)) return
        if (hasGreetedInCurrentCarSession) return

        val now = SystemClock.elapsedRealtime()
        if (lastSpeechTimestampMs > 0L && (now - lastSpeechTimestampMs) < MIN_REPEAT_COOLDOWN_MS) {
            hasGreetedInCurrentCarSession = true
            return
        }

        hasGreetedInCurrentCarSession = true
        hasGreetedInCurrentAppLaunch = true

        // TTS motorunu şimdiden ısıt (bağlantı gecikmesi sırasında hazır olsun)
        prewarmTts(appCtx)

        val delayMs = getDelaySeconds(appCtx) * 1000L
        mainHandler.removeCallbacks(scheduledGreetingRunnable)
        if (delayMs <= 0L) {
            mainHandler.post(scheduledGreetingRunnable)
        } else {
            mainHandler.postDelayed(scheduledGreetingRunnable, delayMs)
        }
    }

    /**
     * Araç bağlantısı kesildiğinde (Android Auto çıkış / araçtan iniş) oturumu sıfırlar.
     * Böylece kullanıcı arabaya bir sonraki binişinde yeniden karşılanır.
     */
    fun onCarDisconnected(context: Context) {
        appContextRef = context.applicationContext
        if (!isProjectionServiceAlive && !isInCarEnvironment(context)) {
            hasGreetedInCurrentCarSession = false
            mainHandler.removeCallbacks(scheduledGreetingRunnable)
            if (pendingUtterance?.isAutoCarGreeting == true) {
                pendingUtterance = null
            }
        }
    }

    fun onDeviceScreenOff(context: Context) {
        if (ScreenMirrorService.isCarDevice(context)) {
            lastCarScreenOffElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    fun onDeviceScreenOn(context: Context) {
        if (ScreenMirrorService.isCarDevice(context)) {
            val offAt = lastCarScreenOffElapsedMs
            if (offAt > 0L && (SystemClock.elapsedRealtime() - offAt) >= AAOS_PARK_RESET_MS) {
                lastCarScreenOffElapsedMs = 0L
                hasGreetedInCurrentCarSession = false
                onCarConnectedOrOpened(context, source = "aaos_wakeup")
            }
        }
    }

    /**
     * MainActivity (Telefon veya Renault OpenR Link AAOS) açıldığında çağrılır.
     */
    fun onMainActivityStarted(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!isEnabled(appCtx)) return

        Thread {
            // 1. Eğer cihaz zaten araç ekranıysa (AAOS) veya telefon o an Android Auto'ya bağlıysa:
            if (isInCarEnvironment(appCtx)) {
                onCarConnectedOrOpened(appCtx, source = "main_activity_in_car")
                return@Thread
            }

            // 2. Eğer kullanıcı "Araç Bluetooth / Android Auto" modunu seçtiyse ve şu an Bluetooth ses bağlıysa:
            val mode = getTriggerMode(appCtx)
            if (mode == MODE_BT_OR_CAR && isBluetoothAudioRouted(appCtx)) {
                onCarConnectedOrOpened(appCtx, source = "main_activity_bt_audio")
                return@Thread
            }

            // 3. Eğer kullanıcı "Uygulama Her Açıldığında (Telefon & Araç)" modunu seçtiyse:
            if (mode == MODE_ALWAYS && !hasGreetedInCurrentAppLaunch) {
                val now = SystemClock.elapsedRealtime()
                if (lastSpeechTimestampMs == 0L || (now - lastSpeechTimestampMs) >= MIN_REPEAT_COOLDOWN_MS) {
                    hasGreetedInCurrentAppLaunch = true
                    prewarmTts(appCtx)
                    val delayMs = (getDelaySeconds(appCtx) * 500L).coerceAtMost(2000L)
                    mainHandler.removeCallbacks(scheduledGreetingRunnable)
                    mainHandler.postDelayed(scheduledGreetingRunnable, delayMs)
                }
            }
        }.start()
    }

    fun onMainActivityDestroyed(context: Context) {
        if (!isInCarEnvironment(context)) {
            hasGreetedInCurrentAppLaunch = false
        }
    }

    // --- TTS Seslendirme Motoru ---

    fun prewarmTts(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (hasAnyWeatherAddonEnabled(appCtx)) {
            SmartWeatherHelper.refreshWeatherAsync(appCtx)
        }
        // İlk ekran çizimini (Android Auto Projection Surface el sıkışmasını) geciktirmemek için
        // TTS servis bağlantısını kısa bir gecikmeyle başlat
        mainHandler.postDelayed({
            ensureTtsInitialized(appCtx)
        }, 650L)
    }

    /**
     * Seçili tüm akıllı karşılama ayarlarına (saate göre hitap / sabit metin + anlık hava + yağış + gün özeti)
     * göre gerekirse hızlıca hava durumunu tazeleyip tam karşılama metnini seslendirir.
     */
    fun speakComposedGreetingNow(
        context: Context,
        isManualTest: Boolean = false,
        onComposed: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        Thread {
            if (!isManualTest && !isEligibleForAutoGreetingNow(appCtx)) {
                return@Thread
            }
            if (hasAnyWeatherAddonEnabled(appCtx)) {
                SmartWeatherHelper.ensureWeatherReadyQuick(appCtx, maxWaitMs = if (isManualTest) 2200L else 1400L)
            }
            if (!isManualTest && !isEligibleForAutoGreetingNow(appCtx)) {
                return@Thread
            }
            val composed = SmartWeatherHelper.composeGreetingSpeech(appCtx).trim()
            val requiresCarCheck = !isManualTest && getTriggerMode(appCtx) != MODE_ALWAYS
            mainHandler.post {
                onComposed?.invoke(composed)
                if (composed.isNotEmpty()) {
                    speakInternal(
                        appCtx = appCtx,
                        text = composed,
                        isManualTest = isManualTest,
                        isAutoCarGreeting = requiresCarCheck,
                        onComplete = null
                    )
                }
            }
        }.start()
    }

    fun isCurrentlySpeaking(): Boolean {
        return activeUtteranceId != null || pendingUtterance != null
    }

    /**
     * Ana ekrandaki kısayol butonu için: Önce anlık güncel hava durumunu internetten tazeler,
     * ardından açılıştaki hitap ("Hoş geldin / Günaydın Şevki Abi") olmadan doğrudan güncel tarih,
     * hava durumu, yağış tahmini ve sürüş dileğini seslendirir.
     */
    fun speakLiveBriefingNow(
        context: Context,
        onStarted: ((String) -> Unit)? = null,
        onFinished: (() -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        prewarmTts(appCtx)
        Thread {
            SmartWeatherHelper.fetchFreshWeatherQuick(appCtx, maxWaitMs = 2600L)
            val briefing = SmartWeatherHelper.composeLiveBriefingWithoutWelcome(appCtx).trim()
            mainHandler.post {
                if (briefing.isNotEmpty()) {
                    onStarted?.invoke(briefing)
                    speakInternal(appCtx, briefing, isManualTest = true, onComplete = onFinished)
                } else {
                    onFinished?.invoke()
                }
            }
        }.start()
    }

    /**
     * Menüdeki "Şimdi Dinle / Test Et" butonu veya Sesli Asistan geri bildirimi için doğrudan seslendirme.
     */
    fun speakNow(context: Context, rawText: String, isManualTest: Boolean = false, onComplete: (() -> Unit)? = null) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val cleanText = rawText.trim()
        if (cleanText.isEmpty()) {
            if (isManualTest) {
                mainHandler.post {
                    Toast.makeText(appCtx, "⚠️ Lütfen önce okunacak bir karşılama metni yazın.", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        speakInternal(appCtx, cleanText, isManualTest = isManualTest, onComplete = onComplete)
    }

    fun stopSpeaking(context: Context) {
        mainHandler.post {
            try {
                pendingUtterance = null
                activeCompletionCallback = null
                activeUtteranceId = null
                ttsEngine?.stop()
            } catch (_: Exception) {
            }
            releaseSpeechAudioFocus(context.applicationContext)
        }
    }

    private fun speakInternal(
        appCtx: Context,
        text: String,
        isManualTest: Boolean,
        isAutoCarGreeting: Boolean = false,
        onComplete: (() -> Unit)?
    ) {
        mainHandler.post {
            pendingUtterance = PendingSpeech(
                text = text,
                isManualTest = isManualTest,
                isAutoCarGreeting = isAutoCarGreeting,
                createdAtElapsedMs = SystemClock.elapsedRealtime(),
                onComplete = onComplete
            )
            if (isTtsReady && ttsEngine != null) {
                flushPendingSpeech(appCtx)
            } else {
                ensureTtsInitialized(appCtx)
            }
        }
    }

    private fun ensureTtsInitialized(appCtx: Context, forceGoogleEngine: Boolean = false) {
        if (isTtsReady && ttsEngine != null) return
        if (isTtsInitializing && !forceGoogleEngine) return

        isTtsInitializing = true
        try {
            try {
                ttsEngine?.shutdown()
            } catch (_: Exception) {
            }
            ttsEngine = null

            val initListener = TextToSpeech.OnInitListener { status ->
                mainHandler.post {
                    isTtsInitializing = false
                    if (status == TextToSpeech.SUCCESS && ttsEngine != null) {
                        configureTtsEngine(appCtx, ttsEngine!!)
                        isTtsReady = true
                        flushPendingSpeech(appCtx)
                    } else if (!triedGoogleTtsFallback && isPackageInstalled(appCtx, GOOGLE_TTS_PACKAGE)) {
                        triedGoogleTtsFallback = true
                        ensureTtsInitialized(appCtx, forceGoogleEngine = true)
                    } else {
                        isTtsReady = false
                        val pending = pendingUtterance
                        pendingUtterance = null
                        if (pending?.isManualTest == true) {
                            Toast.makeText(
                                appCtx,
                                "⚠️ Cihazda Türkçe seslendirme (TTS) motoru başlatılamadı. Lütfen Google Ses Hizmetleri'ni kontrol edin.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }

            ttsEngine = if (forceGoogleEngine) {
                TextToSpeech(appCtx, initListener, GOOGLE_TTS_PACKAGE)
            } else {
                TextToSpeech(appCtx, initListener)
            }
        } catch (e: Exception) {
            isTtsInitializing = false
            isTtsReady = false
            if (pendingUtterance?.isAutoCarGreeting == true) {
                pendingUtterance = null
            }
        }
    }

    private fun configureTtsEngine(appCtx: Context, engine: TextToSpeech) {
        try {
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            engine.setAudioAttributes(audioAttrs)
        } catch (_: Exception) {
        }

        try {
            val trLocale = Locale.forLanguageTag("tr-TR")
            val langRes = engine.setLanguage(trLocale)
            if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.language = Locale.getDefault()
            }
        } catch (_: Exception) {
        }

        try {
            engine.setPitch(1.0f)
            engine.setSpeechRate(1.0f)
        } catch (_: Exception) {
        }

        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post {
                    RadioPlayerEngine.setDuckingVolume(true)
                    LocalMusicPlayerManager.setDuckingVolume(true)
                }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post {
                    releaseSpeechAudioFocus(appCtx)
                    if (utteranceId != null && utteranceId == activeUtteranceId) {
                        val cb = activeCompletionCallback
                        activeCompletionCallback = null
                        activeUtteranceId = null
                        cb?.invoke()
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post {
                    releaseSpeechAudioFocus(appCtx)
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post {
                    releaseSpeechAudioFocus(appCtx)
                }
            }
        })
    }

    private fun flushPendingSpeech(appCtx: Context) {
        val pending = pendingUtterance ?: return
        val engine = ttsEngine ?: return
        pendingUtterance = null

        // Arka planda/kilit ekranında dondurulup sonradan evde uyanan bayat konuşmaları iptal et
        val ageMs = SystemClock.elapsedRealtime() - pending.createdAtElapsedMs
        if (!pending.isManualTest && ageMs > MAX_PENDING_SPEECH_AGE_MS) {
            pending.onComplete?.invoke()
            return
        }
        // Otomatik araç karşılamasıysa, konuşma anında hâlâ araç/BT ortamında olduğumuzu doğrula
        if (pending.isAutoCarGreeting && !isEligibleForAutoGreetingNow(appCtx)) {
            pending.onComplete?.invoke()
            return
        }

        try {
            requestSpeechAudioFocus(appCtx)
            RadioPlayerEngine.setDuckingVolume(true)
            LocalMusicPlayerManager.setDuckingVolume(true)

            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            }
            val utteranceId = "senseys_welcome_${SystemClock.elapsedRealtime()}"
            activeUtteranceId = utteranceId
            activeCompletionCallback = pending.onComplete
            val ttsFriendlyText = pending.text.replace(Regex("(?<![\\p{L}\\d])-(\\d+)"), "eksi $1")
            val res = engine.speak(ttsFriendlyText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (res == TextToSpeech.SUCCESS) {
                lastSpeechTimestampMs = SystemClock.elapsedRealtime()
                mainHandler.removeCallbacks(safetyReleaseFocusRunnable)
                mainHandler.postDelayed(safetyReleaseFocusRunnable, 35_000L)
            } else {
                activeCompletionCallback = null
                activeUtteranceId = null
                releaseSpeechAudioFocus(appCtx)
                if (!triedGoogleTtsFallback && isPackageInstalled(appCtx, GOOGLE_TTS_PACKAGE)) {
                    triedGoogleTtsFallback = true
                    isTtsReady = false
                    pendingUtterance = pending
                    ensureTtsInitialized(appCtx, forceGoogleEngine = true)
                    return
                }
            }
        } catch (_: Exception) {
            releaseSpeechAudioFocus(appCtx)
        }
    }

    private fun requestSpeechAudioFocus(appCtx: Context) {
        try {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = transientFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
                    .build().also { transientFocusRequest = it }
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseSpeechAudioFocus(appCtx: Context) {
        mainHandler.removeCallbacks(safetyReleaseFocusRunnable)
        RadioPlayerEngine.setDuckingVolume(false)
        LocalMusicPlayerManager.setDuckingVolume(false)
        try {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                transientFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusChangeListener)
            }
        } catch (_: Exception) {
        }
        // Eğer arka planda radyo, yerel müzik veya araç medya oturumu aktifse ses odağını geri koru
        if ((RadioPlayerEngine.isRadioSessionActive() && RadioPlayerEngine.isCurrentlyPlaying()) ||
            (LocalMusicPlayerManager.isMusicSessionActive() && LocalMusicPlayerManager.isCurrentlyPlaying())
        ) {
            AndroidAutoManager.requestDrivingAudioFocus(appCtx)
        }
    }

    private fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0) != null
        } catch (_: Exception) {
            false
        }
    }
}
