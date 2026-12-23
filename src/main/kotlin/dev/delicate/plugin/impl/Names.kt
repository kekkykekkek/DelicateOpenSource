package dev.delicate.plugin.impl

import dev.delicate.module.setting.ModColor

/** Checks on text plugins hand the host. */
object Names {
    private val namePattern = Regex("[A-Za-z0-9][A-Za-z0-9 _-]{0,23}")

    fun check(
        what: String,
        name: String,
    ) {
        require(namePattern.matches(name)) { "$what \"${clean(name).take(32)}\" must be 1-24 letters, digits, spaces, - or _" }
    }

    fun checkText(
        what: String,
        text: String,
        max: Int,
    ) {
        require(text.length <= max) { "$what is longer than $max characters" }
    }

    /** - No control or formatting characters */
    fun clean(text: String): String = text.map { if (it < ' ' || it == '\u007f' || it == '§') ' ' else it }.joinToString("")
}

fun argbToModColor(argb: Int) = ModColor((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF, (argb ushr 24) and 0xFF)
