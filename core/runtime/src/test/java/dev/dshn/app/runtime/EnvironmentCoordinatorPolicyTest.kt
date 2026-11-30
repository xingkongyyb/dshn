package dev.dshn.app.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnvironmentCoordinatorPolicyTest {

    @Test
    fun autoStartsWhenOnboardingCompletedDuringExtraction() {
        assertTrue(
            shouldAutoStartAfterBundledInstall(
                wasRunning = false,
                autoStartIfReady = false,
                onboardingCompleted = true,
                hasApiKey = true,
                runtimeAlreadyUsable = false
            )
        )
    }

    @Test
    fun doesNotAutoStartBeforeSetupCompletedOrWithoutApiKey() {
        assertFalse(
            shouldAutoStartAfterBundledInstall(
                wasRunning = false,
                autoStartIfReady = false,
                onboardingCompleted = false,
                hasApiKey = true,
                runtimeAlreadyUsable = false
            )
        )
        assertFalse(
            shouldAutoStartAfterBundledInstall(
                wasRunning = true,
                autoStartIfReady = true,
                onboardingCompleted = true,
                hasApiKey = false,
                runtimeAlreadyUsable = false
            )
        )
        assertFalse(
            shouldAutoStartAfterBundledInstall(
                wasRunning = true,
                autoStartIfReady = true,
                onboardingCompleted = true,
                hasApiKey = true,
                runtimeAlreadyUsable = true
            )
        )
    }

    @Test
    fun needsUpgrade_whenRootfsMissing() {
        assertTrue(
            needsBundledEnvUpgrade(
                rootfsReady = false,
                currentBundledEnvVersion = "",
                targetBundleVersion = "0.3.3-u24.04.5-n24.22.3-dsh0.2.3-alpha.3-acp-glibc",
                installedDshVersion = "",
                bundledDshVersion = "0.2.3-alpha.3"
            )
        )
    }

    @Test
    fun needsUpgrade_whenOldManifestHasBlankBundledEnvVersion() {
        // Simulates an env installed by a pre-6d23ec1 APK that shipped DSH 0.2.2-rc.5: the
        // manifest never had a bundledEnvVersion field, so it round-trips as "".
        assertTrue(
            needsBundledEnvUpgrade(
                rootfsReady = true,
                currentBundledEnvVersion = "",
                targetBundleVersion = "0.3.3-u24.04.5-n24.22.3-dsh0.2.3-alpha.3-acp-glibc",
                installedDshVersion = "0.2.2-rc.5",
                bundledDshVersion = "0.2.3-alpha.3"
            )
        )
    }

    @Test
    fun needsUpgrade_whenVersionStringDiffers() {
        assertTrue(
            needsBundledEnvUpgrade(
                rootfsReady = true,
                currentBundledEnvVersion = "0.3.2-u24.04.5-n24.19.0-dsh0.2.2-rc.5-acp-glibc",
                targetBundleVersion = "0.3.3-u24.04.5-n24.22.3-dsh0.2.3-alpha.3-acp-glibc",
                installedDshVersion = "0.2.2-rc.5",
                bundledDshVersion = "0.2.3-alpha.3"
            )
        )
    }

    @Test
    fun noUpgrade_whenAlreadyAtTarget() {
        assertFalse(
            needsBundledEnvUpgrade(
                rootfsReady = true,
                currentBundledEnvVersion = "X",
                targetBundleVersion = "X",
                installedDshVersion = "0.2.3-alpha.3",
                bundledDshVersion = "0.2.3-alpha.3"
            )
        )
    }

    @Test
    fun noUpgrade_whenTargetBundleVersionBlank() {
        assertFalse(
            needsBundledEnvUpgrade(
                rootfsReady = true,
                currentBundledEnvVersion = "",
                targetBundleVersion = "",
                installedDshVersion = "0.2.2-rc.5",
                bundledDshVersion = "0.2.3-alpha.3"
            )
        )
    }

    @Test
    fun noUpgrade_whenInstalledDshIsNewerThanBundled() {
        // User already upgraded DSH online via EnvManager.upgradeDshToVersion to something newer
        // than what this APK bundles - never auto-downgrade that env.
        assertFalse(
            needsBundledEnvUpgrade(
                rootfsReady = true,
                currentBundledEnvVersion = "0.3.2-...-dsh0.2.2-rc.5-acp-glibc",
                targetBundleVersion = "0.3.3-...-dsh0.2.3-alpha.3-acp-glibc",
                installedDshVersion = "0.2.4",
                bundledDshVersion = "0.2.3-alpha.3"
            )
        )
    }

    @Test
    fun upgrades_whenInstalledDshIsOlderOrEqualToBundled() {
        assertTrue(
            needsBundledEnvUpgrade(
                rootfsReady = true,
                currentBundledEnvVersion = "0.3.2-...-dsh0.2.2-rc.5-acp-glibc",
                targetBundleVersion = "0.3.3-...-dsh0.2.3-alpha.3-acp-glibc",
                installedDshVersion = "0.2.3-alpha.3",
                bundledDshVersion = "0.2.3-alpha.3"
            )
        )
    }
}
