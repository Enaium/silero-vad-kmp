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

/**
 * Platform specific advice appended when SDL cannot open a video device, or
 * empty when the platform has nothing to add.
 */
internal expect val videoInitHint: String

/**
 * Whether SDL should make the window fullscreen as soon as it is created.
 *
 * On Android the SDL window always covers the display, and fullscreen is what
 * makes SDL hide the status and navigation bars, which would otherwise draw on
 * top of the header row of the UI. Desktop windows stay windowed, and the ImGui
 * window fills them instead.
 */
internal expect val windowStartsFullscreen: Boolean

/**
 * Live Silero VAD visualization, shared by the JVM, native and Android entry
 * points: the microphone is recorded at the selected rate, every model frame is
 * gated by [VadPipeline] and both signals are drawn with ImPlot in an SDL
 * window.
 *
 * [frames] bounds the run, which is what the automated (headless) runs use.
 * [dpiScale] is the host's UI scale - the display density on Android, 1.0
 * everywhere else - and sizes the font, the style and the fixed pixel sizes of
 * the UI. Returns `false` when no window could be opened.
 */
fun runWaveformExample(frames: Int = Int.MAX_VALUE, dpiScale: Float = 1f): Boolean {
    println("silero-vad-kmp waveform example (frames=$frames, dpiScale=$dpiScale)")
    val pipeline = VadPipeline()
    val window = WaveformWindow(pipeline, dpiScale)
    var started = false
    try {
        started = ImGuiSdlApp.run(
            title = "silero-vad-kmp waveform",
            frames = frames,
            dpiScale = dpiScale,
            // The browser keeps the loop alive after run() returns, so the
            // pipeline is released with the window instead of with the call.
            onDone = { pipeline.close() },
        ) {
            // Pull the capture device and push the playback queue on the
            // render thread, then draw what they produced.
            pipeline.pump()
            window.draw()
        }
    } finally {
        if (!started) pipeline.close()
    }
    println(if (started) "done" else "aborted")
    return started
}
