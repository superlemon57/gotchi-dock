package io.github.gotchidock

import io.github.gotchidock.link.LogBatch

enum class Level { DEBUG, INFO, WARNING, ERROR, NOTE }

data class LogLine(val id: Long, val time: String, val text: String, val level: Level)

/** Keeps the last [capacity] lines, in memory only. */
class LogBuffer(private val capacity: Int = 5000) {
    private val lines = ArrayDeque<LogLine>()
    private var next = 0L
    var cursor: String? = null
        private set

    @Synchronized
    fun add(batch: LogBatch, lostNote: (Long) -> String, gapNote: String): List<LogLine> {
        if (batch.gap) note(gapNote)
        if (batch.lost > 0) note(lostNote(batch.lost))
        for (line in batch.lines) if (line.isNotBlank()) push(parse(next, line))
        batch.cursor?.let { cursor = it }
        return lines.toList()
    }

    private fun note(text: String) = push(LogLine(next, "", text, Level.NOTE))

    private fun push(line: LogLine) {
        lines.addLast(line)
        next++
        while (lines.size > capacity) lines.removeFirst()
    }

    companion object {
        private val HEAD = Regex("""\[?(?:\d{4}-\d\d-\d\d[ T])?(\d\d:\d\d:\d\d)[^\]\s]*]?\s*(?:\[(\w+)])?\s*""")

        fun parse(id: Long, line: String): LogLine {
            val m = HEAD.matchAt(line, 0)
            val level = when (m?.groupValues?.get(2)?.uppercase() ?: "") {
                "DEBUG", "DBG" -> Level.DEBUG
                "WARNING", "WARN", "WAR" -> Level.WARNING
                "ERROR", "ERR", "CRITICAL", "FATAL" -> Level.ERROR
                else -> Level.INFO
            }
            return LogLine(id, m?.groupValues?.get(1).orEmpty(), if (m == null) line else line.substring(m.range.last + 1), level)
        }

        private val MAC = Regex("(?i)\\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\\b|\\b[0-9a-f]{12}\\b")
        private val IPV4 = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
        private val COORDINATES = Regex("[-+]?\\d{1,3}\\.\\d{3,}")

        // Where pwnagotchi and bettercap print network names.
        private val NAMES = listOf(
            Regex("(?i)(dBm: )(.+?)( \\()"),
            Regex("(?i)(-> [^\\[\\n]*\\[)([^(\\]]+?)( ?\\()"),
            Regex("(?i)((?:sending \\w+ frame to|associat\\w+ (?:to|with)|deauth\\w* \\S+ from|access point|ssid[=:]?|network[=:]?|for) )(.+?)($| \\(| on channel| \\[)"),
        )

        /** Best effort: names appear in free text. The export screen says so. */
        fun mask(text: String): String {
            var out = MAC.replace(text, "xx:xx:xx:xx:xx:xx")
            out = IPV4.replace(out, "x.x.x.x")
            out = COORDINATES.replace(out, "x.x")
            for (name in NAMES) out = name.replace(out) { it.groupValues[1] + "[name]" + it.groupValues[3] }
            return out
        }
    }
}
