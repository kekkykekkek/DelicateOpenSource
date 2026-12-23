package dev.delicate.hud

import dev.delicate.DelicateMod
import dev.delicate.event.EventBus
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.Freecam
import dev.delicate.module.modules.render.StreamerMode
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.IntSetting
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

/**
 * What the HUD shows of your position, for the Coords part and the `{x}`-style placeholders: hidden briefly after
 * arriving, shifted by a fake offset, or the Freecam camera's.
 */
object CoordsPrivacy {
    /** The Coords part's settings, handed over as it is built. */
    private class Settings(
        val hide: BooleanSetting,
        val hideFor: IntSetting,
        val safeRange: IntSetting,
        val fakeOffset: BooleanSetting,
        val followFreecam: BooleanSetting,
    )

    private var settings: Settings? = null
    private val freecam by lazy { ModuleManager.get<Freecam>() }
    private val streamer by lazy { ModuleManager.get<StreamerMode>() }

    private var lastPlayer: LocalPlayer? = null
    private var lastLevel: ClientLevel? = null
    private var lastPos: Vec3? = null
    private var hiddenUntil = 0L

    private var offsetX = 0
    private var offsetZ = 0
    private var flipX = false
    private var flipZ = false
    private var offsetDrawn = false

    fun bind(
        hide: BooleanSetting,
        hideFor: IntSetting,
        safeRange: IntSetting,
        fakeOffset: BooleanSetting,
        followFreecam: BooleanSetting,
    ) {
        settings = Settings(hide, hideFor, safeRange, fakeOffset, followFreecam)
        // A new offset each time it is turned on, so an old screenshot gives nothing to subtract.
        fakeOffset.addListener { offsetDrawn = false }
        EventBus.on<ClientTickEvent> { tick() }
    }

    /** Where to show you as being, or null while your coordinates are hidden or there is no world. */
    fun shown(): Vec3? {
        val mc = DelicateMod.mc
        val player = mc.player ?: return null
        val level = mc.level ?: return null
        noticeArrival(player, level)
        if (streamer?.hides() == true) return null
        val cfg = settings ?: return player.position()

        val real = (if (cfg.followFreecam.value) freecamFeet(player) else null) ?: player.position()
        if (cfg.hide.value && System.currentTimeMillis() < hiddenUntil && !inSafeRange(real, level, cfg)) return null
        if (!cfg.fakeOffset.value && streamer?.fakes() != true) return real

        if (!offsetDrawn) drawOffset()
        // One offset for both dimensions, so the Nether figure the Coords part pairs with it still adds up.
        val scale = if (level.dimension() == Level.NETHER) 1.0 / NETHER_SCALE else 1.0
        val x = if (flipX) -real.x else real.x
        val z = if (flipZ) -real.z else real.z
        return Vec3(fake(x, offsetX * scale), real.y, fake(z, offsetZ * scale))
    }

    /** Throw the current offset away; the next fake position draws a new one. */
    fun reroll() {
        offsetDrawn = false
    }

    private fun tick() {
        val mc = DelicateMod.mc
        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            lastPlayer = null
            lastLevel = null
            lastPos = null
            return
        }
        noticeArrival(player, level)
        val pos = player.position()
        // Faster than anything moves you by itself: a command, a portal's far side, the server putting you somewhere.
        if (lastPos?.let { it.distanceToSqr(pos) >= TELEPORT * TELEPORT } == true) startHiding()
        lastPos = pos
    }

    /** A new world, dimension or body (a respawn) is an arrival: the first moments there are hidden. Checked on draw too, before a tick. */
    private fun noticeArrival(
        player: LocalPlayer,
        level: ClientLevel,
    ) {
        if (player === lastPlayer && level === lastLevel) return
        lastPlayer = player
        lastLevel = level
        lastPos = player.position()
        startHiding()
    }

    private fun startHiding() {
        // Every arrival and teleport gets a new fake spot, so a viewer can't line two moments of a stream up.
        reroll()
        val cfg = settings ?: return
        hiddenUntil = System.currentTimeMillis() + cfg.hideFor.value * MS_PER_SECOND
    }

    /** Within Safe Range of 0, 0, in Overworld blocks: spawn gives nothing away. */
    private fun inSafeRange(
        pos: Vec3,
        level: Level,
        cfg: Settings,
    ): Boolean {
        val range = cfg.safeRange.value * THOUSAND
        if (range <= 0.0) return false
        val scale = if (level.dimension() == Level.NETHER) NETHER_SCALE else 1.0
        val x = pos.x * scale
        val z = pos.z * scale
        return x * x + z * z <= range * range
    }

    /** The Freecam camera's position at foot level, like the body's, while Freecam is out. */
    private fun freecamFeet(player: LocalPlayer): Vec3? {
        val camera = freecam ?: return null
        if (!camera.enabled || !camera.active) return null
        return Vec3(camera.renderX(1f), camera.renderY(1f) - player.eyeHeight, camera.renderZ(1f))
    }

    private fun drawOffset() {
        offsetX = offsetAxis()
        offsetZ = offsetAxis()
        // Mirrored axes too, so walking east can look like walking west.
        flipX = Random.nextBoolean()
        flipZ = Random.nextBoolean()
        offsetDrawn = true
    }

    /**
     * 20,000 to 10,000,000 blocks either way, uniform across orders of magnitude, in multiples of eight so the Nether
     * figure is whole too.
     */
    private fun offsetAxis(): Int {
        val blocks = exp(Random.nextDouble(ln(MIN_OFFSET.toDouble()), ln(MAX_OFFSET.toDouble())))
        val size = (blocks / EIGHT).toInt() * EIGHT
        return if (Random.nextBoolean()) size else -size
    }

    /** [real] moved by [offset], or the other way where that would land past the world border and give the fake away. */
    private fun fake(
        real: Double,
        offset: Double,
    ): Double = if (abs(real + offset) > BORDER) real - offset else real + offset

    private const val TELEPORT = 100.0
    private const val NETHER_SCALE = 8.0
    private const val THOUSAND = 1000.0
    private const val MS_PER_SECOND = 1000L
    private const val MIN_OFFSET = 20_000
    private const val MAX_OFFSET = 10_000_000
    private const val EIGHT = 8
    private const val BORDER = 29_999_984.0
}
