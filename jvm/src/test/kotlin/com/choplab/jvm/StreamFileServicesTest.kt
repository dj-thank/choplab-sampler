package com.choplab.jvm

import com.choplab.core.*
import com.choplab.core.model.Asset
import kotlinx.coroutines.runBlocking
import java.io.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.*

/** Stream-only documents (Android's Storage Access Framework) reach the shared codecs through scratch files. */
class StreamFileServicesTest {
    private fun directory(): Path = Files.createTempDirectory("choplab-stream-")
    private fun Path.isEmptyDirectory() = Files.list(this).use { it.findFirst().isEmpty }

    private class MemoryDocuments : HostDocuments {
        val inputs = ConcurrentHashMap<String, ByteArray>()
        val names = ConcurrentHashMap<String, String>()
        val outputs = ConcurrentHashMap<String, ByteArray>()
        val discarded = ConcurrentHashMap.newKeySet<String>()
        val reserved = ConcurrentHashMap.newKeySet<String>()
        val published = ConcurrentHashMap.newKeySet<String>()
        fun reserve(handle: String) {
            check(outputs.putIfAbsent(handle, ByteArray(0)) == null)
            reserved += handle
        }
        override fun abandonUnpublished(location: Location) {
            if (reserved.remove(location.handle) && outputs[location.handle]?.isEmpty() == true) discard(location)
        }
        override fun published(location: Location) {
            reserved.remove(location.handle)
            published += location.handle
        }
        @Volatile var failOpen = false
        @Volatile var failAfterBytes: Int? = null
        override fun openInput(location: Location): InputStream = ByteArrayInputStream(inputs.getValue(location.handle))
        override fun openOutput(location: Location): OutputStream {
            if (failOpen) throw IOException("Permission expired")
            return writer(location)
        }
        private fun writer(location: Location) = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                failAfterBytes?.let { limit -> if (size() + length > limit) throw IOException("Storage provider went away") }
                super.write(bytes, offset, length)
            }
            override fun close() { outputs[location.handle] = toByteArray() }
        }
        override fun displayName(location: Location): String? = names[location.handle]
        override fun discard(location: Location) { discarded += location.handle; outputs.remove(location.handle) }
    }

    private class Setup(val documents: MemoryDocuments = MemoryDocuments(), decoder: HostDecoder? = null) : AutoCloseable {
        val root: Path = Files.createTempDirectory("choplab-stream-")
        val scratch: Path = root.resolve("scratch")
        val assets = FileAssetStore(root.resolve("assets"))
        val pcm = WavPcmPort(assets)
        val compiler = ProgramCompiler(pcm)
        val services = StreamFileServices(documents, scratch, decoder).create(assets, compiler)
        override fun close() { pcm.close(); root.toFile().deleteRecursively() }
    }

    private val setups = mutableListOf<Setup>()
    private fun setup(decoder: HostDecoder? = null) = Setup(decoder = decoder).also(setups::add)
    @AfterTest fun closeSetups() { setups.forEach(Setup::close); setups.clear() }

    private val loop = Fixtures.wav(samples = ShortArray(4096) { (it * 37 % 2000 - 1000).toShort() })

    @Test fun anEarlierAppsProjectOpensThroughScratchNamedAfterThePickedFile() = runBlocking<Unit> {
        val setup = setup()
        setup.documents.inputs["old"] = legacyProjectFile("loop.wav" to loop)
        setup.documents.names["old"] = "Download/My Old Beat.choplab"
        val opened = setup.services.projects.openDocument(Location("old"))
        assertEquals(Notice.Rescued(audio = 1, unplaced = 0), opened.rescued)
        assertEquals("My Old Beat", opened.project.title)
        assertTrue(opened.project.assets.all(setup.assets::verified))
        assertTrue(setup.documents.outputs.isEmpty(), "Opening writes nothing back to the picked document")
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun wavImportKeepsTheNameTheUserSawAndLeavesNoScratch() = runBlocking<Unit> {
        val setup = setup()
        setup.documents.inputs["a"] = loop
        setup.documents.names["a"] = "Download/ループ:1.wav"
        val asset = setup.services.importer.import(Location("a"))
        assertEquals("ループ_1.wav", asset.name)
        assertEquals(sha256(loop), asset.hash, "WAV bytes are kept exactly as picked")
        assertTrue(setup.assets.verified(asset))
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun otherFormatsGoThroughTheHostDecoderOnce() = runBlocking<Unit> {
        val calls = AtomicInteger()
        val setup = setup(decoder = { location, target ->
            assertEquals("song", location.handle)
            calls.incrementAndGet()
            Files.write(target, loop)
        })
        setup.documents.inputs["song"] = "ID3 compressed audio".toByteArray()
        setup.documents.names["song"] = "Song.mp3"
        val asset = setup.services.importer.import(Location("song"))
        assertEquals(1, calls.get())
        assertEquals("Song.mp3", asset.name)
        assertEquals("wav", asset.extension)
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun withoutADecoderOnlyWavIsAccepted() = runBlocking<Unit> {
        val setup = setup()
        setup.documents.inputs["m"] = "ID3 compressed audio".toByteArray()
        assertFailsWith<IllegalArgumentException> { setup.services.importer.import(Location("m")) }
        setup.documents.inputs["short"] = "RIFF".toByteArray()
        assertFailsWith<IllegalArgumentException> { setup.services.importer.import(Location("short")) }
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun aProviderThatMakesNoProgressCannotSpinWhileReadingTheHeaderOrBody() {
        val root = directory()
        try {
            for (sniff in listOf(true, false)) {
                var closed = false
                val input = object : InputStream() {
                    var reads = 0
                    override fun read(): Int = error("Unexpected single-byte read")
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        check(++reads == 1) { "Retried an empty read" }
                        return 0
                    }
                    override fun close() { closed = true }
                }
                val target = root.resolve("result-$sniff")
                assertFailsWith<IllegalArgumentException> {
                    if (sniff) copyIfWav(input, target, 4096, EmptyCoroutineContext)
                    else copyBounded(input, target, 4096, EmptyCoroutineContext)
                }
                assertTrue(closed)
                assertTrue(!Files.exists(target) || Files.size(target) == 0L)
            }
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun cancellationDuringTheLastReadPreventsWritingTheReturnedBytes() {
        val root = directory()
        val target = root.resolve("copy")
        val job = kotlinx.coroutines.Job()
        val input = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                super.read(bytes, offset, length).also { job.cancel() }
        }
        try {
            assertFailsWith<kotlinx.coroutines.CancellationException> { copyBounded(input, target, 4096, job) }
            assertEquals(0L, Files.size(target))
        } finally { job.cancel(); root.toFile().deleteRecursively() }
    }

    @Test fun oversizedDocumentsStopAtTheirLimit() {
        val target = directory().resolve("copy")
        assertFailsWith<IllegalArgumentException> { copyBounded(ByteArrayInputStream(ByteArray(100)), target, 50, EmptyCoroutineContext) }
        copyBounded(ByteArrayInputStream(ByteArray(50)), directory().resolve("copy"), 50, EmptyCoroutineContext)
    }

    @Test fun savedProjectReachesTheHostWhole() = runBlocking<Unit> {
        val setup = setup()
        val asset = seed(setup)
        val project = Fixtures.project(asset)
        setup.services.projects.save(project, 3, Location("out"))
        val stored = requireNotNull(setup.documents.outputs["out"])
        val reopened = ArchiveCodec().read(ByteArrayInputStream(stored), FileAssetStore(directory()))
        assertEquals(project, reopened)
        assertTrue(setup.scratch.isEmptyDirectory())

        setup.documents.inputs["in"] = stored
        assertEquals(project, setup.services.projects.open(Location("in")))
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun interruptedWriteDiscardsTheHalfWrittenDocument() = runBlocking<Unit> {
        val setup = setup()
        val asset = seed(setup)
        setup.documents.failAfterBytes = 100
        assertFailsWith<IOException> { setup.services.projects.save(Fixtures.project(asset), 1, Location("out")) }
        assertEquals(setOf("out"), setup.documents.discarded)
        assertNull(setup.documents.outputs["out"])
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun stemsReachTheHostOnlyAfterRenderingAndProviderFailureDiscardsThePartialZip() = runBlocking<Unit> {
        val setup = setup()
        try {
            val project = Fixtures.project(seed(setup))
            val phases = mutableListOf<StemExportPhase>()
            val exporter = requireNotNull(setup.services.stems)
            val request = StemExportRequest(Location("stems"), 4096, tailMode = ExportTailMode.EXACT)
            val receipt = exporter.export(project, PlaybackTarget.Pattern("pattern-1"), request) { progress ->
                if (progress.phase == StemExportPhase.COMPLETE) assertNotNull(setup.documents.outputs["stems"])
                else assertFalse(setup.documents.outputs.containsKey("stems"))
                phases += progress.phase
            }
            assertEquals(4096, receipt.frames)
            val entries = Fixtures.unzip(requireNotNull(setup.documents.outputs["stems"])).toMap()
            assertEquals(2, entries.size)
            assertEquals(32, entries.getValue("stem-01.wav").inputStream().use(WavCodec::inspect).bits)
            assertEquals(StemExportPhase.COMPLETE, phases.last())
            assertTrue(setup.scratch.isEmptyDirectory())
            setup.documents.failAfterBytes = 100
            assertFailsWith<IOException> { exporter.export(project, PlaybackTarget.Pattern("pattern-1"), request.copy(location = Location("failed"))) }
            assertTrue("failed" in setup.documents.discarded); assertNull(setup.documents.outputs["failed"])
            assertTrue(setup.scratch.isEmptyDirectory())
            setup.documents.failAfterBytes = null
            setup.documents.reserve("cancelled")
            assertFailsWith<kotlinx.coroutines.CancellationException> {
                exporter.export(project, PlaybackTarget.Pattern("pattern-1"), request.copy(location = Location("cancelled"))) {
                    throw kotlinx.coroutines.CancellationException("cancel before publishing")
                }
            }
            assertNull(setup.documents.outputs["cancelled"]); assertTrue(setup.scratch.isEmptyDirectory())
            assertTrue("cancelled" in setup.documents.discarded)
            assertTrue("stems" in setup.documents.published)
            val retained = setup.documents.outputs.getValue("stems")
            PcmScratchBudget.reserve(com.choplab.core.model.ProjectLimits.MAX_TOTAL_BYTES).use {
                assertFailsWith<IllegalArgumentException> { exporter.export(project, PlaybackTarget.Pattern("pattern-1"), request) }
                assertContentEquals(retained, setup.documents.outputs.getValue("stems"))
                assertTrue(setup.scratch.isEmptyDirectory())
            }
            assertContentEquals(loop, setup.assets.read(project.assets.single()))
        } finally { setup.close() }
    }

    @Test fun failedOpenCleansOnlyNewEmptyDocumentsAndNeverDiscardsExistingBytes() {
        val documents = MemoryDocuments()
        documents.reserve("empty")
        documents.reserve("changed")
        documents.outputs["changed"] = loop
        documents.outputs["old"] = loop
        documents.failOpen = true
        for (name in listOf("old", "changed", "empty")) {
            assertFailsWith<IOException> { documents.writeDocument(Location(name)) { fail("Cannot open") } }
        }
        assertEquals(setOf("empty"), documents.discarded)
        assertNull(documents.outputs["empty"])
        assertContentEquals(loop, documents.outputs["old"])
        assertContentEquals(loop, documents.outputs["changed"])
        assertTrue(documents.published.isEmpty())
    }

    @Test fun cancellationAfterStemPublicationKeepsTheCompleteDocument() = runBlocking<Unit> {
        val setup = setup()
        val project = Fixtures.project(seed(setup))
        setup.documents.reserve("final")
        val request = StemExportRequest(Location("final"), 4096, tailMode = ExportTailMode.EXACT)
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            requireNotNull(setup.services.stems).export(project, PlaybackTarget.Pattern("pattern-1"), request) {
                if (it.phase == StemExportPhase.COMPLETE) throw kotlinx.coroutines.CancellationException("UI detached")
            }
        }
        assertTrue(setup.documents.discarded.isEmpty())
        assertEquals(setOf("final"), setup.documents.published)
        val entries = Fixtures.unzip(setup.documents.outputs.getValue("final")).toMap()
        assertEquals(4096L, entries.getValue("stem-01.wav").inputStream().use(WavCodec::inspect).frames)
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun failureBeforeRenderingReleasesAPickerDocumentButKeepsExistingWav() = runBlocking<Unit> {
        val setup = setup()
        val project = Fixtures.project(seed(setup))
        setup.documents.reserve("empty")
        setup.documents.outputs["old"] = loop
        for (name in listOf("empty", "old")) {
            assertFails {
                setup.services.exporter.export(project, PlaybackTarget.Pattern("no-such-pattern"),
                    ExportRequest(Location(name), 4096, bits = 16))
            }
        }
        assertEquals(setOf("empty"), setup.documents.discarded)
        assertNull(setup.documents.outputs["empty"])
        assertContentEquals(loop, setup.documents.outputs["old"])
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun exportPublishesTheRenderedWav() = runBlocking<Unit> {
        val setup = setup()
        val project = Fixtures.project(seed(setup))
        val receipt = setup.services.exporter.export(project, PlaybackTarget.Pattern("pattern-1"), ExportRequest(Location("wav"), 4096, bits = 16))
        assertEquals(4096L, receipt.frames)
        val audio = WavCodec.read(ByteArrayInputStream(requireNotNull(setup.documents.outputs["wav"])))
        assertEquals(4096, audio.info.frames.toInt())
        assertEquals(2, audio.info.channels)
        assertTrue(setup.scratch.isEmptyDirectory())
    }

    @Test fun scratchLeftByACrashIsRemoved() {
        val root = directory()
        val leftover = root.resolve("scratch/io-1234/document")
        Files.createDirectories(leftover.parent)
        Files.write(leftover, ByteArray(16))
        StreamFileServices(MemoryDocuments(), root.resolve("scratch"))
        assertTrue(root.resolve("scratch").isEmptyDirectory())
    }

    @Test fun hostNamesLoseDirectoriesAndControlCharacters() {
        assertEquals("take.wav", hostName("a/b\\take.wav"))
        assertEquals("take 2.wav", hostName(" take\u0000 2.wav\n"))
        assertNull(hostName(".."))
        assertNull(hostName("dir/"))
        assertNull(hostName(null))
        assertEquals(256, hostName("x".repeat(400))?.length)
    }

    @Test fun decodedSixteenBitSamplesAreStoredExactly() {
        val samples = shortArrayOf(Short.MIN_VALUE, -1, 0, 1, Short.MAX_VALUE, 12345)
        val bytes = ByteArrayOutputStream().also { WavCodec.writePcm16(it, samples, 44_100, 2) }.toByteArray()
        assertContentEquals(Fixtures.wav(channels = 2, rate = 44_100, samples = samples), bytes)
        val info = WavCodec.inspect(ByteArrayInputStream(bytes))
        assertEquals(WavInfo(44_100, 2, 3, 16, false), info)
        assertFailsWith<IllegalArgumentException> { WavCodec.writePcm16(ByteArrayOutputStream(), shortArrayOf(1, 2, 3), 48_000, 2) }
    }

    private fun seed(setup: Setup): Asset {
        val asset = Fixtures.asset(loop)
        setup.assets.publish(asset, ByteArrayInputStream(loop))
        return asset
    }
}
