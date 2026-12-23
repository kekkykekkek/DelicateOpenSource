package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys

class FullBright :
    Module(
        name = "FullBright",
        description = "Overrides gamma for full brightness",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val brightness = int("Brightness", "Gamma value (1 = normal max, 15 = fullbright)", 15, 1, 15)

    fun gammaValue(): Double = brightness.value.toDouble()
}
