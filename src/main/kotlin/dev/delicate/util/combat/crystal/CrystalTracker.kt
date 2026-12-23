package dev.delicate.util.combat.crystal

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.EntitiesRemovedEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.util.combat.NetworkModel
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.phys.Vec3

enum class CrystalState {
    STANDING,

    /** Hit, and waiting for the server to remove it. */
    BREAK_SENT,

    /** Hit too often to no effect; left alone for a while, then tried again. */
    STUCK,
    GONE,
}

/** Every crystal near the player as a small state machine. */
object CrystalTracker : Resettable {
    private val mc get() = Minecraft.getInstance()

    class Tracked(
        val id: Int,
    ) {
        var entity: EndCrystal? = null
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var base = 0L
        var state = CrystalState.STANDING
        var seenMs = 0L
        var seenTick = 0L
        var attackMs = 0L
        var attackTick = 0L
        var attempts = 0

        val position: Vec3 get() = Vec3(x, y, z)
    }

    private val crystals = Int2ObjectOpenHashMap<Tracked>()

    private val liveBuffer = ArrayList<EndCrystal>(32)
    private var tick = 0L

    /** Hits on one crystal before giving up on it. */
    var maxAttempts = 3

    val live: List<EndCrystal> get() = liveBuffer

    fun init() {
        EventBus.on<EntitySpawnEvent> { event ->
            val crystal = event.entity as? EndCrystal ?: return@on
            observe(crystal)
        }
        EventBus.on<EntitiesRemovedEvent> { event ->
            for (i in 0 until event.ids.size) removed(event.ids.getInt(i))
        }
    }

    /** Start of tick: fresh entity list, then expire hits the server never confirmed. */
    fun update() {
        val world = mc.level ?: return
        val player = mc.player ?: return
        tick++
        liveBuffer.clear()
        for (entity in world.getEntitiesOfClass(EndCrystal::class.java, player.boundingBox.inflate(TRACK_RANGE)) { it.isAlive }) {
            val tracked = observe(entity)
            if (tracked.state != CrystalState.GONE) liveBuffer.add(entity)
        }

        val confirm = NetworkModel.confirmTicks()
        val iterator = crystals.int2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val t = iterator.next().value
            val entity = t.entity
            if (entity == null || !entity.isAlive || entity.isRemoved) {
                if (tick - t.seenTick > MEMORY_TICKS) iterator.remove() else t.state = CrystalState.GONE
                continue
            }
            if (t.state == CrystalState.BREAK_SENT && tick - t.attackTick >= confirm) {
                if (t.attempts >= maxAttempts) {
                    t.state = CrystalState.STUCK
                    NetworkModel.onDesync(NetworkModel.Desync.STUCK_CRYSTAL)
                } else {
                    t.state = CrystalState.STANDING
                }
            } else if (t.state == CrystalState.STUCK && tick - t.attackTick > STUCK_RETRY_TICKS) {
                t.attempts = 0
                t.state = CrystalState.STANDING
            }
        }
    }

    private fun observe(entity: EndCrystal): Tracked {
        val existing = crystals.get(entity.id)
        if (existing != null) {
            existing.entity = entity
            existing.x = entity.x
            existing.y = entity.y
            existing.z = entity.z
            existing.seenTick = tick
            if (existing.state == CrystalState.GONE) existing.state = CrystalState.STANDING
            return existing
        }
        val t = Tracked(entity.id)
        t.entity = entity
        t.x = entity.x
        t.y = entity.y
        t.z = entity.z
        t.base = BlockPos.containing(entity.x, entity.y - 1, entity.z).asLong()
        t.seenMs = System.currentTimeMillis()
        t.seenTick = tick
        crystals.put(entity.id, t)
        return t
    }

    private fun removed(id: Int) {
        val t = crystals.get(id) ?: return
        if (t.state == CrystalState.BREAK_SENT) NetworkModel.onPopConfirmed(t.attackMs)
        t.state = CrystalState.GONE
        t.entity = null
    }

    fun noteAttack(crystal: EndCrystal) {
        val t = crystals.get(crystal.id) ?: observe(crystal)
        t.state = CrystalState.BREAK_SENT
        t.attackMs = System.currentTimeMillis()
        t.attackTick = tick
        t.attempts++
    }

    fun get(id: Int): Tracked? = crystals.get(id)

    fun state(id: Int): CrystalState = crystals.get(id)?.state ?: CrystalState.STANDING

    /** Whether a hit on this crystal can be sent now. */
    fun attackable(id: Int): Boolean = when (state(id)) {
        CrystalState.STANDING -> true
        else -> false
    }

    override fun onReset(reason: ResetReason) {
        crystals.clear()
        liveBuffer.clear()
    }

    private const val TRACK_RANGE = 14.0
    private const val MEMORY_TICKS = 40L
    private const val STUCK_RETRY_TICKS = 40L
}
