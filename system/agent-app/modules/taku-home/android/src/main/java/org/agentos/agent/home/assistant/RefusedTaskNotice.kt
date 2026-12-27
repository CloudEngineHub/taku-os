package org.agentos.agent.home.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.util.UUID

/**
 * Tells the user that a Taku Live task was refused after its voice session had ended, when no turn and no voice ever
 * will. An ordinary, silent notification: it never covers a card on the island, so it need not wait for one, and it
 * stays when Home's process ends.
 */
internal object RefusedTaskNotice {
  const val CHANNEL = "taku_refused_tasks"
  const val ID = 2802

  fun post(context: Context, request: String, why: TaskRefusal) {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(CHANNEL, "Taku tasks not started", NotificationManager.IMPORTANCE_DEFAULT)
      .apply { setSound(null, null) })
    val text = refusedTask(why, request, zh = context.resources.configuration.locales[0].language == "zh")
    val chat = PendingIntent.getActivity(context, ID, Intent().setClassName(context.packageName, "org.agentos.agent.MainActivity")
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    manager.notify(UUID.randomUUID().toString(), ID, Notification.Builder(context, CHANNEL)
      .setSmallIcon(context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info)
      .setContentTitle("Taku").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
      .setContentIntent(chat).setAutoCancel(true).build())
  }
}

/** A task from Taku Live that the agent never started: which one, and why. */
internal fun refusedTask(why: TaskRefusal, request: String, zh: Boolean): String {
  val line = request.replace(Regex("\\s+"), " ")
  val task = if (line.codePointCount(0, line.length) <= 80) line else line.substring(0, line.offsetByCodePoints(0, 79)) + "…"
  return if (zh) "“$task”${why.zh}" else "“$task” ${why.en}"
}
