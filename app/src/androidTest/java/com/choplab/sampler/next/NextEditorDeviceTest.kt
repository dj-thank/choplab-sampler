package com.choplab.sampler.next

import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.choplab.core.Action
import com.choplab.core.Notice
import com.choplab.core.kits.DrumKits
import com.choplab.jvm.DriverDiagnostics
import com.choplab.jvm.writeDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The NEXT entry on a real Android runtime: the shared editor starts on the new core, draws, and imports
 * a picked-style document through the Storage Access path into its autosaved workspace. It does not prove
 * audible output (the CI emulator runs without audio) or the look on a phone.
 */
@RunWith(AndroidJUnit4::class)
class NextEditorDeviceTest {
    @get:Rule(order = 0)
    val isolatedWorkspace: ExternalResource = object : ExternalResource() {
        override fun before() { NextSession.isolateDeviceTest = true }
        override fun after() { NextSession.isolateDeviceTest = false }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<NextActivity>()

    @Test
    fun editorStartsDrawsAndImportsAWavThroughTheDocumentPath() {
        val session = startedSession()
        val studio = session.backend.studio
        val before = studio.document.value

        val file = File(session.backend.assets.directory.parent.parent.toFile(), "next-device-test.wav").apply { writeBytes(stereoWav(4_800)) }
        val location = session.documents.opened(Uri.fromFile(file))
        val project = EditorTrace(session).use { trace ->
            val started = runBlocking { studio.dispatch(Action.Import(location)) }
            assertTrue("Import was refused: $started$trace", started.accepted)
            trace.waitUntil("Import did not finish") {
                studio.work.value.jobId == null && studio.document.value.project.source != before.project.source
            }
            studio.document.value.project.also { requireNotNull(it.source) { "Import finished without a source$trace" } }
        }
        val source = requireNotNull(project.source)
        assertEquals("next-device-test.wav", project.asset(source.assetHash).name)
        assertEquals(4_800L, project.asset(source.assetHash).frames)

        runBlocking { session.backend.flushAutosave() }
        val autosave = session.backend.assets.directory.parent.resolve("autosave").toFile()
        assertTrue("No autosave in $autosave", autosave.listFiles().orEmpty().any { it.name.startsWith("autosave.") })

        // Exercise both adjustable thumbs through AndroidX's runtime, including Undo.
        // A compile-only check missed the old binary linkage between material3 versions.
        rule.onNodeWithTag("ce-nav-CHOP").performClick()
        val range = hasTestTag("ce-source-range")
        rule.waitUntil(10_000) { rule.onAllNodes(range).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(range).performScrollTo()
        fun awaitThumb(current: Float, limits: ClosedFloatingPointRange<Float>): androidx.compose.ui.test.SemanticsMatcher {
            val thumb = hasAnyAncestor(range) and isEnabled() and hasProgressBarRangeInfo(ProgressBarRangeInfo(current, limits, 0))
            try {
                rule.waitUntil(10_000) { rule.onAllNodes(thumb, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            } catch (timeout: ComposeTimeoutException) {
                val visible = rule.onAllNodes(hasAnyAncestor(range), useUnmergedTree = true).fetchSemanticsNodes()
                    .mapNotNull { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) }
                val ui = session.presenter.state.value
                val doc = studio.document.value
                throw AssertionError("Expected $current in $limits, thumbs=$visible, " +
                    "editor=${ui.documentRevision} (${ui.original?.rangeStartFrame}..${ui.original?.rangeEndFrame}), " +
                    "document=${doc.revision} (${doc.project.source?.range})", timeout)
            }
            return thumb
        }
        fun adjust(current: Float, limits: ClosedFloatingPointRange<Float>, next: Float) {
            rule.onNode(awaitThumb(current, limits), useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue("The range thumb refused a new value", it(next))
            }
        }
        fun waitForRange(start: Long, end: Long) {
            rule.waitUntil(10_000) {
                val selected = studio.document.value.project.source?.range
                studio.work.value.jobId == null && selected != null && selected.start == start && selected.end == end
            }
        }
        adjust(0f, 0f..1f, .25f)
        waitForRange(1_200, 4_800)
        adjust(1f, .25f..1f, .75f)
        waitForRange(1_200, 3_600)
        assertTrue(runBlocking { studio.dispatch(Action.Undo) }.accepted)
        waitForRange(1_200, 4_800)
        awaitThumb(1f, .25f..1f)
        assertTrue(runBlocking { studio.dispatch(Action.Undo) }.accepted)
        waitForRange(0, 4_800)
        awaitThumb(0f, 0f..1f)
        awaitThumb(1f, 0f..1f)
        assertEquals(project, studio.document.value.project)

        // Exercise Undo even though the test profile is disposable.
        val undone = runBlocking { studio.dispatch(Action.Undo) }
        assertTrue("Undo was refused: $undone", undone.accepted)
        rule.waitUntil(10_000) { studio.document.value.project == before.project }
        runBlocking { session.backend.flushAutosave() }
        file.delete()
    }

    @Test
    fun drumKitButtonFillsBankBThroughTheEditor() {
        val session = startedSession()
        val studio = session.backend.studio
        val before = studio.document.value

        EditorTrace(session).use { trace ->
            rule.onNodeWithTag("ce-nav-BEAT").performClick()
            trace.waitUntil("The drum button did not become available") {
                rule.onAllNodes(hasTestTag("ce-add-drums") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("ce-add-drums").performScrollTo().performClick()
            trace.waitUntil("The kit chooser did not open", 10_000) { rule.onAllNodesWithTag("ce-kit-dusty-jazz").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("ce-kit-dusty-jazz").performClick()
            // Confirm replacement only in the isolated test profile.
            trace.waitUntil("The kit was neither asked about nor installed") {
                rule.onAllNodesWithTag("ce-kit-question").fetchSemanticsNodes().isNotEmpty() || studio.document.value.revision != before.revision
            }
            if (rule.onAllNodesWithTag("ce-kit-question").fetchSemanticsNodes().isNotEmpty()) rule.onNodeWithTag("ce-kit-replace").performClick()
            trace.waitUntil("The kit was not installed") { studio.work.value.jobId == null && studio.document.value.revision != before.revision }
            val project = studio.document.value.project
            (0 until 16).forEach { slot ->
                val hash = requireNotNull(project.pads[16 + slot].assetHash) { "BANK B PAD ${slot + 1} is empty$trace" }
                assertEquals(slot, DrumKits.identify(project.asset(hash))?.slot)
                assertTrue(runBlocking { session.backend.assets.containsVerified(project.asset(hash)) })
            }
        }

        val undone = runBlocking { studio.dispatch(Action.Undo) }
        assertTrue("Undo was refused: $undone", undone.accepted)
        rule.waitUntil(10_000) { studio.document.value.project == before.project }
        runBlocking { session.backend.flushAutosave() }
    }

    @Test
    fun aFinishedDocumentCannotBeReopenedOrDiscardedThroughItsOldOutputHandle() {
        val session = startedSession()
        val file = File(session.backend.assets.directory.parent.parent.toFile(), "delivered.wav")
        val documents = session.documents
        val output = documents.created(Uri.fromFile(file))
        val wav = stereoWav(1024)
        documents.writeDocument(output) { it.write(wav) }
        val reused = runCatching { documents.writeDocument(output) { it.write(1) } }
        assertTrue("Output handle should expire after publication", reused.isFailure)
        documents.discard(output)
        documents.abandonUnpublished(output)
        val source = documents.opened(Uri.fromFile(file))
        assertTrue(runCatching { documents.writeDocument(source) { it.write(2) } }.isFailure)
        val alias = documents.created(Uri.fromFile(file))
        assertTrue(documents.sameProjectFile(source, alias))
        assertTrue(runCatching { documents.writeDocument(alias) { it.write(3) } }.isFailure)
        assertTrue(wav.contentEquals(documents.openInput(source).use { it.readBytes() }))

        // A tree URI and a direct URI can point to the same document. No provider access is needed.
        val handles = AndroidDocuments(rule.activity.contentResolver)
        val authority = "com.choplab.test.documents"
        val id = "music:曲/Untitled.choplab"
        val uri = DocumentsContract.buildDocumentUri(authority, id)
        val opening = handles.opened(uri)
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "music:曲")
        val saving = handles.created(DocumentsContract.buildDocumentUriUsingTree(tree, id))
        assertTrue(handles.sameProjectFile(opening, saving))
        assertTrue("An alias must be retired before cleanup", runCatching { handles.uri(saving) }.isFailure)
        handles.releaseUnclaimedOutputs()
        assertEquals(uri, handles.uri(opening))
        assertFalse(handles.sameProjectFile(opening, handles.created(DocumentsContract.buildDocumentUri(authority, "other"))))
        assertFalse(handles.sameProjectFile(opening, handles.created(DocumentsContract.buildDocumentUri("other.provider", id))))

        // Different URI schemes simulate two providers naming the same storage. Recheck at publication,
        // including a target that was still empty when picked.
        val copy = File.createTempFile("copy-", ".choplab", file.parentFile)
        val destination = handles.created(Uri.fromFile(copy))
        assertFalse(handles.sameProjectFile(opening, destination))
        copy.writeBytes(wav)
        val refused = runCatching { handles.writeDocument(destination) { it.write(1) } }
        assertTrue(refused.exceptionOrNull() is IOException)
        assertTrue(runCatching { handles.uri(destination) }.isFailure)
        handles.discard(destination)
        assertTrue(wav.contentEquals(copy.readBytes()))

        // Regular Save retains its replace behavior. A genuinely empty Save and Open copy still works.
        handles.writeDocument(handles.created(Uri.fromFile(copy))) { it.write(2) }
        assertTrue(copy.readBytes().contentEquals(byteArrayOf(2)))
        val fresh = File.createTempFile("new-", ".choplab", file.parentFile)
        val valid = handles.created(Uri.fromFile(fresh))
        assertFalse(handles.sameProjectFile(opening, valid))
        handles.writeDocument(valid) { it.write(wav) }
        assertTrue(wav.contentEquals(fresh.readBytes()))
    }

    private fun startedSession(): NextSession {
        val model = ViewModelProvider(rule.activity)[NextViewModel::class.java]
        rule.waitUntil(30_000) { model.state.value != NextViewModel.Startup.Loading }
        val startup = model.state.value
        assertTrue("NEXT did not start: $startup", startup is NextViewModel.Startup.Ready)
        rule.waitUntil(30_000) { rule.onAllNodesWithTag("next-editor").fetchSemanticsNodes().isNotEmpty() }
        val session = (startup as NextViewModel.Startup.Ready).session
        val root = session.backend.assets.directory.parent.parent.toFile().canonicalFile
        assertEquals(rule.activity.cacheDir.canonicalFile, root.parentFile)
        assertTrue("Refusing to edit a regular profile", root.name.startsWith("next-device-test-"))
        rule.waitUntil(10_000) { !session.quickStart.state.value.loading }
        if (session.quickStart.state.value.open) {
            rule.onNodeWithTag("next-help-close").performClick()
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("next-quick-start").fetchSemanticsNodes().isEmpty() }
        }
        return session
    }

    /**
     * What the editor and its output reported during a step, for a failure message: notices and output changes timed
     * from the start of the step (a StateFlow may skip a quickly undone change), the last engine receipt and the work.
     * A refusal also records the audio driver's own report and what its threads were doing at that moment.
     * One short line each with the notices first, so a CI summary that shortens long lines still shows why.
     */
    private inner class EditorTrace(private val session: NextSession) : AutoCloseable {
        private val begin = SystemClock.elapsedRealtime()
        private val notices = CopyOnWriteArrayList<String>()
        private val outputs = CopyOnWriteArrayList<String>()
        private val refusals = CopyOnWriteArrayList<String>()
        private val samples = CopyOnWriteArrayList<String>()
        private val listening = CoroutineScope(Dispatchers.Default)

        init {
            val subscribed = CountDownLatch(2)
            listening.launch {
                session.backend.studio.notices.onSubscription { subscribed.countDown() }.collect { notice ->
                    notices += "${elapsed()} $notice"
                    if (notice is Notice.Rejected) refusals += listOf("refused ${elapsed()}: ${session.backend.engine.diagnostics()}") + threads()
                }
            }
            listening.launch {
                session.backend.engine.status.onSubscription { subscribed.countDown() }
                    .collect { outputs += "${elapsed()} ${it.phase} ${it.encoding} ${it.fault} losses=${it.faults}" }
            }
            assertTrue("The trace did not start", subscribed.await(10, TimeUnit.SECONDS))
            // The driver's own report twice a second for the first eight seconds: is its audio thread looping?
            listening.launch { repeat(16) { samples += "${elapsed()} ${compact(session.backend.engine.diagnostics())}"; delay(500) } }
        }

        private fun compact(report: DriverDiagnostics) = "L${report.loops} Q${report.queued} F${report.inFlight}" +
            (if (report.openingDevice) " opening" else "") + " @${report.engineFrame}"

        private fun elapsed() = "+${SystemClock.elapsedRealtime() - begin}ms"

        /** The audio threads' states and top frames, one short line per thread. */
        private fun threads() = Thread.getAllStackTraces().filterKeys { it.name.startsWith("ChopLab-NEXT") }.map { (thread, stack) ->
            "  ${thread.name} ${thread.state} " + stack.take(5).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        }

        fun waitUntil(failure: String, timeoutMillis: Long = 30_000, condition: () -> Boolean) {
            try {
                rule.waitUntil(timeoutMillis, condition)
            } catch (timeout: ComposeTimeoutException) {
                throw AssertionError("$failure$this", timeout)
            }
        }

        override fun toString() = "\nnotices: $notices\nlast receipt: ${session.backend.engine.lastReceipt}" +
            "\nwork: ${session.backend.studio.work.value}\noutput: $outputs" + samples.chunked(4).joinToString("") { "\nsamples: " + it.joinToString(" | ") } +
            refusals.joinToString("") { "\n$it" } + "\nnow ${elapsed()}: ${session.backend.engine.diagnostics()}" + threads().joinToString("") { "\n$it" }

        override fun close() { listening.cancel() }
    }

    private fun stereoWav(frames: Int): ByteArray {
        val data = frames * 4
        return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(2); putInt(48_000); putInt(48_000 * 4); putShort(4); putShort(16)
            put("data".toByteArray()); putInt(data)
            repeat(frames) { putShort(((it % 96) * 300 - 14_000).toShort()); putShort(((it % 48) * 500 - 12_000).toShort()) }
        }.array()
    }
}
