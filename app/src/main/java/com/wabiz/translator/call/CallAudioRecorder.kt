package com.wabiz.translator.call

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Captures 16kHz 16-bit mono PCM audio and wraps speech segments into standard WAV bytes.
 * Supports:
 * - Continuous VAD (Voice Activity Detection) mode for auto-segmenting speakerphone calls
 * - Manual toggle mode for recording the user's Chinese reply cleanly
 * - Echo-prevention pause gate while TTS is speaking aloud
 */
class CallAudioRecorder(
    private val scope: CoroutineScope
) {
    @Volatile
    var isMutedForTts: Boolean = false

    @Volatile
    private var isListening = false

    private var recordJob: Job? = null
    @Volatile
    private var audioRecord: AudioRecord? = null

    // Manual recording buffer (used when user clicks "说中文")
    private val manualLock = Any()
    private var manualStream: ByteArrayOutputStream? = null
    @Volatile
    private var manualModeActive = false

    @SuppressLint("MissingPermission")
    fun startVadListening(
        onLevelUpdate: (Float) -> Unit,
        onSegmentReady: (ByteArray) -> Unit,
        onError: (String) -> Unit,
        initialManualMode: Boolean = false
    ) {
        stop()
        val recorder = createAudioRecord() ?: run {
            onError("无法初始化麦克风，请确认已授录音权限")
            return
        }
        audioRecord = recorder
        isListening = true
        synchronized(manualLock) {
            manualModeActive = initialManualMode
            manualStream = if (initialManualMode) ByteArrayOutputStream() else null
        }

        recordJob = scope.launch(Dispatchers.IO) {
            try {
                recorder.startRecording()
                val frameSamples = SAMPLE_RATE / 10 // 100ms frame = 1600 samples
                val shortBuf = ShortArray(frameSamples)

                val preRoll = ArrayDeque<ByteArray>(4)
                val speechBuffer = ByteArrayOutputStream()
                var inSpeech = false
                var speechFrames = 0
                var silenceFrames = 0
                var zeroReadStreak = 0
                var noiseFloor = 220.0

                while (isActive && isListening) {
                    val read = recorder.read(shortBuf, 0, frameSamples)
                    if (!isActive || audioRecord !== recorder) break
                    if (read < 0) error("麦克风读取失败 ($read)")
                    if (read == 0) {
                        if (++zeroReadStreak >= 40) error("麦克风持续无数据，请重新监听")
                        kotlinx.coroutines.delay(100L)
                        continue
                    }

                    if (isMutedForTts) {
                        // Discard audio while our own TTS is speaking to prevent feedback loop
                        if (inSpeech) {
                            speechBuffer.reset()
                            inSpeech = false
                            speechFrames = 0
                            silenceFrames = 0
                        }
                        onLevelUpdate(0f)
                        continue
                    }

                    val rms = computeRms(shortBuf, read)
                    if (rms < 1.0) {
                        zeroReadStreak++
                        if (zeroReadStreak >= 40) {
                            error("未检测到麦克风声音，请确认通话已打开「免提」后重新监听")
                        }
                    } else {
                        zeroReadStreak = 0
                    }

                    val normalizedLevel = ((rms - 120.0) / 2600.0).toFloat().coerceIn(0f, 1f)
                    onLevelUpdate(normalizedLevel)

                    val frameBytes = shortsToLittleEndianBytes(shortBuf, read)

                    // If user switched into manual "Speak Chinese" recording, route directly to manual buffer
                    if (manualModeActive) {
                        synchronized(manualLock) {
                            if ((manualStream?.size() ?: 0) >= SAMPLE_RATE * 2 * 90) {
                                error("单次录音超过90秒，请分段录制")
                            }
                            manualStream?.write(frameBytes)
                        }
                        if (inSpeech) {
                            speechBuffer.reset()
                            inSpeech = false
                            speechFrames = 0
                            silenceFrames = 0
                        }
                        continue
                    }

                    val dynamicThreshold = (noiseFloor * 2.3).coerceIn(380.0, 1400.0)

                    if (rms > dynamicThreshold) {
                        if (!inSpeech) {
                            inSpeech = true
                            speechFrames = 0
                            silenceFrames = 0
                            speechBuffer.reset()
                            preRoll.forEach { speechBuffer.write(it) }
                            preRoll.clear()
                        }
                        speechBuffer.write(frameBytes)
                        speechFrames++
                        silenceFrames = 0
                    } else {
                        // Slowly adapt background noise floor during silence
                        noiseFloor = noiseFloor * 0.94 + rms * 0.06
                        if (inSpeech) {
                            speechBuffer.write(frameBytes)
                            silenceFrames++
                            // Flush utterance after 0.9s silence or 9s max continuous speech
                            if (silenceFrames >= 9 || speechFrames >= 90) {
                                if (speechFrames >= 4) { // At least 0.4s of actual speech
                                    val wav = wrapPcmAsWav(speechBuffer.toByteArray())
                                    onSegmentReady(wav)
                                }
                                speechBuffer.reset()
                                inSpeech = false
                                speechFrames = 0
                                silenceFrames = 0
                            }
                        } else {
                            if (preRoll.size >= 4) preRoll.removeFirst()
                            preRoll.addLast(frameBytes)
                        }
                    }

                    // Safety cap for very long unbroken speech (~9s)
                    if (inSpeech && speechFrames >= 90) {
                        val wav = wrapPcmAsWav(speechBuffer.toByteArray())
                        onSegmentReady(wav)
                        speechBuffer.reset()
                        inSpeech = false
                        speechFrames = 0
                        silenceFrames = 0
                    }
                }
            } catch (e: Exception) {
                if (isActive && audioRecord === recorder) {
                    onError("录音异常：${e.message ?: "请检查麦克风权限"}")
                }
            } finally {
                synchronized(this@CallAudioRecorder) {
                    if (audioRecord === recorder) {
                        audioRecord = null
                        isListening = false
                        releaseRecorder(recorder)
                    }
                }
            }
        }
    }

    /**
     * Starts capturing a dedicated manual utterance (e.g. user speaking Chinese to reply).
     * Works whether VAD listening is already running or not.
     */
    @SuppressLint("MissingPermission")
    fun startManualCapture(
        onLevelUpdate: (Float) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!isListening) {
            startVadListening(
                onLevelUpdate = onLevelUpdate,
                onSegmentReady = {},
                onError = onError,
                initialManualMode = true
            )
        } else {
            synchronized(manualLock) {
                manualStream = ByteArrayOutputStream()
                manualModeActive = true
            }
        }
    }

    /**
     * Finishes manual capture and returns WAV bytes (or null if too short).
     */
    fun finishManualCapture(keepVadListening: Boolean): ByteArray? {
        val pcmBytes = synchronized(manualLock) {
            manualModeActive = false
            val data = manualStream?.toByteArray()
            manualStream = null
            data
        }
        if (!keepVadListening) {
            stop()
        }
        if (pcmBytes == null || pcmBytes.size < SAMPLE_RATE) { // < 0.5s
            return null
        }
        return wrapPcmAsWav(pcmBytes)
    }

    @Synchronized
    fun stop() {
        isListening = false
        synchronized(manualLock) {
            manualModeActive = false
            manualStream = null
        }
        recordJob?.cancel()
        recordJob = null
        audioRecord?.let { releaseRecorder(it) }
        audioRecord = null
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE)

        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            candidate?.release()
        }
        return null
    }

    private fun releaseRecorder(recorder: AudioRecord) {
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        }
        runCatching { recorder.release() }
    }

    private fun computeRms(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / count)
    }

    private fun shortsToLittleEndianBytes(samples: ShortArray, count: Int): ByteArray {
        val bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            bb.putShort(samples[i])
        }
        return bb.array()
    }

    private fun wrapPcmAsWav(pcmData: ByteArray): ByteArray {
        val totalDataLen = pcmData.size + 36
        val byteRate = SAMPLE_RATE * 2 // 16kHz * 1 channel * 2 bytes
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // Subchunk1Size for PCM
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort(2) // BlockAlign
            putShort(16) // BitsPerSample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()

        return ByteArray(header.size + pcmData.size).apply {
            System.arraycopy(header, 0, this, 0, header.size)
            System.arraycopy(pcmData, 0, this, header.size, pcmData.size)
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16000
    }
}
