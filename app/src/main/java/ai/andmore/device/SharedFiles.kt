package ai.andmore.device

import ai.andmore.agent.ServiceError
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption

data class SharedFileEntry(val name: String, val directory: Boolean, val bytes: Long?)
data class SharedFileListing(val path: String, val entries: List<SharedFileEntry>, val truncated: Boolean)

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

    fun list(path: String, filter: String): SharedFileListing {
        val directory = resolve(path)
        if (!directory.isDirectory) throw ServiceError("目录不存在")
        val limit = 80
        val entries = Files.newDirectoryStream(directory.toPath()).use { children ->
            children.asSequence().map { it.toFile() }
                .filter { it.name.contains(filter.trim(), ignoreCase = true) }
                .filter { !Files.isSymbolicLink(it.toPath()) && !(directory == root && it.name.equals("Android", true)) }
                .take(limit + 1)
                .map { file -> SharedFileEntry(file.name, file.isDirectory, if (file.isFile) file.length() else null) }
                .toList()
        }
        return SharedFileListing(relative(directory).ifBlank { "/" }, entries.take(limit), entries.size > limit)
    }

    fun readText(path: String): UserDocument {
        val file = resolve(path)
        if (!file.isFile) throw ServiceError("未找到指定文件")
        val limit = 64 * 1024
        val bytes = file.inputStream().use { it.readNBytes(limit + 1) }
        if (bytes.size > limit) throw ServiceError("只读取 64 KB 以内的文本文件")
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            throw ServiceError("只支持读取 UTF-8 文本文件")
        }
        if ('\u0000' in text) throw ServiceError("目标文件不是可读取的文本")
        return UserDocument(file.name, text)
    }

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
