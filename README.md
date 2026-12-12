# YTtab

A Minecraft tab list plugin: one jar provides performance and region placeholders
and its own tab list display (header/footer, player list names, sidebar scoreboard,
boss bar). Works on Paper / Folia / Leaves, Minecraft 1.21.1 through 26.3.

The Chinese version lives on branch main.

## Features

- Performance placeholders: TPS, MSPT, ping, memory, online count, uptime, date,
  time, world name, welcome message
- Region placeholders: MSPT, TPS, load and region id of the region the player is in
  (through the YTFoliaTab interface; without YTFolia the other placeholders still work)
- Animation placeholders: %yttab_animation:name% cycles through the frames defined in
  config.yml, RGB colours supported
- Built-in display: tab header/footer, player list name format, sidebar scoreboard and
  boss bar, all with placeholder and animation support
- TAB coexistence: when TAB is detected the built-in display is disabled and only the
  %yttab_% placeholders are registered; after /tab reload they are registered again
- PlaceholderAPI expansion: with PAPI installed every YTtab placeholder can be used
  anywhere else

## Compatibility

| Item | Details |
| --- | --- |
| Server | Paper, Folia, Leaves |
| Minecraft | 1.21.1 through 26.3, single jar |
| Java | 17 or newer (built with 21) |
| Soft dependencies | PlaceholderAPI, TAB; both optional |

On Folia everything player related is scheduled on the player's region thread, no
cross-region player access.

## Install

1. Put YTtab-Paper-Folia-1.21.1-26.3-en.jar into plugins.
2. Start the server; on YTFolia 26.3 you can also use /plugins reload instead of a restart.
3. Edit plugins/YTtab/config.yml and run /yttab reload.

## Two ways to use it

1. Without TAB (recommended, YTtab does everything): keep only YTtab.jar, remove
   plugins/TAB.jar, and let YTtab draw the tab list from the display section of config.yml.
2. Keep using TAB: YTtab detects TAB, disables its own display and only registers the
   %yttab_% placeholders. After /tab reload YTtab registers them again, so they never
   fall back to raw text.

To force YTtab's display even with TAB installed, set display.force-own to true.

Running both displays at the same time makes them overwrite each other, so pick one.

## Commands and permissions

| Command | Description | Permission |
| --- | --- | --- |
| /yttab reload | Reload the configuration | yttab.admin (default OP) |
| /yttab info | Show the current value of every placeholder | yttab.use (default everyone) |
| /yttab parse <text> | Parse %yttab_xxx% placeholders in the text | yttab.use |
| /yttab help | Show help | yttab.use |

Alias: /ytt.

## Placeholders

| Placeholder | Description |
| --- | --- |
| %yttab_tps_1% | TPS over the last minute |
| %yttab_mspt% | MSPT |
| %yttab_region_mspt% | MSPT of the player's region |
| %yttab_region_tps% | TPS of the player's region |
| %yttab_region_load% | Load percentage of the player's region |
| %yttab_region_id% | Region id of the player's region |
| %yttab_ping% | Player ping |
| %yttab_online% | Online player count |
| %yttab_online_players_list% | Comma separated online player list |
| %yttab_memory_used% | Used memory (MB) |
| %yttab_memory_max% | Max memory (MB) |
| %yttab_uptime% | Server uptime |
| %yttab_date% | Current date |
| %yttab_time% | Current time |
| %yttab_world% | Display name of the player's world (configured in world-names.yml) |
| %yttab_uuid% | Player UUID |
| %yttab_welcome% | Welcome message (welcome-message in config.yml) |
| %yttab_animation:name% | Play an animation defined in config.yml |

All text supports colour codes (&a, &l, #RRGGBB) and PlaceholderAPI variables.

/yttab info shows the current value of every placeholder and /yttab parse helps to
debug why a text is not being parsed.

## Configuration

- config.yml: English comments, sections debug, welcome-message, animations, display.
- world-names.yml: display names for %yttab_world%, colour codes supported. Generated
  on first start; legacy 世界名称.yml and world_display.yml are migrated automatically.
- placeholder-list.yml: generated documentation of every placeholder of the current
  version, rebuilt on each start.

## Build from source

Needs JDK 21 and Maven:

    mvn package

The result is target/YTtab-Paper-Folia-1.21.1-26.3.jar.

## Notes

- Use either the built-in display or TAB, not both; they overwrite each other's tab list.
- Region placeholders need the YTFoliaTab interface; on plain Paper/Folia they return
  empty values and the other placeholders are unaffected.
- Quote the text passed to /yttab parse when it contains spaces.
