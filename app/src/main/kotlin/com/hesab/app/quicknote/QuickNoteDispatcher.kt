package com.hesab.app.quicknote

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import com.hesab.app.data.local.TransactionEntity
import com.hesab.app.data.model.TransactionType

object QuickNoteDispatcher {

  fun onTransactionCaptured(context: Context, transaction: TransactionEntity) {
    val appContext = context.applicationContext
    if (QuickNotePrefs.isExpensesOnly(appContext) && transaction.type != TransactionType.EXPENSE) {
      return
    }

    if (canShowOverlay(appContext)) {
      QuickNoteOverlayController.show(appContext, transaction)
    } else if (QuickNotePrefs.isScreenOffNotificationEnabled(appContext)) {
      QuickNoteNotifier.showTransactionNotification(appContext, transaction)
    }
  }

  fun canShowOverlay(context: Context): Boolean =
    isScreenOnAndUnlocked(context) &&
      QuickNotePrefs.isNotchPopupEnabled(context) &&
      QuickNotePrefs.hasOverlayPermission(context)

  fun isScreenOnAndUnlocked(context: Context): Boolean {
    val powerManager = context.getSystemService(PowerManager::class.java)
    val keyguardManager = context.getSystemService(KeyguardManager::class.java)
    val isInteractive = powerManager?.isInteractive == true
    val isLocked = keyguardManager?.isKeyguardLocked == true
    return isInteractive && !isLocked
  }
}
