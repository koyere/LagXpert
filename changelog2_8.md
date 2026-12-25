# LagXpert 2.8

This version checks every part of the plugin against real servers and repairs what did not work.
It was tested on Paper 26.4.1, Folia 26.3 and Paper 1.16.5.

## Compatibility

- Works on Minecraft 26.4.1.
- **Works on Folia.** Version 2.7 did not start there. Forks are recognised by what they can do,
  not by their name.
- Bedrock: every button in the menus reacts to a single tap, and all menus have at most four rows.

## Understanding lag

- `/lagxpert diagnose` now gives causes, places and advice in plain words. It also says when the
  cause is something it cannot see.
- `/lagxpert` shows the state of the server and the next steps. `/lagxpert status` shows which
  measures are active and what was done.
- `/lagxpert tps`, because `/tps` usually belongs to the server.
- `/lagxpert inspect` shows any chunk, with limits.
- Players are told which limit stopped them. Before, only staff got a message.

## Automatic relief

- Lowers the simulation distance during overload and restores it afterwards.
- Memory is measured after garbage collection. Before, a normally filled heap caused false alarms
  and lowered limits.
- TPS follows the last seconds instead of an average over a minute.
- Staff are told when the server has recovered.

## Redstone

- Fast clocks are found and paused, not broken. Version 2.7 removed ordinary wires that were
  powered by a lever, and did not detect clocks at all.

## Mobs and entities

- Mobs far from players stop thinking until someone comes closer. In 2.7 this option did nothing.
- Farm animals are no longer removed, and armor stands no longer count as mobs.
- The mob limit no longer blocks spawn eggs, commands and other plugins.
- Chest minecarts and other vehicles with contents are never removed.

## Blocks and chunks

- Limits for pistons, observers and TNT work.
- Unused chunks are unloaded, also those that other plugins loaded and forgot.
- Loading ahead no longer generates chunks and is off by default.

## Items

- `/abyss` returns every item once, also after a restart.
- Valuable items, death drops and displays stay on the ground.

## Settings

- All files are rewritten with clear comments, without options that had no effect.
- Your files are updated by themselves, with a backup and a list of changes.
- A mistake in a file is reported with its line. Before, the whole file was silently ignored.
- Profiles can be applied for some minutes and are undone by themselves, also after a restart.
- New menu for limits, modules, timers and profiles.
- New limits for vehicles, and more generous limits for blocks.

## Performance of the plugin itself

- All sweeps are spread over many ticks and use only loaded chunks.
- Removed listeners, caches and tasks that had no use.

## Updating

Replace the jar and restart. Then look at `plugins/LagXpert/backups/` if you want to know what
changed in your files. The new permissions `lagxpert.admin.inspect` and `lagxpert.admin.reload`
are part of `lagxpert.admin`.
