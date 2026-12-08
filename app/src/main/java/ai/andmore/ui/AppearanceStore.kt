package ai.andmore.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

/** Appearance has its own file. It never changes credentials, chat storage, or runtime permissions. */
internal class AppearanceStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("andmore_appearance", Context.MODE_PRIVATE)
    private val directory = File(app.filesDir, "appearance")

    fun read(): Appearance = Appearance(
        mode = prefs.enum<AppearanceMode>("mode"),
        material = prefs.enum<MaterialStyle>("material") ?: MaterialStyle.GLASS,
        preset = prefs.enum<ThemePreset>("preset") ?: ThemePreset.ICE,
        accent = prefs.value<Int>("accent"),
        background = prefs.value<Int>("background"),
        wallpaper = prefs.value<String>("wallpaper"),
        opacity = prefs.value<Float>("opacity") ?: .88f,
        blur = prefs.value<Float>("blur") ?: 12f,
        radius = prefs.value<Float>("radius") ?: 18f,
        font = prefs.value<Float>("font") ?: 1f,
        density = prefs.enum<InterfaceDensity>("density") ?: InterfaceDensity.COMFORTABLE,
        animations = prefs.value<Boolean>("animations") ?: true,
        motion = prefs.value<Float>("motion") ?: .75f
    ).sanitized()

    fun write(value: Appearance) {
        val v = value.sanitized()
        prefs.edit().apply {
            putString("mode", v.mode?.name)
            putString("material", v.material.name)
            putString("preset", v.preset.name)
            if (v.accent != null) putInt("accent", v.accent) else remove("accent")
            if (v.background != null) putInt("background", v.background) else remove("background")
            putString("wallpaper", v.wallpaper)
            putFloat("opacity", v.opacity)
            putFloat("blur", v.blur)
            putFloat("radius", v.radius)
            putFloat("font", v.font)
            putString("density", v.density.name)
            putBoolean("animations", v.animations)
            putFloat("motion", v.motion)
        }.apply()
    }

    fun wallpaperFile(name: String?): File? =
        name?.takeIf(Appearance.WALLPAPER_FILE::matches)?.let { File(directory, it) }

    /** User-chosen image only. Decode once, cap the texture, discard metadata and keep a private copy. */
    fun importWallpaper(uri: Uri): String {
        if (uri.scheme != "content") throw IOException("请选择系统相册中的图片")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法新建外观目录")
        val file = File(directory, "ambient-${UUID.randomUUID()}.jpg")
        val source = ImageDecoder.createSource(app.contentResolver, uri)
        val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (w, h) = info.size.width to info.size.height
            val factor = minOf(1f, 1440f / maxOf(w, h))
            decoder.setTargetSize((w * factor).roundToInt().coerceAtLeast(1),
                (h * factor).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        var finished = false
        try {
            file.outputStream().use { stream ->
                if (!image.compress(Bitmap.CompressFormat.JPEG, 85, stream)) throw IOException("无法保存背景图")
            }
            finished = true
            return file.name
        } finally {
            image.recycle()
            if (!finished) file.delete()
        }
    }

    fun deleteWallpaper(name: String?) {
        wallpaperFile(name)?.delete()
    }
}

private inline fun <reified T> SharedPreferences.value(key: String) = all[key] as? T
private inline fun <reified E : Enum<E>> SharedPreferences.enum(key: String): E? =
    value<String>(key)?.let { name -> enumValues<E>().firstOrNull { it.name == name } }
