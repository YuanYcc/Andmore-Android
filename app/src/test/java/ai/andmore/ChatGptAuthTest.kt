package ai.andmore

import ai.andmore.agent.*
import ai.andmore.auth.*
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class ChatGptAuthTest {
    private val pair by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val issued = "oaiapp_fixture"
    private val now = Instant.now().epochSecond

    @Test
    fun validatesTheAttemptAndUsesOriginalClientOnReauthorization() {
        assertNull(parseOAuthCallback("/auth/callback?state=wrong&code=test&client_id=$issued", "original", null))
        assertNull(parseOAuthCallback("/auth/callback?state=original&state=original&code=test&client_id=$issued", "original", null))
        assertNull(parseOAuthCallback("/auth/callback?state=original&code=test", "original", null))
        assertNull(parseOAuthCallback("/auth/callback?state=original&code=test&client_id=wrong", "original", issued))
        assertEquals(OAuthCallback(clientId = issued, code = "fixture"), parseOAuthCallback(
            "/auth/callback?state=original&code=fixture", "original", issued))
        assertEquals("access_denied", parseOAuthCallback(
            "/auth/callback?state=original&error=access_denied", "original", null)?.error)
    }

    @Test
    fun checksThePublishedSignatureAudienceIssuerExpiryAndNonce() {
        val nonce = "expected"
        assertEquals("account", verifyChatGptIdToken(idToken(nonce), issued, nonce, jwks(), now).str("sub"))
        assertThrows(ServiceError::class.java) { verifyChatGptIdToken(idToken(nonce), "other", nonce, jwks(), now) }
        assertThrows(ServiceError::class.java) { verifyChatGptIdToken(idToken(nonce), issued, "other", jwks(), now) }
        assertThrows(ServiceError::class.java) { verifyChatGptIdToken(idToken(nonce), issued, nonce, jwks(), now + 500) }
        assertThrows(ServiceError::class.java) {
            verifyChatGptIdToken(idToken(nonce, "https://other.example"), issued, nonce, jwks(), now)
        }
        val valid = idToken(nonce)
        assertThrows(ServiceError::class.java) {
            verifyChatGptIdToken(valid.substringBeforeLast('.') + ".AQID", issued, nonce, jwks(), now)
        }
    }

    @Test
    fun actualLoopbackIgnoresInvalidRequestsBeforeAcceptingCallback() = runBlocking {
        OAuthLoopback("expected", null).use { receiver ->
            val task = async { receiver.await() }
            val client = OkHttpClient()
            fun open(value: String) = client.newCall(Request.Builder().url(receiver.redirect + value).build())
                .execute().use { it.code }
            // 使用独立协程，让真实 accept 在阻塞浏览器请求期间继续执行。
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                assertEquals(400, open("?state=wrong&code=fixture&client_id=$issued"))
                assertEquals(200, open("?state=expected&code=fixture&client_id=$issued"))
            }
            assertEquals(issued, task.await().clientId)
        }
    }

    @Test
    fun runsSignInTokenExchangeRenewalRevocationAndAccountModelCatalog() = runBlocking {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val fixture = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trusted = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(fixture.sslSocketFactory(), false)
            server.start()
            val local = server.url("/")
            val http = Http(OkHttpClient.Builder().sslSocketFactory(trusted.sslSocketFactory(), trusted.trustManager)
                .addInterceptor { chain ->
                    val request = chain.request()
                    val url = request.url.newBuilder().host(local.host).port(local.port).build()
                    chain.proceed(request.newBuilder().url(url).build())
                }.build())
            val auth = ChatGptAuthorization(http)
            val account = auth.signIn(null, "urn:uuid:fixture") { authorization ->
                val url = authorization.toHttpUrl()
                assertEquals("auth.openai.com", url.host)
                assertEquals("dynamic_agent_client", url.queryParameter("client_id"))
                assertEquals("Andmore AI", url.queryParameter("agent_name_hint"))
                assertEquals("S256", url.queryParameter("code_challenge_method"))
                val state = checkNotNull(url.queryParameter("state"))
                val nonce = checkNotNull(url.queryParameter("nonce"))
                val redirect = checkNotNull(url.queryParameter("redirect_uri"))
                server.enqueue(MockResponse().setBody(tokens("access_fixture", "refresh_fixture", idToken(nonce)).toString()))
                server.enqueue(MockResponse().setBody(jwks().toString()))
                // 启动浏览器后由用户异步返回。让 MockWebServer 模拟该操作。
                async(kotlinx.coroutines.Dispatchers.IO) {
                    OkHttpClient().newCall(Request.Builder()
                        .url("$redirect?state=$state&code=code_fixture&client_id=$issued").build()).execute().use {
                        assertEquals(200, it.code)
                    }
                }
            }
            assertTrue(account.planAllowed)
            assertEquals("account", account.subject)
            assertEquals("/api/accounts/oauth/token", server.takeRequest().let {
                assertTrue(it.body.readUtf8().contains("client_id=$issued"))
                it.path
            })
            assertEquals("/.well-known/jwks.json", server.takeRequest().path)

            server.enqueue(MockResponse().setBody("""{"models":[{"slug":"fixture-b","display_name":"模型乙","visibility":"list"},{"slug":"hidden","visibility":"hidden"}]}"""))
            assertEquals(listOf(ModelChoice("fixture-b", "模型乙")), auth.models(account.accessToken))
            assertEquals("Bearer access_fixture", server.takeRequest().getHeader("Authorization"))

            server.enqueue(MockResponse().setBody(tokens("access_renewed", "refresh_renewed").toString()))
            val renewed = auth.refresh(account)
            assertEquals("refresh_renewed", renewed.refreshToken)
            assertTrue(renewed.planAllowed)
            assertTrue(server.takeRequest().body.readUtf8().contains("refresh_token=refresh_fixture"))
            server.enqueue(MockResponse())
            assertTrue(auth.revoke(renewed))
            assertTrue(server.takeRequest().body.readUtf8().contains("token=refresh_renewed"))
        }
    }

    private fun tokens(access: String, refresh: String, identity: String? = null) = obj(
        "token_type" to "Bearer", "access_token" to access, "refresh_token" to refresh,
        "expires_in" to 3600, "scope" to "openid profile email resource.invoke chatgpt.tokens.use.direct".takeIf { identity != null },
        "id_token" to identity
    )

    private fun idToken(nonce: String, issuer: String = "https://auth.openai.com"): String {
        val header = obj("alg" to "RS256", "kid" to "fixture").toString()
        val claims = obj("sub" to "account", "iss" to issuer, "aud" to issued,
            "exp" to now + 120, "nonce" to nonce).toString()
        val bytes = listOf(header, claims).joinToString(".") { encoder.encodeToString(it.toByteArray()) }
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(bytes.toByteArray(Charsets.US_ASCII))
            sign()
        }
        return "$bytes.${encoder.encodeToString(signature)}"
    }

    private fun jwks(): kotlinx.serialization.json.JsonObject {
        val key = pair.public as RSAPublicKey
        fun encode(number: java.math.BigInteger) = encoder.encodeToString(number.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
        return obj("keys" to arr(listOf(obj("kid" to "fixture", "kty" to "RSA",
            "alg" to "RS256", "n" to encode(key.modulus), "e" to encode(key.publicExponent)))))
    }
}
