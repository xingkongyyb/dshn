package dev.dshn.app.runtime

import dev.dshn.app.acp.PermissionOption
import dev.dshn.app.data.AcpApprovalPolicy
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcpPermissionApprovalStoreTest {

    private val defaultOptions = listOf(
        PermissionOption(optionId = "allow-once", name = "Allow once", kind = "allow_once"),
        PermissionOption(optionId = "reject-once", name = "Reject", kind = "reject_once")
    )

    @Test
    fun recordsAndExtractsBashAndFileToolMetadata() {
        val store = AcpPermissionApprovalStore()
        val bashInput = Json.parseToJsonElement(
            """
            {
              "description": "List workspace files",
              "command": "ls -la",
              "workdir": "/root/project",
              "sandbox_permissions": "danger-full-access",
              "justification": "Need to run shell listing without Landlock"
            }
            """.trimIndent()
        )
        store.recordToolCall("sess-1", "call_001", "bash", bashInput)

        val meta = store.lookupToolCall("sess-1", "call_001")
        assertNotNull(meta)
        assertEquals("bash", meta!!.toolName)
        assertEquals("List workspace files", meta.summary)
        assertEquals("[/root/project] ls -la", meta.commandOrTarget)
        assertEquals("danger-full-access", meta.requestedSandboxMode)
        assertEquals("Need to run shell listing without Landlock", meta.justification)

        val writeInput = Json.parseToJsonElement(
            """{"file_path":"/etc/hosts","content":"127.0.0.1 localhost","sandbox_permissions":"danger-full-access","justification":"Update hosts"}"""
        )
        store.recordToolCall("sess-1", "call_002", "write", writeInput)
        val writeMeta = store.lookupToolCall("sess-1", "call_002")
        assertNotNull(writeMeta)
        assertEquals("write", writeMeta!!.toolName)
        assertEquals("/etc/hosts", writeMeta.commandOrTarget)
        assertEquals("Update hosts", writeMeta.justification)
    }

    @Test
    fun sessionAndToolGrantsAutoApproveOnlyMatchingScope() {
        val store = AcpPermissionApprovalStore()
        assertNull(
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.REMEMBER_IN_SESSION,
                sessionId = "sess-1",
                toolName = "bash",
                options = defaultOptions
            )
        )

        // Grant only bash in sess-1
        store.grantToolInSession("sess-1", "BASH")
        assertEquals(
            "allow-once",
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.REMEMBER_IN_SESSION,
                sessionId = "sess-1",
                toolName = "bash",
                options = defaultOptions
            )
        )
        // Other tools in sess-1 still prompt
        assertNull(
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.REMEMBER_IN_SESSION,
                sessionId = "sess-1",
                toolName = "write",
                options = defaultOptions
            )
        )
        // Same tool in a different session still prompts
        assertNull(
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.REMEMBER_IN_SESSION,
                sessionId = "sess-2",
                toolName = "bash",
                options = defaultOptions
            )
        )

        // Grant all in sess-1
        store.grantSessionAll("sess-1")
        assertEquals(
            "allow-once",
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.REMEMBER_IN_SESSION,
                sessionId = "sess-1",
                toolName = "write",
                options = defaultOptions
            )
        )
        assertTrue(store.snapshotForSession("sess-1").trustAll)
        assertFalse(store.snapshotForSession("sess-2").hasAnyGrant)

        // ASK_EVERY_TIME overrides remembered grants
        assertNull(
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.ASK_EVERY_TIME,
                sessionId = "sess-1",
                toolName = "bash",
                options = defaultOptions
            )
        )

        // Revoking removes auto-approval immediately
        store.clearSessionGrants("sess-1")
        assertNull(
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.REMEMBER_IN_SESSION,
                sessionId = "sess-1",
                toolName = "bash",
                options = defaultOptions
            )
        )
    }

    @Test
    fun autoApproveAllPolicyPrefersAllowAlwaysAndRejectsRejectOnlyOptions() {
        val store = AcpPermissionApprovalStore()
        val richOptions = listOf(
            PermissionOption("allow-once", "Allow once", "allow_once"),
            PermissionOption("allow-always", "Allow always", "allow_always"),
            PermissionOption("reject-once", "Reject", "reject_once")
        )
        assertEquals(
            "allow-always",
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.AUTO_APPROVE_ALL,
                sessionId = "any-session",
                toolName = null,
                options = richOptions
            )
        )

        val rejectOnly = listOf(PermissionOption("reject-once", "Reject", "reject_once"))
        assertNull(
            store.resolveAutoApproveOptionId(
                policy = AcpApprovalPolicy.AUTO_APPROVE_ALL,
                sessionId = "any-session",
                toolName = "bash",
                options = rejectOnly
            )
        )
    }

    @Test
    fun toolCallCacheIsBoundedPerSession() {
        val store = AcpPermissionApprovalStore()
        for (i in 1..200) {
            store.recordToolCall("sess-1", "call_$i", "bash", null)
        }
        assertNull(store.lookupToolCall("sess-1", "call_1"))
        assertNotNull(store.lookupToolCall("sess-1", "call_200"))
    }
}
