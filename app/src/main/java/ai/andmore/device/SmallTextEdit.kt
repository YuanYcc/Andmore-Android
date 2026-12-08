package ai.andmore.device

import ai.andmore.agent.ServiceError
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Foreground-only editing of an explicitly confirmed, small UTF-8 text file. */
internal class SmallTextEdit(root: File) {
    private val base = root.canonicalFile.toPath()
    private val extensions = setOf("txt", "md", "csv", "json", "yaml", "yml", "toml", "html", "css",
        "js", "ts", "py", "kt", "java", "c", "h", "cpp")
    private val maxBytes = 131072

    internal data class Plan(val path: String, val before: String, val after: String, val original: ByteArray,
        val revised: ByteArray) {
        val preview: String get() = "文件：$path\n\n原文：\n${visible(before)}\n\n替换为：\n${visible(after)}"
        private fun visible(value: String) = value.ifEmpty { "（空文本）" }.map { ch -> when (ch) {
            '\n' -> "\n"
            '\r' -> "\\r"
            '\t' -> "\\t"
            else -> if (ch.isISOControl() || Character.getType(ch) == Character.FORMAT.toInt())
                "\\u" + ch.code.toString(16).padStart(4, '0') else ch.toString()
        } }.joinToString("")
    }

    private fun target(raw: String): Pair<String, java.nio.file.Path> {
        val path = raw.trim().removePrefix("/sdcard/").removePrefix("/storage/emulated/0/")
        val parts = path.split('/')
        if (path.length > 260 || parts.size < 2 || parts.first() !in setOf("Documents", "Download")
            || parts.any { it.isBlank() || it.startsWith('.') || it.any { c -> c.isISOControl() || c in "\\:" ||
                Character.getType(c) == Character.FORMAT.toInt() } }
            || File(path).extension.lowercase(java.util.Locale.ROOT) !in extensions) {
            throw ServiceError("只支持 Documents 或 Download 内的普通文本及小型源码文件")
        }
        var result = base
        for (part in parts) {
            result = result.resolve(part)
            if (Files.isSymbolicLink(result)) throw ServiceError("不编辑链接文件或通过链接访问的文件")
        }
        if (!result.startsWith(base) || !Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS))
            throw ServiceError("目标必须是已存在的普通文本文件")
        return path to result
    }

    private fun bytes(path: java.nio.file.Path): ByteArray {
        val data = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(maxBytes + 1) }
        if (data.size > maxBytes || 0.toByte() in data) throw ServiceError("不支持二进制或超过 128 KiB 的文件")
        return data
    }

    fun plan(path: String, before: String, after: String): Plan {
        if (before.isEmpty() || before == after || before.length > 600 || after.length > 600)
            throw ServiceError("请提供两段不同且不超过 600 字符的文本，原文不能为空")
        val (relative, file) = target(path)
        val original = bytes(file)
        val text = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(original)).toString() }
        catch (_: java.nio.charset.CharacterCodingException) { throw ServiceError("不支持非 UTF-8 文件") }
        val index = text.indexOf(before)
        if (index < 0) throw ServiceError("未命中原文，请先重新读取目标文件")
        if (text.indexOf(before, index + 1) >= 0) throw ServiceError("原文多处匹配，请缩小范围或带上唯一上下文")
        val revised = text.replaceRange(index, index + before.length, after).toByteArray(Charsets.UTF_8)
        if (revised.size > maxBytes || 0.toByte() in revised) throw ServiceError("修改结果超出文本编辑范围")
        return Plan(relative, before, after, original, revised)
    }

    fun apply(plan: Plan): String {
        val (relative, file) = target(plan.path)
        if (!bytes(file).contentEquals(plan.original)) throw ServiceError("文件在预览后有变化，未写入")
        val staged = Files.createTempFile(file.parent, ".andmore-edit-", ".tmp")
        try {
            Files.write(staged, plan.revised)
            // Check once more before the same-directory atomic replacement.
            val (_, checked) = target(plan.path)
            if (checked != file || !bytes(checked).contentEquals(plan.original))
                throw ServiceError("文件在预览后有变化，未写入")
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(staged)
        }
        if (!bytes(target(relative).second).contentEquals(plan.revised))
            throw ServiceError("文件已写入，但回读校验失败，请检查目标文件")
        return MessageDigest.getInstance("SHA-256").digest(plan.revised).joinToString("") { "%02x".format(it) }
    }
}
