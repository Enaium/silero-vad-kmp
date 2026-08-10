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
import kotlin.test.Test
import kotlin.test.assertFalse

/**
 * Runs the embedded silero_vad.onnx model over pure silence and asserts no
 * voice activity is reported.
 */
class SileroVadTest {

    @Test
    fun silenceIsNotSpeech() {
        SileroVad(
            sampleRate = SampleRate.SAMPLE_RATE_16K,
            minSpeechDurationMs = 100,
            minSilenceDurationMs = 100,
        ).use { vad ->
            for (i in 0 until 200) {
                assertFalse(vad.isSpeech(FloatArray(512)), "frame $i")
            }
        }
    }
}
