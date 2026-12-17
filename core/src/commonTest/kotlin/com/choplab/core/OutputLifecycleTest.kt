package com.choplab.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OutputLifecycleTest {
    @Test fun aQuickReturnStillReplacesTheDeviceAndIgnoresLateFailures() {
        val output = OutputLifecycle()
        val first = checkNotNull(output.requested)
        assertFalse(output.reattach())
        assertSame(first, output.requested)
        output.release()
        output.fail(first)
        assertNull(output.requested)
        assertFalse(output.reattach(onlyAfterFault = true))
        assertTrue(output.reattach())
        val second = checkNotNull(output.requested)
        assertNotSame(first, second)
        output.fail(first)
        assertSame(second, output.requested)
        assertFalse(output.reattach(onlyAfterFault = true))
    }

    @Test fun automaticRecoveryCanOnlyRetryTheCurrentFault() {
        val output = OutputLifecycle()
        val first = checkNotNull(output.requested)
        output.fail(first)
        assertNull(output.requested)
        assertTrue(output.reattach(onlyAfterFault = true))
        val retry = checkNotNull(output.requested)
        assertNotSame(first, retry)
        assertFalse(output.reattach(onlyAfterFault = true))
        output.fail(retry)
        output.release()
        assertFalse(output.reattach(onlyAfterFault = true))
        assertNull(output.requested)
    }
}
