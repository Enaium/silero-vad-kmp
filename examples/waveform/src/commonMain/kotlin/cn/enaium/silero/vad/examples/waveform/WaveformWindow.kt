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

import cn.enaium.imgui.ImGui
import cn.enaium.imgui.ImGuiCond
import cn.enaium.imgui.ImGuiWindowFlags
import cn.enaium.imgui.ImVec2
import cn.enaium.imgui.ImVec4
import cn.enaium.imgui.extensions.implot.ImPlot
import cn.enaium.imgui.extensions.implot.ImPlotAxisFlags
import cn.enaium.imgui.extensions.implot.ImPlotCond
import cn.enaium.imgui.extensions.implot.ImPlotSpec
import cn.enaium.silero.vad.config.SampleRate
import kotlin.math.log10
import kotlin.math.round

/** Shortest window the dropdown offers, in milliseconds. */
private const val SHORTEST_WINDOW_MILLIS = 100

/** Longest window the dropdown offers, and the length the scopes hold, in milliseconds. */
internal const val MAX_WINDOW_MILLIS = 10_000

/** Window the example starts with, in milliseconds. */
internal const val DEFAULT_WINDOW_MILLIS = 1_000

/** Longest onset compensation the dropdown offers, in milliseconds. */
internal const val MAX_COMPENSATION_MILLIS = 1_000

/** Thresholds the dropdown offers, in the `0..1` range the model reports. */
private val THRESHOLDS = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f)

/** Window lengths the dropdown offers, in milliseconds. */
private val WINDOW_MILLIS =
    intArrayOf(SHORTEST_WINDOW_MILLIS, 250, 500, 1_000, 2_000, 5_000, MAX_WINDOW_MILLIS)

/** Onset compensations the dropdown offers, in milliseconds; 0 is off. */
private val COMPENSATION_MILLIS = intArrayOf(0, 50, 100, 250, 500, MAX_COMPENSATION_MILLIS)

/** Speech the model can be asked for before it reports speech, in milliseconds. */
private val MIN_SPEECH_MILLIS = intArrayOf(0, 50, 100, 250, 500)

/** Silences the model keeps reporting speech for, in milliseconds. */
private val MIN_SILENCE_MILLIS = intArrayOf(50, 100, 250, 500)

/**
 * The example UI: the raw capture and the gated output drawn as two ImPlot
 * lines over the same sliding window, above the settings that drive the model
 * and the transport of the recording.
 *
 * Both plots share one amplitude scale. A microphone running at speech level
 * is roughly 30 dB below full scale, so a fixed `-1..1` axis would draw a flat
 * line; the shared scale keeps the two signals comparable - which is the whole
 * point of showing them side by side - and the level readout keeps the
 * absolute values visible.
 *
 * The window length is one of the top dropdowns: the capture scopes always
 * hold [MAX_WINDOW_MILLIS] and the plots show the newest part of them.
 *
 * [dpiScale] is the host's UI scale (see [runWaveformExample]); the font is
 * sized by it in [ImGuiSdlApp], and every pixel size that is not derived from
 * the font - item widths, plot gaps - is multiplied by it here, so a phone gets
 * a UI it can be operated with a finger.
 */
class WaveformWindow(private val pipeline: VadPipeline, private val dpiScale: Float = 1f) {

    private val thresholdIndex =
        IntArray(1) { THRESHOLDS.indexOfFirst { it == pipeline.startThreshold }.coerceAtLeast(0) }

    private val windowIndex =
        IntArray(1) { WINDOW_MILLIS.indexOfFirst { it == DEFAULT_WINDOW_MILLIS }.coerceAtLeast(0) }

    private val sampleRateIndex = IntArray(1) { SampleRate.entries.indexOf(pipeline.sampleRate).coerceAtLeast(0) }

    private val minSpeechIndex =
        IntArray(1) { MIN_SPEECH_MILLIS.indexOfFirst { it == pipeline.minSpeechDurationMs }.coerceAtLeast(0) }

    private val minSilenceIndex =
        IntArray(1) { MIN_SILENCE_MILLIS.indexOfFirst { it == pipeline.minSilenceDurationMs }.coerceAtLeast(0) }

    private val compensationIndex =
        IntArray(1) { COMPENSATION_MILLIS.indexOfFirst { it == pipeline.compensationMillis }.coerceAtLeast(0) }

    private val silenceGainDb = FloatArray(1) { pipeline.silenceGainDb }

    private var windowMillis = WINDOW_MILLIS[windowIndex[0]]

    private var input = FloatArray(windowSamples(windowMillis, pipeline.sampleRate))

    private var output = FloatArray(windowSamples(windowMillis, pipeline.sampleRate))

    /** Reused min/max envelope of both plots, sized to the current plot width. */
    private var envelope = FloatArray(0)

    private var scale = MIN_SCALE

    /** One frame of the UI. Call between [ImGui.newFrame] and [ImGui.render]. */
    fun draw() {
        syncWindowSize()
        val inputPeak = pipeline.inputScope.snapshot(input)
        val outputPeak = pipeline.outputScope.snapshot(output)
        // Fast attack, slow release: the axis follows a louder passage at once
        // and shrinks back over roughly a second.
        scale = maxOf(inputPeak * HEADROOM, outputPeak * HEADROOM, scale * RELEASE, MIN_SCALE)

        val displaySize = ImGui.getIO().displaySize
        // The window owns the whole viewport: pinned to the top-left corner,
        // resized to the display and stripped of decorations, so it cannot be
        // dragged, resized or collapsed and always fills the SDL window.
        ImGui.setNextWindowPos(ImVec2(0f, 0f), ImGuiCond.ALWAYS)
        ImGui.setNextWindowSize(displaySize, ImGuiCond.ALWAYS)
        if (ImGui.begin(TITLE, null, WINDOW_FLAGS)) {
            transport()
            settings()
            readouts(inputPeak, outputPeak)

            // The window is fullscreen, so the two plots split whatever height
            // is left instead of leaving the lower half empty.
            val available = ImGui.getContentRegionAvail()
            val plotHeight = maxOf((available.y - px(PLOT_GAP)) / 2f, px(MIN_PLOT_HEIGHT))
            plot("input (raw)", input, INPUT_COLOR, plotHeight)
            plot("output (gated)", output, OUTPUT_COLOR, plotHeight)
        }
        ImGui.end()
    }

    /** Record/pause and play, the two controls that drive the audio devices. */
    private fun transport() {
        val recording = pipeline.recording
        if (ImGui.button(if (recording) "Pause" else "Record")) {
            if (recording) pipeline.pauseRecording() else pipeline.startRecording()
        }
        ImGui.sameLine()
        // Whatever the output plot shows is what gets played, so a recording
        // that was paused can still be listened to.
        ImGui.beginDisabled(pipeline.processedSamples == 0L)
        if (ImGui.button(if (pipeline.playing) "Playing..." else "Play")) pipeline.play(output)
        ImGui.endDisabled()
        ImGui.sameLine()

        ImGui.text(if (recording) "recording" else if (pipeline.processedSamples > 0) "paused" else "idle")
        ImGui.sameLine()
        // The decision of the model on the newest frame: with 512 sample
        // frames at 16 kHz it follows speech within ~32 ms.
        ImGui.textColored(if (pipeline.speechDetected) SPEECH_COLOR else SILENCE_COLOR, "vad")
    }

    /** The model parameters, all of which Silero reads when it is constructed. */
    private fun settings() {
        val available = ImGui.getContentRegionAvail().x
        var rowWidth = 0f

        // The row wraps: on a phone the settings together are wider than the
        // window, and a control that is cut off at the edge cannot be operated.
        // Each entry is measured (label + item) before it is placed.
        fun place(label: String, itemWidth: Float, item: () -> Unit) {
            val width = px(itemWidth)
            val needed = (if (rowWidth > 0f) px(ITEM_GAP) else 0f) +
                ImGui.calcTextSize(label).x + px(ITEM_GAP) + width
            if (rowWidth > 0f && rowWidth + needed > available) {
                rowWidth = 0f
            } else if (rowWidth > 0f) {
                ImGui.sameLine()
            }
            rowWidth += needed

            ImGui.text(label)
            ImGui.sameLine()
            ImGui.setNextItemWidth(width)
            item()
        }

        place("threshold", 120f) {
            if (ImGui.combo("##threshold", thresholdIndex, THRESHOLD_LABELS)) {
                pipeline.startThreshold = THRESHOLDS[thresholdIndex[0]]
            }
        }

        place("window", 140f) {
            if (ImGui.combo("##window", windowIndex, WINDOW_LABELS)) {
                windowMillis = WINDOW_MILLIS[windowIndex[0]]
                syncWindowSize()
            }
        }

        place("rate", 140f) {
            if (ImGui.combo("##rate", sampleRateIndex, SAMPLE_RATE_LABELS)) {
                pipeline.sampleRate = SampleRate.entries[sampleRateIndex[0]]
                syncWindowSize()
            }
        }

        place("min speech", 120f) {
            if (ImGui.combo("##minSpeech", minSpeechIndex, MIN_SPEECH_LABELS)) {
                pipeline.minSpeechDurationMs = MIN_SPEECH_MILLIS[minSpeechIndex[0]]
            }
        }

        place("min silence", 120f) {
            if (ImGui.combo("##minSilence", minSilenceIndex, MIN_SILENCE_LABELS)) {
                pipeline.minSilenceDurationMs = MIN_SILENCE_MILLIS[minSilenceIndex[0]]
            }
        }

        place("compensation", 120f) {
            if (ImGui.combo("##compensation", compensationIndex, COMPENSATION_LABELS)) {
                pipeline.compensationMillis = COMPENSATION_MILLIS[compensationIndex[0]]
            }
        }

        // The gate closes to this level instead of muting: the capture keeps
        // sounding underneath, attenuated by the slider's value.
        place("silence", 160f) {
            if (ImGui.sliderFloat("##silence", silenceGainDb, MIN_SILENCE_DB, MAX_SILENCE_DB, "%.0f dB")) {
                pipeline.silenceGainDb = silenceGainDb[0]
            }
        }
    }

    private fun readouts(inputPeak: Float, outputPeak: Float) {
        val captureError = pipeline.captureError
        if (captureError == null) {
            ImGui.text("capture: ${pipeline.deviceName} via ${pipeline.systemName}")
        } else {
            // A device can be busy right after the microphone is released, the
            // browser resolves the microphone permission asynchronously, and a
            // stream that stays silent is reopened (see pump()); the message
            // says which of those is the case until audio arrives.
            ImGui.text("capture: $captureError")
        }
        if (pipeline.playbackError != null) ImGui.text("no playback: ${pipeline.playbackError}")

        ImGui.text(
            "format: ${pipeline.format}, model frame: ${pipeline.frameSize} samples" +
                " (${fixed(pipeline.frameSize * 1000.0 / pipeline.sampleRate.value, 1)} ms)",
        )
        ImGui.text(
            "processed ${pipeline.processedSamples / pipeline.frameSize} frames," +
                " speech ${fixed(pipeline.speechFraction * 100.0, 1)}%",
        )
        ImGui.text(
            "peak: input ${dbfs(inputPeak)} dBFS, output ${dbfs(outputPeak)} dBFS" +
                " | amplitude axis: +-${fixed(scale.toDouble(), 4)}",
        )
    }

    private fun syncWindowSize() {
        val samples = windowSamples(windowMillis, pipeline.sampleRate)
        if (input.size != samples) {
            input = FloatArray(samples)
            output = FloatArray(samples)
        }
    }

    private fun plot(title: String, values: FloatArray, color: ImVec4, height: Float) {
        if (!ImPlot.beginPlot(title, ImVec2(-1f, height))) return
        ImPlot.setupAxes("milliseconds", "amplitude", ImPlotAxisFlags.NONE, ImPlotAxisFlags.NONE)
        // The window scrolls, so the x axis is pinned to the full sweep.
        ImPlot.setupAxesLimits(
            0.0,
            windowMillis.toDouble(),
            -scale.toDouble(),
            scale.toDouble(),
            ImPlotCond.ALWAYS,
        )

        // A ten second window holds 160k samples while the plot is only a few
        // thousand pixels wide, and every point costs a call into the C++ line
        // renderer - plotting the raw array is a hundred times the work for a
        // picture that cannot show the difference. One min/max pair per pixel
        // column keeps the envelope and the cost bounded by the width.
        val millisPerSample = 1000.0 / pipeline.sampleRate.value
        val columns = maxOf(ImPlot.getPlotSize().x.toInt(), 1)
        val samplesPerColumn = (values.size + columns - 1) / columns
        val spec = ImPlotSpec(lineColor = color, lineWeight = 1f)
        if (samplesPerColumn <= 1) {
            ImPlot.plotLine("##$title", values, xScale = millisPerSample, spec = spec)
        } else {
            if (envelope.size != columns * 2) envelope = FloatArray(columns * 2)
            envelopeOf(values, samplesPerColumn, envelope)
            ImPlot.plotLine(
                "##$title",
                envelope,
                xScale = samplesPerColumn / 2.0 * millisPerSample,
                spec = spec,
            )
        }
        ImPlot.endPlot()
    }

    /**
     * Fills [destination] with one min/max pair per column, in sample order, so
     * the drawn line follows the signal instead of jumping between extremes.
     * Two points are always written per column, which is what makes the x scale
     * (`samplesPerColumn / 2` per point) line up with the time axis.
     */
    private fun envelopeOf(values: FloatArray, samplesPerColumn: Int, destination: FloatArray) {
        var written = 0
        var start = 0
        while (start < values.size) {
            val end = minOf(start + samplesPerColumn, values.size)
            var lowest = start
            var highest = start
            for (i in start until end) {
                if (values[i] < values[lowest]) lowest = i
                if (values[i] > values[highest]) highest = i
            }
            val first = minOf(lowest, highest)
            val second = maxOf(lowest, highest)
            destination[written++] = values[first]
            destination[written++] = values[second]
            start = end
        }
    }

    private fun dbfs(value: Float): String =
        if (value <= 0f) "-inf" else fixed(20.0 * log10(value.toDouble()), 1)

    /** Scales a hardcoded pixel size by the host's UI scale. */
    private fun px(value: Float): Float = value * dpiScale.coerceAtLeast(1f)

    private companion object {
        const val TITLE = "silero-vad-kmp waveform"

        /** Fullscreen host window: no title bar, nothing to drag or resize. */
        const val WINDOW_FLAGS = ImGuiWindowFlags.NO_TITLE_BAR or
            ImGuiWindowFlags.NO_RESIZE or
            ImGuiWindowFlags.NO_MOVE or
            ImGuiWindowFlags.NO_SCROLLBAR or
            ImGuiWindowFlags.NO_COLLAPSE or
            ImGuiWindowFlags.NO_SAVED_SETTINGS or
            ImGuiWindowFlags.NO_BRING_TO_FRONT_ON_FOCUS or
            ImGuiWindowFlags.NO_NAV_FOCUS

        /** Space kept between the two plots. */
        const val PLOT_GAP = 8f

        /** Space kept between a label, its combo and the next setting. */
        const val ITEM_GAP = 8f

        /** Floor for very small windows. */
        const val MIN_PLOT_HEIGHT = 80f

        /** Keeps the peaks below the top of the axis. */
        const val HEADROOM = 1.15f

        /** Per-frame release factor of the amplitude scale. */
        const val RELEASE = 0.97f

        const val MIN_SCALE = 1e-4f

        val INPUT_COLOR = ImVec4(0.95f, 0.45f, 0.35f, 1f)

        val OUTPUT_COLOR = ImVec4(0.35f, 0.85f, 0.5f, 1f)

        val SPEECH_COLOR = ImVec4(0.35f, 0.85f, 0.5f, 1f)

        val SILENCE_COLOR = ImVec4(0.6f, 0.6f, 0.65f, 1f)

        val THRESHOLD_LABELS = Array(THRESHOLDS.size) { fixed(THRESHOLDS[it].toDouble(), 1) }

        val WINDOW_LABELS = Array(WINDOW_MILLIS.size) { durationLabel(WINDOW_MILLIS[it]) }

        val MIN_SPEECH_LABELS = Array(MIN_SPEECH_MILLIS.size) { durationLabel(MIN_SPEECH_MILLIS[it]) }

        val MIN_SILENCE_LABELS = Array(MIN_SILENCE_MILLIS.size) { durationLabel(MIN_SILENCE_MILLIS[it]) }

        val COMPENSATION_LABELS = Array(COMPENSATION_MILLIS.size) {
            if (COMPENSATION_MILLIS[it] == 0) "off" else durationLabel(COMPENSATION_MILLIS[it])
        }

        val SAMPLE_RATE_LABELS = Array(SampleRate.entries.size) { "${SampleRate.entries[it].value} Hz" }

        private fun durationLabel(millis: Int): String =
            if (millis >= 1000 && millis % 1000 == 0) "${millis / 1000} s" else "$millis ms"
    }
}

/** Fraction of the processed samples the model reported as speech. */
private val VadPipeline.speechFraction: Double
    get() = if (processedSamples == 0L) 0.0 else speechSamples.toDouble() / processedSamples

/**
 * Formats [value] with [decimals] digits after the point. `String.format` is
 * JVM only, and the example is shared with the native targets.
 */
internal fun fixed(value: Double, decimals: Int): String {
    var factor = 1L
    repeat(decimals) { factor *= 10 }
    val scaled = round(value * factor).toLong()
    val magnitude = if (scaled < 0) -scaled else scaled
    val whole = magnitude / factor
    val fraction = (magnitude % factor).toString().padStart(decimals, '0')
    return "${if (scaled < 0) "-" else ""}$whole.$fraction"
}
