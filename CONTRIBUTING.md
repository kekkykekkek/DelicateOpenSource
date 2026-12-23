# Contributing

## Setup

1. Install JDK 25 and clone the repository.
2. Run `./gradlew runClient -Pdevauth_enabled=false` to start the dev client. Its log is `run/logs/latest.log`.

## Before you open a pull request

```
./gradlew compileKotlin ktlintCheck test
```

`./gradlew ktlintFormat` fixes most style problems. The first `ktlintCheck` installs a pre-commit hook that runs it on
staged Kotlin files.

These are slower, and CI runs them too:

- `./gradlew runClientGameTest -Pdevauth_enabled=false` starts a real client and tests against a real world.
- `python3 -m unittest -v`, in `share-server`, tests the share server.

## Code

- One class per module, in the package of its category under `dev.delicate.module.modules`. Modules are found
  automatically, so there is no list to add them to.
- Keep files under 1000 lines. Split by responsibility.
- Comments say why, not what. Name the anti-cheat check or the vanilla method when the code depends on one.
- Put logic that doesn't need the game in its own class, and unit test it.
- A change that breaks plugins must raise `PluginApi.VERSION`. [docs/PLUGINS.md](docs/PLUGINS.md) lists what it covers.

## Third-party code

Only bring in code whose license is compatible with the GPL-3.0. Credit it in a comment where it is used and in
[THIRD_PARTY.md](THIRD_PARTY.md).
