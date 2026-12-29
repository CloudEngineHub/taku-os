package org.agentos.agent.home.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import org.agentos.agent.home.design.TakuMotion
import org.agentos.agent.home.feed.FeedCard
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * A frame [height] high that takes a moment to a new height and can be sent elsewhere on the way. What is in
 * it is laid out once, at the height the frame ends with, and cut off meanwhile: a live card is drawn by
 * another process, which would have to lay it out again for every height in between.
 */
@Composable
internal fun Modifier.shell(height: Dp): Modifier {
  val shown by animateDpAsState(height, TakuMotion.resize(), label = "shell")
  return clipToBounds().layout { measurable, constraints ->
    val settled = height.roundToPx()
    val body = measurable.measure(constraints.copy(minHeight = settled, maxHeight = settled))
    layout(body.width, shown.roundToPx()) { body.place(0, 0) }
  }
}

/** Which rows of the Feed are new: those that came in above a card that was there. A page loaded below is not. */
internal class FeedArrivals {
  private var known = emptySet<String>()
  private val waiting = HashSet<String>()

  fun update(rows: List<FeedRow>) {
    val before = known
    known = rows.flatMapTo(HashSet()) { row -> row.cards.map(FeedCard::id) }
    val lastKnown = rows.indexOfLast { row -> row.cards.any { it.id in before } }
    rows.take(lastKnown + 1).filter { row -> row.cards.none { it.id in before } }.mapTo(waiting) { it.key }
  }

  /** True once for a new row, when it is first shown. */
  fun take(key: String) = waiting.remove(key)
}

/** A new row drops into the place the others make for it. */
@Composable
internal fun Modifier.dropIn(key: String, arrivals: FeedArrivals): Modifier {
  val landed = remember(key) { Animatable(if (arrivals.take(key)) 0f else 1f) }
  LaunchedEffect(landed) { landed.animateTo(1f, TakuMotion.arrive()) }
  return graphicsLayer {
    translationY = -DROP.toPx() * (1f - landed.value)
    alpha = landed.value
  }
}

private val DROP = 10.dp

/** Moves a row to its new place and [past] pixels beyond it before it rests, whichever way it goes. */
internal class MakeRoom(private val past: Float) : FiniteAnimationSpec<IntOffset> {
  override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<IntOffset, V>) = object : VectorizedFiniteAnimationSpec<V> {
    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V) = DURATION_NANOS

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V {
      val from = converter.convertFromVector(initialValue)
      val to = converter.convertFromVector(targetValue)
      val time = (playTimeNanos.toFloat() / DURATION_NANOS).coerceIn(0f, 1f)
      return converter.convertToVector(IntOffset(along(from.x, to.x, time), along(from.y, to.y, time)))
    }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V = initialVelocity
  }

  private fun along(from: Int, to: Int, time: Float): Int {
    val beyond = to + past * (to - from).sign
    val at = if (time < TURN) lerp(from.toFloat(), beyond, TakuMotion.land.transform(time / TURN))
    else lerp(beyond, to.toFloat(), TakuMotion.land.transform((time - TURN) / (1f - TURN)))
    return at.roundToInt()
  }

  private companion object {
    const val DURATION_NANOS = 340_000_000L
    /** When it is farthest, as a share of the whole time. */
    const val TURN = 0.78f
  }
}
