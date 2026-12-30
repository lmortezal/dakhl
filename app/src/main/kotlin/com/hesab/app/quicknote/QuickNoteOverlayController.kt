package com.hesab.app.quicknote

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.hesab.app.HesabApplication
import com.hesab.app.MainActivity
import com.hesab.app.R
import com.hesab.app.data.local.TransactionEntity
import com.hesab.app.data.model.TransactionType
import com.hesab.app.stt.TinyAsrEngine
import com.hesab.app.stt.TranscriptUpdate
import com.hesab.app.stt.VoiceCapturePhase
import com.hesab.app.stt.VoiceNoteListener
import com.hesab.app.util.CurrencyUnit
import com.hesab.app.util.formatAmount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Displays a compact Dynamic-Island / Telegram-notch style pill at the top of the screen when a
 * bank transaction arrives while the phone is unlocked. Tapping the pill expands an inline Persian
 * note input right in place without leaving the current app.
 */
object QuickNoteOverlayController {
  private const val AUTO_DISMISS_MS = 20_000L
  private const val SAVED_BANNER_MS = 1_200L

  private val mainHandler = Handler(Looper.getMainLooper())
  private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private var currentRoot: View? = null
  private var currentParams: WindowManager.LayoutParams? = null
  private var autoDismissRunnable: Runnable? = null

  fun show(
    context: Context,
    transaction: TransactionEntity,
    isPreview: Boolean = false,
  ) {
    val appContext = context.applicationContext
    if (!QuickNotePrefs.hasOverlayPermission(appContext)) return

    mainHandler.post {
      dismissImmediate(appContext)
      val windowManager = appContext.getSystemService(WindowManager::class.java) ?: return@post
      val density = appContext.resources.displayMetrics.density
      val screenWidth = appContext.resources.displayMetrics.widthPixels

      fun dp(v: Int): Int = (v * density).toInt()

      val fontRegular = ResourcesCompat.getFont(appContext, R.font.estedad_regular) ?: Typeface.DEFAULT
      val fontMedium = ResourcesCompat.getFont(appContext, R.font.estedad_medium) ?: Typeface.DEFAULT
      val fontSemiBold = ResourcesCompat.getFont(appContext, R.font.estedad_semibold) ?: Typeface.DEFAULT_BOLD

      val isExpense = transaction.type == TransactionType.EXPENSE
      val accentColor = if (isExpense) Color.parseColor("#FF453A") else Color.parseColor("#30D158")
      val saveGreen = Color.parseColor("#30D158")
      val pillBgColor = Color.parseColor("#14161A")
      val pillStrokeColor = Color.parseColor("#2B303B")
      val inputBgColor = Color.parseColor("#1F232B")
      val secondaryBtnBg = Color.parseColor("#252A34")
      val textPrimary = Color.WHITE
      val textSecondary = Color.parseColor("#A1A7B3")

      val amountText = formatAmount(transaction.amountRial, CurrencyUnit.TOMAN, includeUnit = true)
      val typeTitle = if (isExpense) "خرید جدید" else "واریز جدید"
      val bankTitle = transaction.bankName?.takeIf { it.isNotBlank() } ?: typeTitle

      val rootWrapper =
        object : FrameLayout(appContext) {
          override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
              dismissAnimated(appContext, fallbackToNotification = false, transaction = transaction, isPreview = isPreview)
              return true
            }
            return super.dispatchKeyEvent(event)
          }
        }.apply {
          layoutDirection = View.LAYOUT_DIRECTION_RTL
          setPadding(dp(12), dp(14), dp(12), dp(16))
          clipToPadding = false
          clipChildren = false
        }

      val cardBackground =
        GradientDrawable().apply {
          shape = GradientDrawable.RECTANGLE
          cornerRadius = dp(26).toFloat()
          setColor(pillBgColor)
          setStroke(dp(1), pillStrokeColor)
        }

      val card =
        LinearLayout(appContext).apply {
          orientation = LinearLayout.VERTICAL
          background = cardBackground
          elevation = dp(14).toFloat()
          layoutDirection = View.LAYOUT_DIRECTION_RTL
          setPadding(dp(16), dp(12), dp(16), dp(12))
        }

      // ---- 1) Compact Notch Pill Row ----
      val collapsedRow =
        LinearLayout(appContext).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

      val statusDot =
        View(appContext).apply {
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.OVAL
              setColor(accentColor)
            }
        }
      collapsedRow.addView(
        statusDot,
        LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(10) },
      )

      val titleCol =
        LinearLayout(appContext).apply {
          orientation = LinearLayout.VERTICAL
          layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
      val amountView =
        TextView(appContext).apply {
          text = amountText
          setTextColor(textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          typeface = fontSemiBold
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
      val bankSubView =
        TextView(appContext).apply {
          text = if (bankTitle == typeTitle) typeTitle else "$typeTitle • $bankTitle"
          setTextColor(textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
          typeface = fontRegular
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        }
      titleCol.addView(amountView)
      titleCol.addView(bankSubView)
      collapsedRow.addView(
        titleCol,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginEnd = dp(10)
        },
      )

      val voiceAvailable =
        QuickNotePrefs.isVoiceNoteEnabled(appContext) &&
          TinyAsrEngine.hasRecordAudioPermission(appContext)

      val collapsedMicBtn =
        TextView(appContext).apply {
          text = "🎤"
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          gravity = Gravity.CENTER
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.OVAL
              setColor(Color.parseColor("#2A303D"))
            }
          setPadding(dp(7), dp(5), dp(7), dp(5))
          visibility = if (voiceAvailable) View.VISIBLE else View.GONE
        }
      collapsedRow.addView(
        collapsedMicBtn,
        LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(6) },
      )

      val noteChip =
        TextView(appContext).apply {
          text = "یادداشت +"
          setTextColor(Color.parseColor("#0A0D10"))
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
          typeface = fontSemiBold
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.RECTANGLE
              cornerRadius = dp(16).toFloat()
              setColor(saveGreen)
            }
          setPadding(dp(11), dp(5), dp(11), dp(5))
        }
      collapsedRow.addView(
        noteChip,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          )
          .apply { marginEnd = dp(6) },
      )

      val closeBtn =
        TextView(appContext).apply {
          text = "✕"
          setTextColor(textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
          typeface = fontMedium
          gravity = Gravity.CENTER
          setPadding(dp(8), dp(4), dp(8), dp(4))
        }
      collapsedRow.addView(closeBtn)

      card.addView(
        collapsedRow,
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ),
      )

      // ---- 2) Expanded Note Composer (initially GONE) ----
      val expandedContainer =
        LinearLayout(appContext).apply {
          orientation = LinearLayout.VERTICAL
          visibility = View.GONE
          layoutDirection = View.LAYOUT_DIRECTION_RTL
          setPadding(0, dp(10), 0, dp(2))
        }

      val inputRow =
        LinearLayout(appContext).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

      val noteInput =
        EditText(appContext).apply {
          hint = "بابت چی بود؟ (مثلاً قهوه، تاکسی، خرید خونه...)"
          setHintTextColor(Color.parseColor("#7D8594"))
          setTextColor(textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          typeface = fontRegular
          inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
          imeOptions = EditorInfo.IME_ACTION_DONE
          maxLines = 3
          minLines = 1
          gravity = Gravity.START or Gravity.CENTER_VERTICAL
          textDirection = View.TEXT_DIRECTION_RTL
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.RECTANGLE
              cornerRadius = dp(14).toFloat()
              setColor(inputBgColor)
              setStroke(dp(1), Color.parseColor("#343A46"))
            }
          setPadding(dp(14), dp(11), dp(14), dp(11))
        }
      inputRow.addView(
        noteInput,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
      )

      val expandedMicBg =
        GradientDrawable().apply {
          shape = GradientDrawable.RECTANGLE
          cornerRadius = dp(14).toFloat()
          setColor(Color.parseColor("#2A303D"))
        }
      val expandedMicBtn =
        TextView(appContext).apply {
          text = "🎤"
          setTextColor(textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
          gravity = Gravity.CENTER
          background = expandedMicBg
          visibility = if (voiceAvailable) View.VISIBLE else View.GONE
        }
      inputRow.addView(
        expandedMicBtn,
        LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) },
      )
      expandedContainer.addView(
        inputRow,
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ),
      )

      val voiceStatusView =
        TextView(appContext).apply {
          text = ""
          setTextColor(Color.parseColor("#64D2FF"))
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
          typeface = fontMedium
          visibility = View.GONE
          setPadding(dp(4), dp(6), dp(4), 0)
        }
      expandedContainer.addView(voiceStatusView)

      val actionsRow =
        LinearLayout(appContext).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          layoutDirection = View.LAYOUT_DIRECTION_RTL
          setPadding(0, dp(10), 0, 0)
        }

      val saveBtn =
        TextView(appContext).apply {
          text = "ذخیره یادداشت"
          setTextColor(Color.parseColor("#0A0D10"))
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
          typeface = fontSemiBold
          gravity = Gravity.CENTER
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.RECTANGLE
              cornerRadius = dp(14).toFloat()
              setColor(saveGreen)
            }
          setPadding(dp(16), dp(9), dp(16), dp(9))
        }

      val openFullBtn =
        TextView(appContext).apply {
          text = "ویرایش کامل"
          setTextColor(textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
          typeface = fontMedium
          gravity = Gravity.CENTER
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.RECTANGLE
              cornerRadius = dp(14).toFloat()
              setColor(secondaryBtnBg)
            }
          setPadding(dp(14), dp(9), dp(14), dp(9))
        }

      actionsRow.addView(
        saveBtn,
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
          marginEnd = dp(8)
        },
      )
      if (!isPreview && transaction.id > 0L) {
        actionsRow.addView(
          openFullBtn,
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
      }

      expandedContainer.addView(actionsRow)
      card.addView(expandedContainer)

      // ---- 3) Saved Feedback Row (initially GONE) ----
      val savedFeedbackView =
        TextView(appContext).apply {
          text = "یادداشت ذخیره شد ✓"
          setTextColor(saveGreen)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
          typeface = fontSemiBold
          gravity = Gravity.CENTER
          visibility = View.GONE
          setPadding(dp(16), dp(4), dp(16), dp(4))
        }
      card.addView(savedFeedbackView)

      rootWrapper.addView(
        card,
        FrameLayout.LayoutParams(
          FrameLayout.LayoutParams.MATCH_PARENT,
          FrameLayout.LayoutParams.WRAP_CONTENT,
          Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ),
      )

      val collapsedWidth = (screenWidth * 0.90f).toInt().coerceAtMost(dp(400))
      val expandedWidth = (screenWidth * 0.95f).toInt().coerceAtMost(dp(440))
      val topSafeOffset = computeTopSafeInsetPx(appContext, windowManager, dp(36)) + dp(4)

      val layoutParams =
        WindowManager.LayoutParams(
            collapsedWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
              WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
              WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
          )
          .apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topSafeOffset
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
              layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
          }

      var isExpanded = false
      var voiceActive = false
      var baseTextBeforeVoice = ""

      fun updateMicUi(phase: VoiceCapturePhase) {
        when (phase) {
          VoiceCapturePhase.IDLE -> {
            voiceActive = false
            expandedMicBtn.text = "🎤"
            expandedMicBg.setColor(Color.parseColor("#2A303D"))
            voiceStatusView.visibility = View.GONE
          }
          VoiceCapturePhase.PREPARING_MODEL -> {
            voiceActive = true
            expandedMicBtn.text = "■"
            expandedMicBg.setColor(Color.parseColor("#FF9F0A"))
            voiceStatusView.setTextColor(Color.parseColor("#FFD60A"))
            voiceStatusView.text = "در حال آماده‌سازی مدل صوتی آفلاین..."
            voiceStatusView.visibility = View.VISIBLE
          }
          VoiceCapturePhase.LISTENING -> {
            voiceActive = true
            expandedMicBtn.text = "■"
            expandedMicBg.setColor(Color.parseColor("#FF453A"))
            voiceStatusView.setTextColor(Color.parseColor("#FF6961"))
            voiceStatusView.text = "در حال گوش دادن... صحبت کنید و برای توقف ■ را بزنید"
            voiceStatusView.visibility = View.VISIBLE
          }
          VoiceCapturePhase.FINALIZING -> {
            voiceActive = true
            expandedMicBtn.text = "…"
            expandedMicBg.setColor(Color.parseColor("#0A84FF"))
            voiceStatusView.setTextColor(Color.parseColor("#64D2FF"))
            voiceStatusView.text = "در حال نهایی‌سازی متن..."
            voiceStatusView.visibility = View.VISIBLE
          }
        }
      }

      fun combineVoiceText(base: String, spoken: String): String {
        val cleanBase = base.trim()
        val cleanSpoken = spoken.trim()
        return when {
          cleanBase.isEmpty() -> cleanSpoken
          cleanSpoken.isEmpty() -> cleanBase
          else -> "$cleanBase $cleanSpoken"
        }
      }

      fun renderLiveVoiceText(base: String, update: TranscriptUpdate) {
        val cleanBase = base.trim()
        val spoken = update.fullText
        val prefixLen = if (cleanBase.isEmpty()) 0 else cleanBase.length + 1
        val merged =
          when {
            cleanBase.isEmpty() -> spoken
            spoken.isEmpty() -> cleanBase
            else -> "$cleanBase $spoken"
          }
        val draftStart = (prefixLen + update.stableLength).coerceIn(0, merged.length)
        if (draftStart < merged.length) {
          val styled = SpannableStringBuilder(merged)
          styled.setSpan(
            ForegroundColorSpan(Color.argb(135, 255, 255, 255)),
            draftStart,
            merged.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
          )
          noteInput.setText(styled)
        } else {
          noteInput.setText(merged)
        }
        noteInput.setSelection(merged.length)
      }

      fun toggleVoiceRecording() {
        if (voiceActive || TinyAsrEngine.isCurrentlyListening()) {
          TinyAsrEngine.stopListening()
          return
        }
        val imm = appContext.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(noteInput.windowToken, 0)
        baseTextBeforeVoice = noteInput.text?.toString().orEmpty()

        TinyAsrEngine.startListening(
          context = appContext,
          language = "fa",
          useForegroundService = true,
          listener =
            object : VoiceNoteListener {
              override fun onPhaseChanged(phase: VoiceCapturePhase) {
                updateMicUi(phase)
              }

              override fun onTranscript(update: TranscriptUpdate) {
                renderLiveVoiceText(baseTextBeforeVoice, update)
              }

              override fun onFinalText(text: String) {
                if (text.isNotBlank()) {
                  val merged = combineVoiceText(baseTextBeforeVoice, text)
                  noteInput.setText(merged)
                  noteInput.setSelection(merged.length)
                }
              }

              override fun onError(message: String) {
                updateMicUi(VoiceCapturePhase.IDLE)
                voiceStatusView.setTextColor(Color.parseColor("#FF6961"))
                voiceStatusView.text = message
                voiceStatusView.visibility = View.VISIBLE
              }
            },
        )
      }

      fun saveNoteAndClose() {
        TinyAsrEngine.cancelListening()
        val text = noteInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
          noteInput.error = "یادداشت خالی است"
          return
        }
        val imm = appContext.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(noteInput.windowToken, 0)

        if (!isPreview && transaction.id > 0L) {
          val app = appContext as? HesabApplication
          if (app != null) {
            ioScope.launch {
              app.repository.updateTransactionNote(transaction.id, text)
              QuickNoteNotifier.cancelTransactionNotification(appContext, transaction.id)
            }
          }
        }

        collapsedRow.visibility = View.GONE
        expandedContainer.visibility = View.GONE
        savedFeedbackView.text =
          if (isPreview) "تست ذخیره شد: «$text» ✓" else "یادداشت ذخیره شد ✓"
        savedFeedbackView.visibility = View.VISIBLE
        layoutParams.flags =
          WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        layoutParams.width = WindowManager.LayoutParams.WRAP_CONTENT
        runCatching { windowManager.updateViewLayout(rootWrapper, layoutParams) }

        mainHandler.postDelayed(
          {
            dismissAnimated(
              appContext,
              fallbackToNotification = false,
              transaction = transaction,
              isPreview = isPreview,
            )
          },
          SAVED_BANNER_MS,
        )
      }

      fun expandForInput(showKeyboard: Boolean = true) {
        if (isExpanded) return
        isExpanded = true
        cancelAutoDismiss()

        collapsedMicBtn.visibility = View.GONE
        noteChip.visibility = View.GONE
        expandedContainer.visibility = View.VISIBLE
        cardBackground.cornerRadius = dp(22).toFloat()

        layoutParams.flags =
          WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        layoutParams.softInputMode =
          if (showKeyboard) WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
          else WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        layoutParams.width = expandedWidth
        runCatching { windowManager.updateViewLayout(rootWrapper, layoutParams) }

        expandedContainer.alpha = 0f
        ObjectAnimator.ofFloat(expandedContainer, View.ALPHA, 0f, 1f).apply {
          duration = 180L
          start()
        }

        if (showKeyboard) {
          noteInput.requestFocus()
          mainHandler.postDelayed(
            {
              val imm = appContext.getSystemService(InputMethodManager::class.java)
              imm?.showSoftInput(noteInput, 0)
            },
            150L,
          )
        }
      }

      collapsedRow.setOnClickListener { expandForInput(showKeyboard = true) }
      noteChip.setOnClickListener { expandForInput(showKeyboard = true) }
      collapsedMicBtn.setOnClickListener {
        expandForInput(showKeyboard = false)
        toggleVoiceRecording()
      }
      expandedMicBtn.setOnClickListener { toggleVoiceRecording() }
      closeBtn.setOnClickListener {
        TinyAsrEngine.cancelListening()
        val imm = appContext.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(noteInput.windowToken, 0)
        dismissAnimated(
          appContext,
          fallbackToNotification = false,
          transaction = transaction,
          isPreview = isPreview,
        )
      }
      saveBtn.setOnClickListener { saveNoteAndClose() }
      noteInput.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_DONE) {
          saveNoteAndClose()
          true
        } else {
          false
        }
      }
      openFullBtn.setOnClickListener {
        val imm = appContext.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(noteInput.windowToken, 0)
        dismissImmediate(appContext)
        val openIntent =
          Intent(appContext, MainActivity::class.java).apply {
            flags =
              Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(QuickNoteNotifier.EXTRA_OPEN_TRANSACTION_ID, transaction.id)
          }
        appContext.startActivity(openIntent)
      }

      runCatching {
          windowManager.addView(rootWrapper, layoutParams)
          currentRoot = rootWrapper
          currentParams = layoutParams

          val startOffset = -dp(14).toFloat()
          card.translationY = startOffset
          card.scaleX = 0.92f
          card.scaleY = 0.92f
          card.alpha = 0f
          card.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()

          val dismissTask = Runnable {
            if (!isExpanded) {
              dismissAnimated(
                appContext,
                fallbackToNotification = !isPreview,
                transaction = transaction,
                isPreview = isPreview,
              )
            }
          }
          autoDismissRunnable = dismissTask
          mainHandler.postDelayed(dismissTask, AUTO_DISMISS_MS)
        }
        .onFailure {
          if (!isPreview && QuickNotePrefs.isScreenOffNotificationEnabled(appContext)) {
            QuickNoteNotifier.showTransactionNotification(appContext, transaction)
          }
        }
    }
  }

  private fun dismissAnimated(
    context: Context,
    fallbackToNotification: Boolean,
    transaction: TransactionEntity,
    isPreview: Boolean,
  ) {
    cancelAutoDismiss()
    val view = currentRoot ?: return
    view.animate()
      .alpha(0f)
      .translationY(-24f)
      .setDuration(180L)
      .setInterpolator(AccelerateInterpolator())
      .setListener(
        object : AnimatorListenerAdapter() {
          override fun onAnimationEnd(animation: Animator) {
            dismissImmediate(context)
            if (
              fallbackToNotification &&
                !isPreview &&
                QuickNotePrefs.isScreenOffNotificationEnabled(context)
            ) {
              QuickNoteNotifier.showTransactionNotification(context, transaction)
            }
          }
        }
      )
      .start()
  }

  fun dismissImmediate(context: Context) {
    TinyAsrEngine.cancelListening()
    cancelAutoDismiss()
    val view = currentRoot ?: return
    currentRoot = null
    currentParams = null
    val windowManager = context.applicationContext.getSystemService(WindowManager::class.java)
    runCatching { windowManager?.removeViewImmediate(view) }
  }

  private fun cancelAutoDismiss() {
    autoDismissRunnable?.let { mainHandler.removeCallbacks(it) }
    autoDismissRunnable = null
  }

  private fun computeTopSafeInsetPx(
    context: Context,
    windowManager: WindowManager,
    fallbackPx: Int,
  ): Int {
    val metricsTop =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching {
            val insets =
              windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
              )
            insets.top
          }
          .getOrDefault(0)
      } else {
        0
      }
    val statusBarResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
    val statusBarPx =
      if (statusBarResId > 0) context.resources.getDimensionPixelSize(statusBarResId) else 0
    return maxOf(metricsTop, statusBarPx, fallbackPx)
  }
}
