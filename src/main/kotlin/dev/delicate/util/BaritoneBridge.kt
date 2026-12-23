package dev.delicate.util

import dev.delicate.DelicateMod
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.Optional
import java.util.concurrent.ExecutorService

object BaritoneBridge {
    private data class Reflected(
        val apiClass: Class<*>,
        val providerGetter: java.lang.reflect.Method,
        val settingsGetter: java.lang.reflect.Method,
        val primaryBaritoneGetter: java.lang.reflect.Method,
    )

    private val reflected: Reflected? by lazy { resolve() }

    private fun resolve(): Reflected? = runCatching {
        val api = Class.forName("baritone.api.BaritoneAPI")
        Reflected(
            apiClass = api,
            providerGetter = api.getMethod("getProvider"),
            settingsGetter = api.getMethod("getSettings"),
            primaryBaritoneGetter =
            Class
                .forName("baritone.api.IBaritoneProvider")
                .getMethod("getPrimaryBaritone"),
        )
    }.onFailure {
        DelicateMod.logger.debug("Baritone not on classpath: ${it.javaClass.simpleName}")
    }.getOrNull()

    val isAvailable: Boolean get() = reflected != null

    /**
     * Stops Baritone's worker pool once the game has closed. Its non-daemon threads would otherwise keep Java alive
     * until the client's 15-second watchdog writes a crash report. A cache save still running finishes first. The pool
     * is found by type because Baritone's builds obfuscate the field's name.
     */
    fun stopBackgroundThreads() {
        if (!isAvailable) return
        runCatching {
            val field =
                Class
                    .forName("baritone.Baritone")
                    .declaredFields
                    .firstOrNull { Modifier.isStatic(it.modifiers) && ExecutorService::class.java.isAssignableFrom(it.type) }
                    ?: return
            field.isAccessible = true
            val pool = field.get(null) as? ExecutorService ?: return
            if (pool.isShutdown) return
            pool.shutdownNow()
            DelicateMod.logger.info("Stopped Baritone's background threads so the game can close")
        }.onFailure {
            DelicateMod.logger.debug("Could not stop Baritone's threads: ${it.javaClass.simpleName}")
        }
    }

    private fun primary(): Any? = runCatching {
        val r = reflected ?: return null
        val provider = r.providerGetter.invoke(null) ?: return null
        r.primaryBaritoneGetter.invoke(provider)
    }.getOrNull()

    fun execute(command: String): Boolean {
        val bar = primary() ?: return false
        return runCatching {
            val cmdMgr = bar.javaClass.getMethod("getCommandManager").invoke(bar) ?: return false
            val exec =
                cmdMgr.javaClass.methods.firstOrNull {
                    it.name == "execute" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
                } ?: return false
            exec.invoke(cmdMgr, command)
            true
        }.onFailure {
            DelicateMod.logger.warn("Baritone execute failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    fun cancel(): Boolean {
        val bar = primary() ?: return false
        return runCatching {
            val pathing = bar.javaClass.getMethod("getPathingBehavior").invoke(bar) ?: return false
            pathing.javaClass.getMethod("cancelEverything").invoke(pathing)
            true
        }.getOrDefault(false)
    }

    /** Walking a path this tick: has one and nothing has it paused. */
    fun isPathing(): Boolean {
        val api = api ?: return false
        val bar = primary() ?: return false
        return runCatching { api.isPathing.invoke(api.pathingBehavior.invoke(bar)) as Boolean }.getOrDefault(false)
    }

    /** Sets a horizontal goal and starts pathing to it. */
    fun pathTo(
        x: Int,
        z: Int,
    ): Boolean {
        val bar = primary() ?: return false
        return runCatching {
            val process = bar.javaClass.getMethod("getCustomGoalProcess").invoke(bar) ?: return false

            val goal =
                Class
                    .forName("baritone.api.pathing.goals.GoalXZ")
                    .getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .newInstance(x, z)

            val setter =
                process.javaClass.methods.firstOrNull {
                    it.name == "setGoalAndPath" && it.parameterCount == 1
                } ?: return false

            setter.invoke(process, goal)
            true
        }.onFailure {
            DelicateMod.logger.warn("Baritone pathTo failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    fun <T> getSetting(name: String): T? {
        val r = reflected ?: return null
        return runCatching {
            val settings = r.settingsGetter.invoke(null) ?: return null
            val setting = settings.javaClass.getField(name).get(settings) ?: return null
            @Suppress("UNCHECKED_CAST")
            setting.javaClass.getField("value").get(setting) as? T
        }.getOrNull()
    }

    fun setSetting(
        name: String,
        value: Any?,
    ): Boolean {
        val r = reflected ?: return false
        return runCatching {
            val settings = r.settingsGetter.invoke(null) ?: return false
            val setting = settings.javaClass.getField(name).get(settings) ?: return false
            setting.javaClass.getField("value").set(setting, value)
            true
        }.onFailure {
            DelicateMod.logger.warn("Baritone setting '$name' write failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    /** [positions] runs through the current segment ([currentSize] blocks, executor at [executorIndex]) into the planned next one. */
    class PlannedPath(
        val positions: List<BlockPos>,
        val currentSize: Int,
        val executorIndex: Int,
    )

    fun plannedPath(): PlannedPath? {
        val api = api ?: return null
        val bar = primary() ?: return null
        return runCatching {
            val behavior = api.pathingBehavior.invoke(bar)
            val executor = api.current.invoke(behavior) ?: return null
            val current = positions(api, executor) ?: return null
            val next = positions(api, api.next.invoke(behavior))
            val joined =
                if (next.isNullOrEmpty() || current.isEmpty() || next.first() != current.last()) {
                    current
                } else {
                    current + next.subList(1, next.size)
                }
            PlannedPath(joined, current.size, api.position.invoke(executor) as Int)
        }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun positions(
        api: Api,
        executor: Any?,
    ): List<BlockPos>? {
        val path = executor?.let { api.path.invoke(it) } ?: return null
        return api.positions.invoke(path) as? List<BlockPos>
    }

    /**
     * Restarts a `#goto`-style goal from where the player stands, so Baritone does not walk back to where it last saw
     * the player. False when the goal belongs to another process.
     */
    fun repathGoal(): Boolean {
        val api = api ?: return false
        val bar = primary() ?: return false
        return runCatching {
            val process = api.customGoal.invoke(bar)
            if (process == null || api.processActive.invoke(process) != true) return false
            val goal = api.processGoal.invoke(process) ?: return false
            api.forceCancel.invoke(api.pathingBehavior.invoke(bar))
            api.setGoalAndPath.invoke(process, goal)
            true
        }.onFailure {
            DelicateMod.logger.warn("Baritone repath failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    /** Another process, such as `#pause`, had Baritone paused this tick. */
    fun pausedByOther(): Boolean {
        val api = api ?: return false
        val bar = primary() ?: return false
        return runCatching {
            val manager = api.controlManager.invoke(bar)
            val inControl = (api.mostRecentInControl.invoke(manager) as Optional<*>).orElse(null)
            if (inControl == null || inControl === process) return false
            val command = (api.mostRecentCommand.invoke(manager) as Optional<*>).orElse(null) ?: return false
            api.commandType.get(command) in api.pauses
        }.getOrDefault(false)
    }

    /** Keeps Baritone off the controls, goal kept, while something else drives along its path. */
    class Hold {
        /** False lets Baritone tick once, to track the player and plan ahead. */
        var pause = true

        /** Replaces Baritone's sprint decision on the ticks it runs. */
        var sprint = true

        /** The player's own rotation at [tick], put back over Baritone's look target. */
        var yaw = 0f
        var pitch = 0f
        var tick = -1
    }

    private var hold: Hold? = null
    private var registeredOn: Any? = null
    private var process: Any? = null

    /** Holds Baritone with [value], or lets go with null. False when Baritone is missing. */
    fun hold(value: Hold?): Boolean {
        if (value == null) {
            hold = null
            return true
        }
        val api = api ?: return false
        val bar = primary() ?: return false
        if (registeredOn !== bar && !register(api, bar)) return false
        hold = value
        return true
    }

    /** A temporary top-priority process pauses Baritone the way `#pause` does; a listener after its own undoes its look. */
    private fun register(
        api: Api,
        bar: Any,
    ): Boolean = runCatching {
        val loader = api.processType.classLoader
        val listener =
            Proxy.newProxyInstance(loader, arrayOf(api.listenerType)) { proxy, method, args -> onEvent(api, proxy, method, args) }
        val process =
            Proxy.newProxyInstance(loader, arrayOf(api.processType)) { proxy, method, args -> onProcess(api, proxy, method, args) }
        api.registerListener.invoke(api.eventBus.invoke(bar), listener)
        api.registerProcess.invoke(api.controlManager.invoke(bar), process)
        this.process = process
        registeredOn = bar
        true
    }.onFailure {
        DelicateMod.logger.warn("Baritone hold failed: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(false)

    private fun onProcess(
        api: Api,
        proxy: Any,
        method: Method,
        args: Array<out Any?>?,
    ): Any? = when (method.name) {
        "isActive" -> hold?.pause == true
        "onTick" -> api.pauseCommand
        "isTemporary" -> true
        "priority" -> HOLD_PRIORITY
        "displayName", "displayName0", "toString" -> "Delicate"
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args?.get(0)
        else -> null
    }

    private fun onEvent(
        api: Api,
        proxy: Any,
        method: Method,
        args: Array<out Any?>?,
    ): Any? {
        when (method.name) {
            "hashCode" -> return System.identityHashCode(proxy)
            "equals" -> return proxy === args?.get(0)
            "toString" -> return "Delicate"
        }
        val hold = hold ?: return null
        val event = args?.firstOrNull() ?: return null
        val _ = runCatching {
            when (method.name) {
                // Jump and glide physics keep the rotation the movement packet carries.
                "onPlayerRotationMove" -> {
                    val original = api.original.invoke(event)
                    api.setYaw.invoke(event, api.rotationYaw.invoke(original))
                    api.setPitch.invoke(event, api.rotationPitch.invoke(original))
                }

                "onPlayerSprintState" -> if (api.sprintGet.invoke(event) != null) api.sprintSet.invoke(event, hold.sprint)

                "onPlayerUpdate" -> {
                    val player = Minecraft.getInstance().player
                    if (player != null && player.tickCount == hold.tick) {
                        player.yRot = hold.yaw
                        player.xRot = hold.pitch
                    }
                }
            }
        }
        return null
    }

    /** Baritone API members, resolved once through its interfaces. */
    private class Api {
        private val baritone = Class.forName("baritone.api.IBaritone")
        val pathingBehavior: Method = baritone.getMethod("getPathingBehavior")
        val controlManager: Method = baritone.getMethod("getPathingControlManager")
        val eventBus: Method = baritone.getMethod("getGameEventHandler")

        private val behavior = Class.forName("baritone.api.behavior.IPathingBehavior")
        val isPathing: Method = behavior.getMethod("isPathing")
        val forceCancel: Method = behavior.getMethod("forceCancel")
        val customGoal: Method = baritone.getMethod("getCustomGoalProcess")
        private val goalProcess = Class.forName("baritone.api.process.ICustomGoalProcess")
        val processGoal: Method = goalProcess.getMethod("getGoal")
        val setGoalAndPath: Method = goalProcess.getMethod("setGoalAndPath", Class.forName("baritone.api.pathing.goals.Goal"))
        val processActive: Method = Class.forName("baritone.api.process.IBaritoneProcess").getMethod("isActive")
        val current: Method = behavior.getMethod("getCurrent")
        val next: Method = behavior.getMethod("getNext")
        private val executor = Class.forName("baritone.api.pathing.path.IPathExecutor")
        val path: Method = executor.getMethod("getPath")
        val position: Method = executor.getMethod("getPosition")
        val positions: Method = Class.forName("baritone.api.pathing.calc.IPath").getMethod("positions")

        val processType: Class<*> = Class.forName("baritone.api.process.IBaritoneProcess")
        val listenerType: Class<*> = Class.forName("baritone.api.event.listener.IGameEventListener")
        private val manager = Class.forName("baritone.api.pathing.calc.IPathingControlManager")
        val registerProcess: Method = manager.getMethod("registerProcess", processType)
        val mostRecentInControl: Method = manager.getMethod("mostRecentInControl")
        val mostRecentCommand: Method = manager.getMethod("mostRecentCommand")
        val registerListener: Method =
            Class.forName("baritone.api.event.listener.IEventBus").getMethod("registerEventListener", listenerType)

        private val command = Class.forName("baritone.api.process.PathingCommand")
        private val commandTypes = Class.forName("baritone.api.process.PathingCommandType")
        private val requestPause = commandTypes.getField("REQUEST_PAUSE").get(null)
        val commandType: java.lang.reflect.Field = command.getField("commandType")
        val pauses = setOf(requestPause, commandTypes.getField("SET_GOAL_AND_PAUSE").get(null))
        val pauseCommand: Any =
            command
                .getConstructor(Class.forName("baritone.api.pathing.goals.Goal"), commandTypes)
                .newInstance(null, requestPause)

        private val rotationMove = Class.forName("baritone.api.event.events.RotationMoveEvent")
        val original: Method = rotationMove.getMethod("getOriginal")
        val setYaw: Method = rotationMove.getMethod("setYaw", Float::class.javaPrimitiveType)
        val setPitch: Method = rotationMove.getMethod("setPitch", Float::class.javaPrimitiveType)
        private val rotation = Class.forName("baritone.api.utils.Rotation")
        val rotationYaw: Method = rotation.getMethod("getYaw")
        val rotationPitch: Method = rotation.getMethod("getPitch")
        private val sprintState = Class.forName("baritone.api.event.events.SprintStateEvent")
        val sprintGet: Method = sprintState.getMethod("getState")
        val sprintSet: Method = sprintState.getMethod("setState", Boolean::class.javaPrimitiveType)
    }

    private val api: Api? by lazy { runCatching { Api() }.getOrNull() }

    /** Above every Baritone process, including its own `#pause`. */
    private const val HOLD_PRIORITY = 100.0
}
