package com.radr.app.data.ridelog

import java.util.Locale

// The rules for what a rider writes on a finished ride, shared by the store and the editor.
object RideJournal {
    const val MAX_NOTE_CHARS = 2_000
    const val MAX_TAG_CHARS = 24
    const val MAX_TAGS = 10
    private val SPACES = Regex("\\s+")

    fun cleanNote(note: String): String = note.trim().cut(MAX_NOTE_CHARS)

    // Riders type "#rain" out of habit, and it must be the same tag as "rain".
    fun cleanTag(tag: String): String = tag.trim().trimStart('#').trim().replace(SPACES, " ").cut(MAX_TAG_CHARS).trim()

    fun cleanTags(tags: List<String>): List<String> = tags.map(::cleanTag).filter { it.isNotEmpty() }.distinctBy(::key).take(MAX_TAGS)

    fun sameTag(a: String, b: String): Boolean = key(a) == key(b)

    // Most used first, so the filter row starts with what the rider looks for most.
    fun tagsOf(rides: List<RideLogEntry>): List<String> =
        rides.flatMap { it.tags }.groupBy(::key).values.sortedWith(compareByDescending<List<String>> { it.size }.thenBy { key(it.first()) }).map { it.first() }

    private fun key(tag: String): String = tag.lowercase(Locale.ROOT)

    // Never leaves half an emoji at the end.
    private fun String.cut(max: Int): String = take(max).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
}
