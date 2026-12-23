package dev.delicate.module.modules.combat

import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ActionScheduler
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.player.Interactions
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.ItemTags
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.random.Random

/** Swings for you when your crosshair is already on a target and the weapon is charged. */
class TriggerBot :
    Module(
        name = "TriggerBot",
        description = "Attacks what your crosshair is on once your weapon is charged",
        category = Category.GHOST,
    ) {
    private val players = bool("Players", "Attack players", true)
    private val hostiles = bool("Hostiles", "Attack hostile mobs", true)
    private val neutrals = bool("Neutrals", "Attack mobs that only fight back", false)
    private val passives = bool("Passives", "Attack animals", false)
    private val ignoreNamed = bool("Ignore Named", "Leave mobs with a name tag alone", true)
    private val ignoreTamed = bool("Ignore Tamed", "Leave tamed animals alone", true)
    private val charge = float("Charge", "How charged the weapon must be (1 is full)", 1f, 0.5f, 1f)
    private val randomDelay = int("Random Delay", "Up to this many extra milliseconds after the charge, at random", 60, 0, 300)
    private val weaponOnly = bool("Weapon Only", "Only attack while holding a weapon", true)
    private val pauseUsing = bool("Pause Using", "Hold off while you eat, drink or draw a bow", true)

    private var readySince = 0L
    private var extraDelay = 0L

    override fun onEnable() {
        readySince = 0L
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val target = event.mc.crosshairPickEntity as? LivingEntity
            val filter =
                TargetManager.Filter(
                    range = reach(player).toFloat(),
                    players = players.value,
                    hostile = hostiles.value,
                    passive = passives.value,
                    neutral = neutrals.value,
                    ignoreNamed = ignoreNamed.value,
                    ignoreTamed = ignoreTamed.value,
                    ignoreCreative = true,
                )
            val paused = (pauseUsing.value && player.isUsingItem) || (weaponOnly.value && !isWeapon(player.mainHandItem))
            if (target == null || paused || !TargetManager.accepts(target, filter)) {
                readySince = 0L
                return@onEvent
            }
            CombatManager.update(target)
            if (player.getAttackStrengthScale(0.5f) < charge.value) {
                readySince = 0L
                return@onEvent
            }

            val now = System.currentTimeMillis()
            if (readySince == 0L) {
                readySince = now
                extraDelay = if (randomDelay.value > 0) Random.nextLong(randomDelay.value + 1L) else 0L
            }
            if (now - readySince < extraDelay || ActionScheduler.hasPending(this)) return@onEvent

            ActionScheduler.submit(this) {
                val self = event.mc.player ?: return@submit
                if (!target.isAlive || event.mc.crosshairPickEntity !== target) return@submit
                if (!Interactions.canHit(self, target)) return@submit
                if (Interactions.attack(self, target)) readySince = 0L
            }
        }
    }

    override fun onDisable() = ActionScheduler.cancel(this)

    /** How far the crosshair can pick a target: a held spear's jab reaches past the usual 3 blocks (out to 4.5). */
    private fun reach(player: LocalPlayer): Double {
        val spear = player.mainHandItem.get(DataComponents.ATTACK_RANGE) ?: return player.entityInteractionRange()
        return maxOf(player.entityInteractionRange(), spear.effectiveMaxRange(player) + 1.0)
    }

    private fun isWeapon(stack: ItemStack): Boolean = stack.`is`(ItemTags.SWORDS) ||
        stack.`is`(ItemTags.AXES) ||
        stack.`is`(ItemTags.SPEARS) ||
        stack.`is`(Items.MACE) ||
        stack.`is`(Items.TRIDENT)
}
