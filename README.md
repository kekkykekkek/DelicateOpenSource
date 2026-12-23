# Delicate

A free utility client for Minecraft anarchy servers, built as a Fabric mod in Kotlin.

[Website](https://delicateclient.dev/) · [Install](https://delicateclient.dev/install/) ·
[Discord](https://discord.gg/9jJ4WQMMdU) · [Plugin API](https://docs.delicateclient.dev/)

## Features

- Modules for combat, movement, player, render, world and exploits, each with its own settings and binds
- A ClickGUI with search, themes, movable windows and a HUD editor
- Config profiles, shared with others through short codes
- Friends, enemies, waypoints, macros, proxies and an account manager
- Plugins in Kotlin or Java, loaded while the game runs, with an optional sandbox

## Installing

You need Minecraft 26.3 with Fabric Loader 0.19.5 or newer and Java 25 or newer. Put these in the `mods` folder:

- the Delicate jar
- [Fabric API](https://modrinth.com/mod/fabric-api)
- [Fabric Language Kotlin](https://modrinth.com/mod/fabric-language-kotlin)

In game, Right Shift opens the ClickGUI and `.help` in chat lists the commands.

Delicate is a cheat client. Many servers ban for it, so use it only where the rules allow.

## Building

Building needs JDK 25.

```
./gradlew build
```

The jar is `build/libs/delicate-<version>.jar`. `./gradlew runClient -Pdevauth_enabled=false` starts a dev client offline;
without the flag, it signs in to a Microsoft account first.

## Plugins

[docs/PLUGINS.md](docs/PLUGINS.md) explains how to write one. Ready-to-build starters are in
[plugin-templates](plugin-templates).

## Repository

| Folder | Holds |
|---|---|
| `src/main` | the client |
| `src/test` | unit tests |
| `src/gametest` | tests that run a real client |
| `plugin-templates` | starter projects for plugins |
| `share-server` | the server behind `.config share` |
| `docs` | the plugin guide and API reference styling |

## Branches

| Branch | Minecraft |
|---|---|
| `latest` | 26.4 |
| `26.3` | 26.3 |
| `1.21.11` | 1.21.11 |

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Delicate is licensed under the [GNU General Public License v3.0](LICENSE). Third-party work it includes or builds on is
listed in [THIRD_PARTY.md](THIRD_PARTY.md).

Delicate is not affiliated with Mojang or Microsoft.
