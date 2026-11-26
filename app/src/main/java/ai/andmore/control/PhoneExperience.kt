package ai.andmore.control

import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

@Serializable
internal data class LearnedPhoneStep(val page: String, val node: String, val action: String, val waitMs: Long)

@Serializable
internal data class PhoneExperience(
    val key: String, val savedAt: Long, val steps: List<LearnedPhoneStep> = emptyList(), val loadTimedOut: Boolean = false
)

internal fun phoneFingerprint(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it.copyOf(12)) }

internal fun retainPhoneExperience(entries: List<PhoneExperience>, now: Long) =
    entries.asSequence().filter { it.savedAt in (now - 30L * 24 * 3600 * 1000)..now }
        .distinctBy { it.key }.take(12).map { it.copy(steps = it.steps.take(5)) }.toList()

internal fun preferredSettleMs(learned: LearnedPhoneStep?, slow: Boolean): Long =
    (learned?.waitMs?.plus(120) ?: 480).coerceIn(if (slow) 800 else 360, 950)

// 两次一致的可用样本才交给 Agent。加载中或窗口为空时逐渐降低采样频率。
internal suspend fun <T : Any> awaitPhonePage(timeoutMs: Long, sample: () -> Pair<String, T>?): T? =
    withTimeoutOrNull(timeoutMs) {
        var previous: String? = null
        var pause = 100L
        while (true) {
            val current = sample()
            if (current != null && current.first == previous) return@withTimeoutOrNull current.second
            previous = current?.first
            delay(pause)
            pause = if (current != null) 100 else (pause + 60).coerceAtMost(340)
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }
