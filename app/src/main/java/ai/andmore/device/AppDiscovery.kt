package ai.andmore.device

import android.icu.text.Transliterator
import java.text.Normalizer
import java.util.Locale

data class AppFileEvidence(val path: String, val kind: String, val pkg: String? = null)
data class AppOpening(val pkg: String, val at: Long)
data class AppLookup(val apps: List<InstalledApp>, val files: List<AppFileEvidence>,
                     val recent: List<AppOpening>, val usageAllowed: Boolean,
                     val storageAllowed: Boolean, val limited: Boolean)

// 别名只用于定位候选；已安装状态必须从系统包管理器核实。
internal val knownAppNames = mapOf(
    "com.tencent.tmgp.dfm" to listOf("三角洲行动", "三角洲", "Delta Force Mobile", "DFM", "sanjiaozhouxingdong"),
    "ctrip.android.view" to listOf("携程旅行", "携程", "Ctrip", "xiechenglvxing"),
    "ctrip.english" to listOf("Trip.com", "携程国际"),
    "com.tencent.mm" to listOf("微信", "WeChat", "weixin"),
    "tv.danmaku.bili" to listOf("哔哩哔哩", "Bilibili", "B站"),
    "com.autonavi.minimap" to listOf("高德地图", "高德", "Amap"),
    "com.ss.android.ugc.aweme" to listOf("抖音", "Douyin"),
    "com.tencent.mobileqq" to listOf("QQ"),
    "app.hiddify.com" to listOf("Hiddify")
)

internal class NameMatcher(query: String) {
    private val target = clean(query)
    private val pinyin = romanize(query)

    private fun clean(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKD)
        .lowercase(Locale.ROOT).replace("u\u0308", "v").filter(Char::isLetterOrDigit)

    private fun romanize(value: String) = if (value.any { it in '\u3400'..'\u9fff' }) {
        clean(checkNotNull(latin.get()).transliterate(value))
    } else clean(value)

    fun score(value: String): Int {
        if (target.isEmpty()) return 0
        val name = clean(value)
        if (name == target) return 100
        if (target.length >= 2 && name.startsWith(target)) return 84
        if (target.length >= 2 && target in name) return 72
        val roman = romanize(value)
        if (pinyin.isNotEmpty() && roman.replace('v', 'u') == pinyin.replace('v', 'u')) return 96
        if (pinyin.length >= 3 && pinyin.replace('v', 'u') in roman.replace('v', 'u')) return 64
        return 0
    }

    companion object {
        // ICU 的转换器实例不保证线程安全。
        private val latin = ThreadLocal.withInitial { Transliterator.getInstance("Han-Latin") }
    }
}

internal fun packageTerms(pkg: String): List<String> = listOf(pkg) + knownAppNames[pkg].orEmpty()
