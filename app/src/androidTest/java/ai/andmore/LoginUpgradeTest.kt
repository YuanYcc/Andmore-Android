package ai.andmore

import ai.andmore.auth.ChatGptAccount
import ai.andmore.store.LocalStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LoginUpgradeTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val fixtureKey = "FIXTURE_ONLY_API_NO_REAL_SERVICE_221"
    private val fixtureAccount = ChatGptAccount("upgrade-test-client", "upgrade-test-subject", "qa@example.invalid",
        accessToken = "FIXTURE_ONLY_ACCESS", refreshToken = "FIXTURE_ONLY_REFRESH",
        scopes = setOf("chatgpt.tokens.use.direct", "resource.invoke"), expiresAt = 2_000_000_000L, model = "fixture-chat")

    private fun testVersion(expected: String) {
        // 此测试会写入应用数据，只在独立 QA 设备上显式运行。
        assumeTrue(InstrumentationRegistry.getArguments().getString("andmore_upgrade") == "isolated_emulator")
        @Suppress("DEPRECATION")
        assertEquals(expected, context.packageManager.getPackageInfo(context.packageName, 0).versionName)
    }

    @Test
    fun seedOldAppCredentials() {
        testVersion("0.3.0")
        val store = LocalStore(context)
        assertFalse("仅在没有真实账号的测试环境写入", store.configured("model.compatible"))
        assertTrue("仅在没有真实账号的测试环境写入", store.chatGptAccounts().isEmpty())
        val prefs = store.preferences()
        store.setSecret("model.compatible", fixtureKey)
        store.saveChatGptAccounts(listOf(fixtureAccount))
        store.savePreferences(prefs.copy(active = "compatible", chatGptAccount = fixtureAccount.clientId,
            profiles = prefs.profiles.map { if (it.id == "compatible") it.copy(base = "https://example.invalid/v1", model = "fixture-api") else it }))
        val host = store.chatGptHost()
        assertTrue(host.startsWith("urn:uuid:"))
        File(context.filesDir, "upgrade-host-fixture").writeText(host)
        assertEquals(fixtureKey, store.secret("model.compatible"))
    }

    @Test
    fun readsAfterInstallingUpdateWithoutPrompts() {
        testVersion("0.4.0")
        val store = LocalStore(context)
        val prefs = store.preferences()
        val vault = File(context.noBackupFilesDir, "machine-login.aes")
        assertTrue(vault.isFile)
        assertEquals("compatible", prefs.active)
        assertEquals("fixture-api", prefs.profiles.single { it.id == "compatible" }.model)
        assertEquals(fixtureAccount.clientId, prefs.chatGptAccount)
        val reopened = LocalStore(context)
        assertEquals(fixtureAccount, reopened.chatGptAccounts().single())
        assertEquals(File(context.filesDir, "upgrade-host-fixture").readText(), reopened.chatGptHost())
        assertEquals(fixtureKey, reopened.secret("model.compatible"))
        val raw = vault.readBytes().toString(Charsets.UTF_8)
        assertFalse(raw.contains(fixtureKey))
        assertFalse(raw.contains(fixtureAccount.refreshToken))

        val legacy = context.getSharedPreferences("andmore_private", 0)
        assertFalse(legacy.contains("key.model.compatible"))
        assertFalse(legacy.contains("chatgpt.accounts"))
    }
}
