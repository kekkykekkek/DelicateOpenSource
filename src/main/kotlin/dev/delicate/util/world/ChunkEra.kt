package dev.delicate.util.world

import net.minecraft.core.SectionPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.chunk.GlobalPalette
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.PalettedContainer
import java.util.IdentityHashMap

/**
 * Dates land by what it holds, as the server sent it. Pure logic over a [Sample]; [ChunkEraScan] reads a chunk into
 * one.
 *
 * - Overworld, 1.12-era: generated before 1.13 and upgraded since. Upgrading only writes below y 0 and turns the old
 *   bedrock at y 0 to 4 into deepslate (`BelowZeroRetrogen`), so above y 4 it has no deepslate, where modern land fades
 *   to stone by y 8. Its biomes are the old ones, except lush caves, dripstone caves and the deep dark.
 * - Nether, pre-1.16: only nether wastes, with no gold ore or ancient debris.
 * - End, pre-1.13: the_end biome past the main island, where newer land has the island biomes.
 * - Newer land by biome: pale garden (1.21.4), sulfur caves (26.2), dappled forest (26.3).
 *
 * Anti-Xray that swaps in random blocks breaks this; one that only hides ores weakens the Nether test.
 */
object ChunkEra {
    // Era codes, kept in NewChunks' files: never renumber.
    const val UNKNOWN = 0
    const val LEGACY = 1
    const val MODERN = 2
    const val PALE = 3
    const val SULFUR = 4
    const val DAPPLED = 5

    const val OVERWORLD = 0
    const val NETHER = 1
    const val END = 2
    const val OTHER = 3

    // Block groups.

    /** The stone that modern land's deepslate fade replaces, with the ores found in it; never the blobs only stone holds. */
    const val STONE = 1 shl 0
    const val DEEPSLATE = 1 shl 1
    const val BEDROCK = 1 shl 2

    /** Carvers fill their caves with it since 1.13; upgrading never writes above y 0. */
    const val CAVE_AIR = 1 shl 3

    /** Generated, and impossible to place in survival. */
    const val NATURAL_ONLY = 1 shl 4

    /** Generated since 1.13 and rarely placed by hand, so it proves newer land only where the deepslate test can't. */
    const val NEWER_BLOCK = 1 shl 5
    const val NETHERRACK = 1 shl 6

    /** In every Nether chunk since 1.16. */
    const val NETHER_116 = 1 shl 7

    // Biome groups.

    /** Overworld biomes since 1.13 that the upgrade never gives old land. */
    const val B_NEWER = 1 shl 0

    /** Cave biomes the upgrade keeps in old land, so they prove nothing. */
    const val B_RETAINED = 1 shl 1
    const val B_PALE = 1 shl 2
    const val B_SULFUR = 1 shl 3
    const val B_DAPPLED = 1 shl 4
    const val B_NETHER_WASTES = 1 shl 5
    const val B_NETHER_116 = 1 shl 6
    const val B_THE_END = 1 shl 7
    const val B_END_ISLANDS = 1 shl 8

    /** Any biome not listed here. */
    const val B_OTHER = 1 shl 9

    /** Stone at y 5 to 7 before missing deepslate counts: with a quarter of it deepslate in modern land, never by chance. */
    const val MIN_GRADIENT_STONE = 48

    /** Deepslate in more than this share of y 5 to 7 (modern land holds about a quarter) is not a stray placed block. */
    const val MAX_LEGACY_DEEPSLATE_SHARE = 0.02

    /** Bedrock at y 0 to 4 that only land never upgraded below y 0 still has. */
    const val MIN_OLD_BEDROCK = 16
    const val MIN_NETHERRACK_SECTIONS = 4

    /** The End's main island: the_end out to 64 chunks from the middle, in old and new land alike. */
    const val END_CENTER_CHUNKS_SQ = 64L * 64L

    private val BLOCKS: Map<String, Int> =
        buildMap {
            fun add(
                group: Int,
                vararg ids: String,
            ) = ids.forEach { put("minecraft:$it", (get("minecraft:$it") ?: 0) or group) }

            // Not granite, diorite or andesite: they only ever replace stone, so counting them would hide the
            // deepslate. Ores come in both.
            add(STONE, "stone", "coal_ore", "iron_ore", "gold_ore", "redstone_ore", "lapis_ore", "diamond_ore", "emerald_ore")
            add(DEEPSLATE, "deepslate", "deepslate_coal_ore", "deepslate_iron_ore", "deepslate_copper_ore", "deepslate_gold_ore")
            add(DEEPSLATE, "deepslate_redstone_ore", "deepslate_lapis_ore", "deepslate_diamond_ore", "deepslate_emerald_ore")
            add(BEDROCK, "bedrock")
            add(CAVE_AIR, "cave_air")
            add(NATURAL_ONLY, "suspicious_sand", "suspicious_gravel", "budding_amethyst")
            add(NEWER_BLOCK, "copper_ore", "deepslate_copper_ore", "glow_lichen", "pointed_dripstone", "dripstone_block")
            add(NEWER_BLOCK, "amethyst_block", "amethyst_cluster", "large_amethyst_bud", "medium_amethyst_bud", "small_amethyst_bud")
            add(NEWER_BLOCK, "seagrass", "tall_seagrass", "kelp", "kelp_plant", "sea_pickle", "powder_snow", "bee_nest")
            add(NEWER_BLOCK, "small_dripleaf", "big_dripleaf", "big_dripleaf_stem", "spore_blossom", "cave_vines", "cave_vines_plant")
            add(NEWER_BLOCK, "hanging_roots", "rooted_dirt", "mangrove_roots", "muddy_mangrove_roots")
            for (coral in listOf("tube", "brain", "bubble", "fire", "horn")) {
                for (dead in listOf("", "dead_")) {
                    add(NEWER_BLOCK, "$dead${coral}_coral_block", "$dead${coral}_coral", "$dead${coral}_coral_fan", "$dead${coral}_coral_wall_fan")
                }
            }
            add(NETHERRACK, "netherrack")
            add(NETHER_116, "nether_gold_ore", "ancient_debris")
        }

    private val BIOMES: Map<String, Int> =
        buildMap {
            fun add(
                group: Int,
                vararg ids: String,
            ) = ids.forEach { put("minecraft:$it", group) }

            add(B_NEWER, "warm_ocean", "lukewarm_ocean", "deep_lukewarm_ocean", "cold_ocean", "deep_cold_ocean", "deep_frozen_ocean")
            add(B_NEWER, "bamboo_jungle", "meadow", "grove", "snowy_slopes", "jagged_peaks", "frozen_peaks", "stony_peaks")
            add(B_NEWER, "mangrove_swamp", "cherry_grove")
            add(B_RETAINED, "lush_caves", "dripstone_caves", "deep_dark")
            add(B_PALE, "pale_garden")
            add(B_SULFUR, "sulfur_caves")
            add(B_DAPPLED, "dappled_forest")
            add(B_NETHER_WASTES, "nether_wastes")
            add(B_NETHER_116, "soul_sand_valley", "crimson_forest", "warped_forest", "basalt_deltas")
            add(B_THE_END, "the_end")
            add(B_END_ISLANDS, "small_end_islands", "end_midlands", "end_highlands", "end_barrens")
        }

    fun blockGroup(id: String): Int = BLOCKS[id] ?: 0

    fun biomeGroup(id: String): Int = BIOMES[id] ?: B_OTHER

    /** What [judge] reads of one chunk: the groups present at each height, and counts at the Overworld's fade. */
    class Sample {
        var dimension = OTHER
        var chunkX = 0
        var chunkZ = 0

        var blocksAll = 0
        var blocksAbove0 = 0

        /** Sections from y 16 up, clear of anything the upgrade's caves below y 0 could reach. */
        var blocksAbove16 = 0
        var biomesAll = 0
        var netherrackSections = 0

        /** Stone family and deepslate family at y 5 to 7, and bedrock at y 0 to 4. */
        var fadeStone = 0
        var fadeDeepslate = 0
        var oldBedrock = 0

        fun clear() {
            dimension = OTHER
            chunkX = 0
            chunkZ = 0
            blocksAll = 0
            blocksAbove0 = 0
            blocksAbove16 = 0
            biomesAll = 0
            netherrackSections = 0
            fadeStone = 0
            fadeDeepslate = 0
            oldBedrock = 0
        }
    }

    fun judge(sample: Sample): Int = when (sample.dimension) {
        OVERWORLD -> overworld(sample)
        NETHER -> nether(sample)
        END -> end(sample)
        else -> UNKNOWN
    }

    private fun overworld(s: Sample): Int {
        // A biome the upgrade never gives old land, or something only newer generation puts there.
        val newer =
            (s.biomesAll and (B_NEWER or B_PALE or B_SULFUR or B_DAPPLED)) != 0 ||
                (s.blocksAbove16 and CAVE_AIR) != 0 ||
                (s.blocksAbove0 and NATURAL_ONLY) != 0
        val noFade = s.fadeStone >= MIN_GRADIENT_STONE && s.fadeDeepslate <= s.fadeStone * MAX_LEGACY_DEEPSLATE_SHARE
        // Without the fade, blocks a player could have brought (copper, kelp, dripleaf) say nothing against it.
        if (!newer && (noFade || s.oldBedrock >= MIN_OLD_BEDROCK)) return LEGACY

        val newest = newestBiome(s.biomesAll)
        if (newest != UNKNOWN) return newest
        val faded = s.fadeStone + s.fadeDeepslate >= MIN_GRADIENT_STONE && !noFade
        return if (newer || faded || (s.blocksAbove0 and NEWER_BLOCK) != 0) MODERN else UNKNOWN
    }

    private fun nether(s: Sample): Int {
        if ((s.biomesAll and B_NETHER_116) != 0 || (s.blocksAll and NETHER_116) != 0) return MODERN
        val onlyWastes = s.biomesAll == B_NETHER_WASTES
        return if (onlyWastes && s.netherrackSections >= MIN_NETHERRACK_SECTIONS) LEGACY else UNKNOWN
    }

    private fun end(s: Sample): Int {
        if ((s.biomesAll and B_END_ISLANDS) != 0) return MODERN
        val far = s.chunkX.toLong() * s.chunkX + s.chunkZ.toLong() * s.chunkZ > END_CENTER_CHUNKS_SQ
        return if (far && s.biomesAll == B_THE_END) LEGACY else UNKNOWN
    }

    private fun newestBiome(biomes: Int): Int = when {
        biomes and B_DAPPLED != 0 -> DAPPLED
        biomes and B_SULFUR != 0 -> SULFUR
        biomes and B_PALE != 0 -> PALE
        else -> UNKNOWN
    }

    /** Whether [era] is at least as new as [since] among the dated versions ([PALE], [SULFUR], [DAPPLED]). */
    fun isSince(
        era: Int,
        since: Int,
    ): Boolean = era >= PALE && era >= since

    fun name(
        era: Int,
        dimension: Int = OVERWORLD,
    ): String = when (era) {
        LEGACY -> if (dimension == NETHER) "pre-1.16" else "1.12-era"
        MODERN -> "modern"
        PALE -> "1.21.4+"
        SULFUR -> "26.2+"
        DAPPLED -> "26.3+"
        else -> "undated"
    }
}

/** Reads a chunk into a [ChunkEra.Sample]. Client thread only: the lookups it remembers are not shared. */
object ChunkEraScan {
    private val blockGroups = IdentityHashMap<Block, Int>()
    private val biomeGroups = HashMap<ResourceKey<Biome>, Int>()
    private val sample = ChunkEra.Sample()

    /** The era of [chunk], fresh from the server. */
    fun date(chunk: LevelChunk): Int = ChunkEra.judge(read(chunk, sample))

    fun dimensionOf(level: Level): Int = when (level.dimension()) {
        Level.OVERWORLD -> ChunkEra.OVERWORLD
        Level.NETHER -> ChunkEra.NETHER
        Level.END -> ChunkEra.END
        else -> ChunkEra.OTHER
    }

    fun read(
        chunk: LevelChunk,
        into: ChunkEra.Sample,
    ): ChunkEra.Sample {
        into.clear()
        into.dimension = dimensionOf(chunk.level)
        into.chunkX = chunk.pos.x
        into.chunkZ = chunk.pos.z
        if (into.dimension == ChunkEra.OTHER) return into

        val sections = chunk.sections
        for (index in sections.indices) {
            val section = sections[index]
            val bottom = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index))
            into.biomesAll = into.biomesAll or biomeGroupsOf(section)
            if (section.hasOnlyAir()) continue

            val groups = blockGroupsOf(section.states)
            into.blocksAll = into.blocksAll or groups
            if (bottom >= 0) into.blocksAbove0 = into.blocksAbove0 or groups
            if (bottom >= SECTION) into.blocksAbove16 = into.blocksAbove16 or groups
            if (groups and ChunkEra.NETHERRACK != 0) into.netherrackSections++
            if (bottom == 0 && into.dimension == ChunkEra.OVERWORLD) readFade(section, groups, into)
        }
        return into
    }

    /** Counts the stone and deepslate at y 5 to 7, and old bedrock below them. */
    private fun readFade(
        section: LevelChunkSection,
        groups: Int,
        into: ChunkEra.Sample,
    ) {
        for (y in FADE_BOTTOM..FADE_TOP) {
            for (z in 0 until SECTION) {
                for (x in 0 until SECTION) {
                    val group = group(section.getBlockState(x, y, z).block)
                    if (group and ChunkEra.STONE != 0) into.fadeStone++
                    if (group and ChunkEra.DEEPSLATE != 0) into.fadeDeepslate++
                }
            }
        }
        if (groups and ChunkEra.BEDROCK == 0) return
        for (y in 0 until FADE_BOTTOM) {
            for (z in 0 until SECTION) {
                for (x in 0 until SECTION) {
                    if (group(section.getBlockState(x, y, z).block) and ChunkEra.BEDROCK != 0) into.oldBedrock++
                }
            }
        }
    }

    private fun blockGroupsOf(states: PalettedContainer<net.minecraft.world.level.block.state.BlockState>): Int {
        var groups = 0
        // A global palette lists every state in the game, not the section's: walk the blocks instead.
        if (states.data.palette() is GlobalPalette<*>) {
            states.getAll { groups = groups or group(it.block) }
        } else {
            states.data.palette().let { p -> for (i in 0 until p.size) groups = groups or group(p.valueFor(i).block) }
        }
        return groups
    }

    private fun biomeGroupsOf(section: LevelChunkSection): Int {
        var groups = 0
        val biomes = section.biomes
        val global = (biomes as? PalettedContainer<*>)?.data?.palette() is GlobalPalette<*>
        val visit: (net.minecraft.core.Holder<Biome>) -> Unit = { holder ->
            val key = holder.unwrapKey()
            groups = groups or if (key.isPresent) biomeGroup(key.get()) else ChunkEra.B_OTHER
        }
        if (global || biomes !is PalettedContainer<*>) {
            biomes.getAll(visit)
        } else {
            @Suppress("UNCHECKED_CAST")
            (biomes as PalettedContainer<net.minecraft.core.Holder<Biome>>).data.palette().let { p -> for (i in 0 until p.size) visit(p.valueFor(i)) }
        }
        return groups
    }

    private fun group(block: Block): Int = blockGroups.getOrPut(block) { ChunkEra.blockGroup(BuiltInRegistries.BLOCK.getKey(block).toString()) }

    private fun biomeGroup(key: ResourceKey<Biome>): Int = biomeGroups.getOrPut(key) { ChunkEra.biomeGroup(key.identifier().toString()) }

    private const val SECTION = 16
    private const val FADE_BOTTOM = 5
    private const val FADE_TOP = 7
}
