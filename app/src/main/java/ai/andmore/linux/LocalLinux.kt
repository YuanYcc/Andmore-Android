package ai.andmore.linux

import ai.andmore.agent.ServiceError
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

internal data class LinuxStatus(val supported: Boolean, val installed: Boolean, val agentEnabled: Boolean,
                                val toolsReady: Boolean, val toolsIssue: String? = null)

internal fun linuxToolError(exit: Int, output: String): String {
    val lines = output.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
    val errors = lines.filter { it.contains("ERROR:", ignoreCase = true) || it.startsWith("proot error", true) }
    val details = (errors.take(6) + lines.takeLast(3)).distinct().joinToString("\n").take(1800)
    return listOf("常用工具安装返回退出码 $exit", details).filter(String::isNotBlank).joinToString("\n")
}
internal data class LinuxOutput(val exit: Int, val text: String)

internal class LocalLinux(private val context: Context) {
    private val parent = File(context.noBackupFilesDir, "local-linux")
    private val root = File(parent, "alpine")
    private val toolsRoot = File(parent, "tools-v2")
    private val privateTmp = File(parent, "proot-tmp")
    private val prefs = context.getSharedPreferences("local-linux", Context.MODE_PRIVATE)
    private val gate = Mutex()
    private val library = File(context.applicationInfo.nativeLibraryDir)
    private val runner = File(library, "libandmore_proot.so")
    private val loader = File(library, "libandmore_loader.so")
    private val installed get() = File(root, ".andmore-version").isFile
    private val bundle get() = bundles[Build.SUPPORTED_ABIS.firstOrNull { it in bundles }]
    private val http = OkHttpClient.Builder().callTimeout(75, TimeUnit.SECONDS).build()

    fun status() = LinuxStatus(bundle != null && runner.canExecute() && loader.canExecute(), installed,
        prefs.getBoolean("agent", false), File(toolsRoot, toolsMarker).isFile, prefs.getString("tools_issue", null))

    fun setAgent(enabled: Boolean) {
        prefs.edit().putBoolean("agent", enabled && installed).apply()
    }

    suspend fun install(progress: suspend (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (!status().supported) throw ServiceError("此设备没有支持的 Linux 执行器")
            if (installed) return@withLock
            val image = checkNotNull(bundle)
            if (!parent.mkdirs() && !parent.isDirectory) throw ServiceError("无法创建 Linux 存储目录")
            if (parent.usableSpace < 75L * 1024 * 1024) throw ServiceError("请预留至少 75 MB 可用空间")
            val staging = File(parent, "installing")
            val archive = File(parent, "alpine.tar.gz")
            deleteTree(staging)
            try {
                progress("正在下载并校验 Alpine Linux")
                fetch(image, archive)
                progress("正在展开 Linux 文件系统")
                archive.inputStream().buffered().use { extract(it, staging) }
                File(staging, "workspace").mkdirs()
                privateTmp.mkdirs()
                val probe = execute(staging, "uname -m && cat /etc/alpine-release", 10_000)
                if (probe.exit != 0 || !probe.text.contains(version)) {
                    throw ServiceError("Linux 启动检查失败：${probe.text.trim().take(360)}")
                }
                File(staging, ".andmore-version").writeText(version)
                deleteTree(root)
                if (!staging.renameTo(root)) throw ServiceError("无法保存 Linux 环境")
                progress("正在预装 Linux 常用工具")
                installToolsInRoot()
            } finally {
                archive.delete()
                deleteTree(staging)
            }
        }
    }

    suspend fun installTools() = withContext(Dispatchers.IO) {
        gate.withLock {
            if (!installed) throw ServiceError("请先安装 Linux 环境")
            installToolsInRoot()
        }
    }

    private suspend fun installToolsInRoot() {
        if (status().toolsReady) return
        val arch = bundle?.arch ?: throw ServiceError("此设备没有兼容的工具包")
        val staging = File(parent, "tools-staging")
        deleteTree(staging)
        try {
            val mount = File(root, "opt/andmore-tools")
            if (!mount.mkdirs() && !mount.isDirectory) throw ServiceError("无法建立 Linux 工具挂载目录")
            val asset = try {
                context.assets.open("linux-tools/$arch.bundle")
            } catch (e: java.io.FileNotFoundException) {
                throw ServiceError("安装包缺少 $arch Linux 常用工具，请安装完整的 Andmore APK")
            }
            asset.use { extract(it, staging) }
            val probe = execute(root, """
                check() { path="${'$'}(command -v "${'$'}1")"; case "${'$'}path" in /opt/andmore-tools/*) ;; *) echo "${'$'}1 未找到"; return 1;; esac
                    "${'$'}path" "${'$'}2" || { printf '%s\n' "${'$'}1 无法运行"; return 1; }; }
                failed=0
                for tool in bash curl git jq nano; do check "${'$'}tool" --version || failed=1; done
                for tool in zip unzip; do check "${'$'}tool" -v || failed=1; done
                exit "${'$'}failed"
            """.trimIndent(), 20_000, tools = staging)
            if (probe.exit != 0) throw ServiceError(linuxToolError(probe.exit, probe.text))
            File(staging, toolsMarker).writeText("2")
            deleteTree(toolsRoot)
            if (!staging.renameTo(toolsRoot)) throw ServiceError("无法保存 Linux 常用工具")
            prefs.edit().remove("tools_issue").apply()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val detail = e.message.orEmpty().ifBlank { "常用工具解包失败" }
            prefs.edit().putString("tools_issue", detail).apply()
            throw ServiceError(detail)
        } finally { deleteTree(staging) }
    }

    suspend fun remove() = withContext(Dispatchers.IO) {
        gate.withLock {
            setAgent(false)
            prefs.edit().remove("tools_issue").apply()
            deleteTree(root)
            deleteTree(privateTmp)
            deleteTree(toolsRoot)
        }
    }

    suspend fun manual(command: String): LinuxOutput {
        if (command.isBlank() || command.length > 2000 || '\u0000' in command) throw ServiceError("请输入有效的 Linux 命令")
        return run(command, permitAgent = false)
    }

    suspend fun agent(operation: String): String {
        val command = when (operation) {
            "uname" -> "uname -a"
            "os-release" -> "cat /etc/os-release"
            "workspace" -> "pwd; ls -la -- /workspace"
            else -> throw ServiceError("未开放此 Linux 操作")
        }
        val result = run(command, permitAgent = true)
        if (result.exit != 0) throw ServiceError("Linux 返回 ${result.exit}：${result.text.take(300)}")
        return result.text
    }

    private suspend fun run(command: String, permitAgent: Boolean): LinuxOutput = withContext(Dispatchers.IO) {
        gate.withLock {
            if (!installed) throw ServiceError("请在设置 → Linux 中安装本机环境")
            if (permitAgent && !status().agentEnabled) throw ServiceError("请在设置 → Linux 中允许 Agent 执行预设检查")
            execute(root, command, 20_000)
        }
    }

    private suspend fun fetch(bundle: LinuxBundle, archive: File) = runInterruptible {
        val url = "https://dl-cdn.alpinelinux.org/alpine/v3.23/releases/${bundle.arch}/alpine-minirootfs-$version-${bundle.arch}.tar.gz"
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val body = response.body ?: throw ServiceError("Alpine 镜像没有返回数据")
            if (!response.isSuccessful) throw ServiceError("Alpine 镜像下载失败（HTTP ${response.code}）")
            val digest = MessageDigest.getInstance("SHA-256")
            archive.outputStream().use { output ->
                body.byteStream().use { input ->
                    var total = 0L
                    val buffer = ByteArray(32768)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > 12L * 1024 * 1024) throw ServiceError("Linux 下载文件超过预期大小")
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
            val checksum = digest.digest().joinToString("") { "%02x".format(it) }
            if (checksum != bundle.sha256) throw ServiceError("Alpine 镜像 SHA-256 校验失败")
        }
    }

    private suspend fun extract(input: java.io.InputStream, staging: File) {
        if (!staging.mkdirs()) throw ServiceError("无法创建 Linux 临时目录")
        val base = staging.toPath().toAbsolutePath()
        val symlinks = mutableListOf<Pair<java.nio.file.Path, java.nio.file.Path>>()
        var bytes = 0L
        var entries = 0
        TarArchiveInputStream(GZIPInputStream(input)).use { tar ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = tar.nextEntry ?: break
                val target = base.resolve(entry.name).normalize()
                if ((++entries > 12_000) || !target.startsWith(base))
                    throw ServiceError("Linux 镜像存在越界路径或条目超限")
                when {
                    entry.isDirectory -> Files.createDirectories(target)
                    entry.isSymbolicLink -> {
                        val raw = entry.linkName
                        val resolved = if (raw.startsWith("/")) base.resolve(raw.trimStart('/')).normalize()
                            else target.parent.resolve(raw).normalize()
                        if (!resolved.startsWith(base)) throw ServiceError("Linux 镜像的链接超出环境")
                        symlinks += target to target.parent.relativize(resolved)
                    }
                    entry.isFile && !entry.isLink && tar.canReadEntryData(entry) -> {
                        if (entry.size < 0 || entry.size > 48L * 1024 * 1024 - bytes)
                            throw ServiceError("Linux 解包大小超出限制")
                        bytes += entry.size
                        Files.createDirectories(target.parent)
                        Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW).use { tar.copyTo(it) }
                        Os.chmod(target.toString(), if (entry.mode and 73 != 0) 493 else 420)
                    }
                    else -> throw ServiceError("Linux 镜像含不支持的文件类型")
                }
            }
        }
        // 先写实体文件，再创建链接，避免解包通过链接写到其它位置。
        symlinks.forEach { (path, link) -> Files.createDirectories(path.parent); Files.createSymbolicLink(path, link) }
    }

    private suspend fun execute(rootfs: File, command: String, timeoutMs: Long,
                                tools: File? = toolsRoot.takeIf { rootfs == root && File(it, toolsMarker).isFile }): LinuxOutput {
        // 沿用 Android 当前网络的 DNS，不覆盖用户已经设置的 guest resolv.conf。
        val config = File(rootfs, "etc/resolv.conf")
        if (!config.exists() && config.parentFile?.canonicalFile == File(rootfs.canonicalFile, "etc")) {
            runCatching {
                val manager = context.getSystemService(ConnectivityManager::class.java)
                val servers = manager.getLinkProperties(manager.activeNetwork)?.dnsServers.orEmpty()
                if (servers.isNotEmpty()) Files.write(config.toPath(), servers.joinToString("\n", postfix = "\n") {
                    "nameserver ${it.hostAddress}"
                }.toByteArray(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
            }
        }
        val toolMount = "/opt/andmore-tools"
        val toolSetup = if (tools == null) "" else
            "export PATH=$toolMount/bin:$toolMount/usr/bin:\$PATH LD_LIBRARY_PATH=$toolMount/usr/lib " +
                "GIT_EXEC_PATH=$toolMount/usr/libexec/git-core GIT_TEMPLATE_DIR=$toolMount/usr/share/git-core/templates " +
                "TERMINFO_DIRS=$toolMount/etc/terminfo:/etc/terminfo INPUTRC=$toolMount/etc/inputrc; "
        val arguments = listOf(runner.path, "--kill-on-exit", "-r", rootfs.path, "-w", "/workspace",
            "-b", "/dev/null:/dev/null", "-b", "/dev/urandom:/dev/urandom") +
            (tools?.let { listOf("-b", "${it.path}:$toolMount") } ?: emptyList()) +
            listOf("/bin/busybox", "timeout", "-k", "2", (timeoutMs / 1000).toString(), "/bin/sh", "-c", toolSetup + command)
        val builder = ProcessBuilder(arguments).directory(rootfs).redirectErrorStream(true)
        builder.environment().apply {
            clear()
            put("PATH", "/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin")
            put("HOME", "/root")
            put("LANG", "C.UTF-8")
            put("LD_LIBRARY_PATH", library.path)
            put("PROOT_TMP_DIR", privateTmp.path)
            put("PROOT_LOADER", loader.path)
            // 使用兼容模式，Android 自身的进程隔离与 SELinux 仍由系统执行。
            put("PROOT_NO_SECCOMP", "1")
        }
        val process = builder.start()
        val output = ByteArrayOutputStream()
        val reader = thread(isDaemon = true, name = "andmore-linux-output") {
            try {
                process.inputStream.use { input ->
                    val chunk = ByteArray(4096)
                    while (true) {
                        val size = input.read(chunk)
                        if (size < 0) break
                        val count = minOf(size, 12800 - output.size())
                        if (count > 0) output.write(chunk, 0, count)
                    }
                }
            } catch (_: IOException) {}
        }
        try {
            process.outputStream.close()
            val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs + 3_000
            while (process.isAlive && android.os.SystemClock.elapsedRealtime() < deadline) delay(60)
            if (process.isAlive) throw ServiceError("Linux 命令超时")
            reader.join(400)
            val exit = process.exitValue()
            if (exit == 124 || exit == 137) throw ServiceError("Linux 命令超时或被终止")
            return LinuxOutput(exit, output.toString(Charsets.UTF_8.name()).take(10_000))
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun deleteTree(file: File) {
        if (!Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(file.toPath()).use { paths ->
            paths.sorted(java.util.Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private data class LinuxBundle(val arch: String, val sha256: String)

    private companion object {
        const val toolsMarker = ".ready"
        const val version = "3.23.8"
        val bundles = mapOf(
            "arm64-v8a" to LinuxBundle("aarch64", "3f1bd6811370264cc363bb991ff15ac67621b239ea6e25ff2eb22af3d0641473"),
            "x86_64" to LinuxBundle("x86_64", "56e2810205c17a5dff78cdd7b2c2af4ccdef16f18d765d5bb0f527438b136676")
        )
    }
}
