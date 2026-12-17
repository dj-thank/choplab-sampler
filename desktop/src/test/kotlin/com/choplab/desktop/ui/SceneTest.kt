package com.choplab.desktop.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.jetbrains.skiko.MainUIDispatcher

// Compose Desktop posts delayed bounds updates on Swing's event thread. Keep each
// scene's creation, input, rendering and disposal on that same thread.
internal fun runSceneTest(block: suspend CoroutineScope.() -> Unit) =
    runBlocking(MainUIDispatcher, block)
