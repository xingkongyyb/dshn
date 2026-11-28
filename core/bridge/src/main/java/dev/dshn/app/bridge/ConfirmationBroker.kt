package dev.dshn.app.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class BridgeConfirmDecision {
    DENY,
    ALLOW_ONCE,
    ALLOW_GROUP_FOR_SESSION,
    ALLOW_ALL_FOR_SESSION
}

data class BridgeConfirmOutcome(
    val allowed: Boolean,
    val auditDecision: String
)

data class BridgeSessionApprovalSnapshot(
    val trustAllNonMandatory: Boolean = false,
    val trustedGroups: Set<String> = emptySet()
) {
    val hasAnyGrant: Boolean get() = trustAllNonMandatory || trustedGroups.isNotEmpty()
}

data class PendingBridgeConfirmation(
    val id: String,
    val tool: String,
    val summary: String,
    val detail: String,
    val isRootAction: Boolean = false,
    val capabilityGroup: String = tool,
    val canRemember: Boolean = !isRootAction,
    val promptInjectionWarning: String =
        "Security warning: screen content from external apps is untrusted input. Verify this action before approving."
)

/**
 * Pure in-memory store for session-scoped Device Bridge confirmation approvals.
 * Mandatory confirmations (such as arbitrary custom Root commands or mutating system Root ops)
 * are never cached or auto-approved here.
 */
class BridgeApprovalMemory {
    private var trustAllNonMandatory: Boolean = false
    private val trustedGroups = LinkedHashSet<String>()

    @Synchronized
    fun isAutoApproved(capabilityGroup: String, canRemember: Boolean): Boolean {
        if (!canRemember) return false
        return trustAllNonMandatory || capabilityGroup in trustedGroups
    }

    @Synchronized
    fun recordDecision(capabilityGroup: String, canRemember: Boolean, decision: BridgeConfirmDecision) {
        if (!canRemember) return
        when (decision) {
            BridgeConfirmDecision.ALLOW_GROUP_FOR_SESSION -> {
                if (capabilityGroup.isNotBlank()) trustedGroups.add(capabilityGroup)
            }
            BridgeConfirmDecision.ALLOW_ALL_FOR_SESSION -> {
                trustAllNonMandatory = true
            }
            BridgeConfirmDecision.DENY,
            BridgeConfirmDecision.ALLOW_ONCE -> Unit
        }
    }

    @Synchronized
    fun clear() {
        trustAllNonMandatory = false
        trustedGroups.clear()
    }

    @Synchronized
    fun snapshot(): BridgeSessionApprovalSnapshot = BridgeSessionApprovalSnapshot(
        trustAllNonMandatory = trustAllNonMandatory,
        trustedGroups = trustedGroups.toSet()
    )
}

/**
 * Coordinates human confirmation for high-risk device operations
 * (tap, swipe, text input, global actions, ADB exec, Root exec). Serializes requests cleanly
 * and supports optional session-scoped remembering for non-mandatory operations.
 */
class ConfirmationBroker(private val context: Context) {
    private val queueMutex = Mutex()
    private val pendingDeferredLock = Any()
    private var activeDeferred: CompletableDeferred<BridgeConfirmDecision>? = null
    private val memory = BridgeApprovalMemory()

    private val _pending = MutableStateFlow<PendingBridgeConfirmation?>(null)
    val pending: StateFlow<PendingBridgeConfirmation?> = _pending.asStateFlow()

    private val _sessionApprovals = MutableStateFlow(BridgeSessionApprovalSnapshot())
    val sessionApprovals: StateFlow<BridgeSessionApprovalSnapshot> = _sessionApprovals.asStateFlow()

    private val notifManager by lazy { context.getSystemService(NotificationManager::class.java) }

    suspend fun requestConfirmation(
        tool: String,
        summary: String,
        detail: String,
        timeoutMs: Long = 45_000L,
        isRootAction: Boolean = false
    ): Boolean = requestConfirmationOutcome(
        tool = tool,
        summary = summary,
        detail = detail,
        timeoutMs = timeoutMs,
        isRootAction = isRootAction,
        capabilityGroup = tool,
        canRemember = !isRootAction
    ).allowed

    suspend fun requestConfirmationOutcome(
        tool: String,
        summary: String,
        detail: String,
        timeoutMs: Long = 45_000L,
        isRootAction: Boolean = false,
        capabilityGroup: String = tool,
        canRemember: Boolean = !isRootAction
    ): BridgeConfirmOutcome = queueMutex.withLock {
        if (memory.isAutoApproved(capabilityGroup, canRemember)) {
            return@withLock BridgeConfirmOutcome(allowed = true, auditDecision = "auto_allowed_session")
        }

        val id = "bridge-confirm-${System.nanoTime()}"
        val deferred = CompletableDeferred<BridgeConfirmDecision>()
        synchronized(pendingDeferredLock) {
            activeDeferred = deferred
        }
        val warning = if (isRootAction) {
            "ROOT (uid=0) privilege warning: this command executes on the Android host as superuser. Verify every argument before approving."
        } else {
            "Security warning: screen content from external apps is untrusted input. Verify this action before approving."
        }
        val req = PendingBridgeConfirmation(
            id = id,
            tool = tool,
            summary = summary,
            detail = detail,
            isRootAction = isRootAction,
            capabilityGroup = capabilityGroup,
            canRemember = canRemember,
            promptInjectionWarning = warning
        )
        _pending.value = req
        postHeadsUpNotification(req)

        val decision = try {
            withTimeoutOrNull(timeoutMs) { deferred.await() } ?: BridgeConfirmDecision.DENY
        } finally {
            synchronized(pendingDeferredLock) {
                if (activeDeferred === deferred) activeDeferred = null
            }
            if (_pending.value?.id == id) _pending.value = null
            runCatching { notifManager.cancel(NOTIF_ID) }
        }

        if (decision == BridgeConfirmDecision.DENY) {
            return@withLock BridgeConfirmOutcome(allowed = false, auditDecision = "denied")
        }
        memory.recordDecision(capabilityGroup, canRemember, decision)
        _sessionApprovals.value = memory.snapshot()
        return@withLock BridgeConfirmOutcome(allowed = true, auditDecision = "allowed_once")
    }

    fun respond(requestId: String, allowOnce: Boolean) {
        respond(
            requestId,
            if (allowOnce) BridgeConfirmDecision.ALLOW_ONCE else BridgeConfirmDecision.DENY
        )
    }

    fun respond(requestId: String, decision: BridgeConfirmDecision) {
        val current = _pending.value
        if (current != null && current.id != requestId) return
        val d = synchronized(pendingDeferredLock) { activeDeferred }
        d?.complete(decision)
    }

    fun clearSessionApprovals() {
        memory.clear()
        _sessionApprovals.value = memory.snapshot()
    }

    private fun postHeadsUpNotification(req: PendingBridgeConfirmation) {
        runCatching {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Device Action Confirmations",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Prompts when the local agent requests a high-risk device interaction."
            }
            notifManager.createNotificationChannel(channel)

            val launchIntent = (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val openIntent = PendingIntent.getActivity(
                context,
                NOTIF_ID,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Approve ${req.tool}?")
                .setContentText(req.summary)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()
            notifManager.notify(NOTIF_ID, notif)
        }
    }

    companion object {
        private const val CHANNEL_ID = "dshn_bridge_confirm"
        private const val NOTIF_ID = 4201
    }
}
