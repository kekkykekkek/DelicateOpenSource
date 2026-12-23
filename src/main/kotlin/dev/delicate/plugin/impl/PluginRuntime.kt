package dev.delicate.plugin.impl

import dev.delicate.DelicateMod
import dev.delicate.config.ConfigManager
import dev.delicate.event.EventBus
import dev.delicate.event.events.AttackEvent
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.ConnectionDisconnectEvent
import dev.delicate.event.events.ConnectionJoinEvent
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PacketHandleEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.gui.HudEditor
import dev.delicate.module.ModuleManager
import dev.delicate.plugin.PluginContainer
import dev.delicate.plugin.PluginPermission
import dev.delicate.plugin.api.MovementInput
import dev.delicate.plugin.api.PluginHudPart
import dev.delicate.plugin.guard.Budget
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import java.util.Collections
import java.util.IdentityHashMap

/** Runs registered plugin modules from the game's events. */
object PluginRuntime {
    private class Part(
        val part: PluginHudPart,
        val element: HudEditor.HudElement,
    )

    private val adapters = ArrayList<PluginModuleAdapter>()
    private val events = ArrayList<EventsImpl>()

    /** Client ticks since start, for per-tick limits. */
    var ticks = 0L
        private set

    /** - Plugins' own sends skip plugin listeners, so they cannot loop */
    val sentByPlugins: MutableSet<Packet<*>> = Collections.newSetFromMap(IdentityHashMap())

    fun addEvents(e: EventsImpl) {
        hook()
        events += e
    }

    fun removeEvents(e: EventsImpl) {
        events -= e
    }
    private val parts = HashMap<PluginModuleAdapter, List<Part>>()
    private var hooked = false

    /** The client's record of plugin [String], which holds what it registers; none outside the game, as in tests. */
    var containerOf: (String) -> PluginContainer? = { null }

    fun register(adapter: PluginModuleAdapter) {
        hook()
        val container = containerOf(adapter.ctx.id)
        if (container != null) container.addModule(adapter) else ModuleManager.register(adapter)
        adapters += adapter
        parts[adapter] =
            adapter.api.hudParts.mapIndexed { i, part ->
                val element =
                    HudEditor.HudElement(
                        "${adapter.ctx.id}:${part.id}",
                        part.name,
                        HudEditor.HAnchor.LEFT,
                        HudEditor.VAnchor.TOP,
                        4,
                        40 + i * 14,
                    )
                element.isShown = { part.toggle.value && adapter.enabled }
                element.setShown = { shown ->
                    part.toggle.value = shown
                    if (shown && !adapter.enabled) adapter.enable()
                }
                HudEditor.register(element)
                container?.elements?.add(element)
                Part(part, element)
            }
    }

    /** Settings and places were taken aside by the client before the plugin's handle closed. */
    fun unregister(adapter: PluginModuleAdapter) {
        val own = parts.remove(adapter).orEmpty()
        if (adapter.enabled) adapter.disable()
        own.forEach { HudEditor.unregister(it.element) }
        ModuleManager.unregister(adapter)
        adapters -= adapter
    }

    private fun hook() {
        if (hooked) return
        hooked = true
        EventBus.on<ClientTickEvent> { tick() }
        EventBus.on<RenderHudEvent> { hud(it) }
        EventBus.on<RenderWorldEvent> { world(it) }
        EventBus.on<ConnectionJoinEvent> { each({ it.join }) { e, l -> e.ctx.call(Budget.EVENT) { l() } } }
        EventBus.on<ConnectionDisconnectEvent> { each({ it.leave }) { e, l -> e.ctx.call(Budget.EVENT) { l() } } }
        EventBus.on<PacketHandleEvent>(EventBus.Priority.LOWEST) { incoming(it) }
        EventBus.on<PacketSendEvent>(EventBus.Priority.LOWEST) { outgoing(it) }
        EventBus.on<MovementInputEvent>(EventBus.Priority.LOWEST) { input(it) }
        EventBus.on<AttackEvent>(EventBus.Priority.LOWEST) { attack(it) }
        ClientReceiveMessageEvents.CHAT.register { message, _, _, _, _ -> chat(message.string) }
        ClientReceiveMessageEvents.GAME.register { message, overlay -> if (!overlay) chat(message.string) }
    }

    /** Runs [action] for each listener in [pick] of each plugin, over copies. */
    private fun <L> each(
        pick: (EventsImpl) -> List<L>,
        action: (EventsImpl, L) -> Unit,
    ) {
        for (e in events.toList()) for (listener in pick(e).toList()) action(e, listener)
    }

    private fun incoming(event: PacketHandleEvent) {
        if (event.cancelled || events.none { it.packetIn.isNotEmpty() }) return
        each({ it.packetIn }) { e, listener ->
            val view = PacketViews.incoming(event.packet) ?: return@each
            e.ctx.call(Budget.EVENT) { listener(view) }
            view.close()
            if (view.cancelled && e.ctx.has(PluginPermission.PACKETS_MODIFY)) event.cancelled = true
        }
    }

    private fun outgoing(event: PacketSendEvent) {
        if (event.cancelled || !DelicateMod.mc.isSameThread) return
        val packet = event.replacement ?: event.packet
        if (sentByPlugins.remove(packet)) return
        if (packet !is ServerboundMovePlayerPacket || events.none { it.packetOut.isNotEmpty() }) return
        each({ it.packetOut }) { e, listener ->
            if (event.cancelled) return@each
            val current = event.replacement as? ServerboundMovePlayerPacket ?: packet
            val view = PacketViews.move(current)
            e.ctx.call(Budget.EVENT) { listener(view) }
            view.close()
            if (!e.ctx.has(PluginPermission.PACKETS_MODIFY)) return@each
            if (view.cancelled) {
                event.cancelled = true
            } else {
                view.replacement?.let { event.replacement = PacketViews.rebuild(current, it, view.replacementOnGround) }
            }
        }
    }

    private fun input(event: MovementInputEvent) {
        each({ it.input }) { e, listener ->
            val view = MovementInput(event)
            e.ctx.call(Budget.EVENT) { listener(view) }
            view.close()
        }
    }

    private fun attack(event: AttackEvent) {
        if (event.cancelled || events.none { it.attack.isNotEmpty() }) return
        val player = DelicateMod.mc.player ?: return
        each({ it.attack }) { e, listener ->
            val view = Views.entity(event.target, player)
            e.ctx.call(Budget.EVENT) { listener(view) }
        }
    }

    private fun chat(text: String) {
        if (events.none { it.chat.isNotEmpty() }) return
        val clean = Names.clean(text).take(1024)
        each({ it.chat }) { e, listener -> e.ctx.call(Budget.EVENT) { listener(clean) } }
    }

    private fun tick() {
        ticks++
        // - A send something else cancelled never comes back to be removed
        sentByPlugins.clear()
        each({ it.tick }) { e, listener -> e.ctx.call(Budget.TICK) { listener() } }
        for (adapter in adapters.toList()) {
            if (adapter.enabled) adapter.ctx.call(Budget.TICK) { adapter.api.onTick() }
        }
    }

    private fun hud(event: RenderHudEvent) {
        val mc = DelicateMod.mc
        if (mc.player == null) return
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        for (adapter in adapters.toList()) {
            for (listener in adapter.api.hudListeners) {
                if (!adapter.enabled) break
                val draw = HudDrawImpl(event.context, mc.font, screenW, screenH)
                adapter.ctx.call(Budget.HUD) { listener(draw) }
                draw.close()
            }
            for (p in parts[adapter].orEmpty()) {
                val on = adapter.enabled && p.part.toggle.value
                p.element.visible = on
                p.element.w = p.part.width
                p.element.h = p.part.height
                p.element.layout(screenW, screenH)
                if (!on) continue
                val pose = event.context.pose()
                pose.pushMatrix()
                pose.translate(p.element.x.toFloat(), p.element.y.toFloat())
                pose.scale(p.element.scale, p.element.scale)
                val draw = HudDrawImpl(event.context, mc.font, p.part.width, p.part.height)
                adapter.ctx.call(Budget.HUD) { p.part.render(draw) }
                draw.close()
                pose.popMatrix()
            }
        }
    }

    private fun world(event: RenderWorldEvent) {
        if (event.phase != RenderPhase.END_MAIN) return
        val drawing = adapters.filter { it.enabled && it.api.worldListeners.isNotEmpty() }
        if (drawing.isEmpty()) return
        event.ctx.draw {
            for (adapter in drawing) {
                for (listener in adapter.api.worldListeners) {
                    val draw = WorldDrawImpl(this)
                    adapter.ctx.call(Budget.WORLD) { listener(draw) }
                    draw.close()
                }
            }
        }
    }
}
