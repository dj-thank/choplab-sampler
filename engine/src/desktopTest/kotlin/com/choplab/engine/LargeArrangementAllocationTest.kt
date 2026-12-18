package com.choplab.engine

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.test.*

/** Same 32-reader load through 16 and 64 configured FX tracks; timing is evidence, not a device pass. */
class LargeArrangementAllocationTest {
    @Test fun fullFxGraphMeasuresSixtyFourTracksWithoutRenderAllocationOrPcmLoss() {
        val bean = assertIs<ThreadMXBean>(ManagementFactory.getThreadMXBean())
        assertTrue(bean.isThreadAllocatedMemorySupported)
        bean.isThreadAllocatedMemoryEnabled = true
        assertTrue(bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadCpuTimeEnabled = true
        repeat(100_000) { bean.currentThreadAllocatedBytes; System.nanoTime() }
        val source = PcmAsset.fromInterleaved(FloatArray(131_072 * 2) {
            if (it % 2 == 0) .005f * kotlin.math.cos(it * .0031f) else -.002f * kotlin.math.sin(it * .0043f)
        })
        for (tracks in listOf(16, 64)) {
            val insert = MixInsert(MixEq(3f, -2f, 4f), MixFilter(MixFilterMode.HIGH_PASS, 20f),
                MixCompressor(true, -45f, 4f, .1f, 2000f))
            val mixer = MixerProgram(List(tracks) { TrackFx(insert, .3f, .2f) }, MixSettings(
                MixDelay(true, 137, .3f, .4f), MixReverb(true, .1f, .2f, .2f),
                MixInsert(compressor = MixCompressor(true, -30f, 3f)), .7f))
            val program = EngineProgram(arrangement = Arrangement(List(1024) { index ->
                ArrangementClip("clip-$index", source, index / 32 * 131_072L, trackIndex = index % tracks)
            }), mixer = mixer)
            val engine = EngineCore(program, EngineConfig(outputMode = EngineOutputMode.EXPORT))
            val output = FloatArray(192 * 2)
            val stems = FloatArray(192 * MixerProgram.STEM_COUNT * 2)
            val times = LongArray(10_000)
            val bytes = LongArray(times.size)
            try {
                assertEquals(OfferResult.ACCEPTED, engine.controls.offer(EngineCommand.StartSequence(0, 1)))
                // Prime both ends and the finite FX tail, avoiding one-sided JIT branch profiles.
                while (engine.frame < program.arrangement!!.durationFrames + mixer.tailFrames) engine.render(output, stemOutput = stems)
                assertEquals(OfferResult.ACCEPTED, engine.controls.offer(EngineCommand.StartSequence(engine.frame, 2)))
                engine.prepareOfflineBlock(192)
                // Warm the exact measured path, including the clock and allocation counters.
                // Every block in the second pass counts, including the first one.
                renderFxBlocks(bean, engine, output, stems, times, bytes)
                val cpuBefore = bean.currentThreadCpuTime
                val before = bean.currentThreadAllocatedBytes
                renderFxBlocks(bean, engine, output, stems, times, bytes)
                val wholeLoop = bean.currentThreadAllocatedBytes - before
                val cpuNs = bean.currentThreadCpuTime - cpuBefore
                check(cpuBefore >= 0 && cpuNs >= 0 && before >= 0 && wholeLoop >= 0)
                val allocated = bytes.sum()
                val first = bytes.indexOfFirst { it != 0L }
                val last = bytes.indexOfLast { it != 0L }
                val count = bytes.count { it != 0L }
                val largest = bytes.max()
                times.sort()
                val context = "LARGE_ARRANGEMENT tracks=$tracks simultaneous=32 clips=1024 fullFx=true stemChannels=${MixerProgram.STEM_COUNT} " +
                    "block=192 warmup=10000 blocks=10000 renderAllocatedBytes=$allocated firstAllocatingBlock=$first " +
                    "lastAllocatingBlock=$last allocatingBlocks=$count largestBlockBytes=$largest wholeLoopBytes=$wholeLoop " +
                    "p99ns=${times[9899]} maxNs=${times.last()} p99BlockFraction=${times[9899] / 4_000_000.0} " +
                    "threadCpuNs=$cpuNs mixerPcmBytes=${MixerDsp.PCM_BYTES} residentPcmBytes=${program.residentBytes} " +
                    "java=${System.getProperty("java.runtime.version")} os=${System.getProperty("os.name")}/${System.getProperty("os.arch")}; synthetic JVM only"
                println(context)
                assertEquals(0L, allocated, context)
                assertEquals(0, engine.pcmUnderrunFrames)
                assertEquals(32, engine.activeClipCount)
                assertTrue(engine.sequencePlaying)
            } finally { engine.close() }
        }
    }
    private fun renderFxBlocks(bean: ThreadMXBean, engine: EngineCore, output: FloatArray, stems: FloatArray,
                               times: LongArray, bytes: LongArray) {
        for (block in times.indices) {
            val before = bean.currentThreadAllocatedBytes
            val start = System.nanoTime()
            engine.render(output, stemOutput = stems)
            times[block] = System.nanoTime() - start
            val delta = bean.currentThreadAllocatedBytes - before
            check(before >= 0 && delta >= 0)
            bytes[block] = delta
        }
    }

    @Test fun maximumDistinctAssetsReuseLeasesAndRenderWithoutAllocation() {
        val bean = assertIs<ThreadMXBean>(ManagementFactory.getThreadMXBean())
        assertTrue(bean.isThreadAllocatedMemorySupported && bean.isCurrentThreadCpuTimeSupported)
        bean.isThreadAllocatedMemoryEnabled = true
        bean.isThreadCpuTimeEnabled = true
        val thread = Thread.currentThread().id
        repeat(100_000) { bean.getThreadAllocatedBytes(thread); System.nanoTime() }

        val mono = FloatArray(4096)
        val assets = List(EngineFormat.PAD_COUNT + Arrangement.MAX_CLIPS) {
            mono.fill(if (it % 2 == 0) .125f else -.125f)
            PcmAsset.fromMono(mono)
        }
        val bytes = assets.sumOf { it.residentBytes }
        fun program(items: List<PcmAsset>, revision: Long) = EngineProgram(
            pads = List(EngineFormat.PAD_COUNT) { Pad(it, items[it]) },
            arrangement = Arrangement(List(Arrangement.MAX_CLIPS) {
                ArrangementClip("clip-$it", items[EngineFormat.PAD_COUNT + it], it * mono.size.toLong())
            }), revision = revision)
        val first = program(assets, 1)
        val reused = program(assets.asReversed(), 2)
        assertEquals(assets.size, reused.assetCount)
        val output = FloatArray(192 * 2)
        val times = LongArray(10_000)
        val engine = EngineCore(config = EngineConfig(residentByteLimit = bytes, outputMode = EngineOutputMode.EXPORT))
        try {
            var order = 0L
            fun swap(next: EngineProgram): Pair<Long, Long> {
                val command = EngineCommand.SwapProgram(engine.frame, ++order, next)
                val beforeOffer = bean.getThreadAllocatedBytes(thread)
                val start = System.nanoTime()
                val result = engine.controls.offer(command)
                val offerNs = System.nanoTime() - start
                val offerBytes = bean.getThreadAllocatedBytes(thread) - beforeOffer
                assertEquals(OfferResult.ACCEPTED, result)
                engine.render(output)
                assertEquals(next.revision, engine.programRevision)
                assertEquals(bytes, engine.residentBytes)
                assertTrue(assets.all { it.leaseCount == 1 })
                return offerNs to offerBytes
            }
            val (firstOfferNs, firstOfferBytes) = swap(first)
            val (reuseOfferNs, reuseOfferBytes) = swap(reused)
            // Include both directions. Keep first-use measurements separate from steady-state offers.
            repeat(64) { swap(if (it % 2 == 0) first else reused) }
            var peakOfferBytes = 0L
            val offers = LongArray(100) {
                val (elapsed, bytesAllocated) = swap(if (it % 2 == 0) first else reused)
                peakOfferBytes = maxOf(peakOfferBytes, bytesAllocated)
                elapsed
            }
            offers.sort()
            assertEquals(0L, engine.events.overflowCount)
            assertEquals(OfferResult.ACCEPTED, engine.controls.offer(EngineCommand.StartSequence(engine.frame, ++order)))
            repeat(10_000) { engine.render(output) }
            val cpuBefore = bean.currentThreadCpuTime
            val before = bean.getThreadAllocatedBytes(thread)
            for (block in times.indices) {
                val start = System.nanoTime()
                engine.render(output)
                times[block] = System.nanoTime() - start
            }
            val allocated = bean.getThreadAllocatedBytes(thread) - before
            val cpuNs = bean.currentThreadCpuTime - cpuBefore
            check(before >= 0 && cpuBefore >= 0 && cpuNs >= 0)
            times.sort()
            val context = "PCM_ASSET_SCALE assets=${assets.size} residentPcmBytes=$bytes firstOfferNs=$firstOfferNs " +
                "firstOfferBytes=$firstOfferBytes reuseOfferBytes=$reuseOfferBytes " +
                "reuseOfferNs=$reuseOfferNs offerSamples=${offers.size} offerP50Ns=${offers[49]} offerP99Ns=${offers[98]} " +
                "offerMaxNs=${offers.last()} peakOfferBytes=$peakOfferBytes block=192 warmup=10000 blocks=10000 renderAllocatedBytes=$allocated " +
                "threadCpuNs=$cpuNs p99ns=${times[9899]} maxNs=${times.last()}"
            println(context)
            assertEquals(0L, allocated, context)
            assertEquals(0L, engine.pcmUnderrunFrames)
            assertEquals(1, engine.activeClipCount)
            assertEquals(3_840_000L, engine.sequenceFrame)
            // Clip 937 uses asset 86 after reversal, 1065 otherwise.
            assertTrue(output.all { it == .125f })
            assertEquals(bytes, engine.residentBytes)
            assertTrue(assets.all { it.leaseCount == 1 })
        } finally { engine.close() }
        assertTrue(assets.all { it.leaseCount == 0 })
    }
}
