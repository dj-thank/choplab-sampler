package com.choplab.apple

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Only explicit host-controlled acceptance runs may open an isolated fixture profile. */
internal data class AppAcceptanceMode(val profile: String, val phase: String, val token: String) {
    companion object {
        fun parse(profile: String?, phase: String?, token: String?): AppAcceptanceMode? {
            if (profile == null && phase == null) return null
            require(profile != null && Regex("[0-9a-f]{32}").matches(profile))
            require(phase == "first" || phase == "relaunch")
            require(token != null && Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(token))
            return AppAcceptanceMode(profile, phase, token)
        }
    }
}

/** A deterministic two-second stereo probe shared by the native suite and the launched app. */
internal object StudioAudioProbe {
    const val FRAMES = 96_000
    fun original(): ByteArray {
        val file = ArrayOutput()
        val samples = FloatArray(FRAMES * 2)
        for (i in 0 until FRAMES) {
            val wave = sin(2 * PI * 440 * i / 48_000).toFloat()
            samples[2 * i] = wave * .3f
            samples[2 * i + 1] = wave * -.15f
        }
        IosWav.FloatWriter(file, FRAMES.toLong()).apply { write(samples); finish() }
        return file.toByteArray()
    }

    fun verifyExport(wav: WavAudio) {
        check(wav.info == WavInfo(48_000, 2, FRAMES.toLong(), 24, false))
        val samples = wav.samples
        check(samples.size == FRAMES * 2)
        var peak = 0f
        for (i in samples.indices step 2) {
            val left = samples[i]
            val right = samples[i + 1]
            // Allow 24-bit dither. A silent, swapped, inverted or duplicated channel fails.
            check(abs(left + 2f * right) < .0001f) { "Stereo probe mismatch at frame ${i / 2}" }
            peak = maxOf(peak, abs(left))
        }
        check(peak > .01f) { "The exported probe is silent" }
    }
}
