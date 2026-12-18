package com.choplab.apple

import com.choplab.core.*
import com.choplab.core.edit.*
import com.choplab.core.model.*
import com.choplab.core.persistence.ProjectJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import com.choplab.engine.EngineCommand
import com.choplab.engine.EngineCore
import com.choplab.engine.EngineSnapshot
import platform.posix.symlink
import kotlin.test.*

class AppleStorageTest {
    private fun directory() = IosPaths.temporary() + "/" + uniqueName("choplab-native-test-")
    private fun fixture(): Pair<Asset, ByteArray> {
        val out = ArrayOutput()
        IosWav.FloatWriter(out, 480).apply {
            write(FloatArray(960) { if (it % 2 == 0) .25f else -.5f }); finish()
        }
        val bytes = out.toByteArray()
        return Asset(sha256(bytes), "wav", bytes.size.toLong(), 48_000, 2, 480, "Synthetic stereo") to bytes
    }
    private fun file(path: String, bytes: ByteArray) { FileWriter(path).use { it.write(bytes); it.syncAndClose() } }
    @Test fun sameSizeCorruptionIsRejectedEvenAfterVerification(): Unit = runBlocking {
        val store = IosAssetStore(directory())
        val (asset, bytes) = fixture()
        store.write(asset, bytes)
        assertTrue(store.containsVerified(asset))
        val corrupt = bytes.copyOf().also { it[44] = (it[44].toInt() xor 1).toByte() }
        FileWriter(store.verifiedPath(asset), exclusive = false).use { it.write(corrupt); it.syncAndClose() }
        assertFalse(store.containsVerified(asset))
        assertFails { store.read(asset) }
        assertFails { store.write(asset, bytes) }
    }
    @Test fun hiddenFilesAndOutstandingReservationsConsumeQuota() {
        val store = IosAssetStore(directory(), maxStoredBytes = 1000)
        file(store.directory + "/.unknown-pending", ByteArray(600))
        val pending = store.pendingPath(400)
        assertFails { store.pendingPath(1) }
        assertEquals(600L, store.storedBytes())
        store.discardPending(pending)
        assertNotNull(regularFileSize(store.directory + "/.unknown-pending"))
        assertFails { store.pendingPath(401) }
    }
    @Test fun symlinkCannotBeReadOrUsedToHideQuota() {
        val root = directory().also(::ensureDirectory)
        file("$root/real", byteArrayOf(1))
        assertEquals(0, symlink("$root/real", "$root/.linked"))
        assertNull(regularFileSize("$root/.linked"))
        assertFails { FileReader("$root/.linked") }
        assertFails { IosAssetStore(root).pendingPath(10) }
    }
    @Test fun autosaveRetainsThreeGenerationsAndFailedCommitDoesNotReplaceOne(): Unit = runBlocking {
        val store = IosAssetStore(directory())
        val autosaveRoot = directory()
        val autosave = IosAutosave(autosaveRoot, store)
        for (revision in 1L..4L) autosave.save(Project(title = "Project $revision"), revision)
        assertEquals(4L, autosave.recover()?.revision)
        assertEquals(3, listFiles(autosaveRoot).count { it.startsWith("autosave.") })
        val fault = IosAutosave(autosaveRoot, store) { error("Injected capacity/commit failure") }
        assertFails { fault.save(Project(title = "Rejected"), 5) }
        assertEquals(4L, autosave.recover()?.revision)
        FileWriter("$autosaveRoot/autosave.0.json", exclusive = false).use { it.write(byteArrayOf(1)); it.syncAndClose() }
        assertEquals(3L, autosave.recover()?.revision)
    }
    @Test fun staleEditorCannotConfirmOrReplaceANewerAutosave() {
        val store = IosAssetStore(directory())
        val root = directory()
        val first = IosAutosave(root, store)
        val old = Project(title = "First")
        val newer = Project(title = "Second")
        assertTrue(first.save(old, 10))
        val second = IosAutosave(root, store)
        assertEquals(10L, second.recover()?.revision)
        assertTrue(second.save(newer, 11))
        assertFalse(first.contains(old, 10))
        assertFails { first.save(old, 10) }
        assertFails { first.save(old.copy(title = "Late"), 12) }
        assertEquals(newer, first.recover()?.project)
        assertFalse(first.save(newer, 11))
        assertTrue(first.save(newer.copy(title = "After reload"), 12))
    }
    @Test fun reusedGenerationWithTheSameRevisionCannotAuthorizeAStaleWindow() {
        val store = IosAssetStore(directory())
        val root = directory()
        val first = IosAutosave(root, store)
        assertTrue(first.save(Project(title = "Base"), 1))
        assertTrue(first.save(Project(title = "Missing"), 2))
        deleteFile("$root/autosave.1.json")
        val second = IosAutosave(root, store)
        assertEquals(1L, second.recover()?.revision)
        val replacement = Project(title = "Replacement")
        assertTrue(second.save(replacement, 2))
        assertFalse(first.contains(replacement, 2))
        assertFails { first.save(Project(title = "Late edit"), 3) }
        assertEquals(replacement, first.recover()?.project)
    }
    @Test fun unavailableOldAssetDoesNotResetAutosaveGeneration(): Unit = runBlocking {
        val store = IosAssetStore(directory())
        val (asset, bytes) = fixture()
        store.write(asset, bytes)
        val autosave = IosAutosave(directory(), store)
        autosave.save(Project(assets = frozenListOf(asset)), 1)
        autosave.save(Project(assets = frozenListOf(asset), title = "Previous"), 2)
        // Memory pressure can prevent asset validation even when the envelope itself remains trustworthy.
        store.memory.reserve(store.memory.limit).use { autosave.save(Project(title = "New empty project"), 3) }
        assertEquals(3L, autosave.recover()?.revision)
        assertEquals("New empty project", autosave.recover()?.project?.title)
    }
    @Test fun freshEditsPersistAfterFallingBackFromHigherUnreadableRevision(): Unit = runBlocking {
        val store = IosAssetStore(directory())
        val (asset, bytes) = fixture()
        store.write(asset, bytes)
        val root = directory()
        val original = IosAutosave(root, store)
        original.save(Project(title = "Recoverable"), 2)
        original.save(Project(title = "Broken newer", assets = frozenListOf(asset)), 100)
        val brokenSlot = readFile("$root/autosave.1.json", ProjectJson.MAX_BYTES.toLong())
        val assetPath = "${store.directory}/${asset.hash}.${asset.extension}"
        FileWriter(assetPath, exclusive = false).use { it.write(bytes.copyOf().also { b -> b[44] = 1 }); it.syncAndClose() }
        val restarted = IosAutosave(root, store)
        assertEquals(2L, restarted.recover()?.revision)
        val fresh = Project(title = "Fresh edit")
        assertTrue(restarted.save(fresh, 3))
        assertEquals(3L, restarted.recover()?.revision)
        assertTrue(restarted.contains(fresh, 3))
        restarted.save(Project(title = "Fresh edit 2"), 4)
        val latest = Project(title = "Fresh edit 3")
        restarted.save(latest, 5)
        assertFalse(restarted.save(latest, 5))
        assertFails { restarted.save(Project(title = "Conflicting request"), 5) }
        assertFails { restarted.save(Project(title = "Stale request"), 4) }
        val retained = listFiles(root).single { it.startsWith("retained-unreadable-") }
        assertContentEquals(brokenSlot, readFile("$root/$retained", ProjectJson.MAX_BYTES.toLong()))
        FileWriter(assetPath, exclusive = false).use { it.write(bytes); it.syncAndClose() }
        assertEquals(5L, IosAutosave(root, store).recover()?.revision)
    }
    @Test fun firstEditAfterRecoveryAutosavesWithoutASecondActionOrFlush(): Unit = runBlocking {
        val root = directory().also(::ensureDirectory)
        val store = IosAutosave("$root/autosave", IosAssetStore("$root/assets"))
        assertTrue(store.save(Project(title = "Previous"), 42))
        val host = IosBackend.create(root) { AudioOutputOpen.disabled() }
        try {
            assertTrue(host.studio.dispatch(Action.Edit(Intent.Rename("Immediate"))).accepted)
            withTimeout(10_000) { while (store.recover()?.revision != 43L) kotlinx.coroutines.delay(25) }
            assertEquals("Immediate", store.recover()?.project?.title)
            assertFalse(host.persistenceFailure.value)
        } finally { host.shutdown(flush = false) }
    }

    @Test fun autosaveFailureStaysVisibleUntilTheEditIsDurable(): Unit = runBlocking {
        val root = directory()
        val host = IosBackend.create(root) { AudioOutputOpen.disabled() }
        try {
            withTimeout(10_000) { host.engine.status.first { it.phase == DriverPhase.EDITING_ONLY } }
            host.flushAutosave()
            val path = "$root/autosave"
            val held = "$root/held-autosave"
            renameReplacing(path, held)
            try {
                assertTrue(host.studio.dispatch(Action.Edit(Intent.Rename("Keep me"))).accepted)
                withTimeout(10_000) { host.persistenceFailure.first { it } }
                host.flushAutosave()
                assertTrue(host.persistenceFailure.value)
                assertEquals("Keep me", host.studio.document.value.project.title)
            } finally { renameReplacing(held, path) }
            host.flushAutosave()
            assertFalse(host.persistenceFailure.value)
            assertEquals("Keep me", IosAutosave(path, host.assets).recover()?.project?.title)
        } finally { host.shutdown(flush = false) }
    }

    @Test fun unknownSchemaAndUnknownZipEntryAreRejected() {
        val store = IosAssetStore(directory())
        val root = directory().also(::ensureDirectory)
        val document = ProjectJson.encode(Project()).decodeToString().replace("\"schemaVersion\":${ProjectLimits.SCHEMA}", "\"schemaVersion\":999")
        val path = "$root/unknown.choplab"
        FileWriter(path).use { output ->
            val zip = IosZip.Writer(output)
            zip.add("project.json", { false }) { it(document.encodeToByteArray(), document.encodeToByteArray().size) }
            zip.finish(); output.syncAndClose()
        }
        assertFails { IosArchive.read(path, store) { false } }
        val extra = "$root/extra.choplab"
        FileWriter(extra).use { output ->
            val zip = IosZip.Writer(output)
            val valid = ProjectJson.encode(Project())
            zip.add("project.json", { false }) { it(valid, valid.size) }
            zip.add("unknown.txt", { false }) { it(byteArrayOf(1), 1) }
            zip.finish(); output.syncAndClose()
        }
        assertFails { IosArchive.read(extra, store) { false } }
        assertFails { IosArchive.validateName("assets/../escaped.wav") }
        assertFails { IosArchive.validateName("assets\\escaped.wav") }
    }
    @Test fun decodeAdmissionFailsBeforeLoadingAndRecoversAfterRelease(): Unit = runBlocking {
        val store = IosAssetStore(directory())
        val (asset, bytes) = fixture()
        store.write(asset, bytes)
        val pcm = IosPcmPort(store, store.memory)
        store.memory.reserve(store.memory.limit).use {
            assertFailsWith<PcmBudgetExceeded> { pcm.acquire(asset) }
            assertEquals(0L, pcm.residentBytes())
        }
        pcm.acquire(asset).use { assertEquals(480, it.pcm.frameCount) }
        pcm.close()
        assertEquals(0L, store.memory.usedBytes)
        assertContentEquals(bytes, store.read(asset))
    }
    @Test fun restoredPadsWaitForTheInitialRouteWithoutSpendingTheCommandDeadline(): Unit = runBlocking {
        val root = directory().also(::ensureDirectory)
        val store = IosAssetStore("$root/assets")
        val (asset, bytes) = fixture()
        store.write(asset, bytes)
        val project = Project(assets = frozenListOf(asset), pads = (0..127).map { id ->
            if (id == 0) Pad(id, asset.hash, FrameRange(0, asset.frames)) else Pad(id)
        }.frozen())
        assertTrue(IosAutosave("$root/autosave", store).save(project, 42))
        for (cancel in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val host = IosBackend.create(root) {
                entered.complete(Unit)
                runBlocking { withTimeout(15_000) { release.await() } }
                AudioOutputOpen.disabled()
            }
            try {
                withTimeout(10_000) { entered.await() }
                assertTrue(host.studio.document.value.padAudioPending)
                assertNotNull(host.studio.work.value.preparationId)
                if (cancel) {
                    // Cancelling a waiting preparation does not send any device command.
                    assertTrue(withTimeout(1_000) { host.studio.dispatch(Action.CancelWork) }.accepted)
                    assertNull(host.studio.work.value.preparationId)
                } else {
                    // Longer than Studio's two-second SwapProgram deadline.
                    kotlinx.coroutines.delay(2_250)
                    assertNotNull(host.studio.work.value.preparationId)
                }
                release.complete(Unit)
                withTimeout(10_000) {
                    host.engine.status.first { it.phase == DriverPhase.EDITING_ONLY }
                    host.studio.work.first { it.preparationId == null }
                }
                assertEquals(cancel, host.studio.document.value.padAudioPending)
                assertEquals(!cancel, host.engine.snapshot().programRevision == 42L)
                assertEquals(project, host.studio.document.value.project)
                assertEquals(42L, host.studio.document.value.revision)
                assertFalse(host.studio.document.value.canUndo)
                assertFalse(host.engine.snapshot().playing)
            } finally {
                release.complete(Unit)
                host.shutdown(flush = false)
            }
            assertEquals(0L, host.pcm.memory.usedBytes)
        }
    }

    @Test fun reconnectDuringReadKeepsTheOriginalClockAndDoesNotBorrowTheNewRoute() {
        val old = IosEnginePort.EngineView(EngineCore(), 48_000L)
        val next = IosEnginePort.EngineView(EngineCore(), 144_000L)
        try {
            var current = old
            val during = current.transport(read = { view ->
                assertSame(old, view)
                // A reconnect retires the 96,000 rendered frames just as the reader finishes.
                current = next
                EngineSnapshot().apply {
                    frame = 96_000L
                    sequenceFrame = 512L
                    recordingStartFrame = 92_000L
                    recordingStartedFrame = 92_001L
                    recordingStartSequenceFrame = 32L
                }
            }, attached = { it === current })
            assertEquals(144_000L, during.frame)
            assertEquals(140_000L, during.recordingStartFrame)
            assertEquals(140_001L, during.recordingStartedFrame)
            assertEquals(512L, during.sequenceFrame)
            assertEquals(32L, during.recordingStartSequenceFrame)
            assertFalse(during.outputAttached)

            val after = current.transport(read = { it.completed }, attached = { it === current })
            assertEquals(during.frame, after.frame)
            assertEquals(-1L, after.recordingStartFrame)
            assertEquals(-1L, after.recordingStartedFrame)
            assertTrue(after.outputAttached)
        } finally { old.engine.close(); next.engine.close() }
    }

    @Test fun replacementStopDoesNotResetTheSilentEditor(): Unit = runBlocking {
        val store = IosAssetStore(directory())
        val pcm = IosPcmPort(store, store.memory)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val driver = IosEnginePort(ProgramCompiler(pcm), {
            entered.complete(Unit)
            runBlocking { withTimeout(15_000) { release.await() } }
            AudioOutputOpen.disabled()
        }, memory = store.memory)
        try {
            withTimeout(10_000) { entered.await() }
            val future = async(start = CoroutineStart.UNDISPATCHED) { driver.apply(EngineCommand.Release(48_000, 100, 0)) }
            val stop = async(start = CoroutineStart.UNDISPATCHED) { driver.apply(EngineCommand.Stop(256, 101)) }
            val urgent = async(start = CoroutineStart.UNDISPATCHED) { driver.apply(EngineCommand.Stop(0, 102)) }
            release.complete(Unit)
            assertTrue(urgent.await())
            assertFalse(stop.await())
            assertFalse(future.await())
            assertEquals(DriverStatus(DriverPhase.EDITING_ONLY, DriverFault.NO_OUTPUT, 1), driver.status.value)
            assertTrue(driver.apply(EngineCommand.StopAll(driver.snapshot().frame, 103)))
        } finally { release.complete(Unit); driver.close(); pcm.close() }
        assertEquals(0L, store.memory.usedBytes)
    }
    @Test fun unavailableOutputRefusesPlaybackButAcknowledgesEditsAndStop(): Unit = runBlocking {
        val store = IosAssetStore(directory())
        val pcm = IosPcmPort(store, store.memory)
        val compiler = ProgramCompiler(pcm)
        val driver = IosEnginePort(compiler, { AudioOutputOpen.disabled() }, memory = store.memory)
        try {
            withTimeout(10_000) { driver.status.first { it.phase == DriverPhase.EDITING_ONLY } }
            assertFalse(driver.snapshot().outputAttached)
            assertFalse(driver.apply(EngineCommand.StartSequence(0, 1)))
            val program = compiler.compile(Project(), PlaybackTarget.Arrangement(), 2)
            try { assertTrue(driver.apply(EngineCommand.SwapProgram(0, 2, program))) }
            finally { program.releasePreparation() }
            assertTrue(driver.apply(EngineCommand.StopAll(driver.snapshot().frame, 3)))
            assertFalse(driver.snapshot().playing)
        } finally { driver.close(); pcm.close() }
        assertEquals(0L, store.memory.usedBytes)
    }
    @Test fun archiveLocalHeaderMismatchAndTrailingBytesAreRejected() {
        val root = directory().also(::ensureDirectory)
        val path = "$root/good.zip"
        FileWriter(path).use { output ->
            val zip = IosZip.Writer(output)
            zip.add("project.json", { false }) { it(byteArrayOf(1), 1) }
            zip.finish(); output.syncAndClose()
        }
        val bytes = readFile(path, 1024)
        file("$root/trailing.zip", bytes + byteArrayOf(0))
        assertFails { IosZip.entries("$root/trailing.zip") }
        val changed = bytes.copyOf().also { it[6] = (it[6].toInt() xor 1).toByte() }
        file("$root/changed.zip", changed)
        assertFails { IosZip.entries("$root/changed.zip") }
    }
    @Test fun localImportChopPadArrangementWavSaveResumeAndNewUndo(): Unit = runBlocking {
        val root = directory().also(::ensureDirectory)
        val store = IosAssetStore("$root/assets")
        val (original, bytes) = fixture()
        file("$root/source.wav", bytes)
        val files = IosLocations()
        val asset = IosImportPort(store, files).import(files.register(HostFile("$root/source.wav", "source.wav")))
        assertEquals(original.hash, asset.hash)
        val editor = EditSession()
        fun apply(intent: Intent) { val plan = editor.plan(intent); plan.effects.indices.forEach { editor.acknowledge(plan, it) }; editor.commit(plan) }
        apply(Intent.ImportAsset(asset)); apply(Intent.EqualChop(2)); apply(Intent.AssignSlice(0, 0))
        val track = Track("track-1", "Beat", TrackKind.BANK)
        val clip = Clip("clip-1", track.id, asset.hash, FrameRange(0, 240))
        val project = editor.project.copy(tracks = frozenListOf(track), clips = frozenListOf(clip))
        val pcm = IosPcmPort(store, store.memory)
        val exporter = IosExportPort(ProgramCompiler(pcm), files, pcm)
        val output = files.register(HostFile("$root/song.wav", "song.wav"))
        exporter.export(project, PlaybackTarget.Arrangement(), ExportRequest(output, 240, tailMode = ExportTailMode.EXACT))
        val wav = FileReader("$root/song.wav").use { IosWav.read(it.asInput()) }
        assertEquals(24, wav.info.bits); assertEquals(240L, wav.info.frames)
        assertTrue((wav.samples.indices step 2).any { wav.samples[it] > .01f })
        assertTrue((1 until wav.samples.size step 2).any { wav.samples[it] < -.01f })
        val destination = files.register(HostFile("$root/song.choplab", "song.choplab"))
        val projects = IosProjectPort(store, files)
        projects.save(project, 3, destination)
        val opened = projects.open(destination)
        assertEquals(project, opened); assertContentEquals(bytes, store.read(asset))
        val next = EditSession(opened)
        assertFalse(next.canUndo)
        val rename = next.plan(Intent.Rename("Resumed")); rename.effects.indices.forEach { next.acknowledge(rename, it) }; next.commit(rename)
        val undo = assertNotNull(next.planUndo()); undo.effects.indices.forEach { next.acknowledge(undo, it) }; next.commit(undo)
        assertEquals(project, next.project)
        val redo = assertNotNull(next.planRedo()); redo.effects.indices.forEach { next.acknowledge(redo, it) }; next.commit(redo)
        assertEquals("Resumed", next.project.title)
        pcm.close(); assertEquals(0L, store.memory.usedBytes)
    }
}
