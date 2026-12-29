package org.agentos.agent.home.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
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

/**
 * What is new in the Feed: a card that came in while the Feed was there. Until its end has been reached, a card
 * below all that were there may as well be an older one, loaded as the user scrolls, and is none.
 */
internal class FeedArrivals {
  private var cards = emptySet<String>()
  private var rowKeys = emptySet<String>()
  private var complete = false
  private val landing = HashSet<String>()
  private val opening = HashSet<String>()

  /** The last [update] took a row away or put its cards together anew. */
  var rowsLeft = false
    private set

  fun update(rows: List<FeedRow>, endReached: Boolean) {
    val (before, keysBefore) = cards to rowKeys
    cards = rows.flatMapTo(HashSet()) { row -> row.cards.map(FeedCard::id) }
    rowKeys = rows.mapTo(HashSet()) { it.key }
    rowsLeft = !rowKeys.containsAll(keysBefore)
    val current = if (complete) rows else rows.take(rows.indexOfLast { row -> row.cards.any { it.id in before } } + 1)
    complete = endReached
    for (row in current) {
      val arrived = row.cards.map(FeedCard::id).filter { it !in before }
      landing += arrived
      // Where rows close ranks they also make room, all in one movement.
      if (arrived.size == row.cards.size && !rowsLeft) opening += row.key
    }
    landing.retainAll(cards)
    opening.retainAll(rowKeys)
  }

  /** True once for a new card, when it is first shown. */
  fun lands(cardId: String) = landing.remove(cardId)

  /** True once for a row of new cards, when it is first shown. */
  fun opens(rowKey: String) = opening.remove(rowKey)

  /** The rows the last [update] moved are in place: one that is scrolled to from here on just is there. */
  fun settle() = opening.clear()
}

/** A new card drops into its place once the user is there to see it. */
@Composable
internal fun Modifier.dropIn(cardId: String, arrivals: FeedArrivals): Modifier {
  val landed = remember(cardId) { Animatable(if (arrivals.lands(cardId)) 0f else 1f) }
  val onScreen = LocalPageOnScreen.current
  LaunchedEffect(landed, onScreen) { if (onScreen) landed.animateTo(1f, TakuMotion.arrive()) }
  return graphicsLayer {
    translationY = -DROP.toPx() * (1f - landed.value)
    alpha = landed.value
  }
}

/** A new row opens the list for itself: what is below follows the layout, and keeps its distances on the way. */
@Composable
internal fun Modifier.openUp(rowKey: String, arrivals: FeedArrivals, makeRoom: MakeRoom): Modifier {
  val opened = remember(rowKey) { Animatable(if (arrivals.opens(rowKey)) 0f else 1f) }
  val onScreen = LocalPageOnScreen.current
  LaunchedEffect(opened, onScreen) { if (onScreen) opened.animateTo(1f, tween(MakeRoom.DURATION_MS.toInt(), easing = LinearEasing)) }
  return layout { measurable, constraints ->
    val row = measurable.measure(constraints)
    layout(row.width, makeRoom.along(0, row.height, opened.value)) { row.place(0, 0) }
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

  /** Where what goes [from] one place [to] another is at [time], from 0 to 1. */
  fun along(from: Int, to: Int, time: Float): Int {
    val beyond = to + past * (to - from).sign
    val at = if (time < TURN) lerp(from.toFloat(), beyond, TakuMotion.land.transform(time / TURN))
    else lerp(beyond, to.toFloat(), TakuMotion.land.transform((time - TURN) / (1f - TURN)))
    return at.roundToInt()
  }

  companion object {
    const val DURATION_MS = 340L
    private const val DURATION_NANOS = DURATION_MS * 1_000_000
    /** When it is farthest, as a share of the whole time. */
    private const val TURN = 0.78f
  }
}
