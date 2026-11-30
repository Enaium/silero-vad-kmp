/*
 * Copyright (c) 2026 Enaium
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package cn.enaium.silero.vad

import cn.enaium.silero.vad.config.SampleRate
import cn.enaium.silero.vad.model.Resources

/**
 * @author Enaium
 */
class SileroVad internal constructor(
    private val model: SileroVadModel,
    sampleRate: SampleRate,
    minSpeechDurationMs: Int,
    minSilenceDurationMs: Int,
    private val startThreshold: Float,
) : AutoCloseable {

    private val samplingRate: Int = sampleRate.value
    private val windowSize: Int = model.windowSize

    private val maxSpeechFramesCount: Int =
        (samplingRate * minSpeechDurationMs / 1000 + windowSize - 1) / windowSize
    private val maxSilenceFramesCount: Int =
        (samplingRate * minSilenceDurationMs / 1000 + windowSize - 1) / windowSize

    private var triggered: Boolean = false
    private var tempEnd: Int = 0
    private var currentSample: Int = 0

    private var speechFramesCount: Int = 0
    private var silenceFramesCount: Int = 0
    private var lastSpeechState: Boolean = false

    /**
     * Opens the detector and its embedded model on the calling thread.
     *
     * Available on every target with a blocking runtime (JVM, Android and the
     * native targets). A browser cannot block, so Kotlin/Wasm uses [create] and
     * [isSpeechAsync] instead; this constructor fails there.
     */
    constructor(
        sampleRate: SampleRate,
        minSpeechDurationMs: Int,
        minSilenceDurationMs: Int,
        startThreshold: Float = 0.5f,
    ) : this(
        model = blockOn { openModel(sampleRate) },
        sampleRate = sampleRate,
        minSpeechDurationMs = minSpeechDurationMs,
        minSilenceDurationMs = minSilenceDurationMs,
        startThreshold = startThreshold,
    )

    fun reset() {
        model.resetStates()
        triggered = false
        tempEnd = 0
        currentSample = 0
        speechFramesCount = 0
        silenceFramesCount = 0
        lastSpeechState = false
    }

    suspend fun isSpeechAsync(audioData: ByteArray): Boolean = isSpeechAsync(audioData.toFloats())

    suspend fun isSpeechAsync(audioData: ShortArray): Boolean = isSpeechAsync(audioData.toFloats())

    /**
     * Feeds one model frame (`512` samples at 16 kHz, `256` at 8 kHz) and
     * reports whether it is speech, with the start/end hysteresis applied.
     *
     * The suspending entry point every target supports, including Kotlin/Wasm.
     */
    suspend fun isSpeechAsync(audioData: FloatArray): Boolean {
        val speechProb = model.call(arrayOf(audioData), samplingRate)
        return isContinuousSpeech(speechProb >= startThreshold)
    }

    fun isSpeech(audioData: ByteArray): Boolean = blockOn { isSpeechAsync(audioData) }

    fun isSpeech(audioData: ShortArray): Boolean = blockOn { isSpeechAsync(audioData) }

    fun isSpeech(audioData: FloatArray): Boolean = blockOn { isSpeechAsync(audioData) }

    private fun isContinuousSpeech(isSpeech: Boolean): Boolean {
        if (isSpeech) {
            if (speechFramesCount <= maxSpeechFramesCount) speechFramesCount++
            if (speechFramesCount > maxSpeechFramesCount) {
                silenceFramesCount = 0
                lastSpeechState = true
                return true
            }
        } else {
            if (silenceFramesCount <= maxSilenceFramesCount) silenceFramesCount++
            if (silenceFramesCount > maxSilenceFramesCount) {
                speechFramesCount = 0
                lastSpeechState = false
                return false
            } else if (speechFramesCount > maxSpeechFramesCount) {
                return true
            }
        }
        return lastSpeechState
    }

    override fun close() {
        reset()
        model.close()
    }

    companion object {
        /**
         * Opens a detector without blocking on the caller's thread, which is
         * what the Kotlin/Wasm targets require (onnxruntime-kmp's web backend
         * resolves session creation through a promise).
         */
        suspend fun create(
            sampleRate: SampleRate,
            minSpeechDurationMs: Int,
            minSilenceDurationMs: Int,
            startThreshold: Float = 0.5f,
        ): SileroVad = SileroVad(
            model = openModel(sampleRate),
            sampleRate = sampleRate,
            minSpeechDurationMs = minSpeechDurationMs,
            minSilenceDurationMs = minSilenceDurationMs,
            startThreshold = startThreshold,
        )

        private suspend fun openModel(sampleRate: SampleRate): SileroVadModel {
            val windowSize = if (sampleRate.value >= 16000) 512 else 256
            // The model ships inside the library: nothing reads it from a
            // classpath or a file system, so a null here means the build that
            // produced this class embedded nothing.
            val bytes = checkNotNull(Resources.readBytes("silero_vad.onnx")) {
                "the embedded silero_vad.onnx is missing from this build"
            }
            return SileroVadModel(windowSize).apply { open(bytes) }
        }
    }
}

private fun ByteArray.toFloats(): FloatArray = FloatArray(size / 2) { i ->
    ((this[i * 2].toInt() and 0xff) or (this[i * 2 + 1].toInt() shl 8)).toShort() / 32767.0f
}

private fun ShortArray.toFloats(): FloatArray = FloatArray(size) { i -> this[i] / 32767.0f }
