package ai.andmore.device

import ai.andmore.agent.ServiceError
import ai.andmore.control.controlTargets
import ai.andmore.control.selectPhoneApp
import android.app.DownloadManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class InstalledApp(val name: String, val pkg: String, val version: String, val apk: String,
                        val splitApks: List<String>, val publicFolder: String?)

data class BackgroundDownload(val id: Long, val name: String, val path: String?, val status: String,
                              val done: Boolean, val failed: Boolean, val bytes: Long, val total: Long?)

internal fun downloadDestination(url: String, destination: String): Pair<String, String> {
    val parsed = url.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.encodedUsername.isEmpty() && it.encodedPassword.isEmpty() && it.fragment == null
    } ?: throw ServiceError("请提供有效的 HTTPS 下载直链")
    val path = destination.trim().ifBlank { parsed.pathSegments.last().ifBlank { "download" } }
        .removePrefix("/sdcard/Download/").removePrefix("Download/")
    if (path.length > 260 || path.split('/').any { part ->
            part.isBlank() || part == "." || part == ".." || part.length > 160 ||
                part.any { it.isISOControl() || it in "\\:*?\"<>|" }
        }) throw ServiceError("请使用 Download 下的有效文件名或相对路径")
    return parsed.toString() to path
}

internal class AndroidWorkspace(private val context: Context) {
    private val manager get() = context.getSystemService(DownloadManager::class.java)

    @Suppress("DEPRECATION")
    fun sharedFiles(): SharedFiles {
        if (!Environment.isExternalStorageManager())
            throw ServiceError("请先允许 Andmore 管理所有文件")
        return SharedFiles(Environment.getExternalStorageDirectory())
    }

    suspend fun apps() = withContext(Dispatchers.IO) { controlTargets(context) }

    suspend fun app(name: String): InstalledApp = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val targets = controlTargets(context)
        val matcher = NameMatcher(name.trim())
        val alias = knownAppNames.entries.singleOrNull { (_, terms) -> terms.any { matcher.score(it) >= 96 } }?.key
        val pkg = targets.firstOrNull { it.pkg.equals(name.trim(), true) }?.pkg
            ?: runCatching { pm.getPackageInfo(name.trim(), PackageManager.PackageInfoFlags.of(0)).packageName }
                .getOrNull()
            ?: alias?.takeIf { runCatching { pm.getPackageInfo(it, PackageManager.PackageInfoFlags.of(0)) }.isSuccess }
            ?: selectPhoneApp(name, targets, { it.pkg }, { it.title }).pkg
        try { appExact(pkg) }
        catch (_: PackageManager.NameNotFoundException) { throw ServiceError("此设备上找不到该 App") }
    }

    fun usageAllowed(): Boolean = context.getSystemService(AppOpsManager::class.java)
        .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED

    suspend fun findApps(query: String, includeUsage: Boolean, scanFiles: Boolean = true): AppLookup = withContext(Dispatchers.IO) {
        if (query.trim().isBlank() || query.length > 120) throw ServiceError("请输入应用名、别名或包名")
        val matcher = NameMatcher(query.trim())
        val known = knownAppNames.keys.filter { pkg -> packageTerms(pkg).any { matcher.score(it) >= 84 } }
        val candidates = controlTargets(context).map { it.pkg to it.title } + known.map { it to it } + listOf(query.trim() to query.trim())
        val apps = candidates.distinctBy { it.first }.mapNotNull { (pkg, label) ->
            val score = (listOf(label) + packageTerms(pkg)).maxOf { matcher.score(it) }
            if (score == 0) null else pkg to score
        }.sortedByDescending { it.second }.mapNotNull { (pkg, _) ->
            try { appExact(pkg) } catch (_: PackageManager.NameNotFoundException) { null }
        }.take(12)
        val pkgSet = (known + apps.map { it.pkg } + listOf(query.trim()).filter { it.matches(packageId) }).toSet()
        val storage = Environment.isExternalStorageManager()
        val found = mutableListOf<AppFileEvidence>()
        var truncated = false
        if (storage && scanFiles) {
            val caller = currentCoroutineContext()
            val shared = sharedFiles()
            for (pkg in pkgSet.filter { it.matches(packageId) }) {
                val folder = "Android/media/$pkg"
                if (shared.existingSearchRoots(folder).isNotEmpty()) {
                    found += AppFileEvidence(folder, "public_directory", pkg)
                }
            }
            var apkInspected = 0
            val contentMatches = mutableMapOf<String, String>()
            val roots = shared.existingSearchRoots("Download")
            val scanned = shared.searchMatching(roots, { caller.ensureActive() }) { candidate ->
                if (candidate.isFile && candidate.extension.equals("apk", true) && apkInspected < 48) {
                    apkInspected++
                    val info = runCatching { context.packageManager.getPackageArchiveInfo(candidate.path,
                        PackageManager.PackageInfoFlags.of(0)) }.getOrNull() ?: return@searchMatching false
                    val label = info.applicationInfo?.let { application ->
                        application.sourceDir = candidate.path
                        application.publicSourceDir = candidate.path
                        runCatching { application.loadLabel(context.packageManager).toString() }.getOrNull()
                    }.orEmpty()
                    val matching = info.packageName in pkgSet || matcher.score(label) >= 84 || matcher.score(info.packageName) >= 84
                    if (matching) contentMatches[candidate.path] = info.packageName
                    matching
                } else false
            }
            truncated = scanned.limited || apkInspected == 48
            for (file in scanned.matches) {
                @Suppress("DEPRECATION")
                val absolute = java.io.File(Environment.getExternalStorageDirectory().canonicalFile, file.path).path
                contentMatches[absolute]?.let { pkg -> found += AppFileEvidence(file.path, "apk_manifest", pkg) }
            }
        }
        val allowed = usageAllowed()
        val recent = if (includeUsage && allowed) recentOpenings(pkgSet) else emptyList()
        AppLookup(apps, found.take(16), recent, allowed, storage, truncated || found.size > 16)
    }

    private fun appExact(pkg: String): InstalledApp {
        val pm = context.packageManager
        val info = pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        val app = info.applicationInfo ?: throw PackageManager.NameNotFoundException(pkg)
        val media = "Android/media/$pkg".takeIf { path -> runCatching { sharedFiles().locate(path).directory }.getOrDefault(false) }
        return InstalledApp(app.loadLabel(pm).toString(), pkg, info.versionName.orEmpty(), app.sourceDir.orEmpty(),
            app.splitSourceDirs.orEmpty().toList(), media)
    }

    private fun recentOpenings(packages: Set<String>): List<AppOpening> {
        if (packages.isEmpty()) return emptyList()
        val end = System.currentTimeMillis()
        val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(end - 7 * 86_400_000L, end)
            ?: return emptyList()
        val last = mutableMapOf<String, Long>()
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && event.packageName in packages)
                last[event.packageName] = event.timeStamp
        }
        return last.map { (pkg, time) -> AppOpening(pkg, time) }.sortedByDescending { it.at }
    }

    private companion object { val packageId = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+") }

    suspend fun download(url: String, destination: String): BackgroundDownload = withContext(Dispatchers.IO) {
        val (link, path) = downloadDestination(url, destination)
        val relative = "Download/$path"
        downloads().firstOrNull { it.path == relative && !it.done && !it.failed }?.let {
            throw ServiceError("已有任务正在使用此文件名，下载编号 ${it.id}")
        }
        val id = try {
            val request = DownloadManager.Request(Uri.parse(link))
                .setTitle(path.substringAfterLast('/'))
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, path)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
            manager.enqueue(request)
        } catch (_: IllegalArgumentException) {
            throw ServiceError("Android 无法创建此下载，请检查文件名和存储空间")
        } catch (_: SecurityException) {
            throw ServiceError("Android 拒绝创建下载，请检查存储设置")
        }
        BackgroundDownload(id, path.substringAfterLast('/'), relative, "已加入系统下载队列", false, false, 0L, null)
    }

    @Suppress("DEPRECATION")
    suspend fun downloads(id: Long? = null): List<BackgroundDownload> = withContext(Dispatchers.IO) {
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath + "/"
        val query = DownloadManager.Query().apply { if (id != null) setFilterById(id) }
        manager.query(query)?.use { row ->
            buildList {
                while (row.moveToNext() && size < 40) {
                    fun number(key: String) = row.getLong(row.getColumnIndexOrThrow(key))
                    fun string(key: String) = row.getString(row.getColumnIndexOrThrow(key))
                    val code = number(DownloadManager.COLUMN_STATUS).toInt()
                    val reason = number(DownloadManager.COLUMN_REASON).toInt()
                    val status = when (code) {
                        DownloadManager.STATUS_SUCCESSFUL -> "已下载"
                        DownloadManager.STATUS_RUNNING -> "下载中"
                        DownloadManager.STATUS_PENDING -> "等待下载"
                        DownloadManager.STATUS_PAUSED -> "等待网络或系统重试"
                        DownloadManager.STATUS_FAILED -> when (reason) {
                            DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "失败 · 文件已存在"
                            DownloadManager.ERROR_INSUFFICIENT_SPACE -> "失败 · 存储空间不足"
                            in 400..599 -> "失败 · HTTP $reason"
                            else -> "下载失败 · Android $reason"
                        }
                        else -> "状态未知"
                    }
                    val absolute = string(DownloadManager.COLUMN_LOCAL_URI)?.let { Uri.parse(it).path }
                    val path = absolute?.takeIf { it.startsWith(base) }?.let { "Download/" + it.removePrefix(base) }
                    add(BackgroundDownload(number(DownloadManager.COLUMN_ID), string(DownloadManager.COLUMN_TITLE).orEmpty(),
                        path, status, code == DownloadManager.STATUS_SUCCESSFUL, code == DownloadManager.STATUS_FAILED,
                        number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR), number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES).takeIf { it > 0 }))
                }
            }
        }.orEmpty()
    }

    fun downloadUri(id: Long): Uri? = manager.getUriForDownloadedFile(id)
}
