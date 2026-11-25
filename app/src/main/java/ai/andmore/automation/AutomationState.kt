package ai.andmore.automation

import ai.andmore.agent.UsageSummary
import ai.andmore.agent.incompleteLine
import kotlinx.serialization.Serializable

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
    val astra: String = "gpt-6.2-astra"
) {
    fun namedContacts(): Set<String> = contacts.lines().map(String::trim).filter(String::isNotBlank).toSet()
    fun accepts(pkg: String, sender: String) =
        enabled && pkg in apps && namedContacts().let { it.isEmpty() || sender in it }
    fun replyAllowed(item: IncomingMessage) = accepts(item.pkg, item.sender) &&
        sendReplies && !item.group && item.sender in namedContacts()

    fun model(tier: Tier): String = when (tier) {
        Tier.LUNA -> luna
        Tier.SOL -> sol
        Tier.ASTRA -> astra
    }

    fun textForModel(item: IncomingMessage): String {
        val lines = buildList {
            add("来源应用：${platformNames[item.pkg] ?: item.pkg}")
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
    val classifierUsage: UsageSummary? = null
) {
    val title get() = (platformNames[pkg] ?: pkg) + "重要消息"
}

@Serializable
data class AutomationReport(
    val id: String, val title: String, val text: String,
    val timestamp: Long, val usage: UsageSummary? = null, val failed: Boolean = false
) {
    val failure get() = if (failed) incompleteLine(title) else null
}

@Serializable
data class AutomationState(
    val settings: AutomationSettings = AutomationSettings(),
    val queue: List<IncomingMessage> = emptyList(),
    val seen: List<String> = emptyList(),
    val reports: List<AutomationReport> = emptyList()
)

internal data class Triage(val keep: Boolean = true, val tier: Tier = Tier.LUNA)

