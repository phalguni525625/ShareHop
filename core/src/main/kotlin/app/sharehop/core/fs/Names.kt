package app.sharehop.core.fs

object Names {
    /** "photo.tar.gz" -> ("photo.tar", ".gz"); ".bashrc" -> (".bashrc", ""). */
    fun split(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot)
    }

    /** Returns [name] if free, otherwise "base (1).ext", "base (2).ext", ... */
    suspend fun uniqueName(name: String, exists: suspend (String) -> Boolean): String {
        if (!exists(name)) return name
        val (base, ext) = split(name)
        for (i in 1..9999) {
            val candidate = "$base ($i)$ext"
            if (!exists(candidate)) return candidate
        }
        error("Could not find a free name for $name")
    }
}
