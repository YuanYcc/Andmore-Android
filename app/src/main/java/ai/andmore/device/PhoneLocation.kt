package ai.andmore.device

import ai.andmore.agent.ServiceError
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.system.measureTimeMillis

data class Position(val lat: Double, val lng: Double, val accuracy: Float, val time: String,
                    val provider: String, val city: String = "", val district: String = "")

class PhoneLocation(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    fun permitted() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission")
    suspend fun current(): Position {
        if (!permitted()) throw ServiceError("定位权限未授权")
        if (!manager.isLocationEnabled) throw ServiceError("系统位置服务已关闭")
        val precise = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val gps = precise && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        val network = manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        val fused = manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)
        // 优先真 GPS。室内或仅授予大致位置时明确返回实际 Android provider。
        val location = (if (gps) withTimeoutOrNull(8_000) { sample(LocationManager.GPS_PROVIDER) } else null)
            ?: (if (fused) withTimeoutOrNull(5_000) { sample(LocationManager.FUSED_PROVIDER) } else null)
            ?: (if (network) withTimeoutOrNull(4_000) { sample(LocationManager.NETWORK_PROVIDER) } else null)
            ?: throw ServiceError("暂未取得 Android 定位，请移动到开阔区域或检查位置权限")
        val ageSeconds = (android.os.SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000_000
        if (ageSeconds > 90) throw ServiceError("Android 只提供了过期定位，请重新获取")
        val address = withTimeoutOrNull(2_500) { address(location) }
        return Position(location.latitude, location.longitude, location.accuracy, Instant.ofEpochMilli(location.time).toString(),
            location.provider.orEmpty(), address?.locality ?: address?.adminArea.orEmpty(),
            address?.subLocality ?: address?.subAdminArea.orEmpty())
    }

    @SuppressLint("MissingPermission")
    private suspend fun sample(provider: String): Location? = suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        manager.getCurrentLocation(provider, signal, context.mainExecutor) {
            if (continuation.isActive) continuation.resume(it)
        }
    }

    private suspend fun address(location: Location): Address? = suspendCancellableCoroutine { c ->
        if (!Geocoder.isPresent()) {
            c.resume(null)
            return@suspendCancellableCoroutine
        }
        try {
            Geocoder(context).getFromLocation(location.latitude, location.longitude, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                    if (c.isActive) c.resume(addresses.firstOrNull())
                }
                override fun onError(errorMessage: String?) {
                    if (c.isActive) c.resume(null)
                }
            })
        } catch (_: IOException) {
            if (c.isActive) c.resume(null)
        } catch (_: IllegalArgumentException) {
            if (c.isActive) c.resume(null)
        }
    }
}

fun distanceMeters(a: Position, b: Position): Int {
    val r = Math.PI / 180
    val dLat = (b.lat - a.lat) * r
    val dLng = (b.lng - a.lng) * r
    val h = kotlin.math.sin(dLat / 2).let { it * it } +
        kotlin.math.cos(a.lat * r) * kotlin.math.cos(b.lat * r) * kotlin.math.sin(dLng / 2).let { it * it }
    return (12_742_000 * kotlin.math.asin(kotlin.math.sqrt(h.coerceIn(0.0, 1.0)))).toInt()
}
