@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
package com.choplab.desktop.next

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.choplab.ui.resources.*
import java.awt.Insets
import java.awt.Rectangle
import java.nio.file.Files
import java.util.Locale
import javax.swing.JButton
import javax.swing.JPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.stringResource
import kotlin.test.*

class NextDisplaySettingsTest {
    @Test fun initialWindowFitsOneScreenAndKeepsUserChangesOnRecomposition() = runBlocking {
        for ((screen, insets, expected) in listOf(
            Triple(Rectangle(0, 0, 1440, 1024), Insets(0, 0, 0, 0), DpSize(1440.dp, 1024.dp)),
            Triple(Rectangle(0, 0, 1280, 800), Insets(24, 0, 72, 0), DpSize(1280.dp, 704.dp)),
            Triple(Rectangle(-1366, 0, 1366, 768), Insets(24, 72, 0, 0), DpSize(1294.dp, 744.dp)),
            Triple(Rectangle(1920, 0, 2560, 1440), Insets(32, 0, 0, 64), DpSize(1440.dp, 1024.dp)),
        )) {
            val workArea = mutableStateOf(nextWorkArea(screen, insets))
            assertEquals(screen.x + insets.left, workArea.value.x)
            assertEquals(screen.y + insets.top, workArea.value.y)
            lateinit var state: WindowState
            withEditorScene(120, 80, Density(2f), cleanup = {}, content = {
                val current = rememberNextWindowState(workArea.value)
                SideEffect { state = current }
            }) { scene ->
                scene.render(System.nanoTime()).close()
                assertEquals(expected, state.size)
                assertEquals(WindowPosition(Alignment.Center), state.position)
                state.size = DpSize(920.dp, 650.dp)
                state.position = WindowPosition(80.dp, 40.dp)
                workArea.value = Rectangle(0, 0, 1200, 720)
                scene.render(System.nanoTime()).close()
                assertEquals(DpSize(920.dp, 650.dp), state.size)
                assertEquals(WindowPosition(80.dp, 40.dp), state.position)
            }
        }
    }

    @Test fun sceneFailureKeepsTheFirstErrorAndClosesTheFixtureOffTheEventThread() = runBlocking {
        var releases = 0
        var closedOnEventThread = true
        val error = assertFailsWith<AssertionError> {
            withEditorScene<Unit>(
                120, 80,
                cleanup = {
                    releases++
                    closedOnEventThread = javax.swing.SwingUtilities.isEventDispatchThread()
                    error("fixture")
                },
                content = { Text("Editor") },
            ) { scene ->
                check(javax.swing.SwingUtilities.isEventDispatchThread())
                scene.render(System.nanoTime()).close()
                throw AssertionError("scene")
            }
        }
        assertEquals("scene", error.message)
        assertEquals(1, releases)
        assertFalse(closedOnEventThread)
        assertEquals("fixture", error.suppressed.single().message)
    }

    @Test fun scaleAppliesWithoutLosingDraftsAndLanguageStartsAfterReopening() = runBlocking {
        val original = Locale.getDefault()
        val directory = Files.createTempDirectory("display-settings-test-")
        val file = directory.resolve("display.properties")
        val settings = NextDisplaySettings(file, Locale.JAPANESE)
        var scale = 0f
        var mounted = 0
        withEditorScene(
            500, 100,
            cleanup = { try { settings.close() } finally { Locale.setDefault(original) } },
            content = {
                NextDisplayEnvironment {
                    remember { mounted++ }
                    val current = LocalDensity.current.fontScale
                    SideEffect { scale = current }
                    Text(stringResource(Res.string.ce_stop_all))
                }
            },
        ) { scene ->
            fun texts(): List<String> {
                fun read(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::read)
                return scene.semanticsOwners.flatMap { read(it.unmergedRootSemanticsNode) }
            }
            suspend fun settle() { repeat(8) { scene.render(System.nanoTime()).close(); delay(10) } }
            settle(); assertTrue("全停止" in texts()); assertEquals(1f, scale)
            assertTrue(settings.change(NextDisplayPreferences(NextDisplayLanguage.ENGLISH, 2f)))
            settle(); assertTrue("全停止" in texts()); assertEquals(2f, scale)
            assertEquals(settings.preferences.value, NextDisplaySettings.read(file))
            assertTrue(settings.change(NextDisplayPreferences(NextDisplayLanguage.JAPANESE, 1.3f)))
            settle(); assertTrue("全停止" in texts()); assertEquals(1.3f, scale)
            assertTrue(settings.change(NextDisplayPreferences(NextDisplayLanguage.SYSTEM, 1f)))
            settle(); assertTrue("全停止" in texts()); assertEquals(1f, scale)
            assertEquals(setOf("version=1", "language=system", "scale=1.0"), Files.readAllLines(file).toSet())
            assertTrue(settings.change(NextDisplayPreferences(NextDisplayLanguage.ENGLISH, 2f)))
            settle(); assertTrue("全停止" in texts()); assertEquals(2f, scale)
            assertEquals(1, mounted, "Language changes must preserve the editor and its pending inputs")
        }
        val reopened = NextDisplaySettings(file, Locale.JAPANESE)
        withEditorScene(
            500, 100,
            cleanup = {
                try { reopened.close() } finally {
                    Locale.setDefault(original)
                    directory.toFile().deleteRecursively()
                }
            },
            content = {
                NextDisplayEnvironment {
                    val current = LocalDensity.current.fontScale
                    SideEffect { scale = current }
                    Text(stringResource(Res.string.ce_stop_all))
                }
            },
        ) { nextScene ->
            repeat(8) { nextScene.render(System.nanoTime()).close(); delay(10) }
            fun read(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::read)
            assertTrue("Stop all" in nextScene.semanticsOwners.flatMap { read(it.unmergedRootSemanticsNode) })
            assertEquals(2f, scale)
        }
    }

    @Test fun corruptPreferencesArePreservedAndFailedWritesKeepCurrentDisplay() = runBlocking {
        val original = Locale.getDefault()
        val directory = Files.createTempDirectory("display-settings-bad-")
        val file = directory.resolve("display.properties")
        Files.writeString(file, "invalid")
        try {
            NextDisplaySettings(file).use { settings ->
                assertTrue(settings.problem.value)
                assertEquals(NextDisplayPreferences(), settings.preferences.value)
                assertEquals("invalid", Files.readString(file))
            }
            val blocker = directory.resolve("not-directory"); Files.writeString(blocker, "keep")
            NextDisplaySettings(blocker.resolve("display.properties")).use { settings ->
                assertFalse(settings.change(NextDisplayPreferences(NextDisplayLanguage.ENGLISH, 2f)))
                assertEquals(NextDisplayPreferences(), settings.preferences.value)
                assertEquals("keep", Files.readString(blocker))
            }
        } finally { Locale.setDefault(original); directory.toFile().deleteRecursively() }
    }

    @Test fun swingTypographyScalesOwnedControlsAndReservesTheirText() {
        val button = JButton("閉じる (Escape)")
        val untouched = JButton("outside")
        val previous = button.font.size2D
        val other = untouched.font.size2D
        val panel = JPanel().apply { add(button) }
        applyNextDialogTypography(panel, 2f)
        assertEquals(previous * 2, button.font.size2D)
        assertEquals(other, untouched.font.size2D)
        assertTrue(button.preferredSize.width >= button.getFontMetrics(button.font).stringWidth(button.text) + 32)
        assertTrue(button.preferredSize.height >= 48)
    }
}
