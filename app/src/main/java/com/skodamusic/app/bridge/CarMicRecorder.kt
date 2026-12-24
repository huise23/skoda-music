package com.skodamusic.app.bridge

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Records voice directly from the car head unit's built-in microphone using AudioRecord
 * and encodes the captured PCM into a standard 16kHz / 16-bit / mono WAV byte array.
 *
 * Includes lightweight RMS-based VAD auto-stop so the driver doesn't have to press the
 * steering wheel button a second time. Compatible with Android API 17 (Jelly Bean 4.2.2).
 */
class CarMicRecorder {
    interface Listener {
        fun onStarted()
        fun onLevelChanged(rmsNormalized: Float, elapsedMs: Long)
        fun onCompleted(wavBytes: ByteArray, durationMs: Long, hadSpeech: Boolean)
        fun onError(message: String)
    }

    private val recording = AtomicBoolean(false)
    private var workerThread: Thread? = null

    fun isRecording(): Boolean = recording.get()

    fun start(listener: Listener) {
        if (!recording.compareAndSet(false, true)) {
            Log.w(TAG, "CarMicRecorder already active")
            return
        }

        workerThread = Thread {
            var recorder: AudioRecord? = null
            val pcmOut = ByteArrayOutputStream()
            val startMs = System.currentTimeMillis()
            var lastVoiceMs = startMs
            var hadSpeech = false
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) {
                    recording.set(false)
                    listener.onError("车机麦克风不支持 16kHz 录音 (minBuf=$minBuf)")
                    return@Thread
                }
                val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE_HZ * 2 / 5) // >= 200ms

                recorder = createAudioRecord(bufferSize)
                if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recording.set(false)
                    listener.onError("无法初始化车机麦克风 (请检查 RECORD_AUDIO 权限或占用)")
                    return@Thread
                }

                recorder.startRecording()
                listener.onStarted()

                val readBuf = ByteArray(FRAME_BYTES)
                var lastLevelNotifyMs = 0L

                while (recording.get()) {
                    val read = recorder.read(readBuf, 0, readBuf.size)
                    val nowMs = System.currentTimeMillis()
                    val elapsedMs = nowMs - startMs

                    if (read > 0) {
                        pcmOut.write(readBuf, 0, read)
                        val rms = computeRms(readBuf, read)
                        if (rms >= SPEECH_RMS_THRESHOLD) {
                            hadSpeech = true
                            lastVoiceMs = nowMs
                        }
                        if (nowMs - lastLevelNotifyMs >= LEVEL_NOTIFY_INTERVAL_MS) {
                            lastLevelNotifyMs = nowMs
                            val norm = (rms / 6000.0).coerceIn(0.0, 1.0).toFloat()
                            listener.onLevelChanged(norm, elapsedMs)
                        }
                    } else if (read < 0) {
                        Log.w(TAG, "AudioRecord.read error=$read")
                        break
                    }

                    if (elapsedMs >= MAX_RECORD_MS) {
                        Log.i(TAG, "Reached max record duration (${MAX_RECORD_MS}ms)")
                        break
                    }
                    if (hadSpeech && (nowMs - lastVoiceMs) >= SILENCE_AUTO_STOP_MS) {
                        Log.i(TAG, "Auto-stopping after ${SILENCE_AUTO_STOP_MS}ms silence")
                        break
                    }
                    if (!hadSpeech && elapsedMs >= NO_SPEECH_TIMEOUT_MS) {
                        Log.i(TAG, "No speech detected within ${NO_SPEECH_TIMEOUT_MS}ms")
                        break
                    }
                }

                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val pcmBytes = pcmOut.toByteArray()
                val wavBytes = encodeWav(pcmBytes, SAMPLE_RATE_HZ, 1, 16)
                listener.onCompleted(wavBytes, durationMs, hadSpeech)
            } catch (e: SecurityException) {
                Log.e(TAG, "Missing RECORD_AUDIO permission: ${e.message}", e)
                listener.onError("缺少车机麦克风录音权限 (RECORD_AUDIO)")
            } catch (e: Exception) {
                Log.e(TAG, "CarMicRecorder error: ${e.message}", e)
                listener.onError("车机录音失败: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                recording.set(false)
                try {
                    recorder?.stop()
                } catch (_: Exception) {
                }
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
            }
        }.apply {
            name = "CarMicRecorder"
            start()
        }
    }

    fun stop() {
        recording.set(false)
    }

    private fun createAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            try {
                val ar = AudioRecord(
                    src,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (ar.state == AudioRecord.STATE_INITIALIZED) {
                    Log.i(TAG, "AudioRecord initialized with source=$src bufferSize=$bufferSize")
                    return ar
                }
                ar.release()
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord init failed for source=$src: ${e.message}")
            }
        }
        return null
    }

    private fun computeRms(pcm: ByteArray, length: Int): Double {
        val sampleCount = length / 2
        if (sampleCount <= 0) return 0.0
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            sumSq += sample * sample
            i += 2
        }
        return sqrt(sumSq / sampleCount)
    }

    private fun encodeWav(pcm: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val totalDataLen = pcm.size + 36
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1.toShort()) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        val out = ByteArray(header.size + pcm.size)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(pcm, 0, out, header.size, pcm.size)
        return out
    }

    companion object {
        private const val TAG = "CarMicRecorder"
        const val SAMPLE_RATE_HZ = 16000
        private const val FRAME_BYTES = 3200 // 100ms @ 16kHz 16-bit mono
        private const val LEVEL_NOTIFY_INTERVAL_MS = 250L
        private const val SPEECH_RMS_THRESHOLD = 900.0
        private const val SILENCE_AUTO_STOP_MS = 1600L
        private const val NO_SPEECH_TIMEOUT_MS = 6000L
        private const val MAX_RECORD_MS = 10000L
    }
}
