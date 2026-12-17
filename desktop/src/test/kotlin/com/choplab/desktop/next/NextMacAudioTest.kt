package com.choplab.desktop.next

import com.choplab.desktop.audio.MacMicrophonePermission
import com.choplab.jvm.FileAssetStore
import com.choplab.jvm.MicInput
import com.choplab.jvm.VoiceTakes
import javax.sound.sampled.*
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

class NextMacAudioTest {
    @Test fun onlyStreamingLinesAreSelectableInTheirActualDirection() {
        val format = AudioFormat(48_000f, 16, 1, true, false)
        val capture = DataLine.Info(TargetDataLine::class.java, format)
        val playback = DataLine.Info(SourceDataLine::class.java, format)
        val controls = arrayOf(Port.Info.MICROPHONE, Port.Info.SPEAKER)
        assertFalse(NextMacAudio.hasAudioLine(controls, TargetDataLine::class.java))
        assertFalse(NextMacAudio.hasAudioLine(controls, SourceDataLine::class.java))
        assertFalse(NextMacAudio.hasAudioLine(arrayOf(playback), TargetDataLine::class.java))
        assertFalse(NextMacAudio.hasAudioLine(arrayOf(capture), SourceDataLine::class.java))
        assertTrue(NextMacAudio.hasAudioLine(arrayOf(Port.Info.SPEAKER, capture), TargetDataLine::class.java))
        assertTrue(NextMacAudio.hasAudioLine(arrayOf(Port.Info.MICROPHONE, playback), SourceDataLine::class.java))
    }

    @Test fun permissionGrantedAfterStopDoesNotStartCapture() = runBlocking<Unit> {
        val directory = java.nio.file.Files.createTempDirectory("next-cancelled-permission-")
        lateinit var takes: VoiceTakes
        var requests = 0
        var opens = 0
        val audio = NextMacAudio({ listOf(MacAudioEndpoint("default", "Default", { opens++; Input() }, { Sink() })) },
            permission = {
                requests++
                takes.cancelOpening()
                MacMicrophonePermission.Status.AUTHORIZED
            })
        audio.devices()
        takes = VoiceTakes(FileAssetStore(directory.resolve("assets")), directory.resolve("scratch"),
            usableDiskBytes = { 128L shl 20 }) { audio.openMicrophone() }
        try {
            assertEquals(VoiceTakes.Start.NO_INPUT, takes.start(1))
            withTimeout(5_000) { while (takes.inputBusy) delay(5) }
            assertEquals(1, requests)
            assertEquals(0, opens)
            assertTrue(audio.select(MacAudioSelection()) { true })
        } finally {
            takes.close()
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun selectedDevicesReachTheActualFactoriesAndSurviveRefresh() = runBlocking<Unit> {
        var microphone = ""
        var output = ""
        val inputs = listOf("input-a", "input-b").map { key -> MacAudioEndpoint(key, key, openInput = { microphone = key; Input() }) }
        val outputs = listOf("output-a", "output-b").map { key -> MacAudioEndpoint(key, key, openOutput = { output = key; Sink() }) }
        val audio = NextMacAudio({ inputs + outputs }, permission = { MacMicrophonePermission.Status.AUTHORIZED })
        val choices = audio.devices()
        val chosen = MacAudioSelection(choices.inputs[1].id, choices.outputs[1].id)
        var released = 0
        assertTrue(audio.select(chosen) { released++; true })
        assertEquals(choices, audio.devices())
        val input = assertNotNull(audio.openMicrophone())
        audio.openOutput().close()
        assertEquals("input-b", microphone)
        assertEquals("output-b", output)
        assertFalse(audio.select(chosen) { released++; true }, "Active input cannot be rerouted")
        assertEquals(1, released)
        input.close()
        assertTrue(audio.select(chosen) { released++; true }, "Explicit reconnect reuses the selected endpoints")
    }

    @Test fun permissionDenialDoesNotOpenInputAndUnknownIsNotReportedAsDenial() = runBlocking<Unit> {
        var opened = 0
        var permission = MacMicrophonePermission.Status.DENIED
        val audio = NextMacAudio({ listOf(MacAudioEndpoint("default", "Default", { opened++; Input() }, { Sink() })) },
            permission = { permission })
        audio.devices()
        assertNull(audio.openMicrophone())
        assertEquals(MacMicrophonePermission.Status.DENIED, audio.microphonePermission)
        permission = MacMicrophonePermission.Status.UNKNOWN
        assertNull(audio.openMicrophone())
        assertEquals(MacMicrophonePermission.Status.UNKNOWN, audio.microphonePermission)
        assertEquals(0, opened)
    }

    @Test fun openingAndFailedOutputReleaseDoNotChangeTheSelectedRoute() = runBlocking<Unit> {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val audio = NextMacAudio({ listOf(MacAudioEndpoint("default", "Default", {
            started.countDown(); proceed.await(5, TimeUnit.SECONDS); Input()
        }, { Sink() })) }, permission = { MacMicrophonePermission.Status.AUTHORIZED })
        audio.devices()
        val input = async(Dispatchers.IO) { audio.openMicrophone() }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertFalse(audio.select(MacAudioSelection()) { error("Opening input owns route") })
        proceed.countDown()
        input.await()?.close()
        assertFalse(audio.select(MacAudioSelection()) { false })
        assertEquals(MacAudioSelection(), audio.selection.value)
    }

    private class Input : MicInput {
        override val sampleRate = 48_000
        override fun read(buffer: FloatArray) = -1
        override fun stop() {}
        override fun close() {}
    }
    private class Sink : AudioSink {
        override val encoding = SinkEncoding.FLOAT32
        override fun write(bytes: ByteArray, offset: Int, length: Int) = length
        override fun close() {}
    }
}
