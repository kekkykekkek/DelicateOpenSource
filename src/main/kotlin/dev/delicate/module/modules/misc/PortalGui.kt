package dev.delicate.module.modules.misc

import dev.delicate.module.Category
import dev.delicate.module.Module

/** Keeps chat, your inventory and other screens open while you stand in a Nether portal. */
class PortalGui :
    Module(
        name = "PortalGui",
        description = "Lets you use chat and inventories inside Nether portals",
        category = Category.MISC,
    )
