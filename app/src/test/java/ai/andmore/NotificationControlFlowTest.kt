package ai.andmore

import ai.andmore.agent.*
import ai.andmore.automation.*
import ai.andmore.control.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class NotificationControlFlowTest {
    @Test
    fun resolvesAccessibilityWhileSystemServiceRebinds() {
        assertEquals(AccessibilityStatus.CONNECTING, ai.andmore.automation.resolveAccessibility(false, true, false))
        assertEquals(AccessibilityStatus.READY, ai.andmore.automation.resolveAccessibility(false, true, true))
        assertEquals(AccessibilityStatus.CONNECTING, ai.andmore.automation.resolveAccessibility(null, false, false))
        assertEquals(AccessibilityStatus.OFF, ai.andmore.automation.resolveAccessibility(false, false, true))
    }

    @Test
    fun appSelectionAndPerAppReplyContactsStayIndependent() {
        val inherited = "examples.inherited"
        val special = "examples.custom"
        val unrestricted = "examples.all"
        val settings = AutomationSettings(enabled = true, apps = setOf(inherited, special, unrestricted),
            contacts = " 小李 \n小李\n", sendReplies = true,
            appContacts = mapOf(special to listOf("小王"), unrestricted to emptyList()))
        assertTrue(settings.acceptsApp(special))
        assertFalse(settings.acceptsApp("examples.unselected"))
        fun item(pkg: String, sender: String) = IncomingMessage("id", "key", pkg, sender, "正文", 1L)
        assertTrue(settings.matchesNamedContact(item(inherited, "小李")))
        assertFalse(settings.matchesNamedContact(item(special, "小李")))
        assertTrue(settings.matchesNamedContact(item(special, "小王")))
        assertFalse(settings.matchesNamedContact(item(unrestricted, "自由")))
        assertFalse(settings.copy(enabled = false).acceptsApp(special))
        assertFalse(settings.replyAllowed(item("examples.unselected", "小李")))
        assertTrue(settings.replyAllowed(item(special, "小王")))
        assertFalse(settings.replyAllowed(item(unrestricted, "自由")))
        assertFalse(settings.replyAllowed(item(special, "小王").copy(group = true)))
        assertTrue(settings.canReplyToNamedContacts())
        assertFalse(settings.copy(apps = setOf(unrestricted)).canReplyToNamedContacts())
    }

    @Test
    fun oldSettingsAndNewAppLabelRemainReadable() {
        val legacy = json.decodeFromString<AutomationSettings>("""{"enabled":true,"apps":["examples.old"],"contacts":"老朋友"}""")
        assertTrue(legacy.acceptsApp("examples.old"))
        assertEquals(setOf("老朋友"), legacy.namedContacts("examples.old"))
        assertTrue(legacy.appContacts.isEmpty())
        val notice = IncomingMessage("id", "key", "examples.old", "老朋友", "正文", 0, sourceTitle = "本地应用")
        assertTrue(legacy.textForModel(notice).contains("本地应用"))
        assertTrue(validNotificationPackage("org.mozilla.firefox"))
        assertFalse(validNotificationPackage("org.mozilla:firefox"))
    }

    @Test
    fun systemPermissionAndConnectionAreIndependent() {
        val full = "ai.andmore/ai.andmore.automation.ConversationAccessibility"
        val short = "ai.andmore/.automation.ConversationAccessibility"
        assertTrue(containsAccessibilityComponent("android/.TalkBack:$short", full, short))
        assertTrue(containsAccessibilityComponent(full, full, short))
        assertFalse(containsAccessibilityComponent("fake.$full", full, short))
        assertEquals(AccessibilityStatus.OFF, accessibilityStatus(false, true))
        assertEquals(AccessibilityStatus.CONNECTING, accessibilityStatus(true, false))
        assertEquals(AccessibilityStatus.READY, accessibilityStatus(true, true))
    }

    @Test
    fun selfCheckRequiresReadBackAfterClickAndTyping() = runTest {
        val actions = mutableListOf<String>()
        var clicked = false
        var input = ""
        verifyPhoneControls { name, args ->
            actions += name
            when (name) {
                "inspect_phone" -> ToolResult("fixture", obj("nodes" to arr(listOfNotNull(
                    obj("id" to 7, "label" to checkButton, "clickable" to true),
                    obj("id" to 8, "label" to input, "editable" to true),
                    obj("id" to 9, "label" to checkedMessage).takeIf { clicked }
                ))))
                "click_phone_node" -> {
                    assertEquals(7, args.int("id"))
                    clicked = true
                    ToolResult("fixture")
                }
                "type_phone_text" -> {
                    assertEquals(8, args.int("id"))
                    input = args.str("text")
                    ToolResult("fixture")
                }
                else -> error("unexpected operation")
            }
        }
        assertEquals(listOf("inspect_phone", "click_phone_node", "inspect_phone", "type_phone_text", "inspect_phone"), actions)
        assertEquals(checkText, input)
    }

    @Test
    fun selfCheckDoesNotCallTypingWhenClickWasNotObserved() = runTest {
        val actions = mutableListOf<String>()
        val result = runCatching {
            verifyPhoneControls { name, _ ->
                actions += name
                ToolResult("fixture", obj("nodes" to arr(listOf(obj("id" to 7, "label" to checkButton, "clickable" to true)))))
            }
        }
        assertEquals("self_check_click", (result.exceptionOrNull() as? ControlFailure)?.stage)
        assertFalse("type_phone_text" in actions)
    }
}
