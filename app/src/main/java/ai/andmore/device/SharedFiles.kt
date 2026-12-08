package ai.andmore.device

import ai.andmore.agent.ServiceError
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.ArrayDeque

data class SharedFileEntry(val name: String, val directory: Boolean, val bytes: Long?)
data class SharedFileListing(val path: String, val entries: List<SharedFileEntry>, val truncated: Boolean)
data class FileHit(val path: String, val directory: Boolean, val bytes: Long?)
data class FileSearch(val matches: List<FileHit>, val limited: Boolean, val searched: List<String> = emptyList())

internal class SharedFiles(root: File) {
    private val root = root.canonicalFile

    // 始终核对规范路径，避免相对路径和符号链接越过共享存储的边界。
    private fun resolve(path: String): File {
        val input = path.trim()
        val mapped = when {
            input == "/sdcard" || input == "/" -> root.path
            input.startsWith("/sdcard/") -> root.path + input.removePrefix("/sdcard")
            else -> input
        }
        if (mapped.any { it.isISOControl() || it == '\\' } || ".." in mapped.split('/'))
            throw ServiceError("请使用共享存储内的有效路径")
        val candidate = File(mapped).let { if (it.isAbsolute) it else File(root, mapped) }.canonicalFile
        if (candidate != root && !candidate.path.startsWith(root.path + File.separator))
            throw ServiceError("路径超出了共享存储")
        val parts = relative(candidate).split('/')
        if (parts.first().equals("Android", ignoreCase = true) &&
            !parts.getOrNull(1).equals("media", ignoreCase = true))
            throw ServiceError("Android 限制访问其他应用的私有文件")
        return candidate
    }

    private fun relative(file: File) = if (file == root) "" else file.relativeTo(root).invariantSeparatorsPath

    fun createText(name: String, contents: String): String {
        if (contents.isBlank()) throw ServiceError("请提供要写入 TXT 的文字")
        var path = name.trim().ifBlank { "测试.txt" }
        if ('/' !in path) path = "Download/$path"
        if (!path.endsWith(".txt", ignoreCase = true)) path += ".txt"
        val target = resolve(path)
        if (target.name.length > 120 || target.name.any { it in ":*?\"<>|" })
            throw ServiceError("请使用有效的 TXT 文件名")
        val directory = target.parentFile ?: throw ServiceError("无法确定保存目录")
        if (directory == File(root, "Download") && !directory.exists()) Files.createDirectories(directory.toPath())
        if (!directory.isDirectory) throw ServiceError("目标目录不存在")
        for (number in 0..99) {
            val destination = if (number == 0) target else File(directory, "${target.nameWithoutExtension} ($number).${target.extension}")
            val output = try {
                Files.newOutputStream(destination.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            } catch (_: FileAlreadyExistsException) {
                continue
            }
            try {
                output.use { it.write(contents.toByteArray(Charsets.UTF_8)) }
            } catch (e: Exception) {
                runCatching { Files.deleteIfExists(destination.toPath()) }
                throw e
            }
            return relative(destination)
        }
        throw ServiceError("同名文件过多，请换一个文件名")
    }

    fun list(path: String, filter: String, limit: Int = 80, offset: Int = 0): SharedFileListing {
        val directory = resolve(path)
        if (!directory.isDirectory) throw ServiceError("目录不存在")
        val entries = entries(directory).filterNot { directory == root && it.name.equals("Android", true) }
            .filter { it.name.contains(filter.trim(), ignoreCase = true) }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        return SharedFileListing(relative(directory).ifBlank { "/" }, entries.drop(offset).take(limit).map { file ->
            SharedFileEntry(file.name, file.isDirectory, if (file.isFile) file.length() else null)
        }, entries.size > offset + limit)
    }

    private fun children(directory: File): List<File> = if (directory == root) {
        val media = File(root, "Android/media")
        entries(directory).filterNot { it.name.equals("Android", true) } + listOf(media).filter {
            it.isDirectory && it.canonicalFile == it.absoluteFile
        }
    } else entries(directory)

    private fun entries(directory: File) = Files.newDirectoryStream(directory.toPath()).use { paths ->
        paths.asSequence().filterNot(Files::isSymbolicLink).map { it.toFile() }.toList()
    }

    fun search(query: String, path: String, extraMatch: (String) -> Boolean = { false },
               allowRootSearch: Boolean = true, checkActive: () -> Unit = {}): FileSearch {
        val term = query.trim()
        if (term.isBlank() || '/' in term) throw ServiceError("请输入文件或目录名称")
        val roots = if (path.isBlank() || !allowRootSearch && resolve(path) == root)
            existingSearchRoots("Download", "Documents") else listOf(path)
        return searchMatching(roots, checkActive) { it.name.contains(term, true) || extraMatch(it.name) }.let { result ->
            result.copy(matches = result.matches.sortedByDescending { it.path.substringAfterLast('/').equals(term, true) })
        }
    }

    fun existingSearchRoots(vararg paths: String): List<String> = paths.filter { path ->
        runCatching { resolve(path).isDirectory }.getOrDefault(false)
    }

    fun searchMatching(paths: List<String>, checkActive: () -> Unit, matches: (File) -> Boolean): FileSearch {
        val starts = paths.map(::resolve)
        if (starts.any { !it.isDirectory }) throw ServiceError("搜索目录不存在")
        val queue = ArrayDeque(starts)
        val searched = starts.map { relative(it).ifBlank { "/" } }
        val results = mutableListOf<FileHit>()
        val deadline = System.nanoTime() + 5_000_000_000L
        var scanned = 0
        var limited = false
        while (queue.isNotEmpty()) {
            val entries = runCatching { children(queue.removeFirst()) }.getOrElse {
                if (it !is java.io.IOException && it !is SecurityException) throw it
                limited = true
                emptyList()
            }
            for (entry in entries) {
                checkActive()
                if (++scanned > 24_000 || System.nanoTime() > deadline || results.size == 40)
                    return FileSearch(results, true, searched)
                val directory = entry.isDirectory
                if (matches(entry)) results += FileHit(relative(entry), directory,
                    if (directory) null else entry.length())
                if (directory) queue.add(entry)
            }
        }
        return FileSearch(results, limited, searched)
    }

    fun locate(path: String): FileHit {
        val file = resolve(path)
        if (!file.isDirectory && !file.isFile) throw ServiceError("该路径不存在或已不可访问")
        return FileHit(relative(file).ifBlank { "/" }, file.isDirectory, file.length().takeIf { file.isFile })
    }

    fun forOpening(path: String): File = resolve(path).takeIf(File::isFile)
        ?: throw ServiceError("文件不存在或已不可访问")

    fun readText(path: String, offset: Int = 0, maxBytes: Int = defaultTextReadBytes): UserDocument {
        val file = resolve(path)
        if (!file.isFile) throw ServiceError("未找到指定文件")
        return file.inputStream().use { it.readTextPage(file.name, offset, file.length(), maxBytes, path = relative(file)) }
    }

    internal fun smallTextEdit() = SmallTextEdit(root)

    fun move(source: String, destination: String): String {
        val from = resolve(source)
        val to = resolve(destination)
        if (!from.isFile) throw ServiceError("未找到要移动或重命名的文件")
        if (from == to) throw ServiceError("源文件与目标文件相同")
        if (to.parentFile?.isDirectory != true) throw ServiceError("目标目录不存在，请提供完整目标文件名")
        try {
            Files.move(from.toPath(), to.toPath())
        } catch (_: FileAlreadyExistsException) {
            throw ServiceError("已存在同名目标文件")
        }
        return relative(to)
    }
}
