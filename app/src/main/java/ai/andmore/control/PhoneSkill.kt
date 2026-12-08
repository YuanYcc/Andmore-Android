package ai.andmore.control

import kotlinx.serialization.Serializable

@Serializable
internal data class SkillStep(
    val action: String, val before: String, val after: String, val node: String? = null,
    val checked: Boolean? = null, val direction: String? = null, val replayable: Boolean = false
)

@Serializable
internal data class PhoneSkill(
    val id: String, val title: String, val app: String, val pkg: String, val version: Long, val createdAt: Long,
    val steps: List<SkillStep>, val enabled: Boolean = false, val lastResult: String? = null
) {
    val canReplay get() = steps.isNotEmpty() && steps.all { it.replayable } &&
        steps.zipWithNext().all { (previous, next) -> previous.after == next.before }
}

internal fun retainPhoneSkills(items: List<PhoneSkill>) = items.distinctBy { it.id }.take(16)

// 只自动回放已知的导航入口。通用点击和输入可生成历史，不能直接复用执行。
internal fun knownSkillNavigation(pkg: String, label: String): Boolean = pkg == hiddifyPackage &&
    label.trim().lowercase() in setOf(
        "settings", "设置", "route", "routes", "routing", "路由", "路由设置",
        "app-based routing", "app based routing", "per-app proxy", "按应用路由", "应用分流",
        "select apps", "select applications", "选择应用", "选择应用程序", "应用列表"
    )
