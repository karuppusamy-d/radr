package net.techbuz.ridehud.data.storage

// Never leaves half an emoji at the end.
internal fun String.cutTo(max: Int): String = take(max).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

// One line without extra spaces, for names the rider types.
internal fun String.cleanLine(max: Int): String = trim().replace(SPACES, " ").cutTo(max).trim()

private val SPACES = Regex("\\s+")
