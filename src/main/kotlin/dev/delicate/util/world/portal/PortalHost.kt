package dev.delicate.util.world.portal

import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level

/** What AutoPortal's helpers call back into: the job under way, its messages, and its digging and placing. */
interface PortalHost {
    val job: PortalJob

    /** Notes what it waits on, said in chat if it lasts. */
    fun waitFor(reason: String)

    /** Ends the job short of a portal, after taking its throwaway blocks back down. */
    fun windDown(message: String)

    fun stop(message: String)

    fun mine(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    )

    fun stopDigging()

    /** Places with [slot], in Place Mode unless [mode] says otherwise; [remember] marks a throwaway block to dig back out. */
    fun place(
        target: PlacementTarget,
        slot: Int?,
        remember: Boolean,
        mode: PlaceMode? = null,
        then: (() -> Unit)? = null,
    )
}
