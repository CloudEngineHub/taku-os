package org.agentos.agent.home.ui

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.agentos.agent.home.design.ButtonSize
import org.agentos.agent.home.design.TakuButton
import org.agentos.agent.home.design.TakuSpacing
import org.agentos.agent.home.design.TakuTheme
import org.agentos.agent.home.feed.CardSpan
import org.agentos.agent.home.feed.CardSurface
import org.agentos.agent.home.feed.FeedCard
import org.agentos.agent.home.feed.FeedDesign
import org.agentos.agent.home.feed.FeedRepository
import org.agentos.agent.home.feed.Intent
import org.agentos.agent.shared.nsh.FeedCardActions
import org.agentos.agent.shared.nsh.NshProject
import org.agentos.agent.shared.nsh.NshSurface
import org.agentos.genui.InlineRenderContract
import org.json.JSONObject

/**
 * A feed card's body: its NSH project, or its summary while the project loads. The summary comes with
 * the card's actions as native buttons where it stands for the body: until the Agent has designed one,
 * when the project cannot be shown, and for a card stored before bodies were NSH projects. The body reports its height in dp to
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
    onEnded = { code, stable ->
      if (stable != null || (FeedDesign.of(card) != null && code !in HOST_FAILURES)) {
        FeedRepository.get(context).refuseBody(card.id, project.artifactKey, stable?.let { bodyReference(card, it) })
      }
    },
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
    Column(
      verticalArrangement = Arrangement.spacedBy(TakuSpacing.sm),
      modifier = modifier
        .fillMaxWidth()
        .wrapContentHeight(Alignment.Top, unbounded = true)
        .onSizeChanged { size -> if (size.height > 0) onHeight(with(density) { size.height.toDp().value }) }
        .padding(bodyInset(card)),
    ) {
      BasicText(card.summary, style = style)
      CardButtons(card)
    }
  }
}

/** The declared actions, through the same path as a body's own buttons: consent and history are the Feed's. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardButtons(card: FeedCard) {
  val shown = card.actions.values.filter { it.intent != Intent.None }
  if (shown.isEmpty()) return
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val actions = remember(context, card.id, card.revision) { FeedCardActions(context, card.id, card.revision) }
  var running by remember(card.id, card.revision) { mutableStateOf(false) }
  FlowRow(horizontalArrangement = Arrangement.spacedBy(TakuSpacing.xs), verticalArrangement = Arrangement.spacedBy(TakuSpacing.xs)) {
    for (action in shown) {
      TakuButton(action.label, size = ButtonSize.Medium, enabled = !running, onClick = {
        running = true
        scope.launch {
          val reply = try {
            withContext(Dispatchers.IO) { actions.run(action.id, "{}") }
          } finally {
            running = false
          }
          if (!reply.ok) Log.w("TakuHome", "${card.id}/${action.id}: ${reply.code}")
        }
      })
    }
  }
}

/** [stable] as the card stores its body. A designed body reads the card's own data; any other brings its own. */
private fun bodyReference(card: FeedCard, stable: NshProject): JSONObject {
  val reference = JSONObject().put("presentationRef", stable.presentationRef).put("projectId", stable.projectId)
    .put("projectRevision", stable.projectRevision).put("artifactKey", stable.artifactKey)
  return if (FeedDesign.of(card) != null) reference else reference.put("params", JSONObject(stable.paramsJson))
}

private fun bodyInset(card: FeedCard) = if (card.surface == CardSurface.CONTROL) TakuSpacing.xs else TakuSpacing.md

/** The body height to lay a card out with before its body has reported one. */
internal fun FeedCard.initialBodyHeight(): Float = if (project != null) NshBodyHeight.FEED.initialDp else SUMMARY_ESTIMATE_DP

/** The render host was not there, or still has to compile the body again: not a reason for another design. */
private val HOST_FAILURES = setOf("BIND_FAILED", "NO_SURFACE_PACKAGE", InlineRenderContract.ARTIFACT_OUTDATED)

private const val SUMMARY_ESTIMATE_DP = 64f
