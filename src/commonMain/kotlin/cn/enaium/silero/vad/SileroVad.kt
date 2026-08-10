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
import cn.enaium.silero.vad.model.getResource

/**
 * @author Enaium
 */
class SileroVad(
    sampleRate: SampleRate,
    minSpeechDurationMs: Int,
    minSilenceDurationMs: Int,
    private val startThreshold: Float = 0.5f,
) : AutoCloseable {

    private val model: SileroVadModel
    private val samplingRate: Int = sampleRate.value
    private val windowSize: Int = if (samplingRate >= 16000) 512 else 256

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

    init {
        // The ONNX model is embedded by the cn.rtast.kembeddable plugin.
        model = SileroVadModel.fromBytes(getResource("silero_vad.onnx").asByteArray(), windowSize)
    }

    fun reset() {
        model.resetStates()
        triggered = false
        tempEnd = 0
        currentSample = 0
        speechFramesCount = 0
        silenceFramesCount = 0
        lastSpeechState = false
    }

    fun isSpeech(audioData: ByteArray): Boolean {
        val floatData = FloatArray(audioData.size / 2) { i ->
            ((audioData[i * 2].toInt() and 0xff) or (audioData[i * 2 + 1].toInt() shl 8)).toShort() / 32767.0f
        }
        return isSpeech(floatData)
    }

    fun isSpeech(audioData: ShortArray): Boolean {
        val floatData = FloatArray(audioData.size) { i ->
            audioData[i].toInt().toFloat() / 32767.0f
        }
        return isSpeech(floatData)
    }

    fun isSpeech(audioData: FloatArray): Boolean {
        val speechProb = model.call(arrayOf(audioData), samplingRate)
        return isContinuousSpeech(speechProb >= startThreshold)
    }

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
}
