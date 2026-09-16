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

package cn.enaium.silero.vad.examples.waveform.android

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import cn.enaium.silero.vad.examples.waveform.runWaveformExample
import org.libsdl.app.SDLActivity

/**
 * Hosts the waveform example: SDL's own activity creates the window, the
 * surface and the input plumbing, and [main] - the entry point SDL normally
 * uses to call a native `SDL_main` - is replaced with the shared Kotlin
 * example instead.
 *
 * `libsdl_jni.so` (packaged by sdl-kmp's Android AAR) already contains SDL3
 * and the JNI bridge the Kotlin bindings and the ImGui SDL backend call
 * through, so it is the only library SDL has to load.
 */
class MainActivity : SDLActivity() {

    override fun getLibraries(): Array<String> = arrayOf("sdl_jni")

    /**
     * Runs on the dedicated SDL thread, exactly like a native `SDL_main`
     * would: the render loop stays there until the window is closed.
     *
     * The display density is the UI scale the example lays its font, style and
     * fixed sizes out for - 3.0 on a 480 dpi phone, which is what makes the
     * controls touch sized; the display's own pixel density keeps the glyphs
     * crisp on top of that.
     */
    override fun main() {
        runWaveformExample(dpiScale = resources.displayMetrics.density)
        runOnUiThread { finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The example starts with the capture device closed; the microphone is
        // only needed once Record is pressed, and a permission that is still
        // being granted surfaces as a capture error the pipeline retries.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), RECORD_AUDIO_REQUEST)
        }
    }

    /**
     * The two waveforms want the wider axis.
     *
     * SDL derives the requested orientation from the window size and the
     * (absent) `SDL_ORIENTATIONS` hint, which for the resizable window the
     * example opens leaves it at "full user" - i.e. whatever the device
     * currently is. Both landscape directions are allowed so the device can
     * still be flipped.
     */
    override fun setOrientationBis(w: Int, h: Int, resizable: Boolean, hint: String?) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private companion object {
        const val RECORD_AUDIO_REQUEST = 1
    }
}
