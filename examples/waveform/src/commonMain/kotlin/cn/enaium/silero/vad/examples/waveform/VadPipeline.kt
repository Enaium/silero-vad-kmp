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

import cn.enaium.audio.AudioBuffer
import cn.enaium.audio.AudioException
import cn.enaium.audio.AudioFormat
import cn.enaium.audio.AudioInput
import cn.enaium.audio.AudioOutput
import cn.enaium.audio.AudioSystem
import cn.enaium.audio.SampleFormat
import cn.enaium.audio.audioSystem
import cn.enaium.silero.vad.SileroVad
import cn.enaium.silero.vad.config.SampleRate

/** Frames buffered by the capture device: 10 x one model frame. */
private const val BUFFER_FRAMES = 10

/** Frames handed to the playback device in one call. */
private const val PLAYBACK_CHUNK_FRAMES = 1024

/** UI frames between two attempts to open the capture device. */
private const val RETRY_PUMPS = 30

/** Threshold the example starts with. */
private const val DEFAULT_THRESHOLD = 0.5f

/** Speech frames the model needs before it reports speech, at 16 kHz. */
private const val DEFAULT_MIN_SPEECH_MS = 250

/** Silence frames the model keeps reporting speech for, at 16 kHz. */
private const val DEFAULT_MIN_SILENCE_MS = 100

/**
 * The audio half of the example: records the default input device at Silero's
 * 8 kHz or 16 kHz mono format, gates every model frame with the voice activity
 * detector and publishes both signals into [inputScope] / [outputScope].
 *
 * The gated signal is the raw frame while the model reports speech and silence
 * otherwise, so the second plot shows exactly what is being played back;
 * [compensationMillis] additionally replays the audio that was already written
 * as silence when the gate opens, which recovers the onset of an utterance.
 *
 * Capture and playback are driven from the render loop ([pump]) instead of
 * background threads: pulling with non-blocking reads and writes keeps the
 * example free of platform thread APIs, so the same code runs on the JVM and
 * as a native executable. The devices buffer [BUFFER_FRAMES] model frames,
 * which is far more than one UI frame, so a slow frame cannot drop audio.
 *
 * Everything that depends on [sampleRate] (scopes, model, devices) is rebuilt
 * when the rate changes; the model is rebuilt when any of its parameters do,
 * because Silero reads them at construction time.
 */
class VadPipeline(initialSampleRate: SampleRate = SampleRate.SAMPLE_RATE_16K) : AutoCloseable {

    private val system: AudioSystem = audioSystem()

    /** Backend serving the devices, e.g. `"Core Audio"`. */
    val systemName: String = system.name

    /** Sample rate of the capture and playback devices. */
    var sampleRate: SampleRate = initialSampleRate
        set(value) {
            if (field == value) return
            field = value
            rebuild()
        }

    /** Probability `isSpeech` reports speech above, in `0..1`. */
    var startThreshold: Float = DEFAULT_THRESHOLD
        set(value) {
            if (field == value) return
            field = value
            rebuildModel()
        }

    /** Speech the model requires before it reports speech, in milliseconds. */
    var minSpeechDurationMs: Int = DEFAULT_MIN_SPEECH_MS
        set(value) {
            if (field == value) return
            field = value
            rebuildModel()
        }

    /** Silence the model keeps reporting speech for, in milliseconds. */
    var minSilenceDurationMs: Int = DEFAULT_MIN_SILENCE_MS
        set(value) {
            if (field == value) return
            field = value
            rebuildModel()
        }

    /**
     * Audio before the gate opens that is replayed into the gated output, in
     * milliseconds, or 0 to switch the compensation off.
     *
     * Silero needs [minSpeechDurationMs] of speech before it reports any, so
     * those frames are already written as silence by the time the gate opens
     * and the onset of an utterance is cut off. With a compensation of `n` ms
     * the raw audio of the `n` ms that precede the first speech frame is copied
     * over the silence instead.
     */
    var compensationMillis: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, MAX_COMPENSATION_MILLIS)
            if (field == clamped) return
            field = clamped
            backfill = FloatArray(windowSamples(clamped, sampleRate))
        }

    /** Samples one model frame holds: 512 at 16 kHz, 256 at 8 kHz. */
    var frameSize: Int = windowSizeOf(initialSampleRate)
        private set

    /** PCM layout requested from the devices. */
    var format: AudioFormat = AudioFormat(initialSampleRate.value, 1, SampleFormat.PCM_S16)
        private set

    /** Raw capture, newest [WaveformScope.capacity] samples. */
    var inputScope: WaveformScope = WaveformScope(windowSamples(MAX_WINDOW_MILLIS, initialSampleRate))
        private set

    /** Gated capture, aligned with [inputScope]: zero while the model reports silence. */
    var outputScope: WaveformScope = WaveformScope(windowSamples(MAX_WINDOW_MILLIS, initialSampleRate))
        private set

    /** `true` while the capture device is open and being recorded from. */
    var recording: Boolean = false
        private set

    /** Decision of the model on the newest frame. */
    var speechDetected: Boolean = false
        private set

    /** Samples the model processed since recording started. */
    var processedSamples: Long = 0L
        private set

    /** Of [processedSamples], the ones the model reported as speech. */
    var speechSamples: Long = 0L
        private set

    /** Human readable name of the capture endpoint, once one is open. */
    var deviceName: String = "system default"
        private set

    /** Why no capture stream is open, or `null` while one is. */
    var captureError: String? = null
        private set

    /** Why no playback stream is open, or `null` while there is none. */
    var playbackError: String? = null
        private set

    /** `true` while the window queued by [play] is still being played. */
    val playing: Boolean get() = pending != null

    private var vad: SileroVad = createModel()

    private var input: AudioInput? = null

    private var output: AudioOutput? = null

    // Scratch for one device read. It must fit whatever the device hands back
    // in a single call - a non-blocking read fills up to the whole buffer -
    // otherwise the conversion would silently clip the rest.
    private var captureBuffer: AudioBuffer = AudioBuffer(format, frameSize * BUFFER_FRAMES)

    private var samples: FloatArray = FloatArray(frameSize * BUFFER_FRAMES)

    private var frame: FloatArray = FloatArray(frameSize)

    /** One frame of silence, the stand-in for everything the model does not call speech. */
    private var silence: FloatArray = FloatArray(frameSize)

    /** Raw audio of the last [MAX_COMPENSATION_MILLIS], for the compensation. */
    private var preRoll: WaveformScope = WaveformScope(windowSamples(MAX_COMPENSATION_MILLIS, initialSampleRate))

    /** Scratch for one compensation window. */
    private var backfill: FloatArray = FloatArray(0)

    /** The decision of the previous frame, so a gate opening can be spotted. */
    private var speechWasOn = false

    // Carry-over for the partial frame between two reads; always shorter than
    // one model frame.
    private var carry: FloatArray = FloatArray(frameSize)

    private var carryLength = 0

    private var playbackBuffer: AudioBuffer = AudioBuffer(format, PLAYBACK_CHUNK_FRAMES)

    private var playbackChunk: FloatArray = FloatArray(PLAYBACK_CHUNK_FRAMES)

    /** The window queued for playback, or `null` when nothing is playing. */
    private var pending: FloatArray? = null

    private var pendingOffset = 0

    private var retryCountdown = 0

    private var closed = false

    /**
     * Opens the capture device and starts a new recording: the model state,
     * the plots and the counters all start from scratch.
     */
    fun startRecording() {
        if (closed || recording) return
        recording = true
        processedSamples = 0
        speechSamples = 0
        speechDetected = false
        carryLength = 0
        retryCountdown = 0
        inputScope.clear()
        outputScope.clear()
        preRoll.clear()
        speechWasOn = false
        vad.reset()
        input = openCapture()
    }

    /**
     * Closes the capture device - which releases the microphone - and keeps
     * what was recorded: the plots stay on screen and the last window can
     * still be played.
     */
    fun pauseRecording() {
        if (!recording) return
        recording = false
        closeCapture()
    }

    /**
     * Reads everything the device captured into the scopes and pushes the
     * queued playback window into the speaker. Called once per UI frame.
     */
    fun pump() {
        if (closed) return
        if (recording) {
            val stream = input ?: openAfterRetry()
            if (stream != null) {
                while (true) {
                    val frames = stream.readNonBlocking(captureBuffer)
                    if (frames <= 0) break
                    process(frames)
                }
            }
        }
        pumpPlayback()
    }

    /**
     * Queues [samples] - normally the output window that is on screen - for
     * playback. The device is opened on the first call, and a window queued
     * while another one is playing replaces it.
     */
    fun play(samples: FloatArray) {
        if (closed || samples.isEmpty()) return
        val stream = output ?: openPlayback() ?: return
        pending = samples.copyOf()
        pendingOffset = 0
        if (!stream.isStarted) stream.start()
        pumpPlayback()
    }

    /** Releases the devices (if any were opened), the model and the backend. */
    override fun close() {
        if (closed) return
        closed = true
        recording = false
        closeCapture()
        closePlayback()
        vad.close()
        system.close()
    }

    /** Rebuilds everything that depends on [sampleRate]. */
    private fun rebuild() {
        closeCapture()
        closePlayback()
        frameSize = windowSizeOf(sampleRate)
        format = AudioFormat(sampleRate.value, 1, SampleFormat.PCM_S16)
        val capacity = windowSamples(MAX_WINDOW_MILLIS, sampleRate)
        inputScope = WaveformScope(capacity)
        outputScope = WaveformScope(capacity)
        captureBuffer = AudioBuffer(format, frameSize * BUFFER_FRAMES)
        samples = FloatArray(frameSize * BUFFER_FRAMES)
        frame = FloatArray(frameSize)
        silence = FloatArray(frameSize)
        preRoll = WaveformScope(windowSamples(MAX_COMPENSATION_MILLIS, sampleRate))
        backfill = FloatArray(windowSamples(compensationMillis, sampleRate))
        speechWasOn = false
        carry = FloatArray(frameSize)
        carryLength = 0
        playbackBuffer = AudioBuffer(format, PLAYBACK_CHUNK_FRAMES)
        playbackChunk = FloatArray(PLAYBACK_CHUNK_FRAMES)
        processedSamples = 0
        speechSamples = 0
        speechDetected = false
        captureError = null
        playbackError = null
        retryCountdown = 0
        vad.close()
        vad = createModel()
        if (recording) input = openCapture()
    }

    /**
     * Silero reads its parameters at construction time, so a new one is
     * created whenever one of them changes. The recording itself keeps
     * running; only the model state (and with it the hangover counters) is
     * reset.
     */
    private fun rebuildModel() {
        vad.close()
        vad = createModel()
        speechDetected = false
    }

    private fun createModel(): SileroVad =
        SileroVad(sampleRate, minSpeechDurationMs, minSilenceDurationMs, startThreshold)

    /** Opens the device at most once every [RETRY_PUMPS] pumps. */
    private fun openAfterRetry(): AudioInput? {
        if (retryCountdown > 0) {
            retryCountdown--
            return null
        }
        retryCountdown = RETRY_PUMPS
        return openCapture()?.also { input = it }
    }

    private fun openCapture(): AudioInput? = try {
        // bufferFrames: the device hands over up to 10 model frames at a time,
        // which is enough slack for one slow UI frame and small enough to stay
        // live.
        val stream = system.openInput(format, bufferFrames = frameSize * BUFFER_FRAMES)
        if (stream.format != format) {
            stream.close()
            captureError = "device opened as ${stream.format}, expected $format"
            println("capture unavailable: $captureError")
            null
        } else {
            stream.start()
            deviceName = stream.device?.name ?: system.defaultInputDevice()?.name ?: "system default"
            captureError = null
            println("capturing $deviceName [$systemName] $format")
            stream
        }
    } catch (e: AudioException) {
        if (captureError == null) {
            val available = system.inputDevices().joinToString { it.name }
            captureError = "${e.message} - inputs: [$available]"
            println("capture unavailable: $captureError; retrying")
        }
        null
    }

    /** Opens the playback device; a failed attempt is reported and retried on the next [play]. */
    private fun openPlayback(): AudioOutput? = try {
        val stream = system.openOutput(format, bufferFrames = PLAYBACK_CHUNK_FRAMES * 2)
        stream.start()
        playbackError = null
        println("playing on ${stream.device?.name ?: "system default"} [$systemName] $format")
        output = stream
        stream
    } catch (e: AudioException) {
        playbackError = e.message
        println("playback unavailable: ${e.message}")
        null
    }

    /** Runs the model on every complete frame in the first [frames] captured frames. */
    private fun process(frames: Int) {
        val count = captureBuffer.toFloats(samples, frames)
        var offset = 0

        // Complete the partial frame left over from the previous read first.
        if (carryLength > 0) {
            val needed = frameSize - carryLength
            if (count < needed) {
                samples.copyInto(carry, carryLength, 0, count)
                carryLength += count
                return
            }
            samples.copyInto(carry, carryLength, 0, needed)
            gate(carry)
            offset = needed
            carryLength = 0
        }

        while (offset + frameSize <= count) {
            samples.copyInto(frame, 0, offset, offset + frameSize)
            gate(frame)
            offset += frameSize
        }

        val remaining = count - offset
        if (remaining > 0) {
            samples.copyInto(carry, 0, offset, count)
            carryLength = remaining
        }
    }

    /** Publishes one model frame: raw to the input scope, gated to the output one. */
    private fun gate(window: FloatArray) {
        val speech = vad.isSpeech(window)
        speechDetected = speech
        inputScope.append(window, frameSize)
        // The model reports speech only after a few frames of it, so everything
        // it listened to before this one is already written as silence.
        if (speech && !speechWasOn) compensate()
        outputScope.append(if (speech) window else silence, frameSize)
        preRoll.append(window, frameSize)
        speechWasOn = speech
        processedSamples += frameSize
        if (speech) speechSamples += frameSize
    }

    /** Copies the audio that precedes the frame that opened the gate. */
    private fun compensate() {
        if (backfill.isEmpty()) return
        preRoll.snapshot(backfill)
        outputScope.overwriteLatest(backfill)
    }

    private fun pumpPlayback() {
        val data = pending ?: return
        val stream = output ?: return
        while (pendingOffset < data.size) {
            val count = minOf(playbackChunk.size, data.size - pendingOffset)
            data.copyInto(playbackChunk, 0, pendingOffset, pendingOffset + count)
            playbackBuffer.putFloats(playbackChunk, count)
            val written = stream.writeNonBlocking(playbackBuffer)
            if (written <= 0) return
            pendingOffset += written
        }
        pending = null
        pendingOffset = 0
    }

    private fun closeCapture() {
        input?.close()
        input = null
    }

    private fun closePlayback() {
        output?.close()
        output = null
        pending = null
        pendingOffset = 0
    }
}

/** Samples one model frame holds at [sampleRate]: 512 at 16 kHz, 256 at 8 kHz. */
internal fun windowSizeOf(sampleRate: SampleRate): Int =
    if (sampleRate.value >= 16_000) 512 else 256

/** Samples a window of [millis] milliseconds holds at [sampleRate]. */
internal fun windowSamples(millis: Int, sampleRate: SampleRate): Int = millis * sampleRate.value / 1000
