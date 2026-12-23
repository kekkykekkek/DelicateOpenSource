package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.interact
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.Timer
import dev.delicate.util.player.AirTrial
import dev.delicate.util.player.EntityInteractor
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.EntityHitResult

/** Names nearby mobs with a renamed name tag from the hotbar. */
class AutoNameTag :
    Module(
        name = "AutoNameTag",
        description = "Uses renamed name tags on nearby mobs",
        category = Category.PLAYER,
    ) {
    private val range =
        float("Range", "How far to reach, from your eyes to the mob's hitbox. Grim allows 3, servers without it up to 6", 3f, 1f, 6f)
    private val delay = int("Delay", "Milliseconds between tags", 300, 50, 2000)
    private val renameNamed = bool("Rename", "Also rename mobs that already have a different name", false)
    private val allMobs = bool("All Mobs", "Name every mob. Off names only the ones picked in Entities", true)
    private val mobs = entities("Entities", "Which mobs to name").visibleWhen { !allMobs.value }

    private val timer = Timer()
    private val interactor = EntityInteractor(this)
    private var tagName: String? = null

    /** A mob tagged before any other while it still wants a name and is in reach, as AutoWither's new wither. */
    private var preferred: Entity? = null

    /** When a tag last went to each mob: none gets another until its name has had time to come back. */
    private val taggedAt = HashMap<Int, Int>()

    override fun onEnable() {
        onEvent<PreTickEvent> {
            val player = mc.player ?: return@onEvent
            val level = mc.level ?: return@onEvent
            val slot = InventoryManager.findHotbarSlot(::isRenamedTag)
            if (slot == -1) {
                interactor.cancel()
                return@onEvent
            }
            tagName = player.inventory.getItem(slot).hoverName.string
            val inReach = { entity: Entity -> wants(entity) && reaches(player, entity.boundingBox) && !awaitingName(player, entity) }

            // Reach is measured from the eyes to the hitbox here, as the server does, so the interactor's own feet-to-feet test is off.
            if (interactor.tick(player, Double.MAX_VALUE, inReach) { entity ->
                    val sent =
                        InventoryManager.swapUnlessHeld(slot) {
                            mc.gameMode?.interact(player, entity, EntityHitResult(entity), InteractionHand.MAIN_HAND)
                        }
                    // A slot another module holds this tick means no tag went out: try again rather than wait out the Delay.
                    if (sent) {
                        timer.reset()
                        taggedAt[entity.id] = player.tickCount
                    }
                }
            ) {
                return@onEvent
            }

            val first = preferred?.takeIf(inReach)
            // The preferred mob goes at once; any other waits out Delay.
            if (first == null && !timer.passed(delay.value.toLong())) return@onEvent

            val next =
                first
                    ?: level
                        .entitiesForRendering()
                        .filter(inReach)
                        .minByOrNull { it.boundingBox.distanceToSqr(player.eyePosition) }
                    ?: return@onEvent
            interactor.begin(next)
        }
    }

    override fun onDisable() {
        interactor.cancel()
        preferred = null
        taggedAt.clear()
    }

    /**
     * A tag went to [entity] a moment ago and its name may not have arrived yet. The server takes a tag on every click,
     * so a second one would be wasted.
     */
    private fun awaitingName(
        player: LocalPlayer,
        entity: Entity,
    ): Boolean {
        val wait = NAME_WAIT + 2 * AirTrial.pingTicks(player)
        taggedAt.values.removeIf { player.tickCount - it > wait * 4 }
        val at = taggedAt[entity.id] ?: return false
        return player.tickCount - at <= wait
    }

    /** Whether a tag has gone out to [entity], as opposed to it never getting the aim or the slot. */
    fun tagged(entity: Entity): Boolean = entity.id in taggedAt

    /** On, with a renamed tag in the hotbar. */
    fun ready(): Boolean = enabled && InventoryManager.findHotbarSlot(::isRenamedTag) != -1

    /** Whether mobs of [type] get named. */
    fun names(type: EntityType<*>): Boolean = allMobs.value || mobs.has(type)

    /** Whether it names every mob, not only the ones picked. */
    fun namesEveryMob(): Boolean = allMobs.value

    /** Range, from your eyes to a mob's hitbox. */
    val reach: Double get() = range.value.toDouble()

    /** Whether a mob in [box] is within Range of your eyes, as the server measures it. */
    fun reaches(
        player: LocalPlayer,
        box: AABB,
    ): Boolean = box.distanceToSqr(player.eyePosition) < reach * reach

    /**
     * Names [entity] before any other mob while it wants a name and is in reach, without waiting out Delay. Null goes
     * back to the nearest first.
     */
    fun prefer(entity: Entity?) {
        if (entity != null && interactor.target !== entity) interactor.cancel()
        preferred = entity
    }

    private fun wants(entity: Entity): Boolean {
        if (entity !is LivingEntity || entity is Player || entity is ArmorStand || !entity.isAlive) return false
        if (!names(entity.type)) return false
        val name = tagName ?: return false
        if (!entity.hasCustomName()) return true
        return renameNamed.value && entity.customName?.string != name
    }

    companion object {
        /** A name tag renamed on an anvil, the only kind that names a mob. */
        fun isRenamedTag(stack: ItemStack): Boolean = stack.`is`(Items.NAME_TAG) && stack.has(DataComponents.CUSTOM_NAME)

        /** Ticks, on top of the round trip, a tagged mob's name gets to come back before it may be tagged again. */
        private const val NAME_WAIT = 10
    }
}
