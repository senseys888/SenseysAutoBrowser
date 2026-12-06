package com.app45.senseysbrowser

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * ExoPlayer PCM akışından 2048-noktalı FFT ile 24 bantlı canlı frekans spektrumu çıkaran,
 * AudioTrack / Bluetooth A2DP / Android Auto ses arabelleği gecikmesini (latency) telafi etmek için
 * zaman damgalı halka arabellek (delay buffer) kullanan ve bas vuruşlarına (kick transient)
 * yüksek duyarlılık sağlayan ses işlemcisi.
 */
@OptIn(UnstableApi::class)
class SpectrumAudioProcessor : BaseAudioProcessor() {

    companion object {
        const val BANDS = 24
        private const val N = 2048
        private const val HOP_SAMPLES = 1024 // ~23 ms @ 44.1 kHz (~43 Hz analiz hızı)
        private const val HISTORY_SIZE = 64  // ~1.5 sn ExoPlayer paket (burst) arabelleği

        private val historyLock = Any()
        private val historyTimes = LongArray(HISTORY_SIZE)
        private val historyFrames = Array(HISTORY_SIZE) { FloatArray(BANDS) }
        private val historyBass = FloatArray(HISTORY_SIZE)
        private var historyWriteIdx = 0
        private var historyCount = 0
        private var lastScheduledPlayTimeMs = 0L

        @Volatile
        var levels = FloatArray(BANDS)

        @Volatile
        var bassPulse: Float = 0f

        /**
         * ExoPlayer'ın toplu (burst) PCM çözme farkını ve araç Bluetooth gecikmesini telafi ederek
         * tam o an hoparlörden duyulan ses karesine karşılık gelen spektrumu döndürür.
         */
        fun getSynchronizedSnapshot(extraOutputDelayMs: Long): Pair<FloatArray, Float> {
            val targetTime = SystemClock.elapsedRealtime() - extraOutputDelayMs.coerceIn(0L, 450L)
            synchronized(historyLock) {
                if (historyCount == 0) {
                    return levels.copyOf() to bassPulse
                }
                var bestIdx = (historyWriteIdx - 1 + HISTORY_SIZE) % HISTORY_SIZE
                var bestDiff = Long.MAX_VALUE
                for (k in 0 until historyCount) {
                    val idx = (historyWriteIdx - 1 - k + HISTORY_SIZE * 2) % HISTORY_SIZE
                    val diff = abs(historyTimes[idx] - targetTime)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        bestIdx = idx
                    }
                }
                return historyFrames[bestIdx].copyOf() to historyBass[bestIdx]
            }
        }

        fun clearHistory() {
            synchronized(historyLock) {
                historyCount = 0
                historyWriteIdx = 0
                lastScheduledPlayTimeMs = 0L
                historyTimes.fill(0L)
                historyBass.fill(0f)
                for (f in historyFrames) f.fill(0f)
            }
            levels = FloatArray(BANDS)
            bassPulse = 0f
        }
    }

    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val ring = FloatArray(N)
    private var ringPos = 0
    private var samplesSinceAnalyze = 0
    private val hann = FloatArray(N) { (0.5 - 0.5 * cos(2.0 * PI * it / (N - 1))).toFloat() }
    private val smooth = FloatArray(BANDS)
    private val bandBaseline = FloatArray(BANDS)
    private var smoothBassPulse = 0f
    private var sampleRate = 44100
    private var channels = 2

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return

        // Orijinal PCM verisine dokunmadan analiz halkasına kopyala
        val src = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
        val frameBytes = 2 * channels
        var pos = src.position()
        var addedSamples = 0
        while (pos + frameBytes <= src.limit()) {
            var sum = 0
            for (c in 0 until channels) sum += src.getShort(pos + 2 * c)
            ring[ringPos] = sum / (channels * 32768f)
            ringPos = (ringPos + 1) % N
            pos += frameBytes
            addedSamples++
        }

        // Sesi aynen çıkışa geçir
        val out = replaceOutputBuffer(size)
        out.put(inputBuffer)
        out.flip()

        samplesSinceAnalyze += addedSamples
        if (samplesSinceAnalyze >= HOP_SAMPLES) {
            samplesSinceAnalyze %= HOP_SAMPLES
            analyze()
        }
    }

    private fun analyze() {
        for (i in 0 until N) {
            re[i] = ring[(ringPos + i) % N] * hann[i]
            im[i] = 0f
        }
        fft(re, im)

        val minF = 38f
        val maxF = min(15500f, sampleRate / 2f)
        val binHz = sampleRate.toFloat() / N
        val result = FloatArray(BANDS)
        var bassEnergySum = 0f
        var bassTransientSum = 0f

        for (b in 0 until BANDS) {
            val f0 = minF * (maxF / minF).pow(b / BANDS.toFloat())
            val f1 = minF * (maxF / minF).pow((b + 1) / BANDS.toFloat())
            val i0 = (f0 / binHz).toInt().coerceIn(1, N / 2 - 1)
            val i1 = (f1 / binHz).toInt().coerceIn(i0 + 1, N / 2)
            var peak = 0f
            for (i in i0 until i1) {
                val m = sqrt(re[i] * re[i] + im[i] * im[i]) / (N / 4f)
                if (m > peak) peak = m
            }

            // Gürültü tabanını -52 dB'e çekerek sessiz anlarda çubukların temizce inmesini sağla
            val db = 20f * log10(peak + 1e-6f)
            val linearNorm = ((db + 52f) / 52f).coerceIn(0f, 1f)

            // Hareketli taban (baseline) ile ani vuruş (kick/bass transient) farkını yakala
            bandBaseline[b] = bandBaseline[b] * 0.90f + linearNorm * 0.10f
            val transientBoost = (linearNorm - bandBaseline[b]).coerceAtLeast(0f)

            // Güç eğrisi (pow) ile yüksek sesli parçalarda tavana yapışmayı önle, bas vuruşlarını keskinleştir
            val shaped = if (b < 8) {
                // Sub-bass & kick (38 Hz - 240 Hz): vuruş anında hızlı sıçrama, arasında net düşüş
                val bassCurve = linearNorm.pow(1.32f) * (1.28f - b * 0.03f)
                val punch = transientBoost * 1.15f
                bassEnergySum += linearNorm
                bassTransientSum += transientBoost
                (bassCurve + punch).coerceIn(0f, 1f)
            } else {
                // Orta & Tiz bantlar
                val midHighCurve = linearNorm.pow(1.22f) * 1.05f
                (midHighCurve + transientBoost * 0.55f).coerceIn(0f, 1f)
            }

            // Baslar için keskin düşüş (ritmi anında takip), tizler için akıcı sönümleme
            val decay = if (b < 8) 0.66f else 0.78f
            smooth[b] = if (shaped > smooth[b]) {
                // Hızlı hücum (attack): vuruş gecikmesiz yansısın
                smooth[b] * 0.15f + shaped * 0.85f
            } else {
                smooth[b] * decay + shaped * (1f - decay)
            }
            result[b] = smooth[b].coerceIn(0f, 1f)
        }

        val rawBassPulse = ((bassEnergySum / 8f).pow(1.25f) * 0.85f + (bassTransientSum / 8f) * 1.85f)
            .coerceIn(0f, 1f)
        smoothBassPulse = if (rawBassPulse > smoothBassPulse) {
            smoothBassPulse * 0.15f + rawBassPulse * 0.85f
        } else {
            smoothBassPulse * 0.68f + rawBassPulse * 0.32f
        }

        val now = SystemClock.elapsedRealtime()
        val hopDurationMs = ((HOP_SAMPLES * 1000L) / sampleRate.coerceAtLeast(8000)).coerceIn(10L, 50L)
        synchronized(historyLock) {
            val nextPlayTime = if (lastScheduledPlayTimeMs < now - 80L) {
                now
            } else {
                (lastScheduledPlayTimeMs + hopDurationMs).coerceAtMost(now + 1100L)
            }
            lastScheduledPlayTimeMs = nextPlayTime
            System.arraycopy(result, 0, historyFrames[historyWriteIdx], 0, BANDS)
            historyTimes[historyWriteIdx] = nextPlayTime
            historyBass[historyWriteIdx] = smoothBassPulse
            historyWriteIdx = (historyWriteIdx + 1) % HISTORY_SIZE
            if (historyCount < HISTORY_SIZE) historyCount++
        }
        levels = result
        bassPulse = smoothBassPulse
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    override fun onFlush() {
        smooth.fill(0f)
        bandBaseline.fill(0f)
        smoothBassPulse = 0f
        samplesSinceAnalyze = 0
        clearHistory()
    }

    override fun onReset() {
        onFlush()
    }
}
