package ai.andmore

import ai.andmore.ui.Appearance
import ai.andmore.ui.AppearanceMode
import ai.andmore.ui.AppearanceStore
import ai.andmore.ui.MaterialStyle
import ai.andmore.ui.ThemePreset
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppearanceUiTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrument)
    private val context = instrument.targetContext

    private fun text(value: String): UiObject2 =
        checkNotNull(device.wait(Until.findObject(By.text(value)), 12_000)) { "Missing $value" }

    private fun openStudio() {
        checkNotNull(device.wait(Until.findObject(By.desc("更多功能")), 15_000)).click()
        text("设置").click()
        text("外观").click()
        text("实时预览")
    }

    private fun scrollTo(value: String): UiObject2 {
        repeat(12) {
            device.findObject(By.text(value))?.let { return it }
            device.swipe(device.displayWidth / 2, (device.displayHeight * .78).toInt(),
                device.displayWidth / 2, (device.displayHeight * .35).toInt(), 18)
        }
        return text(value)
    }

    @Test fun livePreviewPersistsAcrossActivityRestartAndResets() {
        // This test changes appearance settings and takes real emulator screenshots only on an isolated device.
        assumeTrue(InstrumentationRegistry.getArguments().getString("andmore_appearance") == "isolated_emulator")
        val store = AppearanceStore(context)
        val original = store.read()
        assumeTrue("Do not replace an existing wallpaper during instrumentation", original.wallpaper == null)
        val shots = context.getExternalFilesDir("appearance-shots")
        try {
            store.write(Appearance(mode = AppearanceMode.LIGHT, material = MaterialStyle.GLASS))
            ActivityScenario.launch(MainActivity::class.java).use {
                if (shots != null) assertTrue(device.takeScreenshot(File(shots, "android-ice-chat.png")))
                openStudio()
                text("深色").click()
                scrollTo("淡薄荷").click()
                assertEquals(AppearanceMode.DARK, AppearanceStore(context).read().mode)
                assertEquals(ThemePreset.MINT, AppearanceStore(context).read().preset)
                if (shots != null) assertTrue(device.takeScreenshot(File(shots, "android-mint-settings.png")))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                if (shots != null) assertTrue(device.takeScreenshot(File(shots, "android-mint-chat-restarted.png")))
                openStudio()
                assertEquals(ThemePreset.MINT, AppearanceStore(context).read().preset)
                scrollTo("恢复默认外观").click()
                assertEquals(Appearance(mode = AppearanceMode.SYSTEM), AppearanceStore(context).read())
            }
        } finally {
            store.write(original)
        }
    }
}
