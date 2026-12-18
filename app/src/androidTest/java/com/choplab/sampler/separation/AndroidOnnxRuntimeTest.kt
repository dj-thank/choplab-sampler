package com.choplab.sampler.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.FloatBuffer

/** Runs on the regular debug emulator without downloading a separation model. */
@RunWith(AndroidJUnit4::class)
class AndroidOnnxRuntimeTest {
    @Test
    fun packagedJniRoundTripsSamplesWithTelemetryDisabled() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val authority = "${context.packageName}.onnxruntime_telemetry_initializer"
        assertNull(context.packageManager.resolveContentProvider(authority, 0))
        assertEquals("1", Os.getenv("ORT_DISABLE_TELEMETRY"))

        // Match the separation worker and leave the process-wide environment open.
        val environment = OrtEnvironment.getEnvironment().also { it.setTelemetry(false) }
        assertEquals("1.32.0", environment.version)
        val samples = floatArrayOf(0.25f, -0.5f)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(samples), longArrayOf(1, 2)).use { tensor ->
            val output = FloatArray(samples.size)
            tensor.floatBuffer.get(output)
            assertArrayEquals(samples, output, 0f)
        }
    }
}
