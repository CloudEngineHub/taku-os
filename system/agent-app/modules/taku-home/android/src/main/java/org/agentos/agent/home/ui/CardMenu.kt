package org.agentos.agent.home.ui

import org.agentos.agent.home.design.*
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import org.agentos.agent.home.feed.CardSurface
import org.agentos.agent.home.feed.FeedCard
import kotlin.math.roundToInt

/**
 * 0-3: the long-pressed card redrawn in place above a 24 % black scrim (the scene below is
 * blurred σ4 by [HomeScreen]); Remove / Pin to top / Ask Taku 8 dp below the card.
 * A tapped pin becomes the live card below the pinned row, with Unpin / Ask Taku, and goes back into its pill.
 */
@Composable
fun CardMenu(controller: HomeController, backdrop: Backdrop?, scrim: Float, topInset: Float) {
  val open = controller.menu
  // A card on its way back into its pill is no longer open, and still drawn.
  var shown by remember { mutableStateOf(open) }
  if (open != null && open != shown) shown = open
  val target = shown ?: return
  key(target) { CardMenu(target, open == target, { if (controller.menu == null) shown = null }, controller, backdrop, scrim, topInset) }
}

@Composable
private fun CardMenu(target: MenuTarget, open: Boolean, onGone: () -> Unit, controller: HomeController, backdrop: Backdrop?, scrim: Float, topInset: Float) {
  // The menu shows and acts on the card as the Feed has it now: it follows a new publication and
  // closes once the card has left the row or list it was opened from.
  val feed by controller.repo.state.collectAsStateWithLifecycle()
  val card = (if (target.fromPin) feed.pins else feed.cards).firstOrNull { it.id == target.cardId }
  BackHandler(enabled = open) { controller.closeMenu() }
  if (card == null) { LaunchedEffect(Unit) { controller.closeMenu(); onGone() }; return }
  val opened = remember { Animatable(0f) }
  LaunchedEffect(open) {
    if (open || target.fromPin) opened.animateTo(if (open) 1f else 0f, TakuMotion.appear())
    if (!open) onGone()
  }
  val primary = if (target.fromPin) MenuAction("Unpin", { controller.unpin(card.id) }, ButtonStyle.Frosted)
  else MenuAction("Remove", { controller.remove(card.id) }, ButtonStyle.Frosted)
  val actions = buildList {
    if (!target.fromPin) add(MenuAction("Pin to top", { controller.pinToTop(card.id) }))
    add(MenuAction("Ask Taku", { controller.askTaku(card.id) }, icon = TakuIcons.Sparkle))
  }

  Scrim(scrim, onDismiss = controller::closeMenu.takeIf { open }) {
    if (target.fromPin) {
      PinnedCard(card, feed.heights[card.id], feed.widths[card.id], open, opened, controller, backdrop, topInset) {
        TakuButton(primary.label, primary.onClick, Modifier.staggeredAppear(opened.value, 0), primary.style)
        Spacer(Modifier.weight(1f))
        actions.forEachIndexed { i, a -> TakuButton(a.label, a.onClick, Modifier.staggeredAppear(opened.value, i + 1), a.style, icon = a.icon) }
      }
    } else {
      val bounds = controller.bounds(target.cardId)
      val layer = controller.layer(target.cardId)
      if (bounds != null && layer != null) {
        // The live card, redrawn above the scrim without scale or shadow.
        Canvas(Modifier.fillMaxSize()) { translate(bounds.left, bounds.top) { drawLayer(layer) } }
        AnchoredMenu(bounds, actions, opened.value, leading = listOf(primary), bottomReserve = 120.dp)
      }
    }
  }
}

/**
 * The card of a pin under the pinned row, [opened] from 0, its pill, to 1. One frame goes from the pill's
 * place, size and corners to the card's. The card in it is laid out once, as it ends, and the frame cuts it off. The
 * pill's face goes before the card is seen, and on the way back the card before the face: never both. A live card is
 * only there while [open] and once the frame has come to it: on the way it would lie over the cards of the Feed.
 */
@Composable
private fun PinnedCard(
  card: FeedCard, height: Float?, width: Float?, open: Boolean, opened: Animatable<Float, AnimationVector1D>, controller: HomeController,
  backdrop: Backdrop?, topInset: Float,
  actions: @Composable RowScope.() -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
  DisposableEffect(card.id) {
    controller.expandedPin = card.id
    onDispose { if (controller.expandedPin == card.id) controller.expandedPin = null }
  }
  // The spring goes past the end and comes back, so this is not asked again until the next time.
  var arrived by remember { mutableStateOf(false) }
  LaunchedEffect(open) {
    arrived = false
    if (open) {
      snapshotFlow { opened.value }.first { it >= 1f }
      arrived = true
    }
  }
  val density = LocalDensity.current
  val control = card.surface == CardSurface.CONTROL
  val pad = if (control) TakuSpacing.xs else TakuSpacing.md
  val settledHeight = if (control) TakuSize.pill else (height ?: card.initialBodyHeight()).dp + pad * 2
  val shownHeight by animateDpAsState(settledHeight, TakuMotion.resize(), label = "pinned card")
  val row = maxWidth - TakuSpacing.gutter * 2
  val settledWidth = if (control && width != null) (width.dp + pad * 2).coerceAtMost(row) else row
  val shownWidth by animateDpAsState(settledWidth, TakuMotion.resize(), label = "pinned card width")
  val place = with(density) { Offset(TakuSpacing.gutter.toPx(), topInset + (40 + 16 + 64 + 16).dp.toPx()) }
  fun Density.placed(width: Dp, height: Dp) = Rect(place, Size(width.toPx(), height.toPx()))
  fun Density.frame(): Rect {
    val open = placed(shownWidth, shownHeight)
    return lerp(controller.pinBounds(card.id) ?: open, open, opened.value)
  }
  val fill = TakuTheme.colors.surfaceCard
  val hasProject = remember(card) { card.project != null }
  val ground = if (hasProject) projectGround(fill, backdrop) { with(density) { placed(settledWidth, settledHeight) } } else fill
  val shape = remember(control) {
    RoundedFrame { lerp((TakuSize.pill / 2).toPx(), if (control) (TakuSize.pill / 2).toPx() else TakuRadius.card.toPx(), opened.value) }
  }
  Box(
    Modifier
      .layout { measurable, constraints ->
        val frame = frame()
        val body = measurable.measure(Constraints.fixed(frame.width.roundToInt().coerceAtLeast(0), frame.height.roundToInt().coerceAtLeast(0)))
        layout(constraints.maxWidth, constraints.maxHeight) { body.place(frame.left.roundToInt(), frame.top.roundToInt()) }
      }
      .clip(shape)
      .background(ground)
      .cardRim(shape)
      .clickable(remember { MutableInteractionSource() }, indication = null) { },
  ) {
    // Cut off within the frame's own edge, where its round corners do not reach.
    Box(Modifier.fillMaxSize().padding(pad).clipToBounds()) {
      Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).size(row - pad * 2, settledHeight - pad * 2)) {
        CompositionLocalProvider(LocalCardConcealed provides !(open && arrived)) {
          CardBody(card, height, ground, { controller.repo.setHeight(card.id, it) }, fixed = true, onWidth = { controller.repo.setWidth(card.id, it) })
        }
      }
    }
    val covered by remember { derivedStateOf { opened.value < CARD_SHOWN } }
    if (covered) Box(
      Modifier.matchParentSize()
        .graphicsLayer { alpha = 1f - share(opened.value, CARD_ENTERS, CARD_SHOWN) }
        .background(ground)
        .clearAndSetSemantics { },
    ) { Box(Modifier.graphicsLayer { alpha = 1f - share(opened.value, 0f, FACE_GONE) }) { PillFace(card, onTrailing = {}) } }
  }
  Row(
    horizontalArrangement = Arrangement.spacedBy(TakuSpacing.sm),
    modifier = Modifier
      .offset { IntOffset(0, (frame().bottom + TakuSpacing.sm.toPx()).roundToInt()) }
      .padding(horizontal = TakuSpacing.gutter)
      .fillMaxWidth(),
    content = actions,
  )
}

/** How far the card has opened when nothing of the pill's face is left, when the card begins to be seen, and when it all is. */
private const val FACE_GONE = 0.3f
private const val CARD_ENTERS = 0.5f
private const val CARD_SHOWN = 0.8f

private fun share(value: Float, from: Float, to: Float) = ((value - from) / (to - from)).coerceIn(0f, 1f)

/** A rounded rectangle whose corners change with its size. */
private class RoundedFrame(private val radius: Density.() -> Float) : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
    Outline.Rounded(RoundRect(size.toRect(), CornerRadius(with(density) { radius() }.coerceAtMost(size.minDimension / 2))))
}
