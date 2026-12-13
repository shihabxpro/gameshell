package com.shihab.gameshell

import android.view.Choreographer

/**
 * Samples the real frame rate of the window through [Choreographer].
 *
 * Every callback is one rendered frame, so counting them over half a second gives
 * the FPS the player actually sees — WebView, canvas and all. A frame slower than
 * [JANK_MS] is counted as jank, which is what "the game stuttered" usually means.
 */
class PerfMonitor(private val onSample: (Sample) -> Unit) : Choreographer.FrameCallback {

    data class Sample(val fps: Int, val jank: Int, val worstMs: Float)

    private companion object {
        const val JANK_MS = 20f
        const val WINDOW_NS = 500_000_000L
    }

    private val choreographer = Choreographer.getInstance()

    private var running = false
    private var frames = 0
    private var jank = 0
    private var worst = 0f
    private var windowStart = 0L
    private var lastFrame = 0L

    fun start() {
        if (running) return
        frames = 0
        jank = 0
        worst = 0f
        windowStart = 0L
        lastFrame = 0L
        running = true
        choreographer.postFrameCallback(this)
    }

    fun stop() {
        running = false
        choreographer.removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return

        if (windowStart == 0L) windowStart = frameTimeNanos
        if (lastFrame != 0L) {
            val delta = (frameTimeNanos - lastFrame) / 1_000_000f
            if (delta > JANK_MS) jank++
            if (delta > worst) worst = delta
        }
        lastFrame = frameTimeNanos
        frames++

        val elapsed = frameTimeNanos - windowStart
        if (elapsed >= WINDOW_NS) {
            val seconds = elapsed / 1_000_000_000f
            val fps = (frames / seconds).toInt().coerceIn(0, 144)
            val dropped = (jank * 100f / frames.coerceAtLeast(1)).toInt()
            onSample(Sample(fps, dropped, worst))
            frames = 0
            jank = 0
            worst = 0f
            windowStart = frameTimeNanos
        }

        choreographer.postFrameCallback(this)
    }
}
