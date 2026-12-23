package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.ColorSource
import dev.delicate.render.RenderPhase
import dev.delicate.render.effect.GlassShatter
import dev.delicate.render.effect.GlowRibbon
import dev.delicate.util.input.Keys
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.particles.SimpleParticleType
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Marks a death by shattering the body into glass, with optional lightning, particles and a sound. */
class KillEffects :
    Module(
        name = "KillEffects",
        description = "Shatters what dies into glass, with lightning, particles and sound",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val players = bool("Players", "Effects when a player dies", true)
    val mobs = bool("Mobs", "Effects when any other creature dies", false)
    val ignoreNaked = bool("Ignore Naked", "Skip players wearing no armour", false).visibleWhen { players.value }
    val range = int("Range", "Max distance", default = 64, min = 8, max = 256)

    val shatter = bool("Shatter", "Breaks the body into lit glass that flies apart", true)
    val glassColor = color("Glass Color", "Colour of the glass", ModColor(119, 68, 255, 200), ColorSource.PRIMARY).visibleWhen { shatter.value }
    val glassTime = float("Glass Time", "Seconds the pieces last", 2.2f, 0.8f, 5f).visibleWhen { shatter.value }
    val shards = int("Shards", "Small glass cubes thrown out", 32, 0, 96).visibleWhen { shatter.value }
    val shockwave = bool("Shockwave", "A ring of light racing out along the ground", true).visibleWhen { shatter.value }
    val glassSkin = bool("Glass Skin", "Tint the player's skin instead of clear glass", false).visibleWhen { shatter.value }
    val glassGlow = bool("Glass Glow", "Pieces add light instead of covering what is behind", false).visibleWhen { shatter.value }
    val popCrack = bool("Pop Crack", "A smaller crack of glass on every totem pop", true).visibleWhen { shatter.value && players.value }

    val lightning = bool("Lightning", "A coloured bolt from the sky", false)
    val boltColor = color("Bolt Color", default = ModColor(140, 170, 255, 255)).visibleWhen { lightning.value }
    val bolts = int("Bolts", "How many bolts strike", 2, 1, 5).visibleWhen { lightning.value }
    val boltTime = float("Bolt Time", "Seconds the bolt lingers", 0.7f, 0.2f, 3f).visibleWhen { lightning.value }
    val boltWidth = float("Bolt Width", "Width of the main channel in blocks", 0.3f, 0.05f, 1f).visibleWhen { lightning.value }

    val particles = enum("Particles", PARTICLES, 0, "Burst of particles at the body")
    val particleCount = int("Particle Count", "How many particles burst out", 40, 5, 200).visibleWhen { particles.value != 0 }

    val sound = enum("Sound", SOUNDS, SOUND_GLASS, "Sound played at the body")
    val volume = float("Volume", "Loudness of the sound", 0.5f, 0.05f, 1f).visibleWhen { sound.value != 0 }

    private class Strike(
        val x: Double,
        val y: Double,
        val z: Double,
        val startNanos: Long,
        val seed: Int,
    )

    private val strikes = ArrayList<Strike>()
    private val ribbon = GlowRibbon()
    private val glass = GlassShatter()

    override fun onRegister() {
        instance = this
    }

    /** Whether [entity]'s own model is hidden while its glass copy flies apart. */
    fun hides(entity: Entity): Boolean = enabled && entity is LivingEntity && glass.hides(entity)

    override fun onEnable() {
        strikes.clear()
        glass.clear()

        onEvent<EntityDeathEvent> { event -> onDeath(event.entity) }

        onEvent<TotemPopEvent> { event ->
            if (!shatter.value || !popCrack.value || !players.value) return@onEvent
            val player = mc.player ?: return@onEvent
            val popped = event.player
            if (popped == player || popped.distanceToSqr(player) > range.value.toDouble() * range.value) return@onEvent
            syncGlass()
            glass.crack(popped)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            val camera = event.ctx.gameRenderer().mainCamera().position()

            if (!glass.isEmpty) {
                syncGlass()
                glass.render(event.ctx.submitNodeCollector(), event.ctx.poseStack(), camera.x, camera.y, camera.z)
            }

            if (strikes.isEmpty() || !GlowRibbon.available) return@onEvent

            val now = System.nanoTime()
            val lifetime = (boltTime.value * 1.0e9).toLong()
            strikes.removeAll { now - it.startNanos > lifetime }
            if (strikes.isEmpty()) return@onEvent

            ribbon.reset(camera.x, camera.y, camera.z)
            for (strike in strikes) addStrike(strike, now, lifetime)
            ribbon.submit(event.ctx.submitNodeCollector(), event.ctx.poseStack(), additive = true)
        }
    }

    private fun onDeath(entity: LivingEntity) {
        val player = mc.player ?: return
        val level = mc.level ?: return
        if (entity == player) return
        if (entity.distanceToSqr(player) > range.value.toDouble() * range.value) return

        if (entity is Player) {
            if (!players.value) return
            if (ignoreNaked.value && ARMOR.all { entity.getItemBySlot(it).isEmpty }) return
        } else if (!mobs.value) {
            return
        }

        val x = entity.x
        val y = entity.y
        val z = entity.z

        if (shatter.value) {
            syncGlass()
            glass.shatter(entity, player.x, player.z)
        }

        if (lightning.value) {
            val now = System.nanoTime()
            repeat(bolts.value) { strikes += Strike(x, y, z, now, Random.nextInt()) }
        }

        particleType()?.let { type ->
            val height = entity.bbHeight.toDouble()
            repeat(particleCount.value) {
                val angle = Random.nextDouble(Math.PI * 2)
                val speed = Random.nextDouble(0.05, 0.35)
                level.addParticle(
                    type,
                    true,
                    true,
                    x,
                    y + Random.nextDouble(height),
                    z,
                    cos(angle) * speed,
                    Random.nextDouble(0.05, 0.45),
                    sin(angle) * speed,
                )
            }
        }

        val soundEvent =
            when (sound.value) {
                SOUND_THUNDER -> SoundEvents.LIGHTNING_BOLT_THUNDER
                SOUND_TOTEM -> SoundEvents.TOTEM_USE
                SOUND_GLASS -> SoundEvents.GLASS.breakSound().orElseThrow().value()
                else -> null
            }
        if (soundEvent != null) {
            val pitch = if (sound.value == SOUND_GLASS) 0.75f else 0.9f
            level.playLocalSound(x, y, z, soundEvent, SoundSource.PLAYERS, volume.value, pitch + Random.nextFloat() * 0.2f, false)
        }
        if (sound.value == SOUND_GLASS) {
            level.playLocalSound(x, y + 1.0, z, SoundEvents.AMETHYST_CLUSTER.breakSound().orElseThrow().value(), SoundSource.PLAYERS, volume.value, 0.6f + Random.nextFloat() * 0.15f, false)
        }
    }

    private fun syncGlass() {
        val look = glass.look
        look.color = glassColor.value.argb
        look.additive = glassGlow.value
        look.skin = glassSkin.value
        look.seconds = glassTime.value
        look.shards = shards.value
        look.ring = shockwave.value
    }

    private fun addStrike(
        strike: Strike,
        now: Long,
        lifetime: Long,
    ) {
        val age = (now - strike.startNanos).toDouble() / lifetime
        val life = (1.0 - age).toFloat().coerceIn(0f, 1f)

        // Re-roll the shape every CRACKLE_NANOS for the first part of the strike.
        val crackle = if (age < CRACKLE_PHASE) ((now - strike.startNanos) / CRACKLE_NANOS).toInt() else CRACKLE_HOLD
        val random = Random(strike.seed * 31 + crackle)

        val flicker = 0.7f + 0.3f * sin((now / 1.0e9 * 70.0).toFloat())
        val alpha = (boltColor.value.a * life.pow(0.6f) * flicker).toInt().coerceIn(0, 255)
        val argb = (alpha shl 24) or (boltColor.value.rgb)
        val width = boltWidth.value * (0.6f + 0.4f * life)

        val topX = strike.x + random.nextDouble(-4.0, 4.0)
        val topY = strike.y + BOLT_HEIGHT
        val topZ = strike.z + random.nextDouble(-4.0, 4.0)

        val pathX = DoubleArray(SEGMENTS + 1)
        val pathY = DoubleArray(SEGMENTS + 1)
        val pathZ = DoubleArray(SEGMENTS + 1)

        ribbon.begin(core = 0.6f)
        for (i in 0..SEGMENTS) {
            val t = i.toDouble() / SEGMENTS
            // Jitter shrinks toward the ground, so the bolt lands on the body.
            val jitter = if (i == SEGMENTS) 0.0 else 1.2 * (1.0 - t * 0.85)
            pathX[i] = topX + (strike.x - topX) * t + random.spread(jitter)
            pathY[i] = topY + (strike.y - topY) * t
            pathZ[i] = topZ + (strike.z - topZ) * t + random.spread(jitter)
            ribbon.point(pathX[i], pathY[i], pathZ[i], width, argb)
        }

        repeat(BRANCHES) {
            val from = random.nextInt(2, SEGMENTS - 4)
            var bx = pathX[from]
            var by = pathY[from]
            var bz = pathZ[from]
            val driftX = random.nextDouble(-1.2, 1.2)
            val driftZ = random.nextDouble(-1.2, 1.2)

            ribbon.begin(core = 0.45f)
            val steps = random.nextInt(3, 6)
            for (step in 0..steps) {
                val fade = 1f - step.toFloat() / (steps + 1)
                ribbon.point(bx, by, bz, width * 0.5f * fade, argb)
                bx += driftX + random.nextDouble(-0.6, 0.6)
                by -= random.nextDouble(1.0, 2.2)
                bz += driftZ + random.nextDouble(-0.6, 0.6)
            }
        }
    }

    /** Uniform in [-amount, amount]; unlike `nextDouble(from, until)`, fine when the amount is 0. */
    private fun Random.spread(amount: Double): Double = (nextDouble() * 2.0 - 1.0) * amount

    private fun particleType(): SimpleParticleType? = when (particles.value) {
        1 -> ParticleTypes.TOTEM_OF_UNDYING
        2 -> ParticleTypes.SOUL_FIRE_FLAME
        3 -> ParticleTypes.ELECTRIC_SPARK
        4 -> ParticleTypes.END_ROD
        else -> null
    }

    override fun onReset(reason: ResetReason) {
        strikes.clear()
        glass.clear()
    }

    override fun onDisable() {
        strikes.clear()
        glass.clear()
    }

    companion object {
        @JvmStatic
        var instance: KillEffects? = null
            private set

        private val PARTICLES = listOf("None", "Totem", "Soul", "Sparks", "End Rod")

        private val SOUNDS = listOf("None", "Thunder", "Totem", "Glass")
        private const val SOUND_THUNDER = 1
        private const val SOUND_TOTEM = 2
        private const val SOUND_GLASS = 3

        private val ARMOR = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

        private const val BOLT_HEIGHT = 28.0
        private const val SEGMENTS = 14
        private const val BRANCHES = 3

        private const val CRACKLE_NANOS = 70_000_000L
        private const val CRACKLE_PHASE = 0.35
        private const val CRACKLE_HOLD = 1_000
    }
}
