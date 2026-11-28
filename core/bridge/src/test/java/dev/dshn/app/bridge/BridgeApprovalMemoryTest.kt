package dev.dshn.app.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeApprovalMemoryTest {

    @Test
    fun allowOnceAndDenyAreNeverRemembered() {
        val mem = BridgeApprovalMemory()
        mem.recordDecision("virtual_display", canRemember = true, decision = BridgeConfirmDecision.ALLOW_ONCE)
        mem.recordDecision("adb", canRemember = true, decision = BridgeConfirmDecision.DENY)

        assertFalse(mem.isAutoApproved("virtual_display", canRemember = true))
        assertFalse(mem.isAutoApproved("adb", canRemember = true))
        assertFalse(mem.snapshot().hasAnyGrant)
    }

    @Test
    fun groupGrantAutoApprovesOnlySameGroupUntilCleared() {
        val mem = BridgeApprovalMemory()
        mem.recordDecision("virtual_display", canRemember = true, decision = BridgeConfirmDecision.ALLOW_GROUP_FOR_SESSION)

        assertTrue(mem.isAutoApproved("virtual_display", canRemember = true))
        assertFalse(mem.isAutoApproved("screen_control", canRemember = true))
        assertFalse(mem.isAutoApproved("adb", canRemember = true))

        mem.clear()
        assertFalse(mem.isAutoApproved("virtual_display", canRemember = true))
        assertFalse(mem.snapshot().hasAnyGrant)
    }

    @Test
    fun mandatoryRootConfirmationIsNeverAutoApprovedEvenWhenTrustAllGranted() {
        val mem = BridgeApprovalMemory()
        mem.recordDecision("virtual_display", canRemember = true, decision = BridgeConfirmDecision.ALLOW_ALL_FOR_SESSION)

        assertTrue(mem.isAutoApproved("virtual_display", canRemember = true))
        assertTrue(mem.isAutoApproved("screen_control", canRemember = true))
        assertTrue(mem.isAutoApproved("adb", canRemember = true))
        assertTrue(mem.isAutoApproved("root_readonly", canRemember = true))

        // Mandatory confirmation actions MUST always prompt
        assertFalse(mem.isAutoApproved("device_root_exec", canRemember = false))
        assertFalse(mem.isAutoApproved("virtual_display", canRemember = false))
    }
}
