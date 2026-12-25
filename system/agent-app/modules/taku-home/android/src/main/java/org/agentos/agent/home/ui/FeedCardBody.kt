package org.agentos.agent.home.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import org.agentos.agent.home.design.TakuSpacing
import org.agentos.agent.home.design.TakuTheme
import org.agentos.agent.home.feed.CardSpan
import org.agentos.agent.home.feed.CardSurface
import org.agentos.agent.home.feed.FeedCard
import org.agentos.agent.shared.nsh.FeedCardActions
import org.agentos.agent.shared.nsh.NshSurface

/**
 * A feed card's body: its NSH project, or its summary while the project loads, when it cannot be
 * shown, and for a card stored before bodies were NSH projects. The body reports its height in dp to
 * [onHeight], which sizes the frame around it. [height] is what it last reported, also before it
 * scrolled away or was published again, so the card keeps its place in the list.
 */
@Composable
internal fun CardBody(card: FeedCard, height: Float?, onHeight: (Float) -> Unit, modifier: Modifier = Modifier) {
  val project = remember(card) { card.project }
  if (project == null) return CardSummary(card, settled = true, onHeight, modifier)
  val context = LocalContext.current
  NshProjectBody(
    project = project,
    surface = NshSurface.FEED,
    behind = cardFill(card.surface),
    actions = remember(context, card.id, card.revision) { FeedCardActions(context, card.id, card.revision) },
    onContentHeight = { measured -> NshBodyHeight.FEED.next(height, measured)?.let(onHeight) },
    modifier = modifier.fillMaxSize(),
  ) { state -> CardSummary(card, settled = state == NshBodyState.FAILED, onHeight) }
}

/** [settled]: the summary is what this card shows, not a stand-in, so the frame takes its height. */
@Composable
private fun CardSummary(card: FeedCard, settled: Boolean, onHeight: (Float) -> Unit, modifier: Modifier = Modifier) {
  val density = LocalDensity.current
  val style = TakuTheme.type.bodyMd.copy(color = TakuTheme.colors.textSecondary)
  // A half card or a control has a fixed frame; the text ends where the frame does.
  if (!settled || card.span == CardSpan.HALF || card.surface == CardSurface.CONTROL) {
    BasicText(card.summary, style = style, overflow = TextOverflow.Ellipsis, modifier = modifier.fillMaxSize().padding(bodyInset(card)))
  } else {
    BasicText(card.summary, style = style, modifier = modifier
      .fillMaxWidth()
      .wrapContentHeight(Alignment.Top, unbounded = true)
      .onSizeChanged { size -> if (size.height > 0) onHeight(with(density) { size.height.toDp().value }) }
      .padding(bodyInset(card)))
  }
}

private fun bodyInset(card: FeedCard) = if (card.surface == CardSurface.CONTROL) TakuSpacing.xs else TakuSpacing.md

/** The body height to lay a card out with before its body has reported one. */
internal fun FeedCard.initialBodyHeight(): Float = if (project != null) NshBodyHeight.FEED.initialDp else SUMMARY_ESTIMATE_DP

private const val SUMMARY_ESTIMATE_DP = 64f
