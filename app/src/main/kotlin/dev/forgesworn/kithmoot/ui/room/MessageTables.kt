package dev.forgesworn.kithmoot.ui.room

import androidx.compose.ui.text.style.TextAlign

/** A display-only view of the original body. Search, replies, edits and copy keep the source. */
internal sealed interface MessageBlock {
    data class Words(val text: String) : MessageBlock
    data class Grid(val text: String) : MessageBlock
    data class Table(
        val header: List<String>?,
        val rows: List<List<String>>,
        val alignment: List<TextAlign>,
    ) : MessageBlock
}

private const val MAX_COLUMNS = 24
private const val MAX_ROWS = 200
private val asciiRule = Regex("""\+[-=+:]*[=-][-=+:]*\+""")
private val delimiter = Regex(""":?-+:?""")
private val vertical = "│┃║╎╏┆┇┊┋".toCharArray()
private fun String.box() = firstOrNull()?.let { it in '─'..'╿' } == true
private fun String.rule() = all { it in '─'..'╿' || it.isWhitespace() } && any { it in "─━═╌╍┄┅┈┉╴╶╸╺" }
private fun String.pipeRow() = length > 1 && startsWith('|') && endsWith('|')
private fun String.hasPipe() = indices.any { this[it] == '|' && (it == 0 || this[it - 1] != '\\') }

private fun String.cells(): List<String> {
    val line = removePrefix("|").let { if (it.endsWith("\\|")) it else it.removeSuffix("|") }
    val parts = mutableListOf<String>()
    var start = 0
    for (i in line.indices) {
        if (line[i] == '|' && (i == 0 || line[i - 1] != '\\')) {
            parts.add(line.substring(start, i).trim().replace("\\|", "|"))
            start = i + 1
        }
    }
    parts.add(line.substring(start).trim().replace("\\|", "|"))
    return parts
}

private fun markdown(lines: List<String>, start: Int): Pair<MessageBlock, Int>? {
    val rule = lines.getOrNull(start + 1) ?: return null
    if ('-' !in rule || ('|' !in rule && '+' !in rule) || !lines[start].hasPipe()) return null
    val separators = rule.removePrefix("|").removeSuffix("|").split('|', '+').map { it.trim() }
    if (separators.size > MAX_COLUMNS || separators.any { !delimiter.matches(it) }) return null
    val header = lines[start].cells()
    if (header.size != separators.size || (header.size == 1 && !lines[start].startsWith('|'))) return null
    val alignment = separators.map {
        when {
            !it.endsWith(':') -> TextAlign.Start
            it.startsWith(':') -> TextAlign.Center
            else -> TextAlign.End
        }
    }
    val rows = mutableListOf<List<String>>()
    var end = start + 2
    while (end < lines.size && lines[end].hasPipe()) {
        if (rows.size == MAX_ROWS) return null
        val row = lines[end++].cells()
        // Keep surplus words in the last cell, even if a separator was left unescaped.
        rows.add(when {
            row.size > header.size -> row.take(header.lastIndex) + row.drop(header.lastIndex).joinToString(" | ")
            else -> row + List(header.size - row.size) { "" }
        })
    }
    return MessageBlock.Table(header, rows, alignment) to end
}


private fun drawn(lines: List<String>, box: Boolean, original: List<String>): MessageBlock {
    fun fallback() = MessageBlock.Grid(original.joinToString("\n"))
    val groups = mutableListOf<MutableList<List<String>>>()
    var newGroup = true
    var columns = 0
    for (line in lines) {
        if (if (box) line.rule() else asciiRule.matches(line)) {
            newGroup = true
            continue
        }
        if (line.length < 2 || (box && (line.first() !in vertical || line.last() !in vertical))) return fallback()
        val inside = line.substring(1, line.lastIndex)
        val cells = if (box) inside.split(*vertical) else inside.split('|')
        if (columns == 0) columns = cells.size
        if (columns > MAX_COLUMNS || columns != cells.size) return fallback()
        if (newGroup) groups.add(mutableListOf())
        groups.last().add(cells)
        newGroup = false
    }
    if (groups.isEmpty()) return fallback()
    // A rule between every record allows a single record to wrap over multiple lines.
    fun join(group: List<List<String>>) = List(columns) { c ->
        group.map { it[c].trim() }.filter(String::isNotEmpty).joinToString(" ")
    }
    val header = if (groups.size >= 2) join(groups.first()) else null
    val body = if (groups.size >= 3) groups.drop(1) else groups.last().map { listOf(it) }
    if (body.size > MAX_ROWS) return fallback()
    val alignment = List(columns) { col ->
        val votes = body.mapNotNull { group ->
            val raw = group.firstOrNull { it[col].isNotBlank() }?.get(col) ?: return@mapNotNull null
            val left = raw.length - raw.trimStart().length
            val right = raw.length - raw.trimEnd().length
            when {
                left <= 1 && right <= 1 -> null
                left <= 1 -> TextAlign.Start
                right <= 1 -> TextAlign.End
                kotlin.math.abs(left - right) <= 1 -> TextAlign.Center
                left > right -> TextAlign.End
                else -> TextAlign.Start
            }
        }
        votes.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: TextAlign.Start
    }
    return MessageBlock.Table(header, body.map(::join), alignment)
}

/** Match web's pasted terminal, SQL and Markdown tables. Skip ordinary messages before allocating lines. */
internal fun messageBlocks(body: String): List<MessageBlock>? {
    if (body.length > 20_000 || '\n' !in body || body.none { it == '|' || it in '─'..'╿' }) return null
    val original = body.lines()
    val lines = original.map(String::trim)
    val blocks = mutableListOf<MessageBlock>()
    var prose = 0
    var i = 0
    var checkedThrough = 0
    fun flush(end: Int) {
        val text = original.subList(prose, end).joinToString("\n").trim('\n')
        if (text.isNotBlank()) blocks.add(MessageBlock.Words(text))
    }
    while (i < lines.size) {
        var found: Pair<MessageBlock, Int>? = null
        val box = lines[i].box()
        // Scan each contiguous run once, even if thousands of pipe rows have no rule.
        if (i >= checkedThrough && (box || lines[i].pipeRow() || asciiRule.matches(lines[i]))) {
            var end = i
            var hasRule = false
            var hasRow = false
            while (end < lines.size) {
                val line = lines[end]
                if (box) {
                    if (!line.box()) break
                    if (line.first() in vertical && line.last() in vertical && !line.rule()) hasRow = true
                } else if (line.pipeRow()) hasRow = true
                else if (asciiRule.matches(line)) hasRule = true
                else break
                end++
            }
            checkedThrough = end
            if (end - i >= 3 && hasRow && (box || hasRule)) {
                found = drawn(lines.subList(i, end), box, original.subList(i, end)) to end
            }
        }
        val match = found ?: markdown(lines, i)
        if (match == null) {
            i++
            continue
        }
        flush(i)
        blocks.add(match.first)
        i = match.second
        prose = i
    }
    if (blocks.isEmpty()) return null
    flush(lines.size)
    return blocks
}
