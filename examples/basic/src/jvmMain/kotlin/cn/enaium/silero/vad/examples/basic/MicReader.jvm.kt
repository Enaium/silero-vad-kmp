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

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/**
 * Microphone reader backed by javax.sound's [TargetDataLine].
 */
actual fun createMicReader(sampleRate: Int, bufferSize: Int): MicReader {
    val format = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
    val line = AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
    line.open(format)
    line.start()

    return object : MicReader {
        private val byteBuffer = ByteArray(bufferSize * 2)

        override fun read(buffer: ShortArray): Int {
            var offset = 0
            while (offset < byteBuffer.size) {
                val read = line.read(byteBuffer, offset, byteBuffer.size - offset)
                if (read <= 0) continue
                offset += read
            }
            for (i in buffer.indices) {
                buffer[i] = ((byteBuffer[i * 2].toInt() and 0xff)
                    or (byteBuffer[i * 2 + 1].toInt() shl 8)).toShort()
            }
            return buffer.size
        }

        override fun close() {
            line.stop()
            line.close()
        }
    }
}
