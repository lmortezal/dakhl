package com.hesab.app.quicknote

import com.hesab.app.data.InMemoryHesabDao
import com.hesab.app.data.RoomHesabRepository
import com.hesab.app.data.model.TransactionType
import com.hesab.app.sms.ParsedBankSms
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickNoteLogicTest {

  @Test
  fun schedulesTodayAt2100WhenCurrentTimeIsBefore2100() {
    val tehran = ZoneId.of("Asia/Tehran")
    val now = ZonedDateTime.of(2026, 12, 30, 14, 30, 0, 0, tehran)
    val trigger = NightlyReminderScheduler.nextReminderTriggerMillis(now.toInstant().toEpochMilli(), tehran)
    val expected = ZonedDateTime.of(2026, 12, 30, 21, 0, 0, 0, tehran).toInstant().toEpochMilli()
    assertEquals(expected, trigger)
  }

  @Test
  fun schedulesTomorrowAt2100WhenCurrentTimeIsAtOrAfter2100() {
    val tehran = ZoneId.of("Asia/Tehran")
    val at2100 = ZonedDateTime.of(2026, 12, 30, 21, 0, 0, 0, tehran)
    val triggerAt2100 =
      NightlyReminderScheduler.nextReminderTriggerMillis(at2100.toInstant().toEpochMilli(), tehran)
    val expectedTomorrow =
      ZonedDateTime.of(2026, 12, 31, 21, 0, 0, 0, tehran).toInstant().toEpochMilli()
    assertEquals(expectedTomorrow, triggerAt2100)

    val after2100 = ZonedDateTime.of(2026, 12, 30, 22, 15, 0, 0, tehran)
    val triggerAfter =
      NightlyReminderScheduler.nextReminderTriggerMillis(after2100.toInstant().toEpochMilli(), tehran)
    assertEquals(expectedTomorrow, triggerAfter)
  }

  @Test
  fun tracksUnnotedTransactionsAndClearsThemOnceUserAddsNote() = runTest {
    val dao = InMemoryHesabDao()
    val repo = RoomHesabRepository(dao)
    val epochDay = 20_817L

    val parsed =
      ParsedBankSms(
        amountRial = 1_250_000L,
        type = TransactionType.EXPENSE,
        suggestedCategoryName = "خرید",
        note = "بلوبانک • پیامک خودکار",
        epochDay = epochDay,
        smsHash = "quick-note-hash-1",
        bankName = "بلوبانک",
        timestampMillis = 1_798_600_000_000L,
      )

    val saved = repo.saveParsedSmsTransactionAndGetEntity(parsed)
    assertNotNull(saved)
    val txId = saved!!.id

    // Auto-generated note should be considered unnoted for the 9 PM reminder
    val unnotedBefore = repo.getUnnotedTransactionsForDay(epochDay)
    assertEquals(1, unnotedBefore.size)
    assertEquals(txId, unnotedBefore.first().id)

    // Blank note updates should be rejected
    assertFalse(repo.updateTransactionNote(txId, "   "))
    assertEquals(1, repo.getUnnotedTransactionsForDay(epochDay).size)

    // Saving a user note removes it from the unnoted list
    assertTrue(repo.updateTransactionNote(txId, "قهوه و شیرینی"))
    val unnotedAfter = repo.getUnnotedTransactionsForDay(epochDay)
    assertTrue(unnotedAfter.isEmpty())
    assertEquals("قهوه و شیرینی", dao.getTransactionById(txId)?.note)
  }
}
