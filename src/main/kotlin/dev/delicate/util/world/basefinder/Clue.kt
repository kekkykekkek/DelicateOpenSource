package dev.delicate.util.world.basefinder

/**
 * Every sign of players BaseFinder scores, with its default points, how many of it one area may count, and whether the
 * world can generate it. [strict] is the usual answer; the scanner overrides it where the place decides (a hopper in a
 * trial chamber, a bed in the Overworld). Checked against 26.3's structure templates and world generation.
 */
enum class Clue(
    /** The setting's name. */
    val label: String,
    val one: String,
    val many: String,
    val page: Page,
    /** Default points for each one. */
    val weight: Int,
    /** Most of it one area counts, so a wall of signs cannot outweigh everything else. */
    val cap: Int,
    /** True when the world never makes it, so one is proof of players on its own. */
    val strict: Boolean,
    /** The setting's description, in plain words. */
    val help: String,
) {
    SHULKER(
        "Shulker Boxes",
        "shulker box",
        "shulker boxes",
        Page.BLOCKS,
        4,
        16,
        true,
        "Points for each shulker box. The world never generates them",
    ),
    ENDER_CHEST(
        "Ender Chests",
        "ender chest",
        "ender chests",
        Page.BLOCKS,
        3,
        4,
        true,
        "Points for each ender chest. Only End ships generate them, so those in the End are left out",
    ),
    BEACON("Beacons", "beacon", "beacons", Page.BLOCKS, 8, 4, true, "Points for each beacon. The world never generates them"),
    ENCHANTING(
        "Enchanting Tables",
        "enchanting table",
        "enchanting tables",
        Page.BLOCKS,
        4,
        2,
        true,
        "Points for each enchanting table. The world never generates them",
    ),
    CRAFTER("Crafters", "crafter", "crafters", Page.BLOCKS, 3, 4, true, "Points for each crafter. The world never generates them"),
    HOPPER(
        "Hoppers",
        "hopper",
        "hoppers",
        Page.BLOCKS,
        3,
        10,
        true,
        "Points for each hopper or dropper. Trial chambers generate hoppers, so hoppers in a chunk of one are left out",
    ),
    BREWING(
        "Brewing Stands",
        "brewing stand",
        "brewing stands",
        Page.BLOCKS,
        2,
        4,
        false,
        "Points for each brewing stand. Igloos, villages and End ships have them, so they add points but prove nothing alone",
    ),
    BED(
        "Beds",
        "bed",
        "beds",
        Page.BLOCKS,
        1,
        10,
        false,
        "Points for each bed. Villages, igloos and trial chambers have beds; one in the Nether or the End was always placed",
    ),
    SIGN(
        "Signs",
        "sign",
        "signs",
        Page.BLOCKS,
        3,
        10,
        true,
        "Points for each written sign, or any sign the world never makes. The igloo's arrow sign and a taiga house's blank " +
            "one are left out",
    ),
    BANNER(
        "Banners",
        "banner",
        "banners",
        Page.BLOCKS,
        2,
        8,
        true,
        "Points for each banner. Standing banners are never generated; wall banners hang in outposts, villages, mansions " +
            "and End cities, so those add points but prove nothing",
    ),
    PLACED(
        "Placed Blocks",
        "placed block",
        "placed blocks",
        Page.BLOCKS,
        2,
        12,
        true,
        "Points for each block the world never generates: anvils, iron, emerald and netherite blocks, pistons, observers, " +
            "slime and honey, lodestones, respawn anchors, concrete, mob heads, lit furnaces and more",
    ),
    HIGH(
        "Sky Blocks",
        "block in the sky",
        "blocks in the sky",
        Page.WORLD,
        1,
        8,
        true,
        "Points for each block at or above Sky Height in the Overworld, where terrain never reaches",
    ),
    ROOF(
        "Nether Roof",
        "block on the Nether roof",
        "blocks on the Nether roof",
        Page.WORLD,
        1,
        8,
        true,
        "Points for each block above the Nether's bedrock roof",
    ),
    BEDROCK(
        "Stray Bedrock",
        "stray bedrock",
        "stray bedrock",
        Page.WORLD,
        3,
        6,
        true,
        "Points for each bedrock block away from the world's floor and the Nether roof",
    ),
    PORTAL(
        "Portals",
        "lit portal",
        "lit portals",
        Page.WORLD,
        2,
        4,
        true,
        "Points for each lit nether portal or opened End portal: someone came through here",
    ),
    HIDDEN_PORTAL(
        "Hidden Portals",
        "hidden portal",
        "hidden portals",
        Page.WORLD,
        4,
        3,
        true,
        "Extra points for a lit nether portal buried underground or standing on the Nether roof",
    ),
    BUBBLES(
        "Bubble Lifts",
        "bubble lift",
        "bubble lifts",
        Page.WORLD,
        4,
        4,
        true,
        "Points for each rising bubble column. Soul sand lifts are player-made; magma's sinking columns are natural and " +
            "left out",
    ),
    SPAWNER_USED(
        "Used Spawners",
        "used spawner",
        "used spawners",
        Page.WORLD,
        3,
        4,
        true,
        "Points for each spawner whose timer has moved, so a player has stood near it. Ones you went near are left out",
    ),
    TRIAL_USED(
        "Woken Trial Spawners",
        "woken trial spawner",
        "woken trial spawners",
        Page.WORLD,
        1,
        2,
        true,
        "Points for each trial spawner that is fighting, cooling down or ominous: a player set it off. Kept small, as a " +
            "raided chamber is a visit, not a base",
    ),
    SPAWNER_GONE(
        "Missing Spawners",
        "missing spawner",
        "missing spawners",
        Page.WORLD,
        4,
        3,
        true,
        "Points for a dungeon whose spawner was mined, or a mineshaft spider corridor dug through with no spawner left " +
            "(that one can rarely be natural)",
    ),
    CAVE_DIG(
        "Dug Tunnels",
        "dug tunnel",
        "dug tunnels",
        Page.WORLD,
        2,
        4,
        false,
        "Points for each straight tunnel of plain air dug into cave air, at least one by two across and five long. Cave " +
            "air only generates in land made in 1.13 or later (since 1.18 just in structures, and in Nether tunnels up to " +
            "26.2). Single holes are left out, as the world leaves those itself where structures cut its caves",
    ),
    PORTAL_HOLE(
        "Removed Portals",
        "removed portal",
        "removed portals",
        Page.WORLD,
        6,
        2,
        true,
        "Points for a portal-shaped sheet of plain air inside cave air, where a portal once stood",
    ),
    ITEM_FRAME(
        "Item Frames",
        "item frame",
        "item frames",
        Page.ENTITIES,
        3,
        8,
        true,
        "Points for each item frame. Only End ships generate them, so the End's empty and elytra frames are left out",
    ),
    PEARL(
        "Pearl Stasis",
        "held pearl",
        "held pearls",
        Page.ENTITIES,
        6,
        4,
        true,
        "Points for each ender pearl that stays still, as in a stasis chamber. Your own pearls are left out",
    ),
    NAMED(
        "Named Mobs",
        "named mob",
        "named mobs",
        Page.ENTITIES,
        3,
        6,
        true,
        "Points for each mob or armor stand with a name. Your own pets and anything you ride are left out",
    ),
    TRADED(
        "Traded Villagers",
        "traded villager",
        "traded villagers",
        Page.ENTITIES,
        3,
        8,
        true,
        "Points for each villager above novice level: someone has traded with it",
    ),
    CROWD(
        "Crowds",
        "crowd",
        "crowds",
        Page.ENTITIES,
        4,
        2,
        false,
        "Points for a chunk holding Crowd Size or more animals, villagers, minecarts, boats or armor stands, like a farm " +
            "or a trading hall",
    ),
    ;

    fun word(count: Int) = if (count == 1) one else many

    /** Which settings page holds the clue's weight. */
    enum class Page { BLOCKS, WORLD, ENTITIES }

    companion object {
        val COUNT = entries.size

        private val byName = entries.associateBy { it.name }

        /** The clue saved under [name], or null for one an older or newer build named differently. */
        fun named(name: String): Clue? = byName[name]
    }
}
