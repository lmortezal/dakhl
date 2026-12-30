package com.hesab.app.stt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class TinyAsrWord(
  val text: String,
  val join: Boolean = false,
)

/**
 * Snapshot of the live TinyASR transcript separating confirmed text (`[0, stableLength)`) from the
 * uncommitted streaming tail (`[stableLength, fullText.length)`), matching Telegram-Android's
 * `committed + open` vs `tail` distinction.
 */
data class TranscriptUpdate(
  val committed: String,
  val partial: String,
  val partialJoin: Boolean,
  val stablePartialLength: Int,
  val fullText: String,
  val stableLength: Int,
) {
  val hasUncommittedDraft: Boolean
    get() = stableLength < fullText.length
}

/**
 * Stateful accumulator for the JSON event stream emitted by `tinyasr_session_push` and
 * `tinyasr_session_finish`. Pure Kotlin (no Android dependencies) so it is unit-tested on JVM.
 */
class TinyAsrTranscriptAccumulator {
  private val committed = StringBuilder()
  private var partial: String = ""
  private var partialJoin: Boolean = false
  private var partialOpenLength: Int = 0

  fun applyEventsJson(json: String?): Boolean {
    if (json.isNullOrBlank() || json.length <= 2) return false
    val root =
      runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonArray ?: return false

    var changed = false
    for (item in root) {
      val obj = item as? JsonObject ?: continue
      when (obj["type"]?.jsonPrimitive?.contentOrNull) {
        "commit" -> {
          val words = parseWords(obj["words"])
          if (words.isNotEmpty()) {
            appendWords(committed, words)
            partial = ""
            partialJoin = false
            partialOpenLength = 0
            changed = true
          }
        }
        "replace" -> {
          val words = parseWords(obj["words"])
          committed.clear()
          appendWords(committed, words)
          partial = ""
          partialJoin = false
          partialOpenLength = 0
          changed = true
        }
        "partial" -> {
          val open = parseWords(obj["open"])
          val tail = parseWords(obj["tail"])
          val firstWord = open.firstOrNull() ?: tail.firstOrNull()
          partialJoin = firstWord?.join == true

          val sb = StringBuilder()
          appendWords(sb, open)
          partialOpenLength = sb.length
          appendWords(sb, tail)
          val nextPartial = sb.toString()
          if (nextPartial != partial || partialOpenLength > nextPartial.length) {
            partial = nextPartial
            partialOpenLength = partialOpenLength.coerceAtMost(partial.length)
            changed = true
          }
        }
      }
    }
    return changed
  }

  fun snapshot(stripTrailingEllipsis: Boolean = false): TranscriptUpdate {
    val c = committed.toString()
    val p =
      if (stripTrailingEllipsis) {
        partial.removeSuffix("...").removeSuffix("…").trimEnd()
      } else {
        partial
      }
    val stablePartial = partialOpenLength.coerceIn(0, p.length)
    val needsSpace =
      c.isNotEmpty() && p.isNotEmpty() && !partialJoin && !c.endsWith("\n") && !c.endsWith(" ")
    val full =
      when {
        c.isEmpty() -> p
        p.isEmpty() -> c
        needsSpace -> "$c $p"
        else -> "$c$p"
      }
    val stableLen =
      when {
        p.isEmpty() -> full.length
        c.isEmpty() -> stablePartial
        stablePartial == 0 -> c.length
        needsSpace -> (c.length + 1 + stablePartial).coerceAtMost(full.length)
        else -> (c.length + stablePartial).coerceAtMost(full.length)
      }
    return TranscriptUpdate(
      committed = c,
      partial = p,
      partialJoin = partialJoin,
      stablePartialLength = stablePartial,
      fullText = full,
      stableLength = stableLen,
    )
  }

  fun currentText(stripTrailingEllipsis: Boolean = false): String =
    snapshot(stripTrailingEllipsis).fullText

  fun reset() {
    committed.clear()
    partial = ""
    partialJoin = false
    partialOpenLength = 0
  }

  private fun parseWords(element: JsonElement?): List<TinyAsrWord> {
    val arr = runCatching { element?.jsonArray }.getOrNull() ?: return emptyList()
    val out = ArrayList<TinyAsrWord>(arr.size)
    for (entry in arr) {
      val obj = runCatching { entry.jsonObject }.getOrNull() ?: continue
      val text = obj["text"]?.jsonPrimitive?.contentOrNull ?: continue
      val join = obj["join"]?.jsonPrimitive?.booleanOrNull ?: false
      out.add(TinyAsrWord(text = text, join = join))
    }
    return out
  }

  companion object {
    fun appendWords(sb: StringBuilder, words: List<TinyAsrWord>) {
      for (w in words) {
        if (w.text.isEmpty()) continue
        if (sb.isNotEmpty() && !w.join && !sb.endsWith("\n") && !sb.endsWith(" ")) {
          sb.append(' ')
        }
        sb.append(w.text)
      }
    }
  }
}
