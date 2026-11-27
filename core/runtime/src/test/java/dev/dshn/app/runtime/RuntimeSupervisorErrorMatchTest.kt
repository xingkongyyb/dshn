package dev.dshn.app.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeSupervisorErrorMatchTest {
    @Test
    fun recognizesAlreadyActiveSessionErrors() {
        assertTrue(RuntimeSupervisor.isSessionAlreadyActiveError("session is already active: sess-123"))
        assertTrue(RuntimeSupervisor.isSessionAlreadyActiveError("Session already open"))
        assertTrue(RuntimeSupervisor.isSessionAlreadyActiveError("SessionAlreadyOwnedError: already owned"))
        assertFalse(RuntimeSupervisor.isSessionAlreadyActiveError("session cwd does not match: /root"))
        assertFalse(RuntimeSupervisor.isSessionAlreadyActiveError(null))
    }

    @Test
    fun recognizesSessionNotActiveErrorsForIdempotentClose() {
        assertTrue(RuntimeSupervisor.isSessionNotActiveError("unknown session: sess-123"))
        assertTrue(RuntimeSupervisor.isSessionNotActiveError("Session not found"))
        assertTrue(RuntimeSupervisor.isSessionNotActiveError("session is not active"))
        assertFalse(RuntimeSupervisor.isSessionNotActiveError("permission denied"))
        assertFalse(RuntimeSupervisor.isSessionNotActiveError(""))
    }
}
