package ai.andmore.device

import ai.andmore.agent.ServiceError
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri

data class Destination(val name: String, val title: String, val pkg: String?, val home: String)

object AppLinks {
    val destinations = listOf(
        Destination("meituan", "美团", "com.sankuai.meituan", "https://i.meituan.com/"),
        Destination("steam", "Steam", "com.valvesoftware.android.steam.community", "https://store.steampowered.com/"),
        Destination("bilibili", "哔哩哔哩", "tv.danmaku.bili", "https://m.bilibili.com/"),
        Destination("youtube", "YouTube", "com.google.android.youtube", "https://www.youtube.com/"),
        Destination("douyin", "抖音", "com.ss.android.ugc.aweme", "https://www.douyin.com/"),
        Destination("wechat", "微信", "com.tencent.mm", "https://weixin.qq.com/"),
        Destination("gmail", "Gmail", "com.google.android.gm", "https://mail.google.com/"),
        Destination("twitch", "Twitch", "tv.twitch.android.app", "https://www.twitch.tv/"),
        Destination("google_maps", "Google Maps", "com.google.android.apps.maps", "https://www.google.com/maps/"),
        Destination("amap", "高德地图", "com.autonavi.minimap", "https://www.amap.com/"),
        Destination("playstation", "PlayStation", "com.scee.psxandroid", "https://www.playstation.com/"),
        Destination("xbox", "Xbox", "com.microsoft.xboxone.smartglass", "https://www.xbox.com/"),
        Destination("browser", "系统浏览器", null, "https://www.google.com/")
    )

    fun validHttps(raw: String): Boolean = runCatching {
        val uri = Uri.parse(raw)
        uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null
    }.getOrDefault(false)

    fun preferred(url: String): Destination? {
        val host = Uri.parse(url).host?.lowercase() ?: return null
        fun matches(domain: String) = host == domain || host.endsWith(".$domain")
        val name = when {
            matches("meituan.com") -> "meituan"
            matches("steampowered.com") || matches("steamcommunity.com") -> "steam"
            matches("bilibili.com") || matches("b23.tv") -> "bilibili"
            matches("youtube.com") || matches("youtu.be") -> "youtube"
            matches("douyin.com") || matches("iesdouyin.com") -> "douyin"
            host == "mail.google.com" -> "gmail"
            matches("weixin.qq.com") -> "wechat"
            matches("twitch.tv") -> "twitch"
            matches("amap.com") -> "amap"
            matches("google.com") && Uri.parse(url).path.orEmpty().startsWith("/maps") || matches("maps.app.goo.gl") -> "google_maps"
            matches("playstation.com") -> "playstation"
            matches("xbox.com") -> "xbox"
            else -> return null
        }
        return destinations.first { it.name == name }
    }

    fun open(activity: Activity, url: String, destination: Destination? = preferred(url), launcher: Boolean = false): String {
        if (!validHttps(url)) throw ServiceError("只允许打开有效的 HTTPS 目标")
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        if (destination?.name == "browser") {
            val browser = activity.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER), 0
            )?.activityInfo?.packageName
            if (browser != null && launch(activity, Intent(view).setPackage(browser))) return "已交给系统浏览器"
        }
        destination?.pkg?.let { pkg ->
            if (launcher && activity.packageManager.getLaunchIntentForPackage(pkg)?.let { launch(activity, it) } == true)
                return "已打开 ${destination.title}"
            deepLink(url, destination)?.let {
                if (launch(activity, Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(pkg)))
                    return "已打开 ${destination.title}"
            }
            if (launch(activity, Intent(view).setPackage(pkg))) return "已打开 ${destination.title}"
        }
        if (!launch(activity, view)) throw ServiceError("设备没有可处理该链接的应用")
        return "已交给系统处理网页链接"
    }

    private fun deepLink(url: String, dest: Destination): String? {
        val u = Uri.parse(url)
        return when (dest.name) {
            "youtube" -> (if (u.host == "youtu.be") u.lastPathSegment else u.getQueryParameter("v"))
                ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }?.let { "vnd.youtube:$it" }
            "steam" -> u.pathSegments.takeIf { it.firstOrNull() == "app" }?.getOrNull(1)
                ?.toIntOrNull()?.let { "steam://store/$it" }
            "bilibili" -> u.pathSegments.takeIf { it.firstOrNull() == "video" }?.getOrNull(1)
                ?.takeIf { it.matches(Regex("BV[A-Za-z0-9]+")) }?.let { "bilibili://video/$it" }
            "amap" -> if (u.host == "uri.amap.com" && u.path == "/navigation" &&
                u.getQueryParameter("to")?.split(',')?.takeIf { it.size >= 2 }?.take(2)?.all { it.toDoubleOrNull()?.isFinite() == true } == true) {
                val to = u.getQueryParameter("to")!!.split(',')
                Uri.Builder().scheme("androidamap").authority("route").path("plan")
                    .appendQueryParameter("sourceApplication", "Andmore AI")
                    .appendQueryParameter("dlon", to[0]).appendQueryParameter("dlat", to[1])
                    .appendQueryParameter("dname", to.getOrNull(2).orEmpty())
                    .appendQueryParameter("dev", "0")
                    .appendQueryParameter("t", if (u.getQueryParameter("mode") == "walk") "2" else "0").build().toString()
            } else null
            else -> null
        }
    }

    private fun launch(activity: Activity, intent: Intent): Boolean = try {
        activity.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
