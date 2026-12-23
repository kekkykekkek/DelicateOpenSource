package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Timer
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments

/** Throws experience bottles at your feet to feed Mending. */
class AutoXP :
    Module(
        name = "AutoXP",
        description = "Throws experience bottles to keep Mending gear repaired",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val durability = int("Durability", "Throw while any piece is below this percent", 90, 1, 100)
    val delay = int("Delay", "Milliseconds between throws", 200, 0, 2000)

    val requireMending = bool("Require Mending", "Only throw when the damaged gear can use the XP", true)
    val armor = bool("Armor", "Watch worn armour", true)
    val hands = bool("Hands", "Watch what is in your hands", true)

    val pauseOnMove = bool("Pause Moving", "Hold off while you are moving", false)
    val stopOnEmpty = bool("Stop When Full", "Disable once everything is repaired", false)

    private val timer = Timer()

    private val watched =
        listOf(
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET,
        )

    /** Whether it is throwing bottles this tick: on, with gear to mend and bottles to throw. AutoCrystal can pause for it. */
    var mending = false
        private set

    override fun onEnable() {
        timer.reset()

        onEvent<PreTickEvent> { event ->
            mending = false
            val player = event.mc.player ?: return@onEvent

            if (!needsRepair(player)) {
                RotationManager.withdraw(this)
                if (stopOnEmpty.value) disable()
                return@onEvent
            }

            if (pauseOnMove.value && player.deltaMovement.horizontalDistanceSqr() > 1.0e-3) {
                RotationManager.withdraw(this)
                return@onEvent
            }

            val slot = InventoryManager.findHotbarSlot(Items.EXPERIENCE_BOTTLE)
            if (slot < 0) {
                RotationManager.withdraw(this)
                return@onEvent
            }

            mending = true
            RotationManager.submit(this, player.yRot, 90f, ROTATION_PRIORITY, ROTATION_SPEED)

            if (!timer.passed(delay.value.toLong())) return@onEvent
            if (!RotationManager.isSettled(this)) return@onEvent

            InventoryManager.swap(slot) {
                event.mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
            }

            timer.reset()
        }
    }

    override fun onDisable() {
        mending = false
        RotationManager.withdraw(this)
    }

    private fun needsRepair(player: LocalPlayer): Boolean {
        if (armor.value && watched.any { isRepairable(player.getItemBySlot(it)) }) return true
        if (hands.value && isRepairable(player.mainHandItem)) return true
        if (hands.value && isRepairable(player.offhandItem)) return true
        return false
    }

    private fun isRepairable(stack: ItemStack): Boolean {
        if (stack.isEmpty || !stack.isDamageableItem) return false

        val maxDamage = stack.maxDamage
        if (maxDamage <= 0) return false

        val remaining = (maxDamage - stack.damageValue) * 100 / maxDamage
        if (remaining >= durability.value) return false

        if (!requireMending.value) return true

        val enchantments = stack.get(DataComponents.ENCHANTMENTS) ?: return false
        return enchantments.keySet().any { it.`is`(Enchantments.MENDING) }
    }

    private companion object {
        const val ROTATION_PRIORITY = 20
        const val ROTATION_SPEED = 180f
    }
}
