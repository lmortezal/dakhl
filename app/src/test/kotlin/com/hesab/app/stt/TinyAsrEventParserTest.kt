package com.hesab.app.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrEventParserTest {

  @Test
  fun distinguishesCommittedOpenAndStreamingTailDraft() {
    val acc = TinyAsrTranscriptAccumulator()

    val partial1 =
      """[{"type":"partial","open":[{"text":"قهوه","start":0.1,"end":0.4}],"tail":[{"text":"با...","start":0.4,"end":0.6}]}]"""
    assertTrue(acc.applyEventsJson(partial1))
    val snap1 = acc.snapshot()
    assertEquals("", snap1.committed)
    assertEquals("قهوه با...", snap1.fullText)
    assertEquals("قهوه".length, snap1.stableLength)
    assertTrue(snap1.hasUncommittedDraft)

    val commit1 =
      """[{"type":"commit","words":[{"text":"قهوه","start":0.1,"end":0.4},{"text":"با","start":0.4,"end":0.6},{"text":"علی","start":0.6,"end":0.9},{"text":"،","start":0.9,"end":0.95,"join":true}]}]"""
    assertTrue(acc.applyEventsJson(commit1))
    val snap2 = acc.snapshot()
    assertEquals("قهوه با علی،", snap2.committed)
    assertEquals("قهوه با علی،", snap2.fullText)
    assertEquals(snap2.fullText.length, snap2.stableLength)
    assertFalse(snap2.hasUncommittedDraft)

    val partial2 =
      """[{"type":"partial","open":[{"text":"کافه","start":1.0,"end":1.3}],"tail":[{"text":"لامیز...","start":1.3,"end":1.6}]}]"""
    assertTrue(acc.applyEventsJson(partial2))
    val snap3 = acc.snapshot()
    assertEquals("قهوه با علی، کافه لامیز...", snap3.fullText)
    assertEquals("قهوه با علی، کافه".length, snap3.stableLength)
    assertTrue(snap3.hasUncommittedDraft)

    assertEquals("قهوه با علی، کافه لامیز", acc.currentText(stripTrailingEllipsis = true))
  }

  @Test
  fun respectsFirstJoinsBetweenCommittedAndPartial() {
    val acc = TinyAsrTranscriptAccumulator()
    acc.applyEventsJson("""[{"type":"commit","words":[{"text":"خرید"}]}]""")
    acc.applyEventsJson("""[{"type":"partial","open":[],"tail":[{"text":"،","join":true},{"text":"تاکسی"}]}]""")

    val snap = acc.snapshot()
    assertTrue(snap.partialJoin)
    assertEquals("خرید، تاکسی", snap.fullText)
    assertEquals("خرید".length, snap.stableLength)
  }

  @Test
  fun handlesReplaceEventAndMixedPersianEnglish() {
    val acc = TinyAsrTranscriptAccumulator()
    acc.applyEventsJson("""[{"type":"commit","words":[{"text":"اشتراک"}]}]""")
    acc.applyEventsJson(
      """[{"type":"replace","words":[{"text":"اشتراک"},{"text":"ChatGPT"},{"text":".","join":true}]}]"""
    )
    val snap = acc.snapshot()
    assertEquals("اشتراک ChatGPT.", snap.fullText)
    assertEquals(snap.fullText.length, snap.stableLength)
    assertFalse(snap.hasUncommittedDraft)
  }
}
