# PKR edition

Client-side Minecraft 1.16.5 (Forge 36.2.34) auto tool swapper made for One Block.

## Features

- Automatically switches to the best hotbar tool on left-click and while holding left-click across regenerating blocks.
- Press `F8` in-game to toggle auto-swap on or off (rebindable under Controls).
- Stays on your current slot when tools tie or nothing better is available, so the hotbar doesn't jump around.
- Uses tools all the way until they break by default (optional durability protection in config), while skipping already-broken Tinkers' Construct / Silent Gear tools and unpowered energy tools.
- Never interrupts eating, drinking, shield blocking, or drawing a bow.
- Checks this repo on startup and stages verified updates automatically on Windows (applied on exit).

## Install

1. Download `releases/PKR-edition-1.0.3.jar`.
2. Drop it into your Minecraft `mods/` folder.

Client-side only — servers do not need this mod.

## Config

Generated on first launch at `config/pkredition-client.toml`:

- `enabled` (`true`) — default toggle state for auto-swap.
- `protectLowDurability` (`false`) — set `true` to stop using tools at `<= minDurability`.
- `minDurability` (`0`) — threshold used when `protectLowDurability` is enabled.
- `enableUpdateCheck` (`true`) / `autoUpdate` (`true`) — background update check and auto-apply on exit.

## Building

Requires a local CurseForge install with Minecraft `1.16.5` + Forge `36.2.34` libraries and bundled JDK under `%USERPROFILE%\curseforge\minecraft\Install`.

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

Outputs `build/PKR-edition-1.0.3.jar` and runs the bytecode, tool evaluator, and updater tests.

## License

MIT — see [LICENSE](LICENSE).
