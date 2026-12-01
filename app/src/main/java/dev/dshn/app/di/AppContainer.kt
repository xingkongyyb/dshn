package dev.dshn.app.di

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import dev.dshn.app.AppViewModel
import dev.dshn.app.bridge.ConfirmationBroker
import dev.dshn.app.bridge.DeviceBridgeMcpServer
import dev.dshn.app.bridge.HostRootShellSession
import dev.dshn.app.bridge.RootAuthManager
import dev.dshn.app.bridge.VirtualDisplayController
import dev.dshn.app.bridge.WirelessAdbClient
import dev.dshn.app.bridge.WirelessAdbPairingCoordinator
import dev.dshn.app.data.AndroidClipboardHelper
import dev.dshn.app.data.ClipboardHelper
import dev.dshn.app.data.SettingsStore
import dev.dshn.app.data.StatusBannerBus
import dev.dshn.app.runtime.ContainerLauncher
import dev.dshn.app.runtime.DeepSeekAccountManager
import dev.dshn.app.runtime.EnvManager
import dev.dshn.app.runtime.EnvironmentCoordinator
import dev.dshn.app.runtime.RuntimeController
import dev.dshn.app.runtime.RuntimeSessionCoordinator
import dev.dshn.app.runtime.TerminalPtySession
import dev.dshn.app.runtime.VoiceManager
import dev.dshn.app.security.AuditLogger
import dev.dshn.feature.bridge.DeviceBridgeViewModel
import dev.dshn.feature.chat.ChatViewModel
import dev.dshn.feature.settings.EnvironmentDiagnosticsViewModel
import dev.dshn.feature.settings.SettingsViewModel
import dev.dshn.feature.setup.SetupViewModel
import dev.dshn.feature.setup.shouldRequireInitialSetup
import dev.dshn.feature.terminal.TerminalViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Explicit constructor-injection composition root for the `:app` process.
 * Instantiated lazily by [dev.dshn.app.DshnApplication] so `:runtime` process startups
 * never spin up UI coordinators or duplicate the device bridge server.
 */
class AppContainer(application: Application) {

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val containerLauncher: ContainerLauncher = ContainerLauncher(application)
    val settingsStore: SettingsStore = SettingsStore(application)
    val auditLogger: AuditLogger = AuditLogger(application.filesDir)
    val envManager: EnvManager = EnvManager(application, containerLauncher)
    val adbClient: WirelessAdbClient = WirelessAdbClient(application)
    val rootAuthManager: RootAuthManager = RootAuthManager(auditLogger)
    val confirmationBroker: ConfirmationBroker = ConfirmationBroker(application)
    val statusBannerBus: StatusBannerBus = StatusBannerBus(settingsStore)
    val clipboardHelper: ClipboardHelper = AndroidClipboardHelper(application, statusBannerBus)
    val deepSeekAccountManager: DeepSeekAccountManager by lazy {
        DeepSeekAccountManager(
            settingsStore = settingsStore,
            statusBannerBus = statusBannerBus,
            callbackScheme = application.getString(dev.dshn.app.R.string.dshn_deep_link_scheme)
        )
    }

    val virtualDisplayController: VirtualDisplayController by lazy {
        VirtualDisplayController(
            context = application,
            scope = appScope,
            settingsStore = settingsStore,
            adbClient = adbClient,
            rootAuthManager = rootAuthManager,
            auditLogger = auditLogger
        )
    }

    val deviceBridgeServer: DeviceBridgeMcpServer by lazy {
        DeviceBridgeMcpServer(
            context = application,
            scope = appScope,
            settingsStore = settingsStore,
            auditLogger = auditLogger,
            confirmationBroker = confirmationBroker,
            adbClient = adbClient,
            rootAuthManager = rootAuthManager,
            virtualDisplayController = virtualDisplayController
        )
    }

    val runtimeController: RuntimeController = RuntimeController(application, appScope)
    val terminalPty: TerminalPtySession = TerminalPtySession(containerLauncher, appScope)
    val hostRootShell: HostRootShellSession = HostRootShellSession(rootAuthManager, appScope)

    val environmentCoordinator: EnvironmentCoordinator = EnvironmentCoordinator(
        envManager = envManager,
        settingsStore = settingsStore,
        runtimeController = runtimeController,
        terminalPty = terminalPty,
        statusBannerBus = statusBannerBus,
        scope = appScope
    )

    val runtimeSessionCoordinator: RuntimeSessionCoordinator = RuntimeSessionCoordinator(
        runtimeController = runtimeController,
        settingsStore = settingsStore,
        environmentCoordinator = environmentCoordinator,
        statusBannerBus = statusBannerBus,
        scope = appScope
    )

    val voiceManager: VoiceManager = VoiceManager(
        context = application,
        runtimeController = runtimeController,
        containerLauncher = containerLauncher,
        settingsStore = settingsStore,
        statusBannerBus = statusBannerBus,
        scope = appScope
    )

    /**
     * Re-evaluates whether the first-run setup wizard is required using the latest persisted
     * settings, API key state, and rootfs readiness. Called on every Activity launch so finishing
     * setup and reopening the app within the same process never loops back to the wizard.
     */
    fun resolveInitialSetupRequired(): Boolean {
        val (needSetup, markDone) = shouldRequireInitialSetup(
            settings = settingsStore.current(),
            hasApiKey = settingsStore.hasAnyModelCredential.value,
            rootfsReady = envManager.isRootfsReady()
        )
        if (markDone) {
            settingsStore.update { it.copy(onboardingCompleted = true) }
        }
        return needSetup
    }

    val appViewModelFactory: ViewModelProvider.Factory = AppViewModel.Factory(
        settingsStore = settingsStore,
        statusBannerBus = statusBannerBus,
        runtimeSessionCoordinator = runtimeSessionCoordinator,
        confirmationBroker = confirmationBroker
    )

    val setupViewModelFactory: ViewModelProvider.Factory by lazy {
        SetupViewModel.Factory(
            settingsStore = settingsStore,
            environmentCoordinator = environmentCoordinator,
            runtimeSessionCoordinator = runtimeSessionCoordinator,
            deepSeekAccountManager = deepSeekAccountManager,
            clipboardHelper = clipboardHelper,
            statusBannerBus = statusBannerBus
        )
    }

    val chatViewModelFactory: ViewModelProvider.Factory = ChatViewModel.Factory(
        settingsStore = settingsStore,
        runtimeSessionCoordinator = runtimeSessionCoordinator,
        environmentCoordinator = environmentCoordinator,
        voiceManager = voiceManager,
        clipboardHelper = clipboardHelper,
        statusBannerBus = statusBannerBus
    )

    val terminalViewModelFactory: ViewModelProvider.Factory by lazy {
        TerminalViewModel.Factory(
            settingsStore = settingsStore,
            environmentCoordinator = environmentCoordinator,
            runtimeSessionCoordinator = runtimeSessionCoordinator,
            terminalPty = terminalPty,
            hostRootShell = hostRootShell,
            rootAuthManager = rootAuthManager,
            statusBannerBus = statusBannerBus
        )
    }

    val deviceBridgeViewModelFactory: ViewModelProvider.Factory by lazy {
        DeviceBridgeViewModel.Factory(
            settingsStore = settingsStore,
            deviceBridgeServer = deviceBridgeServer,
            adbClient = adbClient,
            rootAuthManager = rootAuthManager,
            virtualDisplayController = virtualDisplayController,
            auditLogger = auditLogger,
            clipboardHelper = clipboardHelper,
            statusBannerBus = statusBannerBus
        )
    }

    val settingsViewModelFactory: ViewModelProvider.Factory by lazy {
        SettingsViewModel.Factory(
            settingsStore = settingsStore,
            runtimeSessionCoordinator = runtimeSessionCoordinator,
            environmentCoordinator = environmentCoordinator,
            deepSeekAccountManager = deepSeekAccountManager,
            rootAuthManager = rootAuthManager,
            auditLogger = auditLogger,
            clipboardHelper = clipboardHelper,
            statusBannerBus = statusBannerBus
        )
    }

    val envDiagnosticsViewModelFactory: ViewModelProvider.Factory by lazy {
        EnvironmentDiagnosticsViewModel.Factory(
            settingsStore = settingsStore,
            envManager = envManager,
            environmentCoordinator = environmentCoordinator,
            runtimeSessionCoordinator = runtimeSessionCoordinator,
            rootAuthManager = rootAuthManager,
            auditLogger = auditLogger,
            clipboardHelper = clipboardHelper,
            statusBannerBus = statusBannerBus,
            cacheDir = application.cacheDir
        )
    }

    init {
        WirelessAdbPairingCoordinator.attach(adbClient, settingsStore, auditLogger)
        val initialSetupRequired = resolveInitialSetupRequired()

        runtimeController.bind()

        // Critical runtime-boot path: start Device Bridge transport (binds loopback HTTP + UDS
        // immediately) and launch container/runtime initialization without waiting for su probing.
        appScope.launch(Dispatchers.IO) {
            runCatching { deviceBridgeServer.start() }
            runCatching { settingsStore.ensureContainerConfigSynced() }
            environmentCoordinator.initializeOnStartup(setupRequired = initialSetupRequired)
        }
        appScope.launch(Dispatchers.IO) {
            runtimeSessionCoordinator.refreshApiKeyMaskSync()
        }
        appScope.launch(Dispatchers.IO) {
            runCatching { rootAuthManager.probeEnvironment(settingsStore.current().customSuBinaryPath) }
        }
    }
}
