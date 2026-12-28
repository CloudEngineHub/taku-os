package org.agentos.agent.home

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/** The designer’s voice-waveform/waveform.ts envelope. Both Compose and Expo draw this native view. */
internal class VoiceWaveform(context: Context) : View(context) {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rest = intArrayOf(4, 6, 10, 15, 28, 15, 20, 10, 6, 4)
  private val times = LongArray(16)
  private val samples = FloatArray(times.size)
  private var cursor = 0
  private var level = 0f
  private var flat = false

  fun update(input: Float, cancel: Boolean, live: Boolean) {
    level = if (input.isFinite()) input.coerceIn(0f, 1f) else 0f
    flat = cancel
    paint.color = if (live) Color.WHITE else Color.rgb(27, 27, 27)
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    val now = drawingTime
    val animate = !flat && ValueAnimator.areAnimatorsEnabled()
    val t = if (animate) now / 1000.0 else 0.0
    cursor = (cursor + 1) % times.size
    times[cursor] = now
    samples[cursor] = level
    val dx = width / 66f
    val dy = height / 28f
    for (i in rest.indices) {
      val at = now - (abs(i - 4.5) * 14).toLong()
      var j = cursor
      while (animate && times[j] > at && (j + times.size - 1) % times.size != cursor)
        j = (j + times.size - 1) % times.size
      val texture = 0.82 + 0.18 * sin(t * 11.3 + i * 1.9)
      val idle = 0.06 * sin(t * 2.1 + i * 0.8)
      val bar = if (flat) 6f else (rest[i] * (0.3 + idle + 1.05 * samples[j] * texture)).toFloat().coerceIn(3f, 28f)
      val x = i * 7 * dx
      canvas.drawRoundRect(x, (14 - bar / 2) * dy, x + 3 * dx, (14 + bar / 2) * dy, 1.5f * dx, 1.5f * dx, paint)
    }
    if (animate && isShown && windowVisibility == VISIBLE) postInvalidateOnAnimation()
  }
}
