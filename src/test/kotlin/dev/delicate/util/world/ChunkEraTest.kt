package dev.delicate.util.world

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChunkEraTest {
    private fun overworld(build: ChunkEra.Sample.() -> Unit = {}): ChunkEra.Sample = ChunkEra.Sample().apply {
        dimension = ChunkEra.OVERWORLD
        chunkX = -310
        chunkZ = 4127
        build()
    }

    /** The groups of these block ids, as a section's palette would give them. */
    private fun blocks(vararg ids: String): Int = ids.fold(0) { groups, id -> groups or ChunkEra.blockGroup("minecraft:$id") }

    private fun biomes(vararg ids: String): Int = ids.fold(0) { groups, id -> groups or ChunkEra.biomeGroup("minecraft:$id") }

    /** Modern land at y 5 to 7: about a quarter deepslate, fading out by y 8. */
    private fun ChunkEra.Sample.modernFade() {
        fadeStone = 560
        fadeDeepslate = 180
    }

    /** Old land upgraded since: stone all through y 5 to 7, the old bedrock below turned to deepslate. */
    private fun ChunkEra.Sample.legacyFade() {
        fadeStone = 700
        fadeDeepslate = 0
    }

    @Test
    fun `modern land fades from deepslate to stone above y 0`() {
        val sample =
            overworld {
                modernFade()
                blocksAbove0 = blocks("stone", "deepslate", "copper_ore", "cave_air")
                blocksAbove16 = blocks("stone", "cave_air")
                biomesAll = biomes("plains", "forest")
            }
        assertEquals(ChunkEra.MODERN, ChunkEra.judge(sample))
    }

    @Test
    fun `upgraded 1_12 land has no deepslate above y 4`() {
        val sample =
            overworld {
                legacyFade()
                blocksAbove0 = blocks("stone", "deepslate", "coal_ore", "air")
                blocksAbove16 = blocks("stone", "dirt", "grass_block", "air")
                biomesAll = biomes("plains", "forest", "river")
            }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(sample))
    }

    @Test
    fun `a base's copper or kelp does not make old land modern`() {
        val sample =
            overworld {
                legacyFade()
                blocksAbove0 = blocks("stone", "copper_ore", "kelp", "kelp_plant", "glow_lichen")
                blocksAbove16 = blocks("stone", "kelp")
                biomesAll = biomes("ocean", "deep_ocean")
            }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(sample))
    }

    @Test
    fun `cave biomes the upgrade keeps do not make old land modern`() {
        val sample =
            overworld {
                legacyFade()
                blocksAbove16 = blocks("stone", "air")
                biomesAll = biomes("plains", "lush_caves", "dripstone_caves", "deep_dark")
            }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(sample))
    }

    @Test
    fun `cave air from carvers proves the land was generated after 1_12`() {
        val sample =
            overworld {
                // 1.13 to 1.17 land: carved caves, but no deepslate yet.
                legacyFade()
                blocksAbove16 = blocks("stone", "cave_air")
                biomesAll = biomes("plains")
            }
        assertEquals(ChunkEra.MODERN, ChunkEra.judge(sample))
    }

    @Test
    fun `cave air only next to y 0 is not taken as proof`() {
        val sample =
            overworld {
                legacyFade()
                blocksAbove0 = blocks("stone", "cave_air")
                biomesAll = biomes("plains")
            }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(sample))
    }

    @Test
    fun `a biome the upgrade never gives old land proves newer land`() {
        for (biome in listOf("warm_ocean", "meadow", "cherry_grove", "mangrove_swamp", "bamboo_jungle", "deep_frozen_ocean")) {
            val sample =
                overworld {
                    legacyFade()
                    biomesAll = biomes("plains", biome)
                }
            assertEquals(ChunkEra.MODERN, ChunkEra.judge(sample), biome)
        }
    }

    @Test
    fun `stray placed deepslate under two percent still reads old`() {
        val sample =
            overworld {
                fadeStone = 700
                fadeDeepslate = 9
            }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(sample))
    }

    @Test
    fun `too little stone at the fade says nothing either way`() {
        val trench = overworld { fadeStone = 20 }
        assertEquals(ChunkEra.UNKNOWN, ChunkEra.judge(trench))

        // The same trench with seagrass and kelp is newer land.
        val ocean =
            overworld {
                fadeStone = 20
                blocksAbove0 = blocks("water", "seagrass", "kelp_plant")
            }
        assertEquals(ChunkEra.MODERN, ChunkEra.judge(ocean))
    }

    @Test
    fun `old bedrock at y 0 to 4 is land never upgraded below y 0`() {
        val sample =
            overworld {
                fadeStone = 30
                oldBedrock = 300
            }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(sample))
    }

    @Test
    fun `newer versions are dated by biome, newest first`() {
        assertEquals(ChunkEra.PALE, ChunkEra.judge(overworld { biomesAll = biomes("dark_forest", "pale_garden") }))
        assertEquals(ChunkEra.SULFUR, ChunkEra.judge(overworld { biomesAll = biomes("plains", "sulfur_caves") }))
        assertEquals(ChunkEra.DAPPLED, ChunkEra.judge(overworld { biomesAll = biomes("dappled_forest", "forest") }))
        assertEquals(ChunkEra.DAPPLED, ChunkEra.judge(overworld { biomesAll = biomes("pale_garden", "sulfur_caves", "dappled_forest") }))
        // A recent biome is never in old land, even with the fade missing.
        val pale =
            overworld {
                legacyFade()
                biomesAll = biomes("pale_garden")
            }
        assertEquals(ChunkEra.PALE, ChunkEra.judge(pale))
    }

    @Test
    fun `recent since picks out the newer versions only`() {
        assertTrue(ChunkEra.isSince(ChunkEra.DAPPLED, ChunkEra.PALE))
        assertTrue(ChunkEra.isSince(ChunkEra.PALE, ChunkEra.PALE))
        assertTrue(!ChunkEra.isSince(ChunkEra.PALE, ChunkEra.DAPPLED))
        assertTrue(!ChunkEra.isSince(ChunkEra.MODERN, ChunkEra.PALE))
        assertTrue(!ChunkEra.isSince(ChunkEra.LEGACY, ChunkEra.PALE))
    }

    private fun nether(build: ChunkEra.Sample.() -> Unit): ChunkEra.Sample = ChunkEra.Sample().apply {
        dimension = ChunkEra.NETHER
        chunkX = 1200
        chunkZ = -37
        build()
    }

    @Test
    fun `pre-1_16 nether is wastes only with no gold ore or debris`() {
        val old =
            nether {
                biomesAll = biomes("nether_wastes")
                blocksAll = blocks("netherrack", "soul_sand", "glowstone", "nether_quartz_ore", "lava", "magma_block")
                netherrackSections = 8
            }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(old))
        assertEquals("pre-1.16", ChunkEra.name(ChunkEra.LEGACY, ChunkEra.NETHER))

        val gold =
            nether {
                biomesAll = biomes("nether_wastes")
                blocksAll = blocks("netherrack", "nether_gold_ore")
                netherrackSections = 8
            }
        assertEquals(ChunkEra.MODERN, ChunkEra.judge(gold))

        val crimson =
            nether {
                biomesAll = biomes("nether_wastes", "crimson_forest")
                blocksAll = blocks("netherrack")
                netherrackSections = 8
            }
        assertEquals(ChunkEra.MODERN, ChunkEra.judge(crimson))

        // A fresh chunk's palette still lists the plains it started from: not old, whatever else it holds.
        val fresh =
            nether {
                biomesAll = biomes("plains", "nether_wastes")
                blocksAll = blocks("netherrack")
                netherrackSections = 8
            }
        assertEquals(ChunkEra.UNKNOWN, ChunkEra.judge(fresh))

        val thin =
            nether {
                biomesAll = biomes("nether_wastes")
                blocksAll = blocks("netherrack")
                netherrackSections = 2
            }
        assertEquals(ChunkEra.UNKNOWN, ChunkEra.judge(thin))
    }

    @Test
    fun `pre-1_13 end is the_end biome past the main island`() {
        fun end(
            x: Int,
            z: Int,
            vararg ids: String,
        ) = ChunkEra.Sample().apply {
            dimension = ChunkEra.END
            chunkX = x
            chunkZ = z
            biomesAll = biomes(*ids)
        }
        assertEquals(ChunkEra.LEGACY, ChunkEra.judge(end(-90, 12, "the_end")))
        assertEquals(ChunkEra.MODERN, ChunkEra.judge(end(-90, 12, "end_highlands", "end_midlands")))
        assertEquals(ChunkEra.UNKNOWN, ChunkEra.judge(end(10, -20, "the_end")))
    }

    @Test
    fun `block and biome ids map to their groups`() {
        assertEquals(ChunkEra.CAVE_AIR, ChunkEra.blockGroup("minecraft:cave_air"))
        assertEquals(ChunkEra.DEEPSLATE or ChunkEra.NEWER_BLOCK, ChunkEra.blockGroup("minecraft:deepslate_copper_ore"))
        assertEquals(ChunkEra.NEWER_BLOCK, ChunkEra.blockGroup("minecraft:dead_brain_coral_wall_fan"))
        assertEquals(0, ChunkEra.blockGroup("minecraft:air"))
        // Only ever in place of stone, never of deepslate, so they would bias the fade.
        assertEquals(0, ChunkEra.blockGroup("minecraft:andesite"))
        assertEquals(0, ChunkEra.blockGroup("minecraft:granite"))
        assertEquals(ChunkEra.STONE, ChunkEra.blockGroup("minecraft:iron_ore"))
        assertEquals(ChunkEra.B_OTHER, ChunkEra.biomeGroup("minecraft:plains"))
        assertEquals(ChunkEra.B_RETAINED, ChunkEra.biomeGroup("minecraft:deep_dark"))
    }
}
