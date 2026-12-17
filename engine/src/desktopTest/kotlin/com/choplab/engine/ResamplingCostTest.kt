package com.choplab.engine

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** Paired, interleaved JVM measurements. Wall time varies on CI, so gate on samples, not a timing ratio. */
class ResamplingCostTest {
    @Test fun compareWorkerCpuWithTwoReadsAndIndependentWindows() {
        val cpu = ManagementFactory.getThreadMXBean()
        if (!cpu.isCurrentThreadCpuTimeSupported) {
            println("FIR_WORKER cpuTime=unavailable")
            return
        }
        if (!cpu.isThreadCpuTimeEnabled) cpu.isThreadCpuTimeEnabled = true
        val speeds = doubleArrayOf(1.0, 1.125, 1.25, 1.5, 2.0, 2.5, 3.0, 4.0, 6.0, 8.0)
        val frames = 24_000
        val samples = FloatArray(44_100) { ((it * 263) % 1009 - 504) / 1024f }
        val asset = PcmAsset.fromInterleaved(samples)
        val kernel = SincTable(512, 4096, .474, 14.0)
        val reference = FloatArray(frames * 2)
        val actual = FloatArray(frames * 2)
        val originalRead = LongArray(7)
        val stereoRead = LongArray(7)
        val originalBank = LongArray(7)
        val sharedBank = LongArray(7)
        fun read(paired: Boolean): Long {
            val before = cpu.currentThreadCpuTime
            if (paired) {
                for (frame in 0 until frames) kernel.readStereo(samples, frame.toDouble() * 44_100 / 48_000, actual, frame * 2)
            } else {
                for (frame in 0 until frames) {
                    val position = frame.toDouble() * 44_100 / 48_000
                    reference[frame * 2] = kernel.read(asset, position, 0, 0, asset.frameCount, false).toFloat()
                    reference[frame * 2 + 1] = kernel.read(asset, position, 1, 0, asset.frameCount, false).toFloat()
                }
            }
            return cpu.currentThreadCpuTime - before
        }
        fun bank(shared: Boolean): Long {
            val before = cpu.currentThreadCpuTime
            val filters = if (shared) SincTable.forPitch(speeds)
                else Array(speeds.size) { SincTable(128, 512, .45 / speeds[it], 10.0) }
            val elapsed = cpu.currentThreadCpuTime - before
            assertTrue(filters.all { it.read(asset, 511.25, 1, 0, asset.frameCount, false).isFinite() })
            return elapsed
        }
        repeat(2) { read(false); read(true); bank(false); bank(true) }
        for (i in originalRead.indices) {
            for (j in 0..1) {
                if ((i + j) % 2 == 0) { originalRead[i] = read(false); originalBank[i] = bank(false) }
                else { stereoRead[i] = read(true); sharedBank[i] = bank(true) }
            }
            assertContentEquals(reference, actual)
        }
        fun median(values: LongArray): Long = values.sortedArray()[values.size / 2]
        println("FIR_WORKER pairs=${originalRead.size} frames=$frames stereoRate=44100-48000 " +
            "separateReadMedianCpuNs=${median(originalRead)} pairedReadMedianCpuNs=${median(stereoRead)} " +
            "independentBankMedianCpuNs=${median(originalBank)} sharedBankMedianCpuNs=${median(sharedBank)}")
    }
}
