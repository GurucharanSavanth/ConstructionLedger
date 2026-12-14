package com.constructioncost.nativeapp.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.domain.ExpenseInput
import com.constructioncost.nativeapp.domain.PaymentAllocationInput
import com.constructioncost.nativeapp.domain.PaymentInput
import com.constructioncost.nativeapp.domain.ProjectInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaymentCorrectionReplayTest {
    @Test fun replayedRefundAndReversalPostExactlyOnce() = runBlocking<Unit> {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("p", "House"))
            repository.saveExpense(ExpenseInput(id = "bill", projectId = "p", description = "Cement", amountPaise = 10_000, date = "2026-12-01"))
            repository.savePayment(PaymentInput(id = "cash", projectId = "p", amountPaise = 10_000, date = "2026-12-01",
                allocations = listOf(PaymentAllocationInput("bill", 10_000))))

            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.refundPayment("cash", 1_000, "Back-dated", "2026-11-30", "early-key") }
            }
            val refund = repository.refundPayment("cash", 2_500, "Returned bags", "2026-12-02", "refund-key")
            assertEquals(refund, repository.refundPayment("cash", 2_500, "Returned bags", "2026-12-02", "refund-key"))
            assertEquals(7_500L, repository.summary("p").first().paidPaise)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.refundPayment("cash", 1_000, "Returned bags", "2026-12-02", "refund-key") }
            }

            val reversal = repository.reversePayment("cash", "Wrong account", "2026-12-03", "reverse-key")
            assertEquals(reversal, repository.reversePayment("cash", "Wrong account", "2026-12-03", "reverse-key"))
            assertEquals(0L, repository.summary("p").first().paidPaise)
            assertEquals(3, repository.payments("p").first().size)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.reversePayment("cash", "Wrong account", "2026-12-03", "another-key") }
            }
        } finally { repository.close() }
    }
}
