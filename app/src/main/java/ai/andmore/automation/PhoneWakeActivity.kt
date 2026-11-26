package ai.andmore.automation

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun wakeForPhoneTask(context: Context): Boolean {
    if (phoneInteractive(context)) return true
    return withContext(Dispatchers.Main.immediate) {
        val lock = context.getSystemService(KeyguardManager::class.java)
        if (lock.isDeviceSecure) return@withContext false
        val service = ConversationAccessibility.attached ?: return@withContext false
        val intent = Intent(service, PhoneWakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { service.startActivity(intent) }.isFailure) return@withContext false
        withTimeoutOrNull(6_500) {
            while (!phoneInteractive(context)) delay(150)
            // 等临时亮屏页退出，原应用的窗口恢复后再继续核对。
            delay(450)
            phoneInteractive(context)
        } ?: false
    }
}

/** 独立的临时页面，用 Android 系统接口唤醒并收起无密码锁屏。 */
class PhoneWakeActivity : Activity() {
    private var requested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            finish()
            return
        }
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val status = TextView(this).apply {
            text = "Andmore AI 正在继续手机任务"
            gravity = Gravity.CENTER
        }
        setContentView(status)
        status.postDelayed({ if (!isDestroyed) finish() }, 5_000)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || requested || isFinishing) return
        requested = true
        val lock = getSystemService(KeyguardManager::class.java)
        if (lock.isDeviceSecure || !lock.isKeyguardLocked) {
            finish()
            return
        }
        lock.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = finish()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
    }
}
