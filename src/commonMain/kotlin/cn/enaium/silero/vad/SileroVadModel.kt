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

import cn.enaium.onnxruntime.Env
import cn.enaium.onnxruntime.FloatTensor
import cn.enaium.onnxruntime.GraphOptimizationLevel
import cn.enaium.onnxruntime.LongTensor
import cn.enaium.onnxruntime.Session
import cn.enaium.onnxruntime.createEnv
import cn.enaium.onnxruntime.createSession
import cn.enaium.onnxruntime.createSessionOptions
import cn.enaium.onnxruntime.toTensor

/**
 * @author Enaium
 */
class SileroVadModel internal constructor(val windowSize: Int) : AutoCloseable {

    private val env: Env = createEnv()
    private var session: Session? = null

    private var state = FloatArray(0)
    private var context = FloatArray(0)
    private var lastSr: Int = 0
    private var lastBatchSize: Int = 0

    private val contextSize: Int = windowSize / 8

    companion object {
        private val SAMPLE_RATES = listOf(8000, 16000)
    }

    /**
     * Opens the embedded model. Suspending because onnxruntime-kmp creates
     * sessions through a prompt on its web targets.
     */
    suspend fun open(modelBytes: ByteArray) {
        val options = createSessionOptions()
        try {
            options.setInterOpNumThreads(1)
            options.setIntraOpNumThreads(1)
            options.setGraphOptimizationLevel(GraphOptimizationLevel.ENABLE_EXTENDED)
            session = createSession(env, modelBytes, options)
        } finally {
            options.close()
        }
        resetStates()
    }

    fun resetStates() {
        resetStates(1)
    }

    fun resetStates(batchSize: Int) {
        state = FloatArray(2 * batchSize * 128)
        context = FloatArray(0)
        lastSr = 0
        lastBatchSize = 0
    }

    private fun validateInput(x: Array<FloatArray>, sr: Int): Pair<Array<FloatArray>, Int> {
        var input = x
        var sampleRate = sr

        if (input.size == 1) {
            input = arrayOf(input[0])
        }

        if (input.size > 2) {
            throw IllegalArgumentException("Incorrect audio data dimension: ${input[0].size}")
        }

        if (sampleRate != 16000 && sampleRate % 16000 == 0) {
            val step = sampleRate / 16000
            input = Array(input.size) { i ->
                val current = input[i]
                FloatArray((current.size + step - 1) / step) { index ->
                    current[index * step]
                }
            }
            sampleRate = 16000
        }

        if (sampleRate !in SAMPLE_RATES) {
            throw IllegalArgumentException("Only supports sample rates $SAMPLE_RATES (or multiples of 16000)")
        }

        if (input[0].size < windowSize) {
            throw IllegalArgumentException("Input audio is too short, expected at least $windowSize samples but got ${input[0].size}")
        }

        return Pair(input, sampleRate)
    }

    suspend fun call(x: Array<FloatArray>, sr: Int): Float {
        val session = checkNotNull(session) { "the model is not open" }
        val (validatedX, validatedSr) = validateInput(x, sr)
        val batchSize = validatedX.size

        if (lastSr != 0 && lastSr != validatedSr) {
            resetStates(batchSize)
        } else if (lastBatchSize != 0 && lastBatchSize != batchSize) {
            resetStates(batchSize)
        } else if (lastBatchSize == 0) {
            lastBatchSize = batchSize
        }

        if (context.isEmpty()) {
            context = FloatArray(batchSize * contextSize)
        }

        val xWithContext = Array(batchSize) { i ->
            FloatArray(contextSize + windowSize).also { arr ->
                context.copyInto(arr, 0, i * contextSize, i * contextSize + contextSize)
                validatedX[i].copyInto(arr, contextSize, 0, windowSize)
            }
        }

        val input = FloatTensor(
            longArrayOf(batchSize.toLong(), (contextSize + windowSize).toLong()),
            xWithContext.toFlattenedFloatArray()
        )
        val stateTensor = FloatTensor(longArrayOf(2, batchSize.toLong(), 128), state.copyOf())
        val srTensor = LongTensor(longArrayOf(1), longArrayOf(validatedSr.toLong()))

        val result = session.run(
            "input" to input,
            "state" to stateTensor,
            "sr" to srTensor
        )

        try {
            // The ONNX graph outputs are (in order) the speech probability and
            // the updated state; access them positionally so this works across
            // Silero model variants ("state" vs "stateN").
            val values = result.values.toList()
            val output = values[0] as FloatTensor
            val outputState = values[1] as FloatTensor
            state = outputState.data

            for (i in 0 until batchSize) {
                xWithContext[i].copyInto(
                    context,
                    i * contextSize,
                    xWithContext[i].size - contextSize
                )
            }

            lastSr = validatedSr
            lastBatchSize = batchSize

            return output[0]
        } finally {
            result.values.forEach { it.close() }
        }
    }

    override fun close() {
        session?.close()
        session = null
        env.close()
    }
}

private fun Array<FloatArray>.toFlattenedFloatArray(): FloatArray {
    val size = sumOf { it.size }
    val result = FloatArray(size)
    var offset = 0
    for (i in indices) {
        this[i].copyInto(result, offset)
        offset += this[i].size
    }
    return result
}
