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

@file:OptIn(ExperimentalForeignApi::class)

package cn.enaium.silero.vad.examples.basic

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioPCMBuffer
import platform.Foundation.NSLock
import platform.Foundation.NSError
import platform.Foundation.NSThread

/**
 * Microphone reader backed by [AVAudioEngine]. A tap is installed on the
 * input node with its hardware format; the callback downmixes to mono and
 * decimates to the requested sample rate, then feeds a ring buffer.
 */
actual fun createMicReader(sampleRate: Int, bufferSize: Int): MicReader =
    AVAudioMicReader(sampleRate, bufferSize)

private class AVAudioMicReader(
    private val sampleRate: Int,
    private val bufferSize: Int,
) : MicReader {

    private val engine = AVAudioEngine()
    private val lock = NSLock()

    private val ring = ShortArray(bufferSize * 64)
    private var writeIndex = 0
    private var readIndex = 0
    private var available = 0

    private val hwFormat = engine.inputNode.outputFormatForBus(0u)
    private val channelCount = hwFormat.channelCount.toInt()
    private val decimateRatio = hwFormat.sampleRate / sampleRate
    private var acc = 0.0

    init {
        engine.inputNode.installTapOnBus(0u, 1024u, hwFormat) { pcmBuffer, _ ->
            append(pcmBuffer)
        }

        engine.prepare()
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            if (!engine.startAndReturnError(error.ptr)) {
                throw IllegalStateException("Failed to start AVAudioEngine")
            }
        }
    }

    private fun append(pcmBuffer: AVAudioPCMBuffer?) {
        pcmBuffer ?: return
        val frames = pcmBuffer.frameLength.toInt()
        if (frames == 0) return
        val channels = pcmBuffer.floatChannelData ?: return

        val mono = FloatArray(frames) { i ->
            var sum = 0f
            var valid = 0
            for (c in 0 until channelCount) {
                channels[c]?.let {
                    sum += it[i]
                    valid++
                }
            }
            if (valid > 0) sum / valid else 0f
        }

        lock.lock()
        try {
            var i = 0
            while (i < frames) {
                acc += 1.0 / decimateRatio
                if (acc >= 1.0) {
                    acc -= 1.0
                    val sample = (mono[i] * 32767f).toInt().toShort()
                    ring[writeIndex] = sample
                    writeIndex = (writeIndex + 1) % ring.size
                    available++
                }
                i++
            }
        } finally {
            lock.unlock()
        }
    }

    private fun takeFrame(dest: ShortArray): Boolean {
        lock.lock()
        try {
            if (available >= dest.size) {
                for (i in dest.indices) {
                    dest[i] = ring[readIndex]
                    readIndex = (readIndex + 1) % ring.size
                }
                available -= dest.size
                return true
            }
            return false
        } finally {
            lock.unlock()
        }
    }

    override fun read(buffer: ShortArray): Int {
        while (!takeFrame(buffer)) {
            NSThread.sleepForTimeInterval(0.001)
        }
        return buffer.size
    }

    override fun close() {
        engine.inputNode.removeTapOnBus(0u)
        engine.stop()
    }
}
