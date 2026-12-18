@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package com.choplab.desktop.next

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.MainUIDispatcher

/**
 * Compose dispatches delayed bounds updates on the Swing event thread. Own each
 * scene there until it closes. The caller's fixture shuts down off that thread
 * even if composition, an assertion or disposal fails.
 */
internal suspend fun <T> withEditorScene(
    width: Int,
    height: Int,
    density: Density = Density(1f),
    cleanup: suspend () -> Unit,
    content: @Composable () -> Unit,
    test: suspend CoroutineScope.(ImageComposeScene) -> T,
): T = withCleanup(cleanup) {
    withContext(MainUIDispatcher) {
        val scene = ImageComposeScene(width, height, density, coroutineContext = coroutineContext, content = content)
        withCleanup({ scene.close() }) { test(scene) }
    }
}

private suspend fun <T> withCleanup(cleanup: suspend () -> Unit, test: suspend () -> T): T {
    var failure: Throwable? = null
    try {
        return test()
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        try {
            withContext(NonCancellable) { cleanup() }
        } catch (closing: Throwable) {
            if (failure == null) throw closing
            failure.addSuppressed(closing)
        }
    }
}
