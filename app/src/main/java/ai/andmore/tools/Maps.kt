package ai.andmore.tools

import ai.andmore.agent.*
import ai.andmore.device.Position
import ai.andmore.device.distanceMeters
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject

data class PlaceQuery(
    val term: String, val radius: Int, val open: Boolean, val rating: Double?,
    val budget: Double?, val restaurant: Boolean
)

data class Place(
    val id: String, val name: String, val address: String, val hours: String, val open: Boolean?,
    val rating: Double?, val link: String, val nav: String, val point: Position?, val distance: Int?,
    val budget: Double? = null, val priceLevel: String = "", val source: String
) {
    fun data() = obj("place_id" to id, "name" to name, "address" to address, "opening_hours" to hours,
        "open_now" to open, "rating" to rating, "distance_meters" to distance,
        "approx_cost_cny" to budget, "price_level" to priceLevel, "url" to link, "source" to source)
    fun card() = ResultCard(Kind.PLACE, name, source, link, address,
        detail = listOfNotNull(
            distance?.let { if (it < 1_000) "直线 ${it} 米" else "直线 %.1f 公里".format(java.util.Locale.ROOT, it / 1000.0) },
            open?.let { if (it) "营业中" else "当前休息" },
            hours.take(280).takeIf(String::isNotBlank),
            priceLevel.takeIf(String::isNotBlank)
        ).joinToString(" · "),
        price = budget?.let { "参考人均 ¥$it" }, rating = rating?.toString(), navigation = nav,
        latitude = point?.lat, longitude = point?.lng)
}

data class Route(val title: String, val meters: Int, val seconds: Int, val link: String,
                 val mode: String, val source: String, val point: Position? = null) {
    fun result() = ToolResult(source,
        obj("distance_meters" to meters, "duration_seconds" to seconds, "mode" to mode),
        listOf(ResultCard(Kind.MAP, title, source, link,
            subtitle = if (mode == "walk") "步行" else "驾车",
            detail = "$meters 米 · 约 ${(seconds + 59) / 60} 分钟", navigation = link,
            latitude = point?.lat, longitude = point?.lng)), sensitive = true)
}

interface Maps {
    val source: String
    suspend fun search(origin: Position, query: PlaceQuery): List<Place>
    suspend fun details(id: String): Place
    suspend fun route(origin: Position, target: String, mode: String): Route
}

fun link(url: String, vararg params: Pair<String, String?>) = Http.endpoint(url, *params).toString()

class GoogleMaps(private val http: Http, private val key: String) : Maps {
    override val source = "Google Maps"
    private val fields = "id,displayName,formattedAddress,location,googleMapsUri,rating,currentOpeningHours,regularOpeningHours,priceLevel"
    private fun headers(mask: String) = mapOf("X-Goog-Api-Key" to key, "X-Goog-FieldMask" to mask)

    override suspend fun search(origin: Position, query: PlaceQuery): List<Place> {
        val raw = http.post("https://places.googleapis.com/v1/places:searchText", obj(
            "textQuery" to query.term, "pageSize" to 16,
            "includedType" to "restaurant".takeIf { query.restaurant },
            "openNow" to true.takeIf { query.open }, "minRating" to query.rating?.coerceIn(0.0, 5.0),
            "rankPreference" to "DISTANCE",
            "locationBias" to obj("circle" to obj("center" to coords(origin), "radius" to query.radius.toDouble()))
        ), headers(fields.split(',').joinToString(",") { "places.$it" }), retry = true)
        return raw["places"].items().map { place(it.fields(), origin) }.filter {
            it.distance?.let { d -> d <= query.radius } == true &&
                (!query.open || it.open == true) &&
                (query.rating == null || (it.rating ?: -1.0) >= query.rating)
        }.sortedBy { it.distance }
    }

    override suspend fun details(id: String): Place {
        if (!id.matches(Regex("[A-Za-z0-9_-]{3,180}"))) throw ServiceError("需要 Google Maps 地点 ID")
        return place(http.get("https://places.googleapis.com/v1/places/$id", headers = headers(fields)))
    }

    override suspend fun route(origin: Position, target: String, mode: String): Route {
        val place = runCatching { target.startsWith("ChIJ") || target.startsWith("GhIJ") }.getOrDefault(false)
        val destination = if (place) obj("placeId" to target) else obj("address" to target)
        val raw = http.post("https://routes.googleapis.com/directions/v2:computeRoutes", obj(
            "origin" to obj("location" to obj("latLng" to coords(origin))), "destination" to destination,
            "travelMode" to if (mode == "walk") "WALK" else "DRIVE"
        ), headers("routes.distanceMeters,routes.duration,routes.legs.endLocation.latLng"), retry = true)
        val route = raw["routes"].items().firstOrNull().fields()
        val meters = route.int("distanceMeters") ?: throw ServiceError("Google Maps 未返回可用路线")
        val seconds = route.str("duration").removeSuffix("s").toDoubleOrNull()?.toInt()
            ?: throw ServiceError("Google Maps 未返回路线耗时")
        val endPoint = point(route["legs"].items().lastOrNull().fields()["endLocation"].fields()["latLng"].fields())
        val url = link("https://www.google.com/maps/dir/", "api" to "1",
            "destination" to if (place) endPoint?.let { "${it.lat},${it.lng}" } ?: target else target,
            "destination_place_id" to target.takeIf { place },
            "travelmode" to if (mode == "walk") "walking" else "driving")
        return Route("Google Maps 路线", meters, seconds, url, mode, source, endPoint)
    }

    private fun coords(p: Position) = obj("latitude" to p.lat, "longitude" to p.lng)
    private fun point(raw: JsonObject): Position? {
        val lat = raw.num("latitude") ?: return null
        val lng = raw.num("longitude") ?: return null
        return Position(lat, lng, 0f, "", source)
    }

    private fun place(raw: JsonObject, origin: Position? = null): Place {
        val id = raw.str("id")
        val name = raw["displayName"].fields().str("text")
        val map = raw.str("googleMapsUri").takeIf { it.startsWith("https://") }
            ?: link("https://www.google.com/maps/search/", "api" to "1", "query" to name, "query_place_id" to id)
        val p = point(raw["location"].fields())
        val currentHours = raw["currentOpeningHours"].fields()
        val regularHours = raw["regularOpeningHours"].fields()
        val hours = (currentHours["weekdayDescriptions"] ?: regularHours["weekdayDescriptions"]).items()
            .map { it.text() }.joinToString("；")
        val nav = link("https://www.google.com/maps/dir/", "api" to "1", "destination" to name, "destination_place_id" to id)
        return Place(id, name, raw.str("formattedAddress"), hours, currentHours.bool("openNow"), raw.num("rating"),
            map, nav, p, if (origin != null && p != null) distanceMeters(origin, p) else null,
            priceLevel = when (raw.str("priceLevel")) {
                "PRICE_LEVEL_FREE" -> "免费"
                "PRICE_LEVEL_INEXPENSIVE" -> "价格等级：实惠"
                "PRICE_LEVEL_MODERATE" -> "价格等级：中等"
                "PRICE_LEVEL_EXPENSIVE" -> "价格等级：较高"
                "PRICE_LEVEL_VERY_EXPENSIVE" -> "价格等级：很高"
                else -> ""
            }, source = source)
    }
}

class Amap(private val http: Http, private val key: String) : Maps {
    override val source = "高德地图"
    private suspend fun get(path: String, vararg params: Pair<String, String?>): JsonObject {
        val result = http.get("https://restapi.amap.com/$path", *params, "key" to key)
        if (result.str("status") != "1") throw ServiceError("高德地图请求失败（${result.str("infocode").filter(Char::isDigit)}），请检查配额和 Web 服务权限")
        return result
    }

    private suspend fun convert(p: Position): Position {
        val result = get("v3/assistant/coordinate/convert", "locations" to "${p.lng},${p.lat}", "coordsys" to "gps")
        return point(result.str("locations")) ?: throw ServiceError("高德地图未返回转换后的坐标")
    }

    override suspend fun search(origin: Position, query: PlaceQuery): List<Place> {
        val center = convert(origin)
        val raw = get("v5/place/around", "location" to "${center.lng},${center.lat}", "radius" to query.radius.toString(),
            "keywords" to query.term, "types" to "050000".takeIf { query.restaurant }, "sortrule" to "distance",
            "show_fields" to "business", "page_size" to "20")
        return raw["pois"].items().map { place(it.fields(), center) }.filter {
            it.distance?.let { d -> d <= query.radius } == true &&
                (!query.open || it.open == true) &&
                (query.rating == null || (it.rating ?: -1.0) >= query.rating) &&
                (query.budget == null || (it.budget ?: Double.MAX_VALUE) <= query.budget)
        }.sortedBy { it.distance }
    }

    override suspend fun details(id: String): Place {
        val raw = get("v5/place/detail", "id" to id, "show_fields" to "business")
        val poi = raw["pois"].items().firstOrNull() ?: throw ServiceError("高德地图未找到该地点")
        return place(poi.fields())
    }

    override suspend fun route(origin: Position, target: String, mode: String): Route {
        val start = convert(origin)
        val dest = point(target) ?: details(target).point ?: throw ServiceError("需要高德地点 ID 或 GCJ-02 坐标")
        val raw = get(if (mode == "walk") "v5/direction/walking" else "v5/direction/driving",
            "origin" to "${start.lng},${start.lat}", "destination" to "${dest.lng},${dest.lat}",
            "show_fields" to "cost")
        val path = raw["route"].fields()["paths"].items().firstOrNull().fields()
        val meters = path.str("distance").toIntOrNull() ?: throw ServiceError("高德地图未返回可用路线")
        val seconds = path["cost"].fields().str("duration").toIntOrNull()
            ?: throw ServiceError("高德地图未返回路线耗时")
        return Route("高德地图路线", meters, seconds, nav(dest, "目的地", mode), mode, source, dest)
    }

    private fun nav(p: Position, label: String, mode: String = "drive") = link(
        "https://uri.amap.com/navigation", "to" to "${p.lng},${p.lat},$label",
        "mode" to mode, "coordinate" to "gaode", "callnative" to "1"
    )

    private fun point(raw: String): Position? {
        val pair = raw.split(',')
        if (pair.size != 2) return null
        val lng = pair[0].toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        val lat = pair[1].toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        return Position(lat, lng, 0f, "", source)
    }

    private fun place(raw: JsonObject, center: Position? = null): Place {
        val p = point(raw.str("location"))
        val name = raw.str("name")
        val business = raw["business"].fields()
        val hoursToday = business.str("opentime_today")
        val map = if (p != null) link("https://uri.amap.com/marker", "position" to "${p.lng},${p.lat}",
            "name" to name, "coordinate" to "gaode", "callnative" to "1") else
            link("https://uri.amap.com/search", "keyword" to name)
        return Place(raw.str("id"), name, raw.str("address"), business.str("opentime_week").ifBlank { hoursToday },
            currentAmapHours(hoursToday), business.num("rating"), map, p?.let { nav(it, name) } ?: map,
            p, raw.str("distance").toIntOrNull() ?: if (center != null && p != null) distanceMeters(center, p) else null,
            budget = business.num("cost"), source = source)
    }
}

fun currentAmapHours(hours: String, now: LocalTime = LocalTime.now(ZoneId.of("Asia/Shanghai"))): Boolean? {
    if (hours.contains("24小时") || hours.trim() == "00:00-24:00") return true
    if (hours.trim() in setOf("休息", "暂停营业", "休业")) return false
    val ranges = Regex("(\\d{1,2}):(\\d{2})\\s*[-–—~至]\\s*(\\d{1,2}):(\\d{2})").findAll(hours).toList()
    if (ranges.isEmpty()) return null
    val minute = now.hour * 60 + now.minute
    fun minutes(h: String, m: String): Int? {
        val hh = h.toInt()
        val mm = m.toInt()
        if (hh !in 0..24 || mm !in 0..59 || hh == 24 && mm != 0) return null
        return hh * 60 + mm
    }
    var overnight = false
    for (range in ranges) {
        val (_, h1, m1, h2, m2) = range.groupValues
        val start = minutes(h1, m1) ?: return null
        val end = minutes(h2, m2) ?: return null
        if (start == end) return null
        if (end < start) {
            overnight = true
            if (minute >= start) return true
        } else if (minute in start until end) return true
    }
    // 跨午夜时，凌晨是否营业取决于前一日的营业时段。
    return if (overnight || minute < 360) null else false
}
