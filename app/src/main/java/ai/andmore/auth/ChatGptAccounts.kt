package ai.andmore.auth

import ai.andmore.agent.ServiceError
import ai.andmore.store.LocalStore
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ChatGptAccounts(private val store: LocalStore, private val authorization: ChatGptAuthorization) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<List<ChatGptIdentity>>(emptyList())
    val identities = current.asStateFlow()

    suspend fun load() = locked {
        publish(store.chatGptAccounts())
    }

    suspend fun signIn(clientId: String?, launch: suspend (String) -> Unit): String {
        val (saved, host) = locked {
            val entry = clientId?.let { account(store.chatGptAccounts(), it) }
            entry to store.chatGptHost()
        }
        val authorized = authorization.signIn(saved, host, launch)
        locked {
            val entries = store.chatGptAccounts()
            val existing = entries.firstOrNull { it.clientId == authorized.clientId }
            if (existing != null && existing.subject != authorized.subject)
                throw ServiceError("ChatGPT 账户与已有注册资料不一致")
            save(entries, authorized)
        }
        return authorized.clientId
    }

    suspend fun signOut(clientId: String): Boolean = locked {
        val entries = store.chatGptAccounts()
        val saved = account(entries, clientId)
        // 退出期间阻止新请求。即使远端不可达，也清除本机凭据。
        withContext(NonCancellable) {
            val revoked = authorization.revoke(saved)
            save(entries, saved.signedOut())
            revoked
        }
    }

    suspend fun catalog(clientId: String): List<ModelChoice> =
        authorization.models(accessToken(clientId))

    suspend fun selectModel(clientId: String, model: String) = locked {
        val entries = store.chatGptAccounts()
        val saved = account(entries, clientId)
        if (!saved.planAllowed) throw ReconnectChatGpt()
        if (saved.model != model) save(entries, saved.copy(model = model))
    }

    suspend fun accessToken(clientId: String): String = locked {
        val entries = store.chatGptAccounts()
        val saved = account(entries, clientId)
        if (!saved.signedIn) throw ReconnectChatGpt()
        if (!saved.planAllowed) throw ServiceError("当前账号尚未授予 ChatGPT 套餐调用权限")
        if (saved.expiresAt > Instant.now().epochSecond + 90) return@locked saved.accessToken

        // 刷新会轮换令牌。收到新令牌后先原子写入，再交给模型传输层。
        withContext(NonCancellable) {
            val refreshed = try { authorization.refresh(saved) }
            catch (e: ReconnectChatGpt) {
                save(entries, saved.signedOut())
                throw e
            }
            save(entries, refreshed)
            if (!refreshed.planAllowed) throw ServiceError("ChatGPT 套餐调用权限已失效，请重新授权")
            refreshed.accessToken
        }
    }

    private fun account(entries: List<ChatGptAccount>, id: String) =
        entries.firstOrNull { it.clientId == id } ?: throw ReconnectChatGpt()

    private fun save(entries: List<ChatGptAccount>, account: ChatGptAccount) {
        val next = (entries.filterNot { it.clientId == account.clientId } + account).sortedBy { it.clientId }
        store.saveChatGptAccounts(next)
        publish(next)
    }

    private fun publish(entries: List<ChatGptAccount>) {
        current.value = entries.map {
            val title = it.email.ifBlank { "ChatGPT 账号" }.take(120)
            ChatGptIdentity(it.clientId, "$title · ${it.clientId.takeLast(6)}", it.signedIn, it.planAllowed, it.model)
        }
    }

    private suspend fun <T> locked(block: suspend () -> T): T =
        mutex.withLock { withContext(Dispatchers.IO) { block() } }
}
