package com.hesab.app.stt

internal object TinyAsrNative {
  val isLoaded: Boolean =
    try {
      System.loadLibrary("tinyasr_jni")
      true
    } catch (_: UnsatisfiedLinkError) {
      false
    } catch (_: SecurityException) {
      false
    }

  external fun nativePinFast()

  external fun nativeVersion(): Int

  external fun nativeGetLastError(): String

  external fun nativeLoadFile(asrPath: String, vadPath: String): Long

  external fun nativeFree(modelsPtr: Long)

  external fun nativeListLanguages(modelsPtr: Long): Array<String>

  external fun nativeSessionNew(modelsPtr: Long, lang: String, beam: Int, lowCpu: Boolean): Long

  external fun nativeSessionSetContext(
    sessionPtr: Long,
    title: String?,
    desc: String?,
    caption: String?,
    score: Float,
  )

  external fun nativeSessionPushPcm16(
    sessionPtr: Long,
    pcm: ByteArray,
    offset: Int,
    length: Int,
  ): String?

  external fun nativeSessionFinish(sessionPtr: Long): String?

  external fun nativeSessionFree(sessionPtr: Long)
}
