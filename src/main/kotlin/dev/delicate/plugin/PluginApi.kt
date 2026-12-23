package dev.delicate.plugin

import net.fabricmc.loader.api.FabricLoader

/**
 * The contract between Delicate and the plugins it loads.
 *
 * Everything a plugin is promised lives behind one integer. [VERSION] goes up by one whenever a plugin built against
 * the previous surface could break (a renamed or removed class, a changed signature or meaning), and
 * [OLDEST_SUPPORTED] goes up when an old shape is dropped. Between the two, a plugin keeps working across client
 * updates without being rebuilt.
 *
 * What the number covers:
 * - [DelicatePlugin] and everything reachable from it.
 * - [Delicate]: the rotations, hotbar, placement, friends, combat and server services.
 * - `dev.delicate.module.Module`, `Category` and the setting types it creates.
 * - `dev.delicate.command.Command`.
 * - `dev.delicate.hud.HudPart`.
 * - `dev.delicate.event.EventBus`, `Cancellable` and the classes in `event.events`.
 * - `dev.delicate.render.Render2D` and the `Font` helpers in `gui.font`, which a HUD part cannot draw without.
 * - World drawing: `LevelRenderContext.draw` and `DrawScope` in `dev.delicate.render`, for a `RenderWorldEvent`.
 *
 * Everything else in the client is free to change under a plugin without a bump; using it is a choice to rebuild
 * when it breaks.
 */
object PluginApi {
    /** The API this client serves. */
    const val VERSION = 1

    /** The oldest API this client still accepts from a plugin. */
    const val OLDEST_SUPPORTED = 1

    /** The Minecraft version the client is running. */
    @JvmStatic
    val minecraftVersion: String by lazy {
        FabricLoader.getInstance().getModContainer("minecraft").map { it.metadata.version.friendlyString }.orElse("")
    }

    /** Why a plugin built for [versions] cannot run on this Minecraft, or null when it can. */
    @JvmStatic
    fun minecraftIncompatibility(versions: List<String>): String? {
        val running = minecraftVersion
        if (versions.isEmpty() || running.isEmpty()) return null
        if (versions.any { it == "*" || running == it || running.startsWith("$it.") }) return null
        return "built for Minecraft ${versions.joinToString(", ")}; this is $running"
    }

    /** Why [api] cannot run here, or null when it can. */
    @JvmStatic
    fun incompatibility(api: Int): String? = when {
        api > VERSION -> "built for Delicate API $api; this client serves $VERSION — update Delicate"
        api < OLDEST_SUPPORTED -> "built for Delicate API $api; this client dropped anything below $OLDEST_SUPPORTED — update the plugin"
        else -> null
    }
}
