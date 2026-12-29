package org.agentos.agent.home.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import org.agentos.agent.home.design.TakuTheme
import org.agentos.agent.shared.nsh.NshCardActions
import org.agentos.agent.shared.nsh.NshGenUiHostView
import org.agentos.agent.shared.nsh.NshProject
import org.agentos.agent.shared.nsh.NshSurface
import org.agentos.genui.CardGround

internal enum class NshBodyState { LOADING, SHOWN, FAILED }

/** False on a page of Home that is composed ahead, before the user turns to it. What plays once waits for that. */
internal val LocalPageOnScreen = compositionLocalOf { true }

/**
 * An NSH project in a [modifier] frame, with [standIn] over it until it has drawn, so the space
 * is never blank: one fades out as the other fades in. [footer] is below both. After a failure [standIn]
 * takes the place of the frame and sizes itself. Another build of the project, or a new publication of
 * its card, gets a fresh attempt.
 * [height] is that of all of it, which it goes to as a [shell] does; without one the [modifier] says how high it is.
 * [behind] is what is drawn behind the body where its surface covers it, see [CardGround].
 *
 * The view belongs to its card: without an `onReset` a lazy list makes a new one for the next card, because
 * a surface that is used again keeps the crop of the card before. A view the list parks has left the window,
 * which ends its render session; [NshGenUiHostView.clear] lets go of the rest once it is dropped.
 */
@Composable
internal fun NshProjectBody(
  project: NshProject, surface: NshSurface, behind: Color, actions: NshCardActions?, onContentHeight: (Int) -> Unit,
  modifier: Modifier = Modifier, height: Dp? = null, footer: @Composable () -> Unit = {}, standIn: @Composable (NshBodyState) -> Unit,
) {
  val attempt = project.copy(paramsJson = "")
  var state by remember(attempt) { mutableStateOf(NshBodyState.LOADING) }
  val reportHeight by rememberUpdatedState(onContentHeight)
  val listener = remember(attempt) {
    object : NshGenUiHostView.Listener {
      override fun onMounted(presentationRef: String, mountId: String) { state = NshBodyState.SHOWN }
      override fun onFailed(presentationRef: String, code: String, message: String?) { state = NshBodyState.FAILED }
      override fun onWaiting(presentationRef: String) { state = NshBodyState.LOADING }
      override fun onContentHeight(presentationRef: String, heightDp: Int) = reportHeight(heightDp)
    }
  }
  if (state == NshBodyState.FAILED) return standIn(NshBodyState.FAILED)
  val pageOnScreen = LocalPageOnScreen.current
  val ground = CardGround(TakuTheme.colors.isDark, behind.toArgb())
  Column(if (height == null) modifier else modifier.shell(height)) {
    Box(Modifier.weight(1f)) {
      key(project.presentationRef, surface) {
        AndroidView(
          factory = ::NshGenUiHostView,
          update = { host ->
            host.listener = listener
            host.actions = actions
            host.pageOnScreen = pageOnScreen
            host.show(project, surface, ground)
          },
          onRelease = NshGenUiHostView::clear,
          modifier = Modifier.fillMaxSize(),
        )
      }
      FadingStandIn(shown = state == NshBodyState.LOADING) { standIn(NshBodyState.LOADING) }
    }
    footer()
  }
}

/** There at once, and gone as the card enters, see [NshGenUiHostView]. */
@Composable
private fun FadingStandIn(shown: Boolean, content: @Composable () -> Unit) =
  AnimatedVisibility(shown, enter = EnterTransition.None, exit = fadeOut(tween(NshGenUiHostView.ENTRANCE_MS.toInt()))) { content() }

/** The height a surface gives its project: what the project measures, within the surface's limits. */
internal class NshBodyHeight(val initialDp: Float, private val maxDp: Float) {
  /** The height to change to, or null while [measuredDp] is what [currentDp] already shows. */
  fun next(currentDp: Float?, measuredDp: Int): Float? {
    val fitted = measuredDp.toFloat().coerceIn(MIN_DP, maxDp)
    return fitted.takeIf { currentDp == null || kotlin.math.abs(currentDp - fitted) >= SETTLED_DP }
  }

  companion object {
    /** One row the user can touch, which is also all a control has room for. */
    private const val MIN_DP = 56f
    /** Rounding between pixels and dp moves a measurement by less than this; it is not a new height. */
    private const val SETTLED_DP = 2f
    val FEED = NshBodyHeight(initialDp = 280f, maxDp = 640f)
    val PANEL = NshBodyHeight(initialDp = 460f, maxDp = 840f)
  }
}
