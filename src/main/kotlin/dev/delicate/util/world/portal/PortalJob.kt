package dev.delicate.util.world.portal

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.phys.Vec3

/** Everything AutoPortal knows about the build under way. Each job starts from a new one, so nothing carries over. */
class PortalJob {
    var plan: PortalPlan? = null

    /** The world and the player the plan was made for; going through the portal or dying ends the job. */
    var level: Level? = null
    var player: LocalPlayer? = null

    /** Throwaway blocks this module put down and what each was, so clean-up only digs its own. */
    val placed = LinkedHashMap<BlockPos, Block>()

    /** The blocks stacked under you to climb, lowest first. */
    val tower = ArrayList<BlockPos>()

    /** Placements sent into each cell. A cell the server keeps emptying is protected. */
    val attempts = HashMap<BlockPos, Int>()

    /** Until this tick the server may still show the stack in your offhand after a Swap mid-air click. */
    var swapSettlesAt = -1

    val missing = ArrayList<BlockPos>(32)
    val obstacles = ArrayList<BlockPos>(32)

    var placeCooldown = 0

    var lit = false
    var lightsSent = 0

    /** The job ended short of a portal and said why; all that's left is taking its blocks back down. */
    var windingDown = false
    var lightWait = 0

    var digTarget: BlockPos? = null
    var digTicks = 0

    /** The cell you stood in when the current climb step began. */
    var climbCell: BlockPos? = null
    var climbJumps = 0

    // Set at the start of the tick, read by the input hook later in the same tick.
    var holdStill = false
    var jumpNow = false
    var walkTarget: Vec3? = null

    var walkTicks = 0
    var portalTicks = 0

    /** Why nothing happened this tick; said in chat once it has lasted a while. */
    var waitReason: String? = null
    var waitingFor: String? = null
    var waitTicks = 0

    var stage = ""

    /** Digging turns your head for real; this remembers to hand the camera back once it stops. */
    var turnedHead = false
    var handBackTick = Int.MIN_VALUE
    var handingBack = false
}
