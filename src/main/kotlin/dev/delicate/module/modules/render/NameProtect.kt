package dev.delicate.module.modules.render

import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.input.Keys
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.contents.PlainTextContents
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import java.util.UUID

/** Shows a different name in place of your own. */
class NameProtect :
    Module(
        name = "NameProtect",
        description = "Draws a name of your choosing in place of your own",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val alias = text("Name", "What your name is shown as", "Delicate")

    val self = bool("Self", "Replace your own name", true)

    val friends = bool("Friends", "Replace your friends' names too", false)
    val friendName =
        text("Friend Name", "What a friend is shown as", "Friend").visibleWhen { friends.value }

    val others = bool("Others", "Replace everybody else as well, for a fully anonymous clip", false)
    val otherName =
        text("Other Name", "What everyone else is shown as", "Player").visibleWhen { others.value }

    val nametags = bool("Nametags", "In the tags over players' heads", true)
    val hud = bool("HUD", "In the target readout and the radar", true)
    val chat = bool("Chat", "In chat messages", true)
    val tabList = bool("Tab List", "In the player list", true)

    /** The name to draw for a known player, or null to leave it alone. */
    fun nameFor(uuid: UUID): String? {
        if (!enabled) return null

        if (self.value && uuid == mc.player?.uuid) return alias.value
        if (friends.value && FriendManager.isFriend(uuid)) return friendName.value
        if (others.value && uuid != mc.player?.uuid) return otherName.value

        return null
    }

    /** The same question for an entity rather than a bare id. */
    fun nameFor(entity: Entity): String? = if (entity is Player) nameFor(entity.uuid) else null

    /** Convenience for callers that already hold the real name and only want the display one. */
    fun displayName(
        uuid: UUID,
        actual: String,
    ): String = nameFor(uuid) ?: actual

    /** Replaces every name this module is responsible for wherever it appears in [input]. */
    fun protect(input: String): String {
        if (!enabled || input.isEmpty()) return input

        var out = input
        val handled = HashSet<String>()

        if (self.value) {
            mc.player?.gameProfile?.name?.let { real ->
                handled.add(real)
                out = out.replace(real, alias.value, ignoreCase = true)
            }
        }

        if (friends.value) {
            for (friend in FriendManager.all()) {
                val real = friend.lastName
                if (real.isEmpty() || !handled.add(real)) continue
                out = out.replace(real, friendName.value, ignoreCase = true)
            }
        }

        if (others.value) {
            val connection = mc.connection ?: return out
            for (info in connection.onlinePlayers) {
                val real = info.profile.name
                if (real.isEmpty() || !handled.add(real)) continue
                out = out.replace(real, otherName.value, ignoreCase = true)
            }
        }

        return out
    }

    /** True when [protect] would change anything, so callers can skip the whole pass. */
    fun active(): Boolean = enabled && (self.value || friends.value || others.value)

    /** The same replacement over a chat message, rebuilt rather than flattened. */
    fun protect(component: Component): Component {
        if (!active()) return component

        val contents = component.contents

        val rebuilt: MutableComponent =
            when (contents) {
                is PlainTextContents -> {
                    val text = contents.text()
                    val replaced = protect(text)
                    if (replaced == text) component.copy() else Component.literal(replaced)
                }

                is TranslatableContents -> {
                    val args = contents.args
                    val mapped =
                        Array(args.size) { i ->
                            when (val arg = args[i]) {
                                is Component -> protect(arg)
                                is String -> protect(arg)
                                else -> arg
                            }
                        }
                    MutableComponent.create(TranslatableContents(contents.key, contents.fallback, mapped))
                }

                else -> component.copy()
            }

        rebuilt.setStyle(component.style)

        if (rebuilt.siblings.isEmpty()) {
            for (sibling in component.siblings) rebuilt.append(protect(sibling))
        } else {
            val protectedSiblings = rebuilt.siblings.map { protect(it) }
            rebuilt.siblings.clear()
            protectedSiblings.forEach { rebuilt.append(it) }
        }

        return rebuilt
    }
}
