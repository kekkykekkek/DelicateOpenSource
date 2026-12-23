package dev.delicate.util.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContainerButtonsTest {
    /**
     * A small chest screen: container slots 0-3 (slot 3 an output), then the player's main inventory at 4-7 and hotbar
     * at 8-10. Armour and offhand at 11-12 only show that they are never touched.
     */
    private val slots =
        listOf<ButtonSlot<String>>(
            ButtonSlot(0, SlotArea.CONTAINER, "diamond"),
            ButtonSlot(1, SlotArea.CONTAINER, "cobblestone"),
            ButtonSlot(2, SlotArea.CONTAINER, null),
            ButtonSlot(3, SlotArea.CONTAINER, "totem", output = true),
            ButtonSlot(4, SlotArea.MAIN, "totem"),
            ButtonSlot(5, SlotArea.MAIN, "rotten_flesh"),
            ButtonSlot(6, SlotArea.MAIN, null),
            ButtonSlot(7, SlotArea.MAIN, "diamond"),
            ButtonSlot(8, SlotArea.HOTBAR, "sword"),
            ButtonSlot(9, SlotArea.HOTBAR, "rotten_flesh"),
            ButtonSlot(10, SlotArea.HOTBAR, "totem"),
            ButtonSlot(11, SlotArea.EQUIPMENT, "helmet"),
            ButtonSlot(12, SlotArea.EQUIPMENT, "rotten_flesh"),
        )

    private fun rules(
        whitelist: Boolean = false,
        listed: Set<String> = emptySet(),
        protected: Set<String> = emptySet(),
        dropHotbar: Boolean = false,
    ) = ButtonRules<String>(whitelist, { it in listed }, { it in protected }, dropHotbar)

    private fun pick(
        action: ContainerAction,
        rules: ButtonRules<String> = rules(),
    ) = ContainerButtons.pick(action, slots, rules)

    @Test
    fun `steal takes every filled container slot, and nothing of yours`() {
        assertEquals(listOf(0, 1, 3), pick(ContainerAction.STEAL))
    }

    @Test
    fun `steal with its whitelist on takes only the listed items, and none with an empty list`() {
        assertEquals(listOf(0), pick(ContainerAction.STEAL, rules(whitelist = true, listed = setOf("diamond", "rotten_flesh"))))
        assertEquals(emptyList(), pick(ContainerAction.STEAL, rules(whitelist = true)))
        // The list does nothing while the whitelist is off.
        assertEquals(listOf(0, 1, 3), pick(ContainerAction.STEAL, rules(listed = setOf("diamond"))))
    }

    @Test
    fun `steal and dump ignore Protected Items, which only stop throws`() {
        val guarded = rules(protected = setOf("totem", "diamond"))
        assertEquals(listOf(0, 1, 3), pick(ContainerAction.STEAL, guarded))
        assertEquals(listOf(4, 5, 7, 8, 9, 10), pick(ContainerAction.DUMP, guarded))
    }

    @Test
    fun `dump moves your main inventory and hotbar, never the container or your equipment`() {
        assertEquals(listOf(4, 5, 7, 8, 9, 10), pick(ContainerAction.DUMP))
        // Drop Hotbar is Drop Inv's alone.
        assertEquals(listOf(4, 5, 7, 8, 9, 10), pick(ContainerAction.DUMP, rules(dropHotbar = true)))
    }

    @Test
    fun `dump with its whitelist on moves only the listed items`() {
        assertEquals(listOf(5, 9), pick(ContainerAction.DUMP, rules(whitelist = true, listed = setOf("rotten_flesh", "cobblestone"))))
    }

    @Test
    fun `drop throws the container's items but never takes from an output`() {
        assertEquals(listOf(0, 1), pick(ContainerAction.DROP))
        assertEquals(listOf(1), pick(ContainerAction.DROP, rules(whitelist = true, listed = setOf("cobblestone", "rotten_flesh"))))
    }

    @Test
    fun `drop never throws a protected item, even one on its own list`() {
        assertEquals(listOf(1), pick(ContainerAction.DROP, rules(protected = setOf("diamond"))))
        assertEquals(emptyList(), pick(ContainerAction.DROP, rules(whitelist = true, listed = setOf("diamond"), protected = setOf("diamond"))))
    }

    @Test
    fun `drop inv throws your main inventory and leaves the hotbar, armour and offhand`() {
        assertEquals(listOf(4, 5, 7), pick(ContainerAction.DROP_INV))
    }

    @Test
    fun `drop inv takes the hotbar too with Drop Hotbar on, and still never your equipment`() {
        assertEquals(listOf(4, 5, 7, 8, 9, 10), pick(ContainerAction.DROP_INV, rules(dropHotbar = true)))
    }

    @Test
    fun `drop inv keeps protected items whatever the Drop list says`() {
        val guarded = setOf("totem")
        assertEquals(listOf(5, 7), pick(ContainerAction.DROP_INV, rules(protected = guarded)))
        assertEquals(listOf(5, 7, 8, 9), pick(ContainerAction.DROP_INV, rules(protected = guarded, dropHotbar = true)))
        val listed = rules(whitelist = true, listed = setOf("totem", "rotten_flesh"), protected = guarded, dropHotbar = true)
        assertEquals(listOf(5, 9), pick(ContainerAction.DROP_INV, listed))
    }

    @Test
    fun `drop inv with its whitelist on throws only the listed items, from the main inventory unless Drop Hotbar is on`() {
        assertEquals(listOf(5), pick(ContainerAction.DROP_INV, rules(whitelist = true, listed = setOf("rotten_flesh"))))
        assertEquals(listOf(5, 9), pick(ContainerAction.DROP_INV, rules(whitelist = true, listed = setOf("rotten_flesh"), dropHotbar = true)))
    }

    @Test
    fun `a slot is checked again as it is now`() {
        val emptied = ButtonSlot<String>(0, SlotArea.CONTAINER, null)
        assertFalse(ContainerButtons.wants(ContainerAction.STEAL, emptied, rules()))
        assertTrue(ContainerButtons.wants(ContainerAction.STEAL, ButtonSlot(0, SlotArea.CONTAINER, "dirt"), rules()))
    }

    @Test
    fun `your inventory's slot numbers map to hotbar, main and equipment`() {
        assertEquals(SlotArea.HOTBAR, SlotArea.ofInventory(0))
        assertEquals(SlotArea.HOTBAR, SlotArea.ofInventory(8))
        assertEquals(SlotArea.MAIN, SlotArea.ofInventory(9))
        assertEquals(SlotArea.MAIN, SlotArea.ofInventory(35))
        // Feet, legs, chest and head at 36-39, the offhand at 40, then body armour and saddle.
        for (index in 36..42) assertEquals(SlotArea.EQUIPMENT, SlotArea.ofInventory(index))
    }

    /** The panels the buttons stand beside, as each screen sizes it. */
    private val panels = mapOf("54-slot chest" to (176 to 222), "shulker box" to (176 to 167), "hopper" to (176 to 133), "dispenser" to (176 to 166))

    private fun centred(
        screenWidth: Int,
        screenHeight: Int,
        panelWidth: Int,
        panelHeight: Int,
    ) = ButtonLayout.place(screenWidth, screenHeight, (screenWidth - panelWidth) / 2, (screenHeight - panelHeight) / 2, panelWidth, panelHeight, 4)

    private fun assertClear(
        boxes: List<ButtonBox>,
        screenWidth: Int,
        screenHeight: Int,
        panel: ButtonBox,
        what: String,
    ) {
        assertEquals(4, boxes.size, what)
        for ((i, box) in boxes.withIndex()) {
            assertTrue(box.x >= 0 && box.y >= 0 && box.x + box.width <= screenWidth && box.y + box.height <= screenHeight, "$what: button $i off screen at $box")
            assertFalse(box.overlaps(panel), "$what: button $i covers the panel at $box")
            for (other in boxes.drop(i + 1)) assertFalse(box.overlaps(other), "$what: buttons overlap at $box and $other")
        }
    }

    @Test
    fun `the four buttons stand in a column right of every container, at every screen size a GUI scale gives`() {
        // A GUI scale never leaves less than 320 by 240; these go well past what any scale gives on a big monitor.
        for ((name, size) in panels) {
            val (panelWidth, panelHeight) = size
            for (screenWidth in 320..1000 step 7) {
                for (screenHeight in 240..700 step 11) {
                    val boxes = assertNotNull(centred(screenWidth, screenHeight, panelWidth, panelHeight), "$name at ${screenWidth}x$screenHeight")
                    val left = (screenWidth - panelWidth) / 2
                    val top = (screenHeight - panelHeight) / 2
                    val what = "$name at ${screenWidth}x$screenHeight"
                    assertClear(boxes, screenWidth, screenHeight, ButtonBox(left, top, panelWidth, panelHeight), what)
                    assertTrue(boxes.all { it.x == left + panelWidth + ButtonLayout.GAP }, "$what: not one column right of the panel")
                    assertEquals(top, boxes.first().y, "$what: the column starts level with the panel's top")
                }
            }
        }
    }

    @Test
    fun `the column puts the throwing pair a little apart from the moving pair`() {
        val boxes = assertNotNull(centred(427, 240, 176, 222))
        assertEquals(listOf(9, 27, 49, 67), boxes.map { it.y })
        assertTrue(boxes.all { it.width == ButtonLayout.WIDTH && it.height == ButtonLayout.HEIGHT })
    }

    @Test
    fun `with no room on the right the buttons go in a row above the panel, then below it`() {
        // A crafting table with its recipe book open on the smallest screen: the panel sits right of the book.
        val left = 177 + (427 - 176 - 200) / 2
        val above = assertNotNull(ButtonLayout.place(427, 240, left, 37, 176, 166, 4))
        assertClear(above, 427, 240, ButtonBox(left, 37, 176, 166), "recipe book open")
        assertTrue(above.all { it.y == 37 - ButtonLayout.GAP - ButtonLayout.HEIGHT })

        // A panel flush with the top, with room underneath only.
        val below = assertNotNull(ButtonLayout.place(320, 400, 22, 0, 276, 166, 4))
        assertClear(below, 320, 400, ButtonBox(22, 0, 276, 166), "room below only")
        assertTrue(below.all { it.y == 166 + ButtonLayout.GAP })
    }

    @Test
    fun `with room nowhere the buttons hide rather than cover the panel`() {
        // A beacon's panel on the smallest screen leaves no room right, above or below.
        assertNull(centred(320, 240, 230, 219))
    }
}
