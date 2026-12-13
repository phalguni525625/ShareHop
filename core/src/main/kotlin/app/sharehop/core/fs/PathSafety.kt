package app.sharehop.core.fs

object PathSafety {
    private const val MAX_NAME = 255

    /** A single path segment that is safe to create on any supported file system. */
    fun isSafeName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.length <= MAX_NAME &&
            name.none { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }

    /** Replaces illegal characters so remote names can be used as local file names. */
    fun sanitizeName(raw: String): String {
        var s = raw.map { c -> if (c == '/' || c == '\\' || c == '\u0000' || c.isISOControl() || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') '_' else c }
            .joinToString("").trim().trimEnd('.')
        if (s.isEmpty() || s == "..") s = "_"
        return if (s.length > MAX_NAME) s.take(MAX_NAME) else s
    }

    /**
     * Splits an archive entry path into safe segments (zip-slip protection).
     * Returns null if the path is absolute, contains "..", drive letters or control characters.
     */
    fun safeRelativeSegments(path: String): List<String>? {
        if (path.isEmpty() || path.startsWith("/") || path.startsWith("\\")) return null
        if (path.length >= 2 && path[1] == ':') return null
        val segs = path.split('/', '\\').filter { it.isNotEmpty() && it != "." }
        if (segs.isEmpty()) return null
        return if (segs.all { isSafeName(it) }) segs else null
    }

    fun parentOf(path: String): String = path.trimEnd('/').substringBeforeLast('/', "")

    fun join(parent: String, name: String): String = if (parent.isEmpty()) name else "$parent/$name"
}
