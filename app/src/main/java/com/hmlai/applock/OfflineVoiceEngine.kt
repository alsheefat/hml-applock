package com.hmlai.applock

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * 100% offline acoustic Voice Lock engine using AudioRecord (16 kHz PCM mono).
 * Extracts a 24-dimensional speaker & passphrase fingerprint (16 Goertzel spectral
 * bands + 4 temporal energy envelope quarters + zero-crossing rate + voiced ratio +
 * relative duration + spectral centroid) for zero-internet voice verification.
 */
object OfflineVoiceEngine {

    private const val SAMPLE_RATE = 16000
    private val BAND_FREQS = floatArrayOf(
        120f, 180f, 250f, 340f, 450f, 600f, 800f, 1050f,
        1350f, 1700f, 2100f, 2550f, 3000f, 3500f, 4000f, 4600f
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    fun recordAndExtract(
        context: Context,
        durationMs: Long = 2600L,
        onStatus: (String) -> Unit,
        onSuccess: (FloatArray) -> Unit,
        onError: (String) -> Unit
    ): () -> Unit {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onError("Microphone permission required")
            return {}
        }

        @Volatile var cancelled = false
        Thread {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val recorder = try {
                @Suppress("MissingPermission")
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (_: Exception) {
                null
            }

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                mainHandler.post { onError("Microphone unavailable") }
                return@Thread
            }

            val totalSamples = ((SAMPLE_RATE * durationMs) / 1000L).toInt()
            val captured = ShortArray(totalSamples)
            var offset = 0
            val chunk = ShortArray(minBuf / 2)

            try {
                recorder.startRecording()
                mainHandler.post { onStatus("Listening… speak your secret voice phrase") }

                while (!cancelled && offset < totalSamples) {
                    val read = recorder.read(chunk, 0, minOf(chunk.size, totalSamples - offset))
                    if (read > 0) {
                        System.arraycopy(chunk, 0, captured, offset, read)
                        offset += read
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                mainHandler.post { onError("Recording failed: ${e.message}") }
                return@Thread
            } finally {
                try { recorder.stop() } catch (_: Exception) {}
                try { recorder.release() } catch (_: Exception) {}
            }

            if (cancelled) return@Thread

            val features = extractVoiceprint(captured, offset)
            mainHandler.post {
                if (features == null) {
                    onError("Couldn't hear speech clearly. Speak a little louder.")
                } else {
                    onSuccess(features)
                }
            }
        }.start()

        return { cancelled = true }
    }

    fun matchVoiceprint(candidate: FloatArray, enrolled: FloatArray): Boolean {
        if (candidate.size != enrolled.size || candidate.size < 20) return false
        // Compare spectral bands (0..15) with cosine similarity
        var dotSpec = 0f
        var na = 0f
        var nb = 0f
        for (i in 0 until 16) {
            dotSpec += candidate[i] * enrolled[i]
            na += candidate[i] * candidate[i]
            nb += enrolled[i] * enrolled[i]
        }
        val specSim = dotSpec / (sqrt(na) * sqrt(nb)).coerceAtLeast(1e-6f)

        // Compare temporal envelope + cadence (16..23)
        var envDiff = 0f
        for (i in 16 until candidate.size) {
            envDiff += abs(candidate[i] - enrolled[i])
        }
        val envScore = 1f - (envDiff / (candidate.size - 16)).coerceIn(0f, 1f)

        return specSim >= 0.89f && envScore >= 0.72f
    }

    private fun extractVoiceprint(raw: ShortArray, len: Int): FloatArray? {
        if (len < SAMPLE_RATE / 3) return null
        val floats = FloatArray(len) { raw[it] / 32768f }

        // Frame-based Voice Activity Detection (20ms frames = 320 samples)
        val frameSize = 320
        val frameCount = len / frameSize
        if (frameCount < 10) return null

        val frameRms = FloatArray(frameCount)
        var maxRms = 0f
        for (f in 0 until frameCount) {
            var sumSq = 0f
            val base = f * frameSize
            for (i in 0 until frameSize) {
                val v = floats[base + i]
                sumSq += v * v
            }
            val rms = sqrt(sumSq / frameSize)
            frameRms[f] = rms
            if (rms > maxRms) maxRms = rms
        }

        if (maxRms < 0.015f) return null
        val gate = maxRms * 0.16f
        var firstVoiced = -1
        var lastVoiced = -1
        var voicedCount = 0
        for (f in 0 until frameCount) {
            if (frameRms[f] >= gate) {
                if (firstVoiced == -1) firstVoiced = f
                lastVoiced = f
                voicedCount++
            }
        }
        if (firstVoiced == -1 || lastVoiced - firstVoiced < 6 || voicedCount < 5) return null

        val startIdx = firstVoiced * frameSize
        val endIdx = minOf(len, (lastVoiced + 1) * frameSize)
        val activeLen = endIdx - startIdx

        val features = FloatArray(24)

        // 0..15: Goertzel spectral band log-energies across voiced frames
        val activeFrames = (lastVoiced - firstVoiced + 1)
        for (f in firstVoiced..lastVoiced) {
            if (frameRms[f] < gate) continue
            val base = f * frameSize
            for (b in BAND_FREQS.indices) {
                val power = goertzelPower(floats, base, frameSize, BAND_FREQS[b])
                features[b] += ln(1f + power * 100f)
            }
        }
        var specNorm = 0f
        for (b in 0 until 16) {
            features[b] /= voicedCount.toFloat()
            specNorm += features[b] * features[b]
        }
        val specLen = sqrt(specNorm).coerceAtLeast(1e-5f)
        for (b in 0 until 16) features[b] /= specLen

        // 16..19: 4-quarter energy envelope
        val quarter = (activeFrames / 4).coerceAtLeast(1)
        var totalEnv = 0f
        for (q in 0 until 4) {
            val fStart = firstVoiced + q * quarter
            val fEnd = if (q == 3) lastVoiced else minOf(lastVoiced, fStart + quarter - 1)
            var sum = 0f
            for (f in fStart..fEnd) sum += frameRms[f]
            features[16 + q] = sum / (fEnd - fStart + 1).coerceAtLeast(1)
            totalEnv += features[16 + q]
        }
        val envNorm = totalEnv.coerceAtLeast(1e-5f)
        for (q in 0 until 4) features[16 + q] /= envNorm

        // 20: Zero-crossing rate
        var zcr = 0
        for (i in (startIdx + 1) until endIdx) {
            if ((floats[i] >= 0f && floats[i - 1] < 0f) || (floats[i] < 0f && floats[i - 1] >= 0f)) {
                zcr++
            }
        }
        features[20] = (zcr.toFloat() / activeLen).coerceIn(0f, 1f)

        // 21: Voiced frame ratio
        features[21] = voicedCount.toFloat() / activeFrames.toFloat()

        // 22: Active speech duration (normalized to 2.6s)
        features[22] = (activeLen.toFloat() / SAMPLE_RATE / 2.6f).coerceIn(0f, 1f)

        // 23: High-to-low spectral tilt
        val low = (0 until 6).sumOf { features[it].toDouble() }.toFloat()
        val high = (8 until 16).sumOf { features[it].toDouble() }.toFloat()
        features[23] = (high / (low + high).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)

        return features
    }

    private fun goertzelPower(samples: FloatArray, offset: Int, count: Int, targetFreq: Float): Float {
        val omega = (2.0 * PI * targetFreq / SAMPLE_RATE).toFloat()
        val coeff = 2f * cos(omega)
        var sPrev = 0f
        var sPrev2 = 0f
        for (i in 0 until count) {
            val s = samples[offset + i] + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        return (sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2).coerceAtLeast(0f)
    }
}
