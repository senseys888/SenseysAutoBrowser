package com.app45.senseysbrowser

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import org.json.JSONArray
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Sandviç menüdeki yerleşik 5-Bant Ekolayzer ve Süper Bass yöneticisi.
 *
 * Önemli Tasarım İlkesi (Ses Kesilmeme Garantisi):
 * - WebView içindeki `<video>` / `<audio>` elementleri üzerinde Web Audio API `createMediaElementSource`
 *   KULLANILMAZ; çünkü Chromium'da çapraz kaynaklı (CORS) YouTube ve radyo akışlarında
 *   `createMediaElementSource` çağrılması sesi tamamen susturur (0.0 çıkış üretir).
 * - Bunun yerine doğrudan Android işletim sisteminin donanım/DSP ses mikseri (`android.media.audiofx.Equalizer`
 *   ve `BassBoost`) kullanılır. Böylece hem Online Radyo (`MediaPlayer`) hem de WebView (YouTube,
 *   Canlı TV vb.) üzerinde ekolayzer açılıp kapatıldığında veya şablon değiştirildiğinde
 *   ses kesilmesi / ses çıkmaması sorunu yaşanmaz.
 */
object SoundEqualizerManager {

    private const val PREFS_NAME = "senseys_equalizer_prefs"
    private const val KEY_EQ_ENABLED = "eq_enabled"
    private const val KEY_EQ_PRESET = "eq_preset"
    private const val KEY_EQ_CUSTOM_BANDS = "eq_custom_bands"

    const val PRESET_SUPER_BASS = "super_bass"
    const val PRESET_POP = "pop"
    const val PRESET_ROCK = "rock"
    const val PRESET_VOCAL = "vocal"
    const val PRESET_CINEMA = "cinema"
    const val PRESET_FLAT = "flat"
    const val PRESET_CUSTOM = "custom"

    const val BAND_COUNT = 5
    const val MIN_DB = -10
    const val MAX_DB = 10

    // 5 bant referans merkez frekansları (Hz): Bas, Alt-Orta, Orta, Üst-Orta, Tiz
    private val TARGET_FREQS_HZ = doubleArrayOf(60.0, 230.0, 910.0, 3600.0, 14000.0)

    data class PresetInfo(
        val id: String,
        val title: String,
        val bandsDb: IntArray
    )

    val PRESETS: List<PresetInfo> = listOf(
        PresetInfo(PRESET_SUPER_BASS, "🔥 Süper Bass", intArrayOf(10, 7, 0, 2, 4)),
        PresetInfo(PRESET_POP, "🎵 Pop", intArrayOf(4, 2, 0, 3, 5)),
        PresetInfo(PRESET_ROCK, "🎸 Rock", intArrayOf(6, 3, -2, 4, 6)),
        PresetInfo(PRESET_VOCAL, "🎙️ Vokal", intArrayOf(-2, 1, 6, 5, 2)),
        PresetInfo(PRESET_CINEMA, "🎬 Sinema", intArrayOf(8, 4, -1, 3, 6)),
        PresetInfo(PRESET_FLAT, "⚖️ Düz", intArrayOf(0, 0, 0, 0, 0))
    )

    @Volatile
    private var isInitialized = false

    @Volatile
    private var eqEnabled: Boolean = false

    @Volatile
    private var currentPresetId: String = PRESET_SUPER_BASS

    private val currentBandsDb = IntArray(BAND_COUNT) { 0 }

    @Volatile
    private var activePlayerSessionId: Int = 0

    private var playerEqualizer: Equalizer? = null
    private var playerBassBoost: BassBoost? = null
    private var boundPlayerSessionId: Int = -1

    private var globalEqualizer: Equalizer? = null
    private var globalBassBoost: BassBoost? = null
    private val fxExecutor = Executors.newSingleThreadExecutor()

    private fun dispatchApplyEffectsAsync() {
        fxExecutor.execute {
            applyCurrentEffectsInternal()
        }
    }

    @Synchronized
    fun ensureLoaded(context: Context, applyHardwareNow: Boolean = true) {
        if (isInitialized) return
        isInitialized = true
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            eqEnabled = prefs.getBoolean(KEY_EQ_ENABLED, false)
            currentPresetId = prefs.getString(KEY_EQ_PRESET, PRESET_SUPER_BASS) ?: PRESET_SUPER_BASS

            val presetMatch = PRESETS.firstOrNull { it.id == currentPresetId }
            if (presetMatch != null) {
                for (i in 0 until BAND_COUNT) {
                    currentBandsDb[i] = presetMatch.bandsDb[i]
                }
            } else {
                val savedCustom = prefs.getString(KEY_EQ_CUSTOM_BANDS, null)
                if (!savedCustom.isNullOrBlank()) {
                    val arr = JSONArray(savedCustom)
                    for (i in 0 until minOf(BAND_COUNT, arr.length())) {
                        currentBandsDb[i] = arr.optInt(i, 0).coerceIn(MIN_DB, MAX_DB)
                    }
                } else {
                    val sb = PRESETS.first().bandsDb
                    for (i in 0 until BAND_COUNT) currentBandsDb[i] = sb[i]
                }
            }
        } catch (_: Throwable) {
        }
        if (applyHardwareNow && eqEnabled) {
            dispatchApplyEffectsAsync()
        }
    }

    private fun saveState(context: Context) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val edit = prefs.edit()
                .putBoolean(KEY_EQ_ENABLED, eqEnabled)
                .putString(KEY_EQ_PRESET, currentPresetId)

            if (currentPresetId == PRESET_CUSTOM) {
                val arr = JSONArray()
                for (b in currentBandsDb) arr.put(b)
                edit.putString(KEY_EQ_CUSTOM_BANDS, arr.toString())
            }
            edit.apply()
        } catch (_: Throwable) {
        }
    }

    fun isEnabled(context: Context): Boolean {
        ensureLoaded(context)
        return eqEnabled
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context, applyHardwareNow = false)
        eqEnabled = enabled
        saveState(context)
        dispatchApplyEffectsAsync()
    }

    fun toggleEnabled(context: Context): Boolean {
        val next = !isEnabled(context)
        setEnabled(context, next)
        return next
    }

    fun getCurrentPresetId(context: Context): String {
        ensureLoaded(context)
        return currentPresetId
    }

    fun getBandsDb(context: Context): IntArray {
        ensureLoaded(context)
        return currentBandsDb.clone()
    }

    fun selectPreset(context: Context, presetId: String) {
        ensureLoaded(context, applyHardwareNow = false)
        val preset = PRESETS.firstOrNull { it.id == presetId } ?: return
        currentPresetId = preset.id
        for (i in 0 until BAND_COUNT) {
            currentBandsDb[i] = preset.bandsDb[i].coerceIn(MIN_DB, MAX_DB)
        }
        if (!eqEnabled) {
            eqEnabled = true
        }
        saveState(context)
        dispatchApplyEffectsAsync()
    }

    fun setBandLevelDb(context: Context, bandIndex: Int, valueDb: Int) {
        ensureLoaded(context, applyHardwareNow = false)
        if (bandIndex !in 0 until BAND_COUNT) return
        currentBandsDb[bandIndex] = valueDb.coerceIn(MIN_DB, MAX_DB)
        currentPresetId = PRESET_CUSTOM
        if (!eqEnabled) {
            eqEnabled = true
        }
        saveState(context)
        dispatchApplyEffectsAsync()
    }

    /**
     * `RadioPlayerEngine` içindeki `MediaPlayer` oluşturulduğunda veya hazırlandığında
     * ses oturumu kimliğini (`audioSessionId`) ekolayzere bağlar.
     */
    fun attachAudioSession(context: Context, audioSessionId: Int) {
        ensureLoaded(context, applyHardwareNow = false)
        if (audioSessionId > 0) {
            activePlayerSessionId = audioSessionId
        }
        dispatchApplyEffectsAsync()
    }

    @Synchronized
    private fun applyCurrentEffectsInternal() {
        if (!eqEnabled) {
            // Ekolayzer kapatıldığında tüm efektleri sıfırla ve devre dışı bırak (ses akışına dokunma)
            disableAndReleaseEffects()
            return
        }

        // 1. Aktif MediaPlayer oturumu varsa (Online Radyo) doğrudan o oturuma uygula;
        // Çift DSP filtresi üst üste binip donanım limiter kesilmesi (clipping dropout) yapmaması için
        // radyo aktifken global session 0 efektini devre dışı bırak.
        val sessionId = activePlayerSessionId
        if (sessionId > 0 && (RadioPlayerEngine.isRadioSessionActive() || LocalMusicPlayerManager.isMusicSessionActive())) {
            try {
                globalEqualizer?.enabled = false
                globalBassBoost?.enabled = false
            } catch (_: Throwable) {
            }
            applyToPlayerSession(sessionId)
            return
        }

        // 2. WebView (YouTube, YT Music, Canlı TV) için genel çıkış oturumuna (Session 0) güvenli uygula
        applyToGlobalSessionZero()
    }

    private fun applyToPlayerSession(sessionId: Int) {
        try {
            if (playerEqualizer == null || boundPlayerSessionId != sessionId) {
                releasePlayerEffectsOnly()
                boundPlayerSessionId = sessionId
                playerEqualizer = Equalizer(0, sessionId)
                playerBassBoost = try {
                    BassBoost(0, sessionId)
                } catch (_: Throwable) {
                    null
                }
            }
            playerEqualizer?.let { eq ->
                configureEqualizerBands(eq)
                eq.enabled = true
            }
            playerBassBoost?.let { bb ->
                configureBassBoost(bb)
            }
        } catch (_: Throwable) {
            // Cihaz DSP'si oturum efektini desteklemiyorsa sesin kesilmemesi için sessizce yoksay
        }
    }

    private fun applyToGlobalSessionZero() {
        try {
            if (globalEqualizer == null) {
                globalEqualizer = Equalizer(0, 0)
                globalBassBoost = try {
                    BassBoost(0, 0)
                } catch (_: Throwable) {
                    null
                }
            }
            globalEqualizer?.let { eq ->
                configureEqualizerBands(eq)
                eq.enabled = true
            }
            globalBassBoost?.let { bb ->
                configureBassBoost(bb)
            }
        } catch (_: Throwable) {
            // Bazı Android cihazlarda session 0 izin vermezse ses akışı normal devam eder
        }
    }

    private fun configureEqualizerBands(eq: Equalizer) {
        val numBands = eq.numberOfBands.toInt()
        if (numBands <= 0) return

        val range = eq.bandLevelRange
        val minLevel = range[0].toInt()
        val maxLevel = range[1].toInt()
        if (minLevel >= maxLevel) return

        for (band in 0 until numBands) {
            val bShort = band.toShort()
            val dbValue: Double = if (numBands == BAND_COUNT) {
                currentBandsDb[band].toDouble()
            } else {
                val centerFreqHz = try {
                    eq.getCenterFreq(bShort) / 1000.0
                } catch (_: Throwable) {
                    TARGET_FREQS_HZ[band.coerceAtMost(BAND_COUNT - 1)]
                }
                interpolateDbForFrequency(centerFreqHz)
            }

            // 1 dB = 100 millibel; donanım sınırları içinde güvenli tut (clipping/susturma önleme)
            val targetMb = (dbValue * 100.0).roundToInt()
            val safeLimit = maxOf(minLevel, -1200)..minOf(maxLevel, 1200)
            val clampedMb = targetMb.coerceIn(safeLimit).coerceIn(minLevel, maxLevel).toShort()
            try {
                eq.setBandLevel(bShort, clampedMb)
            } catch (_: Throwable) {
            }
        }
    }

    private fun configureBassBoost(bb: BassBoost) {
        try {
            if (!bb.strengthSupported) {
                bb.enabled = false
                return
            }
            val bassDb = currentBandsDb[0] // 60Hz Bas bandı
            val subBassDb = currentBandsDb[1] // 230Hz Alt-Orta bandı
            if (bassDb > 0) {
                // Süper Bass şablonunda veya yüksek bas ayarında tatlı ve güçlü alt frekans desteği
                val rawStrength = if (currentPresetId == PRESET_SUPER_BASS) {
                    850
                } else {
                    ((bassDb * 65) + (maxOf(0, subBassDb) * 20)).coerceIn(0, 850)
                }
                bb.setStrength(rawStrength.toShort())
                bb.enabled = true
            } else {
                bb.setStrength(0)
                bb.enabled = false
            }
        } catch (_: Throwable) {
        }
    }

    private fun interpolateDbForFrequency(freqHz: Double): Double {
        if (freqHz <= TARGET_FREQS_HZ[0]) return currentBandsDb[0].toDouble()
        if (freqHz >= TARGET_FREQS_HZ[BAND_COUNT - 1]) return currentBandsDb[BAND_COUNT - 1].toDouble()

        for (i in 0 until BAND_COUNT - 1) {
            val f1 = TARGET_FREQS_HZ[i]
            val f2 = TARGET_FREQS_HZ[i + 1]
            if (freqHz in f1..f2) {
                val ratio = (freqHz - f1) / (f2 - f1)
                return currentBandsDb[i] + ratio * (currentBandsDb[i + 1] - currentBandsDb[i])
            }
        }
        return 0.0
    }

    private fun releasePlayerEffectsOnly() {
        try {
            playerEqualizer?.enabled = false
            playerEqualizer?.release()
        } catch (_: Throwable) {
        }
        playerEqualizer = null

        try {
            playerBassBoost?.enabled = false
            playerBassBoost?.release()
        } catch (_: Throwable) {
        }
        playerBassBoost = null
        boundPlayerSessionId = -1
    }

    private fun disableAndReleaseEffects() {
        try {
            playerEqualizer?.let { eq ->
                val count = eq.numberOfBands.toInt()
                for (b in 0 until count) {
                    try { eq.setBandLevel(b.toShort(), 0) } catch (_: Throwable) {}
                }
                eq.enabled = false
            }
        } catch (_: Throwable) {
        }
        releasePlayerEffectsOnly()

        try {
            globalEqualizer?.let { eq ->
                val count = eq.numberOfBands.toInt()
                for (b in 0 until count) {
                    try { eq.setBandLevel(b.toShort(), 0) } catch (_: Throwable) {}
                }
                eq.enabled = false
                eq.release()
            }
        } catch (_: Throwable) {
        }
        globalEqualizer = null

        try {
            globalBassBoost?.let { bb ->
                if (bb.strengthSupported) {
                    try { bb.setStrength(0) } catch (_: Throwable) {}
                }
                bb.enabled = false
                bb.release()
            }
        } catch (_: Throwable) {
        }
        globalBassBoost = null
    }
}
