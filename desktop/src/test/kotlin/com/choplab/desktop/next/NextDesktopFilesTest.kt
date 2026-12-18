package com.choplab.desktop.next

import com.choplab.core.Action
import com.choplab.core.edit.Intent
import com.choplab.ui.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*

class NextDesktopFilesTest {
    @Test fun selectedFilesUseTheProductionImportHistoryArchiveAndRecoveryPaths() = runBlocking {
        val root = Files.createTempDirectory("next-desktop-files-")
        try { NextDesktopFileSelfTest.run(root) } finally { root.toFile().deleteRecursively() }
    }

    @Test fun saveAndOpenProtectsThePickedFileAcrossHandlesAndAllowsANewDestination() = runBlocking<Unit> {
        val root = Files.createTempDirectory("next-switch-")
        val backend = NextBackend.create(root.resolve("profile"), sinkFactory = { error("Editing only") }, microphone = { null })
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = DesktopEditorPorts(backend) { null }
        val source = root.resolve("Song.choplab")
        val copy = root.resolve("Edited.choplab")
        var output = source
        val ports = object : ContinuousEditorPorts by host {
            override suspend fun chooseSave() = backend.files.register(output)
        }
        val presenter = ContinuousEditorPresenter(backend.studio, owner, ports)
        val studio = backend.studio
        suspend fun idle() = withTimeout(10_000) {
            studio.work.first { it.jobId == null && it.preparationId == null }
        }
        try {
            assertTrue(studio.dispatch(Action.Edit(Intent.Rename("Original"))).accepted)
            assertTrue(backend.saveProject(source).accepted)
            idle()
            val bytes = Files.readAllBytes(source)
            val input = backend.files.register(source)
            assertNotEquals(input, backend.files.register(source))
            assertTrue(studio.dispatch(Action.Edit(Intent.Rename("Edited"))).accepted)
            val before = studio.document.value
            assertTrue(presenter.dispatch(ContinuousEditorAction.OpenProjectFile(input)))
            val confirm = ContinuousEditorAction.ConfirmOpenProject(true, before.revision)
            // A hard link has a different absolute path. Desktop hosts with link support must reject it too.
            val alias = root.resolve("Alias.choplab")
            val choices = listOfNotNull(source, runCatching { Files.createLink(alias, source) }.getOrNull())
            for (candidate in choices) {
                output = candidate
                assertFalse(presenter.dispatch(confirm))
                withTimeout(5_000) { presenter.state.first { it.status == ContinuousStatus.SAVE_CONFLICT } }
                assertEquals(before, studio.document.value)
                assertContentEquals(bytes, Files.readAllBytes(source))
                assertContentEquals(bytes, Files.readAllBytes(candidate))
            }
            output = copy
            assertTrue(presenter.dispatch(confirm))
            idle()
            assertEquals("Original", studio.document.value.project.title)
            assertContentEquals(bytes, Files.readAllBytes(source))
            assertTrue(backend.openProject(copy).accepted)
            idle()
            assertEquals("Edited", studio.document.value.project.title)
        } finally {
            presenter.close(); host.close(); owner.cancel(); backend.shutdown()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun anEmptyMultiFileFolderOrUnsupportedDropNeverChoosesAnArbitrarySource() {
        val root = Files.createTempDirectory("next-desktop-drop-")
        try {
            val audio = Files.createFile(root.resolve("music.FLAC")).toFile()
            val project = Files.createFile(root.resolve("music.CHOPLAB")).toFile()
            val text = Files.createFile(root.resolve("music.txt")).toFile()
            assertFalse(assertNotNull(nextDroppedFile(listOf(audio))).project)
            assertTrue(assertNotNull(nextDroppedFile(listOf(project))).project)
            for (files in listOf(emptyList(), listOf(audio, project), listOf(text), listOf(root.toFile()),
                listOf(root.resolve("missing.wav").toFile()), listOf("https://example.invalid/music.wav"))) assertNull(nextDroppedFile(files))
            assertTrue(audio.exists()); assertTrue(project.exists()); assertTrue(text.exists())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun nativeFileCommandsCannotBypassRecordingOrUnavailableCapabilities() {
        val ready = ContinuousEditorState(capabilities = setOf(ContinuousCapability.IMPORT_AUDIO, ContinuousCapability.OPEN_PROJECT))
        assertTrue(canUseNextFile(ready, ContinuousCapability.IMPORT_AUDIO))
        assertFalse(canUseNextFile(ready, ContinuousCapability.EXPORT_WAV))
        for (state in listOf(ready.copy(recordingSource = true), ready.copy(recordingVoice = true), ready.copy(recordingHits = true),
            ready.copy(startingSourceRecording = true), ready.copy(startingVoiceRecording = true), ready.copy(recordingSystemAudio = true),
            ready.copy(liveChopping = true), ready.copy(newProjectRevision = 0), ready.copy(openProjectRevision = 0),
            ready.copy(lyrics = ContinuousLyricsState(open = true)),
            ready.copy(bankPadEditor = BankPadEditorState(draft = BankPadDraft.BankMetadata(0, "A", "", ""))),
            ready.copy(capabilities = emptySet()))) {
            assertFalse(canUseNextFile(state, ContinuousCapability.IMPORT_AUDIO))
            assertFalse(canUseNextFile(state, ContinuousCapability.OPEN_PROJECT))
        }
    }
}
