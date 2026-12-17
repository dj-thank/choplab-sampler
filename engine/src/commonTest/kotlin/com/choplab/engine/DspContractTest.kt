package com.choplab.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DspContractTest {
    @Test fun silentBypassFramesClearStemsWithoutResettingBlockMeters() {
        val mixer = MixerDsp()
        val meter = MixerSnapshot()
        val stems = FloatArray(MixerProgram.STEM_COUNT * 2)
        try {
            mixer.beginBlock()
            mixer.beginFrame(); mixer.add(0, .5, -.25); mixer.process(.5, -.25)
            mixer.writeStems(stems, 0)
            assertEquals(.5f, stems[0])
            repeat(3) {
                mixer.beginFrame(); mixer.process(0.0, -0.0)
                mixer.writeStems(stems, 0)
                assertTrue(stems.all { it.toRawBits() == 0 })
                assertEquals(0.0.toRawBits(), mixer.outputLeft.toRawBits())
                assertEquals((-0.0).toRawBits(), mixer.preMasterRight.toRawBits())
            }
            mixer.endBlock(4, 4)
            assertTrue(mixer.readout.copyInto(meter))
            assertContentEquals(floatArrayOf(.5f, .25f), meter.masterPeak)
            assertContentEquals(floatArrayOf(.25f, .125f), meter.masterRms)
            assertEquals(.5f, meter.peak[0])
            assertEquals(.125f, meter.rms[1])
            mixer.beginBlock()
            mixer.beginFrame(); mixer.add(0, .5, -.25); mixer.add(1, -.5, .25); mixer.process(0.0, 0.0)
            mixer.writeStems(stems, 0)
            assertEquals(.5f, stems[0])
            assertEquals(-.5f, stems[2])
            mixer.beginFrame(); mixer.process(.5, .25)
            mixer.endBlock(6, 2)
            assertTrue(mixer.readout.copyInto(meter))
            assertContentEquals(floatArrayOf(.5f, .25f), meter.masterPeak)
            assertEquals(.5f, meter.peak[2])
        } finally { mixer.close() }
    }

    private fun amplitude(samples: FloatArray, rate: Int, frequency: Double, start: Int, end: Int, channel: Int = 0): Double {
        var sine = 0.0; var cosine = 0.0
        for (frame in start until end) {
            val phase = 2 * PI * frequency * frame / rate
            sine += samples[frame * 2 + channel] * sin(phase)
            cosine += samples[frame * 2 + channel] * cos(phase)
        }
        return 2 * sqrt(sine * sine + cosine * cosine) / (end - start)
    }
    private fun multitone(rate: Int, frequencies: DoubleArray, level: Double = 0.05): FloatArray = FloatArray(rate * 2) { index ->
        var value = 0.0
        for (f in frequencies) value += level * sin(2 * PI * f * (index / 2) / rate)
        (if (index % 2 == 0) value else -value * .5).toFloat()
    }

    @Test fun sharedPitchWindowMatchesIndependentTablesForAllBandsAndPhases() {
        val speeds = doubleArrayOf(1.0, 1.125, 1.25, 1.5, 2.0, 2.5, 3.0, 4.0, 6.0, 8.0)
        val bank = SincTable.forPitch(speeds)
        val asset = PcmAsset.fromInterleaved(FloatArray(700) { ((it * 37) % 257 - 128) / 128f })
        for (band in speeds.indices) {
            val reference = SincTable(128, 512, 0.45 / speeds[band], 10.0)
            for (phase in 0 until 512) {
                val position = 96 + phase % 149 + (phase + .375) / 512.0
                val before = reference.read(asset, position, phase % 2, 0, asset.frameCount, false)
                val after = bank[band].read(asset, position, phase % 2, 0, asset.frameCount, false)
                assertEquals(before.toRawBits(), after.toRawBits(), "band=$band phase=$phase")
            }
        }
    }

    @Test fun stereoFirMatchesTwoIndependentReadsAtEdgesAndEveryPhase() {
        val kernel = SincTable(512, 4096, .457, 14.0)
        val output = FloatArray(6) { -42f }
        for (frames in listOf(1, 19, 1021)) {
            val samples = FloatArray(frames * 2) { ((it * 79) % 509 - 254) / 256f }
            val asset = PcmAsset.fromInterleaved(samples)
            for (phase in 0 until 4096) {
                val position = phase % frames + (phase + .625) / 4096.0
                kernel.readStereo(samples, position, output, 2)
                for (channel in 0..1) {
                    val before = kernel.read(asset, position, channel, 0, frames, false).toFloat()
                    assertEquals(before.toRawBits(), output[2 + channel].toRawBits(), "frames=$frames phase=$phase channel=$channel")
                }
            }
        }
        assertEquals(-42f, output[1])
        assertEquals(-42f, output[4])
    }

    @Test fun cancellationCanInterruptOfflineTablePreparationBeforeTheFirstFrame() {
        var polls = 0
        val failure = assertFailsWith<IllegalStateException> {
            OfflineResampler.resample(floatArrayOf(0f, 0f), 44_100) {
                if (++polls == 4) error("stop preparing")
            }
        }
        assertEquals("stop preparing", failure.message)
        assertEquals(4, polls)
    }

    @Test fun resamplingMeasuresPassbandAndStopbandForAllRequiredRatePairs() {
        val frequencies = doubleArrayOf(20.0, 1000.0, 10_000.0, 19_000.0, 20_000.0)
        for ((from, to) in listOf(44100 to 48000, 48000 to 44100, 96000 to 48000)) {
            val rendered = OfflineResampler.resample(multitone(from, frequencies), from, to)
            assertEquals(to * 2, rendered.size)
            var largestDb = 0.0
            for (f in frequencies) {
                val left = amplitude(rendered, to, f, to / 10, to * 9 / 10)
                val right = amplitude(rendered, to, f, to / 10, to * 9 / 10, 1)
                val error = abs(20 * log10(left / .05))
                largestDb = maxOf(largestDb, error)
                assertTrue(error <= .05, "$from->$to $f Hz pass error=$error dB")
                assertTrue(abs(right / left - .5) < 1e-6)
            }
            val stopInput = when (from) { 44100 -> 22000.0; 48000 -> 23000.0; else -> 25000.0 }
            val image = when (from) { 44100 -> 22100.0; 48000 -> 21100.0; else -> 23000.0 }
            val stop = OfflineResampler.resample(multitone(from, doubleArrayOf(stopInput), .1), from, to)
            val stopDb = 20 * log10(amplitude(stop, to, image, to / 10, to * 9 / 10) / .1)
            println("RESAMPLE $from->$to passMaxDb=$largestDb stopAt=${stopInput}Hz imageDb=$stopDb")
            assertTrue(stopDb <= -100, "$from->$to stop attenuation=$stopDb dB")
        }
    }

    @Test fun resampleImpulseHasCompensatedGroupDelayAndPreservesStereo() {
        val input = FloatArray(4410 * 2)
        input[2205 * 2] = .5f
        input[2205 * 2 + 1] = -.25f
        val output = OfflineResampler.resample(input, 44100)
        var peak = 0
        for (frame in 1 until output.size / 2) if (abs(output[frame * 2]) > abs(output[peak * 2])) peak = frame
        assertEquals(2400, peak)
        for (frame in 0 until output.size / 2) assertTrue(-output[frame * 2] / 2 == output[frame * 2 + 1])
        assertFailsWith<IllegalArgumentException> { OfflineResampler.resample(floatArrayOf(Float.NaN, 0f), 44100) }
    }

    @Test fun octavePitchMeasuresPassbandFoldbackAndStopbandSweep() {
        val interpolation = PitchInterpolator()
        for (frequency in doubleArrayOf(1000.0, 9000.0, 13_100.0, 17_000.0, 21_000.0)) {
            val source = PcmAsset.fromInterleaved(multitone(48000, doubleArrayOf(frequency), .1))
            val output = FloatArray(24000 * 2)
            for (frame in 0 until 24000) {
                output[frame * 2] = interpolation.sample(source, frame * 2.0, 2.0, 0)
                output[frame * 2 + 1] = interpolation.sample(source, frame * 2.0, 2.0, 1)
            }
            val target = if (frequency < 12000) frequency * 2 else 48000 - frequency * 2
            val level = amplitude(output, 48000, target, 2400, 21600)
            val relativeDb = 20 * log10(level / .1)
            println("PITCH +12 input=$frequency output=$target relativeDb=$relativeDb dBFS=${20 * log10(level)}")
            if (frequency < 12000) assertTrue(abs(relativeDb) < .05, "pass $frequency: $relativeDb")
            else assertTrue(relativeDb <= -70, "fold-back $frequency: $relativeDb")
        }
        val sweep = FloatArray(48000 * 2) { i ->
            val t = (i / 2) / 48000.0
            (.1 * sin(2 * PI * (12000 * t + (23000 - 12000) * t * t / 2))).toFloat()
        }
        val source = PcmAsset.fromInterleaved(sweep)
        var energy = 0.0
        for (f in 1000 until 23000) {
            val sample = interpolation.sample(source, f * 2.0, 2.0, 0).toDouble()
            energy += sample * sample
        }
        val rms = sqrt(energy / 22000)
        val relativeDb = 20 * log10(rms / (.1 / sqrt(2.0)))
        println("PITCH stop sweep12-23kHz relativeRmsDb=$relativeDb dBFS=${20 * log10(rms)}")
        assertTrue(relativeDb <= -70, "sweep fold-back=$relativeDb")
    }

    @Test fun limiterBoundsOverloadPreservesStereoAndFlushesExactDelay() {
        val limiter = MasterLimiter()
        for (frame in 0 until 2000) {
            val left = if (frame < 500) 1000.0 else if (frame < 1000) -4.0 else 0.0
            limiter.process(left, left / -2)
            assertTrue(limiter.outputLeft.isFinite() && limiter.outputRight.isFinite())
            assertTrue(abs(limiter.outputLeft) <= MasterLimiter.CEILING.toFloat())
            assertTrue(-limiter.outputLeft / 2 == limiter.outputRight)
            if (frame >= 1000 + 72) assertEquals(0f, limiter.outputLeft)
        }
        limiter.reset()
        limiter.process(.5, -.25)
        assertEquals(0f, limiter.outputLeft)
        repeat(71) { limiter.process(0.0, 0.0); assertEquals(0f, limiter.outputLeft) }
        limiter.process(0.0, 0.0)
        assertEquals(.5f, limiter.outputLeft)
        assertEquals(-.25f, limiter.outputRight)
        limiter.process(Double.NaN, Double.POSITIVE_INFINITY)
        assertTrue(limiter.outputLeft.isFinite())
    }

    @Test fun continuousLoopHasNoResidualAgainstItsCrossfadeAndKeepsOriginalPeriod() {
        val raw = FloatArray(256 * 2) { (.1 * sin(2 * PI * (it / 2) / 256)).toFloat() }
        val source = PcmAsset.fromInterleaved(raw)
        val program = EngineProgram(listOf(Pad(0, source, mode = PlayMode.LOOP, attackFrames = 0, loopCrossfadeFrames = 48)))
        val output = OfflineRender.render(program, listOf(EngineCommand.Trigger(0, 0, 0)), 4096)
        var residual = 0.0
        for (frame in 0 until 4096) {
            val p = frame % 256
            val phase = if (p >= 208) .5 * (p - 208) / 47 else .5 + .5 * p / 47
            val weight = 3 * phase * phase - 2 * phase * phase * phase
            val expected = when {
                p >= 208 -> raw[p * 2] * (1 - weight) + raw[0] * weight
                p < 48 -> raw[255 * 2] * (1 - weight) + raw[p * 2] * weight
                else -> raw[p * 2].toDouble()
            }
            residual = maxOf(residual, abs(output[frame * 2] - expected))
        }
        assertTrue(residual <= .0001, "continuous tone boundary residual=$residual")
        val dc = PcmAsset.fromMono(FloatArray(256) { if (it < 128) .4f else .2f })
        val faded = OfflineRender.render(EngineProgram(listOf(Pad(0, dc, mode = PlayMode.LOOP,
            attackFrames = 0, loopCrossfadeFrames = 48))), listOf(EngineCommand.Trigger(0, 0, 0)), 1024)
        for (frame in 0 until 1024) {
            val p = frame % 256
            assertTrue(faded[frame * 2] in .2f.. .4f, "crossfade must stay in endpoint range")
        }
        for (frame in 0 until 768) assertEquals(faded[frame * 2], faded[(frame + 256) * 2])
        assertEquals(.3f, faded[255 * 2]); assertEquals(.3f, faded[256 * 2])
    }

    @Test fun endpointCrossfadeNeverDipsConstantStereoAtPitchOrForShortLoops() {
        for (length in intArrayOf(1, 2, 3, 17, 256)) {
            val source = PcmAsset.fromInterleaved(FloatArray(length * 2) { if (it % 2 == 0) .2f else -.1f })
            for (pitch in doubleArrayOf(0.0, 12.0, -12.0)) {
                val program = EngineProgram(listOf(Pad(0, source, mode = PlayMode.LOOP,
                    attackFrames = 0, pitchSemitones = pitch, reverse = true, loopCrossfadeFrames = 48)))
                val output = OfflineRender.render(program, listOf(EngineCommand.Trigger(0, 0, 0)), 1000)
                for (frame in 0 until 1000) {
                    assertTrue(abs(output[frame * 2] - .2f) < .000001, "constant left length=$length pitch=$pitch")
                    assertTrue(abs(output[frame * 2 + 1] + .1f) < .000001, "constant right length=$length pitch=$pitch")
                }
            }
        }
        val short = EngineProgram(listOf(Pad(0, PcmAsset.fromInterleaved(floatArrayOf(.4f, -.1f, .2f, .3f)),
            mode = PlayMode.LOOP, attackFrames = 0, loopCrossfadeFrames = 48)))
        val result = OfflineRender.render(short, listOf(EngineCommand.Trigger(0, 0, 0)), 20)
        for (frame in 0 until 20) {
            assertTrue(abs(result[frame * 2] - .3f) < .000001)
            assertTrue(abs(result[frame * 2 + 1] - .1f) < .000001)
        }
    }

    @Test fun zeroCrossingAndOnsetUseBothChannels() {
        val source = PcmAsset.fromInterleaved(FloatArray(4800 * 2) { i ->
            val frame = i / 2
            val value = if (frame in 2400..2879) (.2 * sin(2 * PI * (frame - 2400) / 48)).toFloat() else 0f
            if (i % 2 == 0) value else -value
        })
        assertTrue(abs(SampleAnalysis.nearestZeroCrossing(source, 2449, 10) - 2448) <= 1)
        assertTrue(SampleAnalysis.onsetFrames(source).contains(2400))
        val meter = StereoMeter()
        val asymmetry = floatArrayOf(.5f, -.25f, -.5f, .25f)
        meter.measure(asymmetry)
        assertEquals(.5, meter.rmsLeft); assertEquals(.25, meter.rmsRight)
    }
    @Test fun limiterMatchesDirectStereoWindowsAcrossWrapsAndReset() {
        val limiter = MasterLimiter()
        val delay = MasterLimiter.LOOKAHEAD_FRAMES
        val ceiling = MasterLimiter.CEILING
        val release = kotlin.math.exp(-1.0 / (0.050 * EngineFormat.SAMPLE_RATE))
        val left = DoubleArray(8_192) { i -> when {
            i < 512 -> if (i % 29 == 0) 3.0 else -.125
            i < 2_000 -> 4.0 - i * .001
            i == 2_000 -> 100.0
            i < 2_500 -> .125
            i % 101 == 0 -> Double.NaN
            else -> 2.0 * sin(i * .137)
        } }
        val right = DoubleArray(left.size) { i -> when {
            i < 2_500 -> -ceiling
            i % 97 == 0 -> Double.POSITIVE_INFINITY
            else -> 3.0 * cos(i * .213)
        } }
        fun clean(value: Double) = if (value.isFinite()) value else 0.0
        var start = 0
        var gain = 1.0
        for (i in left.indices) {
            if (i == 2_001) { limiter.reset(); start = i; gain = 1.0 }
            limiter.process(left[i], right[i])
            // Direct scan over the input timeline, independent of ring layout and cached peaks.
            var peak = 0.0
            for (j in maxOf(start, i - delay)..i) {
                peak = maxOf(peak, abs(clean(left[j])), abs(clean(right[j])))
            }
            val target = if (peak > ceiling) ceiling / peak else 1.0
            gain = if (target < gain) target else target + release * (gain - target)
            fun expected(samples: DoubleArray) = if (i - delay < start) 0f else
                (clean(samples[i - delay]) * gain).coerceIn(-ceiling, ceiling).toFloat()
            assertEquals(expected(left).toRawBits(), limiter.outputLeft.toRawBits(), "left frame $i")
            assertEquals(expected(right).toRawBits(), limiter.outputRight.toRawBits(), "right frame $i")
        }
    }
}
