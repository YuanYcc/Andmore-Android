package ai.andmore.store

import ai.andmore.agent.*
import ai.andmore.auth.ChatGptAccount
import ai.andmore.automation.AutomationState
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.Serializable
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class Turn(
    val id: String = UUID.randomUUID().toString(),
    val role: String,
    val text: String,
    val cards: List<ResultCard> = emptyList(),
    val usage: UsageSummary? = null,
    val failure: String? = null
)

@Serializable
data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val turns: List<Turn> = emptyList(),
    val updated: Long = System.currentTimeMillis()
) {
    val title get() = turns.firstOrNull { it.role == "user" }?.text?.lineSequence()?.firstOrNull()?.take(48)
        ?: "新对话"
}

@Serializable
data class Memory(val category: String, val text: String, val id: String = UUID.randomUUID().toString())

@Serializable
data class Profile(val id: String, val name: String, val provider: String, val base: String, val model: String,
                   val streamUsage: Boolean = false)

@Serializable
data class Preferences(
    val profiles: List<Profile> = defaultProfiles,
    val active: String = "openai",
    val theme: String = "系统",
    val map: String = "Google Maps",
    val country: String = "HK",
    val steamId: String = "",
    val searchBase: String = "https://api.search.brave.com/res/v1/web/search",
    val memory: Boolean = true,
    val recall: Boolean = false,
    val disabled: Set<String> = emptySet(),
    val chatGptAccount: String? = null
) {
    companion object {
        val defaultProfiles = listOf(
            Profile("openai", "OpenAI", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            Profile("gemini", "Gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash"),
            Profile("compatible", "兼容服务", "兼容", "", "")
        )
    }
}

class LocalStore(context: Context) {
    private val prefs = context.getSharedPreferences("andmore_private", Context.MODE_PRIVATE)
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val alias = "andmore.local.v1"

    @Synchronized
    private fun key(): SecretKey = (keys.getKey(alias, null) as? SecretKey) ?: run {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    // 每条加密记录使用独立 IV，名称经 AAD 绑定，避免密文被调换。
    private fun write(name: String, value: String?, durable: Boolean = false) {
        val edit = prefs.edit()
        if (value == null) edit.remove(name)
        else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(name.toByteArray())
            val bytes = cipher.iv + cipher.doFinal(value.toByteArray())
            edit.putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        if (durable) check(edit.commit()) { "本地加密存储写入失败" } else edit.apply()
    }

    private fun read(name: String): String? = prefs.getString(name, null)?.let {
        val bytes = Base64.decode(it, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(name.toByteArray())
        cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
    }

    fun chatGptHost(): String = read("chatgpt.host") ?: ("urn:uuid:" + UUID.randomUUID()).also {
        write("chatgpt.host", it, durable = true)
    }
    fun chatGptAccounts() = read("chatgpt.accounts")?.let { json.decodeFromString<List<ChatGptAccount>>(it) }.orEmpty()
    fun saveChatGptAccounts(accounts: List<ChatGptAccount>) {
        write("chatgpt.accounts", json.encodeToString(accounts), durable = true)
    }

    fun automation() = read("automation")?.let { json.decodeFromString<AutomationState>(it) } ?: AutomationState()
    fun saveAutomation(state: AutomationState) =
        write("automation", json.encodeToString(AutomationState.serializer(), state), durable = true)

    fun secret(name: String) = read("key.$name").orEmpty()
    fun setSecret(name: String, value: String) = write("key.$name", value.trim().ifBlank { null })
    fun configured(name: String) = prefs.contains("key.$name")
    fun preferences() = read("settings")?.let { json.decodeFromString<Preferences>(it) } ?: Preferences()
    fun savePreferences(value: Preferences) = write("settings", json.encodeToString(Preferences.serializer(), value))
    fun conversations() = read("history")?.let { json.decodeFromString<List<Conversation>>(it) }.orEmpty()
    fun saveConversations(value: List<Conversation>) = write("history", json.encodeToString(value.take(60)))
    fun memories() = read("memories")?.let { json.decodeFromString<List<Memory>>(it) }.orEmpty()
    fun saveMemories(value: List<Memory>) = write("memories", json.encodeToString(value))
}

fun recall(query: String, history: List<Conversation>, currentId: String): List<String> {
    val words = Regex("[A-Za-z0-9]{3,}|[\\p{IsHan}]{2}").findAll(query.lowercase()).map { it.value }.toSet()
    if (words.isEmpty()) return emptyList()
    return history.asSequence().filter { it.id != currentId }.flatMap { it.turns.asSequence() }
        .filter { it.role == "user" && words.any { word -> it.text.contains(word, ignoreCase = true) } }
        .map { "历史对话：${it.text.take(220)}" }.distinct().take(4).toList()
}
