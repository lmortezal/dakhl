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

    val screenActiveAndUnlocked = isScreenOnAndUnlocked(appContext)
    if (screenActiveAndUnlocked) {
      if (
        QuickNotePrefs.isNotchPopupEnabled(appContext) &&
          QuickNotePrefs.hasOverlayPermission(appContext)
      ) {
        QuickNoteOverlayController.show(appContext, transaction)
      } else if (QuickNotePrefs.isScreenOffNotificationEnabled(appContext)) {
        QuickNoteNotifier.showTransactionNotification(appContext, transaction)
      }
    } else {
      if (QuickNotePrefs.isScreenOffNotificationEnabled(appContext)) {
        QuickNoteNotifier.showTransactionNotification(appContext, transaction)
      }
    }
  }

  fun isScreenOnAndUnlocked(context: Context): Boolean {
    val powerManager = context.getSystemService(PowerManager::class.java)
    val keyguardManager = context.getSystemService(KeyguardManager::class.java)
    val isInteractive = powerManager?.isInteractive == true
    val isLocked = keyguardManager?.isKeyguardLocked == true
    return isInteractive && !isLocked
  }
}
