package dev.delicate.util.anticheat

/** Server rules the shared interaction utilities obey. */
object AntiCheatConfig {
    enum class Mining {
        /** Vanilla timing: keep the break cooldown, never finish early. */
        VANILLA,

        /** Spend exactly the slack Grim's FastBreak balances allow. */
        GRIM,

        /** Vanilla timing plus Grim's experimental break checks. */
        STRICT,
    }

    /** The server runs Grim's `experimental-checks` (off in Grim's default config). */
    var experimental = false

    /** The server runs NoCheatPlus: its rate, reach and sight checks apply on top of Grim's rules. */
    var ncp = false

    enum class Direction { OFF, NCP, GRIM }

    /** Which face rules clicks obey: none, NoCheatPlus (visible face and aimed), or Grim (`PositionPlace`). */
    var direction = Direction.GRIM

    /** Only click faces the eye can see. */
    val strictDirection: Boolean get() = direction != Direction.OFF

    /**
     * The server is 2b2t, as [ServerRules] finds it. Its packet limiter and Paper placements apply whether or not the
     * AntiCheat module is on.
     */
    @Volatile
    var twoBeeTwoTee = false

    /** The server is 6b6t, as [ServerRules] finds it: it refuses a hit or a click on what you cannot see. */
    @Volatile
    var sixBeeSixTee = false

    /** Nothing is hit or clicked through a wall, at any range: NoCheatPlus's rule, and 6b6t's. */
    val noWallActions: Boolean get() = ncp || sixBeeSixTee

    /** The server is Paper (2b2t): a block in mid-air goes in by the offhand-swap click. */
    val paperPlacements: Boolean get() = paperChoice || twoBeeTwoTee

    /** Paper placements as the AntiCheat module chose them. */
    var paperChoice = false

    /** The punch packet after a hit; vanilla sends it. */
    var hitSwing = true

    /** Keep our own hotbar slot when the server tries to set one. */
    var noServerSlot = false

    /** Aim PACKET-mode placements properly; a stray look packet is an extra tick to Grim. */
    var aimedPlacements = true

    /** Only attack when the look ray meets the target (Grim `Hitboxes`/`Reach`). */
    var raytraceAttacks = true

    var mining = Mining.GRIM

    /** Swing every tick a block is being dug (Grim `NoSwingBreak`, experimental). */
    var miningSwing = true

    /** Share of Grim's 1000 ms FastBreak balance Grim mining may spend. 0.85 leaves 150 ms for ping jitter. */
    var breakMargin = 0.85f

    /** Interaction packets kept under [PacketLedger]'s sliding window. */
    val limiter: Boolean get() = limiterChoice || twoBeeTwoTee

    /** The limiter as the AntiCheat module chose it. */
    var limiterChoice = false
    var limitWindowMs = 310
    var interactLimit = 9
    var attackLimit = 0
    var actionLimit = 59
    var inventoryLimit = 5

    /** The AntiCheat module's choices back to their defaults; the server's own rules stay. */
    fun restoreDefaults() {
        experimental = false
        ncp = false
        direction = Direction.GRIM
        paperChoice = false
        hitSwing = true
        noServerSlot = false
        aimedPlacements = true
        raytraceAttacks = true
        mining = Mining.GRIM
        miningSwing = true
        breakMargin = 0.85f
        limiterChoice = false
        limitWindowMs = 310
        interactLimit = 9
        attackLimit = 0
        actionLimit = 59
        inventoryLimit = 5
    }

    /** One block, one entity and one kind of action per tick (Grim `MultiPlace`, `MultiInteractA`, `PacketOrderJ`). */
    val singleActionPerTick: Boolean get() = experimental
}
