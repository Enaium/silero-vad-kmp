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

package cn.enaium.silero.vad.examples.waveform

import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * A browser paints between tasks, so the page cannot block on the loop: every
 * frame is one task. The clock is `requestAnimationFrame`, with a timeout as a
 * fallback - headless browsers and hidden tabs do not deliver animation frames,
 * and without the timeout the loop would simply stop there.
 *
 * The audio pump suspends while the model runs, which is why the step is a
 * coroutine rather than a callback.
 */
internal actual fun driveFrames(step: suspend () -> Boolean, done: () -> Unit) {
    val scope = MainScope()

    fun schedule() {
        var started = false

        fun tick() {
            scope.launch {
                val more = try {
                    step()
                } catch (t: Throwable) {
                    println("waveform frame failed: $t")
                    false
                }
                if (more) {
                    schedule()
                } else {
                    done()
                    scope.cancel()
                }
            }
        }

        fun start() {
            if (started) return
            started = true
            tick()
        }

        window.requestAnimationFrame { start() }
        window.setTimeout({ start(); null }, FRAME_FALLBACK_MS)
    }

    schedule()
}

/** Timeout used when `requestAnimationFrame` never fires; one 60 Hz frame. */
private const val FRAME_FALLBACK_MS = 16
