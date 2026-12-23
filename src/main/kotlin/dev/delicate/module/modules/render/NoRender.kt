package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.visibleWhen
import net.minecraft.client.Minecraft
import net.minecraft.client.particle.CampfireSmokeParticle
import net.minecraft.client.particle.CritParticle
import net.minecraft.client.particle.ExplodeParticle
import net.minecraft.client.particle.FireworkParticles
import net.minecraft.client.particle.HugeExplosionParticle
import net.minecraft.client.particle.HugeExplosionSeedParticle
import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.PortalParticle
import net.minecraft.client.particle.SpellParticle
import net.minecraft.client.particle.TerrainParticle
import net.minecraft.client.particle.TotemParticle
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ExperienceOrb
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.entity.projectile.Projectile

/** Removes visual clutter, one thing at a time. */
class NoRender :
    Module(
        name = "NoRender",
        description = "Removes visual clutter",
        category = Category.RENDER,
    ) {
    private val page = enum("Page", listOf(OVERLAYS, HUD, WORLD, ENTITIES, PARTICLES), 0, "Which group of settings to show")

    val hurtCam = on(OVERLAYS, "Hurt Cam", "Disable the damage camera shake", true)
    val bobbing = on(OVERLAYS, "Bobbing", "Disable view bobbing", false)
    val fire = on(OVERLAYS, "Fire", "Hide the burning screen overlay", true)
    val water = on(OVERLAYS, "Water", "Hide the underwater overlay and water fog", false)
    val blockOverlay = on(OVERLAYS, "Block Overlay", "Hide the overlay when inside a block", true)
    val portal = on(OVERLAYS, "Portal", "Hide the nether portal overlay", true)
    val nausea = on(OVERLAYS, "Nausea", "Hide the nausea distortion", true)
    val vignette = on(OVERLAYS, "Vignette", "Hide the screen vignette", false)
    val pumpkin = on(OVERLAYS, "Pumpkin", "Hide the carved pumpkin mask", true)
    val powderSnow = on(OVERLAYS, "Powder Snow", "Hide the freezing frost overlay", true)
    val spyglass = on(OVERLAYS, "Spyglass", "Hide the dark ring around the spyglass view", false)
    val totemAnim = on(OVERLAYS, "Totem", "Disable the totem animation", false)

    val bossBars = on(HUD, "Boss Bars", "Hide boss health bars", false)
    val scoreboard = on(HUD, "Scoreboard", "Hide the sidebar scoreboard", false)
    val potionIcons = on(HUD, "Potion Icons", "Hide the effect icons in the top right", false)
    val actionBar = on(HUD, "Action Bar", "Hide the text above the hotbar", false)
    val titles = on(HUD, "Titles", "Hide titles and subtitles", false)
    val toasts = on(HUD, "Toasts", "Hide advancement, recipe and tutorial pop-ups", true)

    val weather = on(WORLD, "Weather", "Hide rain and snow", true)
    val fog = on(WORLD, "Fog", "Remove distance fog", false)
    val blindness = on(WORLD, "Blindness", "Remove blindness fog", true)
    val darkness = on(WORLD, "Darkness", "Remove darkness fog and dimming", true)
    val beaconBeams = on(WORLD, "Beacon Beams", "Hide beacon beams", false)
    val signText = on(WORLD, "Sign Text", "Hide the writing on signs", false)
    val spawnerMobs = on(WORLD, "Spawner Mobs", "Hide the spinning mob inside spawners", false)
    val enchantBook = on(WORLD, "Enchant Book", "Hide the book above enchanting tables", false)

    val entities = on(ENTITIES, "Entities", "Hide every entity that is not a player", false)
    val items = on(ENTITIES, "Items", "Hide dropped items", false)
    val xpOrbs = on(ENTITIES, "XP Orbs", "Hide experience orbs", false)
    val fallingBlocks = on(ENTITIES, "Falling Blocks", "Hide falling sand, gravel and anvils", false)
    val armorStands = on(ENTITIES, "Armor Stands", "Hide armor stands", false)
    val itemFrames = on(ENTITIES, "Item Frames", "Hide item frames and what they hold", false)
    val projectiles = on(ENTITIES, "Projectiles", "Hide arrows, tridents, pearls and snowballs in flight", false)
    val rockets = on(ENTITIES, "Rockets", "Hide firework rockets in flight", false)
    val corpses = on(ENTITIES, "Corpses", "Hide mobs and players while they play their death animation", false)
    val armor = on(ENTITIES, "Armor", "Hide armor worn by entities", false)
    val bouncePose =
        on(ENTITIES, "Bounce Pose", "Draw other players who are elytra-bouncing gliding through each hop, not standing up to jump", true)

    val particles = on(PARTICLES, "Particles", "Hide all particles", true)
    val explosions = on(PARTICLES, "Explosions", "Hide explosion clouds", true).visibleWhen { page.current == PARTICLES && !particles.value }
    val blockBreak = on(PARTICLES, "Block Break", "Hide block cracking and breaking debris", false).visibleWhen { page.current == PARTICLES && !particles.value }
    val totemPops = on(PARTICLES, "Totem Pops", "Hide the green and yellow totem burst", false).visibleWhen { page.current == PARTICLES && !particles.value }
    val fireworks = on(PARTICLES, "Firework Sparks", "Hide firework explosions and sparks", false).visibleWhen { page.current == PARTICLES && !particles.value }
    val effects = on(PARTICLES, "Potion Effects", "Hide potion swirls around entities", true).visibleWhen { page.current == PARTICLES && !particles.value }
    val crits = on(PARTICLES, "Crits", "Hide critical and enchanted hit sparks", false).visibleWhen { page.current == PARTICLES && !particles.value }
    val campfire = on(PARTICLES, "Campfire Smoke", "Hide campfire smoke columns", false).visibleWhen { page.current == PARTICLES && !particles.value }
    val portalParticles = on(PARTICLES, "Portal Particles", "Hide the purple portal and ender particles", false).visibleWhen { page.current == PARTICLES && !particles.value }

    companion object {
        @JvmStatic
        var instance: NoRender? = null
            private set

        private const val OVERLAYS = "Overlays"
        private const val HUD = "HUD"
        private const val WORLD = "World"
        private const val ENTITIES = "Entities"
        private const val PARTICLES = "Particles"
    }

    override fun onRegister() {
        instance = this
        dev.delicate.render.BounceSmoothing.othersEnabled = { on(bouncePose) }
    }

    fun on(setting: BooleanSetting): Boolean = enabled && setting.value

    private fun on(
        group: String,
        name: String,
        description: String,
        default: Boolean,
    ): BooleanSetting = bool(name, description, default).visibleWhen { page.current == group }

    /** Whether [entity] should not be drawn this frame. The local player always is. */
    fun hides(entity: Entity): Boolean {
        if (!enabled || entity === Minecraft.getInstance().player) return false
        if (entities.value && entity !is Player) return true
        return when (entity) {
            is ItemEntity -> items.value
            is ExperienceOrb -> xpOrbs.value
            is FallingBlockEntity -> fallingBlocks.value
            is ArmorStand -> armorStands.value
            is ItemFrame -> itemFrames.value
            is FireworkRocketEntity -> rockets.value
            is Projectile -> projectiles.value
            is LivingEntity -> corpses.value && entity.isDeadOrDying
            else -> false
        }
    }

    /** Whether [particle] should be thrown away before it is added. */
    fun hides(particle: Particle): Boolean {
        if (!enabled) return false
        if (particles.value) return true
        return when (particle) {
            is HugeExplosionParticle, is HugeExplosionSeedParticle, is ExplodeParticle -> explosions.value
            is TerrainParticle -> blockBreak.value
            is TotemParticle -> totemPops.value
            is SpellParticle -> effects.value
            is CritParticle -> crits.value
            is CampfireSmokeParticle -> campfire.value
            is PortalParticle -> portalParticles.value
            else -> fireworks.value && particle.javaClass.enclosingClass == FireworkParticles::class.java
        }
    }
}
