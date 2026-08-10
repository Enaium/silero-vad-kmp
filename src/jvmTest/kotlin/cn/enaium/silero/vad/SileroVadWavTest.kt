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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Runs the embedded silero_vad.onnx model over `test.wav` (60 seconds of
 * speech with silence gaps, 16 kHz mono) and asserts the detected regions.
 */
class SileroVadWavTest {

    @Test
    fun detectsSpeechInTestAudio() {
        val bytes = javaClass.classLoader?.getResourceAsStream("test.wav")!!.readBytes()
        val (sampleRate, samples) = parseWav(bytes)
        assertTrue(sampleRate == 16000, "expected 16 kHz test audio, got $sampleRate")

        SileroVad(
            sampleRate = SampleRate.SAMPLE_RATE_16K,
            minSpeechDurationMs = 100,
            minSilenceDurationMs = 100,
        ).use { vad ->
            val windowSize = 512
            val speechStates = ArrayList<Boolean>(samples.size / windowSize)
            var offset = 0
            while (offset + windowSize <= samples.size) {
                val frame = FloatArray(windowSize) { i -> samples[offset + i] / 32767.0f }
                speechStates += vad.isSpeech(frame)
                offset += windowSize
            }

            val speechRatio = { startFrame: Int, endFrame: Int ->
                var count = 0
                for (i in startFrame until endFrame) {
                    if (speechStates[i]) count++
                }
                count.toDouble() / (endFrame - startFrame)
            }

            // Each frame is 512 samples at 16 kHz = 32 ms.
            val frameMs = 1000.0 * windowSize / sampleRate

            // The long utterance around 25-30 s must be detected as speech.
            assertTrue(
                speechRatio((25_000 / frameMs).toInt(), (30_000 / frameMs).toInt()) > 0.6,
                "expected speech in the 25-30 s region"
            )

            // The silence gap around 47.5 s must not be detected as speech.
            assertTrue(
                speechRatio((47_000 / frameMs).toInt(), (48_500 / frameMs).toInt()) < 0.1,
                "expected silence in the 47-48.5 s region"
            )

            // At least one speech segment must be present overall.
            assertTrue(speechStates.any { it }, "no speech detected at all")
        }
    }

    private fun parseWav(bytes: ByteArray): Pair<Int, ShortArray> {
        require(bytes.size > 44 && bytes[0].toInt() == 'R'.code
            && bytes[1].toInt() == 'I'.code && bytes[2].toInt() == 'F'.code
            && bytes[3].toInt() == 'F'.code) { "not a RIFF file" }

        var offset = 12
        var sampleRate = 0
        var dataOffset = -1
        var dataSize = 0

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4)
            val chunkSize = littleEndianInt(bytes, offset + 4)
            when (chunkId) {
                "fmt " -> {
                    val audioFormat = littleEndianShort(bytes, offset + 8)
                    require(audioFormat.toInt() == 1) { "only PCM is supported, got format $audioFormat" }
                    sampleRate = littleEndianInt(bytes, offset + 12)
                }
                "data" -> {
                    dataOffset = offset + 8
                    dataSize = chunkSize
                }
            }
            offset += 8 + chunkSize + (chunkSize % 2)
        }

        require(dataOffset != -1 && dataSize > 0) { "no data chunk found" }
        val sampleCount = dataSize / 2
        val samples = ShortArray(sampleCount) { i ->
            littleEndianShort(bytes, dataOffset + i * 2)
        }
        return sampleRate to samples
    }

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xff or ((bytes[offset + 1].toInt() and 0xff) shl 8) or ((bytes[offset + 2].toInt() and 0xff) shl 16) or ((bytes[offset + 3].toInt() and 0xff) shl 24))
    }

    private fun littleEndianShort(bytes: ByteArray, offset: Int): Short {
        return ((bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)).toShort()
    }
}
