package com.smartype.piano

import kotlin.math.abs

internal enum class PianoTone(val id: String, val title: String, val roots: List<Int>) {
    YAMAHA("yamaha", "Yamaha C5", (36..84 step 3).toList()),
    STEINWAY("steinway", "Steinway B", listOf(36, 40, 44, 48, 52, 56, 60, 64, 68, 72, 76, 80, 82)),
    KAWAI("kawai", "Kawai 三角琴", listOf(36, 39, 42, 45, 48, 52, 56, 60, 64, 68, 72, 76, 80, 82)),
    KNIGHT("knight", "Knight 立式琴", listOf(37, 41, 45, 49, 53, 57, 61, 65, 69, 73, 77, 81, 83));

    fun sampleRoot(midi: Int): Int = roots.minBy { abs(it - midi) }

    fun samplePath(root: Int): String =
        if (this == YAMAHA) "sounds/piano/$root.flac" else "sounds/piano/$id/$root.mp3"

    companion object {
        fun fromId(id: String?): PianoTone = entries.firstOrNull { it.id == id } ?: YAMAHA
    }
}
