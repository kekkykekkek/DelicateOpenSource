package dev.delicate.module.modules.combat

import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.KillWatch
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.viewVector
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.projectile.ProjectileUtil
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import kotlin.math.min

/**
 * Hit-crystalling at the crosshair: places obsidian, places a crystal on it and hits it, while the Activate Key is held
 * or the whole time when there is none. Never turns you, so look steeply down at the spot. Pairs well with
 * CrystalOptimizer.
 */
class AutoHitCrystal :
    Module(
        name = "AutoHitCrystal",
        description = "Places obsidian, a crystal on it and hits it, all where you look, while Activate Key is held; look steeply down",
        category = Category.GHOST,
    ) {
    val page = pages(PAGE_ACTIONS, PAGE_TIMING)

    private val activateKey =
        keybind("Activate Key", "Works only while this is held. With none, it works the whole time the module is on").on(page, PAGE_ACTIONS)
    private val placeObsidian =
        bool("Place Obsidian", "Put obsidian down first when you look at something a crystal can't stand on", true).on(page, PAGE_ACTIONS)
    private val placeCrystal = bool("Place Crystal", "Put a crystal on obsidian or bedrock you look at", true).on(page, PAGE_ACTIONS)
    private val breakCrystal = bool("Break", "Hit a crystal you look at", true).on(page, PAGE_ACTIONS)
    private val silent =
        bool("Silent", "Swap and swing on the server only, so your hotbar doesn't move between items", false).on(page, PAGE_ACTIONS)
    private val switchBack =
        bool(
            "Switch Back",
            "Once you let go of Activate Key, go back to the slot you held when you pressed it. Off, the hand stays on the " +
                "last item. With no Activate Key, it goes back when the module is switched off",
            true,
        ).on(page, PAGE_ACTIONS) { !silent.value }
    private val pauseEating = bool("Pause Eating", "Do nothing while eating or drinking", true).on(page, PAGE_ACTIONS)
    private val pauseOnKill =
        bool(
            "Pause On Kill",
            "When a player dies near you, do nothing for Pause Seconds so their loot isn't blown up, then carry on by itself",
            true,
        ).on(page, PAGE_ACTIONS)
    private val pauseSeconds =
        float("Pause Seconds", "How long Pause On Kill does nothing for after a kill", 3f, 0.5f, 15f).on(page, PAGE_ACTIONS) { pauseOnKill.value }

    private val placeDelay = int("Place Delay", "Ticks from one placement to the next; 0 and 1 both place every tick", 0, 0, 10).on(page, PAGE_TIMING)
    private val breakDelay = int("Break Delay", "Ticks from one hit to the next; 0 and 1 both hit every tick", 0, 0, 10).on(page, PAGE_TIMING)
    private val switchDelay =
        int("Switch Delay", "Ticks to wait after the obsidian goes down before switching to a crystal and placing it; 0 is none", 0, 0, 10)
            .on(page, PAGE_TIMING)

    private var placeTimer = 0
    private var breakTimer = 0
    private var switchTimer = 0

    /** Ticks Pause On Kill has left; 0 when not paused. */
    private var pauseTicks = 0

    /** Whether it was working last tick: Activate Key held, or on with none bound. */
    private var active = false

    override fun onEnable() {
        placeTimer = 0
        breakTimer = 0
        switchTimer = 0
        pauseTicks = 0
        active = false

        onEvent<EntityDeathEvent> { event ->
            if (pauseOnKill.value && KillWatch.isNearbyKill(mc, event.entity)) pauseTicks = KillWatch.pauseTicks(pauseSeconds.value)
        }
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            if (placeTimer > 0) placeTimer--
            if (breakTimer > 0) breakTimer--
            if (switchTimer > 0) switchTimer--
            follow()
            if (pauseTicks > 0) {
                pauseTicks--
                return@onEvent
            }
            if (active) tick(player)
        }
    }

    // Switched off is let go of too, with no Activate Key above all.
    override fun onDisable() = letGo()

    /** Notes Activate Key coming up, and lets go of the hand then. */
    private fun follow() {
        val now = !activateKey.isBound || activateKey.held
        if (!now && active) letGo()
        active = now
    }

    /**
     * Gives the hand back: with Switch Back to the slot it had, or to what another module asks for; without, it stays
     * on the last item.
     */
    private fun letGo() {
        if (InventoryManager.hasRequest(this)) InventoryManager.releaseSlot(this, restore = switchBack.value)
    }

    private fun tick(player: LocalPlayer) {
        if (mc.screen != null) return
        if (pauseEating.value && player.isUsingItem) return

        val hit = crosshair(player)
        if (hit is EntityHitResult) {
            val crystal = hit.entity as? EndCrystal ?: return
            if (!breakCrystal.value || breakTimer > 0 || !crystal.isAlive) return
            // No click after the hit in the same tick: the server drops such crystals, and the next tick's click is no
            // slower.
            if (Interactions.attack(player, crystal)) breakTimer = breakDelay.value
            return
        }
        if (hit is BlockHitResult && hit.type != HitResult.Type.MISS) place(player, hit)
    }

    private fun place(
        player: LocalPlayer,
        hit: BlockHitResult,
    ) {
        val world = mc.level ?: return
        // One right-click a tick, as Grim's MultiPlace and PacketOrderE require. Under experimental checks, none after
        // another module's hit either (PacketOrderJ).
        if (placeTimer > 0 || PacketLedger.tick.rightClicked || !PacketLedger.mayPlace()) return
        val pos = hit.blockPos

        if (placeCrystal.value && DamageManager.canPlaceCrystal(world, pos)) {
            if (switchTimer == 0 && click(player, Items.END_CRYSTAL, hit)) placeTimer = placeDelay.value
            return
        }

        // Obsidian only on something a crystal can't already go on, so a base you look at is never stacked on.
        val state = world.getBlockState(pos)
        val base = state.`is`(Blocks.OBSIDIAN) || state.`is`(Blocks.BEDROCK)
        if (placeObsidian.value && !base && BlockPlacer.canOccupy(world, pos.relative(hit.direction))) {
            if (click(player, Items.OBSIDIAN, hit)) {
                placeTimer = placeDelay.value
                // Counted down from the next tick on, so the crystal waits out Switch Delay in full.
                switchTimer = switchDelay.value + 1
            }
        }
    }

    /**
     * What the crosshair is on right now. The game computes it before the tick's packets are read, so a fresh crystal
     * would show a tick late.
     */
    private fun crosshair(player: LocalPlayer): HitResult {
        val world = player.level()
        val eye = player.eyePosition
        val look = viewVector(RotationManager.cameraPitch(player), RotationManager.cameraYaw(player))
        val block =
            world.clip(ClipContext(eye, eye.add(look.scale(player.blockInteractionRange())), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
        val reach = player.entityInteractionRange()
        val farthest = if (block.type == HitResult.Type.MISS) reach * reach else min(reach * reach, eye.distanceToSqr(block.location))
        val area = player.boundingBox.expandTowards(look.scale(reach)).inflate(1.0)
        return ProjectileUtil.getEntityHitResult(player, eye, eye.add(look.scale(reach)), area, { !it.isSpectator && it.isPickable }, farthest)
            ?: block
    }

    /**
     * Right-clicks [hit] with [item] from the hotbar: silently, or by holding it in hand with a request above other
     * modules' weapon swaps. Your own scroll or number key still ends it.
     */
    private fun click(
        player: LocalPlayer,
        item: Item,
        hit: BlockHitResult,
    ): Boolean {
        val slot = InventoryManager.findHotbarSlot(item)
        if (slot == -1) return false
        val action = {
            mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
            Interactions.swingUse(player, InteractionHand.MAIN_HAND, silent.value)
        }
        if (silent.value) return InventoryManager.withServerSlot(slot, action)
        InventoryManager.requestSlot(this, slot, SLOT_PRIORITY, yieldToPlayer = true)
        if (!InventoryManager.select(slot)) return false
        action()
        return true
    }

    private companion object {
        const val PAGE_ACTIONS = "Actions"
        const val PAGE_TIMING = "Timing"

        /** Over the weapon swaps of KillAura (10), SpeedMine (12) and AutoCity (15) and over Surround (60), under a totem in danger (90). */
        const val SLOT_PRIORITY = 80
    }
}
