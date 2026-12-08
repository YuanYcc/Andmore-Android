package ai.andmore.auth

import ai.andmore.agent.*
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val CHATGPT_PROFILE = "chatgpt"
const val CHATGPT_NAME = "ChatGPT"
const val CHATGPT_API = "https://api.openai.com/v1"
private const val ISSUER = "https://auth.openai.com"
private const val TOKEN_ENDPOINT = "$ISSUER/api/accounts/oauth/token"
private const val REVOKE_ENDPOINT = "$ISSUER/api/accounts/oauth/revoke"
private const val DIRECT_SCOPE = "chatgpt.tokens.use.direct"
private const val INVOKE_SCOPE = "resource.invoke"
private const val REGISTRATION = "dynamic_agent_client"
private val random = SecureRandom()
private val urlEncoder = Base64.getUrlEncoder().withoutPadding()

// 账号与客户端注册一一对应。凭据只通过本机加密存储持久化。
@Serializable
data class ChatGptAccount(
    val clientId: String,
    val subject: String,
    val email: String,
    val accessToken: String = "",
    val refreshToken: String = "",
    val idToken: String = "",
    val scopes: Set<String> = emptySet(),
    val expiresAt: Long = 0,
    val model: String = ""
) {
    val signedIn get() = accessToken.isNotBlank()
    val planAllowed get() = signedIn && DIRECT_SCOPE in scopes && INVOKE_SCOPE in scopes
    fun signedOut() = copy(accessToken = "", refreshToken = "", idToken = "", scopes = emptySet(), expiresAt = 0)
}

data class ChatGptIdentity(
    val clientId: String, val label: String, val signedIn: Boolean,
    val planAllowed: Boolean, val model: String
)

data class ModelChoice(val id: String, val label: String, val reasoning: List<ReasoningEffort>? = null)

internal data class OAuthAttempt(val state: String = randomText(), val nonce: String = randomText(), val verifier: String = randomText()) {
    val challenge get() = urlEncoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
}

private fun randomText() = urlEncoder.encodeToString(ByteArray(32).also(random::nextBytes))

class ReconnectChatGpt : ServiceError("ChatGPT 登录已失效，请重新授权")

class ChatGptAuthorization(private val http: Http) {
    suspend fun signIn(saved: ChatGptAccount?, host: String, launchBrowser: suspend (String) -> Unit): ChatGptAccount {
        val attempt = OAuthAttempt()
        val launchContext = currentCoroutineContext().minusKey(Job)
        val (callback, redirect) = withContext(Dispatchers.IO) {
            OAuthLoopback(attempt.state, saved?.clientId).use { listener ->
                val url = Http.endpoint(
                    "$ISSUER/api/accounts/authorize",
                    "client_id" to (saved?.clientId ?: REGISTRATION),
                    "agent_name_hint" to "Andmore AI".takeIf { saved == null },
                    "ext_agent_host_id" to host,
                    "login_hint" to saved?.email?.takeIf(String::isNotBlank),
                    "response_type" to "code", "redirect_uri" to listener.redirect,
                    "scope" to "openid profile email offline_access $INVOKE_SCOPE $DIRECT_SCOPE",
                    "resource" to CHATGPT_API, "state" to attempt.state, "nonce" to attempt.nonce,
                    "code_challenge_method" to "S256", "code_challenge" to attempt.challenge
                )
                withContext(launchContext) { launchBrowser(url.toString()) }
                val result = withTimeoutOrNull(240_000) { listener.await() }
                    ?: throw ServiceError("登录已超时，请重新打开 ChatGPT 授权")
                result to listener.redirect
            }
        }
        if (callback.error != null) throw ServiceError(
            if (callback.error == "access_denied") "已取消或拒绝 ChatGPT 授权" else "OpenAI 未完成 ChatGPT 授权，请重试")
        val token = tokenRequest(
            "grant_type" to "authorization_code", "client_id" to checkNotNull(callback.clientId),
            "code" to checkNotNull(callback.code), "code_verifier" to attempt.verifier,
            "redirect_uri" to redirect, "resource" to CHATGPT_API
        )
        val clientId = checkNotNull(callback.clientId)
        val identity = verifyChatGptIdToken(token.str("id_token"), clientId, attempt.nonce,
            http.get("$ISSUER/.well-known/jwks.json"), Instant.now().epochSecond)
        if (saved != null && identity.str("sub") != saved.subject)
            throw ServiceError("授权返回了不同的 ChatGPT 账号，请使用该账号对应的登录入口")
        val account = ChatGptAccount(clientId, identity.str("sub"), identity.str("email"), model = saved?.model.orEmpty())
        return readTokens(account, token, signingIn = true)
    }

    suspend fun refresh(saved: ChatGptAccount): ChatGptAccount {
        if (saved.refreshToken.isBlank()) throw ReconnectChatGpt()
        val token = tokenRequest("grant_type" to "refresh_token", "client_id" to saved.clientId,
            "refresh_token" to saved.refreshToken, "resource" to CHATGPT_API)
        return readTokens(saved, token, signingIn = false)
    }

    suspend fun revoke(account: ChatGptAccount): Boolean {
        val token = account.refreshToken.takeIf(String::isNotBlank) ?: return true
        suspend fun request() {
            http.postForm(REVOKE_ENDPOINT, "token" to token, "token_type_hint" to "refresh_token",
                "client_id" to account.clientId)
        }
        return withTimeoutOrNull(12_000) {
            val first = serviceAttempt { request() }
            if (first.isSuccess) true else {
                val failure = first.exceptionOrNull()
                if (failure is java.io.IOException || failure is HttpStatus && failure.code in 500..599) {
                    delay(500)
                    serviceAttempt { request() }.isSuccess
                } else false
            }
        } ?: false
    }

    suspend fun models(accessToken: String): List<ModelChoice> {
        val response = try {
            http.get("$CHATGPT_API/models", headers = mapOf("Authorization" to "Bearer $accessToken"))
        } catch (e: HttpStatus) {
            if (e.code == 401) throw ReconnectChatGpt()
            throw e
        }
        return response["models"].items().mapNotNull {
            val model = it.fields()
            val id = model.str("slug")
            if (model.str("visibility") != "list" || id.isBlank()) null
            else ModelChoice(id, model.str("display_name").ifBlank { id }, declaredReasoning(model))
        }.distinctBy { it.id }
    }

    private suspend fun tokenRequest(vararg fields: Pair<String, String>): JsonObject = try {
        http.postForm(TOKEN_ENDPOINT, *fields)
    } catch (e: HttpStatus) {
        if (e.invalidGrant && fields.first().second == "refresh_token") throw ReconnectChatGpt()
        if (e.invalidGrant) throw ServiceError("ChatGPT 授权代码已失效，请重新登录")
        throw e
    }

    private fun readTokens(saved: ChatGptAccount, token: JsonObject, signingIn: Boolean): ChatGptAccount {
        val access = token.str("access_token")
        val lifetime = token.str("expires_in").toLongOrNull()
        if (!token.str("token_type").equals("Bearer", ignoreCase = true) || access.isBlank() ||
            lifetime == null || lifetime !in 1..86_400L) throw ServiceError("OpenAI 未返回有效的授权凭据")
        val scope = token.str("scope")
        return saved.copy(accessToken = access, expiresAt = Instant.now().epochSecond + lifetime,
            refreshToken = token.str("refresh_token").ifBlank { saved.refreshToken },
            idToken = if (signingIn) token.str("id_token") else saved.idToken,
            scopes = if (scope.isBlank() && !signingIn) saved.scopes else scope.split(' ').filter(String::isNotBlank).toSet())
    }
}

internal fun verifyChatGptIdToken(token: String, clientId: String, nonce: String, jwks: JsonObject, now: Long): JsonObject {
    val problem = ServiceError("无法验证 ChatGPT 账号身份，请重新登录")
    if (token.length !in 1..32_768) throw problem
    val parts = token.split('.')
    if (parts.size != 3) throw problem
    val decoder = Base64.getUrlDecoder()
    try {
        val header = jsonObject(decoder.decode(parts[0]).toString(Charsets.UTF_8))
        val keyId = header.str("kid")
        if (header.str("alg") != "RS256" || keyId.isBlank()) throw problem
        val jwk = jwks["keys"].items().map { it.fields() }.singleOrNull {
            it.str("kid") == keyId && it.str("kty") == "RSA" &&
                it.str("alg").ifBlank { "RS256" } == "RS256" && it.str("use").ifBlank { "sig" } == "sig"
        } ?: throw problem
        val modulus = BigInteger(1, decoder.decode(jwk.str("n")))
        val exponent = BigInteger(1, decoder.decode(jwk.str("e")))
        if (modulus.bitLength() !in 2048..8192 || exponent < BigInteger.valueOf(3)) throw problem
        val key = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
        val valid = Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            verify(decoder.decode(parts[2]))
        }
        if (!valid) throw problem
        val claims = jsonObject(decoder.decode(parts[1]).toString(Charsets.UTF_8))
        val audience = when (val field = claims["aud"]) {
            is JsonArray -> field.map { it.text() }
            is JsonPrimitive -> listOf(field.text())
            else -> emptyList()
        }
        val expires = claims.str("exp").toLongOrNull() ?: throw problem
        val azp = claims.str("azp")
        if (claims.str("iss") != ISSUER || clientId !in audience ||
            (azp.isNotBlank() || audience.size > 1) && azp != clientId || expires <= now ||
            !equalState(claims.str("nonce"), nonce) || claims.str("sub").isBlank()) throw problem
        return claims
    } catch (_: Exception) {
        throw problem
    }
}

internal fun equalState(actual: String, expected: String): Boolean =
    MessageDigest.isEqual(actual.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))
