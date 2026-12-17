package com.choplab.sampler.next

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EditorSessionStartupTest {
    @Test fun clearWhileTheBlockingOpenReturnsReleasesTheLateEngineExactlyOnce() = runBlocking<Unit> {
        val resource = Any()
        val opening = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        var adopted = false
        var releases = 0
        val task = launch {
            openEditorSession(
                open = {
                    opening.complete(Unit)
                    // Model a blocking platform call that ignores coroutine cancellation.
                    check(finish.await(10, TimeUnit.SECONDS))
                    resource
                },
                adopt = { adopted = true; true },
                discard = { candidate ->
                    yield()
                    currentCoroutineContext().ensureActive()
                    assertSame(resource, candidate)
                    releases++
                },
            )
        }
        try {
            withTimeout(5_000) { opening.await() }
            task.cancel()
        } finally { finish.countDown() }
        withTimeout(5_000) { task.join() }
        assertTrue(task.isCancelled)
        assertFalse(adopted)
        assertEquals(1, releases)
    }

    @Test fun failedOpenDoesNotInstallOrDisposeANonexistentSession() = runBlocking<Unit> {
        var installed = 0
        var discarded = 0
        val reported = runCatching {
            openEditorSession<Any>(
                open = { throw IllegalStateException("Autosave unavailable") },
                adopt = { installed++; true },
                discard = { discarded++ },
            )
        }.exceptionOrNull()
        // Coroutine stack trace recovery can copy an exception across Dispatchers.IO.
        assertEquals(IllegalStateException::class.java, reported?.javaClass)
        assertEquals("Autosave unavailable", reported?.message)
        assertEquals(0, installed)
        assertEquals(0, discarded)
    }

    @Test fun backBeforeClearAndFailedFocusSetupBothReleaseTheSession() = runBlocking<Unit> {
        val resource = Any()
        val released = mutableListOf<Any>()
        val result = openEditorSession(open = { resource }, adopt = { false }, discard = { released += it })
        assertNull(result)
        assertEquals(listOf(resource), released)
        val failure = IllegalStateException("Audio focus unavailable")
        val reported = runCatching {
            openEditorSession(open = { resource }, adopt = { throw failure }, discard = { released += it })
        }.exceptionOrNull()
        assertEquals(failure.javaClass, reported?.javaClass)
        assertEquals(failure.message, reported?.message)
        assertEquals(listOf(resource, resource), released)
    }

    @Test fun normalStartupHandsOffOnTheCallersThreadAndOnlyTheViewModelOwnsShutdown() = runBlocking<Unit> {
        val owner = Thread.currentThread()
        val resource = Any()
        var installed: Any? = null
        val result = openEditorSession(
            open = { resource },
            adopt = { assertSame(owner, Thread.currentThread()); installed = it; true },
            discard = { error("The ViewModel owns this session") },
        )
        assertSame(resource, installed)
        assertSame(resource, result)
    }
}
