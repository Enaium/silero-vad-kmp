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

package cn.enaium.silero.vad.examples.basic

import cn.enaium.silero.vad.SileroVad
import cn.enaium.silero.vad.config.SampleRate
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

/**
 * macOS native entry point: reads the microphone with AVAudioEngine and
 * prints the voice activity detected by Silero VAD.
 *
 * Run with `./gradlew :example:runMacosArm64`.
 */
fun main() {
    val sampleRate = 16000
    val windowSize = 512

    val vad = SileroVad(
        sampleRate = SampleRate.SAMPLE_RATE_16K,
        minSpeechDurationMs = 100,
        minSilenceDurationMs = 100,
    )

    val reader = try {
        createMicReader(sampleRate, windowSize)
    } catch (e: Exception) {
        println("Failed to open microphone: ${e.message}")
        return
    }

    val buffer = ShortArray(windowSize)
    var previousSpeech = false
    var lastPrint = 0.0

    println("Listening... (Ctrl+C to stop)")

    try {
        while (true) {
            val read = reader.read(buffer)
            if (read != buffer.size) continue

            val speech = vad.isSpeech(buffer)
            val now = NSDate().timeIntervalSince1970()
            if (speech != previousSpeech || now - lastPrint > 2.0) {
                println("${formatTime(now)} ${if (speech) "[SPEECH]" else "[silence]"}")
                previousSpeech = speech
                lastPrint = now
            }
        }
    } finally {
        reader.close()
        vad.close()
    }
}

private fun formatTime(seconds: Double): String {
    val whole = seconds.toLong()
    val fraction = ((seconds - whole) * 100).toLong()
    return "$whole.${fraction.toString().padStart(2, '0')}s"
}
