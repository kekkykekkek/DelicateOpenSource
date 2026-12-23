package dev.delicate.module.modules.player

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys

class NoRotate :
    Module(
        name = "NoRotate",
        description = "Ignores server-side rotation packets",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    )
