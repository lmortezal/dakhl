package com.hesab.app.stt

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream

enum class VoiceCapturePhase {
  IDLE,
  PREPARING_MODEL,
  LISTENING,
  FINALIZING,
}

interface VoiceNoteListener {
  fun onPhaseChanged(phase: VoiceCapturePhase)
  fun onTranscript(update: TranscriptUpdate)
  fun onFinalText(text: String)
  fun onError(message: String)
}

/**
 * 100% offline Persian/English speech-to-text engine powered by TelegramMessenger/TinyASR (en-fa).
 *
 * Follows Telegram-Android's `DictationAsr` / `DictationAudio` architecture:
 * - Dedicated `VoiceAudioCapture` thread buffers 16 kHz mono PCM16 LE independently of inference.
 * - Dedicated single-thread ASR worker pins itself to big/performance CPU cores via `nativePinFast`.
 * - Raw PCM16 bytes are pushed directly to JNI (`nativeSessionPushPcm16`) in bounded chunks.
 * - Supports clean `stopListening()` (drains all remaining captured audio + final beam=4 pass)
 *   vs `cancelListening()` (aborts promptly without emitting stale callbacks).
 */
object TinyAsrEngine {
  private const val TAG = "DakhlTinyASR"
  private const val MAX_PUSH_BYTES = 16_000 * 2 // 1 s of 16 kHz mono PCM16 per JNI push
  private const val WAIT_STEP_MS = 40L

  private const val ASSET_DIR = "tinyasr"
  private const val EXTRACTED_MODEL_NAME = "en-fa.tzf"
  private const val EXTRACTED_VAD_NAME = "silero_vad.onnx"
  private const val ASSET_MODEL = "$ASSET_DIR/$EXTRACTED_MODEL_NAME"
  private const val ASSET_VAD = "$ASSET_DIR/$EXTRACTED_VAD_NAME"

  private const val EXPENSE_BIAS_TERMS =
    "قهوه، کافه، اسنپ، اسنپ‌فود، دیجی‌کالا، سوپرمارکت، تاکسی، ناهار، شام، صبحانه، اینترنت، داروخانه، بنزین، نان، میوه، خرید، بلوبانک، ویپاد، قبض، اجاره"

  private val mainHandler = Handler(Looper.getMainLooper())
  private val asrExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "dakhl-tinyasr").apply { priority = Thread.NORM_PRIORITY + 1 }
  }

  @Volatile private var modelsPtr: Long = 0L
  @Volatile private var activeAudio: VoiceAudioCapture? = null

  private val isRecording = AtomicBoolean(false)
  private val stopping = AtomicBoolean(false)
  private val cancelled = AtomicBoolean(false)
  private val sessionGeneration = AtomicLong(0L)

  fun hasRecordAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED

  fun isCurrentlyListening(): Boolean = isRecording.get()

  /**
   * Begins capturing audio immediately on `VoiceAudioCapture` while the worker thread prepares
   * the model (if needed) and streams PCM16 into TinyASR.
   */
  fun startListening(
    context: Context,
    language: String = "fa",
    useForegroundService: Boolean = false,
    listener: VoiceNoteListener,
  ) {
    val appContext = context.applicationContext
    if (!TinyAsrNative.isLoaded) {
      postMain { listener.onError("موتور صوتی روی معماری این دستگاه پشتیبانی نمی‌شود.") }
      return
    }
    if (!hasRecordAudioPermission(appContext)) {
      postMain { listener.onError("مجوز میکروفون فعال نیست.") }
      return
    }
    if (!isRecording.compareAndSet(false, true)) {
      return
    }

    val gen = sessionGeneration.incrementAndGet()
    stopping.set(false)
    cancelled.set(false)

    if (useForegroundService) {
      VoiceCaptureForegroundService.start(appContext)
    }

    val capture = VoiceAudioCapture()
    if (!capture.start()) {
      if (useForegroundService) {
        VoiceCaptureForegroundService.stop(appContext)
      }
      isRecording.set(false)
      postMain { listener.onError("امکان دسترسی به میکروفون وجود ندارد.") }
      return
    }
    activeAudio = capture

    val needsWarmup = modelsPtr == 0L
    postMain {
      if (isCurrent(gen)) {
        listener.onPhaseChanged(
          if (needsWarmup) VoiceCapturePhase.PREPARING_MODEL else VoiceCapturePhase.LISTENING
        )
      }
    }

    asrExecutor.execute {
      var sessionPtr = 0L
      val t0 = SystemClock.elapsedRealtime()
      var busyMs = 0L
      var readPos = 0

      try {
        TinyAsrNative.nativePinFast()

        if (modelsPtr == 0L) {
          val loaded = ensureModelsLoadedLocked(appContext)
          if (loaded == 0L) {
            val nativeErr = TinyAsrNative.nativeGetLastError()
            Log.e(TAG, "Model load failed: $nativeErr")
            postIfCurrent(gen) {
              listener.onPhaseChanged(VoiceCapturePhase.IDLE)
              listener.onError("خطا در بارگذاری مدل صوتی آفلاین.")
            }
            return@execute
          }
          modelsPtr = loaded
        }

        if (cancelled.get()) return@execute

        val resolvedLang = resolveLanguage(modelsPtr, language)
        sessionPtr = TinyAsrNative.nativeSessionNew(modelsPtr, resolvedLang, 4, false)
        if (sessionPtr == 0L) {
          Log.e(TAG, "Session creation failed: ${TinyAsrNative.nativeGetLastError()}")
          postIfCurrent(gen) {
            listener.onPhaseChanged(VoiceCapturePhase.IDLE)
            listener.onError("خطا در شروع جلسه تشخیص گفتار.")
          }
          return@execute
        }

        TinyAsrNative.nativeSessionSetContext(
          sessionPtr = sessionPtr,
          title = EXPENSE_BIAS_TERMS,
          desc = null,
          caption = null,
          score = 1.2f,
        )

        if (needsWarmup && !stopping.get() && !cancelled.get()) {
          postIfCurrent(gen) { listener.onPhaseChanged(VoiceCapturePhase.LISTENING) }
        }

        val accumulator = TinyAsrTranscriptAccumulator()
        var lastSnapshot: TranscriptUpdate? = null

        while (!cancelled.get()) {
          // Read stop flag before buffer size so all bytes captured up to stop are drained.
          val stopNow = stopping.get() || capture.isStopped()
          val available = capture.size() - readPos
          if (available >= 2) {
            val chunkLen = minOf(MAX_PUSH_BYTES, available and 1.inv())
            val pcm = capture.copyRange(readPos, readPos + chunkLen)
            val p0 = SystemClock.elapsedRealtime()
            val eventsJson = TinyAsrNative.nativeSessionPushPcm16(sessionPtr, pcm, 0, pcm.size)
            busyMs += SystemClock.elapsedRealtime() - p0
            readPos += chunkLen

            if (accumulator.applyEventsJson(eventsJson)) {
              val snapshot = accumulator.snapshot()
              if (snapshot != lastSnapshot && snapshot.fullText.isNotEmpty()) {
                lastSnapshot = snapshot
                postIfCurrent(gen) { listener.onTranscript(snapshot) }
              }
            }
            continue
          }

          if (stopNow) {
            capture.stop()
            postIfCurrent(gen) { listener.onPhaseChanged(VoiceCapturePhase.FINALIZING) }
            val p0 = SystemClock.elapsedRealtime()
            val finalEvents = TinyAsrNative.nativeSessionFinish(sessionPtr)
            busyMs += SystemClock.elapsedRealtime() - p0
            accumulator.applyEventsJson(finalEvents)
            val finalText = accumulator.currentText(stripTrailingEllipsis = true)

            val audioMs = readPos / VoiceAudioCapture.BYTES_PER_MS
            Log.d(
              TAG,
              "tinyasr finished: ${audioMs}ms audio, ${busyMs}ms busy, ${SystemClock.elapsedRealtime() - t0}ms total",
            )
            postIfCurrent(gen) {
              listener.onPhaseChanged(VoiceCapturePhase.IDLE)
              listener.onFinalText(finalText)
            }
            break
          }

          capture.waitForDataOrStop(readPos, WAIT_STEP_MS)
        }
      } catch (t: Throwable) {
        Log.e(TAG, "TinyASR voice capture error", t)
        postIfCurrent(gen) {
          listener.onPhaseChanged(VoiceCapturePhase.IDLE)
          listener.onError("خطا در پردازش صدا.")
        }
      } finally {
        capture.stop()
        if (activeAudio === capture) {
          activeAudio = null
        }
        if (sessionPtr != 0L) {
          TinyAsrNative.nativeSessionFree(sessionPtr)
        }
        if (useForegroundService) {
          VoiceCaptureForegroundService.stop(appContext)
        }
        isRecording.set(false)
        stopping.set(false)
      }
    }
  }

  /** Stops microphone capture and lets the worker drain remaining audio + finish beam=4 decoding. */
  fun stopListening() {
    stopping.set(true)
    activeAudio?.stop()
  }

  /** Immediately cancels capture and inference without emitting final text callbacks. */
  fun cancelListening() {
    cancelled.set(true)
    stopping.set(true)
    sessionGeneration.incrementAndGet()
    activeAudio?.stop()
  }

  /** Pre-extracts and pre-loads the model on the pinned worker thread so the first mic tap is instant. */
  fun warmUpAsync(context: Context) {
    val appContext = context.applicationContext
    if (!TinyAsrNative.isLoaded || modelsPtr != 0L) return
    asrExecutor.execute {
      TinyAsrNative.nativePinFast()
      if (modelsPtr == 0L) {
        val loaded = ensureModelsLoadedLocked(appContext)
        if (loaded != 0L) {
          modelsPtr = loaded
        }
      }
    }
  }

  private fun isCurrent(gen: Long): Boolean = !cancelled.get() && sessionGeneration.get() == gen

  private fun postIfCurrent(gen: Long, block: () -> Unit) {
    mainHandler.post {
      if (isCurrent(gen)) {
        block()
      }
    }
  }

  private fun postMain(block: () -> Unit) {
    mainHandler.post(block)
  }

  private fun ensureModelsLoadedLocked(context: Context): Long {
    val modelDir = File(context.filesDir, ASSET_DIR).apply { mkdirs() }
    val modelFile = File(modelDir, EXTRACTED_MODEL_NAME)
    val vadFile = File(modelDir, EXTRACTED_VAD_NAME)

    if (!extractAssetIfNeeded(context, ASSET_MODEL, modelFile)) return 0L
    if (!extractAssetIfNeeded(context, ASSET_VAD, vadFile)) return 0L

    return TinyAsrNative.nativeLoadFile(modelFile.absolutePath, vadFile.absolutePath)
  }

  private fun extractAssetIfNeeded(context: Context, assetPath: String, outFile: File): Boolean {
    if (outFile.exists() && outFile.length() > 100_000L) return true
    val tempFile = File(outFile.parentFile, "${outFile.name}.tmp")
    return runCatching {
        val rawStream = runCatching { context.assets.open(assetPath) }.getOrNull()
        if (rawStream != null) {
          rawStream.use { input ->
            FileOutputStream(tempFile).use { out ->
              input.copyTo(out, bufferSize = 65_536)
            }
          }
        } else {
          context.assets.open("$assetPath.gz").use { gzRaw ->
            GZIPInputStream(gzRaw, 65_536).use { gz ->
              FileOutputStream(tempFile).use { out ->
                gz.copyTo(out, bufferSize = 65_536)
              }
            }
          }
        }
        if (outFile.exists()) outFile.delete()
        check(tempFile.renameTo(outFile)) { "Failed renaming ${tempFile.name}" }
        true
      }
      .onFailure {
        Log.e(TAG, "Failed extracting $assetPath", it)
        tempFile.delete()
      }
      .getOrDefault(false)
  }

  private fun resolveLanguage(modelsPtr: Long, preferred: String): String {
    val langs = TinyAsrNative.nativeListLanguages(modelsPtr)
    return langs.firstOrNull { it.equals(preferred, ignoreCase = true) }
      ?: langs.firstOrNull { it.startsWith(preferred, ignoreCase = true) }
      ?: langs.firstOrNull()
      ?: preferred
  }
}
