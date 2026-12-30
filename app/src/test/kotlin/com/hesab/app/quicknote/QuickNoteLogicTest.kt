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
import org.junit.Assert.assertNull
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
  fun keepsOverdueReminderFromTodayInsteadOfSkippingToTomorrow() {
    val tehran = ZoneId.of("Asia/Tehran")
    val scheduled = ZonedDateTime.of(2026, 12, 30, 21, 0, 0, 0, tehran)
    val scheduledMillis = scheduled.toInstant().toEpochMilli()

    val processStart = scheduled.plusMinutes(3).toInstant().toEpochMilli()
    assertEquals(
      scheduledMillis,
      NightlyReminderScheduler.resolveTriggerMillis(processStart, scheduledMillis, tehran),
    )
  }

  @Test
  fun schedulesNextReminderWhenNothingIsOverdueToday() {
    val tehran = ZoneId.of("Asia/Tehran")
    val today2100 = ZonedDateTime.of(2026, 12, 30, 21, 0, 0, 0, tehran)
    val tomorrow2100 = today2100.plusDays(1).toInstant().toEpochMilli()
    val lateEvening = today2100.plusHours(1).toInstant().toEpochMilli()
    val morning = today2100.minusHours(12).toInstant().toEpochMilli()

    // Nothing recorded yet, e.g. the first start after installing or updating
    assertEquals(
      tomorrow2100,
      NightlyReminderScheduler.resolveTriggerMillis(lateEvening, null, tehran),
    )
    // Today's reminder already ran, so tomorrow's is on record
    assertEquals(
      tomorrow2100,
      NightlyReminderScheduler.resolveTriggerMillis(lateEvening, tomorrow2100, tehran),
    )
    // Yesterday's reminder was missed, e.g. the phone was off overnight
    assertEquals(
      today2100.toInstant().toEpochMilli(),
      NightlyReminderScheduler.resolveTriggerMillis(
        morning,
        today2100.minusDays(1).toInstant().toEpochMilli(),
        tehran,
      ),
    )
  }

  @Test
  fun queuesNewTransactionOnlyBehindRealNoteInProgress() {
    assertTrue(
      shouldQueueBehindOpenPill(
        openIsExpanded = true,
        openIsPreview = false,
      )
    )
    assertFalse(
      shouldQueueBehindOpenPill(
        openIsExpanded = false,
        openIsPreview = false,
      )
    )
    assertFalse(
      shouldQueueBehindOpenPill(
        openIsExpanded = true,
        openIsPreview = true,
      )
    )
  }

  @Test
  fun loadsTransactionByIdRegardlessOfMonth() = runTest {
    val repo = RoomHesabRepository(InMemoryHesabDao())
    val saved =
      repo.saveParsedSmsTransactionAndGetEntity(
        ParsedBankSms(
          amountRial = 900_000L,
          type = TransactionType.EXPENSE,
          suggestedCategoryName = "خرید",
          note = "ملت • پیامک خودکار",
          epochDay = 20_500L,
          smsHash = "open-by-id-hash",
          bankName = "ملت",
          timestampMillis = 1_771_200_000_000L,
        )
      )!!

    val loaded = repo.getTransactionWithCategory(saved.id)
    assertEquals(saved, loaded?.transaction)
    assertEquals(saved.categoryId, loaded?.category?.id)
    assertNull(repo.getTransactionWithCategory(saved.id + 1))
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
