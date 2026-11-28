package dev.dshn.app.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import dev.dshn.app.data.AdbTransportMode
import dev.dshn.app.data.SettingsStore
import dev.dshn.app.security.AuditLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

enum class AdbPairingStage {
    IDLE,
    SEARCHING,
    PAIRING_SERVICE_FOUND,
    PAIRING,
    CONNECTING,
    PAIRED_AND_CONNECTED,
    PAIRED_ONLY,
    ERROR
}

data class AdbPairingUiState(
    val serviceRunning: Boolean = false,
    val stage: AdbPairingStage = AdbPairingStage.IDLE,
    val pairingHost: String? = null,
    val pairingPort: Int = 0,
    val connectedEndpoint: String? = null,
    val deviceGuid: String? = null,
    val message: String = "",
    val isError: Boolean = false
)

/**
 * Process-local coordinator bridging [WirelessAdbPairingService] and [dev.dshn.feature.bridge.DeviceBridgeViewModel].
 */
object WirelessAdbPairingCoordinator {
    @Volatile
    private var attachedAdbClient: WirelessAdbClient? = null
    @Volatile
    private var attachedSettingsStore: SettingsStore? = null
    @Volatile
    private var attachedAuditLogger: AuditLogger? = null

    private val _state = MutableStateFlow(AdbPairingUiState())
    val state: StateFlow<AdbPairingUiState> = _state.asStateFlow()

    fun attach(
        adbClient: WirelessAdbClient,
        settingsStore: SettingsStore,
        auditLogger: AuditLogger
    ) {
        attachedAdbClient = adbClient
        attachedSettingsStore = settingsStore
        attachedAuditLogger = auditLogger
    }

    internal fun adbClient(ctx: Context): WirelessAdbClient =
        attachedAdbClient ?: WirelessAdbClient(ctx.applicationContext).also { attachedAdbClient = it }

    internal fun settingsStore(ctx: Context): SettingsStore =
        attachedSettingsStore ?: SettingsStore(ctx.applicationContext).also { attachedSettingsStore = it }

    internal fun auditLogger(ctx: Context): AuditLogger =
        attachedAuditLogger ?: AuditLogger(ctx.applicationContext.filesDir).also { attachedAuditLogger = it }

    internal fun updateState(transform: (AdbPairingUiState) -> AdbPairingUiState) {
        _state.value = transform(_state.value)
    }

    fun resetStatus() {
        val running = _state.value.serviceRunning
        _state.value = AdbPairingUiState(
            serviceRunning = running,
            stage = if (running) AdbPairingStage.SEARCHING else AdbPairingStage.IDLE
        )
    }

    /**
     * Performs SPAKE2+TLS pairing and attempts automatic connection to the device's
     * `_adb-tls-connect._tcp.` endpoint, persisting the connected endpoint on success.
     */
    suspend fun pairAndAutoConnect(
        adbClient: WirelessAdbClient,
        settingsStore: SettingsStore,
        auditLogger: AuditLogger,
        host: String,
        port: Int,
        pairingCode: String
    ): AdbPairingUiState {
        val cleanHost = host.trim()
        val cleanCode = pairingCode.filter { it.isDigit() }.ifBlank { pairingCode.trim() }
        updateState {
            it.copy(
                stage = AdbPairingStage.PAIRING,
                pairingHost = cleanHost,
                pairingPort = port,
                message = "正在与 $cleanHost:$port 进行无线调试配对…",
                isError = false
            )
        }
        adbClient.acquireDiscovery(DISCOVERY_OWNER_PAIR)
        return try {
            val pairRes = adbClient.pair(cleanHost, port, cleanCode)
            pairRes.fold(
                onSuccess = { paired ->
                    auditLogger.log(
                        "adb",
                        "pair",
                        "allowed",
                        "Paired wireless ADB $cleanHost:$port",
                        "guid=${paired.deviceGuid}"
                    )
                    updateState {
                        it.copy(
                            stage = AdbPairingStage.CONNECTING,
                            pairingHost = cleanHost,
                            pairingPort = port,
                            deviceGuid = paired.deviceGuid,
                            message = "配对成功，正在自动连接本机无线调试端口…",
                            isError = false
                        )
                    }
                    val connectEp = adbClient.awaitConnectEndpoint(preferredHost = cleanHost, timeoutMs = 6_500L)
                    if (connectEp != null) {
                        val probe = adbClient.probeConnect(connectEp.host, connectEp.port, AdbTransportMode.TLS)
                        probe.fold(
                            onSuccess = { detail ->
                                val epText = "${connectEp.host}:${connectEp.port}"
                                settingsStore.update { s ->
                                    s.copy(
                                        lastAdbEndpoint = epText,
                                        adbTransportMode = AdbTransportMode.AUTO
                                    )
                                }
                                auditLogger.log(
                                    "adb",
                                    "auto_connect",
                                    "auto_allowed",
                                    "Connected wireless ADB $epText after pairing",
                                    detail
                                )
                                val done = _state.value.copy(
                                    stage = AdbPairingStage.PAIRED_AND_CONNECTED,
                                    connectedEndpoint = epText,
                                    deviceGuid = paired.deviceGuid,
                                    message = "配对并连接成功：$epText ($detail)",
                                    isError = false
                                )
                                _state.value = done
                                done
                            },
                            onFailure = { err ->
                                val epText = "${connectEp.host}:${connectEp.port}"
                                settingsStore.update { s ->
                                    s.copy(
                                        lastAdbEndpoint = epText,
                                        adbTransportMode = AdbTransportMode.AUTO
                                    )
                                }
                                val partial = _state.value.copy(
                                    stage = AdbPairingStage.PAIRED_ONLY,
                                    connectedEndpoint = epText,
                                    deviceGuid = paired.deviceGuid,
                                    message = "配对成功，已发现端口 $epText，但校验未通过：${err.message}",
                                    isError = false
                                )
                                _state.value = partial
                                partial
                            }
                        )
                    } else {
                        val partial = _state.value.copy(
                            stage = AdbPairingStage.PAIRED_ONLY,
                            deviceGuid = paired.deviceGuid,
                            message = "配对成功（${paired.deviceGuid.ifBlank { "已授权" }}）！请保持「无线调试」开启，返回 DSHN 点「扫描」连接调试端口。",
                            isError = false
                        )
                        _state.value = partial
                        partial
                    }
                },
                onFailure = { err ->
                    val errMsg = err.message ?: err.javaClass.simpleName
                    auditLogger.log("adb", "pair", "error", "Failed wireless ADB pair $cleanHost:$port", errMsg)
                    val failed = _state.value.copy(
                        stage = AdbPairingStage.ERROR,
                        pairingHost = cleanHost,
                        pairingPort = port,
                        message = "配对失败：$errMsg",
                        isError = true
                    )
                    _state.value = failed
                    failed
                }
            )
        } finally {
            adbClient.releaseDiscovery(DISCOVERY_OWNER_PAIR)
        }
    }

    private const val DISCOVERY_OWNER_PAIR = "pair_auto_connect"
}

/**
 * Foreground notification-reply service enabling PC-free on-device Wireless Debugging pairing.
 *
 * While the user opens Android Settings › Developer options › Wireless debugging ›
 * "Pair device with pairing code", this service discovers `_adb-tls-pairing._tcp.` via NSD
 * and posts a notification with a Direct Reply input so the user can enter the 6-digit code
 * without dismissing Android's pairing dialog.
 */
class WirelessAdbPairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var discoveryJob: Job? = null
    private var pairingJob: Job? = null
    @Volatile
    private var activePairingEndpoint: DiscoveredAdbEndpoint? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPairingSession()
                return START_NOT_STICKY
            }
            ACTION_REPLY -> {
                handleReplyIntent(intent)
                return START_NOT_STICKY
            }
            else -> {
                startPairingSession()
                return START_NOT_STICKY
            }
        }
    }

    private fun startPairingSession() {
        val adbClient = WirelessAdbPairingCoordinator.adbClient(this)
        WirelessAdbPairingCoordinator.updateState {
            AdbPairingUiState(
                serviceRunning = true,
                stage = AdbPairingStage.SEARCHING,
                message = "正在监听无线调试配对服务… 请前往 开发者选项 › 无线调试 › 使用配对码配对设备"
            )
        }
        startForegroundCompat(buildSearchingNotification())
        adbClient.acquireDiscovery(DISCOVERY_OWNER_SERVICE)

        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            adbClient.endpoints.collectLatest { eps ->
                val pairingEp = eps.lastOrNull { it.serviceType == WirelessAdbClient.SERVICE_PAIRING }
                val stage = WirelessAdbPairingCoordinator.state.value.stage
                if (pairingEp != null) {
                    val changed = activePairingEndpoint?.host != pairingEp.host ||
                        activePairingEndpoint?.port != pairingEp.port
                    activePairingEndpoint = pairingEp
                    if (stage != AdbPairingStage.PAIRING &&
                        stage != AdbPairingStage.CONNECTING &&
                        stage != AdbPairingStage.PAIRED_AND_CONNECTED
                    ) {
                        WirelessAdbPairingCoordinator.updateState {
                            it.copy(
                                serviceRunning = true,
                                stage = AdbPairingStage.PAIRING_SERVICE_FOUND,
                                pairingHost = pairingEp.host,
                                pairingPort = pairingEp.port,
                                message = "已发现配对端口 ${pairingEp.host}:${pairingEp.port}，请下拉通知栏输入 6 位配对码",
                                isError = false
                            )
                        }
                        if (changed || stage == AdbPairingStage.SEARCHING) {
                            notify(buildPairingFoundNotification(pairingEp, errorHint = null))
                        }
                    }
                } else if (stage == AdbPairingStage.PAIRING_SERVICE_FOUND) {
                    activePairingEndpoint = null
                    WirelessAdbPairingCoordinator.updateState {
                        it.copy(
                            serviceRunning = true,
                            stage = AdbPairingStage.SEARCHING,
                            pairingHost = null,
                            pairingPort = 0,
                            message = "配对窗口已关闭，等待重新打开「使用配对码配对设备」…",
                            isError = false
                        )
                    }
                    notify(buildSearchingNotification())
                }
            }
        }
    }

    private fun handleReplyIntent(intent: Intent) {
        val inputBundle = RemoteInput.getResultsFromIntent(intent)
        val rawCode = inputBundle?.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
        val host = intent.getStringExtra(EXTRA_HOST) ?: activePairingEndpoint?.host
        val port = intent.getIntExtra(EXTRA_PORT, activePairingEndpoint?.port ?: 0)

        if (rawCode.isBlank() || host.isNullOrBlank() || port !in 1..65535) {
            val ep = activePairingEndpoint
            if (ep != null) {
                notify(buildPairingFoundNotification(ep, errorHint = "请输入有效的 6 位配对码"))
            }
            return
        }

        if (pairingJob?.isActive == true) return
        notify(buildProgressNotification("正在与 $host:$port 配对…"))

        pairingJob = scope.launch {
            val adbClient = WirelessAdbPairingCoordinator.adbClient(this@WirelessAdbPairingService)
            val settingsStore = WirelessAdbPairingCoordinator.settingsStore(this@WirelessAdbPairingService)
            val auditLogger = WirelessAdbPairingCoordinator.auditLogger(this@WirelessAdbPairingService)
            val result = WirelessAdbPairingCoordinator.pairAndAutoConnect(
                adbClient = adbClient,
                settingsStore = settingsStore,
                auditLogger = auditLogger,
                host = host,
                port = port,
                pairingCode = rawCode
            )
            when (result.stage) {
                AdbPairingStage.PAIRED_AND_CONNECTED,
                AdbPairingStage.PAIRED_ONLY -> {
                    val doneTitle = if (result.stage == AdbPairingStage.PAIRED_AND_CONNECTED) {
                        "无线 ADB 配对并连接成功"
                    } else {
                        "无线 ADB 配对成功"
                    }
                    postCompletionNotification(doneTitle, result.message)
                    stopPairingSession(keepFinalState = true)
                }
                else -> {
                    val ep = activePairingEndpoint ?: DiscoveredAdbEndpoint(
                        serviceName = "adb-pair",
                        serviceType = WirelessAdbClient.SERVICE_PAIRING,
                        host = host,
                        port = port
                    )
                    notify(buildPairingFoundNotification(ep, errorHint = result.message))
                }
            }
        }
    }

    private fun stopPairingSession(keepFinalState: Boolean = false) {
        discoveryJob?.cancel()
        discoveryJob = null
        pairingJob?.cancel()
        pairingJob = null
        activePairingEndpoint = null
        WirelessAdbPairingCoordinator.adbClient(this).releaseDiscovery(DISCOVERY_OWNER_SERVICE)
        WirelessAdbPairingCoordinator.updateState { prev ->
            if (keepFinalState) {
                prev.copy(serviceRunning = false)
            } else {
                prev.copy(
                    serviceRunning = false,
                    stage = if (prev.stage == AdbPairingStage.SEARCHING || prev.stage == AdbPairingStage.PAIRING_SERVICE_FOUND) {
                        AdbPairingStage.IDLE
                    } else {
                        prev.stage
                    }
                )
            }
        }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        discoveryJob?.cancel()
        pairingJob?.cancel()
        runCatching {
            WirelessAdbPairingCoordinator.adbClient(this).releaseDiscovery(DISCOVERY_OWNER_SERVICE)
        }
        WirelessAdbPairingCoordinator.updateState { it.copy(serviceRunning = false) }
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "无线 ADB 免电脑配对",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "在系统「使用配对码配对设备」界面下拉通知栏直接输入 6 位配对码完成授权"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun notify(notification: Notification) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun postCompletionNotification(title: String, body: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPi = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                1003,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setOngoing(false)
            .apply { if (contentPi != null) setContentIntent(contentPi) }
            .build()
        runCatching { nm.notify(COMPLETION_NOTIFICATION_ID, n) }
    }

    private fun stopAction(): NotificationCompat.Action {
        val stopIntent = Intent(this, WirelessAdbPairingService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this,
            1001,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Action.Builder(0, "停止监听", stopPi).build()
    }

    private fun buildSearchingNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("正在监听无线调试配对服务…")
            .setContentText("打开 开发者选项 › 无线调试 › 使用配对码配对设备")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "请前往系统设置 › 开发者选项 › 无线调试，开启「无线调试」后点击「使用配对码配对设备」。发现配对端口后本通知会弹出配对码输入框。"
                )
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(stopAction())
            .build()
    }

    private fun buildPairingFoundNotification(ep: DiscoveredAdbEndpoint, errorHint: String?): Notification {
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel("输入 6 位配对码")
            .build()
        val replyIntent = Intent(this, WirelessAdbPairingService::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_HOST, ep.host)
            putExtra(EXTRA_PORT, ep.port)
        }
        val replyPi = PendingIntent.getService(
            this,
            1002,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val replyAction = NotificationCompat.Action.Builder(0, "输入配对码", replyPi)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()
        val body = if (!errorHint.isNullOrBlank()) {
            "$errorHint\n目标：${ep.host}:${ep.port}，请重新点击下方「输入配对码」"
        } else {
            "已发现配对端口 ${ep.host}:${ep.port}。请勿关闭系统配对弹窗，直接点「输入配对码」填入 6 位数字并发送。"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(if (errorHint.isNullOrBlank()) "已发现无线调试配对服务" else "配对未成功，请重试")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(false)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(replyAction)
            .addAction(stopAction())
            .build()
    }

    private fun buildProgressNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("无线 ADB 正在配对")
            .setContentText(text)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(stopAction())
            .build()
    }

    companion object {
        const val CHANNEL_ID = "dshn_adb_pairing"
        const val NOTIFICATION_ID = 4201
        const val COMPLETION_NOTIFICATION_ID = 4202

        const val ACTION_START = "dev.dshn.app.bridge.ACTION_ADB_PAIR_START"
        const val ACTION_STOP = "dev.dshn.app.bridge.ACTION_ADB_PAIR_STOP"
        const val ACTION_REPLY = "dev.dshn.app.bridge.ACTION_ADB_PAIR_REPLY"

        const val KEY_PAIRING_CODE = "adb_pairing_code"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"

        private const val DISCOVERY_OWNER_SERVICE = "pairing_service"

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, WirelessAdbPairingService::class.java)
                .setAction(ACTION_START)
            context.applicationContext.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, WirelessAdbPairingService::class.java)
                .setAction(ACTION_STOP)
            runCatching { context.applicationContext.startService(intent) }
        }
    }
}
