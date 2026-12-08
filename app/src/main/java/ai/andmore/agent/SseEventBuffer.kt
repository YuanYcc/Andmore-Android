package ai.andmore.agent

/** Buffers one SSE event, including the separators inserted between data lines. */
internal class SseEventBuffer(private val maxCharacters: Long, private val onEvent: (String) -> Unit) {
    private val body = StringBuilder()
    private var hasData = false

    fun accept(line: String) {
        if (line.isEmpty()) {
            flush()
        } else if (line.startsWith("data:")) {
            val data = line.substring(5).trimStart()
            val separatorLength = if (hasData) 1 else 0
            if (body.length.toLong() + separatorLength + data.length > maxCharacters) {
                throw ServiceError("流式事件超过大小限制")
            }
            if (hasData) body.append('\n')
            body.append(data)
            hasData = true
        }
    }

    fun flush() {
        if (!hasData) return
        val event = body.toString()
        body.clear()
        hasData = false
        onEvent(event)
    }
}
