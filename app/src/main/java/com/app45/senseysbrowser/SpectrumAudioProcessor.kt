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
 * ForwardingAudioSink üzerinden alınan gerçek sunum zaman damgalarını (presentationTimeUs) ve
 * DefaultAudioSink donanım çalma konumunu (getCurrentPositionUs / AudioTimestamp) birebir eşleyerek
 * AudioTrack tamponu (250-750 ms) + Bluetooth A2DP / Android Auto çıkış gecikmesini mikro-saniye
 * hassasiyetinde telafi eden ses işlemcisi.
 */
@OptIn(UnstableApi::class)
class SpectrumAudioProcessor : BaseAudioProcessor() {

    companion object {
        const val BANDS = 24
        private const val N = 2048
        private const val HOP_SAMPLES = 1024 // ~23.2 ms @ 44.1 kHz, ~21.3 ms @ 48 kHz
        private const val HISTORY_SIZE = 160 // ~3.5+ sn zaman damgalı spektrum geçmişi

        private val historyLock = Any()
        private val historyPtsUs = LongArray(HISTORY_SIZE)
        private val historyFrames = Array(HISTORY_SIZE) { FloatArray(BANDS) }
        private val historyBass = FloatArray(HISTORY_SIZE)
        private var historyWriteIdx = 0
        private var historyCount = 0

        // DefaultAudioSink.getCurrentPositionUs() donanım oynatma referans noktası
        private var hasAudibleAnchor = false
        private var hasPositionAdvanced = false
        private var isSinkPlaying = false
        private var initialAnchorPtsUs = Long.MIN_VALUE
        private var lastAnchorPtsUs = Long.MIN_VALUE
        private var lastAnchorRealtimeUs = 0L

        @Volatile
        var levels = FloatArray(BANDS)

        @Volatile
        var bassPulse: Float = 0f

        /**
         * ForwardingAudioSink.getCurrentPositionUs() tarafından ExoPlayer ses iş parçacığında çağrılır.
         * AudioTrack iç tamponunu ve Android Audio HAL gecikmesini düşmüş gerçek çalma konumunu kaydeder.
         */
        fun updateAudiblePositionUs(positionUs: Long) {
            val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
            synchronized(historyLock) {
                if (!hasAudibleAnchor) {
                    initialAnchorPtsUs = positionUs
                    lastAnchorPtsUs = positionUs
                    lastAnchorRealtimeUs = nowUs
                    hasAudibleAnchor = true
                    hasPositionAdvanced = false
                } else {
                    if (abs(positionUs - lastAnchorPtsUs) > 2_000_000L) {
                        // Flush olmadan gerçekleşen büyük süreksizlik (discontinuity) durumu
                        initialAnchorPtsUs = positionUs
                        hasPositionAdvanced = false
                    } else if (positionUs > initialAnchorPtsUs + 1_000L) {
                        // AudioTrack donanımı örnekleri fiilen dışarı vermeye başladı
                        hasPositionAdvanced = true
                    }
                    lastAnchorPtsUs = positionUs
                    lastAnchorRealtimeUs = nowUs
                }
            }
        }

        fun onSinkPlay() {
            val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
            synchronized(historyLock) {
                lastAnchorRealtimeUs = nowUs
                isSinkPlaying = true
            }
        }

        fun onSinkPause() {
            val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
            synchronized(historyLock) {
                if (hasAudibleAnchor && isSinkPlaying && hasPositionAdvanced) {
                    val deltaUs = (nowUs - lastAnchorRealtimeUs).coerceIn(0L, 250_000L)
                    lastAnchorPtsUs += deltaUs
                }
                lastAnchorRealtimeUs = nowUs
                isSinkPlaying = false
            }
        }

        /**
         * Seek veya yeni parça hazırlığında AudioSink flush edildiğinde geçmişi temizler.
         * Not: DefaultAudioSink.flush() iç 'playing' durumunu sıfırlamadığı için isSinkPlaying korunur.
         */
        fun onSinkFlush() {
            synchronized(historyLock) {
                resetHistoryLocked(preservePlayingState = true)
            }
            levels = FloatArray(BANDS)
            bassPulse = 0f
        }

        fun onSinkReset() {
            synchronized(historyLock) {
                resetHistoryLocked(preservePlayingState = false)
            }
            levels = FloatArray(BANDS)
            bassPulse = 0f
        }

        fun clearHistory() {
            onSinkFlush()
        }

        private fun resetHistoryLocked(preservePlayingState: Boolean) {
            historyCount = 0
            historyWriteIdx = 0
            historyPtsUs.fill(0L)
            historyBass.fill(0f)
            for (f in historyFrames) f.fill(0f)
            hasAudibleAnchor = false
            hasPositionAdvanced = false
            initialAnchorPtsUs = Long.MIN_VALUE
            lastAnchorPtsUs = Long.MIN_VALUE
            lastAnchorRealtimeUs = 0L
            if (!preservePlayingState) {
                isSinkPlaying = false
            }
        }

        /**
         * O an hoparlörden / araç ses sisteminden fiilen duyulan ses karesine (PTS) karşılık gelen
         * spektrumu iki komşu FFT penceresi arasında doğrusal enterpolasyon yaparak döndürür.
         */
        fun getSynchronizedSnapshot(extraOutputDelayMs: Long): Pair<FloatArray, Float> {
            val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
            val extraDelayUs = extraOutputDelayMs.coerceIn(0L, 1200L) * 1000L

            synchronized(historyLock) {
                if (!hasAudibleAnchor || historyCount == 0) {
                    return FloatArray(BANDS) to 0f
                }

                val interpUs = if (isSinkPlaying && hasPositionAdvanced) {
                    (nowUs - lastAnchorRealtimeUs).coerceIn(0L, 350_000L)
                } else {
                    0L
                }
                val targetPtsUs = lastAnchorPtsUs + interpUs - extraDelayUs

                val oldestIdx = (historyWriteIdx - historyCount + HISTORY_SIZE) % HISTORY_SIZE
                val newestIdx = (historyWriteIdx - 1 + HISTORY_SIZE) % HISTORY_SIZE
                val oldestPts = historyPtsUs[oldestIdx]
                val newestPts = historyPtsUs[newestIdx]

                // Parça başlangıcında ses henüz çıkış gecikmesini aşıp hoparlöre ulaşmadıysa erken hareket etme
                if (targetPtsUs < oldestPts) {
                    val leadInWindowUs = 30_000L
                    val aheadUs = oldestPts - targetPtsUs
                    if (aheadUs >= leadInWindowUs) {
                        return FloatArray(BANDS) to 0f
                    }
                    val fade = (1f - (aheadUs.toFloat() / leadInWindowUs.toFloat())).coerceIn(0f, 1f)
                    val out = FloatArray(BANDS)
                    val src = historyFrames[oldestIdx]
                    for (b in 0 until BANDS) out[b] = src[b] * fade
                    return out to (historyBass[oldestIdx] * fade)
                }

                // Hedef zaman en yeni analiz karesini geçtiyse (parça sonu / tampon boşalması)
                if (targetPtsUs >= newestPts) {
                    val staleUs = targetPtsUs - newestPts
                    if (staleUs >= 240_000L) {
                        return FloatArray(BANDS) to 0f
                    }
                    val decay = if (staleUs <= 40_000L) {
                        1f
                    } else {
                        (1f - ((staleUs - 40_000L).toFloat() / 200_000f)).coerceIn(0f, 1f)
                    }
                    val out = FloatArray(BANDS)
                    val src = historyFrames[newestIdx]
                    for (b in 0 until BANDS) out[b] = src[b] * decay
                    return out to (historyBass[newestIdx] * decay)
                }

                // Komşu iki FFT karesi (t0 <= targetPtsUs <= t1) arasında alt-milisaniye enterpolasyon
                for (k in 0 until historyCount - 1) {
                    val idx1 = (historyWriteIdx - 1 - k + HISTORY_SIZE * 2) % HISTORY_SIZE
                    val idx0 = (idx1 - 1 + HISTORY_SIZE) % HISTORY_SIZE
                    val t0 = historyPtsUs[idx0]
                    val t1 = historyPtsUs[idx1]
                    if (targetPtsUs in t0..t1 && t1 > t0) {
                        if (t1 - t0 <= 90_000L) {
                            val alpha = ((targetPtsUs - t0).toFloat() / (t1 - t0).toFloat()).coerceIn(0f, 1f)
                            val out = FloatArray(BANDS)
                            val f0 = historyFrames[idx0]
                            val f1 = historyFrames[idx1]
                            for (b in 0 until BANDS) {
                                out[b] = f0[b] + (f1[b] - f0[b]) * alpha
                            }
                            val pulse = historyBass[idx0] + (historyBass[idx1] - historyBass[idx0]) * alpha
                            return out to pulse
                        }
                        break
                    }
                }

                // Yedek: süreksizlik anında en yakın kareyi seç
                var bestIdx = newestIdx
                var bestDiff = Long.MAX_VALUE
                for (k in 0 until historyCount) {
                    val idx = (historyWriteIdx - 1 - k + HISTORY_SIZE * 2) % HISTORY_SIZE
                    val diff = abs(historyPtsUs[idx] - targetPtsUs)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        bestIdx = idx
                    }
                }
                return historyFrames[bestIdx].copyOf() to historyBass[bestIdx]
            }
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

    // ForwardingAudioSink.handleBuffer -> queueInput PTS köprüsü
    private var lastSeenSinkBuffer: ByteBuffer? = null
    private var pendingBufferPtsUs: Long = 0L
    private var hasPendingBufferPts: Boolean = false
    private var nextExpectedPtsUs: Long = 0L

    /**
     * ForwardingAudioSink.handleBuffer çağrısında gelen yeni PCM tamponunun başlangıç PTS değerini yakalar.
     * Aynı tampon AudioTrack dolu olduğu için birden fazla kez yeniden denenirse ilk PTS korunur.
     */
    fun onSinkInputBuffer(buffer: ByteBuffer, presentationTimeUs: Long) {
        if (buffer !== lastSeenSinkBuffer) {
            lastSeenSinkBuffer = buffer
            pendingBufferPtsUs = presentationTimeUs
            hasPendingBufferPts = true
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return

        val sr = sampleRate.coerceAtLeast(8000)
        val bufferStartPtsUs = if (hasPendingBufferPts) {
            hasPendingBufferPts = false
            pendingBufferPtsUs
        } else {
            nextExpectedPtsUs
        }

        // Orijinal PCM verisine dokunmadan analiz halkasına örnek bazında kopyala ve her HOP_SAMPLES adımda analiz et.
        // Böylece FLAC (4096 örnek), AAC (2048 örnek) veya MP3 (1152 örnek) gibi büyük paketlerde hiçbir hop atlanmaz.
        val src = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
        val frameBytes = 2 * channels
        var pos = src.position()
        var addedSamples = 0L
        val halfWindowSamples = (N / 2).toLong()

        while (pos + frameBytes <= src.limit()) {
            var sum = 0
            for (c in 0 until channels) sum += src.getShort(pos + 2 * c)
            ring[ringPos] = sum / (channels * 32768f)
            ringPos = (ringPos + 1) % N
            pos += frameBytes
            addedSamples++
            samplesSinceAnalyze++

            if (samplesSinceAnalyze >= HOP_SAMPLES) {
                samplesSinceAnalyze = 0
                // Hann penceresinin tepe noktası (merkezi) son örneğin N/2 gerisindedir
                val centerSampleOffset = addedSamples - halfWindowSamples
                val windowCenterPtsUs = bufferStartPtsUs + (centerSampleOffset * 1_000_000L) / sr
                analyze(windowCenterPtsUs)
            }
        }

        nextExpectedPtsUs = bufferStartPtsUs + (addedSamples * 1_000_000L) / sr

        // Sesi aynen çıkışa geçir
        val out = replaceOutputBuffer(size)
        out.put(inputBuffer)
        out.flip()
    }

    private fun analyze(windowCenterPtsUs: Long) {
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

        synchronized(historyLock) {
            System.arraycopy(result, 0, historyFrames[historyWriteIdx], 0, BANDS)
            historyPtsUs[historyWriteIdx] = windowCenterPtsUs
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

    private fun clearProcessorBuffers() {
        ring.fill(0f)
        ringPos = 0
        smooth.fill(0f)
        bandBaseline.fill(0f)
        smoothBassPulse = 0f
        samplesSinceAnalyze = 0
        lastSeenSinkBuffer = null
        hasPendingBufferPts = false
        pendingBufferPtsUs = 0L
        nextExpectedPtsUs = 0L
    }

    override fun onFlush() {
        clearProcessorBuffers()
        onSinkFlush()
    }

    override fun onReset() {
        clearProcessorBuffers()
        onSinkReset()
    }
}
