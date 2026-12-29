package org.agentos.agent.home.design

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

/** Draws behind transparent system bars, whose icons are light on a [dark] window. Called again when that changes. */
fun ComponentActivity.drawBehindSystemBars(dark: Boolean) {
  val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
  enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
}
