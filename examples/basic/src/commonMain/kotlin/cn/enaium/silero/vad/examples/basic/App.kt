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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
/**
 * Shared Compose UI for the JVM desktop and Android examples. Only the
 * microphone reader differs per platform.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    var sampleRate by remember { mutableStateOf(SampleRate.SAMPLE_RATE_16K) }
    val bufferSize = if (sampleRate.value >= 16000) 512 else 256
    var isRecording by remember { mutableStateOf(false) }
    var isSpeech by remember { mutableStateOf<Boolean?>(null) }
    var statusText by remember { mutableStateOf("Press button to start") }

    var sampleRateExpanded by remember { mutableStateOf(false) }

    var vad by remember { mutableStateOf(SileroVad(sampleRate, 250, 100)) }

    LaunchedEffect(sampleRate) {
        val old = vad
        vad = SileroVad(sampleRate, 250, 100)
        old.close()
    }

    DisposableEffect(Unit) {
        onDispose {
            vad.close()
        }
    }

    LaunchedEffect(isRecording, sampleRate) {
        if (!isRecording) return@LaunchedEffect

        val buffer = ShortArray(bufferSize)
        val reader = try {
            createMicReader(sampleRate.value, bufferSize)
        } catch (e: Exception) {
            isRecording = false
            statusText = "Failed to open microphone: ${e.message}"
            return@LaunchedEffect
        }

        vad.reset()
        isSpeech = null
        statusText = "Listening..."

        try {
            while (isActive) {
                val read = withContext(Dispatchers.Default) { reader.read(buffer) }
                if (read == bufferSize) {
                    isSpeech = vad.isSpeech(buffer)
                    statusText = if (isSpeech == true) "Speech: YES" else "Speech: NO"
                }
            }
        } finally {
            reader.close()
            statusText = "Stopped"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "Silero VAD",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(32.dp))

        // Sample Rate
        ExposedDropdownMenuBox(
            expanded = sampleRateExpanded,
            onExpandedChange = { sampleRateExpanded = !sampleRateExpanded },
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = "${sampleRate.value} Hz",
                onValueChange = {},
                readOnly = true,
                label = { Text("Sample Rate") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sampleRateExpanded) },
                modifier = Modifier
                    .menuAnchor()
                    .fillMaxWidth()
            )
            ExposedDropdownMenu(
                expanded = sampleRateExpanded,
                onDismissRequest = { sampleRateExpanded = false }
            ) {
                SampleRate.entries.forEach { rate ->
                    DropdownMenuItem(
                        text = { Text("${rate.value} Hz") },
                        onClick = {
                            sampleRate = rate
                            sampleRateExpanded = false
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(48.dp))

        // Status
        Text(
            text = statusText,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            color = when (isSpeech) {
                true -> MaterialTheme.colorScheme.primary
                false -> MaterialTheme.colorScheme.onSurfaceVariant
                null -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        )

        Spacer(modifier = Modifier.weight(1f))

        Button(
            onClick = { isRecording = !isRecording },
            modifier = Modifier.size(96.dp),
            shape = MaterialTheme.shapes.extraLarge,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isRecording) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
        ) {
            Text(
                text = if (isRecording) "Stop" else "Start",
                color = MaterialTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        }

        Spacer(modifier = Modifier.height(48.dp))
    }
}
