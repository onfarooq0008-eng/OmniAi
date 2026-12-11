package app.omniagent.core.workspace

enum class DiffKind { SAME, ADD, REMOVE }

data class DiffLine(val kind: DiffKind, val text: String, val oldLine: Int?, val newLine: Int?)

/** Line-based diff used for change summaries, file comparison and version restore previews. */
object LineDiff {
    fun lineCount(text: String): Int = if (text.isEmpty()) 0 else text.split('\n').size - (if (text.endsWith("\n")) 1 else 0)

    private fun lines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val l = text.replace("\r\n", "\n").split('\n')
        return if (text.endsWith("\n")) l.dropLast(1) else l
    }

    fun diff(old: String, new: String): List<DiffLine> {
        val a = lines(old)
        val b = lines(new)
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size
        var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
        val out = ArrayList<DiffLine>()
        for (i in 0 until start) out.add(DiffLine(DiffKind.SAME, a[i], i + 1, i + 1))
        val ma = a.subList(start, endA)
        val mb = b.subList(start, endB)
        if (ma.size.toLong() * mb.size.toLong() <= 4_000_000L) {
            lcsDiff(ma, mb, start, out)
        } else {
            // Too large for an exact diff: show the changed middle block as removed then added.
            ma.forEachIndexed { i, t -> out.add(DiffLine(DiffKind.REMOVE, t, start + i + 1, null)) }
            mb.forEachIndexed { i, t -> out.add(DiffLine(DiffKind.ADD, t, null, start + i + 1)) }
        }
        val tailA = endA
        val tailB = endB
        for (k in 0 until (a.size - endA)) out.add(DiffLine(DiffKind.SAME, a[tailA + k], tailA + k + 1, tailB + k + 1))
        return out
    }

    private fun lcsDiff(a: List<String>, b: List<String>, offset: Int, out: MutableList<DiffLine>) {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        var i = 0
        var j = 0
        while (i < n || j < m) {
            when {
                i < n && j < m && a[i] == b[j] -> { out.add(DiffLine(DiffKind.SAME, a[i], offset + i + 1, offset + j + 1)); i++; j++ }
                j < m && (i == n || dp[i][j + 1] >= dp[i + 1][j]) -> { out.add(DiffLine(DiffKind.ADD, b[j], null, offset + j + 1)); j++ }
                else -> { out.add(DiffLine(DiffKind.REMOVE, a[i], offset + i + 1, null)); i++ }
            }
        }
    }

    /** (added, removed) line counts. */
    fun stats(old: String, new: String): Pair<Int, Int> {
        val d = diff(old, new)
        return d.count { it.kind == DiffKind.ADD } to d.count { it.kind == DiffKind.REMOVE }
    }

    /** Groups changed lines with [context] unchanged lines around them, like a unified diff. */
    fun hunks(diff: List<DiffLine>, context: Int = 3): List<List<DiffLine>> {
        val changed = diff.indices.filter { diff[it].kind != DiffKind.SAME }
        if (changed.isEmpty()) return emptyList()
        val hunks = ArrayList<List<DiffLine>>()
        var from = maxOf(0, changed[0] - context)
        var to = minOf(diff.size - 1, changed[0] + context)
        for (k in 1 until changed.size) {
            val idx = changed[k]
            if (idx - context <= to + 1) to = minOf(diff.size - 1, idx + context)
            else { hunks.add(diff.subList(from, to + 1)); from = maxOf(0, idx - context); to = minOf(diff.size - 1, idx + context) }
        }
        hunks.add(diff.subList(from, to + 1))
        return hunks
    }

    fun unified(diff: List<DiffLine>, context: Int = 3): String {
        val sb = StringBuilder()
        for (h in hunks(diff, context)) {
            val first = h.first()
            sb.append("@@ ").append(first.oldLine ?: first.newLine ?: 0).append(" @@\n")
            for (l in h) sb.append(when (l.kind) { DiffKind.SAME -> " "; DiffKind.ADD -> "+"; DiffKind.REMOVE -> "-" }).append(l.text).append('\n')
        }
        return sb.toString()
    }
}
