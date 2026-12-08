package ai.andmore.store

import ai.andmore.control.PhoneSkill
import ai.andmore.control.retainPhoneSkills

import ai.andmore.agent.*
import ai.andmore.bridge.BridgeConnection
import ai.andmore.device.defaultTextReadMiB
import ai.andmore.auth.ChatGptAccount
import ai.andmore.automation.AutomationState
import ai.andmore.control.ControlIssue
import ai.andmore.control.PhoneExperience
import ai.andmore.control.retainPhoneExperience
import ai.andmore.tools.SearchProvider
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import java.security.KeyStore
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class ToolReceipt(val label: String, val status: String, val error: String? = null, val files: List<String> = emptyList())

@Serializable
data class Turn(
    val id: String = UUID.randomUUID().toString(),
    val role: String,
    val text: String,
    val cards: List<ResultCard> = emptyList(),
    val usage: UsageSummary? = null,
    val failure: String? = null,
    val errorId: String? = null,
    val historyProtected: Boolean = false,
    val toolReceipts: List<ToolReceipt> = emptyList(),
    val stopped: Boolean = false,
    val attachmentNames: List<String> = emptyList()
)

@Serializable
data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val turns: List<Turn> = emptyList(),
    val updated: Long = System.currentTimeMillis(),
    val savedTitle: String = ""
) {
    val title get() = savedTitle.ifBlank { "未命名对话" }
}

@Serializable
data class Memory(val category: String, val text: String, val id: String = UUID.randomUUID().toString())

@Serializable
data class Profile(val id: String, val name: String, val provider: String, val base: String, val model: String,
                   val streamUsage: Boolean = false, val reasoning: ReasoningEffort = ReasoningEffort.DEFAULT,
                   val declaredReasoning: List<ReasoningEffort>? = null)

@Serializable
data class Preferences(
    val profiles: List<Profile> = defaultProfiles,
    val active: String = "openai",
    val theme: String = "系统",
    val map: String = "Google Maps",
    val country: String = "HK",
    val steamId: String = "",
    val searchBase: String = SearchProvider.BRAVE.defaultAddress,
    val searchProvider: SearchProvider = SearchProvider.BRAVE,
    val parallelSearchBase: String = SearchProvider.PARALLEL.defaultAddress,
    val searchFallback: Boolean = true,
    val memory: Boolean = true,
    val recall: Boolean = false,
    val disabled: Set<String> = emptySet(),
    val chatGptAccount: String? = null,
    val maskSensitiveHistory: Boolean = false,
    val chatGptReasoning: ReasoningEffort = ReasoningEffort.DEFAULT,
    val fileReadMiB: Int = defaultTextReadMiB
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
    private val loginFile = AtomicFile(File(context.noBackupFilesDir, "machine-login.aes"))

    private fun key(): SecretKey = synchronized(keystoreLock) { (keys.getKey(alias, null) as? SecretKey) ?: run {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    } }

    private fun encrypt(name: String, value: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        return cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    private fun decrypt(name: String, bytes: ByteArray): String {
        if (bytes.size < 28) throw ServiceError("本机加密文件格式无效")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
    }

    // 每条加密记录使用独立 IV，名称经 AAD 绑定，避免密文被调换。
    private fun write(name: String, value: String?, durable: Boolean = false) {
        val edit = prefs.edit()
        if (value == null) edit.remove(name)
        else edit.putString(name, Base64.encodeToString(encrypt(name, value), Base64.NO_WRAP))
        if (durable) check(edit.commit()) { "本地加密存储写入失败" } else edit.apply()
    }

    private fun read(name: String): String? = prefs.getString(name, null)?.let {
        decrypt(name, Base64.decode(it, Base64.NO_WRAP))
    }

    private fun saveLogin(values: Map<String, String>) {
        val bytes = encrypt(loginDomain, json.encodeToString(values))
        val stream = loginFile.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            loginFile.finishWrite(stream)
        } catch (e: Exception) {
            loginFile.failWrite(stream)
            throw e
        }
        // Android 的 AtomicFile 可能只记录重命名错误。回读验证后才允许清除旧数据。
        check(loginFile.readFully().contentEquals(bytes)) { "本机登录文件写入校验失败" }
    }

    private fun login(): Map<String, String> {
        val current = try { loginFile.readFully() } catch (e: FileNotFoundException) {
            if (loginFile.baseFile.exists()) throw e
            null
        }
        if (current != null) return json.decodeFromString(decrypt(loginDomain, current))
        val legacy = prefs.all.keys.asSequence().filter(::isLoginRecord).associateWith { read(it).orEmpty() }
        if (legacy.isNotEmpty()) {
            saveLogin(legacy)
            // 登录文件是唯一读取来源。只有校验成功后才删除旧版偏好中的登录字段。
            prefs.edit().apply { legacy.keys.forEach { remove(it) } }.commit()
        }
        return legacy
    }

    private fun <T> loginAccess(change: (MutableMap<String, String>) -> T): T = synchronized(loginLock) {
        val previous = login()
        val next = previous.toMutableMap()
        change(next).also { if (next != previous) saveLogin(next) }
    }

    fun chatGptHost(): String = loginAccess { it.getOrPut("chatgpt.host") { "urn:uuid:" + UUID.randomUUID() } }
    fun chatGptAccounts() = loginAccess { it["chatgpt.accounts"] }?.let { json.decodeFromString<List<ChatGptAccount>>(it) }.orEmpty()
    fun saveChatGptAccounts(accounts: List<ChatGptAccount>) {
        loginAccess { it["chatgpt.accounts"] = json.encodeToString(accounts) }
    }

    fun automation() = read("automation")?.let { json.decodeFromString<AutomationState>(it) } ?: AutomationState()
    fun saveAutomation(state: AutomationState) =
        write("automation", json.encodeToString(AutomationState.serializer(), state), durable = true)

    internal fun bridgeConnection() = read("bridge.connection")?.let { json.decodeFromString<BridgeConnection>(it) }
        ?: BridgeConnection()

    internal fun saveBridgeConnection(value: BridgeConnection) =
        write("bridge.connection", json.encodeToString(value), durable = true)

    fun controlIssues() = read("control.issues")?.let { json.decodeFromString<List<ControlIssue>>(it) }.orEmpty()

    fun recordControlIssue(issue: ControlIssue) = synchronized(diagnosticsLock) {
        write("control.issues", json.encodeToString((listOf(issue) + controlIssues()).take(20)), durable = true)
    }

    internal fun phoneExperiences(now: Long = System.currentTimeMillis()): List<PhoneExperience> =
        retainPhoneExperience(read("control.experience")?.let { json.decodeFromString<List<PhoneExperience>>(it) }.orEmpty(), now)

    internal fun savePhoneExperience(experience: PhoneExperience) = synchronized(diagnosticsLock) {
        write("control.experience", json.encodeToString(retainPhoneExperience(
            listOf(experience) + phoneExperiences(), System.currentTimeMillis())), durable = true)
    }

    internal fun phoneSkills(): List<PhoneSkill> = read("control.skills")
        ?.let { json.decodeFromString<List<PhoneSkill>>(it) }.orEmpty()

    internal fun editPhoneSkills(change: (List<PhoneSkill>) -> List<PhoneSkill>): List<PhoneSkill> = synchronized(diagnosticsLock) {
        retainPhoneSkills(change(phoneSkills())).also { write("control.skills", json.encodeToString(it), durable = true) }
    }

    fun secret(name: String) = loginAccess { it["key.$name"] }.orEmpty()
    fun setSecret(name: String, value: String) { loginAccess { updateSecret(it, name, value) } }
    fun configured(name: String) = loginAccess { "key.$name" in it }
    internal fun modelSecret(profileId: String, address: String): String = loginAccess { values ->
        val stored = values["settings"]?.let { json.decodeFromString<Preferences>(it) } ?: Preferences()
        val profile = stored.profiles.firstOrNull { it.id == profileId }
        if (profile != null && sameApiOrigin(profile.base, address)) values["key.model.$profileId"].orEmpty() else ""
    }

    fun preferences() = loginAccess { it["settings"] }?.let { json.decodeFromString<Preferences>(it) } ?: Preferences()
    fun savePreferences(value: Preferences) = saveModelSettings(value)
    fun saveModelSettings(value: Preferences, keyName: String? = null, keyValue: String = "") {
        loginAccess {
            val old = it["settings"]?.let { json.decodeFromString<Preferences>(it) } ?: Preferences()
            for (profile in value.profiles) {
                val name = "model.${profile.id}"
                val previous = old.profiles.firstOrNull { it.id == profile.id }
                if (previous != null && !it["key.$name"].isNullOrBlank()
                    && !sameApiOrigin(previous.base, profile.base) && keyName != name) {
                    throw ServiceError("更换 API 服务器时，请重新输入该服务器的 API Key")
                }
            }
            it["settings"] = json.encodeToString(Preferences.serializer(), value)
            if (keyName != null) updateSecret(it, keyName, keyValue)
        }
    }

    private fun updateSecret(values: MutableMap<String, String>, name: String, value: String) {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) values.remove("key.$name") else values["key.$name"] = trimmed
    }
    fun conversations() = read("history")?.let { json.decodeFromString<List<Conversation>>(it) }.orEmpty()
    fun saveConversations(value: List<Conversation>) = write("history", json.encodeToString(value), durable = true)
    fun memories() = read("memories")?.let { json.decodeFromString<List<Memory>>(it) }.orEmpty()
    fun saveMemories(value: List<Memory>) = write("memories", json.encodeToString(value))

    private companion object {
        const val loginDomain = "installation.login.v1"
        val loginLock = Any()
        val keystoreLock = Any()
        val diagnosticsLock = Any()
        fun isLoginRecord(name: String) = name == "settings" || name == "chatgpt.host" ||
            name == "chatgpt.accounts" || name.startsWith("key.")
    }
}

fun recall(query: String, history: List<Conversation>, currentId: String): List<String> {
    val words = Regex("[A-Za-z0-9]{3,}|[\\p{IsHan}]{2}").findAll(query.lowercase()).map { it.value }.toSet()
    if (words.isEmpty()) return emptyList()
    return history.asSequence().filter { it.id != currentId }.flatMap { it.turns.asSequence() }
        .filter { it.role == "user" && words.any { word -> it.text.contains(word, ignoreCase = true) } }
        .map { "历史对话：${it.text.take(220)}" }.distinct().take(4).toList()
}
