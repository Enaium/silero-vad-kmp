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

import cn.enaium.imgui.ImFontConfig
import cn.enaium.imgui.ImGui
import cn.enaium.imgui.ImGuiStyleVar
import cn.enaium.imgui.ImVec2
import cn.enaium.imgui.backends.sdl.ImGuiSdlBackend
import cn.enaium.imgui.backends.sdl.ImGuiSdlRendererBackend
import cn.enaium.imgui.extensions.implot.ImPlot
import cn.enaium.imgui.extensions.implot.ImPlotContext
import cn.enaium.sdl.SDL
import cn.enaium.sdl.SDLColor
import cn.enaium.sdl.SDLEvent
import cn.enaium.sdl.SDLInitFlags
import cn.enaium.sdl.SDLWindowEventType
import cn.enaium.sdl.SDLWindowFlags

/**
 * Boots an SDL3 window with the 2D renderer, the published imgui-kmp SDL
 * backends and an ImPlot context, then runs the frame loop calling [draw].
 */
object ImGuiSdlApp {

    /** Font size the layout is designed around, before the host's UI scale. */
    private const val BASE_FONT_SIZE = 13f

    /** Style variables [pushScaledStyle] pushes per frame, and therefore pops. */
    private const val SCALED_STYLE_VARS = 6

    /**
     * Starts the window and lets the platform drive the frames; returns
     * `false` when no window could be opened at all.
     *
     * The frame loop is a suspending step plus [driveFrames]: a blocking loop
     * on the JVM, Android and the native targets, `requestAnimationFrame` in a
     * browser (which cannot block while the page paints). [draw] therefore
     * suspends, and [onDone] runs once the last frame was presented and the
     * SDL/ImGui resources are released.
     *
     * `--frames` is passed through from the entry points to bound the run.
     *
     * [dpiScale] is the UI scale of the host (the display density on Android,
     * 1.0 on desktop and in the browser): the font and the style sizes are laid
     * out for it, while the display's own pixel density keeps the rasterized
     * glyphs crisp.
     */
    fun run(
        title: String,
        frames: Int = Int.MAX_VALUE,
        dpiScale: Float = 1f,
        onDone: () -> Unit = {},
        draw: suspend (frame: Int) -> Unit,
    ): Boolean {
        SDL.setMainReady()
        if (!SDL.init(SDLInitFlags.VIDEO or SDLInitFlags.EVENTS)) {
            // No silent fallback to SDL's dummy driver: rendering into an
            // invisible window looks exactly like a broken app. Headless runs
            // set SDL_VIDEO_DRIVER=dummy, which SDL picks up by itself.
            println("SDL_Init failed: ${SDL.error()}$videoInitHint")
            return false
        }
        val version = SDL.version()
        println("SDL ${version.major}.${version.minor}.${version.micro} (${SDL.revision()})")
        println("video driver: ${SDL.getCurrentVideoDriver()}")

        val window = SDL.createWindow(
            title = title,
            width = 1280,
            height = 800,
            flags = SDLWindowFlags.RESIZABLE or SDLWindowFlags.HIGH_PIXEL_DENSITY,
        )
        val renderer = SDL.createRenderer(window)
        val context = ImGui.createContext()
        val platform = ImGuiSdlBackend(window)
        val renderBackend = ImGuiSdlRendererBackend(renderer)
        var plotContext: ImPlotContext? = null
        var finished = false

        fun finish() {
            if (finished) return
            finished = true
            plotContext?.let { ImPlot.destroyContext(it) }
            renderBackend.close()
            renderer.close()
            window.close()
            ImGui.destroyContext(context)
            SDL.quit()
            onDone()
        }

        try {
            // Android: a fullscreen SDL window is what makes SDLActivity hide
            // the status and navigation bars that would draw over the UI.
            if (windowStartsFullscreen) window.fullscreen = true
            platform.init()

            // ImGui picks between its bitmap and vector default font from the
            // style/framebuffer scale at load time, and compares that choice at
            // frame 2; publish the display metrics the backend will set anyway
            // before loading the font so both evaluations agree.
            val io = ImGui.getIO()
            val logicalSize = window.size
            val framebufferScale = platform.framebufferScale
            io.displaySize = ImVec2(logicalSize.x.toFloat(), logicalSize.y.toFloat())
            io.displayFramebufferScale = ImVec2(
                maxOf(framebufferScale.x, 1f),
                maxOf(framebufferScale.y, 1f),
            )

            // Bake the font at the UI scale the host reports - the display
            // density on Android, none on desktop - and at the display's pixel
            // density on top of that, so a phone gets readable text and a
            // Retina screen crisp glyphs.
            val fonts = io.fonts
            val pixelDensity = maxOf(platform.framebufferScale.x, platform.framebufferScale.y, 1f)
            fonts.addFontDefault(
                ImFontConfig(
                    sizePixels = BASE_FONT_SIZE * dpiScale,
                    rasterizerDensity = pixelDensity,
                ),
            )
            check(fonts.build()) { "font atlas build failed" }
            val texData = fonts.getTexDataAsRGBA32()
            fonts.setTexID(
                renderBackend.uploadFontTexture(texData.pixels, texData.width, texData.height),
            )

            // ImPlot keeps its own context, bound to the imgui one.
            plotContext = ImPlot.createContext()
            ImPlot.setImGuiContext(ImGui.getCurrentContext() ?: error("no imgui context"))

            var running = true
            var frame = 0

            /** One frame; returns whether another one should be drawn. */
            suspend fun step(): Boolean {
                while (true) {
                    val event = SDL.pollEvent() ?: break
                    when (event) {
                        is SDLEvent.Quit -> running = false
                        is SDLEvent.Window ->
                            if (event.type == SDLWindowEventType.CLOSE_REQUESTED) running = false

                        else -> platform.processEvent(event)
                    }
                }
                if (!running) return false

                platform.newFrame()
                // The style sizes (padding, spacing, scrollbars) are in the
                // same units as the font, so they grow with it; the binding has
                // no `Style.ScaleAllSizes`, so the ones a touch UI cares about
                // are pushed for this frame.
                if (dpiScale != 1f) pushScaledStyle(dpiScale)
                draw(frame)
                if (dpiScale != 1f) ImGui.popStyleVar(SCALED_STYLE_VARS)
                ImGui.render()

                renderer.drawColor = SDLColor(18, 18, 24)
                renderer.clear()
                renderBackend.renderDrawData(ImGui.getDrawData())
                renderer.present()
                frame++
                return frame < frames
            }

            driveFrames({ step() }, { finish() })
            return true
        } catch (t: Throwable) {
            finish()
            throw t
        }
    }

    /** Scales the style sizes [SCALED_STYLE_VARS] of a touch UI to [scale]. */
    private fun pushScaledStyle(scale: Float) {
        ImGui.pushStyleVarVec2(ImGuiStyleVar.WINDOW_PADDING, ImVec2(8f * scale, 8f * scale))
        ImGui.pushStyleVarVec2(ImGuiStyleVar.FRAME_PADDING, ImVec2(4f * scale, 3f * scale))
        ImGui.pushStyleVarVec2(ImGuiStyleVar.ITEM_SPACING, ImVec2(8f * scale, 4f * scale))
        ImGui.pushStyleVarVec2(ImGuiStyleVar.ITEM_INNER_SPACING, ImVec2(4f * scale, 4f * scale))
        ImGui.pushStyleVarFloat(ImGuiStyleVar.SCROLLBAR_SIZE, 14f * scale)
        ImGui.pushStyleVarFloat(ImGuiStyleVar.GRAB_MIN_SIZE, 10f * scale)
    }
}
