package dev.delicate.gui.font

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.font.GlyphBitmap
import com.mojang.blaze3d.font.GlyphInfo
import com.mojang.blaze3d.font.GlyphProvider
import com.mojang.blaze3d.font.TrueTypeGlyphProvider
import com.mojang.blaze3d.font.UnbakedGlyph
import com.mojang.serialization.JsonOps
import dev.delicate.DelicateMod
import dev.delicate.config.GlobalSettings
import dev.delicate.mixin.accessor.FontManagerAccessor
import dev.delicate.mixin.accessor.FontSetAccessor
import dev.delicate.mixin.accessor.MinecraftClientAccessor
import it.unimi.dsi.fastutil.ints.IntSet
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.font.FontManager
import net.minecraft.client.gui.font.FontOption
import net.minecraft.client.gui.font.FontSet
import net.minecraft.client.gui.font.GlyphStitcher
import net.minecraft.client.gui.font.glyphs.BakedGlyph
import net.minecraft.client.gui.font.providers.TrueTypeGlyphProviderDefinition
import net.minecraft.network.chat.FontDescription
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier
import net.minecraft.util.FormattedCharSequence
import org.joml.Matrix3x2fc
import java.util.EnumSet
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Keeps Delicate's TrueType fonts rasterised at the size they are shown at. */
object SharpFonts {
    private const val NAMESPACE = "delicate"

    /** Fonts drawn at Minecraft's own GUI scale. */
    private val BASE = listOf("google_sans", "jetbrains", "google_sans_display", "icons")

    /** Fonts the ClickGUI uses, each made as a copy of the base font of the same name. */
    private val GUI = listOf("google_sans", "jetbrains", "icons")

    const val GUI_SUFFIX = "_gui"

    /** Past this a glyph page holds too few letters to be worth it, and nobody plays at more than 8 pixels per unit. */
    private const val MAX_OVERSAMPLE = 8f

    /** How long the ClickGUI's Scale must hold still before its fonts follow it, in client ticks. */
    private const val GUI_SETTLE_TICKS = 3

    /** Copies for scaled text are named by their size in quarters: `google_sans_s8` is drawn at twice the GUI scale. */
    private const val SCALED_SUFFIX = "_s"

    /** Text drawn within this share of its natural size reads from the plain font. */
    private const val SCALE_TOLERANCE = 0.15f

    /** A title is drawn at four times the GUI scale; past this the copy's letters would not fit a glyph page. */
    private const val MAX_SCALED_OVERSAMPLE = 24f

    private fun id(path: String) = Identifier.fromNamespaceAndPath(NAMESPACE, path)

    private class Built(
        val oversample: Float,
        val shadow: Float,
    )

    /** What each font set was last built at, so a refresh only touches what changed. */
    private val built = HashMap<Identifier, Built>()

    /** The providers this class made for each set, so they can be closed when replaced. */
    private val owned = HashMap<Identifier, List<GlyphProvider>>()

    /**
     * Pixels per unit of the ClickGUI's own layout, relative to Minecraft's GUI scale: its Scale setting. Set by the
     * ClickGUI while it draws.
     */
    @Volatile
    var guiDensity = 1f

    private var pendingGuiDensity = 1f
    private var guiDensitySince = 0

    /** The density the ClickGUI's fonts are made at: [guiDensity] once it has held still for a moment. */
    private var appliedGuiDensity = 1f

    /** Bumped on every rebuild; anything that caches text widths drops them when it changes. */
    var generation = 0
        private set

    /** True while the world is extracted and drawn, so signs, name tags and text displays keep Minecraft's font. */
    @JvmStatic
    var worldPass = false

    /** What Minecraft's default font is read as everywhere but the world, or null to leave it as it is. */
    private var defaultTarget: FontDescription? = null

    /** Which scaled copies exist, by base font, in quarters of the GUI scale; rebuilt with the base fonts. */
    private val scaledMade = HashMap<String, MutableSet<Int>>()
    private val scaledDescriptions = HashMap<Identifier, FontDescription>()
    private val scaledFailed = HashSet<Identifier>()

    /** Styles already moved onto a scaled copy, per size; text under a scale reuses the same few styles each frame. */
    private val scaledStyles = HashMap<Int, IdentityHashMap<Style, Style>>()

    /** Generation of the fonts chat was last wrapped with. */
    private var chatWrappedFor = -1

    private val mc: Minecraft get() = DelicateMod.mc

    /** Screen pixels per GUI unit: Minecraft's GUI scale. */
    private fun hudOversample(): Float {
        val scale = runCatching { mc.window.guiScale }.getOrDefault(0)
        return scale.coerceAtLeast(1).toFloat().coerceAtMost(MAX_OVERSAMPLE)
    }

    private fun guiOversample(density: Float): Float {
        // Two places is finer than any difference a screen pixel can show.
        val raw = hudOversample() * density
        return ((raw * 100f).roundToInt() / 100f).coerceIn(1f, MAX_OVERSAMPLE)
    }

    /** How far the shadow sits from its letter, in the font's own units: one screen pixel, or vanilla's one unit. */
    private fun shadowFor(oversample: Float): Float = if (GlobalSettings.textShadow == GlobalSettings.TextShadow.CLASSIC) 1f else 1f / oversample

    /** Called once a resource reload has rebuilt every font from its JSON. */
    fun onFontsReloaded(manager: FontManager) {
        built.clear()
        owned.clear()
        scaledFailed.clear()
        scaledStyles.clear()
        rebuild(manager)
        updateDefault()
    }

    /** Rebuilds whatever no longer matches the screen. Cheap when nothing changed. */
    fun refresh() {
        val manager = fontManager() ?: return
        rebuild(manager)
    }

    /** Per client tick: lets the ClickGUI's fonts follow its Scale once a drag of it settles. */
    fun tick() {
        val wanted = guiDensity
        if (abs(wanted - pendingGuiDensity) > 0.001f) {
            pendingGuiDensity = wanted
            guiDensitySince = 0
        } else if (guiDensitySince < GUI_SETTLE_TICKS) {
            guiDensitySince++
        }
        if (guiDensitySince >= GUI_SETTLE_TICKS) appliedGuiDensity = pendingGuiDensity
        refresh()
        updateDefault()
    }

    // ---- Minecraft's own text ----

    /**
     * The font to use for [font]: Delicate's in place of Minecraft's default while Font Everywhere is on, outside the
     * world. Called for every letter, so it stays cheap.
     */
    @JvmStatic
    fun resolve(font: FontDescription): FontDescription {
        val target = defaultTarget ?: return font
        if (worldPass) return font
        return if (font === FontDescription.DEFAULT || font == FontDescription.DEFAULT) target else font
    }

    /** Follows the settings: which font Minecraft's own text is read from now, if not its own. */
    private fun updateDefault() {
        val wanted =
            when {
                !GlobalSettings.fontEverywhere -> null

                // A player who forces the Unicode font wants its glyphs, so it is left alone.
                runCatching { mc.options.forceUnicodeFont().get() }.getOrDefault(false) -> null

                else -> Fonts.base()
            }?.takeIf { exists(it) }
        val wrapped = generation
        if (wanted != defaultTarget) {
            defaultTarget = wanted
            Fonts.invalidate()
            chatWrappedFor = -1
        }
        // Chat wraps its lines by width when they arrive; a new font means wrapping them again.
        if (chatWrappedFor != wrapped) {
            chatWrappedFor = wrapped
            val _ = runCatching { mc.gui.hud.chat.rescaleChat() }
        }
    }

    private fun exists(font: FontDescription): Boolean {
        val resource = font as? FontDescription.Resource ?: return false
        val manager = fontManager() ?: return false
        return (manager as FontManagerAccessor).delicateFontSets().containsKey(resource.id())
    }

    private fun fontManager(): FontManager? = runCatching { (mc as MinecraftClientAccessor).delicateFontManager() }.getOrNull()

    // ---- scaled text ----

    /**
     * [text] laid out under [pose]: when drawn noticeably larger or smaller than the GUI, each run moves to a copy of
     * its font made at that size.
     */
    @JvmStatic
    fun forPose(
        pose: Matrix3x2fc,
        text: FormattedCharSequence,
    ): FormattedCharSequence {
        val scale = sqrt(pose.m00() * pose.m00() + pose.m01() * pose.m01())
        if (abs(scale - 1f) <= SCALE_TOLERANCE || !scale.isFinite()) return text
        val quarters = (scale * 4f).roundToInt().coerceIn(1, 32)
        if (quarters == 4) return text
        return FormattedCharSequence { sink -> text.accept { index, style, codepoint -> sink.accept(index, scaledStyle(style, quarters), codepoint) } }
    }

    private fun scaledStyle(
        style: Style,
        quarters: Int,
    ): Style {
        val cache = scaledStyles.getOrPut(quarters) { IdentityHashMap() }
        cache[style]?.let { return it }
        val font = resolve(style.font) as? FontDescription.Resource
        val name = font?.id()?.takeIf { it.namespace == NAMESPACE && it.path in BASE }?.path
        val moved = name?.let { scaledFont(it, quarters) }?.let { style.withFont(it) } ?: style
        if (cache.size > 512) cache.clear()
        cache[style] = moved
        return moved
    }

    /** The copy of base font [name] made for text drawn at [quarters] quarters of the GUI scale, made now if need be. */
    private fun scaledFont(
        name: String,
        quarters: Int,
    ): FontDescription? {
        val target = scaledId(name, quarters)
        scaledDescriptions[target]?.let { return it }
        if (target in scaledFailed) return null
        val manager = fontManager() ?: return null
        // A new set takes nothing from text already queued, so it can be made mid-frame.
        sync(manager, id(name), target, scaledOversample(quarters), advancesFrom = id(name))
        if (!(manager as FontManagerAccessor).delicateFontSets().containsKey(target)) {
            scaledFailed.add(target)
            return null
        }
        scaledMade.getOrPut(name) { HashSet() }.add(quarters)
        return FontDescription.Resource(target).also { scaledDescriptions[target] = it }
    }

    private fun scaledId(
        name: String,
        quarters: Int,
    ) = id("$name$SCALED_SUFFIX$quarters")

    private fun scaledOversample(quarters: Int): Float {
        val raw = hudOversample() * quarters / 4f
        return ((raw * 100f).roundToInt() / 100f).coerceIn(1f, MAX_SCALED_OVERSAMPLE)
    }

    private fun rebuild(manager: FontManager) {
        val sets = (manager as FontManagerAccessor).delicateFontSets()
        if (sets.isEmpty()) return
        var changed = false

        for (name in BASE) {
            val oversample = hudOversample()
            if (sync(manager, id(name), id(name), oversample)) changed = true
        }
        for (name in GUI) {
            val oversample = guiOversample(appliedGuiDensity)
            if (sync(manager, id(name), id(name + GUI_SUFFIX), oversample)) changed = true
        }
        for ((name, sizes) in scaledMade) {
            for (quarters in sizes) {
                if (sync(manager, id(name), scaledId(name, quarters), scaledOversample(quarters), advancesFrom = id(name))) changed = true
            }
        }

        if (changed) {
            generation++
            Fonts.invalidate()
        }
    }

    /**
     * Makes [target] the font described by [source]'s JSON at [oversample], creating the set if needed. True when
     * anything was rebuilt.
     */
    private fun sync(
        manager: FontManager,
        source: Identifier,
        target: Identifier,
        oversample: Float,
        advancesFrom: Identifier? = null,
    ): Boolean {
        val shadow = shadowFor(oversample)
        val last = built[target]
        val accessor = manager as FontManagerAccessor
        val sets = accessor.delicateFontSets()
        val existing = sets[target]
        if (existing != null && last != null && last.oversample == oversample && last.shadow == shadow) return false

        val sourceSet = sets[source] ?: return false
        val definition = definition(source) ?: return false
        val defaults = sets[Minecraft.DEFAULT_FONT]?.let { set -> (set as FontSetAccessor).delicateAllProviders().map { it.provider() }.toSet() } ?: emptySet()

        // A scaled copy spaces its letters exactly as the plain font does, so text laid out with one lines up drawn
        // with the other.
        val reference =
            advancesFrom?.let { sets[it] }?.let { set -> (set as FontSetAccessor).delicateAllProviders().map { it.provider() }.firstOrNull { it is Sharp } }
        val made = ArrayList<GlyphProvider>()
        val replaced = ArrayList<GlyphProvider>()
        val providers =
            (sourceSet as FontSetAccessor).delicateAllProviders().map { conditional ->
                val provider = conditional.provider()
                val ours = provider is Sharp || (provider is TrueTypeGlyphProvider && provider !in defaults)
                if (!ours) return@map conditional
                val fresh = load(definition, oversample)
                if (fresh == null) {
                    made.forEach { it.close() }
                    return false
                }
                val sharp = Sharp(fresh, shadow, reference)
                made.add(sharp)
                replaced.add(provider)
                GlyphProvider.Conditional(sharp, conditional.filter())
            }
        if (made.isEmpty()) return false

        val set =
            existing ?: FontSet(GlyphStitcher(mc.textureManager, target)).also {
                // The manager closes every set it holds on its next reload, ours included.
                @Suppress("UNCHECKED_CAST")
                (sets as MutableMap<Identifier, FontSet>)[target] = it
            }
        set.reload(providers, fontOptions())

        // Nothing reads the old providers now. A ClickGUI copy borrows the base set's providers, which stay open; a
        // base set owned its own.
        val toClose = accessor.delicateProvidersToClose()
        val stale = if (target == source) replaced else owned[target].orEmpty()
        for (old in stale) {
            toClose.remove(old)
            val _ = runCatching { old.close() }
        }
        owned[target] = made
        // Closed by the manager on its next reload, like every provider it made itself.
        toClose.addAll(made)
        built[target] = Built(oversample, shadow)
        DelicateMod.logger.debug("Font {} rasterised at oversample {}", target, oversample)
        return true
    }

    /** The first TrueType provider in a font's JSON, as vanilla would read it. */
    private fun definition(font: Identifier): TrueTypeGlyphProviderDefinition? {
        val path = font.withPath { "font/$it.json" }
        val resource = mc.resourceManager.getResource(path).orElse(null) ?: return null
        return runCatching {
            resource.openAsReader().use { reader ->
                val root = JsonParser.parseReader(reader).asJsonObject
                val ttf = root.getAsJsonArray("providers").map { it.asJsonObject }.firstOrNull { it.get("type")?.asString == "ttf" } ?: return null
                val fields = JsonObject().apply { ttf.entrySet().filter { it.key != "type" }.forEach { (k, v) -> add(k, v) } }
                TrueTypeGlyphProviderDefinition.CODEC.codec().parse(JsonOps.INSTANCE, fields).result().orElse(null)
            }
        }.onFailure { DelicateMod.logger.warn("Could not read font {}: {}", font, it.toString()) }.getOrNull()
    }

    private fun load(
        definition: TrueTypeGlyphProviderDefinition,
        oversample: Float,
    ): GlyphProvider? {
        val sized = TrueTypeGlyphProviderDefinition(definition.location(), definition.size(), oversample, definition.shift(), definition.skip())
        return runCatching { sized.unpack().left().orElseThrow().load(mc.resourceManager) }
            .onFailure { DelicateMod.logger.warn("Could not load font {}: {}", definition.location(), it.toString()) }
            .getOrNull()
    }

    private fun fontOptions(): Set<FontOption> {
        val options = mc.options
        val result = EnumSet.noneOf(FontOption::class.java)
        if (options.forceUnicodeFont().get()) result.add(FontOption.UNIFORM)
        if (options.japaneseGlyphVariants().get()) result.add(FontOption.JAPANESE_VARIANTS)
        return result
    }

    /**
     * A TrueType provider with its own shadow and bold offsets. Vanilla offsets both by a whole GUI unit, a four-pixel
     * ghost at GUI scale 4; this uses one screen pixel.
     */
    private class Sharp(
        private val delegate: GlyphProvider,
        private val offset: Float,
        /** Where a scaled copy takes its advances from: the plain font it copies. */
        private val reference: GlyphProvider? = null,
    ) : GlyphProvider {
        override fun getGlyph(codepoint: Int): UnbakedGlyph? {
            val glyph = delegate.getGlyph(codepoint) ?: return null
            val advance = reference?.getGlyph(codepoint)?.info()?.advance ?: glyph.info().advance
            return Glyph(glyph, offset, advance)
        }

        override fun getSupportedGlyphs(): IntSet = delegate.supportedGlyphs

        override fun close() = delegate.close()
    }

    private class Glyph(
        private val delegate: UnbakedGlyph,
        private val offset: Float,
        private val advance: Float,
    ) : UnbakedGlyph {
        private val info = Info(advance, offset)

        override fun info(): GlyphInfo = info

        override fun bake(stitcher: UnbakedGlyph.Stitcher): BakedGlyph = delegate.bake(
            object : UnbakedGlyph.Stitcher {
                override fun stitch(
                    info: GlyphInfo,
                    glyphBitmap: GlyphBitmap,
                ): BakedGlyph = stitcher.stitch(Info(advance, offset), glyphBitmap)

                override fun getMissing(): BakedGlyph = stitcher.missing
            },
        )
    }

    private class Info(
        private val advance: Float,
        private val offset: Float,
    ) : GlyphInfo {
        override fun getAdvance(): Float = advance

        override fun getBoldOffset(): Float = offset

        override fun getShadowOffset(): Float = offset
    }
}
