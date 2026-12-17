package com.choplab.core

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * One request per output lifetime. A quick return to the editor must invalidate the
 * old device even when the audio owner never observed the intervening release.
 * Only a host request may undo a release. Automatic recovery can undo a fault.
 */
@OptIn(ExperimentalAtomicApi::class)
class OutputLifecycle {
    private val failed = Any()
    private val desired = AtomicReference<Any?>(Any())

    /** Owners capture this identity before opening a device and check it before each write. */
    val requested: Any? get() = desired.load()?.takeUnless { it === failed }

    fun release() { desired.store(null) }

    fun reattach(onlyAfterFault: Boolean = false): Boolean {
        val previous = desired.load()
        if (previous !== failed && (previous != null || onlyAfterFault)) return false
        return desired.compareAndSet(previous, Any())
    }

    /** A delayed failure on a discarded device must never cancel a newer request. */
    fun fail(request: Any?) {
        if (request != null) desired.compareAndSet(request, failed)
    }
}
