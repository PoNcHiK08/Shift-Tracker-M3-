package com.vkurylo.shifttracker.domain.calendar

import com.vkurylo.shifttracker.domain.model.Job
import java.util.Locale

/**
 * Which job an event's title names. Each job is known by its name and by the extra names the user gave it for the
 * calendar ([aliases], e.g. "BK" for "Burger King"). A name counts when it stands in the title as a whole word or
 * words, in any letter case ("BK 16-01" and "zmiana bk" are BK; "BKX" is not). When several match, the longest
 * name wins ("BK Mall" over "BK"); between two of the same length, the one earlier in the title, then the job
 * listed first.
 */
class JobMatcher(jobs: List<Job>, aliases: Map<Long, String> = emptyMap()) {

    private class Name(val job: Job, val text: String, val pattern: Regex)

    private val names: List<Name> = jobs.flatMap { job ->
        (listOf(job.name) + splitAliases(aliases[job.id].orEmpty()))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .map { Name(job, it, wordPattern(it)) }
    }

    fun match(title: String?): Job? {
        if (title.isNullOrBlank()) return null
        return names
            .mapNotNull { name -> name.pattern.find(title)?.let { name to it.range.first } }
            .minWithOrNull(compareBy<Pair<Name, Int>>({ -it.first.text.length }, { it.second }))
            ?.first?.job
    }

    companion object {
        /** The extra names as typed: separated by commas, semicolons or new lines. */
        fun splitAliases(text: String): List<String> =
            text.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }

        /** The extra names tidied for saving: trimmed, without empty ones or repeats, one ", " between them. */
        fun normalizeAliases(text: String): String =
            splitAliases(text).distinctBy { it.lowercase(Locale.ROOT) }.joinToString(", ")

        private fun wordPattern(name: String): Regex {
            // Spaces inside a name match any run of spaces; around it, no letter or digit may touch it.
            val body = name.split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
            return Regex("(?<![\\p{L}\\p{N}])$body(?![\\p{L}\\p{N}])", setOf(RegexOption.IGNORE_CASE))
        }
    }
}
