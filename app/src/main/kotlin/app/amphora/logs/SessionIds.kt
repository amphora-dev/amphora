package app.amphora.logs

import app.amphora.sdk.library.Game
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * A session id, read back: `20261109-143210-notepad` was started at
 * 2026-11-09 14:32:10 and named after "notepad". Ids that do not parse
 * (renamed files) are shown as they are.
 */
data class SessionName(val id: String, val name: String, val startedAt: LocalDateTime?) {
    /** Resolves a human-readable title from [games] when possible, else title-cases the slug. */
    fun displayTitle(games: List<Game>): String {
        val matched = games.firstOrNull { slugOf(it.title) == name }
        if (matched != null) return matched.title
        return name
            .split('-', '_')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { it.titlecase(Locale.ROOT) }
            }.ifEmpty { name }
    }

    companion object {
        private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        private fun slugOf(title: String): String =
            title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).trimEnd('-')

        fun parse(id: String): SessionName {
            if (id.length < 15) return SessionName(id, id, null)
            val time =
                try {
                    LocalDateTime.parse(id.substring(0, 15), stamp)
                } catch (_: DateTimeParseException) {
                    return SessionName(id, id, null)
                }
            val name = id.substring(15).removePrefix("-").ifEmpty { "session" }
            return SessionName(id, name, time)
        }
    }
}

/** How a log line is classified, for filters and color. */
enum class LineKind {
    Error,
    Warning,
    Amphora,
    Fixme,
    Other,
    ;

    companion object {
        fun of(line: String): LineKind = when {
            line.startsWith("amphora:") -> Amphora
            line.contains(":err:") || line.startsWith("E ") -> Error
            line.contains(":warn:") || line.startsWith("W ") -> Warning
            line.contains(":fixme:") -> Fixme
            else -> Other
        }
    }
}
