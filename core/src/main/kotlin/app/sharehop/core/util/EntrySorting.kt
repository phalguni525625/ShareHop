package app.sharehop.core.util

import app.sharehop.core.model.FsEntry

enum class SortField { NAME, SIZE, DATE, TYPE }

data class SortOptions(val field: SortField = SortField.NAME, val ascending: Boolean = true, val foldersFirst: Boolean = true)

object EntrySorting {
    /** Case-insensitive comparison that orders digit runs numerically ("file2" < "file10"). */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i; while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j; while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0'); val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length.compareTo(nb.length)
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei; j = ej
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++; j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun comparator(o: SortOptions): Comparator<FsEntry> {
        val base: Comparator<FsEntry> = when (o.field) {
            SortField.NAME -> Comparator { a, b -> naturalCompare(a.name, b.name) }
            SortField.SIZE -> Comparator { a, b -> a.size.compareTo(b.size) }
            SortField.DATE -> Comparator { a, b -> a.modifiedMillis.compareTo(b.modifiedMillis) }
            SortField.TYPE -> Comparator { a, b ->
                val c = extension(a.name).compareTo(extension(b.name))
                if (c != 0) c else naturalCompare(a.name, b.name)
            }
        }
        val directed = if (o.ascending) base else base.reversed()
        return if (o.foldersFirst) Comparator { a, b ->
            if (a.isDirectory != b.isDirectory) (if (a.isDirectory) -1 else 1) else directed.compare(a, b)
        } else directed
    }

    fun apply(list: List<FsEntry>, options: SortOptions, showHidden: Boolean, query: String): List<FsEntry> {
        val q = query.trim()
        return list.asSequence()
            .filter { showHidden || !it.isHidden }
            .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
            .sortedWith(comparator(options))
            .toList()
    }
}
