package dev.delicate.util.player

/** The buttons InventoryTweaks puts beside an open container, in the order they stand. */
enum class ContainerAction(
    val label: String,
) {
    STEAL("Steal"),
    DUMP("Dump"),
    DROP("Drop"),
    DROP_INV("Drop Inv"),
    ;

    /** Whether the action throws items on the ground rather than moving them. */
    val throws: Boolean get() = this == DROP || this == DROP_INV
}

/** Where a slot of an open container screen belongs. */
enum class SlotArea {
    /** The container's own slots. */
    CONTAINER,

    /** Your inventory above the hotbar. */
    MAIN,

    HOTBAR,

    /** Armour, offhand and the other equipment slots. */
    EQUIPMENT,
    ;

    companion object {
        private const val HOTBAR_SIZE = 9
        private const val INVENTORY_SIZE = 36

        /** The area of slot [index] of your own inventory: 0-8 hotbar, 9-35 main, the rest equipment. */
        fun ofInventory(index: Int): SlotArea = when (index) {
            in 0 until HOTBAR_SIZE -> HOTBAR
            in HOTBAR_SIZE until INVENTORY_SIZE -> MAIN
            else -> EQUIPMENT
        }
    }
}

/**
 * One slot as the buttons see it: [index] in the screen's menu, and [item] null when empty. [output] marks a container
 * slot nothing can be put into, such as a crafting result.
 */
class ButtonSlot<T>(
    val index: Int,
    val area: SlotArea,
    val item: T?,
    val output: Boolean = false,
)

/** The settings one press of a button follows. */
class ButtonRules<T>(
    /** The action's whitelist switch: while it is on, only [listed] items move. */
    val whitelist: Boolean,
    val listed: (T) -> Boolean,
    /** Anti Drop's Protected Items: never thrown, whatever the whitelist says. */
    val protected: (T) -> Boolean,
    /** Drop Inv also empties the hotbar. */
    val dropHotbar: Boolean,
)

/** Which slots each button works through. Kept free of the game's own classes, so it can be tested on its own. */
object ContainerButtons {
    /** The slots [action] works through, in menu order. */
    fun <T> pick(
        action: ContainerAction,
        slots: List<ButtonSlot<T>>,
        rules: ButtonRules<T>,
    ): List<Int> = slots.filter { wants(action, it, rules) }.map { it.index }

    /** Whether [action] takes [slot] as it is now. */
    fun <T> wants(
        action: ContainerAction,
        slot: ButtonSlot<T>,
        rules: ButtonRules<T>,
    ): Boolean {
        val item = slot.item ?: return false
        // Throwing a crafting or trading result would craft or trade first, so Drop leaves outputs alone.
        val from =
            when (action) {
                ContainerAction.STEAL -> slot.area == SlotArea.CONTAINER
                ContainerAction.DROP -> slot.area == SlotArea.CONTAINER && !slot.output
                ContainerAction.DUMP -> slot.area == SlotArea.MAIN || slot.area == SlotArea.HOTBAR
                ContainerAction.DROP_INV -> slot.area == SlotArea.MAIN || (rules.dropHotbar && slot.area == SlotArea.HOTBAR)
            }
        if (!from) return false
        if (rules.whitelist && !rules.listed(item)) return false
        return !(action.throws && rules.protected(item))
    }
}

/** A button's place on screen, in GUI pixels. */
data class ButtonBox(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    fun overlaps(other: ButtonBox): Boolean = x < other.x + other.width && other.x < x + width && y < other.y + other.height && other.y < y + height
}

/** Where the buttons go beside a container's panel, clear of its title and slots. */
object ButtonLayout {
    /** Wide enough for "Drop Inv" with room to spare. */
    const val WIDTH = 52
    const val HEIGHT = 16
    const val GAP = 2

    /** Between the pair that moves items and the pair that throws them. */
    const val GROUP_GAP = 6

    /**
     * The places of [count] buttons for a panel at [left], [top] of [panelWidth] by [panelHeight], on a screen of
     * [screenWidth] by [screenHeight]: a column to the right, else a row above, else a row below. Null when none fits.
     */
    fun place(
        screenWidth: Int,
        screenHeight: Int,
        left: Int,
        top: Int,
        panelWidth: Int,
        panelHeight: Int,
        count: Int,
    ): List<ButtonBox>? {
        if (count <= 0) return emptyList()
        val column = offsets(count, HEIGHT)
        val columnHeight = column.last() + HEIGHT
        val columnX = left + panelWidth + GAP
        if (columnX >= 0 && columnX + WIDTH <= screenWidth && columnHeight <= screenHeight) {
            val y = top.coerceIn(0, screenHeight - columnHeight)
            return column.map { ButtonBox(columnX, y + it, WIDTH, HEIGHT) }
        }
        val row = offsets(count, WIDTH)
        val rowWidth = row.last() + WIDTH
        if (rowWidth > screenWidth) return null
        val x = left.coerceIn(0, screenWidth - rowWidth)
        val above = top - GAP - HEIGHT
        val below = top + panelHeight + GAP
        val y =
            when {
                above >= 0 -> above
                below + HEIGHT <= screenHeight -> below
                else -> return null
            }
        return row.map { ButtonBox(x + it, y, WIDTH, HEIGHT) }
    }

    /** Where each button starts along its line, a [size] apart plus a gap: the wider one between the pairs. */
    private fun offsets(
        count: Int,
        size: Int,
    ): List<Int> = (0 until count).map { i -> i * (size + GAP) + (i / 2) * (GROUP_GAP - GAP) }
}
