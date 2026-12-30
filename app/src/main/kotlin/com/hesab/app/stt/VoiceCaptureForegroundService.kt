package com.hesab.app.stt

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hesab.app.R

/**
 * Short-lived foreground service (`microphone` type) active ONLY while recording a voice note from
 * the top notch overlay so Android 11–17 does not silence the microphone when Dakhl is not the
 * foreground activity.
 */
class VoiceCaptureForegroundService : Service() {

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }

    ensureChannel(this)
    val notification =
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle("در حال ضبط یادداشت صوتی...")
        .setContentText("تبدیل گفتار به متن آفلاین (TinyASR)")
        .setOngoing(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .build()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      startForeground(
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    stopForeground(STOP_FOREGROUND_REMOVE)
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL_ID = "dakhl_voice_capture"
    private const val NOTIFICATION_ID = 49100
    private const val ACTION_START = "com.hesab.app.stt.ACTION_START_MIC_FGS"
    private const val ACTION_STOP = "com.hesab.app.stt.ACTION_STOP_MIC_FGS"

    fun start(context: Context) {
      val intent =
        Intent(context, VoiceCaptureForegroundService::class.java).apply { action = ACTION_START }
      runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    fun stop(context: Context) {
      val intent =
        Intent(context, VoiceCaptureForegroundService::class.java).apply { action = ACTION_STOP }
      runCatching { context.stopService(intent) }
    }

    private fun ensureChannel(context: Context) {
      val manager = context.getSystemService(NotificationManager::class.java) ?: return
      val channel =
        NotificationChannel(
            CHANNEL_ID,
            "ضبط یادداشت صوتی",
            NotificationManager.IMPORTANCE_LOW,
          )
          .apply {
            description = "اعلان کوتاه هنگام ضبط یادداشت صوتی آفلاین"
            setShowBadge(false)
          }
      manager.createNotificationChannel(channel)
    }
  }
}
