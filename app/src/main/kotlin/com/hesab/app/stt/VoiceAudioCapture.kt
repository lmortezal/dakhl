package com.hesab.app.stt

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/**
 * Decoupled 16 kHz mono PCM16 LE microphone capture modeled after Telegram-Android's
 * `DictationAudio`. Captures 100 ms chunks on a dedicated audio thread into a bounded growing
 * buffer so inference stalls or first-time model loading never drop audio frames.
 */
internal class VoiceAudioCapture(
  private val maxDurationSeconds: Int = DEFAULT_MAX_DURATION_SEC,
) {
  private val lock = Object()
  private val maxBytes = SAMPLE_RATE * BYTES_PER_SAMPLE * maxDurationSeconds
  private var data = ByteArray(SAMPLE_RATE * BYTES_PER_SAMPLE * 4)
  private var size = 0
  private var stopped = false
  private var record: AudioRecord? = null
  private var reader: Thread? = null

  @SuppressLint("MissingPermission")
  fun start(): Boolean {
    val minBuf =
      AudioRecord.getMinBufferSize(
        SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    if (minBuf <= 0) return false

    val audioRecord =
      try {
        AudioRecord(
          MediaRecorder.AudioSource.VOICE_RECOGNITION,
          SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT,
          maxOf(minBuf, CHUNK_BYTES * 4),
        )
      } catch (t: Throwable) {
        Log.e(TAG, "AudioRecord creation failed", t)
        return false
      }

    if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
      audioRecord.release()
      return false
    }

    try {
      audioRecord.startRecording()
    } catch (t: Throwable) {
      Log.e(TAG, "AudioRecord.startRecording failed", t)
      audioRecord.release()
      return false
    }

    record = audioRecord
    val thread =
      Thread(
        {
          val buf = ByteArray(CHUNK_BYTES)
          while (!isStopped()) {
            val read = audioRecord.read(buf, 0, buf.size)
            if (read < 0) {
              Log.w(TAG, "AudioRecord.read returned $read")
              break
            }
            if (read == 0) continue
            if (!append(buf, read)) {
              // Max duration reached — stop capturing cleanly so consumer finalizes.
              synchronized(lock) {
                stopped = true
                lock.notifyAll()
              }
              break
            }
          }
        },
        "DakhlVoiceAudio",
      )
    reader = thread
    thread.start()
    return true
  }

  private fun append(buf: ByteArray, length: Int): Boolean {
    synchronized(lock) {
      if (stopped) return false
      val remaining = maxBytes - size
      if (remaining <= 0) return false
      val toCopy = minOf(length, remaining) and 1.inv()
      if (toCopy <= 0) return false
      if (size + toCopy > data.size) {
        val grown = minOf(maxBytes, maxOf(data.size * 2, size + toCopy))
        data = data.copyOf(grown)
      }
      System.arraycopy(buf, 0, data, size, toCopy)
      size += toCopy
      lock.notifyAll()
      return size < maxBytes
    }
  }

  fun size(): Int = synchronized(lock) { size }

  fun isStopped(): Boolean = synchronized(lock) { stopped }

  /** Blocks until at least 2 bytes beyond [fromPos] are available, capture stops, or [timeoutMs] elapses. */
  fun waitForDataOrStop(fromPos: Int, timeoutMs: Long) {
    synchronized(lock) {
      if (size - fromPos >= 2 || stopped) return
      try {
        lock.wait(timeoutMs)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
    }
  }

  fun copyRange(from: Int, to: Int): ByteArray =
    synchronized(lock) {
      val clampedFrom = from.coerceIn(0, size)
      val clampedTo = to.coerceIn(clampedFrom, size)
      data.copyOfRange(clampedFrom, clampedTo)
    }

  fun stop() {
    synchronized(lock) {
      stopped = true
      lock.notifyAll()
    }
    val audioRecord = record
    record = null
    val thread = reader
    reader = null
    if (audioRecord != null) {
      runCatching { audioRecord.stop() }
      runCatching { thread?.join(300L) }
      runCatching { audioRecord.release() }
    }
  }

  companion object {
    private const val TAG = "DakhlTinyASR"
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_SAMPLE = 2
    const val BYTES_PER_MS = SAMPLE_RATE * BYTES_PER_SAMPLE / 1000
    private const val CHUNK_BYTES = 3_200 // 100 ms of 16 kHz mono PCM16
    private const val DEFAULT_MAX_DURATION_SEC = 30
  }
}
