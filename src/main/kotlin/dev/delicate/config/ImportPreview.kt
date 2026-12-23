package dev.delicate.config

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.Binds

/** What a checked share code would do, said before it does anything: shown in chat and in the Configs window. */
class ImportPreview(
    val profile: String,
    val modules: Int,
    val settings: Int,
    /** Modules that are off now and the code turns on. */
    val turnsOn: List<String>,
    /** Of those, the ones worth a second look, with why. */
    val risky: List<Pair<String, String>>,
    /** How many modules that are on now the code turns off. */
    val turnsOff: Int,
    val binds: Boolean,
    /** Modules whose toggle key the code sets, with why each is risky or null: the risky ones first. */
    val bound: List<Pair<String, String?>>,
    val hud: Boolean,
    val unknown: List<String>,
    val guarded: List<String>,
    val refused: Int,
    val droppedIds: Int,
) {
    /** Whether anything the code does is worth a second look: a risky module it turns on, or one it puts on a key. */
    val hasRisk: Boolean get() = risky.isNotEmpty() || bound.any { it.second != null }

    /** The preview as lines: the title, what turns on, what is risky, then the details. Colour codes only with [colours]. */
    fun lines(colours: Boolean): List<String> {
        fun c(code: String) = if (colours) code else ""
        val lines = ArrayList<String>()
        lines.add(
            "${c("§5")}Import preview for ${ChatText.shownName(profile)}${c("§r")}: ${count(modules, "module")}, ${count(settings, "setting")}. " +
                "Nothing has changed yet.",
        )
        lines.add(if (turnsOn.isEmpty()) "Turns nothing on" else "Turns on: ${c("§a")}${ChatText.shownList(turnsOn, MAX_NAMES)}${c("§r")}")
        if (risky.isNotEmpty()) {
            val named = risky.take(MAX_NAMES).joinToString(", ") { (name, why) -> "${ChatText.shownName(name)} ($why)" }
            val more = if (risky.size > MAX_NAMES) " +${risky.size - MAX_NAMES} more" else ""
            lines.add("${c("§c")}Risky: $named$more${c("§r")}")
        }
        if (bound.isNotEmpty()) {
            val named = bound.take(MAX_NAMES).joinToString(", ") { (name, why) -> if (why == null) ChatText.shownName(name) else "${ChatText.shownName(name)} (risky: $why)" }
            val more = if (bound.size > MAX_NAMES) " +${bound.size - MAX_NAMES} more" else ""
            lines.add("${c(if (bound.any { it.second != null }) "§c" else "§f")}Keys set for: $named$more${c("§r")}")
        }
        val details = ArrayList<String>()
        details.add("Keybinds: ${if (binds) "included" else "not included"}")
        details.add("HUD layout: ${if (hud) "included" else "not included"}")
        if (turnsOff > 0) details.add("turns off ${count(turnsOff, "module")}")
        if (refused > 0) details.add("${count(refused, "setting")} refused")
        if (droppedIds > 0) details.add("${count(droppedIds, "unknown id")} left out")
        if (unknown.isNotEmpty()) details.add("not in this build: ${ChatText.shownList(unknown, MAX_NAMES)}")
        if (guarded.isNotEmpty()) details.add("left alone: ${ChatText.shownList(guarded, MAX_NAMES)}")
        lines.add(c("§7") + details.joinToString(" · "))
        return lines
    }

    private fun count(
        n: Int,
        noun: String,
    ) = "$n $noun${if (n == 1) "" else "s"}"

    companion object {
        const val MAX_NAMES = 8

        /** What [plan] would change for a profile named [profile], against which modules [isOn] now. */
        fun of(
            plan: ImportPlan,
            profile: String,
            isOn: (Module) -> Boolean = { it.enabled },
        ): ImportPreview {
            val turningOn = plan.changes.filter { it.enabled == true && !isOn(it.module) }.map { it.module }
            return ImportPreview(
                profile = profile,
                modules = plan.changes.size,
                settings = plan.settingCount,
                turnsOn = turningOn.map { it.name },
                risky = turningOn.mapNotNull { module -> ImportRisk.reason(module)?.let { module.name to it } },
                turnsOff = plan.changes.count { it.enabled == false && isOn(it.module) },
                binds = plan.binds,
                bound = plan.changes
                    .filter { change -> change.key?.let { Binds.load(it, plan.keyFormat) != Binds.NONE } == true }
                    .map { it.module.name to ImportRisk.reason(it.module) }
                    .sortedBy { it.second == null },
                hud = plan.hud != null,
                unknown = plan.unknown,
                guarded = plan.guarded,
                refused = plan.refused.size,
                droppedIds = plan.droppedIds,
            )
        }
    }
}

/** Which modules a shared config should not switch on unseen, and why. */
object ImportRisk {
    private const val MOVEMENT = "movement anticheats flag"
    private const val BLOCKS = "breaks or places blocks by itself"
    private const val FLAGGED = "anticheats flag it"
    private const val SENDS = "sends data off this PC"

    /** Modules outside Combat, Ghost and Exploits that still carry a risk. */
    val NAMES: Map<String, String> =
        listOf(
            "AirJump", "AntiHunger", "Bhop", "Blink", "BoatHighway", "ElytraBoost", "ElytraFly", "EntitySpeed", "FastClimb", "FastFall", "Flight",
            "HighJump", "IceSpeed", "InventoryMove", "Jesus", "LongJump", "NoFall", "NoSlow", "Speed", "Spider", "Step", "Strafe",
            "TridentBoost",
        ).associateWith { MOVEMENT } +
            listOf(
                "AirPlace", "AutoTunnel", "AutoWither", "Excavator", "HighwayBuilder", "InfinityMiner", "Nuker", "Scaffold", "SourceFill",
                "SpawnProofer", "SpeedMine", "VeinMiner",
            ).associateWith { BLOCKS } +
            listOf("FastUse").associateWith { FLAGGED } +
            listOf("WebhookAlerts", "DiscordRPC", "BaseFinder").associateWith { SENDS }

    /** Why [module] is risky to switch on from a code, or null when it is not. */
    fun reason(module: Module): String? = when (module.category) {
        Category.COMBAT, Category.GHOST -> "combat"
        Category.EXPLOITS -> "exploit"
        else -> NAMES[module.name]
    }
}
