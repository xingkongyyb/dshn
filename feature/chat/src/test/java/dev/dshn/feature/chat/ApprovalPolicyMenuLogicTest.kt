package dev.dshn.feature.chat

import dev.dshn.app.data.AcpApprovalPolicy
import dev.dshn.app.runtime.SessionApprovalSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class ApprovalPolicyMenuLogicTest {

    @Test
    fun approvalChipLabelsReflectGlobalAndSessionStates() {
        assertEquals(
            "按需确认",
            approvalChipLabel(AcpApprovalPolicy.REMEMBER_IN_SESSION, SessionApprovalSnapshot(), isZh = true)
        )
        assertEquals(
            "Ask once",
            approvalChipLabel(AcpApprovalPolicy.REMEMBER_IN_SESSION, SessionApprovalSnapshot(), isZh = false)
        )
        assertEquals(
            "免确认 2 项",
            approvalChipLabel(
                AcpApprovalPolicy.REMEMBER_IN_SESSION,
                SessionApprovalSnapshot(trustAll = false, trustedTools = setOf("bash", "write")),
                isZh = true
            )
        )
        assertEquals(
            "本对话免确认",
            approvalChipLabel(
                AcpApprovalPolicy.REMEMBER_IN_SESSION,
                SessionApprovalSnapshot(trustAll = true),
                isZh = true
            )
        )
        assertEquals(
            "自动允许",
            approvalChipLabel(AcpApprovalPolicy.AUTO_APPROVE_ALL, SessionApprovalSnapshot(), isZh = true)
        )
        assertEquals(
            "逐次确认",
            approvalChipLabel(
                AcpApprovalPolicy.ASK_EVERY_TIME,
                SessionApprovalSnapshot(trustAll = true),
                isZh = true
            )
        )
    }
}
