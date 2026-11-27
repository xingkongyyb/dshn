package dev.dshn.app.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastChatPolicyTest {

    @Test
    fun allowsFastChatOnlyDuringInitialColdStartWindow() {
        assertTrue(
            RuntimeSessionCoordinator.shouldUseFastChatFallback(
                runtimeState = RuntimeLifecycleState.STARTING,
                hasEverAttachedAcpSession = false,
                sessionAttached = false,
                activeSessionId = null,
                sessionTransitionInProgress = false,
                isEnvInstallBusy = false,
                isRootfsReady = true,
                hasApiKey = true,
                nativeCoreAvailable = true,
                trimmedInput = "你好"
            )
        )
    }

    @Test
    fun blocksFastChatWhenSwitchingOrCreatingOrClosingOrRestartingSessions() {
        // Switching sessions while busy must NEVER route to Rust Fast Chat
        assertFalse(
            RuntimeSessionCoordinator.shouldUseFastChatFallback(
                runtimeState = RuntimeLifecycleState.HEALTHY,
                hasEverAttachedAcpSession = true,
                sessionAttached = false,
                activeSessionId = "sess-old",
                sessionTransitionInProgress = true,
                isEnvInstallBusy = false,
                isRootfsReady = true,
                hasApiKey = true,
                nativeCoreAvailable = true,
                trimmedInput = "切换期间发消息"
            )
        )

        // Even if runtime is STARTING during an explicit switch/restart before first attach
        assertFalse(
            RuntimeSessionCoordinator.shouldUseFastChatFallback(
                runtimeState = RuntimeLifecycleState.STARTING,
                hasEverAttachedAcpSession = false,
                sessionAttached = false,
                activeSessionId = null,
                sessionTransitionInProgress = true,
                isEnvInstallBusy = false,
                isRootfsReady = true,
                hasApiKey = true,
                nativeCoreAvailable = true,
                trimmedInput = "重启或切换中"
            )
        )

        // After first ACP session has attached, subsequent runtime restarts must NOT bypass ACP
        assertFalse(
            RuntimeSessionCoordinator.shouldUseFastChatFallback(
                runtimeState = RuntimeLifecycleState.STARTING,
                hasEverAttachedAcpSession = true,
                sessionAttached = false,
                activeSessionId = null,
                sessionTransitionInProgress = false,
                isEnvInstallBusy = false,
                isRootfsReady = true,
                hasApiKey = true,
                nativeCoreAvailable = true,
                trimmedInput = "重启后再发消息"
            )
        )
    }

    @Test
    fun blocksFastChatDuringEnvInstallStoppedErrorOrSlashCommand() {
        // Bundled environment installing
        assertFalse(
            RuntimeSessionCoordinator.shouldUseFastChatFallback(
                runtimeState = RuntimeLifecycleState.STARTING,
                hasEverAttachedAcpSession = false,
                sessionAttached = false,
                activeSessionId = null,
                sessionTransitionInProgress = false,
                isEnvInstallBusy = true,
                isRootfsReady = true,
                hasApiKey = true,
                nativeCoreAvailable = true,
                trimmedInput = "安装中"
            )
        )

        // Rootfs not ready
        assertFalse(
            RuntimeSessionCoordinator.shouldUseFastChatFallback(
                runtimeState = RuntimeLifecycleState.STARTING,
                hasEverAttachedAcpSession = false,
                sessionAttached = false,
                activeSessionId = null,
                sessionTransitionInProgress = false,
                isEnvInstallBusy = false,
                isRootfsReady = false,
                hasApiKey = true,
                nativeCoreAvailable = true,
                trimmedInput = "未初始化"
            )
        )

        // Stopped / Stopping / Error states
        for (state in listOf(
            RuntimeLifecycleState.STOPPED,
            RuntimeLifecycleState.STOPPING,
            RuntimeLifecycleState.ERROR,
            RuntimeLifecycleState.HEALTHY,
            RuntimeLifecycleState.DEGRADED
        )) {
            assertFalse(
                "Expected false for state=$state",
                RuntimeSessionCoordinator.shouldUseFastChatFallback(
                    runtimeState = state,
                    hasEverAttachedAcpSession = false,
                    sessionAttached = false,
                    activeSessionId = null,
                    sessionTransitionInProgress = false,
                    isEnvInstallBusy = false,
                    isRootfsReady = true,
                    hasApiKey = true,
                    nativeCoreAvailable = true,
                    trimmedInput = "hello"
                )
            )
        }

        // Slash command
        assertFalse(
            RuntimeSessionCoordinator.shouldUseFastChatFallback(
                runtimeState = RuntimeLifecycleState.STARTING,
                hasEverAttachedAcpSession = false,
                sessionAttached = false,
                activeSessionId = null,
                sessionTransitionInProgress = false,
                isEnvInstallBusy = false,
                isRootfsReady = true,
                hasApiKey = true,
                nativeCoreAvailable = true,
                trimmedInput = "/status"
            )
        )
    }
}
