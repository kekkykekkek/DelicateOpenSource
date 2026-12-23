package dev.delicate.module.modules.render

import net.minecraft.resources.ResourceKey
import net.minecraft.world.entity.Pose
import net.minecraft.world.item.enchantment.Enchantments
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NametagsTest {
    /** Minecraft's own font: most letters and digits take 6 with their gap, a space 4, a few narrow letters less. */
    private val vanilla: (String) -> Int = { text ->
        text.sumOf { c ->
            when (c) {
                ' ', 't', 'I' -> 4
                'i' -> 2
                'l' -> 3
                'f', 'k' -> 5
                else -> 6
            }
        }
    }

    /** An 18 wide cell (16 without the percent row) read in the tags' text units at their 0.55 scale. */
    private val column = (18 / 0.55f).toInt()

    private fun wrap(vararg tags: String) = Nametags.wrapTags(tags.toList(), column, 3, vanilla)

    @Test
    fun `gliding with an elytra is not crawling`() {
        assertFalse(Nametags.crawling(Pose.FALL_FLYING, inWater = false))
    }

    @Test
    fun `a riptide spin and sleeping are not crawling`() {
        assertFalse(Nametags.crawling(Pose.SPIN_ATTACK, inWater = false))
        assertFalse(Nametags.crawling(Pose.SLEEPING, inWater = false))
    }

    @Test
    fun `flat on land because there is no room to stand is crawling`() {
        assertTrue(Nametags.crawling(Pose.SWIMMING, inWater = false))
    }

    @Test
    fun `swimming in water, standing and crouching are not crawling`() {
        assertFalse(Nametags.crawling(Pose.SWIMMING, inWater = true))
        assertFalse(Nametags.crawling(Pose.STANDING, inWater = false))
        assertFalse(Nametags.crawling(Pose.CROUCHING, inWater = false))
    }

    @Test
    fun `no pose but swimming out of water is crawling`() {
        for (pose in Pose.entries) {
            for (inWater in listOf(false, true)) {
                assertEquals(pose == Pose.SWIMMING && !inWater, Nametags.crawling(pose, inWater), "$pose, in water $inWater")
            }
        }
    }

    @Test
    fun `tags that fit stay on one line`() {
        assertEquals(listOf("P4 U3"), wrap("P4", "U3"))
    }

    @Test
    fun `a long set wraps onto more lines, none wider than the cell`() {
        val lines = wrap("P4", "U3", "M", "Re3", "Aq")
        assertEquals(listOf("P4 U3", "M Re3", "Aq"), lines)
        lines.forEach { assertTrue(vanilla(it) <= column, "$it is ${vanilla(it)} wide, the cell $column") }
    }

    @Test
    fun `past three lines the rest are left off whole, from the end`() {
        assertEquals(listOf("P4 U3", "M FF4", "DS3"), wrap("P4", "U3", "M", "FF4", "DS3", "SS3", "FW2", "Bnd", "Van"))
    }

    @Test
    fun `a tag too wide for any line gets one to itself`() {
        assertEquals(listOf("P4", "S32767", "U3 M"), wrap("P4", "S32767", "U3", "M"))
    }

    @Test
    fun `a narrow cell takes one tag a line, still at most three`() {
        assertEquals(listOf("P4", "U3", "M"), Nametags.wrapTags(listOf("P4", "U3", "M", "Th3"), 10, 3, vanilla))
    }

    @Test
    fun `no tags, no lines`() {
        assertEquals(emptyList(), wrap())
    }

    @Test
    fun `protection leads and the curses come last`() {
        val tags = Nametags.rankedTags(listOf("vanishing_curse" to 1, "thorns" to 3, "mending" to 1, "unbreaking" to 3, "protection" to 4))
        assertEquals(listOf("P4", "U3", "M", "Th3", "Van"), tags)
    }

    @Test
    fun `another mod's enchantments come after every listed one, by id`() {
        val tags = Nametags.rankedTags(listOf("vampirism" to 2, "binding_curse" to 1, "aqua_affinity" to 1, "lifesteal" to 1))
        assertEquals(listOf("Aq", "Bnd", "Li", "Va2"), tags)
    }

    @Test
    fun `a full boot set keeps its protection when the lines run out`() {
        val boots = listOf("swift_sneak" to 3, "frost_walker" to 2, "soul_speed" to 3, "depth_strider" to 3, "feather_falling" to 4) +
            listOf("vanishing_curse" to 1, "binding_curse" to 1, "mending" to 1, "unbreaking" to 3, "protection" to 4)
        assertEquals(listOf("P4 U3", "M FF4", "DS3"), Nametags.wrapTags(Nametags.rankedTags(boots), column, 3, vanilla))
    }

    @Test
    fun `every vanilla enchantment has its own place in the order`() {
        val ids = Enchantments::class.java.fields.mapNotNull { (it.get(null) as? ResourceKey<*>)?.identifier()?.path }
        assertTrue(ids.size >= 40, "only ${ids.size} enchantments found")
        for (id in ids) {
            // One the order does not know ties with this unknown id and sorts after it; a known one always comes first.
            assertEquals("Aa", Nametags.rankedTags(listOf("aaa" to 1, id to 1))[1], "$id has no place in the order")
        }
    }
}
