package ai.andmore.agent

/** Compare scheme, canonical host and effective port, not provider-specific route prefixes. */
internal fun sameApiOrigin(previous: String, next: String): Boolean {
    if (previous.trim() == next.trim()) return true
    return runCatching {
        val a = Http.endpoint(previous.trim())
        val b = Http.endpoint(next.trim())
        a.scheme == b.scheme && a.host == b.host && a.port == b.port
    }.getOrDefault(false)
}
