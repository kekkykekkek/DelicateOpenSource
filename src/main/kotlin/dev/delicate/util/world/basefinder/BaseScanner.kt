package dev.delicate.util.world.basefinder

import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.AbstractFurnaceBlock
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.TrialSpawnerBlock
import net.minecraft.world.level.block.WallBannerBlock
import net.minecraft.world.level.block.entity.BannerBlockEntity
import net.minecraft.world.level.block.entity.BeaconBlockEntity
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity
import net.minecraft.world.level.block.entity.CrafterBlockEntity
import net.minecraft.world.level.block.entity.DropperBlockEntity
import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity
import net.minecraft.world.level.block.entity.EnderChestBlockEntity
import net.minecraft.world.level.block.entity.HopperBlockEntity
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
import net.minecraft.world.level.block.entity.SignBlockEntity
import net.minecraft.world.level.block.entity.SignText
import net.minecraft.world.level.block.entity.SignTextSlot
import net.minecraft.world.level.block.entity.SpawnerBlockEntity
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BedPart
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap

/** Which world a chunk is in, which changes what is natural there. */
enum class Place {
    OVERWORLD,
    NETHER,
    END,
    OTHER,
    ;

    companion object {
        fun of(level: Level): Place = when (level.dimension()) {
            Level.OVERWORLD -> OVERWORLD
            Level.NETHER -> NETHER
            Level.END -> END
            else -> OTHER
        }
    }
}

/** One chunk's block clues, the box around them, and the neighbours a cross-chunk clue still waits for. */
class BlockScan {
    val tally = ClueTally()
    val box = BlockBox()

    /** Loaded neighbours are needed to judge a pocket or a dungeon at the chunk's edge; these were not loaded yet. */
    val waitingFor = LongOpenHashSet()

    fun add(
        clue: Clue,
        strict: Boolean,
        x: Int,
        y: Int,
        z: Int,
    ) {
        tally.add(clue, strict)
        box.include(x, y, z)
    }

    fun clear() {
        tally.clear()
        box.clear()
        waitingFor.clear()
    }
}

/**
 * Reads one chunk for every block clue: block entities, the blocks of each section whose palette is worth reading, and
 * pockets of plain air in cave air. Client thread; one scan at a time, as buffers are reused.
 */
class BaseScanner {
    private val finder = PocketFinder()
    private val window = ChunkWindow()
    private val reader = SectionReader()
    private val portalCells = LongArrayList()

    /** Rising bubble columns by their x and z in the chunk, with the height first seen. */
    private val bubbleColumns = HashMap<Int, Int>()

    /**
     * Scans [chunk] into [out]. [usedSpawners] are the spawners whose timer had moved when the chunk arrived; [nearYou]
     * says which spawners you went near.
     */
    fun scan(
        chunk: LevelChunk,
        skyHeight: Int,
        usedSpawners: LongArrayList?,
        nearYou: (Long) -> Boolean,
        out: BlockScan,
    ) {
        out.clear()
        val place = Place.of(chunk.level)
        blockEntities(chunk, place, nearYou, out)
        usedSpawners?.let { used ->
            for (i in 0 until used.size) {
                val pos = used.getLong(i)
                // Read when the chunk arrived; a spawner mined since then no longer counts.
                if (nearYou(pos) || chunk.getBlockState(BlockPos.of(pos)).block !== Blocks.SPAWNER) continue
                out.add(Clue.SPAWNER_USED, true, BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos))
            }
        }
        sections(chunk, place, skyHeight, out)
    }

    // ---- block entities ----

    /**
     * Ported from TT (MIT, trime): BaseDetector's block-entity tally, corrected against vanilla. Wall banners, End ender
     * chests and trial-chamber hoppers do generate, and beds and signs are judged by where they stand and what they
     * say.
     */
    private fun blockEntities(
        chunk: LevelChunk,
        place: Place,
        nearYou: (Long) -> Boolean,
        out: BlockScan,
    ) {
        var trialChamber: Boolean? = null
        for ((pos, be) in chunk.blockEntities) {
            val x = pos.x
            val y = pos.y
            val z = pos.z
            when (be) {
                is ShulkerBoxBlockEntity -> out.add(Clue.SHULKER, true, x, y, z)

                is EnderChestBlockEntity -> if (place != Place.END) out.add(Clue.ENDER_CHEST, true, x, y, z)

                is BeaconBlockEntity -> out.add(Clue.BEACON, true, x, y, z)

                is EnchantingTableBlockEntity -> out.add(Clue.ENCHANTING, true, x, y, z)

                is CrafterBlockEntity -> out.add(Clue.CRAFTER, true, x, y, z)

                is DropperBlockEntity -> out.add(Clue.HOPPER, true, x, y, z)

                is HopperBlockEntity -> {
                    // A trial chamber's own hoppers say nothing; counted, they outweighed everything round a chamber.
                    val inChamber = trialChamber ?: hasTrialChamberBlocks(chunk).also { trialChamber = it }
                    if (!inChamber) out.add(Clue.HOPPER, true, x, y, z)
                }

                is BrewingStandBlockEntity -> out.add(Clue.BREWING, false, x, y, z)

                is SignBlockEntity -> if (signCounts(be)) out.add(Clue.SIGN, true, x, y, z)

                is BannerBlockEntity -> out.add(Clue.BANNER, be.blockState.block !is WallBannerBlock, x, y, z)

                is TrialSpawnerBlockEntity -> if (trialWoken(be.blockState) && !nearYou(pos.asLong())) out.add(Clue.TRIAL_USED, true, x, y, z)

                else -> {}
            }
        }
    }

    /**
     * A sign counts when it is written on or is one the world never places. 26.3 generates two kinds: the igloo's oak
     * wall sign reading "<----" and "---->", and a blank spruce wall sign in a taiga house.
     */
    private fun signCounts(sign: SignBlockEntity): Boolean {
        val block = sign.blockState.block
        val front = lines(sign.getText(SignTextSlot.FRONT))
        val back = lines(sign.getText(SignTextSlot.BACK))
        val written = front.any { it.isNotEmpty() } || back.any { it.isNotEmpty() }
        val naturalKind = block === Blocks.OAK_WALL_SIGN || block === Blocks.SPRUCE_WALL_SIGN
        if (!written) return !naturalKind
        val igloo = block === Blocks.OAK_WALL_SIGN && back.all { it.isEmpty() } && front == IGLOO_ARROWS
        return !igloo
    }

    private fun lines(text: SignText): List<String> = text.getMessages(false).map { it.string.trim() }

    private fun trialWoken(state: BlockState): Boolean {
        if (!state.hasProperty(TrialSpawnerBlock.STATE)) return false
        if (state.hasProperty(TrialSpawnerBlock.OMINOUS) && state.getValue(TrialSpawnerBlock.OMINOUS)) return true
        return when (state.getValue(TrialSpawnerBlock.STATE)) {
            TrialSpawnerState.ACTIVE,
            TrialSpawnerState.WAITING_FOR_REWARD_EJECTION,
            TrialSpawnerState.EJECTING_REWARD,
            TrialSpawnerState.COOLDOWN,
            -> true

            else -> false
        }
    }

    /** Trial chambers are the only place hoppers generate; their tuff and waxed copper give them away. */
    private fun hasTrialChamberBlocks(chunk: LevelChunk): Boolean = chunk.sections.any { !it.hasOnlyAir() && it.maybeHas { s -> s.block in TRIAL_CHAMBER } }

    // ---- sections ----

    private fun sections(
        chunk: LevelChunk,
        place: Place,
        skyHeight: Int,
        out: BlockScan,
    ) {
        val sections = chunk.sections
        val minY = chunk.minY
        portalCells.clear()
        bubbleColumns.clear()
        var caveSections: IntArray? = null
        var caveCount = 0

        for (i in sections.indices) {
            val section = sections[i]
            val baseY = minY + i * 16
            val topY = baseY + 15
            val hasCave = section.maybeHas(IS_CAVE_AIR)
            if (hasCave) {
                val list = caveSections ?: IntArray(sections.size).also { caveSections = it }
                list[caveCount++] = i
            }
            if (section.hasOnlyAir()) continue

            val high = place == Place.OVERWORLD && topY >= skyHeight
            val roof = place == Place.NETHER && topY >= NETHER_ROOF
            val bedrock = bedrockBand(place, baseY, topY, minY) && section.maybeHas(IS_BEDROCK)
            if (!high && !roof && !bedrock && !section.maybeHas(INTERESTING)) continue
            readSection(
                chunk,
                section,
                place,
                baseY,
                if (high) {
                    skyHeight
                } else if (roof) {
                    NETHER_ROOF
                } else {
                    Int.MAX_VALUE
                },
                minY,
                out,
            )
        }

        portals(chunk, place, out)
        for ((column, y) in bubbleColumns) {
            out.add(Clue.BUBBLES, true, chunk.pos.getMinBlockX() + (column and 15), y, chunk.pos.getMinBlockZ() + (column shr 4))
        }
        val caves = caveSections
        if (caves != null && caveCount > 0) {
            caves(chunk, caves, caveCount, out)
        }
    }

    private fun readSection(
        chunk: LevelChunk,
        section: LevelChunkSection,
        place: Place,
        baseY: Int,
        aboveY: Int,
        minY: Int,
        out: BlockScan,
    ) {
        val startX = chunk.pos.getMinBlockX()
        val startZ = chunk.pos.getMinBlockZ()
        val highClue = if (place == Place.NETHER) Clue.ROOF else Clue.HIGH
        val counting = aboveY <= baseY + 15
        val strayEnd = place == Place.NETHER || place == Place.END
        // Each distinct block in the section is judged once; only the blocks that matter are then looked at.
        val single = reader.begin(section, SECTION_JUDGE)
        // One kind of block all through: air, or a block that is no clue, needs no walk unless sky blocks are counted.
        if (single == 0 || (single > 0 && !counting && (single and V_CLUES) == 0)) {
            reader.end()
            return
        }
        reader.forEach(section) { index, verdict ->
            if (verdict == 0) return@forEach
            val x = index and 15
            val z = (index shr 4) and 15
            val wy = baseY + (index shr 8)
            val wx = startX + x
            val wz = startZ + z
            // Mushrooms generate on top of the Nether's bedrock roof by themselves; nothing else does.
            if (counting && wy >= aboveY && verdict and V_HIGH != 0) out.add(highClue, true, wx, wy, wz)
            when {
                verdict and V_BEDROCK != 0 -> if (strayBedrock(place, wy, minY)) out.add(Clue.BEDROCK, true, wx, wy, wz)

                verdict and V_PORTAL != 0 -> portalCells.add(BlockPos.asLong(wx, wy, wz))

                verdict and V_BUBBLES != 0 -> bubbleColumns.putIfAbsent((z shl 4) or x, wy)

                // Beds explode in the Nether and the End: nothing generates them there.
                verdict and V_BED != 0 -> out.add(Clue.BED, strayEnd, wx, wy, wz)

                verdict and V_PLACED != 0 -> out.add(Clue.PLACED, true, wx, wy, wz)
            }
        }
        reader.end()
    }

    /** One clue per lit portal, not per block; a nether portal buried deep or on the Nether roof is hidden too. */
    private fun portals(
        chunk: LevelChunk,
        place: Place,
        out: BlockScan,
    ) {
        if (portalCells.isEmpty) return
        val left = LongOpenHashSet(portalCells)
        val stack = LongArrayList()
        while (!left.isEmpty()) {
            val first = left.iterator().nextLong()
            left.remove(first)
            stack.clear()
            stack.add(first)
            var sumX = 0L
            var sumY = 0L
            var sumZ = 0L
            var n = 0
            val end = chunk.getBlockState(BlockPos.of(first)).block === Blocks.END_PORTAL
            while (!stack.isEmpty) {
                val packed = stack.removeLong(stack.size - 1)
                val x = BlockPos.getX(packed)
                val y = BlockPos.getY(packed)
                val z = BlockPos.getZ(packed)
                sumX += x
                sumY += y
                sumZ += z
                n++
                for (d in NEIGHBOURS) {
                    val next = BlockPos.offset(packed, d)
                    if (left.remove(next)) stack.add(next)
                }
            }
            val cx = (sumX / n).toInt()
            val cy = (sumY / n).toInt()
            val cz = (sumZ / n).toInt()
            out.add(Clue.PORTAL, true, cx, cy, cz)
            if (end) continue
            val hidden =
                when (place) {
                    Place.NETHER -> cy >= NETHER_ROOF
                    Place.OVERWORLD -> cy < chunk.getHeight(Heightmap.Types.WORLD_SURFACE, cx and 15, cz and 15) - BURIED
                    else -> false
                }
            if (hidden) out.add(Clue.HIDDEN_PORTAL, true, cx, cy, cz)
        }
    }

    // ---- caves ----

    /**
     * Pockets of plain air in cave air. One bigger than a dug hole, or open to a cave, is natural. Each is counted by
     * the chunk holding its lowest touching cave-air block, so one on a border is counted once.
     */
    private fun caves(
        chunk: LevelChunk,
        caveSections: IntArray,
        count: Int,
        out: BlockScan,
    ) {
        window.begin(chunk)
        finder.reset()
        var explored = 0
        val minY = chunk.minY
        val startX = chunk.pos.getMinBlockX()
        val startZ = chunk.pos.getMinBlockZ()
        val cx = chunk.pos.x
        val cz = chunk.pos.z
        for (n in 0 until count) {
            val si = caveSections[n]
            val baseY = minY + si * 16
            // The centre section's own kinds, read straight from its array; only its faces ask the window.
            val kinds = window.centreSection(si)
            for (i in 0 until 4096) {
                if (kinds[i].toInt() != CellKind.CAVE) continue
                val lx = i and 15
                val lz = (i shr 4) and 15
                val ly = i shr 8
                val x = startX + lx
                val y = baseY + ly
                val z = startZ + lz
                for (d in 0 until 6) {
                    val inside =
                        when (d) {
                            0 -> lx < 15
                            1 -> lx > 0
                            2 -> ly < 15
                            3 -> ly > 0
                            4 -> lz < 15
                            else -> lz > 0
                        }
                    val kind = if (inside) kinds[i + STEP[d]].toInt() else window.kind(x + DX[d], y + DY[d], z + DZ[d])
                    if (kind != CellKind.AIR) continue
                    val nx = x + DX[d]
                    val ny = y + DY[d]
                    val nz = z + DZ[d]
                    if (finder.seen(Cell.pack(nx, ny, nz))) continue
                    val pocket = finder.explore(window, nx, ny, nz) ?: continue
                    judge(pocket, cx, cz, out)
                    explored += pocket.size
                    // Cave-air land cut by huge plain-air caverns: stop before one chunk can cost a frame.
                    if (explored > CAVE_WORK) {
                        trace?.add("cave work over $CAVE_WORK blocks: the rest of this chunk's pockets left out")
                        out.waitingFor.addAll(window.missing)
                        window.end()
                        return
                    }
                }
            }
        }
        out.waitingFor.addAll(window.missing)
        window.end()
    }

    private fun judge(
        pocket: Pocket,
        cx: Int,
        cz: Int,
        out: BlockScan,
    ) {
        if (pocket.status != Pocket.Status.CLOSED) {
            if (pocket.status == Pocket.Status.UNLOADED) trace?.add("pocket of ${pocket.size} reaches a chunk not loaded yet: waiting")
            return
        }
        val contact = pocket.firstContact
        if (Cell.x(contact) shr 4 != cx || Cell.z(contact) shr 4 != cz) return

        var sumX = 0L
        var sumY = 0L
        var sumZ = 0L
        for (c in pocket.cells) {
            sumX += Cell.x(c)
            sumY += Cell.y(c)
            sumZ += Cell.z(c)
        }
        val x = (sumX / pocket.size).toInt()
        val y = (sumY / pocket.size).toInt()
        val z = (sumZ / pocket.size).toInt()

        val portal = PortalShape.matches(pocket, window)
        val gone = if (portal) GONE_NONE else missingSpawner(pocket)
        val verdict =
            when {
                portal -> Clue.PORTAL_HOLE
                gone != GONE_NONE -> Clue.SPAWNER_GONE
                DigShape.dug(pocket) -> Clue.CAVE_DIG
                else -> null
            }
        trace?.add(
            "pocket of ${pocket.size} at $x, $y, $z, ${pocket.caveFaces} cave faces: ${verdict?.name ?: "natural shape, left out"}" +
                if (pocket.size <= 3) " ${around(pocket.cells[0])}" else "",
        )
        // A mineshaft spider corridor without its spawner can be natural; a dungeon without one cannot.
        if (verdict != null) out.add(verdict, verdict.strict && gone != GONE_MINESHAFT, x, y, z)
    }

    /** What touches a pocket's first block, for the trace: "below stone, above cave_air, ...". */
    private fun around(packed: Long): String {
        val x = Cell.x(packed)
        val y = Cell.y(packed)
        val z = Cell.z(packed)
        val names = listOf("east", "west", "above", "below", "south", "north")
        val offsets = listOf(intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(0, -1, 0), intArrayOf(0, 0, 1), intArrayOf(0, 0, -1))
        return offsets.indices.joinToString(prefix = "[", postfix = "]") { i ->
            val o = offsets[i]
            val block = window.state(x + o[0], y + o[1], z + o[2])?.block
            "${names[i]} ${block?.let { BuiltInRegistries.BLOCK.getKey(it).path } ?: "?"}"
        }
    }

    /** When set, each judged pocket is described here, for the tests and for looking into a find. */
    var trace: MutableList<String>? = null

    /**
     * A dungeon always has a spawner at the middle of its room, so one mined leaves one block of plain air over the
     * cobblestone floor surrounded by cave air. A mineshaft spider corridor's spawner stands among cobwebs; plain air
     * there proves nothing alone, as corridors sometimes generate without one.
     */
    private fun missingSpawner(pocket: Pocket): Int {
        if (pocket.size > MAX_SPAWNER_POCKET) return GONE_NONE
        for (c in pocket.cells) {
            val x = Cell.x(c)
            val y = Cell.y(c)
            val z = Cell.z(c)
            val below = window.state(x, y - 1, z) ?: continue
            if (below.block === Blocks.COBBLESTONE || below.block === Blocks.MOSSY_COBBLESTONE) {
                if (dungeonCentre(x, y, z) && !spawnerNear(x, y, z, 4, 1)) return GONE_DUNGEON
                continue
            }
            if (pocket.size == 1 && below.isSolidRender && window.kind(x, y + 1, z) == CellKind.CAVE && window.anyCobwebs() &&
                webs(x, y, z) >= SPIDER_WEBS && !spawnerNear(x, y, z, 6, 2)
            ) {
                return GONE_MINESHAFT
            }
        }
        return GONE_NONE
    }

    /** The middle of a dungeon: its cave-air room for two blocks round at this height, over a mossy cobblestone floor. */
    private fun dungeonCentre(
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        var floor = 0
        var mossy = 0
        var cave = 0
        for (dx in -3..3) {
            for (dz in -3..3) {
                val f = window.state(x + dx, y - 1, z + dz)?.block
                if (f === Blocks.COBBLESTONE) floor++
                if (f === Blocks.MOSSY_COBBLESTONE) {
                    floor++
                    mossy++
                }
                if (dx !in -2..2 || dz !in -2..2 || (dx == 0 && dz == 0)) continue
                // The room itself: cave air, a chest the dungeon put there, or plain air where one was taken; no wall.
                when (window.kind(x + dx, y, z + dz)) {
                    CellKind.CAVE -> cave++
                    CellKind.AIR -> {}
                    else -> if (window.state(x + dx, y, z + dz)?.block !== Blocks.CHEST) return false
                }
            }
        }
        return floor >= DUNGEON_FLOOR && mossy >= DUNGEON_MOSS && cave >= DUNGEON_ROOM
    }

    private fun webs(
        x: Int,
        y: Int,
        z: Int,
    ): Int {
        var webs = 0
        for (dx in -4..4) for (dy in -1..2) for (dz in -4..4) if (window.state(x + dx, y + dy, z + dz)?.block === Blocks.COBWEB) webs++
        return webs
    }

    /** True when a spawner is near, or when part of the box is not loaded (no claim either way). */
    private fun spawnerNear(
        x: Int,
        y: Int,
        z: Int,
        reach: Int,
        up: Int,
    ): Boolean {
        for (dx in -reach..reach) {
            for (dy in -up..up) {
                for (dz in -reach..reach) {
                    val state = window.state(x + dx, y + dy, z + dz) ?: return true
                    if (state.block === Blocks.SPAWNER) return true
                }
            }
        }
        return false
    }

    companion object {
        const val NETHER_ROOF = 128

        /** A portal this far below the surface is buried. */
        private const val BURIED = 8

        private const val MAX_SPAWNER_POCKET = 3

        /** Verdict bits a section's blocks get from [SECTION_JUDGE]. */
        private const val V_NON_AIR = 1
        private const val V_HIGH = 2
        private const val V_BEDROCK = 4
        private const val V_PORTAL = 8
        private const val V_BUBBLES = 16
        private const val V_BED = 32
        private const val V_PLACED = 64
        private const val V_CLUES = V_BEDROCK or V_PORTAL or V_BUBBLES or V_BED or V_PLACED

        private val SECTION_JUDGE = { s: BlockState ->
            if (s.isAir) {
                0
            } else {
                val b = s.block
                var v = V_NON_AIR
                if (b !in NATURAL_ROOF) v = v or V_HIGH
                when {
                    b === Blocks.BEDROCK -> v = v or V_BEDROCK
                    b === Blocks.NETHER_PORTAL || b === Blocks.END_PORTAL -> v = v or V_PORTAL
                    b === Blocks.BUBBLE_COLUMN -> if (!s.getValue(BlockStateProperties.DRAG)) v = v or V_BUBBLES
                    b is BedBlock -> if (s.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD) v = v or V_BED
                    b in PLACED_BLOCKS || litFurnace(s) -> v = v or V_PLACED
                }
                v
            }
        }

        /** Most plain-air blocks one chunk's cave pass explores; a few thousand is already a lot of caves. */
        private const val CAVE_WORK = 40_000
        private const val DUNGEON_FLOOR = 15
        private const val DUNGEON_MOSS = 4

        /** Of the 24 blocks round a dungeon's middle, how many must still be its cave air. */
        private const val DUNGEON_ROOM = 16
        private const val SPIDER_WEBS = 6

        private const val GONE_NONE = 0
        private const val GONE_DUNGEON = 1
        private const val GONE_MINESHAFT = 2

        private val IGLOO_ARROWS = listOf("", "<----", "---->", "")

        private val DX = intArrayOf(1, -1, 0, 0, 0, 0)
        private val DY = intArrayOf(0, 0, 1, -1, 0, 0)
        private val DZ = intArrayOf(0, 0, 0, 0, 1, -1)

        /** The same six steps as offsets in a section's kinds (index y << 8 | z << 4 | x). */
        private val STEP = intArrayOf(1, -1, 256, -256, 16, -16)
        private val NEIGHBOURS = net.minecraft.core.Direction.entries.toTypedArray()

        private val IS_CAVE_AIR = { s: BlockState -> s.block === Blocks.CAVE_AIR }
        private val IS_BEDROCK = { s: BlockState -> s.block === Blocks.BEDROCK }

        /**
         * Blocks 26.3 never generates in any structure template, worldgen file, or structure and feature code. Looked
         * up by id so a block one version lacks is skipped.
         */
        val PLACED_BLOCKS: Set<Block> by lazy {
            val colours =
                listOf(
                    "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
                    "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black",
                )
            val ids =
                listOf(
                    "anvil", "chipped_anvil", "jukebox", "respawn_anchor", "lodestone", "conduit", "iron_block",
                    "emerald_block", "netherite_block", "raw_gold_block", "observer", "piston", "slime_block", "honey_block",
                    "honeycomb_block", "dried_kelp_block", "daylight_detector", "powered_rail", "detector_rail",
                    "activator_rail", "scaffolding", "beehive", "chiseled_bookshelf", "wither_skeleton_skull",
                    "wither_skeleton_wall_skull", "zombie_head", "zombie_wall_head", "creeper_head", "creeper_wall_head",
                    "piglin_head", "piglin_wall_head", "player_head", "player_wall_head", "dragon_head", "tinted_glass",
                    "soul_torch", "soul_wall_torch", "soul_campfire", "sponge", "lightning_rod", "cake", "lava_cauldron",
                    "light_weighted_pressure_plate", "heavy_weighted_pressure_plate",
                ) +
                    colours.map { "${it}_concrete_powder" } +
                    // Trial chambers use red and white concrete and the two candles; every other colour is placed.
                    colours.filter { it != "red" && it != "white" }.flatMap { listOf("${it}_concrete", "${it}_candle") }
            ids.mapNotNull { BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(it)).orElse(null) }.toHashSet()
        }

        private val FURNACES: Set<Block> by lazy { hashSetOf(Blocks.FURNACE, Blocks.SMOKER, Blocks.BLAST_FURNACE) }

        /** The Nether's mushroom patches run to the top of the world, so some land on the roof; fire is left with them. */
        private val NATURAL_ROOF: Set<Block> by lazy { hashSetOf(Blocks.BROWN_MUSHROOM, Blocks.RED_MUSHROOM, Blocks.FIRE, Blocks.SOUL_FIRE) }

        private val TRIAL_CHAMBER: Set<Block> by lazy {
            listOf(
                "tuff_bricks", "chiseled_tuff_bricks", "polished_tuff", "chiseled_tuff", "waxed_copper_block",
                "waxed_cut_copper", "waxed_copper_grate", "waxed_copper_bulb", "waxed_chiseled_copper", "waxed_oxidized_copper",
                "waxed_oxidized_cut_copper", "waxed_oxidized_copper_grate", "trial_spawner", "vault",
            ).mapNotNull { BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(it)).orElse(null) }.toHashSet()
        }

        /** A furnace only stays lit while something smelts in it; the world places them all cold. */
        private fun litFurnace(state: BlockState): Boolean = state.block in FURNACES && state.getValue(AbstractFurnaceBlock.LIT)

        private val INTERESTING = { s: BlockState ->
            val b = s.block
            b === Blocks.NETHER_PORTAL || b === Blocks.END_PORTAL || b is BedBlock ||
                (b === Blocks.BUBBLE_COLUMN && !s.getValue(BlockStateProperties.DRAG)) ||
                b in PLACED_BLOCKS || litFurnace(s)
        }

        /** Whether a block arriving in a change could be a clue: worth reading its chunk again for. */
        fun couldBeClue(state: BlockState): Boolean = state.hasBlockEntity() || state.block === Blocks.BEDROCK || INTERESTING(state)

        /** Bedrock the world never puts there: above the floor and the old 1.12 floor in the Overworld, inside or above the Nether. */
        fun strayBedrock(
            place: Place,
            y: Int,
            minY: Int,
        ): Boolean = when (place) {
            Place.OVERWORLD -> y >= minY + 5 && y !in 0..4
            Place.NETHER -> y in 5..122 || y >= NETHER_ROOF
            else -> false
        }

        private fun bedrockBand(
            place: Place,
            baseY: Int,
            topY: Int,
            minY: Int,
        ): Boolean = (baseY..topY).any { strayBedrock(place, it, minY) }
    }
}

/**
 * The 3 by 3 chunks around a scanned chunk, read as [CellKind]s a section at a time when a pocket reaches them. An
 * unsent chunk reads as [CellKind.UNLOADED] and is remembered in [missing] so the scan can be rerun; past the 3 by 3 is
 * [CellKind.BEYOND].
 */
class ChunkWindow : CellGrid {
    private var level: Level? = null
    private var baseX = 0
    private var baseZ = 0
    private var minY = 0
    private var height = 0
    private var sectionCount = 0
    private val chunks = arrayOfNulls<LevelChunk>(9)
    private val looked = BooleanArray(9)
    private var kinds = arrayOfNulls<ByteArray>(0)

    /** Neighbour chunks a pocket reached that were not loaded, as chunk keys. */
    val missing = LongOpenHashSet()

    private val cursor = BlockPos.MutableBlockPos()

    /** Whether any loaded chunk of the 3 by 3 holds a cobweb, asked once a scan: no spider corridor without one. */
    private var cobwebs: Boolean? = null

    fun anyCobwebs(): Boolean {
        cobwebs?.let { return it }
        var found = false
        for (index in 0 until 9) {
            val chunk = chunk(index) ?: continue
            if (chunk.sections.any { !it.hasOnlyAir() && it.maybeHas { s -> s.block === Blocks.COBWEB } }) {
                found = true
                break
            }
        }
        cobwebs = found
        return found
    }

    /** Kind arrays kept from scan to scan, so a scan allocates none once warm. */
    private val pool = ArrayList<ByteArray>()
    private var used = 0
    private val reader = SectionReader()

    fun begin(center: LevelChunk) {
        level = center.level
        baseX = center.pos.x - 1
        baseZ = center.pos.z - 1
        minY = center.minY
        height = center.height
        sectionCount = center.sectionsCount
        chunks.fill(null)
        looked.fill(false)
        chunks[4] = center
        looked[4] = true
        if (kinds.size != 9 * sectionCount) kinds = arrayOfNulls(9 * sectionCount) else kinds.fill(null)
        missing.clear()
        used = 0
        cobwebs = null
    }

    /** Lets go of the chunks so a scan holds nothing after it ends. */
    fun end() {
        chunks.fill(null)
        level = null
    }

    private fun chunk(index: Int): LevelChunk? {
        if (!looked[index]) {
            looked[index] = true
            val cx = baseX + index % 3
            val cz = baseZ + index / 3
            chunks[index] = level?.chunkSource?.getChunk(cx, cz, ChunkStatus.FULL, false) as? LevelChunk
            if (chunks[index] == null) missing.add(BaseAreas.key(cx, cz))
        }
        return chunks[index]
    }

    override fun kind(
        x: Int,
        y: Int,
        z: Int,
    ): Int {
        if (y < minY) return CellKind.SOLID
        if (y >= minY + height) return CellKind.BEYOND
        val cx = (x shr 4) - baseX
        val cz = (z shr 4) - baseZ
        if (cx !in 0..2 || cz !in 0..2) return CellKind.BEYOND
        val index = cz * 3 + cx
        val chunk = chunk(index) ?: return CellKind.UNLOADED
        val si = (y - minY) shr 4
        val slot = index * sectionCount + si
        val section = kinds[slot] ?: fill(chunk, si).also { kinds[slot] = it }
        return section[((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)].toInt()
    }

    /** The centre chunk's section [si] as kinds, read now if it was not yet. */
    fun centreSection(si: Int): ByteArray {
        val slot = 4 * sectionCount + si
        return kinds[slot] ?: fill(chunks[4]!!, si).also { kinds[slot] = it }
    }

    /** The block itself, or null where the chunk is not loaded or lies outside the 3 by 3. */
    fun state(
        x: Int,
        y: Int,
        z: Int,
    ): BlockState? {
        val cx = (x shr 4) - baseX
        val cz = (z shr 4) - baseZ
        if (cx !in 0..2 || cz !in 0..2) return null
        val chunk = chunk(cz * 3 + cx) ?: return null
        return chunk.getBlockState(cursor.set(x, y, z))
    }

    private fun fill(
        chunk: LevelChunk,
        si: Int,
    ): ByteArray {
        val out = if (used < pool.size) {
            pool[used++]
        } else {
            ByteArray(4096).also {
                pool.add(it)
                used++
            }
        }
        val section = chunk.sections[si]
        val single = reader.begin(section, KIND_JUDGE)
        if (single >= 0) {
            out.fill(single.toByte())
        } else {
            reader.forEach(section) { index, kind -> out[index] = kind.toByte() }
        }
        reader.end()
        return out
    }

    private companion object {
        val KIND_JUDGE = { s: BlockState ->
            val b = s.block
            when {
                b === Blocks.AIR -> CellKind.AIR
                b === Blocks.CAVE_AIR -> CellKind.CAVE
                b === Blocks.VOID_AIR -> CellKind.UNLOADED
                else -> CellKind.SOLID
            }
        }
    }
}
