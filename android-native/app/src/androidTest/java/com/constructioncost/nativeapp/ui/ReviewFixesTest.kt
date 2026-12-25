package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.AttachmentInfo
import com.constructioncost.nativeapp.domain.ProjectInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class ReviewFixesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compactDateHintMatchesAcceptedTypedFormat() {
        val value = mutableStateOf("")
        compose.setContent { WebTheme { DateField("From", value.value, { value.value = it }) } }
        compose.onNodeWithText("yyyy-MM-dd", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("From, year-month-day").performTextInput("2026-10-22")
        compose.runOnIdle { assertEquals(LocalDate.of(2026,10,22), LocalDate.parse(value.value)) }
    }

    @Test fun theTwoDateBoxesOfAFilterAreNamedApart() {
        compose.setContent { WebTheme { Column { DateField("From", "2026-10-01", {}); DateField("To", "2026-10-22", {}) } } }
        compose.onNode(hasSetTextAction() and hasContentDescription("From, year-month-day")).assertTextContains("2026-10-01")
        compose.onNode(hasSetTextAction() and hasContentDescription("To, year-month-day")).assertTextContains("2026-10-22")
    }

    @Test fun documentActivityAndCalendarUseTheSameLocalDay() = runBlocking {
        val repository = LedgerRepository.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repository.saveProject(ProjectInfo("date-project", "House"))
            val day = LocalDate.of(2026,10,22)
            listOf(LocalTime.of(0,30), LocalTime.of(23,30)).forEachIndexed { index, time ->
                repository.insertAttachment(AttachmentInfo("document-$index", "date-project", "Drawing $index", "text/plain", 1,
                    "a".repeat(64), "document-$index.bin", day.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()))
            }
            val events = repository.activity("date-project", fromDate=day.toString(), toDate=day.toString(), recordType="ATTACHMENT").first()
            assertEquals(2, events.size)
            assertEquals(setOf(day.toString()), events.map { it.date }.toSet())
            assertEquals(2, repository.calendarDayCounts("date-project", day.toString(), day.toString()).first().single().eventCount)
            assertEquals(0, repository.activity("date-project", fromDate=day.minusDays(1).toString(), toDate=day.minusDays(1).toString(), recordType="ATTACHMENT").first().size)
        } finally { repository.close() }
    }
}
