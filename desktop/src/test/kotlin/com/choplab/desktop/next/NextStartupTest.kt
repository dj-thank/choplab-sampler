package com.choplab.desktop.next

import com.choplab.jvm.AutosaveRecoveryException
import com.choplab.jvm.EditorBackend
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import kotlin.test.*

class NextStartupTest {
    @Test fun classifiesRecoveryAccessStorageAndUnknownWithoutExposingExceptionText() {
        assertEquals(NextStartupFailure.IN_USE, nextStartupFailure(NextProfileInUse()))
        assertEquals(NextStartupFailure.RECOVERY, nextStartupFailure(AutosaveRecoveryException()))
        assertEquals(NextStartupFailure.ACCESS, nextStartupFailure(IllegalStateException("wrapper", AccessDeniedException("private"))))
        assertEquals(NextStartupFailure.ACCESS, nextStartupFailure(SecurityException("private")))
        assertEquals(NextStartupFailure.STORAGE, nextStartupFailure(FileSystemException("private", null, "No space left")))
        assertEquals(NextStartupFailure.OTHER, nextStartupFailure(IllegalStateException("private")))
    }

    @Test fun cleanupReleasesEveryOwnerAndReportsTheOriginalFailure() {
        val events = mutableListOf<Int>()
        val first = java.io.IOException("first")
        val second = IllegalStateException("second")
        val reported = assertFailsWith<java.io.IOException> {
            closeNextSession({ events.add(1); throw first }, { events.add(2) },
                { events.add(3); throw second }, { events.add(4) })
        }
        assertSame(first, reported)
        assertSame(second, reported.suppressed.single())
        assertEquals(listOf(1, 2, 3, 4), events)
    }

    @Test fun showingFolderDoesNotRetryAndOnlyExplicitRetryStartsAgain() {
        var starts = 0; var shown = 0
        val choices = ArrayDeque(listOf(NextStartupChoice.SHOW_FOLDER, NextStartupChoice.RETRY))
        val value = recoverNextStartup({ if (++starts == 1) throw AccessDeniedException("profile") else "ready" },
            { assertEquals(NextStartupFailure.ACCESS, it); choices.removeFirst() }, { shown++; assertEquals(1, starts) })
        assertEquals("ready", value); assertEquals(2, starts); assertEquals(1, shown)
    }

    @Test fun onlyOneActiveBackendMayScanUnfinishedRecordingsInTheSameProfile() {
        val root = Files.createTempDirectory("next-owner-")
        fun open() = NextBackend.create(root, sinkFactory = { error("No native output") }, microphone = { null })
        try {
            open().use {
                val scratch = Files.createDirectories(root.resolve("voice-scratch"))
                val recording = Files.write(scratch.resolve("take-current.wav"), byteArrayOf(1, 3, 5))
                try {
                    assertFailsWith<NextProfileInUse> { open().close() }
                    assertFailsWith<NextProfileInUse> { NextProfileLease.acquire(root.resolve(".")).close() }
                    assertContentEquals(byteArrayOf(1, 3, 5), Files.readAllBytes(recording))
                    NextProfileLease.acquire(root.resolve("other")).close()
                } finally { Files.delete(recording) }
            }
            open().close()
            assertEquals(0L, Files.size(root.resolve(NextProfileLease.FILE_NAME)))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun failedStartupReleasesOwnershipAndNeverOverwritesANonemptyLock() {
        val root = Files.createTempDirectory("next-owner-fault-")
        try {
            val marker = Files.writeString(root.resolve(NextProfileLease.FILE_NAME), "preserve")
            assertFailsWith<java.io.IOException> { NextProfileLease.acquire(root).close() }
            assertEquals("preserve", Files.readString(marker))
            Files.delete(marker)
            val damaged = Files.createDirectories(root.resolve("autosave")).resolve("autosave.0.json")
            Files.writeString(damaged, "{ invalid")
            assertFailsWith<AutosaveRecoveryException> { NextBackend.create(root, { error("No audio") }).close() }
            NextProfileLease.acquire(root).close()
            assertEquals("{ invalid", Files.readString(damaged))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun damagedRealAutosaveOffersRecoveryWithoutStartingAudioOrChangingSavedBytes() {
        val directory = Files.createTempDirectory("next-startup-test-")
        try {
            val autosave = Files.createDirectories(directory.resolve("autosave")).resolve("autosave.0.json")
            val original = "{ damaged project".toByteArray()
            Files.write(autosave, original)
            var decisions = 0
            val backend = recoverNextStartup({ EditorBackend.create(directory,
                { error("No audio may start before recovery") }, { _, _ -> error("No services before recovery") }) },
                { failure -> decisions++; assertEquals(NextStartupFailure.RECOVERY, failure); NextStartupChoice.QUIT },
                { error("No implicit folder action") })
            assertNull(backend); assertEquals(1, decisions)
            assertContentEquals(original, Files.readAllBytes(autosave))
        } finally { directory.toFile().deleteRecursively() }
    }
}
