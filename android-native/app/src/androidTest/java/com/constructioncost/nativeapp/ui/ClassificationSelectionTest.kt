package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClassificationSelectionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun expensePickerSelectionsSurviveDraftRecreationAndPosting() = selections("Direct cost")
    @Test fun plannedPickerSelectionsSurviveDraftRecreationAndPosting() = selections("Plan")

    @Test fun stageNamesBrowseWithoutSearchAndLeavesAcceptTheirFirstChild() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        val preferences = TestPreferences()
        val models = ViewModelStore()
        try {
            runBlocking {
                repository.ensureDefaultProject()
                repository.saveClassification(ClassificationInfo("pool", "default-project", "Pool equipment", "COST_HEAD"))
                repository.saveClassification(ClassificationInfo("foundation", "default-project", "Foundation", "STAGE"))
            }
            val draft = EntryDraft.fresh("default-project", "Direct cost")
            val model = LedgerViewModel(context, repository, SavedStateHandle(mapOf("project" to "default-project", "draft" to draft.json())), preferences.store)
            models.put("model", model)
            var work by mutableStateOf("")
            var loaded by mutableStateOf(emptyList<String>())
            compose.setContent {
                val state by model.state.collectAsState()
                val classes by repository.classifications("default-project").collectAsState(emptyList())
                SideEffect { loaded = classes.map { it.id } }
                val stages = classes.filter { it.kind == "STAGE" }
                Column {
                    ClassificationChoice(model, "default-project", "Related work", stages.firstOrNull { it.name == work }?.id ?: work,
                        stages.map { it.id to it.name }, classes, "STAGE", nested = false,
                        choose = { id -> work = stages.firstOrNull { it.id == id }?.name.orEmpty() }, onCreated = { work = it.name })
                    ClassificationChoice(model, "default-project", "COST", state.draft.get("COST"),
                        classes.filter { kindDimension(it.kind) == "COST" }.map { it.id to it.name }, classes, "COST_HEAD",
                        choose = { model.field("COST", it) })
                }
            }
            compose.waitUntil(10_000) { model.state.value.ready && loaded.containsAll(listOf("pool", "foundation")) }
            compose.onNodeWithContentDescription("Related work: None").performClick()
            compose.onNodeWithText("Foundation").performClick()
            compose.waitUntil(10_000) { work == "Foundation" }
            compose.onNodeWithContentDescription("COST: None").performClick()
            compose.onNodeWithContentDescription("Open Pool equipment").performClick()
            compose.onNodeWithText("Create category…").performClick()
            compose.onNodeWithText("Category name").performTextInput("Pumps")
            compose.waitForIdle()
            compose.onNodeWithText("Create and select").performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(10_000) { !model.state.value.saving && (model.state.value.draft.get("COST").isNotBlank() || model.state.value.actionError != null) }
            assertEquals(null, model.state.value.actionError)
            val created = runBlocking { repository.classifications("default-project").first() }.single { it.id == model.state.value.draft.get("COST") }
            assertEquals("Pumps", created.name)
            assertEquals("COST_SUBHEAD", created.kind)
            assertEquals("pool", created.parentId)
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { models.clear() }
            preferences.close()
            repository.close()
        }
    }

    /** The sheet focuses its field and the keyboard resizes it: a touch sent mid-resize can land on the scrim and dismiss it, so submit with the Done key. */
    private fun submitName() {
        compose.waitForIdle()
        compose.onNodeWithText("Category name").performImeAction()
    }

    private fun selections(kind: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LedgerRepository.inMemory(context)
        val preferences = TestPreferences()
        val models = ViewModelStore()
        try {
            runBlocking {
                repository.ensureDefaultProject()
                repository.saveClassification(ClassificationInfo("existing-cost", "default-project", "Existing cost", "COST_HEAD"))
            }
            val draft = EntryDraft.fresh("default-project", kind).with("description", "Picker regression")
                .with("amount", "50")
            val handle = SavedStateHandle(mapOf("project" to "default-project", "draft" to draft.json()))
            var model by mutableStateOf(LedgerViewModel(context, repository, handle, preferences.store))
            models.put("original", model)
            var loaded by mutableStateOf(emptyList<String>())
            compose.setContent {
                val state by model.state.collectAsState()
                val classes by repository.classifications("default-project").collectAsState(emptyList())
                SideEffect { loaded = classes.map { it.id } }
                Column {
                    listOf("COST" to "COST_HEAD", "WORK" to "STAGE", "PLACE" to "PLACE").forEach { (dimension, categoryKind) ->
                        ClassificationChoice(model, "default-project", dimension, state.draft.get(dimension),
                            classes.filter { it.kind == categoryKind }.map { it.id to it.name }, classes, categoryKind,
                            choose = { model.field(dimension, it); model.field("classesChanged", "true") })
                    }
                }
            }
            compose.waitUntil(10_000) { model.state.value.ready && "existing-cost" in loaded }
            val selected = mutableMapOf<String, String>()
            listOf("COST", "WORK", "PLACE").forEach { dimension ->
                compose.onNodeWithContentDescription("$dimension: None").performClick()
                compose.onNodeWithText("Create category…").performClick()
                if (dimension == "COST") {
                    compose.onNodeWithText("Category name").performTextInput("existing  COST ")
                    submitName()
                    // The duplicate is caught before any write and the existing category is offered instead.
                    compose.onNodeWithText("Select existing “Existing cost”").assertExists()
                    assertEquals(null, model.state.value.actionError)
                    assertEquals("", model.state.value.draft.get("COST"))
                    compose.onNodeWithText("Category name").assertTextContains("existing  COST", substring = true)
                    compose.onNodeWithText("Category name").performTextReplacement("")
                }
                compose.onNodeWithText("Category name").performTextInput("New $dimension")
                submitName()
                compose.waitUntil(10_000) { !model.state.value.saving && (model.state.value.draft.get(dimension).isNotBlank() || model.state.value.actionError != null) }
                assertEquals(null, model.state.value.actionError)
                selected[dimension] = model.state.value.draft.get(dimension)
                // The sheet and its keyboard are gone before the next touch.
                compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("$dimension: New $dimension").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText("Category name").fetchSemanticsNodes().isEmpty() }
                compose.waitForIdle()
            }
            runBlocking { withTimeout(10_000) { preferences.store.data.first { it.asMap().values.any { value ->
                value is String && value.contains(selected.getValue("PLACE"))
            } } } }
            compose.runOnIdle {
                models.clear()
                model = LedgerViewModel(context, repository, SavedStateHandle(), preferences.store)
                models.put("recreated", model)
            }
            compose.waitUntil(10_000) { model.state.value.ready }
            selected.forEach { (dimension, id) -> assertEquals(id, model.state.value.draft.get(dimension)) }
            compose.runOnIdle { model.saveDraft {} }
            compose.waitUntil(10_000) { !model.state.value.saving }
            assertEquals(null, model.state.value.actionError)
            if (kind == "Plan") {
                val saved = runBlocking { repository.plannedClassifications("INSTALMENT", draft.id) }
                assertEquals(selected.values.toSet(), saved.toSet())
                assertEquals(5_000L, runBlocking { repository.instalments("default-project").first().single().amountPaise })
            } else {
                val saved = runBlocking { repository.expense(draft.id)!! }
                assertEquals(5_000L, saved.amountPaise)
                assertEquals(selected.values.toSet(), saved.classifications.map { it.classificationId }.toSet())
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { models.clear() }
            preferences.close()
            repository.close()
        }
    }
}
