package com.choplab.sampler.next

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Keep ownership on the IO side of the dispatcher boundary. Cancellation can discard the
 * result of withContext after the blocking open has started the audio engine. Only the
 * caller's dispatcher may transfer ownership to the editor, in a single non-suspending step.
 */
internal suspend fun <T : Any> openEditorSession(
    open: suspend () -> T,
    adopt: (T) -> Boolean,
    discard: suspend (T) -> Unit,
): T? {
    var pending: T? = null
    try {
        val opened = withContext(Dispatchers.IO) { open().also { pending = it } }
        currentCoroutineContext().ensureActive()
        if (!adopt(opened)) return null
        pending = null
        return opened
    } finally {
        pending?.let { withContext(NonCancellable) { discard(it) } }
    }
}
