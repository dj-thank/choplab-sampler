package com.choplab.jvm

import com.choplab.core.persistence.*
import com.choplab.core.model.*
import java.io.*
import java.nio.file.*
import java.util.zip.*
import kotlin.test.*

internal object Fixtures {
    /** Independently encoded RIFF PCM16, no call to the codec under test. */
    fun wav(channels: Int = 2, rate: Int = 48_000, samples: ShortArray = shortArrayOf(1000, -2000, 3000, -4000, 5000, -6000, 7000, -8000)): ByteArray {
        require(samples.size % channels == 0)
        val bytes = ByteArray(44 + samples.size * 2)
        fun word(at: Int, value: Int) { bytes[at] = value.toByte(); bytes[at + 1] = (value shr 8).toByte() }
        fun int(at: Int, value: Int) { word(at, value); word(at + 2, value shr 16) }
        "RIFF".toByteArray().copyInto(bytes); int(4, bytes.size - 8); "WAVEfmt ".toByteArray().copyInto(bytes, 8)
        int(16, 16); word(20, 1); word(22, channels); int(24, rate); int(28, rate * channels * 2); word(32, channels * 2); word(34, 16)
        "data".toByteArray().copyInto(bytes, 36); int(40, samples.size * 2)
        samples.forEachIndexed { index, sample -> word(44 + index * 2, sample.toInt()) }
        return bytes
    }
    fun asset(bytes: ByteArray, name: String = "fixture.wav"): Asset {
        val info = WavCodec.inspect(ByteArrayInputStream(bytes))
        return Asset(sha256(bytes), "wav", bytes.size.toLong(), info.sampleRate, info.channels, info.frames, name)
    }
    fun project(asset: Asset): Project = Project(assets = frozenListOf(asset), source = Source(asset.hash, FrameRange(0, asset.frames)),
        pads = (0..127).map { if (it == 0) Pad(0, asset.hash, FrameRange(0, asset.frames), decayFrames = 24, sustainLevel = 0.6f) else Pad(it) }.frozen(),
        patterns = frozenListOf(Pattern("pattern-1", notes = frozenListOf(Note(0, 0)))))
    fun zip(entries: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip -> entries.forEach { (name, value) -> zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry() } }
    }.toByteArray()
    fun unzip(bytes: ByteArray): List<Pair<String, ByteArray>> = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        buildList { while (true) { val entry = zip.nextEntry ?: break; add(entry.name to zip.readBytes()); zip.closeEntry() } }
    }
}

class PersistenceTest {
    private fun directory(): Path = Files.createTempDirectory("choplab-test-")
    private fun archive(project: Project, store: FileAssetStore): ByteArray = ByteArrayOutputStream().also { ArchiveCodec().write(project, store, it) }.toByteArray()
    private fun read(bytes: ByteArray, store: FileAssetStore = FileAssetStore(directory())) = ArchiveCodec().read(ByteArrayInputStream(bytes), store)

    @Test fun jsonMatchesIndependentGoldenAndRejectsAmbiguousInput() {
        val golden = requireNotNull(javaClass.getResourceAsStream("/schema10-empty.json")).use { it.readBytes() }
        val currentGolden = requireNotNull(javaClass.getResourceAsStream("/schema${ProjectLimits.SCHEMA}-empty.json")).use { it.readBytes() }
        assertContentEquals(currentGolden, ProjectJson.encode(Project()))
        assertEquals(Project(), ProjectJson.decode(currentGolden))
        assertEquals(Project(), ProjectJson.decode(golden))
        val text = golden.toString(Charsets.UTF_8)
        for (mutated in listOf(
            text.replace("\"schemaVersion\":10", "\"schemaVersion\":9"),
            text.replace("\"schemaVersion\":10", "\"schemaVersion\":10,\"schemaVersion\":10"),
            text.replace("\"schemaVersion\":10", "\"schemaVersion\":10,\"\\u0073chemaVersion\":10"),
            text.replace("\"schemaVersion\":10", "\"schemaVersion\":\"10\""),
            text.replace("\"id\":\"untitled\"", "\"id\":\"untitled\",\"privatePath\":\"secret\""),
            text.replace("\"gain\":1.0", "\"gain\":1e999"),
        )) assertFailsWith<IllegalArgumentException> { ProjectJson.decode(mutated.toByteArray()) }
        assertFailsWith<Exception> { ProjectJson.decode(byteArrayOf(0xc0.toByte(), 0xaf.toByte())) }
        assertFailsWith<IllegalArgumentException> { ProjectJson.decode(("[".repeat(33) + "0" + "]".repeat(33)).toByteArray()) }
    }

    @Test fun fullDocumentRoundTripIncludesEnvelopesSongLyricsClipsAndTakes() {
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes)
        val project = Fixtures.project(asset).copy(
            song = frozenListOf(SongSection("pattern-1", 3)),
            tracks = frozenListOf(Track("vocal", "Vocal", TrackKind.VOCAL)),
            clips = frozenListOf(Clip("clip", "vocal", asset.hash, FrameRange(0, 4), 960)),
            lyrics = frozenListOf(LyricLine("line", "歌詞", 0, 1920, frozenListOf(LyricWord("歌詞", 0, 960)))),
            takes = frozenListOf(Take("take", "vocal", asset.hash, FrameRange(0, 4), 48_000, -240)),
        )
        assertEquals(project, ProjectJson.decode(ProjectJson.encode(project)))
        assertFalse(ProjectJson.encode(project).toString(Charsets.UTF_8).contains("path", ignoreCase = true))
    }

    @Test fun padToneIsWrittenOnlyWhenSetAndOlderDocumentsReadUntouched() {
        val asset = Fixtures.asset(Fixtures.wav())
        val plain = Fixtures.project(asset)
        val plainJson = ProjectJson.encode(plain).toString(Charsets.UTF_8)
        assertFalse("\"tone\"" in plainJson, "A document that never used tone keeps the earlier encoding")
        assertEquals(plain, ProjectJson.decode(plainJson.toByteArray()))

        val toned = plain.copy(pads = plain.pads.map { if (it.id == 0) it.copy(tone = .4f) else it }.frozen())
        val tonedJson = ProjectJson.encode(toned).toString(Charsets.UTF_8)
        assertEquals(1, Regex("\"tone\":").findAll(tonedJson).count())
        assertEquals(toned, ProjectJson.decode(tonedJson.toByteArray()))
        for (bad in listOf("1.5", "-0.1", "\"0.4\"", "null", "1e999")) {
            assertFailsWith<IllegalArgumentException>(bad) { ProjectJson.decode(tonedJson.replace("\"tone\":0.4", "\"tone\":$bad").toByteArray()) }
        }
        assertFailsWith<IllegalArgumentException> { ProjectJson.decode(tonedJson.replace("\"tone\":0.4", "\"colour\":0.4").toByteArray()) }
    }

    @Test fun sourceKeyIsWrittenOnlyWhenSetAndOlderDocumentsReadUntouched() {
        val asset = Fixtures.asset(Fixtures.wav())
        val plain = Fixtures.project(asset)
        val plainJson = ProjectJson.encode(plain).toString(Charsets.UTF_8)
        assertFalse("pitchSemitones" in plainJson.substringAfter("\"source\":"), "A document at the original key keeps the earlier encoding")
        assertEquals(plain, ProjectJson.decode(plainJson.toByteArray()))

        val keyed = plain.copy(source = plain.source!!.copy(pitchSemitones = -5.0))
        val keyedJson = ProjectJson.encode(keyed).toString(Charsets.UTF_8)
        assertTrue("\"markers\":[],\"pitchSemitones\":-5.0" in keyedJson.substringAfter("\"source\":"), keyedJson.substringAfter("\"source\":"))
        assertEquals(keyed, ProjectJson.decode(keyedJson.toByteArray()))
        for (bad in listOf("24.5", "-25", "\"-5\"", "null", "1e999")) {
            assertFailsWith<IllegalArgumentException>(bad) {
                ProjectJson.decode(keyedJson.replace("\"markers\":[],\"pitchSemitones\":-5.0", "\"markers\":[],\"pitchSemitones\":$bad").toByteArray())
            }
        }
        assertFailsWith<IllegalArgumentException> {
            ProjectJson.decode(keyedJson.replace("\"markers\":[],\"pitchSemitones\":-5.0", "\"markers\":[],\"key\":-5").toByteArray())
        }
    }

    @Test fun humanTitlePunctuationSurvivesWithoutSerializingHostLocations() {
        val title = "Artist: Song / Verse\\Chorus"
        val location = com.choplab.core.Location("host-only-private-handle")
        val project = Project(title = title)
        val encoded = ProjectJson.encode(project)
        assertEquals(title, ProjectJson.decode(encoded).title)
        assertFalse(encoded.toString(Charsets.UTF_8).contains(location.handle))
        assertFalse(encoded.toString(Charsets.UTF_8).contains("\"handle\""))
    }

    @Test fun archiveIsDeterministicAndOriginalSourceBytesSurvive() {
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes); val project = Fixtures.project(asset)
        val store = FileAssetStore(directory()); store.publish(asset, ByteArrayInputStream(bytes))
        val first = archive(project, store); val second = archive(project, store)
        assertContentEquals(first, second)
        val entries = Fixtures.unzip(first)
        assertEquals(listOf("project.json", asset.entryName), entries.map { it.first })
        assertContentEquals(bytes, entries[1].second)
        val destination = FileAssetStore(directory())
        assertEquals(project, read(first, destination))
        // Re-import into an existing store still verifies incoming bytes, not only its old copy.
        val corrupt = bytes.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        assertFailsWith<IllegalArgumentException> { read(Fixtures.zip(listOf(entries[0], asset.entryName to corrupt)), destination) }
    }

    @Test fun archiveRejectsTraversalCaseCollisionUnknownMissingOrderAndHash() {
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes); val project = Fixtures.project(asset)
        val manifest = "project.json" to ProjectJson.encode(project)
        val sound = asset.entryName to bytes
        for (entries in listOf(
            listOf(sound, manifest), listOf(manifest), listOf(manifest, "../outside.wav" to bytes),
            listOf(manifest, "assets\\bad.wav" to bytes), listOf(manifest, "PROJECT.JSON" to manifest.second),
            listOf(manifest, "other.txt" to bytes),
            listOf(manifest, asset.entryName to bytes.copyOf(bytes.size - 1)),
        )) assertFailsWith<IllegalArgumentException> { read(Fixtures.zip(entries)) }
        val secondBytes = Fixtures.wav(samples = shortArrayOf(1, -2, 3, -4))
        val second = Fixtures.asset(secondBytes, "second.wav")
        val all = listOf(asset to bytes, second to secondBytes).sortedByDescending { it.first.entryName }
        val twoProject = Project(assets = all.map { it.first }.frozen())
        assertFailsWith<IllegalArgumentException> { read(Fixtures.zip(listOf("project.json" to ProjectJson.encode(twoProject)) + all.map { it.first.entryName to it.second })) }
    }

    @Test fun expandedBombIsBoundedBeforeAssetPublicationAndCancellationIsRetryable() {
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes); val project = Fixtures.project(asset)
        val bomb = Fixtures.zip(listOf("project.json" to ProjectJson.encode(project), asset.entryName to ByteArray(1_000_000)))
        val store = FileAssetStore(directory())
        assertFailsWith<IllegalArgumentException> { read(bomb, store) }
        assertFalse(store.verified(asset))
        assertEquals(listOf(AssetStaging.LOCK_NAME), Files.list(store.directory).use { it.map { path -> path.fileName.toString() }.toList() })
        assertEquals(0L, store.storedBytes())
        val valid = Fixtures.zip(listOf("project.json" to ProjectJson.encode(project), asset.entryName to bytes))
        assertFailsWith<IllegalArgumentException> { ArchiveCodec().read(ByteArrayInputStream(valid), store) { true } }
        assertEquals(project, read(valid, store))
        assertFailsWith<IllegalArgumentException> { ArchiveCodec(ArchiveLimits(maxAssetBytes = 16)).read(ByteArrayInputStream(valid), FileAssetStore(directory())) }
        assertFailsWith<IllegalArgumentException> { ArchiveCodec(ArchiveLimits(maxArchiveBytes = 20)).read(ByteArrayInputStream(valid), FileAssetStore(directory())) }
    }

    @Test fun wrongMetadataUnknownCodecAndHashCannotBePublished() {
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes); val store = FileAssetStore(directory())
        assertFailsWith<IllegalArgumentException> { store.publish(asset.copy(channels = 1), ByteArrayInputStream(bytes)) }
        assertFailsWith<IllegalArgumentException> { store.publish(asset.copy(hash = "f".repeat(64)), ByteArrayInputStream(bytes)) }
        assertFailsWith<IllegalArgumentException> { store.publish(asset.copy(extension = "mp3"), ByteArrayInputStream(bytes)) }
        assertEquals(listOf(AssetStaging.LOCK_NAME), Files.list(store.directory).use { it.map { path -> path.fileName.toString() }.toList() })
        assertEquals(0L, store.storedBytes())
        store.publish(asset, ByteArrayInputStream(bytes))
        Files.write(store.directory.resolve("${asset.hash}.wav"), byteArrayOf(1))
        assertFalse(store.verified(asset))
        assertFailsWith<IllegalArgumentException> { store.publish(asset, ByteArrayInputStream(bytes)) }
        assertContentEquals(byteArrayOf(1), Files.readAllBytes(store.directory.resolve("${asset.hash}.wav")))
    }

    @Test fun autosaveCommitsAssetFirstKeepsThreeGenerationsAndFallsBackOnCorruption() {
        val root = directory(); val assets = FileAssetStore(root.resolve("assets")); val autosave = AutosaveStore(root.resolve("documents"), assets)
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes); val project = Fixtures.project(asset)
        assertFailsWith<IllegalArgumentException> { autosave.save(project, 1) }
        assertNull(autosave.recover())
        assertTrue(autosave.save(project, 1, mapOf(asset.hash to bytes)))
        repeat(3) { assertTrue(autosave.save(project.copy(title = "Generation ${it + 2}"), it + 2L)) }
        assertFalse(autosave.save(project, 3))
        assertEquals(setOf("autosave.0.json", "autosave.1.json", "autosave.2.json", AutosaveStore.LOCK_NAME),
            Files.list(autosave.directory).use { it.map { path -> path.fileName.toString() }.toList().toSet() })
        assertEquals(4L, autosave.recover()!!.revision)
        assertTrue(asset.hash in autosave.protectedAssets(setOf("u".repeat(64)), setOf("j".repeat(64))))
        assertTrue("u".repeat(64) in autosave.protectedAssets(setOf("u".repeat(64))))
        Files.writeString(autosave.directory.resolve("autosave.0.json"), "corrupt")
        assertEquals(3L, autosave.recover()!!.revision)
    }

    @Test fun recoveryStopsAtFirstVerifiedGenerationButProtectionVisitsAllThreeSlots() {
        val root = directory()
        try {
            val inspected = mutableListOf<String>()
            val codec = object : OriginalAudioDecoder {
                override fun inspect(path: Path, hash: String, cancelled: () -> Boolean): WavInfo {
                    inspected += hash
                    return WavInfo(48_000, 2, 2, 32, true)
                }
                override fun decode(path: Path, hash: String, cancelled: () -> Boolean): WavAudio = error("No PCM required")
            }
            val assets = FileAssetStore(root.resolve("assets"), decoder = codec)
            val saves = AutosaveStore(root.resolve("documents"), assets)
            val items = (1..4).map { n ->
                val bytes = "encoded-$n".toByteArray()
                val asset = Asset(sha256(bytes), "flac", bytes.size.toLong(), 48_000, 2, 2, "fixture.flac")
                assertTrue(saves.save(Fixtures.project(asset), n.toLong(), mapOf(asset.hash to bytes)))
                asset
            }
            inspected.clear()
            assertEquals(4L, saves.recover()!!.revision)
            assertEquals(listOf(items.last().hash), inspected)
            inspected.clear()
            assertFalse(saves.save(Fixtures.project(items.last()), 4))
            assertTrue(inspected.isEmpty(), "A skipped duplicate does not require another decode")
            saves.ensureSaved(Fixtures.project(items.last()), 4)
            assertEquals(listOf(items.last().hash), inspected, "Final acknowledgement verifies durable audio")
            assertEquals(items.drop(1).map { it.hash }.toSet(), saves.protectedAssets())

            val newest = items.last()
            Files.write(assets.directory.resolve("${newest.hash}.flac"), ByteArray(newest.byteCount.toInt()))
            inspected.clear()
            assertEquals(3L, saves.recover()!!.revision)
            assertEquals(listOf(items[2].hash), inspected)
            assertEquals(setOf(items[1].hash, items[2].hash), saves.protectedAssets())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun interruptedAutosaveKeepsPriorDocumentAndPublishedAssetForRetry() {
        val root = directory(); val assets = FileAssetStore(root.resolve("assets"))
        val initial = AutosaveStore(root.resolve("documents"), assets)
        initial.save(Project(), 1)
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes); val project = Fixtures.project(asset)
        val failing = AutosaveStore(initial.directory, assets) { throw IOException("simulated power loss before rename") }
        assertFailsWith<IOException> { failing.save(project, 2, mapOf(asset.hash to bytes)) }
        assertEquals(Project(), initial.recover()!!.project)
        assertTrue(assets.verified(asset))
        assertEquals(setOf("autosave.0.json", AutosaveStore.LOCK_NAME),
            Files.list(initial.directory).use { it.map { path -> path.fileName.toString() }.toList().toSet() })
        assertTrue(initial.save(project, 2))
        assertEquals(project, initial.recover()!!.project)
    }

    @Test fun fallbackKeepsUnreadableBytesBeforeReusingTheirSlot() {
        val root = directory()
        try {
            val assets = FileAssetStore(root.resolve("assets"))
            val directory = root.resolve("documents")
            val original = Project(title = "First take")
            assertTrue(AutosaveStore(directory, assets).save(original, 1))
            val future = ProjectJson.encode(Project(title = "Future")).decodeToString()
                .replace("\"schemaVersion\":${ProjectLimits.SCHEMA}", "\"schemaVersion\":999").encodeToByteArray()
            val bytes = ProjectJson.encodeElement(obj("generation" to num(1), "revision" to num(10),
                "documentHash" to str(sha256(future)), "project" to ProjectJson.parse(future)))
            val next = directory.resolve("autosave.1.json")
            Files.write(next, bytes)
            val interrupted = AutosaveStore(directory, assets) { throw IOException("power loss") }
            assertEquals(original, interrupted.recover()!!.project)
            val edited = original.copy(title = "Resumed")
            assertFailsWith<IOException> { interrupted.save(edited, 2) }
            assertContentEquals(bytes, Files.readAllBytes(next))
            val reopened = AutosaveStore(directory, assets)
            assertEquals(original, reopened.recover()!!.project)
            assertTrue(reopened.save(edited, 2))
            val retained = Files.list(directory).use { stream ->
                stream.filter { it.fileName.toString().startsWith("retained-unreadable-") }.toList().single()
            }
            assertContentEquals(bytes, Files.readAllBytes(retained))
            assertEquals(edited, AutosaveStore(directory, assets).recover()!!.project)
            assertTrue(reopened.save(edited.copy(title = "Another take"), 3))
            assertTrue(reopened.save(edited.copy(title = "Fourth"), 4))
            assertTrue(reopened.save(edited.copy(title = "Fifth"), 5))
            assertContentEquals(bytes, Files.readAllBytes(retained))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun unavailableNewestAssetRestoresOlderDocument() {
        val root = directory(); val assets = FileAssetStore(root.resolve("assets")); val autosave = AutosaveStore(root.resolve("documents"), assets)
        autosave.save(Project(), 1)
        val bytes = Fixtures.wav(); val asset = Fixtures.asset(bytes)
        autosave.save(Fixtures.project(asset), 2, mapOf(asset.hash to bytes))
        Files.write(assets.directory.resolve("${asset.hash}.wav"), byteArrayOf(0))
        assertEquals(1L, autosave.recover()!!.revision)
    }

    @Test fun rotatingPastAnOfflineSongKeepsItsExactDocumentEvenAcrossRestarts() {
        for (restoreEarly in listOf(true, false)) {
            val root = directory()
            try {
                val assets = FileAssetStore(root.resolve("assets"))
                val directory = root.resolve("documents")
                val bytes = Fixtures.wav()
                val asset = Fixtures.asset(bytes)
                val saves = AutosaveStore(directory, assets)
                assertTrue(saves.save(Project(title = "Earlier"), 2))
                assertTrue(saves.save(Fixtures.project(asset), 100, mapOf(asset.hash to bytes)))
                val envelope = Files.readAllBytes(directory.resolve("autosave.1.json"))
                val path = assets.verifiedPath(asset)
                val held = Files.move(path, root.resolve("offline.wav"))
                for (revision in 3L..5L) {
                    val restarted = AutosaveStore(directory, assets)
                    assertEquals(revision - 1, restarted.recover()?.revision)
                    if (restoreEarly && revision == 5L) Files.move(held, path)
                    assertTrue(restarted.save(Project(title = "Edit $revision"), revision))
                }
                val retained = Files.list(directory).use { stream ->
                    stream.filter { it.fileName.toString().startsWith("retained-unreadable-") }.toList()
                }
                if (restoreEarly) assertTrue(retained.isEmpty()) else {
                    assertContentEquals(envelope, Files.readAllBytes(retained.single()))
                    Files.move(held, path)
                }
                assertEquals(Recovery(Project(title = "Edit 5"), 5, 4), AutosaveStore(directory, assets).recover())
                assertContentEquals(bytes, Files.readAllBytes(path))
            } finally { root.toFile().deleteRecursively() }
        }
    }

    @Test fun editingAfterFallbackSurvivesTemporaryAssetLossAndRestoration() {
        for (restoreBeforeSave in listOf(false, true)) {
            val root = directory()
            try {
                val assets = FileAssetStore(root.resolve("assets"))
                val saves = AutosaveStore(root.resolve("documents"), assets)
                val bytes = Fixtures.wav()
                val asset = Fixtures.asset(bytes)
                val song = Fixtures.project(asset)
                assertTrue(saves.save(Project(title = "Recovered"), 2))
                assertTrue(saves.save(song, 99, mapOf(asset.hash to bytes)))
                assertTrue(saves.save(song.copy(title = "Previous"), 100))
                val path = assets.verifiedPath(asset)
                val held = Files.move(path, root.resolve("held.wav"))
                var interrupt = true
                val reopened = AutosaveStore(saves.directory, assets) {
                    if (interrupt) throw IOException("Synthetic interrupted edit")
                }
                assertEquals(2L, reopened.recover()!!.revision)
                if (restoreBeforeSave) Files.move(held, path)
                val fresh = Project(title = "New edit")
                assertFailsWith<IOException> { reopened.save(fresh, 3) }
                interrupt = false
                assertTrue(reopened.save(fresh, 3))
                if (!restoreBeforeSave) Files.move(held, path)
                assertEquals(Recovery(fresh, 3, 3), AutosaveStore(saves.directory, assets).recover())
                assertContentEquals(bytes, Files.readAllBytes(path))
                assertFalse(reopened.save(Project(title = "Stale"), 2))
            } finally { root.toFile().deleteRecursively() }
        }
    }

    @Test fun autosaveRefusesRecursivePublicationAndPreservesAnUnknownLockFile() {
        val root = directory()
        try {
            val assets = FileAssetStore(root.resolve("assets"))
            val documents = root.resolve("documents")
            val nested = AutosaveStore(documents, assets)
            val primary = AutosaveStore(documents, assets) {
                assertFailsWith<IllegalStateException> { nested.save(Project(title = "Nested"), 2) }
            }
            assertTrue(primary.save(Project(title = "Original"), 1))
            val lock = documents.resolve(AutosaveStore.LOCK_NAME)
            Files.writeString(lock, "unknown")
            assertFailsWith<IllegalArgumentException> { nested.save(Project(title = "Blocked"), 2) }
            assertEquals("unknown", Files.readString(lock))
            assertEquals("Original", primary.recover()?.project?.title)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun exactAutosaveAcknowledgementRejectsConflictingDocumentsAndAcceptsRetries() {
        val root = directory()
        try {
            val saves = AutosaveStore(root.resolve("documents"), FileAssetStore(root.resolve("assets")))
            val first = Project(title = "First")
            saves.ensureSaved(first, 4)
            saves.ensureSaved(first, 4)
            assertFailsWith<IllegalStateException> { saves.ensureSaved(Project(title = "Other"), 4) }
            assertEquals(Recovery(first, 4, 0), saves.recover())
            saves.ensureSaved(first, 5)
            assertFailsWith<IllegalStateException> { saves.ensureSaved(first, 4) }
            assertEquals(Recovery(first, 5, 1), saves.recover())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun reusedGenerationWithTheSameRevisionCannotAuthorizeAStaleWindow() {
        val root = directory()
        try {
            val assets = FileAssetStore(root.resolve("assets"))
            val first = AutosaveStore(root.resolve("documents"), assets)
            assertTrue(first.save(Project(title = "Base"), 1))
            assertTrue(first.save(Project(title = "Missing"), 2))
            Files.move(first.directory.resolve("autosave.1.json"), root.resolve("offline.json"))
            val second = AutosaveStore(first.directory, assets)
            assertEquals(1L, second.recover()?.revision)
            val replacement = Project(title = "Replacement")
            assertTrue(second.save(replacement, 2))
            assertFalse(first.save(Project(title = "Late edit"), 3))
            assertFailsWith<IllegalStateException> { first.ensureSaved(Project(title = "Late edit"), 3) }
            assertEquals(Recovery(replacement, 2, 1), first.recover())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun fallbackNeverOverridesAnotherWritersNewerGeneration() {
        val root = directory()
        try {
            val assets = FileAssetStore(root.resolve("assets"))
            val saves = AutosaveStore(root.resolve("documents"), assets)
            val bytes = Fixtures.wav()
            val asset = Fixtures.asset(bytes)
            assertTrue(saves.save(Project(), 1))
            assertTrue(saves.save(Fixtures.project(asset), 10, mapOf(asset.hash to bytes)))
            val path = assets.verifiedPath(asset)
            val held = Files.move(path, root.resolve("held.wav"))
            assertEquals(1L, saves.recover()!!.revision)
            Files.move(held, path)
            val other = AutosaveStore(saves.directory, assets)
            val newProject = Project(title = "Other writer")
            assertTrue(other.save(newProject, 11))
            assertFalse(saves.save(Project(title = "Late"), 2))
            assertEquals(Recovery(newProject, 11, 2), saves.recover())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun aSecondOutageCannotReviveAnOlderBranchOrRejectTheActiveEdit() {
        val root = directory()
        try {
            val assets = FileAssetStore(root.resolve("assets"))
            val old = AutosaveStore(root.resolve("documents"), assets)
            val firstBytes = Fixtures.wav()
            val secondBytes = Fixtures.wav(samples = shortArrayOf(9, 8, 7, 6, 5, 4, 3, 2))
            val first = Fixtures.asset(firstBytes)
            val second = Fixtures.asset(secondBytes)
            val original = Fixtures.project(first)
            assertTrue(old.save(Project(), 2))
            assertTrue(old.save(original, 100, mapOf(first.hash to firstBytes)))
            assertEquals(100L, old.recover()?.revision)
            val firstFile = assets.verifiedPath(first)
            val firstHeld = Files.move(firstFile, root.resolve("held-first.wav"))
            val active = AutosaveStore(old.directory, assets)
            assertEquals(2L, active.recover()?.revision)
            assertTrue(active.save(Fixtures.project(second), 3, mapOf(second.hash to secondBytes)))
            Files.move(firstHeld, firstFile)
            assertFailsWith<IllegalStateException> { old.ensureSaved(original, 100) }
            assertFalse(old.save(original.copy(title = "Late edit"), 101))
            val secondFile = assets.verifiedPath(second)
            val secondHeld = Files.move(secondFile, root.resolve("held-second.wav"))
            val latest = Project(title = "New clean project")
            active.ensureSaved(latest, 4)
            Files.move(secondHeld, secondFile)
            assertEquals(Recovery(latest, 4, 3), AutosaveStore(old.directory, assets).recover())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun cancelledAtomicOutputLeavesTheExistingFileAndNoPendingBytes() {
        val root = directory(); val target = root.resolve("mix.wav")
        Files.writeString(target, "original")
        assertFailsWith<IllegalArgumentException> { atomicOutput(target, { true }) { it.write("cancelled".toByteArray()) } }
        assertEquals("original", Files.readString(target))
        assertEquals(1L, Files.list(root).use { it.count() })
    }
}
