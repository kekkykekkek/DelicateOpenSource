package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.RenderPhase
import dev.delicate.render.effect.GlowCubes
import dev.delicate.render.effect.GlowSprites
import dev.delicate.util.SkyboxImages
import dev.delicate.util.input.Keys
import net.minecraft.util.ARGB
import org.joml.Quaternionf
import org.joml.Vector3f
import org.joml.Vector3fc
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Paints the world's own colours, or a sky of its own, and hangs light in the air around you. */
class Skybox :
    Module(
        name = "Skybox",
        description = "Recolours the sky, the horizon, the fog and the clouds, or paints a sky of its own",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_SKY, PAGE_AMBIENCE, PAGE_WORLD)

    val sky = bool("Sky", "Recolour the sky itself", true).on(page, PAGE_SKY) { !painted() }
    val skyColor = color("Sky Color", default = ModColor(120, 60, 200, 255)).on(page, PAGE_SKY) { sky.value && !painted() }

    val skyboxType =
        enum(
            "Skybox",
            SKYBOXES,
            0,
            "Leave the dimension's own sky, or wear another one. End works anywhere and " +
                "is the only one that brings its own texture; None leaves a void; " +
                "Synthwave is a painted retro sky; Gradient blends three colours with stars and aurora; " +
                "Nebula is glowing gas over stars; Image wraps a PNG from config/delicate/skybox around you",
        ).on(page, PAGE_SKY)

    val gradientTop = color("Top", "The colour overhead", ModColor(10, 14, 48, 255)).on(page, PAGE_SKY) { gradient() }
    val gradientHorizon = color("Horizon Tint", "The colour where the sky meets the ground", ModColor(58, 96, 210, 255)).on(page, PAGE_SKY) { gradient() }
    val gradientBottom = color("Bottom", "The colour below the horizon", ModColor(6, 8, 26, 255)).on(page, PAGE_SKY) { gradient() }
    val gradientStars = float("Starfield", "How many stars twinkle, and how bright", 0.6f, 0f, 1f).on(page, PAGE_SKY) { gradient() }
    val gradientAurora = float("Aurora", "Curtains of light drifting above the horizon", 0.5f, 0f, 1f).on(page, PAGE_SKY) { gradient() }

    val synthwaveSun = float("Sun", "How bright the striped sun burns", 1f, 0f, 2.5f).on(page, PAGE_SKY) { synthwave() }
    val synthwaveGlow = float("Horizon Glow", "How strong the neon horizon line is", 0.55f, 0f, 1.5f).on(page, PAGE_SKY) { synthwave() }
    val skyBrightness =
        float("Brightness", "Overall exposure of the sky", 1.6f, 0.4f, 4f).on(page, PAGE_SKY) { synthwave() || gradient() }
    val skySpeed =
        float("Speed", "How fast the sky moves: the grid and sun bars, or the aurora's drift; 0 holds it still", 1f, 0f, 10f)
            .on(page, PAGE_SKY) { synthwave() || gradient() }

    val nebulaStyle = enum("Style", NEBULA_PRESETS.map { it.name }, 0, "Each style is a different sky").on(page, PAGE_SKY) { nebula() }
    val nebulaImage =
        enum("Image", SkyboxImages.names(), 0, "Which PNG in config/delicate/skybox to wear. A 2:1 panorama works best")
            .on(page, PAGE_SKY) { image() }
    val nebulaAnimation =
        enum("Animation", NEBULA_ANIMATIONS, 1, "Still freezes the sky; Warp morphs the gas aggressively").on(page, PAGE_SKY) { nebula() }
    val nebulaSpeed = float("Sky Speed", "How fast the sky animates", 0.25f, 0f, 2f).on(page, PAGE_SKY) { nebula() && nebulaAnimation.value != 0 }
    val nebulaScale = float("Scale", "Nebula detail, or how often the image repeats", 1f, 0.25f, 4f).on(page, PAGE_SKY) { nebula() || image() }
    val nebulaBrightness =
        float("Sky Brightness", "Sky brightness without changing world lighting", 1f, 0.1f, 3f).on(page, PAGE_SKY) { nebula() || image() }
    val hideClouds = bool("Hide Clouds", "Removes the vanilla clouds", false).on(page, PAGE_SKY)
    val overShaders =
        bool("Over Shaders", "With an Iris shader pack on, paint this sky over the pack's own sky and its clouds", true).on(page, PAGE_SKY)

    // ---- Ambience ----
    val worldTint = bool("World Tint", "Bathes the world's light in the ambience colour", true).on(page, PAGE_AMBIENCE)
    val tintStrength = float("Tint Strength", "How far the light leans toward the colour", 0.5f, 0.05f, 1f).on(page, PAGE_AMBIENCE) { worldTint.value }
    val motes = bool("Motes", "Glass cubes or soft orbs of light drifting through the air around you", true).on(page, PAGE_AMBIENCE)
    val moteShape = enum("Mote Shape", listOf(SHAPE_CUBES, SHAPE_ORBS), 0, "Cubes: slowly turning glass with lit edges. Orbs: soft points of light").on(page, PAGE_AMBIENCE) { motes.value }
    val moteCount = int("Mote Count", "How many hang in the air at once", 60, 5, 300).on(page, PAGE_AMBIENCE) { motes.value }
    val moteRange = float("Mote Range", "How far out from you they drift", 14f, 4f, 40f).on(page, PAGE_AMBIENCE) { motes.value }
    val moteSize = float("Mote Size", "How large each one is, in blocks", 0.1f, 0.02f, 0.4f).on(page, PAGE_AMBIENCE) { motes.value }
    val moteSpeed = float("Mote Speed", "How quickly they rise, wander and turn", 1f, 0f, 4f).on(page, PAGE_AMBIENCE) { motes.value }
    val ambienceColorMode =
        enum("Ambience Color", listOf(COLOR_SKY, COLOR_CUSTOM), 0, "Sky takes the gradient's horizon when Gradient is on")
            .on(page, PAGE_AMBIENCE) { motes.value || worldTint.value }
    val ambienceColor =
        color("Ambience Tint", default = ModColor(90, 150, 255, 220))
            .on(page, PAGE_AMBIENCE) { (motes.value || worldTint.value) && ambienceColorMode.current == COLOR_CUSTOM }
    val matchFog =
        bool("Match Fog", "With Gradient on, the distance fog takes its horizon colour so the world fades into the sky", true)
            .on(page, PAGE_AMBIENCE)

    // ---- World ----
    val horizon = bool("Horizon", "Recolour sunrise and sunset", false).on(page, PAGE_WORLD)
    val horizonColor = color("Horizon Color", default = ModColor(255, 120, 40, 255)).on(page, PAGE_WORLD) { horizon.value }

    val stars =
        enum(
            "Stars",
            STAR_MODES,
            0,
            "Daylight normally fades the stars out entirely. Always keeps them lit through it",
        ).on(page, PAGE_WORLD)
    val starStrength =
        float("Star Strength", "How bright the forced stars burn", 0.6f, 0.05f, 1f)
            .on(page, PAGE_WORLD) { stars.value == STARS_ALWAYS }

    val fog = bool("Fog", "Recolour the distance fog", false).on(page, PAGE_WORLD)
    val fogColor = color("Fog Color", default = ModColor(60, 30, 120, 255)).on(page, PAGE_WORLD) { fog.value }

    val clouds = bool("Clouds", "Recolour the clouds", false).on(page, PAGE_WORLD)
    val cloudColor = color("Cloud Color", default = ModColor(255, 255, 255, 255)).on(page, PAGE_WORLD) { clouds.value }

    val darkDisc =
        bool(
            "Void Disc",
            "Keep the dark disc vanilla draws under the world. Off lets the sky colour run all the way down",
            true,
        ).on(page, PAGE_WORLD)

    private val sprites = GlowSprites()
    private val cubes = GlowCubes()
    private val spin = Quaternionf()
    private val field = MoteField()

    private var lastImageScan = 0L

    override fun onEnable() {
        field.clear()
        refreshImages()
        onEvent<TickEvent> { event ->
            if (image() && System.currentTimeMillis() - lastImageScan > IMAGE_SCAN_MS) refreshImages()
            val player = event.mc.player ?: return@onEvent
            if (!motes.value) {
                field.clear()
                return@onEvent
            }
            field.step(player.x, player.y, player.z, moteCount.value, moteRange.value.toDouble(), moteSpeed.value.toDouble())
        }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !motes.value || field.isEmpty) return@onEvent
            val cubeShape = moteShape.current == SHAPE_CUBES
            if (!(if (cubeShape) GlowCubes.available else GlowSprites.available)) return@onEvent
            val camera = event.ctx.gameRenderer().mainCamera.position()
            val partial = mc.deltaTracker.getGameTimeDeltaPartialTick(false).toDouble()
            if (cubeShape) cubes.reset(camera.x, camera.y, camera.z) else sprites.reset(camera.x, camera.y, camera.z)
            val tint = ambienceTint()
            field.forEach(partial) { i, x, y, z, light, shade ->
                val alpha = (tint.a * light).toInt().coerceIn(0, 255)
                if (alpha <= 1) return@forEach
                val argb = (alpha shl 24) or shadeOf(tint, shade)
                val size = moteSize.value * (0.7f + 0.6f * shade)
                if (cubeShape) {
                    field.spin(i, partial, moteSpeed.value, spin)
                    cubes.cube(x, y, z, size, spin, argb)
                } else {
                    sprites.add(x, y, z, size, argb)
                }
            }
            if (cubeShape) {
                cubes.submit(event.ctx.commandQueue(), event.ctx.matrices(), additive = true)
            } else {
                sprites.submit(event.ctx.commandQueue(), event.ctx.matrices(), true)
            }
        }
    }

    /**
     * Leans one of the world's light colours toward the ambience colour, keeping its strength. 1.21.11 has no
     * LightmapRenderState: the lightmap mixin passes each colour it puts in the lightmap UBO (sky light colour, the
     * end-flash/ambient vector) through this, and uses what comes back. Off, the colour comes back as it went in.
     */
    fun tintLight(light: Vector3fc): Vector3fc {
        if (!worldTint.value) return light
        return leaned(light, ambienceTint(), tintStrength.value)
    }

    /** [tintLight] for a packed RGB24 colour, as 1.21.11 reads the sky light colour attribute. */
    fun tintLight(rgb: Int): Int {
        if (!worldTint.value) return rgb
        val leaned = leaned(ARGB.vector3fFromRGB24(rgb), ambienceTint(), tintStrength.value)
        return ARGB.colorFromFloat(1f, leaned.x().coerceIn(0f, 1f), leaned.y().coerceIn(0f, 1f), leaned.z().coerceIn(0f, 1f)) and 0xFFFFFF
    }

    private fun leaned(
        light: Vector3fc,
        tint: ModColor,
        amount: Float,
    ): Vector3f {
        // The tint scaled so its brightest channel matches the light's own.
        val scale = maxOf(light.x(), light.y(), light.z()) / (maxOf(tint.r, tint.g, tint.b, 1) / 255f)
        return Vector3f(
            light.x() + (tint.r / 255f * scale - light.x()) * amount,
            light.y() + (tint.g / 255f * scale - light.y()) * amount,
            light.z() + (tint.b / 255f * scale - light.z()) * amount,
        )
    }

    override fun onDisable() {
        field.clear()
        SkyboxImages.release()
    }

    private fun refreshImages() {
        lastImageScan = System.currentTimeMillis()
        nebulaImage.replaceValues(SkyboxImages.names())
    }

    /** ARGB the sky disc should be drawn in, or null to leave the dimension's own. */
    fun skyArgb(): Int? = if (!sky.value || painted()) null else skyColor.value.argb

    fun horizonArgb(): Int? = if (!horizon.value) null else horizonColor.value.argb

    fun fogArgb(): Int? = when {
        fog.value -> fogColor.value.argb
        gradient() && matchFog.value -> gradientHorizon.value.argb
        else -> null
    }

    fun cloudArgb(): Int? = if (!clouds.value) null else cloudColor.value.argb

    /** Star brightness to force, or null to leave the sky's own. */
    fun starOverride(): Float? = when (stars.value) {
        STARS_ALWAYS -> starStrength.value
        STARS_NEVER -> 0f
        else -> null
    }

    /** Which skybox to wear, as an index into [SKYBOXES], or null for the dimension's own. */
    fun skyboxOverride(): Int? = if (skyboxType.value == SKYBOX_DEFAULT) null else skyboxType.value

    fun synthwave(): Boolean = skyboxType.value == SKYBOX_SYNTHWAVE

    fun gradient(): Boolean = skyboxType.value == SKYBOX_GRADIENT

    fun nebula(): Boolean = skyboxType.value == SKYBOX_NEBULA

    fun image(): Boolean = skyboxType.value == SKYBOX_IMAGE

    /** A sky drawn by our own shader, which takes no recolouring. */
    private fun painted(): Boolean = synthwave() || gradient() || nebula() || image()

    fun nebulaActive(): Boolean = enabled && (nebula() || image())

    fun imageActive(): Boolean = enabled && image()

    fun nebulaPreset(): NebulaPreset = NEBULA_PRESETS[nebulaStyle.value.coerceIn(0, NEBULA_PRESETS.size - 1)]

    fun cloudsHidden(): Boolean = enabled && hideClouds.value

    /** Whether this sky is laid over a shader pack's sky; see ShaderCompat. */
    fun paintsOverShaders(): Boolean = enabled && overShaders.value

    /** True while the Synthwave sky is showing: the module is on and it is the chosen skybox. */
    fun synthwaveActive(): Boolean = enabled && synthwave()

    /** True while the Gradient sky is showing. */
    fun gradientActive(): Boolean = enabled && gradient()

    private fun ambienceTint(): ModColor = if (ambienceColorMode.current == COLOR_CUSTOM || !gradient()) {
        ambienceColor.value
    } else {
        gradientHorizon.value.let { ModColor(it.r, it.g, it.b, ambienceColor.value.a) }
    }

    /** The tint lifted toward white by [shade], so the field is not one flat colour. */
    private fun shadeOf(
        tint: ModColor,
        shade: Float,
    ): Int {
        val lift = 0.05f + 0.3f * shade
        val r = (tint.r + (255 - tint.r) * lift).toInt()
        val g = (tint.g + (255 - tint.g) * lift).toInt()
        val b = (tint.b + (255 - tint.b) * lift).toInt()
        return (r shl 16) or (g shl 8) or b
    }

    /** Points of light around the player: they fade in, rise and wander, fade out, and are born again elsewhere. */
    private class MoteField {
        private var count = 0
        private var x = DoubleArray(0)
        private var y = DoubleArray(0)
        private var z = DoubleArray(0)
        private var lastX = DoubleArray(0)
        private var lastY = DoubleArray(0)
        private var lastZ = DoubleArray(0)
        private var rise = DoubleArray(0)
        private var phase = DoubleArray(0)
        private var age = IntArray(0)
        private var life = IntArray(0)
        private val random = Random(System.nanoTime())

        val isEmpty: Boolean get() = count == 0

        fun clear() {
            count = 0
        }

        fun step(
            px: Double,
            py: Double,
            pz: Double,
            wanted: Int,
            range: Double,
            speed: Double,
        ) {
            resize(wanted)
            if (count < wanted) {
                for (i in count until wanted) spawn(i, px, py, pz, range, scatter = true)
                count = wanted
            }
            count = wanted
            for (i in 0 until count) {
                lastX[i] = x[i]
                lastY[i] = y[i]
                lastZ[i] = z[i]
                val t = age[i] * 0.05 + phase[i]
                x[i] += sin(t) * WANDER * speed
                z[i] += sin(t * 0.73 + 1.7) * WANDER * speed
                y[i] += rise[i] * speed
                age[i]++
                val dx = x[i] - px
                val dz = z[i] - pz
                if (age[i] >= life[i] || dx * dx + dz * dz > range * range * 1.7 || y[i] - py > range) spawn(i, px, py, pz, range, scatter = false)
            }
        }

        fun forEach(
            partial: Double,
            draw: (Int, Double, Double, Double, Float, Float) -> Unit,
        ) {
            for (i in 0 until count) {
                val fadeIn = (age[i] / FADE_TICKS).coerceAtMost(1f)
                val fadeOut = ((life[i] - age[i]) / FADE_TICKS).coerceIn(0f, 1f)
                val twinkle = 0.75f + 0.25f * sin(age[i] * 0.21 + phase[i] * 3.0).toFloat()
                val shade = ((phase[i] / (2 * PI)) % 1.0).toFloat()
                draw(
                    i,
                    lastX[i] + (x[i] - lastX[i]) * partial,
                    lastY[i] + (y[i] - lastY[i]) * partial,
                    lastZ[i] + (z[i] - lastZ[i]) * partial,
                    fadeIn * fadeOut * twinkle,
                    shade,
                )
            }
        }

        /** Mote [i]'s turn about its own axis, into [out]. */
        fun spin(
            i: Int,
            partial: Double,
            speed: Float,
            out: Quaternionf,
        ) {
            val p = phase[i]
            val angle = ((age[i] + partial) * TURN * speed + p).toFloat()
            out.rotationAxis(angle, sin(p * 1.7).toFloat(), (0.6 + 0.4 * cos(p * 2.3)).toFloat(), sin(p * 3.1 + 1.0).toFloat())
        }

        private fun spawn(
            i: Int,
            px: Double,
            py: Double,
            pz: Double,
            range: Double,
            scatter: Boolean,
        ) {
            x[i] = px + (random.nextDouble() * 2 - 1) * range
            z[i] = pz + (random.nextDouble() * 2 - 1) * range
            y[i] = py - 1.5 + random.nextDouble() * range * 0.6
            lastX[i] = x[i]
            lastY[i] = y[i]
            lastZ[i] = z[i]
            rise[i] = 0.004 + random.nextDouble() * 0.012
            phase[i] = random.nextDouble() * 2 * PI
            life[i] = 140 + random.nextInt(220)
            // The first field is spread through its lives, so it does not all fade in at once.
            age[i] = if (scatter) random.nextInt(life[i]) else 0
        }

        private fun resize(wanted: Int) {
            if (x.size >= wanted) return
            x = x.copyOf(wanted)
            y = y.copyOf(wanted)
            z = z.copyOf(wanted)
            lastX = lastX.copyOf(wanted)
            lastY = lastY.copyOf(wanted)
            lastZ = lastZ.copyOf(wanted)
            rise = rise.copyOf(wanted)
            phase = phase.copyOf(wanted)
            age = age.copyOf(wanted)
            life = life.copyOf(wanted)
        }

        private companion object {
            const val WANDER = 0.012
            const val FADE_TICKS = 30f

            /** Radians a mote turns per tick at speed 1. */
            const val TURN = 0.035
        }
    }

    class NebulaPreset(
        val name: String,
        val r: Float,
        val g: Float,
        val b: Float,
        val backgroundR: Float,
        val backgroundG: Float,
        val backgroundB: Float,
        val pattern: Int,
        val stars: Float,
    )

    private companion object {
        val NEBULA_PRESETS =
            listOf(
                NebulaPreset("Nebula", 0.051f, 0.651f, 0.902f, 0.010f, 0.025f, 0.060f, 0, 1.00f),
                NebulaPreset("Abyss", 0.250f, 0.620f, 1.000f, 0.004f, 0.020f, 0.070f, 1, 1.20f),
                NebulaPreset("Blossom", 1.000f, 0.720f, 0.870f, 0.100f, 0.045f, 0.075f, 2, 0.30f),
                NebulaPreset("Toxic", 0.000f, 1.000f, 0.550f, 0.000f, 0.045f, 0.028f, 3, 0.80f),
                NebulaPreset("Inferno", 1.000f, 0.420f, 0.100f, 0.060f, 0.012f, 0.003f, 4, 0.40f),
                NebulaPreset("Violet", 0.660f, 0.380f, 1.000f, 0.030f, 0.012f, 0.065f, 5, 1.00f),
                NebulaPreset("Gilded", 1.000f, 0.760f, 0.280f, 0.050f, 0.028f, 0.005f, 6, 0.60f),
                NebulaPreset("Frost", 0.780f, 0.900f, 1.000f, 0.020f, 0.050f, 0.090f, 7, 1.30f),
                NebulaPreset("Void", 0.450f, 0.200f, 0.680f, 0.006f, 0.003f, 0.014f, 8, 1.50f),
            )
        val NEBULA_ANIMATIONS = listOf("Still", "Drift", "Spin", "Pulse", "Warp")
        const val IMAGE_SCAN_MS = 2000L

        const val PAGE_SKY = "Sky"
        const val PAGE_AMBIENCE = "Ambience"
        const val PAGE_WORLD = "World"

        val SKYBOXES = listOf("Default", "Overworld", "End", "None", "Synthwave", "Gradient", "Nebula", "Image")
        const val SKYBOX_DEFAULT = 0
        const val SKYBOX_SYNTHWAVE = 4
        const val SKYBOX_GRADIENT = 5
        const val SKYBOX_NEBULA = 6
        const val SKYBOX_IMAGE = 7

        const val SHAPE_CUBES = "Cubes"
        const val SHAPE_ORBS = "Orbs"

        const val COLOR_SKY = "Sky"
        const val COLOR_CUSTOM = "Custom"

        val STAR_MODES = listOf("Default", "Always", "Never")
        const val STARS_ALWAYS = 1
        const val STARS_NEVER = 2
    }
}
