package ai.andmore.automation

import ai.andmore.agent.UsageSummary
import ai.andmore.agent.incompleteLine
import kotlinx.serialization.Serializable
import java.util.UUID

internal val triageIntervalRange = 1..1439

@Serializable
data class AutomationSettings(
    val enabled: Boolean = false,
    val apps: Set<String> = emptySet(),
    val contacts: String = "",
    val includeSender: Boolean = true,
    val includeBody: Boolean = true,
    val redact: String = "",
    val review: Boolean = true,
    val openConversation: Boolean = false,
    val screenshots: Boolean = false,
    val sendReplies: Boolean = false,
    val delayMinutes: Int = 0,
    val instruction: String = "整理这条消息中的重点。",
    val profileId: String = "openai",
    val accountId: String? = null,
    val luna: String = "gpt-6-luna",
    val sol: String = "gpt-6.2-sol",
    val astra: String = "gpt-6.2-astra",
    // 缺少包名时继承默认名单，显式空名单表示此 App 的所有发件人。
    val appContacts: Map<String, List<String>> = emptyMap(),
    val triageIntervalMinutes: Int = 5
) {
    internal val triageIntervalMillis get() = triageIntervalMinutes.coerceIn(triageIntervalRange) * 60_000L

    internal fun inboxDeadline(now: Long, pending: List<IncomingMessage>): Long? {
        if (review) return null
        // 同一个等待窗口内的新消息共用首条消息的截止时间。
        return pending.asSequence()
            .filter { it.phase == MessagePhase.INBOX && !it.edited }
            .mapNotNull { it.approveAt }.filter { it > now }.minOrNull()
            ?: now + triageIntervalMillis
    }

    fun namedContacts(pkg: String): Set<String> =
        appContacts[pkg]?.toSet() ?: contactNames(contacts).toSet()
    fun canReplyToNamedContacts() = apps.any { namedContacts(it).isNotEmpty() }
    fun acceptsApp(pkg: String) = enabled && pkg in apps
    fun accepts(pkg: String, sender: String) =
        acceptsApp(pkg) && namedContacts(pkg).let { it.isEmpty() || sender in it }
    fun replyAllowed(item: IncomingMessage) = accepts(item.pkg, item.sender) &&
        sendReplies && !item.group && item.sender in namedContacts(item.pkg)

    fun model(tier: Tier): String = when (tier) {
        Tier.LUNA -> luna
        Tier.SOL -> sol
        Tier.ASTRA -> astra
    }

    fun textForModel(item: IncomingMessage): String {
        val lines = buildList {
            add("来源应用：${item.appName}")
            if (includeSender && item.sender.isNotBlank()) add("发件人：${item.sender}")
            if (includeBody && item.body.isNotBlank()) add("消息：${item.body}")
        }.joinToString("\n")
        return redactText(lines)
    }

    fun redactText(text: String): String =
        redact.lines().map(String::trim).filter(String::isNotBlank).fold(text) { current, term ->
            current.replace(term, "[已隐藏]", ignoreCase = true)
        }
}

internal fun contactNames(text: String) = text.lines().map(String::trim)
    .filter(String::isNotBlank).map { it.take(180) }.distinct().take(50)

internal fun validNotificationPackage(pkg: String) =
    pkg.length in 1..200 && pkg.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*"))

internal val platformNames = linkedMapOf(
    "com.tencent.mm" to "微信",
    "com.google.android.gm" to "Gmail",
    "com.google.android.youtube" to "YouTube",
    "com.ss.android.ugc.aweme" to "抖音",
    "tv.danmaku.bili" to "哔哩哔哩",
    "com.android.messaging" to "短信",
    "com.google.android.apps.messaging" to "Google 短信"
)

@Serializable enum class Tier { LUNA, SOL, ASTRA }
@Serializable enum class MessagePhase { INBOX, TASK, SENDING }

@Serializable
data class IncomingMessage(
    val id: String,
    val notificationKey: String,
    val pkg: String,
    val sender: String,
    val body: String,
    val receivedAt: Long,
    val approveAt: Long? = null,
    val group: Boolean = false,
    val edited: Boolean = false,
    val phase: MessagePhase = MessagePhase.INBOX,
    val tier: Tier = Tier.LUNA,
    val due: Long = 0,
    val classifierUsage: UsageSummary? = null,
    val sourceTitle: String? = null
) {
    val appName get() = sourceTitle ?: platformNames[pkg] ?: pkg
    val title get() = appName + "重要消息"
}

@Serializable
data class AutomationReport(
    val id: String, val title: String, val text: String,
    val timestamp: Long, val usage: UsageSummary? = null, val failed: Boolean = false
) {
    val failure get() = if (failed) incompleteLine(title) else null
}

@Serializable
data class AutomationTrace(
    val stage: String, val text: String, val timestamp: Long = System.currentTimeMillis(),
    val id: String = UUID.randomUUID().toString()
)

@Serializable
data class AutomationState(
    val settings: AutomationSettings = AutomationSettings(),
    val queue: List<IncomingMessage> = emptyList(),
    val seen: List<String> = emptyList(),
    val reports: List<AutomationReport> = emptyList(),
    val traces: List<AutomationTrace> = emptyList()
)

internal fun AutomationState.withTrace(event: AutomationTrace): AutomationState =
    copy(traces = (listOf(event) + traces).take(100))

internal const val notificationRetentionMs = 24 * 60 * 60_000L

internal fun AutomationState.nextInboxMessage(now: Long): IncomingMessage? =
    if (!settings.enabled) null else queue.asSequence()
        .filter { it.phase == MessagePhase.INBOX && it.receivedAt >= now - notificationRetentionMs &&
            it.approveAt != null && settings.accepts(it.pkg, it.sender) }
        .minByOrNull { it.approveAt ?: Long.MAX_VALUE }

internal fun AutomationState.nextInboxDeadline(now: Long): Long? = nextInboxMessage(now)?.approveAt

internal fun AutomationState.secondsUntilTriage(now: Long): Long? =
    nextInboxDeadline(now)?.let { ((it - now).coerceAtLeast(0) + 999L) / 1_000L }

internal fun AutomationState.withSettings(next: AutomationSettings, now: Long): AutomationState {
    val nextDeadline = if (settings.review && !next.review) now + next.triageIntervalMillis else null
    return copy(settings = next, queue = if (!next.enabled) emptyList() else
        queue.filter { next.accepts(it.pkg, it.sender) }.map { item ->
            when {
                item.phase != MessagePhase.INBOX || item.edited -> item
                next.review && !settings.review -> item.copy(approveAt = null)
                nextDeadline != null && item.approveAt == null -> item.copy(approveAt = nextDeadline)
                else -> item
            }
        })
}

internal data class Triage(val keep: Boolean = true, val tier: Tier = Tier.LUNA)

