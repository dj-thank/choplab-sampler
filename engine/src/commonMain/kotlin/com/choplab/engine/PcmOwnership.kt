package com.choplab.engine

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Single control producer reserves PCM before publication. Render consumes the reservation and
 * retains one lease while a Program, PAD voice or original-source voice still owns the asset.
 * Monotonic per-slot counters avoid locks and prevent slot reuse before the final render release.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class PcmOwnership(private val byteLimit: Long, initialProgram: EngineProgram) {
    private class Slot {
        @Volatile var asset: PcmAsset? = null
        @Volatile var acquired = 0L // producer only
        var consumed = 0L // renderer only
        var liveEpoch = 0L // renderer only
        val state = AtomicInt(0) // 0 free, 1 owned, 2 renderer retirement, 3 producer reservation
    }
    private val slots = Array(MAX_ASSETS) { Slot() }
    private val incoming: Array<PcmAsset?> = arrayOfNulls(EngineFormat.PAD_COUNT + Arrangement.MAX_CLIPS)
    // Producer scratch only. A failed reservation may leave marks until the next call.
    private val claimed = BooleanArray(MAX_ASSETS)
    // Producer-only chains, rebuilt during the existing byte count. They hold indices, never PCM.
    private val heads = IntArray(MAX_ASSETS)
    private val next = IntArray(MAX_ASSETS)
    private val states = IntArray(incoming.size)
    private var epoch = 0L
    var closed = false
        private set
    var reservationBusy = false
        private set
    val initialSlots: IntArray
    init {
        require(initialProgram.residentBytes <= byteLimit)
        initialSlots = reserve(initialProgram) ?: error("Initial PCM admission failed")
        consume(initialSlots)
    }

    fun reserve(program: EngineProgram): IntArray? {
        for (i in 0 until program.assetCount) incoming[i] = program.asset(i)
        return reserveIncoming(program.assetCount)
    }
    fun reserve(source: OriginalSource?): IntArray? {
        if (source == null) return IntArray(0)
        incoming[0] = source.asset
        return reserveIncoming(1)
    }
    private fun reserveIncoming(count: Int): IntArray? {
        reservationBusy = false
        if (closed) { clearIncoming(count); return null }
        val indices = IntArray(count)
        claimed.fill(false)
        var bytes = 0L
        heads.fill(-1)
        // Reverse insertion preserves the lowest matching slot. A retiring slot can return
        // to owned, so index every nonempty entry and recheck state and identity on lookup.
        for (index in slots.lastIndex downTo 0) {
            val slot = slots[index]
            if (slot.state.load() == 0) continue
            val asset = slot.asset ?: continue
            bytes += asset.residentBytes
            val bucket = bucketFor(asset)
            next[index] = heads[bucket]
            heads[bucket] = index
        }
        var nextFree = 0
        for (i in 0 until count) {
            val asset = incoming[i]!!
            var found = -1
            var candidate = heads[bucketFor(asset)]
            while (candidate >= 0) {
                val slot = slots[candidate]
                if (!claimed[candidate] && slot.state.load() == 1 && slot.asset === asset) {
                    found = candidate
                    break
                }
                candidate = next[candidate]
            }
            if (found < 0) {
                while (nextFree < slots.size) {
                    val index = nextFree++
                    if (!claimed[index] && slots[index].state.load() == 0) { found = index; break }
                }
            }
            if (found < 0) { clearIncoming(count); return null }
            claimed[found] = true
            indices[i] = found
            states[i] = if (slots[found].asset === asset) 1 else 0
            if (states[i] == 0) bytes += asset.residentBytes
        }
        if (bytes > byteLimit) { clearIncoming(count); return null }
        for (i in 0 until count) {
            if (!slots[indices[i]].state.compareAndSet(states[i], 3)) {
                for (prior in 0 until i) slots[indices[prior]].state.store(states[prior])
                reservationBusy = true
                clearIncoming(count)
                return null
            }
        }
        for (i in 0 until count) if (states[i] == 0 && !incoming[i]!!.retainPcm()) {
            for (prior in 0 until i) if (states[prior] == 0) incoming[prior]!!.releasePcm()
            for (reserved in 0 until count) slots[indices[reserved]].state.store(states[reserved])
            clearIncoming(count)
            return null
        }
        for (i in 0 until count) {
            val slot = slots[indices[i]]
            slot.asset = incoming[i]
            slot.acquired++
            slot.state.store(1)
        }
        clearIncoming(count)
        return indices
    }
    private fun clearIncoming(count: Int) { for (i in 0 until count) incoming[i] = null }

    fun consume(indices: IntArray?) {
        if (indices != null) for (index in indices) slots[index].consumed++
    }
    fun beginRetention() { epoch++ }
    fun retain(index: Int) { if (index >= 0) slots[index].liveEpoch = epoch }
    fun finishRetention() {
        for (slot in slots) {
            if (slot.state.load() != 1 || slot.liveEpoch == epoch) continue
            if (slot.consumed == slot.acquired && slot.state.compareAndSet(1, 2)) {
                // Producer may have acquired another lease before the CAS. Recheck under this claim.
                if (slot.consumed == slot.acquired) {
                    val retired = slot.asset
                    slot.asset = null
                    slot.state.store(0)
                    retired!!.releasePcm()
                } else slot.state.store(1)
            }
        }
    }
    /** After producer/render have stopped. Final storage disposal stays on the PCM budget's worker. */
    fun close() {
        if (closed) return
        closed = true
        for (slot in slots) {
            slot.asset?.releasePcm()
            slot.asset = null
            slot.state.store(0)
        }
    }
    companion object {
        const val MAX_ASSETS = 4096
        internal fun bucketFor(asset: PcmAsset): Int {
            val hash = asset.hashCode()
            return (hash xor (hash ushr 16)) and (MAX_ASSETS - 1)
        }
    }
}
