package com.hesab.app.quicknote

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

object NightlyReminderScheduler {
  const val ACTION_NIGHTLY_REMINDER = "com.hesab.app.action.NIGHTLY_UNNOTED_REMINDER"
  private const val REQUEST_CODE = 49001

  fun syncSchedule(context: Context) {
    val appContext = context.applicationContext
    if (QuickNotePrefs.isNightlyReminderEnabled(appContext)) {
      scheduleNext(appContext)
    } else {
      cancel(appContext)
    }
  }

  fun scheduleNext(
    context: Context,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
  ) {
    val appContext = context.applicationContext
    val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
    val triggerAt =
      nextReminderTriggerMillis(
        nowMillis = nowMillis,
        zoneId = zoneId,
        hour = QuickNotePrefs.NIGHTLY_REMINDER_HOUR,
        minute = QuickNotePrefs.NIGHTLY_REMINDER_MINUTE,
      )
    val pendingIntent = buildPendingIntent(appContext)
    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
  }

  fun cancel(context: Context) {
    val appContext = context.applicationContext
    val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
    alarmManager.cancel(buildPendingIntent(appContext))
  }

  fun nextReminderTriggerMillis(
    nowMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    hour: Int = QuickNotePrefs.NIGHTLY_REMINDER_HOUR,
    minute: Int = QuickNotePrefs.NIGHTLY_REMINDER_MINUTE,
  ): Long {
    val now = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
    var candidate =
      ZonedDateTime.of(
        now.year,
        now.monthValue,
        now.dayOfMonth,
        hour,
        minute,
        0,
        0,
        zoneId,
      )
    if (!candidate.isAfter(now)) {
      candidate = candidate.plusDays(1)
    }
    return candidate.toInstant().toEpochMilli()
  }

  private fun buildPendingIntent(context: Context): PendingIntent {
    val intent =
      Intent(context, NightlyReminderReceiver::class.java).apply {
        action = ACTION_NIGHTLY_REMINDER
      }
    return PendingIntent.getBroadcast(
      context,
      REQUEST_CODE,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }
}
