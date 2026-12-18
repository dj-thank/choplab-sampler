@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
package com.choplab.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.choplab.core.DocumentState
import com.choplab.core.model.*
import com.choplab.core.chop.*
import com.choplab.ui.chop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.*

class AccessibilityFollowupTest {
    @Test fun freshProjectHasLocalizedBanksAndEmptyPadsWithoutMaskingCustomNames() = runSceneTest {
        // Use persisted defaults. The screenshot fixture uses blank names, while real projects use A, B, PAD 1, etc.
        val project = Project()
        val banks = project.banks.map { ContinuousBank(it.id, it.name, it.color, it.role) }
        val pads = project.pads.map { ContinuousPad(it.id, it.name) }
        val previous = Locale.getDefault()
        try {
            for (locale in listOf(Locale.JAPAN, Locale.US)) {
                Locale.setDefault(locale)
                val ja = locale == Locale.JAPAN
                val melody = if (ja) "メロディ" else "Melody"
                val drums = if (ja) "ドラム" else "Drums"
                val empty = if (ja) "空" else "Empty"
                var state by mutableStateOf(ContinuousEditorState(banks = banks, pads = pads))
                val scene = ImageComposeScene(1200, 810, Density(1f), coroutineContext = coroutineContext) {
                    CETheme { Column { CEBanks(state, {}); CEPads(state, {}, maximumSide = 144.dp) } }
                }
                fun label(tag: String) = scene.node(tag).config[SemanticsProperties.ContentDescription].single()
                fun text() = scene.nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                try {
                    scene.settle()
                    assertTrue("A $melody" in text() && "B $drums" in text())
                    assertEquals(16, text().count { it == empty })
                    assertFalse(text().any { it == "E E" || it == "H H" })
                    assertContains(label("ce-bank-0"), melody)
                    assertContains(label("ce-pad-0"), melody)
                    assertContains(label("ce-pad-0"), empty)
                    state = state.copy(selectedBank = 1, selectedPadId = 16)
                    scene.settle()
                    assertContains(label("ce-pad-16"), drums)
                    assertContains(label("ce-pad-16"), empty)
                    state = state.copy(
                        banks = banks.map { if (it.id == 1) it.copy(name = "Bass", role = "Low") else it },
                        pads = pads.map { when (it.id) {
                            16 -> it.copy(kind = ContinuousPadKind.SAMPLE)
                            17 -> it.copy(name = "Hold")
                            else -> it
                        } })
                    scene.settle()
                    assertTrue("B Bass" in text() && "PAD 17" in text() && "Hold" in text())
                    assertContains(label("ce-pad-16"), "Bass")
                    assertContains(label("ce-pad-16"), "Low")
                    assertContains(label("ce-pad-16"), "PAD 17")
                    assertFalse(label("ce-pad-16").contains(empty))
                    assertContains(label("ce-pad-17"), "Hold")
                    assertContains(label("ce-pad-17"), empty)
                } finally { scene.close() }
            }
        } finally { Locale.setDefault(previous) }
    }

    @Test fun saveDistinguishesAnEmptyArrangementFromOneShortDrumHit() = runSceneTest {
        val previous = Locale.getDefault()
        try {
            for (locale in listOf(Locale.JAPAN, Locale.US)) {
                Locale.setDefault(locale)
                val drum = ContinuousEditorFixture.state(ContinuousStage.SAVE).clips.first().copy(
                    timelineStartFrame = 0, timelineDurationFrames = 14_400)
                var state by mutableStateOf(ContinuousEditorState(stage = ContinuousStage.SAVE,
                    timelineDurationFrames = 48_000, capabilities = setOf(ContinuousCapability.SAVE_PROJECT),
                    unavailable = mapOf(ContinuousCapability.EXPORT_WAV to ContinuousUnavailable.NO_SONG)))
                val scene = ImageComposeScene(1440, 1024, Density(1f), coroutineContext = coroutineContext) {
                    ContinuousEditor(state, {})
                }
                fun text(tag: String) = scene.node(tag).config[SemanticsProperties.Text].single().text
                try {
                    scene.settle()
                    assertTrue(text("ce-save-summary").endsWith("0:00"))
                    fun seekState() = scene.node("ce-song-seek").config[SemanticsProperties.StateDescription]
                    assertEquals(if (locale == Locale.JAPAN) "位置 0:00.00" else "Position 0:00.00", seekState())
                    state = state.copy(recordingHits = true)
                    scene.settle()
                    assertEquals("0:00.00 / 0:01.00", seekState())
                    state = state.copy(recordingHits = false)
                    scene.settle()
                    assertContains(text("ce-save-hint"), if (locale == Locale.JAPAN) "曲に置く" else "Place in song")
                    assertTrue(scene.node("ce-export").config.contains(SemanticsProperties.Disabled))
                    assertFalse(scene.node("ce-save").config.contains(SemanticsProperties.Disabled))
                    state = state.copy(clips = listOf(drum), timelineDurationFrames = drum.timelineDurationFrames,
                        capabilities = state.capabilities + ContinuousCapability.EXPORT_WAV, unavailable = emptyMap())
                    scene.settle()
                    assertTrue(text("ce-save-summary").endsWith("0:00.30"))
                    assertEquals("0:00.00 / 0:00.30", seekState())
                    assertFalse(scene.node("ce-export").config.contains(SemanticsProperties.Disabled))
                    assertTrue(scene.nodes().none { it.config.getOrNull(SemanticsProperties.TestTag) == "ce-export-no-song" })
                } finally { scene.close() }
            }
        } finally { Locale.setDefault(previous) }
    }

    @Test fun chopSettingsTargetTheChosenPadAndStayOutOfLiveCapture() = runSceneTest {
        val previous = Locale.getDefault()
        try {
            for (locale in listOf(Locale.JAPAN, Locale.US)) for ((width, height, font) in listOf(
                Triple(1440, 1024, 1f), Triple(390, 844, 2f)
            )) {
                Locale.setDefault(locale)
                var state by mutableStateOf(ContinuousEditorFixture.state(ContinuousStage.CHOP))
                val actions = mutableListOf<ContinuousEditorAction>()
                val scene = ImageComposeScene(width, height, Density(1f, font), coroutineContext = coroutineContext) {
                    ContinuousEditor(state, { action ->
                        actions += action
                        when (action) {
                            ContinuousEditorAction.OpenPadPlay -> state = state.copy(padPlayOpen = true)
                            ContinuousEditorAction.ClosePadPlay -> state = state.copy(padPlayOpen = false)
                            else -> Unit
                        }
                    }, ContinuousEditorFixture::readout)
                }
                try {
                    scene.settle()
                    scene.invoke("ce-chop-pad-settings")
                    scene.node("ce-pad-play-panel")
                    scene.invoke("ce-trim-start-later-1")
                    assertEquals(ContinuousEditorAction.NudgePadBoundary(2, end = false, milliseconds = 1), actions.last())
                    scene.invoke("ce-pad-play-close")
                    state = state.copy(selectedPadId = 5, capabilities = state.capabilities - ContinuousCapability.PAD_PLAY,
                        unavailable = mapOf(ContinuousCapability.PAD_PLAY to ContinuousUnavailable.EMPTY_PAD))
                    scene.settle()
                    assertTrue(scene.node("ce-chop-pad-settings").config.contains(SemanticsProperties.Disabled))
                    state = state.copy(liveChopping = true)
                    scene.settle()
                    assertTrue(scene.nodes().none { it.config.getOrNull(SemanticsProperties.TestTag) == "ce-chop-pad-settings" })
                } finally { scene.close() }
            }
        } finally { Locale.setDefault(previous) }
    }

    @Test fun keyboardAndNamedTrackActionsPreserveAnOffGridStart() = runSceneTest {
        val base = ContinuousEditorFixture.state()
        val clip = base.selectedClip!!.copy(timelineStartFrame = 288_001)
        val state = base.copy(clips = listOf(clip))
        val actions = mutableListOf<ContinuousEditorAction>()
        val scene = ImageComposeScene(1440, 1024, Density(1f), coroutineContext = coroutineContext) {
            ContinuousEditor(state, actions::add, ContinuousEditorFixture::readout)
        }
        try {
            scene.settle()
            scene.node("ce-clip-${clip.id}").config[SemanticsActions.RequestFocus].action!!.invoke()
            scene.sendKeyEvent(KeyEvent(Key.Backspace, KeyEventType.KeyDown, isMetaPressed = true))
            scene.sendKeyEvent(KeyEvent(Key.Backspace, KeyEventType.KeyUp, isMetaPressed = true))
            assertTrue(actions.none { it is ContinuousEditorAction.DeleteClip })
            scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp)); scene.settle()
            assertEquals(ContinuousEditorAction.MoveClip(clip.id, "drums", 288_001), actions.last())
            val named = scene.node("ce-clip-${clip.id}").config[SemanticsActions.CustomActions].first { it.label.contains("ドラム") }
            assertTrue(named.action()); assertEquals(ContinuousEditorAction.MoveClip(clip.id, "drums", 288_001), actions.last())
            scene.invoke("ce-clip-track"); scene.invoke("ce-clip-track-voice")
            assertEquals(ContinuousEditorAction.MoveClip(clip.id, "voice", 288_001), actions.last())
            assertEquals(clip, state.clips.single())
        } finally { scene.close() }
    }

    @Test fun dividerFollowsWindowWidthAndKeepsThePreferredSplitUntilEdited() = runSceneTest {
        val width = mutableStateOf(1800.dp)
        val state = mutableStateOf(ContinuousEditorFixture.state().copy(paneFraction = .8f))
        val actions = mutableListOf<ContinuousEditorAction>()
        val scene = ImageComposeScene(1800, 1024, Density(1f), coroutineContext = coroutineContext) {
            CETheme {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(width.value).fillMaxHeight()) {
                        CEBeatWorkspace(state.value, actions::add, ContinuousEditorFixture::readout, 0L, compact = false)
                    }
                }
            }
        }
        fun divider() = scene.node("ce-divider").config[SemanticsProperties.ProgressBarRangeInfo]
        try {
            for (preferred in listOf(.8f, .2f)) {
                state.value = state.value.copy(paneFraction = preferred)
                scene.settle()
                assertEquals(preferred, divider().current)
                width.value = 960.dp
                scene.settle()
                val info = divider()
                assertTrue(info.range.start > .3f)
                assertEquals(preferred.coerceIn(info.range), info.current)
                val bounds = scene.node("ce-divider").boundsInWindow
                assertTrue(bounds.left >= 299f && 960f - bounds.right >= 299f, "bounds=$bounds")
                assertTrue(actions.isEmpty(), "Resizing the window must preserve the stored preference")
                assertTrue(scene.node("ce-divider").config[SemanticsActions.RequestFocus].action!!.invoke())
                scene.settle()
                val progress = requireNotNull(scene.node("ce-divider").config[SemanticsActions.SetProgress].action)
                assertFalse(progress(Float.NaN))
                assertFalse(progress(Float.POSITIVE_INFINITY))
                val key = if (preferred > .5f) Key.DirectionLeft else Key.DirectionRight
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isMetaPressed = true))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isMetaPressed = true))
                assertTrue(actions.isEmpty())
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                scene.settle()
                val resized = assertIs<ContinuousEditorAction.ResizePanes>(actions.single())
                val delta = if (preferred > .5f) -.02f else .02f
                assertEquals(info.current + delta, resized.fraction, .0001f)
                actions.clear()
                width.value = 1800.dp
                scene.settle()
                assertEquals(preferred, divider().current)
            }
        } finally { scene.close() }
    }

    @Test fun focusedClipKeepsItsKeyboardActionsWhenAnEarlierClipDisappears() = runSceneTest {
        val state = mutableStateOf(ContinuousEditorFixture.state())
        val actions = mutableListOf<ContinuousEditorAction>()
        val scene = ImageComposeScene(1440, 1024, Density(1f), coroutineContext = coroutineContext) {
            ContinuousEditor(state.value, actions::add, ContinuousEditorFixture::readout)
        }
        try {
            scene.settle()
            val tag = "ce-clip-warm-1"
            assertTrue(scene.node(tag).config[SemanticsActions.RequestFocus].action!!.invoke())
            scene.settle()
            state.value = state.value.copy(clips = state.value.clips.filterNot { it.id == "piano" })
            scene.settle()
            assertTrue(scene.node(tag).config[SemanticsProperties.Focused])
            actions.clear()
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyUp))
            assertEquals(ContinuousEditorAction.NudgeClip("warm-1", forward = true), actions.last())
        } finally { scene.close() }
    }

    @Test fun focusedClipAndDividerPaintVisibleRingsWithoutChangingSelection() = runSceneTest {
        val state = ContinuousEditorFixture.state()
        val scene = ImageComposeScene(1440, 1024, Density(1f), coroutineContext = coroutineContext) {
            ContinuousEditor(state, {}, ContinuousEditorFixture::readout)
        }
        fun pixelCount(tag: String, color: Int): Int {
            val b = scene.node(tag).boundsInWindow
            val bytes = scene.render(System.nanoTime()).use { it.encodeToData()!!.use { it.bytes } }
            val image = ImageIO.read(ByteArrayInputStream(bytes))
            return (b.top.toInt().coerceAtLeast(0) until b.bottom.toInt().coerceAtMost(image.height)).sumOf { y ->
                (b.left.toInt().coerceAtLeast(0) until b.right.toInt().coerceAtMost(image.width)).count { x -> image.getRGB(x, y) == color }
            }
        }
        try {
            scene.settle()
            for ((tag, color) in listOf("ce-clip-warm-1" to 0xFFEDE2C8.toInt(), "ce-divider" to 0xFF211D13.toInt())) {
                val before = pixelCount(tag, color)
                assertTrue(scene.node(tag).config[SemanticsActions.RequestFocus].action!!.invoke())
                scene.settle()
                assertTrue(scene.node(tag).config[SemanticsProperties.Focused])
                assertTrue(pixelCount(tag, color) > before + 20, "$tag must visibly paint a focus ring")
                scene.capture("focused-$tag.png")
            }
            assertEquals("warm-1", state.selectedClipId)
        } finally { scene.close() }
    }

    @Test fun choicesExposeSelectionWithoutMarkingPrimaryActionsSelected() = runSceneTest {
        val base = ContinuousEditorFixture.state()
        val scene = ImageComposeScene(390, 844, Density(1f), coroutineContext = coroutineContext) {
            ContinuousEditor(base, {}, ContinuousEditorFixture::readout)
        }
        try {
            scene.settle()
            assertEquals(base.compactPane == ContinuousPane.PADS, scene.node("ce-pane-pads").config[SemanticsProperties.Selected])
            assertEquals(base.compactPane == ContinuousPane.TIMELINE, scene.node("ce-pane-timeline").config[SemanticsProperties.Selected])
            assertFalse(scene.node("ce-stop-all").config.contains(SemanticsProperties.Selected))
            scene.capture("compact-selected.png")
        } finally { scene.close() }
    }

    @Test fun adjustmentSignsStayDistinctWithLargeTextAndOnBothBackgrounds() = runSceneTest {
        val actions = listOf("−" to "縮小", "+" to "拡大")
        for (scale in listOf(1f, 2f)) {
            val scene = ImageComposeScene(240, 160, Density(1f, scale), coroutineContext = coroutineContext) {
                CETheme { Column {
                    for (dark in listOf(false, true)) Row {
                        for ((sign, name) in actions) {
                            CEButton(sign, {}, Modifier.semantics { contentDescription = name },
                                dark = dark, tag = "$name-$dark")
                        }
                    }
                } }
            }
            try {
                scene.settle()
                val bytes = scene.render(System.nanoTime()).use { it.encodeToData()!!.use { it.bytes } }
                val image = ImageIO.read(ByteArrayInputStream(bytes))
                for (dark in listOf(false, true)) for ((sign, name) in actions) {
                    val button = scene.node("$name-$dark")
                    val bounds = button.boundsInWindow
                    val context = "$name dark=$dark scale=$scale bounds=$bounds"
                    assertTrue(bounds.height >= 48 && bounds.width >= 48, context)
                    assertEquals(listOf(name), button.config[SemanticsProperties.ContentDescription], context)
                    // A missing font glyph may still report the correct text. Check the actual strokes.
                    fun painted(x: Int, y: Int): Boolean {
                        val rgb = image.getRGB(bounds.center.x.toInt() + x, bounds.center.y.toInt() + y)
                        val red = (rgb ushr 16) and 255
                        return if (dark) red > 160 else red < 100
                    }
                    assertTrue((-6..5).all { painted(it, 0) }, context)
                    for (y in listOf(-5, 4)) assertEquals(sign == "+", painted(0, y), context)
                }
            } finally { scene.close() }
        }
    }

    @Test fun compactMonitoringKeepsTheGainVisibleBesidePlay() = runSceneTest {
        val previous = Locale.getDefault()
        try {
            for (locale in listOf(Locale.JAPAN, Locale.US)) for (scale in listOf(1f, 2f)) {
                Locale.setDefault(locale)
                val scene = ImageComposeScene(390, 844, Density(1f, scale), coroutineContext = coroutineContext) {
                    ContinuousEditor(ContinuousEditorFixture.state().copy(originalMonitorGain = .93f), {}, ContinuousEditorFixture::readout)
                }
                try {
                    scene.settle()
                    val slider = scene.node("ce-source-monitor")
                    assertEquals("93%", slider.config[SemanticsProperties.StateDescription])
                    val value = scene.nodes().single { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "93%" } == true
                    }
                    for (node in listOf(slider, value, scene.node("ce-original-play"))) {
                        val bounds = node.boundsInWindow
                        assertEquals(node.size.width.toFloat(), bounds.width, .5f, "$locale $scale $bounds")
                        assertEquals(node.size.height.toFloat(), bounds.height, .5f, "$locale $scale $bounds")
                    }
                    assertTrue(slider.size.width >= 48 && slider.size.height >= 48)
                } finally { scene.close() }
            }
        } finally { Locale.setDefault(previous) }
    }

    @Test fun wideOriginalPitchStopsAtEitherLimitAndReportsAnUnavailableSource() = runSceneTest {
        val base = ContinuousEditorFixture.state(ContinuousStage.CAPTURE)
        val state = mutableStateOf(base)
        val actions = mutableListOf<ContinuousEditorAction>()
        val scene = ImageComposeScene(1440, 1024, Density(1f), coroutineContext = coroutineContext) {
            ContinuousEditor(state.value, actions::add, ContinuousEditorFixture::readout)
        }
        try {
            for (pitch in listOf(-24f, 24f)) {
                state.value = base.copy(original = requireNotNull(base.original).copy(pitchSemitones = pitch))
                scene.settle()
                val atLimit = if (pitch < 0) "down" else "up"
                val allowed = if (pitch < 0) "up" else "down"
                val button = scene.node("ce-source-pitch-$atLimit")
                assertTrue(button.config.contains(SemanticsProperties.Disabled))
                assertTrue(button.config[SemanticsProperties.StateDescription].contains(pitch.toInt().toString()))
                scene.invoke("ce-source-pitch-$allowed")
                assertEquals(ContinuousEditorAction.SetOriginalPitch(if (pitch < 0) -23f else 23f), actions.last())
            }
            state.value = base.copy(original = null, capabilities = base.capabilities - ContinuousCapability.ORIGINAL_PITCH,
                unavailable = mapOf(ContinuousCapability.ORIGINAL_PITCH to ContinuousUnavailable.NO_SOURCE))
            scene.settle()
            for (tag in listOf("ce-source-pitch-down", "ce-source-pitch-up")) {
                val node = scene.node(tag)
                assertTrue(node.config.contains(SemanticsProperties.Disabled))
                val reason = node.config[SemanticsProperties.StateDescription]
                assertTrue(reason.isNotBlank() && '0' !in reason, reason)
            }
        } finally { scene.close() }
    }

    @Test fun legalHighGainsStayMonotonicAndTheirLimitsDisableTheCorrectButton() = runSceneTest {
        val state = ContinuousEditorFixture.state()
        val value = mutableStateOf(4f)
        val changes = mutableListOf<Float>()
        val scene = ImageComposeScene(600, 300, Density(1f), coroutineContext = coroutineContext) {
            CETheme { Column {
                CEAdjustment("Gain", value.value, state, ContinuousCapability.PAD_GAIN, { changes += it; value.value = it }, maximum = 8f)
                CEValueSlider("Clip gain", value.value, state, ContinuousCapability.CLIP_GAIN, changes::add, range = 0f..8f, tag = "gain")
            } }
        }
        fun sign(label: String) = scene.nodes().first { it.config.getOrNull(SemanticsActions.OnClick) != null &&
            it.children.any { child -> child.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true } }
        try {
            scene.settle()
            assertEquals("400%", scene.node("gain").config[SemanticsProperties.StateDescription])
            assertEquals("400%", sign("−").config[SemanticsProperties.StateDescription])
            assertEquals(4f, scene.node("gain").config[SemanticsProperties.ProgressBarRangeInfo].current)
            assertEquals(0f..8f, scene.node("gain").config[SemanticsProperties.ProgressBarRangeInfo].range)
            sign("+").config[SemanticsActions.OnClick].action!!.invoke(); scene.settle()
            assertEquals(4.05f, changes.single())
            assertEquals("405%", scene.node("gain").config[SemanticsProperties.StateDescription])
            sign("−").config[SemanticsActions.OnClick].action!!.invoke(); scene.settle()
            assertEquals(4f, changes.last())
            value.value = 8f; scene.settle(); assertTrue(sign("+").config.contains(SemanticsProperties.Disabled))
            assertEquals("800%", sign("+").config[SemanticsProperties.StateDescription])
            assertEquals("800%", scene.node("gain").config[SemanticsProperties.StateDescription])
            value.value = 0f; scene.settle(); assertTrue(sign("−").config.contains(SemanticsProperties.Disabled))
            assertEquals("0%", sign("−").config[SemanticsProperties.StateDescription])
        } finally { scene.close() }
    }

    @Test fun chopEmergencyStopIsFullyVisibleWithoutScrollingInBothLanguagesAndOrientations() = runSceneTest {
        val previous = Locale.getDefault()
        val asset = Asset("a".repeat(64), "wav", 100, 48_000, 2, 48_000, "source")
        val document = MutableStateFlow(DocumentState(Project(assets = frozenListOf(asset), source = Source(asset.hash, FrameRange(0, 48_000))), 7))
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = AutoChopController(document, MutableStateFlow(AutoChopAvailability.EDITABLE), null, object : AutoChopActions {
            override suspend fun preview(asset: Asset, range: FrameRange, revision: Long): AutoChopProblem? = null
            override suspend fun stopPreview() = true
            override fun requestStopPreview() { }
            override suspend fun apply(source: Source, markers: FrozenList<Long>, revision: Long): AutoChopProblem? = null
        }, owner)
        try {
            for (locale in listOf(Locale.JAPANESE, Locale.ENGLISH)) for ((width, height) in listOf(390 to 844, 844 to 390)) for (font in listOf(1f, 2f)) for (auto in listOf(false, true)) {
                Locale.setDefault(locale)
                var stopped = 0
                val scene = ImageComposeScene(width, height, Density(1f, font), coroutineContext = coroutineContext) {
                    CETheme {
                        if (auto) CEAutoChopDialog(controller, {}, { stopped++ })
                        else CELiveChopTimingDialog(LiveChopTimingState(open = true, correction = LiveChopCorrection(LiveChopTimingMode.MANUAL, 15))) {
                            if (it == ContinuousEditorAction.StopAll) stopped++
                        }
                    }
                }
                try {
                    scene.settle()
                    val tag = if (auto) "ce-auto-stop-all" else "ce-live-timing-stop-all"
                    val node = scene.node(tag); val b = node.boundsInWindow
                    val context = "${locale.language} $width×$height font=$font $tag"
                    assertEquals(node.size.height.toFloat(), b.height, .5f, context)
                    assertEquals(node.size.width.toFloat(), b.width, .5f, context)
                    assertTrue(b.width >= 48 && b.height >= 48 && b.left >= 0 && b.top >= 0 && b.right <= width && b.bottom <= height, "$context $b")
                    // A real pointer click must work at the visible location, without a scroll or semantics shortcut.
                    scene.sendPointerEvent(PointerEventType.Press, b.center, type = PointerType.Mouse, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                    scene.render(System.nanoTime()).close()
                    scene.sendPointerEvent(PointerEventType.Release, b.center, type = PointerType.Mouse, buttons = PointerButtons(), button = PointerButton.Primary)
                    scene.settle(); assertEquals(1, stopped, context)
                    if (font == 2f) scene.capture("stop-${locale.language}-$width-$auto.png")
                } finally { scene.close() }
            }
        } finally { owner.cancel(); Locale.setDefault(previous) }
    }

    private fun ImageComposeScene.nodes(): List<SemanticsNode> = buildList {
        fun visit(node: SemanticsNode) { add(node); node.children.forEach(::visit) }
        semanticsOwners.forEach { visit(it.unmergedRootSemanticsNode) }
    }
    private fun ImageComposeScene.node(tag: String) = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
    private suspend fun ImageComposeScene.settle() { repeat(8) { render(System.nanoTime()).close(); delay(12) } }
    private suspend fun ImageComposeScene.invoke(tag: String) { assertTrue(node(tag).config[SemanticsActions.OnClick].action!!.invoke()); settle() }
    private fun ImageComposeScene.capture(name: String) {
        val out = File(System.getProperty("choplab.ui.evidenceDir"), "ux-followup").apply { mkdirs() }
        render(System.nanoTime()).use { it.encodeToData()!!.use { data -> File(out, name).writeBytes(data.bytes) } }
    }
}
