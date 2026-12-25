# LagXpert documentation

1. [Installation](#installation)
2. [When the server lags](#when-the-server-lags)
3. [Settings](#settings)
4. [Automatic relief](#automatic-relief)
5. [What is never removed](#what-is-never-removed)
6. [Commands](#commands)
7. [Permissions](#permissions)
8. [Folia, Spigot and Bedrock](#folia-spigot-and-bedrock)
9. [API](#api)
10. [Problems and answers](#problems-and-answers)

## Installation

Put the jar into `plugins/` and restart the server. LagXpert needs Java 11 or newer and
Minecraft 1.16.5 or newer. The files in `plugins/LagXpert/` are created on the first start.

When you update, your files are updated too. Values you changed stay, values you never touched
follow the new defaults, and the previous files are copied to `plugins/LagXpert/backups/`
together with a `CHANGES.txt` that lists every difference.

## When the server lags

1. `/lagxpert diagnose` names the causes, most important first. In the menu, tap a finding to
   see the chunks behind it, and a chunk to teleport there or to remove surplus mobs.
   `/lagxpert diagnose chat` shows the same as text, and so does the console.
2. `/lagxpert optimize` removes everything your settings allow right now.
3. `/lagxpert profile performance 60` applies strict settings for an hour and then puts your own
   back.
4. If the diagnosis says that the cause is something LagXpert cannot see, make a profile with
   spark, as it explains. Another plugin or the host is then the likely cause.

## Settings

Most owners need only the profiles and the menu (`/lagxpert gui`). After editing a file, run
`/lagxpert reload`. A file with a mistake is reported with its line and is never overwritten;
LagXpert uses its built-in values for it until it is repaired.

**A limit of `0` means "no limit".** Use `1` for the strictest limit.

| File | Contents |
|---|---|
| `config.yml` | Modules on and off, settings per world, adaptive limits, history |
| `mobs.yml` | Mob limit, removal of surplus mobs, mobs that stop thinking far from players |
| `storage.yml` | Limits for hoppers, chests, pistons and other blocks |
| `redstone.yml` | Fast redstone clocks |
| `itemcleaner.yml` | Dropped items and `/abyss` |
| `entitycleanup.yml` | Broken entities and the highest number of entities per chunk |
| `chunks.yml` | Unloading unused chunks, loading ahead of fast players |
| `vehicles.yml` | Limits for minecarts and boats, abandoned vehicles |
| `explosions.yml` | Radius of explosions, amount of primed TNT |
| `abilities.yml` | Elytra speed, riptide |
| `emergency-controller.yml` | When automatic relief starts and what it does |
| `monitoring.yml` | Measurements and warnings about TPS, memory and freezes |
| `alerts.yml` | Which messages about limits are shown |
| `task.yml` | How often chunks are scanned |
| `profiles.yml` | Ready-made settings |
| `console-filter.yml` | Hide repetitive lines from the console window |
| `messages.yml` | All texts |
| `config/worlds/*.yml` | Limits for single worlds |

### Default limits per chunk

| | Limit | | Limit |
|---|---|---|---|
| Mobs | 40 | Droppers | 48 |
| Hoppers | 48 | Dispensers | 48 |
| Chests | 128 | Observers | 96 |
| Barrels | 128 | Pistons | 96 |
| Shulker boxes | 64 | TNT | 64 |
| Furnaces | 64 | Minecarts | 32 |
| Blast furnaces | 32 | Boats | 32 |
| Smokers | 32 | All entities | 200 |

A block limit stops new blocks only. What is already built is never removed.

### Profiles

| Profile | For |
|---|---|
| `relaxed` | Friends or strong hardware |
| `balanced` | Most servers; the default limits |
| `aggressive` | Many players or weak hardware. Big farms no longer fit |
| `performance` | Events and emergencies. Players notice it |

A profile changes several files at once and remembers what was there before.
`/lagxpert profile revert` puts it back, also after a restart. A value you change by hand while
a profile is active is kept.

### Limits for one world

1. Set `per-world-settings.enabled: true` in `config.yml`.
2. Edit `config/worlds/<world>.yml`, for example `config/worlds/world_nether.yml`. The examples
   are commented out, so they change nothing until you remove the `#`.
3. Run `/lagxpert reload`.

What is left out uses the global value.

### Redstone

`redstone.yml` decides what happens to redstone that changes too often.

- `when: under-load` acts only while the server is lagging, or when a chunk is far above the
  limit. `when: always` acts at any time.
- `action: throttle` pauses the fast parts for a while and then lets them run again. Nothing is
  removed. `notify` only reports, and `break` removes parts of the clock.

A line that is simply switched on is never touched.

### Dropped items

Items are removed every 5 minutes, 10 seconds after a warning. Items stay when they were dropped
less than 30 seconds ago, when they are valuable, when they come from a death or a block that was
just broken, or when they are part of a display. Players get their own items back with `/abyss`
within 5 minutes. Recoverable items survive a normal restart, but not a crash.

## Automatic relief

LagXpert measures TPS and memory all the time. When several measurements in a row are bad, it
steps in, and it says so to staff with `lagxpert.emergency.notify`.

| Level | Starts at | What happens by default |
|---|---|---|
| Warning | 18 TPS or 85% memory | Mob limit 75%, fewer thinking mobs, no loading ahead |
| Critical | 15 TPS or 90% memory | Mob limit 50%, no natural spawns, fast clocks paused, simulation distance 6, unused chunks unloaded |
| Emergency | 10 TPS or 95% memory | Mob limit 25%, simulation distance 4, view distance 6, dropped items removed |

Memory means what is still in use after a garbage collection, so a heap that merely fills up
between collections does not count as a problem. A `?` is shown until the first collection.

Everything returns to normal when the server has recovered. `/lagxpert status` shows what is
active, and `/lagxpert emergency force-normal` ends it early.

## What is never removed

- Mobs with a name, tamed, leashed, ridden or equipped mobs, and mobs of other plugins
- Villagers, wandering traders, golems, shulkers and bosses
- Farm animals, unless `remove-farm-animals` is on in `mobs.yml`
- Blocks (only `action: break` in `redstone.yml` breaks parts of a fast clock)
- Vehicles with a name, a passenger or contents

Spawn eggs, commands and spawns made by other plugins are not stopped by the mob limit.

## Commands

| Command | What it does |
|---|---|
| `/lagxpert` (`/lx`) | Health and next steps |
| `/lagxpert help` | All commands you may use |
| `/lagxpert status` | Current state, active measures, last actions |
| `/lagxpert diagnose [chat\|refresh]` | The diagnosis; `refresh` counts again |
| `/lagxpert inspect [chunkX chunkZ world]` | Contents of a chunk; without numbers, yours |
| `/lagxpert tp <chunkX> <chunkZ> <world>` | Teleport to a chunk |
| `/lagxpert tps [summary\|memory\|chunks\|lagspikes\|history\|reset]` | Measurements |
| `/lagxpert optimize` | Clean up now |
| `/lagxpert profile [list\|name [minutes]\|revert]` | Profiles |
| `/lagxpert emergency [force-normal]` | Automatic relief |
| `/lagxpert gui` (`/lagxpertgui`) | Settings menu |
| `/lagxpert reload` | Apply changed files |
| `/chunkstatus` (`/cs`) | Contents and limits of your chunk |
| `/clearitems [all\|world]` (`/ci`) | Remove dropped items |
| `/abyss` | Get cleared items back |
| `/lag` | Same as `/lagxpert tps`. `/tps` usually belongs to the server itself |

## Permissions

Everyone has `lagxpert.use`, `lagxpert.chunkstatus`, `lagxpert.abyss` and `lagxpert.tps`.

Operators have the following. `lagxpert.admin` includes all `lagxpert.admin.*` and
`lagxpert.gui*` permissions.

| Permission | Allows |
|---|---|
| `lagxpert.admin.status` | `/lagxpert status` |
| `lagxpert.admin.diagnostics` | `/lagxpert diagnose` |
| `lagxpert.admin.diagnostics.teleport` | Teleport to a chunk |
| `lagxpert.admin.inspect` | `/lagxpert inspect` |
| `lagxpert.admin.optimize` | `/lagxpert optimize`, which removes entities |
| `lagxpert.admin.emergency` | `/lagxpert emergency` |
| `lagxpert.admin.profile` | `/lagxpert profile`, which changes files |
| `lagxpert.admin.reload` | `/lagxpert reload` |
| `lagxpert.gui` | Open the settings menu |
| `lagxpert.gui.basic` | Change limits in the menu |
| `lagxpert.gui.advanced` | Change modules and timers in the menu |
| `lagxpert.gui.admin` | Reload from the menu |
| `lagxpert.clearitems` | `/clearitems` |
| `lagxpert.alerts.receive` | All messages about full chunks (`.mobs` and `.blocks` for a part) |
| `lagxpert.monitoring.alerts` | Warnings about TPS, memory and freezes |
| `lagxpert.emergency.notify` | Messages when automatic relief starts and ends |

Nobody has these by default, not even operators:

| Permission | Effect |
|---|---|
| `lagxpert.bypass.*` | No limits at all |
| `lagxpert.bypass.<kind>` | No limit for one kind: `mobs`, `redstone`, `abilities`, `hoppers`, `chests`, `furnaces`, `blast_furnaces`, `smokers`, `barrels`, `droppers`, `dispensers`, `shulker_boxes`, `tnt`, `pistons`, `observers` |
| `lagxpert.limits.<kind>.<number>` | Own limit for a player or rank, for example `lagxpert.limits.hoppers.80`. The highest number counts |
| `lagxpert.notifications.mob-removal` | Message when surplus mobs are removed nearby |
| `lagxpert.console.view-filtered` | See lines hidden by the console filter |

## Folia, Spigot and Bedrock

**Folia and forks.** Every chunk is handled by the region that owns it. The load is taken from the
slowest region. Tick time is not shown, because regions tick independently. Mobs that were put to
sleep are woken on the next start instead of on shutdown.

**Spigot.** Its API offers fewer measurements and cannot change the simulation distance while the
server runs. Limits, cleanup and diagnosis work the same.

**Bedrock.** Players who join through Geyser use the same commands and menus. Menus have at most
four rows, use plain items and need a single tap. Every command that a Java player can click in
chat is also written out.

## API

Add LagXpert as a dependency and as `softdepend` in your `plugin.yml`.

```java
// What a chunk contains, and the configured limits (-1: no limit for this material)
int mobs = LagXpertAPI.countLivingEntitiesInChunk(chunk);
int hoppers = LagXpertAPI.countTileEntitiesInChunk(chunk, Material.HOPPER);
int limit = LagXpertAPI.getLimitForMaterial(Material.HOPPER);
```

```java
// Called before LagXpert acts on an overloaded chunk
@EventHandler
public void onOverload(ChunkOverloadEvent event) {
    if (isProtected(event.getChunk())) {
        event.setCancelled(true); // LagXpert leaves this chunk alone.
    }
}
```

The event is also fired when the mob limit stops a spawn; cancelling it there has no effect. Use
`lagxpert.bypass.mobs` or a limit per world instead.

On Folia, call the counting methods from the region that owns the chunk.

## Problems and answers

**A farm stopped working.** Stand in it and run `/chunkstatus`. If a limit is reached, raise it in
the menu, or give the player `lagxpert.limits.mobs.<number>`.

**A redstone clock pauses.** The server is lagging, or the chunk is far above the limit. Raise
`max-changes-per-second` in `redstone.yml`, or use `action: notify`.

**My change has no effect.** Run `/lagxpert reload` and read the answer: it names files with a
mistake. `/lagxpert profile` shows whether a profile is active.

**A limit is lower than configured.** Limits go down while the server is overloaded.
`/lagxpert status` shows by how much. Set `adaptive-thresholds.enabled: false` in `config.yml` to
keep them fixed.

**Elytra are slow.** This happens only while the server lags. See `abilities.yml`.

**Still stuck?** Ask on https://discord.gg/xKUjn3EJzR and include the output of
`/lagxpert diagnose chat` and `/lagxpert status`.
