// Accent seed colours. Colour schemes are generated from the accent seed (Material 3).
package com.jlees.minotes.logic

/** accentColor value meaning "use wallpaper colours" (Material You dynamic colour, Android 12+). */
const val DYNAMIC_ACCENT = "dynamic"

const val GRAY_ACCENT = "#8E8E93"
/** mi. Notes' own colour, its icon's yellow: the default accent. */
const val NOTES_YELLOW = "#FFCC00"
/** The accents, in the picker's order, each with what a screen reader calls it. */
val ACCENTS = mapOf(
    GRAY_ACCENT to "Gray", // monochrome scheme
    "#3D9BFF" to "Blue",   // mi. Browser's Sky blue
    "#34C759" to "Green",
    "#FF3B30" to "Red",
    "#FF9500" to "Orange",
    NOTES_YELLOW to "Yellow",
    "#AF52DE" to "Purple",
)

/** "#RRGGBB" → ARGB long, mi. Notes' yellow when invalid. */
fun hexColor(hex: String?): Long = hex?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { 0xFF000000 or it } ?: 0xFFFFCC00
