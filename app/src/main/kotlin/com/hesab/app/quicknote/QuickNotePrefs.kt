package com.hesab.app.quicknote

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

object QuickNotePrefs {
  private const val PREFS_NAME = "hesab_quick_note_prefs"
  private const val KEY_NOTCH_POPUP_ENABLED = "notch_popup_enabled"
  private const val KEY_SCREEN_OFF_NOTIFICATION_ENABLED = "screen_off_notification_enabled"
  private const val KEY_NIGHTLY_REMINDER_ENABLED = "nightly_reminder_enabled"
  private const val KEY_NIGHTLY_REMINDER_TRIGGER = "nightly_reminder_trigger_millis"
  private const val KEY_EXPENSES_ONLY = "quick_note_expenses_only"
  private const val KEY_VOICE_NOTE_ENABLED = "quick_note_voice_enabled"

  const val NIGHTLY_REMINDER_HOUR = 21
  const val NIGHTLY_REMINDER_MINUTE = 0

  fun isNotchPopupEnabled(context: Context): Boolean =
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_NOTCH_POPUP_ENABLED, true)

  fun setNotchPopupEnabled(context: Context, enabled: Boolean) {
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_NOTCH_POPUP_ENABLED, enabled)
      .apply()
  }

  fun isScreenOffNotificationEnabled(context: Context): Boolean =
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_SCREEN_OFF_NOTIFICATION_ENABLED, true)

  fun setScreenOffNotificationEnabled(context: Context, enabled: Boolean) {
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_SCREEN_OFF_NOTIFICATION_ENABLED, enabled)
      .apply()
  }

  fun isNightlyReminderEnabled(context: Context): Boolean =
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_NIGHTLY_REMINDER_ENABLED, true)

  fun setNightlyReminderEnabled(context: Context, enabled: Boolean) {
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_NIGHTLY_REMINDER_ENABLED, enabled)
      .apply()
    NightlyReminderScheduler.syncSchedule(context)
  }

  /** When the scheduled nightly reminder is due, or null if none is scheduled. */
  fun getNightlyReminderTrigger(context: Context): Long? =
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getLong(KEY_NIGHTLY_REMINDER_TRIGGER, -1L)
      .takeIf { it > 0L }

  fun setNightlyReminderTrigger(context: Context, triggerMillis: Long?) {
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putLong(KEY_NIGHTLY_REMINDER_TRIGGER, triggerMillis ?: -1L)
      .apply()
  }

  fun isExpensesOnly(context: Context): Boolean =
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_EXPENSES_ONLY, true)

  fun setExpensesOnly(context: Context, expensesOnly: Boolean) {
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_EXPENSES_ONLY, expensesOnly)
      .apply()
  }

  fun isVoiceNoteEnabled(context: Context): Boolean =
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_VOICE_NOTE_ENABLED, true)

  fun setVoiceNoteEnabled(context: Context, enabled: Boolean) {
    context
      .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_VOICE_NOTE_ENABLED, enabled)
      .apply()
  }

  fun hasOverlayPermission(context: Context): Boolean = Settings.canDrawOverlays(context)

  fun hasPostNotificationPermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    } else {
      true
    }

  fun openOverlaySettings(context: Context) {
    val intent =
      Intent(
          Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
          Uri.parse("package:${context.packageName}"),
        )
        .apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    context.startActivity(intent)
  }
}
