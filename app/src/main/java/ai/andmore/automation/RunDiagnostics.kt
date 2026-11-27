package ai.andmore.automation

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.time.Instant

// 只写入固定的生命周期事件。保留首次记录时间和最近 200 条事件。
internal object RunDiagnostics {
    private const val file = "run_diagnostics"

    @Synchronized
    fun record(context: Context, event: String) {
        runCatching {
            val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val line = "${Instant.ofEpochMilli(now)} pid=${Process.myPid()} $event"
            val previous = prefs.getString("events", "").orEmpty().lineSequence()
                .filter(String::isNotEmpty).toList()
            prefs.edit().putLong("first", prefs.getLong("first", now))
                .putString("events", (previous + line).takeLast(200).joinToString("\n")).apply()
        }
    }

    fun report(context: Context): String {
        val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
        val first = prefs.getLong("first", System.currentTimeMillis())
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        val exits = runCatching {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 20)
                .filter { it.timestamp >= pkg.firstInstallTime }
        }.getOrDefault(emptyList())
        return buildString {
            appendLine("Andmore ${pkg.versionName} | Android ${Build.VERSION.RELEASE} | ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("首次安装 ${Instant.ofEpochMilli(pkg.firstInstallTime)}")
            appendLine("首次记录 ${Instant.ofEpochMilli(first)}")
            appendLine("当前无障碍 ${readAccessibilityStatus(context)}")
            appendLine("通知读取授权 ${MessageNotifications.accessGranted(context)}")
            appendLine("通知监听连接 ${MessageNotifications.connections.value} | 重连状态 ${MessageNotifications.bindingStatus.value}")
            val automation = AutomationRuntime.read(context)
            appendLine("重要消息启用 ${automation.settings.enabled} | 微信来源 ${"com.tencent.mm" in automation.settings.apps}" +
                " | 逐条确认 ${automation.settings.review} | 初筛间隔 ${automation.settings.triageIntervalMinutes} 分钟")
            appendLine("待处理 ${automation.queue.size} | 最近留痕 ${automation.traces.size}")
            appendLine()
            appendLine("应用事件（最近 200 条）")
            appendLine(prefs.getString("events", "").orEmpty())
            appendLine("Android 进程退出记录（reason 为系统代码）")
            if (exits.isEmpty()) appendLine("无可用记录")
            exits.forEach {
                appendLine("${Instant.ofEpochMilli(it.timestamp)} pid=${it.pid} reason=${it.reason} status=${it.status}")
            }
        }
    }
}
