package ai.andmore.device

import ai.andmore.agent.ServiceError
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal const val defaultTextReadMiB = 2
internal const val mib = 1024 * 1024
internal const val defaultTextReadBytes = defaultTextReadMiB * mib
internal val textReadOptionsMiB = listOf(1, defaultTextReadMiB, 4, 8)

internal fun textReadMiB(value: Int) = value.takeIf { it in textReadOptionsMiB } ?: defaultTextReadMiB

// 分页偏移使用 UTF-8 字节位置，返回的下一页位置不会切断一个字符。
internal fun InputStream.readTextPage(name: String, offset: Int, totalBytes: Long? = null, maxBytes: Int = defaultTextReadBytes,
                                     reference: String? = null, path: String? = null): UserDocument {
    require(maxBytes in 4..(8 * mib))
    if (offset < 0 || totalBytes != null && offset > totalBytes) throw ServiceError("读取位置不在文件范围内")
    try { skipNBytes(offset.toLong()) }
    catch (_: EOFException) { throw ServiceError("读取位置已超过文件末尾") }
    val bytes = readNBytes(maxBytes + 1)
    val hasMore = bytes.size > maxBytes
    var end = minOf(bytes.size, maxBytes)
    if (hasMore) {
        while (end > 0 && bytes[end].toInt() and 0xc0 == 0x80) end--
        if (end < maxBytes - 3 || offset > Int.MAX_VALUE - end)
            throw ServiceError("无法确定下一段 UTF-8 文字的位置")
    }
    val text = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, 0, end)).toString()
    } catch (_: CharacterCodingException) {
        throw ServiceError("只支持 UTF-8 纯文本，请使用上一段返回的读取位置")
    }
    if ('\u0000' in text) throw ServiceError("目标文件不是可读取的文本")
    return UserDocument(name, if (offset == 0) text.removePrefix("\uFEFF") else text, offset,
        if (hasMore) offset + end else null, totalBytes, reference, path)
}
