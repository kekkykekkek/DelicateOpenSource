# Delicate plugins

Plugins add modules, categories, commands and HUD parts to Delicate without touching its source. They are written in
**Kotlin** or **Java** and shipped as a jar. Every plugin is loaded, unloaded and reloaded while the game runs, from the
**Plugins** tab of the ClickGUI or with `.plugins`.

There are two kinds, and a plugin is one or the other by the class its main class extends:

| | Sandboxed | Full access |
|---|---|---|
| Main class extends | `dev.delicate.plugin.api.Plugin` | `dev.delicate.plugin.DelicatePlugin` |
| Can use | `dev.delicate.plugin.api` and the permissions it lists | everything Delicate and Minecraft can, as a mod can |
| Checked before it runs | every class, against an allowlist; a jar that reaches further is turned away | no |
| Stopped when it hangs | yes: a call over its time budget is cut off, three failures in a minute switch it off | no |
| The user approves | the permissions it lists, once; a new build keeps the approval unless it asks for more | full access, again for every new build |
| Template | [`plugin-templates/sandboxed`](../plugin-templates/sandboxed) | [`plugin-templates/kotlin`](../plugin-templates/kotlin), [`plugin-templates/java`](../plugin-templates/java) |

Write a sandboxed plugin when the API covers what it needs: people can install it without trusting you with their
game. Write a full-access one when it needs the rest; it asks for that trust in so many words.

## Approval

Nothing in a new jar runs until the user approves it in the Plugins window, which shows what the plugin may do: each
permission of a sandboxed plugin, coloured by risk, with a warning when it could send what it reads off to the
internet, or a full-access warning. Approvals are kept in `delicate/plugins/approved.json` against the jar's SHA-256:

- a full-access plugin asks again whenever its jar changes;
- a sandboxed plugin keeps its approval across new builds until it asks for a different set of permissions or hosts.

A plugin turned off by hand stays off across restarts until it is turned on again. Fabric-mod plugins (below) run as
the mods they are, without approval.

## The manifest

Plugin jars go in `.minecraft/delicate/plugins/`. Each carries a `delicate.plugin.json` at its root:

```json
{
  "id": "example",
  "name": "Example",
  "version": "1.0.0",
  "description": "What it does",
  "authors": ["you"],
  "url": "https://github.com/you/example",
  "main": "com.example.ExamplePlugin",
  "api": 1,
  "minecraft": ["1.21.11"],
  "depends": []
}
```

- `id`: 2-32 characters of a-z, 0-9, `-` or `_`. Settings are saved under it, so do not change it.
- `main`: the plugin's main class.
- `api`: the plugin API the plugin was built for. The client refuses a plugin built for an API it does not serve and
  says which side to update. The current API is **1**.
- `minecraft`: the Minecraft versions it was built for, as `["1.21.11"]`. The client refuses a
  plugin built for another version, rather than letting it fail halfway through. The templates fill it in.
- `depends` (full access only): ids of plugins that must load first. A plugin can use the classes of the plugins it
  depends on.

A sandboxed plugin also names:

- `package`: the package every one of its classes is in, such as `com.example.marker`.
- `permissions`: what it may do. Using anything else makes the check turn the jar away, naming the call.
- `net`: the hosts it may reach over HTTPS, with the `net` permission.

| Permission | Lets it | Risk |
|---|---|---|
| `modules` | add modules, settings and binds | none |
| `render.hud` | draw on the HUD | low |
| `render.world` | draw boxes, lines and text in the world | low |
| `commands` | add its own commands, as `.<plugin id> <name>` | low |
| `storage` | keep up to 1 MB of its own data | low |
| `world.read` | see where you are, and the players, entities and blocks near you | medium |
| `player.control` | rotate, move, attack, use items and switch slots | medium |
| `packets.read` | read packets the server sends you | medium |
| `chat.read` | read incoming chat, private messages included | medium |
| `packets.modify` | cancel, change and send packets | high |
| `chat.send` | type in chat and run server commands as you | high |
| `net` | connect to the hosts it lists | high |

A plugin's settings are saved in the active config under `<id>:<module>`, and a full-access plugin's own data under
`pluginData`. Uninstalling a plugin keeps both, so putting it back restores everything.

## Building

Plugins compile against `dev.delicate:delicate:<version>+<minecraft version>`, which every release publishes at
`https://download.delicateclient.dev/maven/`, with the API's sources beside it so the IDE shows its docs. It is the
released jar itself. The templates already point there; set `delicate_version` in `gradle.properties` to the release
you build for, such as `1.1.9+1.21.11`.

Working against unreleased client code, publish your own build first. The templates look in the local Maven folder
before the public one:

```
gradlew publishToMavenLocal
```

Then in a template folder, `gradlew build` makes the jar and `gradlew installPlugin` copies it into the plugins
folder named by `delicate_plugins_dir` in its `gradle.properties`.

On 1.21.11 the game runs under intermediary names, not Mojang's, so the templates there take the client with
`modCompileOnly` and install the `remapJar` output: write Mojang's names as usual and Loom turns them into the ones
the game runs with. A full-access jar built for 26.x will not load on 1.21.11, or the other way round; build each
from its own branch's templates. Plugins on 1.21.11 are compiled for Java 21, so their
templates need JDK 21 installed.

A new build can be installed over one that is loaded. With **Auto reload** ticked in the Plugins window (or
`.plugins autoreload on`), the client notices about a second after it lands: a changed jar is read again, a new one
added and a deleted one removed, each still subject to approval.

While writing a plugin, start the game with `-Ddelicate.plugins.dev=<folder>` and install into that folder: jars there
reload whenever they change, so the loop is `gradlew installPlugin` and look at the game. Approve the plugin once in the
Plugins window; after that its new builds in the dev folder keep the approval, full access included, while it asks for
nothing new. (Run from the client's own source with `gradlew runClient`, dev-folder jars skip approval altogether.)
Only point it at a folder you put jars in yourself: anything there with an approved id runs.

## Writing a full-access plugin

The main class extends `DelicatePlugin` and registers everything in `onLoad`. Everything registered through it is
taken back down on unload, so there is nothing to clean up by hand.

```kotlin
object ExamplePlugin : DelicatePlugin() {
    override fun onLoad() {
        register(ExampleModule())
        register(ExampleCommand())
        on<ConnectionJoinEvent> { chat("Hello") }
    }
}
```

```java
public final class ExamplePlugin extends DelicatePlugin {
    @Override public void onLoad() {
        register(new ExampleModule());
        on(ConnectionJoinEvent.class, event -> chat("Hello"));
    }
}
```

Modules extend `dev.delicate.module.Module` and behave exactly like the client's own: a place in their category's
panel, a bind, saved settings. Commands that take a module name accept it without spaces (`.toggle MyModule` for
"My Module"), and as `<plugin id>:<name>` when a client module has the same name.

### Categories

A module goes in one of the client's categories (`Category.MISC`...) or in one the plugin makes with `category`:

```kotlin
val tools = category("My Tools", Icons.STAR)   // a panel of its own in the ClickGUI
register(MyModule(tools))
```

```java
Category tools = category("My Tools", Icons.STAR);
```

The icon is a glyph from `dev.delicate.gui.kit.Icons` and may be left out. Names are shared: asking for one of the
client's names (`"Combat"`) gives that category, and plugins asking for the same name share one panel, which goes
when the last of them unloads. The panel's place is saved and kept while the plugin is out.

### Services

`dev.delicate.plugin.Delicate` gives a plugin the services the client's own modules use, so its modules share the
head and hotbar with them, follow the anti-cheat settings, and let go of everything when they are switched off:

| | |
|---|---|
| `Delicate.rotations` | `lookAt(owner, point or entity)`, `request(owner, yaw, pitch)`, `isFacing(owner)`, `release(owner)` |
| `Delicate.hotbar` | `find(items or test)`, `withSlot(slot, action)`, `hold(owner, slot)`, `release(owner)` |
| `Delicate.placement` | `canPlace(pos)`, `place(owner, pos, slot)`: aims first and places once the server holds the look |
| `Delicate.friends` | `isFriend(player, uuid or name)`, `add`, `remove`, `names()` |
| `Delicate.combat` | `target` (the player the combat modules are fighting), `pops(player)`, `crystalDamage(pos, target)` |
| `Delicate.server` | `tps`, `ping`, `address`, `singleplayer` |

The `owner` is normally the module asking. A higher `priority` wins; the client's modules use 2 (`Delicate.UTILITY`)
to 60 (surround).

```kotlin
override fun onEnable() {
    onEvent<ClientTickEvent> {
        val slot = Delicate.hotbar.find(Items.OBSIDIAN)
        if (slot >= 0 && Delicate.placement.canPlace(pos)) Delicate.placement.place(this, pos, slot)
    }
}
```

### Listeners

- `on<Event>` in the plugin: subscribed while the plugin is loaded.
- `onEvent<Event>` in a module: subscribed while the module is on. Call it from `onEnable`.
- `onEventPersistent<Event>` in a module: subscribed while the module is registered, on or off.

### When a plugin goes wrong

A plugin cannot take the client down with it:

- A listener that throws is logged once in full, then once per hundred failures. One that fails 20 times in a row is
  taken off the bus, its module switched off, and the user told in chat which plugin it was.
- A module that throws in `onEnable` is left off, with anything it had subscribed to taken back; one that throws in
  `onDisable` is still switched off. Either way the user is told.
- A HUD part that throws while drawing does not stop the parts after it, and is switched off after 20 frames.
- A command that throws says so in chat. A setting's visibility rule or a module's `info` that throws is ignored.
- Stack traces name the plugin: its classes load as `plugin:<id>`. A crash report ends with a Delicate section that
  lists every plugin and names any whose code is in the trace.

Notes for Java:

- The `int`, `float` and `enum` setting helpers are Java keywords, so Java calls them `intSetting`, `floatSetting`
  and `enumSetting`. The others (`bool`, `color`, `text`, `keybind`...) have the same names.
- Subscribe with `onEvent(TickEvent.class, event -> ...)` in a module or `on(Event.class, ...)` in the plugin.
- Hide a setting with `setting.setVisibility(() -> other.getValue())`, or place it on a page with
  `SettingKt.on(setting, page, "Section")`.
- The game is `getMc()` in a module, as Kotlin's `mc` property.

HUD parts extend `dev.delicate.hud.HudPart`, belong to one of the plugin's modules, and are registered with
`register(part)`. Name them `<plugin id>:<part>` so their place on screen is kept while the plugin is not loaded.

Commands extend `dev.delicate.command.Command`. A command whose name is already taken is not added, and the plugin's
log says why; an alias another command already has keeps running that command. Override `suggest(args)` to offer
words for Tab: `args` are the words after the name, the last being the one typed so far, and the chat box keeps the
offers that start with it.

### Depending on another plugin

List its id in `depends` and compile against its jar (`compileOnly(files("libs/other.jar"))`). The plugin loads after
it and can use its classes, categories and events. Unloading or reloading it unloads or reloads the plugins depending
on it too, and loading it again brings them back.

## Writing a sandboxed plugin

The main class extends `dev.delicate.plugin.api.Plugin` and is handed a `PluginContext` in `onLoad`. Everything the
plugin can reach is on it, each part behind its permission:

```kotlin
class ExamplePlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        ctx.modules.register(Marker(ctx))
        ctx.commands.register("set", "Moves the marker") { args, out -> out.info("Marker at ${args.joinToString(" ")}") }
        ctx.events.onPacketIn { packet -> if (packet is TeleportPacket) ctx.log.info("set back") }
    }
}

class Marker(ctx: PluginContext) : PluginModule(ctx, "Block Marker", "Draws a box around one block", ModuleCategory.RENDER) {
    private val y = int("Y", 64, -64, 320)

    init {
        onRenderWorld { draw -> draw.box(0.0, y.value.toDouble(), 0.0, 1.0, y.value + 1.0, 1.0, -1) }
    }
}
```

- `ctx.modules`, `ctx.commands`, `ctx.storage`, `ctx.events`, `ctx.world`, `ctx.player`, `ctx.packets`, `ctx.chat`
  and `ctx.net` are the API; their docs are in `dev.delicate.plugin.api`.
- Modules extend `PluginModule`: settings (`bool`, `int`, `float`, `choice`, `color`, `text`), `onTick`,
  `onRenderHud`, `onRenderWorld` and HUD parts (`PluginHudPart`), set up in the constructor.
- World and packet data arrives as snapshots and views, valid inside the callback that received them; a plugin
  never holds a Minecraft object, which also keeps it working across Minecraft versions.
- Every call into the plugin runs on the client thread under a time budget (4 ms a tick, 2 ms a frame, 250 ms to
  load). One that runs over is cut off; three failures within a minute switch the plugin off, and the Plugins window
  lists what went wrong.

## Fabric mods, and what stays stable

A plugin that needs mixins ships as a Fabric mod instead, with `"delicate": ["com.example.ExamplePlugin"]` in its
`fabric.mod.json` entrypoints and `"custom": { "delicate:api": 1 }`. Its features still load and unload; its mixins,
being woven at startup, stay.

What the API number covers: `DelicatePlugin`, the `Delicate` services, `Module` and its settings, `Command`,
`HudPart`, `EventBus` and the classes in `event.events`, `Render2D`, the `gui.font` helpers, and world drawing
(`LevelRenderContext.draw` and `DrawScope` in `dev.delicate.render`). Everything else in the client may change under
a plugin without notice.

The sandboxed API in `dev.delicate.plugin.api` is covered by the same number.

A full-access plugin runs with the same access to your machine as the client itself, which is what its approval
says; install those only from people you trust. A sandboxed plugin can do only what its approval lists.

## Commands

- `.plugins` lists plugins and why any failed or is waiting. Approve new ones on the **Plugins** tab of the ClickGUI,
  which shows what each may do.
- `.plugins load|unload|reload|info <name>`, and `.plugins reload` alone rescans the folder. A plugin unloaded by
  hand stays unloaded across restarts until it is loaded again; plugins that depend on it wait for it.
- `.plugins autoreload [on|off]` picks up new builds dropped in the folder.
- `.plugins folder` prints where plugins go.
