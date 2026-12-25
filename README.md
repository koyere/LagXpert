# LagXpert Free

Finds what causes lag, tells you where it is, and relieves the server by itself while
it is overloaded. Free, no dependencies.

![Version](https://img.shields.io/badge/version-2.8-blue)
![Platforms](https://img.shields.io/badge/platforms-Folia%20%7C%20Paper%20%7C%20Spigot-green)
![Minecraft](https://img.shields.io/badge/minecraft-1.16.5%20--%2026.4.1-brightgreen)
![Java](https://img.shields.io/badge/java-11%2B-red)

## Start here

1. Put `LagXpert-2.8.jar` into `plugins/` and restart the server.
2. Run `/lagxpert`. It shows how the server is doing and what you can do next.
3. Run `/lagxpert diagnose` when there is lag. It names the cause, the place and the fix.

The default settings suit most servers. Nothing has to be configured first.

## What it does

**It finds the cause.** `/lagxpert diagnose` counts what is in every loaded chunk, compares
it with your limits and explains the result in plain words, with coordinates and a teleport
button. If the cause is something LagXpert cannot see, such as another plugin or a slow
host, it says so and tells you how to find out.

**It relieves an overloaded server.** When TPS or memory get bad, LagXpert steps in by
levels (warning, critical, emergency): it lowers the limits, pauses natural spawns, pauses
fast redstone clocks, lowers the simulation distance and unloads unused chunks. Everything
is undone when the server has recovered.

**It keeps chunks within limits.** Mobs, hoppers, chests, furnaces, pistons, observers, TNT
and more have a limit per chunk. A player who is stopped by a limit is told which one.

**It cleans up carefully.** Dropped items are removed on a timer, with a warning, and players
get their own items back with `/abyss`. Named, tamed, leashed and equipped mobs, villagers
and farm animals are not removed.

**It does not cause lag itself.** Sweeps over the world are spread over many ticks and never
load a chunk. On Folia all work runs on the region that owns the chunk.

## Commands

| Command | What it does | Permission |
|---|---|---|
| `/lagxpert` | Server health and next steps | `lagxpert.use` (everyone) |
| `/lagxpert diagnose [chat\|refresh]` | What causes lag, where, and what to do | `lagxpert.admin.diagnostics` |
| `/lagxpert status` | What is going on and what LagXpert did | `lagxpert.admin.status` |
| `/lagxpert optimize` | Remove surplus mobs, junk and dropped items now | `lagxpert.admin.optimize` |
| `/lagxpert inspect [chunkX chunkZ world]` | Contents of a chunk | `lagxpert.admin.inspect` |
| `/lagxpert profile [name [minutes]\|revert]` | Ready-made settings, with undo | `lagxpert.admin.profile` |
| `/lagxpert emergency [force-normal]` | See or end the automatic relief | `lagxpert.admin.emergency` |
| `/lagxpert gui` | Change settings in a menu | `lagxpert.gui` |
| `/lagxpert reload` | Apply changes made in the files | `lagxpert.admin.reload` |
| `/lagxpert tps`, `/lag` | Measurements in detail | `lagxpert.tps` (everyone) |
| `/chunkstatus` | Contents and limits of your chunk | `lagxpert.chunkstatus` (everyone) |
| `/abyss` | Get back your items that were cleared | `lagxpert.abyss` (everyone) |
| `/clearitems [all\|world]` | Remove dropped items now | `lagxpert.clearitems` |

`lagxpert.admin` includes everything for staff. All permissions, including own limits per
rank, are in [documentation.md](documentation.md#permissions).

## Compatibility

- **Minecraft** 1.16.5 to 26.4.1, Java 11 or newer (or what your server version needs).
- **Spigot, Paper and forks**, and **Folia** and its forks.
- **Bedrock** players through Geyser. Menus use plain items and react to a single tap, and
  everything in a menu is also available as a command. Geyser and Floodgate are optional.

Spigot has no TPS or tick time in its API, so some measurements need Paper or Folia.

## Updating from an older version

Replace the jar and restart. Your files are updated automatically: values you changed stay,
values you never touched get the new defaults. The previous files and a list of all changes
are in `plugins/LagXpert/backups/`.

## More

- [documentation.md](documentation.md): every setting, permission and the API
- [changelog2_8.md](changelog2_8.md): what changed in this version
- Support: https://discord.gg/xKUjn3EJzR
