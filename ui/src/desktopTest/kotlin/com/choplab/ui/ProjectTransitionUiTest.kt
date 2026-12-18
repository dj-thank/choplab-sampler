@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
package com.choplab.ui

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.test.*

class ProjectTransitionUiTest {
    @Test fun modalOwnershipIsPerWindowAndSurvivesOutOfOrderDismissal() = runSceneTest {
        val first = EditorDialogs()
        val second = EditorDialogs()
        var editing by mutableStateOf(true)
        var prompt by mutableStateOf(true)
        val scene = ImageComposeScene(960, 640, coroutineContext = coroutineContext) {
            first.Host {
                if (editing) CEDialog({}, protectsEdits = true) {}
                if (prompt) CEAlertDialog(onDismissRequest = {}, confirmButton = {})
            }
            second.Host {}
        }
        try {
            scene.settle()
            assertTrue(first.open && first.protectsEdits)
            assertFalse(second.open || second.protectsEdits)
            editing = false; scene.settle()
            assertTrue(first.open)
            assertFalse(first.protectsEdits)
            prompt = false; scene.settle()
            assertFalse(first.open || first.protectsEdits)
        } finally { scene.close() }
    }

    @Test fun openConfirmationCarriesRevisionAndClosingStatusDoesNotOwnAnotherModalWindow() = runSceneTest {
        var state by mutableStateOf(ContinuousEditorFixture.state().copy(openProjectRevision = 9, documentRevision = 9))
        val actions = mutableListOf<ContinuousEditorAction>()
        val scene = ImageComposeScene(1440, 1024, density = Density(1f), coroutineContext = coroutineContext) {
            ContinuousEditor(state, actions::add, ContinuousEditorFixture::readout)
        }
        try {
            scene.settle()
            scene.click("ce-open-save"); assertEquals(ContinuousEditorAction.ConfirmOpenProject(true, 9), actions.last())
            scene.click("ce-open-discard"); assertEquals(ContinuousEditorAction.ConfirmOpenProject(false, 9), actions.last())
            state = state.copy(status = ContinuousStatus.SAVING); scene.settle()
            assertTrue(scene.tag("ce-open-save")!!.config.contains(SemanticsProperties.Disabled))
            assertTrue(scene.tag("ce-open-discard")!!.config.contains(SemanticsProperties.Disabled))
            assertFalse(scene.tag("ce-open-cancel")!!.config.contains(SemanticsProperties.Disabled))
            val saving = scene.tag("ce-open-hint")!!.config[SemanticsProperties.Text].single().text
            assertTrue("保存は続きます" in saving || "while the save finishes" in saving)
            state = state.copy(documentRevision = 10, status = null); scene.settle()
            assertTrue(scene.tag("ce-open-save")!!.config.contains(SemanticsProperties.Disabled))
            assertTrue(scene.tag("ce-open-discard")!!.config.contains(SemanticsProperties.Disabled))
            scene.click("ce-open-cancel"); assertEquals(ContinuousEditorAction.CancelOpenProject, actions.last())
            state = state.copy(openProjectRevision = null, closing = true); scene.settle()
            assertEquals(1, scene.semanticsOwners.size, "Closing status leaves native failure confirmation free to open")
            assertEquals(LiveRegionMode.Polite, scene.tag("ce-closing-project")!!.config[SemanticsProperties.LiveRegion])
            state = state.copy(closing = false); scene.settle()
            assertNull(scene.tag("ce-closing-project"))
        } finally { scene.close() }
    }
    @Test fun conflictKeepsTheSafeChoiceVisibleAndNamesTheFixInBothLanguages() = runSceneTest {
        val previous = Locale.getDefault()
        try {
            for (locale in listOf(Locale.JAPAN, Locale.US)) for ((w, h, scale) in listOf(
                Triple(1440, 1024, 1f), Triple(390, 844, 2f), Triple(844, 390, 2f),
            )) {
                Locale.setDefault(locale)
                val state = ContinuousEditorFixture.state().copy(openProjectRevision = 9, documentRevision = 9,
                    status = ContinuousStatus.SAVE_CONFLICT)
                val actions = mutableListOf<ContinuousEditorAction>()
                val scene = ImageComposeScene(w, h, Density(1f, scale), coroutineContext = coroutineContext) {
                    ContinuousEditor(state, actions::add)
                }
                try {
                    scene.settle()
                    val hint = assertNotNull(scene.tag("ce-open-hint"))
                    assertEquals(LiveRegionMode.Polite, hint.config[SemanticsProperties.LiveRegion])
                    assertContains(hint.config[SemanticsProperties.Text].single().text,
                        if (locale == Locale.JAPAN) "別の名前" else "another name")
                    val cancel = assertNotNull(scene.tag("ce-open-cancel"))
                    assertTrue(cancel.config[SemanticsProperties.Focused])
                    val bounds = cancel.boundsInWindow
                    assertTrue(bounds.top >= 0 && bounds.bottom <= h && bounds.height >= 48f, "$locale $w $bounds")
                    if (h >= 840) {
                        val save = assertNotNull(scene.tag("ce-open-save")).boundsInWindow
                        val discard = assertNotNull(scene.tag("ce-open-discard")).boundsInWindow
                        assertTrue(save.height >= 48 && discard.height >= 48, "$locale $w $save $discard")
                        assertTrue(save.bottom < discard.top && discard.bottom < bounds.top)
                    }
                    scene.click("ce-open-cancel")
                    assertEquals(listOf<ContinuousEditorAction>(ContinuousEditorAction.CancelOpenProject), actions)
                } finally { scene.close() }
            }
        } finally { Locale.setDefault(previous) }
    }
    private fun ImageComposeScene.tag(tag: String): SemanticsNode? {
        fun find(node: SemanticsNode): SemanticsNode? = if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        return semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }
    private suspend fun ImageComposeScene.settle() { repeat(8) { render().close(); delay(10) } }
    private suspend fun ImageComposeScene.click(tag: String) { assertNotNull(tag(tag)).config[SemanticsActions.OnClick].action!!.invoke(); settle() }
}
