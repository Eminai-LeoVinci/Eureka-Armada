# Eureka Armada & Valkyrien Skies 2 (Unofficial) — Config and Command Reference

Every config option, command and keybind in **Eureka Armada 0.1.5** and **Valkyrien Skies 2 Unofficial v3.3.5**, for Minecraft **1.21.11**, **1.21.1** and **1.20.1** (Fabric).
Use it to look up anything the release pages don't mention. (Mod Menu shows my VS2 port's internal version, 2.4.205 on 1.21.11 and 2.4.12-td.20 on 1.21.1, for the v3.3.5 release.)

> On **1.20.1**, Armada runs on **official VS2 2.4.11**, not on my port. VS2 sections here describe my port (1.21.11 and 1.21.1). Where Armada 1.20.1 brings a port feature itself (ocean waves, snow control, the influence border and camera zoom), its own settings are listed in the Armada sections.

## How to read this

- **Versions** column: *all* means every version the section covers (all three for Armada, 1.21.11 and 1.21.1 for VS2). Otherwise it lists the versions that have it. In the VS2 sections, options marked *Port only* are not in official VS2, so 1.20.1 players won't find them.
- *(0.1.5)* marks something new in Eureka Armada 0.1.5, and *(0.1.4)* something new in 0.1.4. *all (0.1.5)* and *all (0.1.4)* mean it is new on all three versions. *v3.3.4* marks something new in VS2 v3.3.4. VS2 v3.3.5 adds no settings or commands. The Auto-Shipwright's new floater count is on 1.21.11 and 1.21.1 only: 1.20.1 keeps the count its pirate ships are tuned to.
- **Default** is the value a fresh config file gets. Your own file may differ if you or a pack changed it.
- `<argument>` is required, `[argument]` is optional, and `a|b` means pick one.

## Where the files are

All files are in your game's `config` folder (in a server's `config` folder for multiplayer). On 1.20.1, official VS2's own files sit one folder down, in `config/valkyrienskies/`.

| File | Mod | Side | What's in it |
|---|---|---|---|
| `vs_eureka_armada.json` | Armada | client blocks + server blocks | Almost every Armada setting. The `client` and `clientMessages` blocks are personal, and everything starting with `server` is decided by the server. |
| `vs_eureka_armada_recipes.json` | Armada | server | Armada crafting recipes (change, disable or add). |
| `vs_eureka_armada_loottable.json` | Armada | server | What pirate ships carry in their chests and barrels, the blueprints a find can hold, and every Crewman trade. |
| `valkyrienskies-client.toml` | VS2 | client | VS2 visuals, HUD, shaders, sound. |
| `valkyrienskies-server.toml` | VS2 | server | VS2 gameplay, physics feel, waves, command permissions, mod compat. |
| `valkyrienskies-common.toml` | VS2 | both | 1.21.1 only: one developer debug option. |
| `valkyrienskies-core-server.toml` | VS2 | server | The physics engine (on 1.20.1 official VS2 keeps it at `config/valkyrienskies/vs-core-server.toml`). |
| `valkyrienskies_client.json` | VS2 | client | Ship camera zoom limits, the influence border and (1.21.11) ship render distance. 1.21.11 and 1.21.1 only: on 1.20.1 Armada keeps the zoom limits and the influence border in `vs_eureka_armada.json`. |

**Editing:** close the game (or stop the server) before editing a file by hand, then start it again. Settings that a command or the helm menu can change are noted in their row, and those take effect right away.

**Client vs server:** in multiplayer, `server` settings come from the server's files. Your own copy of those only matters in singleplayer.

## Contents

1. [Commands](#commands)
2. [Keybinds and controllers](#keybinds-and-controllers)
3. [In-game settings (no config file)](#in-game-settings-no-config-file)
4. [VS2 config files](#vs2-config-files)
5. [Armada config: vs_eureka_armada.json](#armada-config-vs_eureka_armadajson)
6. [Armada recipe and loot files](#armada-recipe-and-loot-files)

## Commands

Permissions: *anyone* means any player can run it. *operator* means a server operator (or singleplayer with cheats on).

### VS2 commands

#### Ship management

- `/vs delete <ships> [true|false]` — Removes the chosen ships for good. Add true at the end to also clear their blocks (nothing drops and containers are emptied), otherwise the blocks are left behind out of reach. (*1.21.1: permission level 2+ (server config deleteShipCommandPerms in valkyrienskies-server.toml, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs rename <ship> <newName>` — Gives one ship a new name, which is what you type to pick it in other /vs commands. Stick to one word or dashes (like black-pearl), because a name with spaces cannot be typed back in. (*1.21.1: permission level 2+ (server config renameShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs scale <ship> <newScale>` — Resizes one ship. 1 is normal size, 2 is twice as big and 0.5 is half (the smallest allowed is 0.001), and the ship stops moving when resized. (*1.21.1: permission level 2+ (server config scaleShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs set-static <ships> <true|false>` — true freezes the chosen ships in place so physics no longer moves them. false lets them move again. (*1.21.1: permission level 2+ (server config setStaticShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs set-keep-active <ships> <true|false>` — true keeps the chosen ships running (physics, cruise, machines) and the ground under them loaded even when no player is nearby. It only changes ships that are loaded right now, and it costs server performance, so save it for ships that travel on their own. (*Uses the set-static permission. 1.21.1: permission level 2+ (server config setStaticShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs splitting <ships> <true|false>` — true lets a ship break into separate ships when it is cut into unconnected pieces, false keeps it one ship. It only matters when enableConnectivity and enableSplitting are both on in valkyrienskies-core-server.toml (both off by default), and it goes back to true whenever the ship reloads. (*Uses the delete permission. 1.21.1: permission level 2+ (server config deleteShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs teleport <ships> <x y z> [(pitch yaw roll)] [(vx vy vz)] [(spinX spinY spinZ)]` — Moves ships to a position in the dimension you run it from (use /execute in to reach another dimension). Leave out the rotation and the ship is set back level, facing the way it was built, and stops moving. Optional extras go in parentheses like (0 90 0): rotation in degrees (~ means your own facing), then velocity in blocks per second, then spin. (*1.21.1: permission level 2+ (server config teleportShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)

#### Ship repair and cleanup

- `/vs dry <ship>` — Drains one ship. Every water or lava block inside it is removed, waterlogged blocks are dried and seagrass or kelp is broken off (it drops as an item). (*1.21.1: permission level 2+ (server config dryShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs remass <ships>` — Recalculates how heavy the chosen ships are from the blocks they are made of. Use it if a ship floats or handles wrong after block weights were changed (it only works on ships that are loaded right now). (*1.21.1: permission level 2+ (server config remassShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)

#### Snow on ships

- `/vs desnow` — Clears every snow layer off the ship you are standing on, sitting in or looking at. Full snow blocks are left alone. (*Anyone (no permission check, both versions).*)
- `/vs desnow <ships>` — Clears every snow layer off the chosen ships, for example @v for every ship. Full snow blocks are left alone, and ships that are not loaded right now are skipped. (*1.21.1: permission level 2+ (server config desnowShipCommandPerms, default 2). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs snow-accumulation` — Tells you whether snow is currently allowed to settle on ships. (*Anyone (no permission check, both versions).*)
- `/vs snow-accumulation on|off` — on lets snow settle on ships like on any ground, off stops new snow settling on ships (snow already there stays until /vs desnow). The choice is saved to the server config (snowOnShips) so it survives a restart. (*1.21.1: permission level 2+ (fixed in code, no config setting). 1.21.11: any operator (console and command blocks always allowed).*)

#### Ship info

- `/vs get-ship` — Shows the name and id number of the ship you are looking at, up to 10 blocks away. Use that name to pick the ship in other /vs commands. (*1.21.1: permission level 0+, so everyone (server config getShipCommandPerms, default 0). 1.21.11: operators only, the config level is ignored, so it is NOT open to everyone (console and command blocks always allowed).*)
- `/vs get-air [density|temperature|pressure]` — Shows the air density, temperature and pressure at your current height, as the ship physics sees them. Add density, temperature or pressure to show just that one. (*1.21.1: permission level 0+, so everyone (server config getAirValuesPerms, default 0). 1.21.11: operators only, the config level is ignored, so it is NOT open to everyone (console and command blocks always allowed).*)
- `/vs get-gravity` — Shows how strong gravity is for ships in the dimension you are in. (*Uses the get-air permission. 1.21.1: permission level 0+, so everyone (server config getAirValuesPerms, default 0). 1.21.11: operators only, the config level is ignored (console and command blocks always allowed).*)

#### Physics engine (admin)

- `/vs backend engine [krunch|DEFAULT|physx|jolt]` — With no engine named it shows which physics engine ships use, otherwise it switches to that one. krunch and DEFAULT are the normal engine, physx and jolt are experimental, and the switch is not written to the config file, so set physicsBackend in valkyrienskies-core-server.toml to keep it after a restart. (*1.21.1: permission level 4 (server config changeBackendCommandPerms, default 4). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)
- `/vs backend lodDetail [amount]` — Shows or sets how detailed ship collision shapes are (lowest value -1). Higher is more precise but heavier on the server, and the change is not written to the config file, so set lodDetail in valkyrienskies-core-server.toml to keep it after a restart. (*1.21.1: permission level 4 (server config changeBackendCommandPerms, default 4). 1.21.11: any operator, the config level is ignored (console and command blocks always allowed).*)

#### Testing

- `/vs perf-test spawn-ship-cube <size>` — Testing tool that spawns a cube of one-block iron ships in front of you, size by size by size (1 to 20, so up to 8,000 ships), and reports how long it took. It can badly lag or freeze a server, so keep it off live worlds. (*Anyone. There is no permission check at all (both versions). Must be run by a player.*)

#### Ship carry border (client)

- `/vs influence-border` — Lists how far, in blocks, the carry border reaches past each of the six sides of a ship, and whether the wireframe is showing. From 0.1.4, with Armada's dynamicInfluence on, these are the configured values, which shift every ship's length-sized border (2 is no shift). (*Anyone (runs on your own client, no server permission needed).*, *client command*)
- `/vs influence-border <true|false>` — Shows or hides a thin blue box around every ship that marks its carry border. It is off by default and turns off again when you restart. From 0.1.4, with Armada's dynamicInfluence on, each box is that ship's own border, sized by her length. (*Anyone (runs on your own client, no server permission needed).*, *client command*)
- `/vs expand-influence <amount> <Top|Bottom|Left|Right|Front|Back>` — Pushes the carry border out by that many blocks on one side of every ship (Front is the bow). While you jump, fall, glide or fly off a moving ship you keep moving with it until you cross this border. (*Anyone (runs on your own client, no server permission needed).*, *client command*)
- `/vs contract-influence <amount> <Top|Bottom|Left|Right|Front|Back>` — Pulls the carry border in by that many blocks on one side, never closer than the hull itself (0). Applies at once and is saved to valkyrienskies_client.json. (*Anyone (runs on your own client, no server permission needed).*, *client command*)

#### Shader toggles (client)

- `/vs ship-shadows <true|false>` — Turns ship shadows under Iris shaders on or off until you restart. The saved default is renderShipShadows in valkyrienskies-client.toml (on). (*Anyone (runs on your own client, no server permission needed).*, *client command*, *1.21.11 only*)
- `/vs ship-emissive <true|false>` — Turns shader lighting for ship blocks on or off until you restart, so lanterns, glowstone and lava aboard glow like on land. Off can win back some FPS with heavy shaders (saved default is renderShipBlockIds in valkyrienskies-client.toml, on). (*Anyone (runs on your own client, no server permission needed).*, *client command*, *1.21.11 only*)

### Eureka Armada commands

Armada adds the `/armada` command tree and several `/vs` subcommands. They exist only when Armada is installed.

#### Armada fleets

- `/armada bind <parent> <child>` — Welds the child ship to the parent ship so the whole fleet sails as one vessel, the same as the helm menu's Armada Child box. Both ships must be loaded, in the same dimension and stopped. The child cannot already have a parent or lead a fleet of her own, and the parent cannot be another ship's child. (*anyone*)
- `/armada unbind <child>` — Releases a child ship from her parent so she sails on her own again. The ship must be loaded, so get close to it first. (*anyone*)
- `/armada list` — Lists every loaded ship that is part of an armada, with her parent or her children. (*anyone*)

#### Routes

- `/armada route list` — Lists every recorded route in your current dimension with its number, name and length in metres. It also marks which routes can be replayed and how many ships are flying each one. (*anyone*)
- `/armada route info <route>` — Shows one route's length and points and, if it was recorded with timing, its lap time, speeds and stops. Name the route by its number or its name, in quotes if the name has spaces. (*anyone*)
- `/armada route rename <route> <name>` — Gives a route a new name. Put a name with spaces in quotes. (*anyone*)
- `/armada route delete <route>` — Deletes a route for good and stops any ship that was flying it. (*anyone*)
- `/armada route stop` — Stops the ship you are standing on or seated in from following a route. Run on a child ship, it stops the whole armada. (*anyone*)

#### Submarine and hull air

- `/armada subair <ship> waterline` — Fills the air the sea can only reach by climbing over the ship's sides with sub air, judged from where she floats right now, so an open-decked hull riding low gets a dry inside. With no water around her it fills only sealed air, like enclosed. It does not make her a submarine, only the helm's Submarine box at assembly does that. (*operator (level 2)*, *1.21.11, 1.21.1 only*)
- `/armada subair <ship> enclosed` — Fills only the air that is fully sealed off from the outside with sub air, the dry air that keeps a submerged hull free of water. An open-topped hull gets very little this way. (*operator (level 2)*)
- `/armada subair <ship> all` — Fills every air block inside the ship's box with sub air, sealed or not. (*operator (level 2)*)
- `/armada subair <ship> hull` — Fills a boat's hull air the way assembly does: her sealed rooms, plus the open space inside her walls up to just below her lowest wheel. With no wheel aboard only her sealed rooms are filled. (*operator (level 2)*, *1.21.11, 1.21.1 only*)
- `/armada subair <ship> clear` — Removes the ship's sub air, and on 1.21.11 and 1.21.1 her hull air too. There, clearing a submarine also takes away her dry inside and her ability to dive until she is filled again. (*operator (level 2)*)

#### Cannon tuning

- `/armada cannons [info]` — Prints every cannon setting in chat. Change them with the commands below, and each change is saved to the server's vs_eureka_armada.json at once. (*operator (level 2)*)
- `/armada cannons reload <1x|2x|3x|all> [seconds]` — Shows or sets how many seconds each gun takes to reload with a 1, 2 or 3 gunpowder charge, or all three at once. Defaults are 2, 4 and 6 seconds per gun. (*operator (level 2)*)
- `/armada cannons speed <1x|2x|3x|all> [blocks per tick]` — Shows or sets how far a cannonball travels each tick for each charge. Higher gives longer range and flatter shots, defaults 3.5, 5.0 and 6.5. (*operator (level 2)*)
- `/armada cannons gravity <1x|2x|3x|all> [blocks per tick squared]` — Shows or sets how fast a cannonball drops in flight for each charge. Higher lobs the shot and lower flattens it, defaults 0.025, 0.05 and 0.075. (*operator (level 2)*)
- `/armada cannons drag <1x|2x|3x|all> [share kept per tick]` — Shows or sets the share of its speed a cannonball keeps each tick. 1.0 means no drag and lower values slow the shot and shorten its range, defaults 0.97, 0.98 and 0.99. (*operator (level 2)*)
- `/armada cannons fire-at-will <crew|pirate> [seconds]` — Shows or sets the reload time every gun uses while Fire at Will is on, for your crews or for pirate ships. 0 lets each gun keep its normal reload, default 3 seconds for both. (*operator (level 2)*)
- `/armada cannons max-flight-seconds [seconds]` — Shows or sets how many seconds a cannonball can fly before it vanishes. Raise it for very long shots, default 24. (*operator (level 2)*)
- `/armada cannons voxy-lod [on|off]` — Shows or sets whether craters that cannonballs blow in the world show up in Voxy's distant terrain right away. Does nothing without Voxy, default on. (*operator (level 2)*, *1.21.11, 1.21.1 only*)
- `/armada cannons chunk-loading [on|off]` — Shows or sets whether a flying cannonball keeps the chunks along its path loaded, like an ender pearl. Off, a shot that leaves the loaded area freezes until someone comes near, default on. (*operator (level 2)*)

#### Cannonball and ship fire tuning

- `/armada cannonballs [info]` — Prints every cannonball damage and ship fire setting in chat. Changes made with the commands below are saved to the server's vs_eureka_armada.json at once. (*operator (level 2)*)
- `/armada cannonballs <copper|iron|steel|gold|netherite> guaranteed [blocks]` — Shows or sets how many blocks a ball of that metal always destroys. Defaults: copper 1, iron 2, steel 3, gold 2, netherite 6. (*operator (level 2)*)
- `/armada cannonballs <copper|iron|steel|gold|netherite> extra-chances [chances]` — Shows or sets the percent chances of destroying extra blocks, written like 80,70,50, where each number is one more block that may go. Defaults: copper 75,50,25, iron 80,70,50, steel 80,60,40,20, gold 90,85,75,65,50,25,10, netherite 80,70,60,40,20,10. (*operator (level 2)*)
- `/armada cannonballs <copper|iron|steel|gold|netherite> incendiary [fires]` — Shows or sets how many fires an incendiary round of that metal starts around the hit, after the hole is made. Defaults: copper 2, iron 3, steel 4, gold 5, netherite 9. (*operator (level 2)*)
- `/armada cannonballs explosive guaranteed [blocks]` — Shows or sets the extra blocks every explosive round always destroys, on top of its metal's own amount. Default 3. (*operator (level 2)*)
- `/armada cannonballs explosive chances [chances]` — Shows or sets an explosive round's own extra-block chances in percent, written like 60,30. Default 60,30. (*operator (level 2)*)
- `/armada cannonballs explosive sphere [on|off]` — Shows or sets whether explosive rounds blow a round crater where they hit. Off, they bore through like solid shot, default on. (*operator (level 2)*)
- `/armada cannonballs explosive radius [blocks]` — Shows or sets one fixed blast radius for every explosive round. 0 lets the damage roll pick the size, default 0. (*operator (level 2)*)
- `/armada cannonballs explosive max-radius [blocks]` — Shows or sets the largest blast radius allowed, so one huge blast cannot stall the server. Default 24. (*operator (level 2)*)
- `/armada cannonballs armor-piercing strikes [percents]` — Shows or sets how hard each strike of an armor-piercing round hits, as percents of its first hit, written like 100,75,50,25. The number of entries is how many times the round strikes, default 100,75,50,25. (*operator (level 2)*)
- `/armada cannonballs emerald guaranteed [rungs]` — Shows or sets how many of a metal's extra-block chances an emerald round makes certain. It raises the lowest roll, never the highest. Default 2. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald max-enchantments [count]` — Shows or sets how many enchantments an enchanting table will put on one ball. Commands are not held to it. Default 3. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald homing-strength [0-100]` — Shows or sets how hard a Homing round steers. 0 does nothing, 100 always hits unless something is in the way. Default 100. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald homing-range [blocks]` — Shows or sets how far a Homing round looks for a ship. Default 256. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald homing-high-angle [degrees]` — Shows or sets how high a gun has to be aimed for a Homing round to go over the top and drop on the deck instead of into the hull. Default 30. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald velocity-speed [percents]` — Shows or sets the extra speed of Velocity I to V, in percent. Default 25,50,80,115,160. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald velocity-drop [percents]` — Shows or sets how much gravity and drag a Velocity I to V round still feels, in percent. Default 85,65,45,25,8. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald velocity-range [blocks]` — Shows or sets how far a Velocity round flies before it vanishes. Default 1024. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald incendiary-blocks [counts]` — Shows or sets how many blocks Incendiary I to III sets alight. Default 6,11,16. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald incendiary-spread [seconds]` — Shows or sets how long fire spreads on the ship after Incendiary I to III. Default 10,20,30. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald storm-strikes [counts]` — Shows or sets how many lightning bolts Storm Caller I to III calls down. Default 6,10,14. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald storm-fires [count]` — Shows or sets the most blocks one bolt sets alight. Default 3. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald storm-damage [points]` — Shows or sets what one lightning bolt does to anyone within about 3 blocks, 2 points to a heart. Default 5. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald freeze-seconds [seconds]` — Shows or sets the longest a frozen ship is held. 0 turns Freeze off. Default 20. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald breach-bonus [blocks]` — Shows or sets how many more blocks a Breach round's explosion is worth than an explosive round's. Default 1. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald bomb-radius [blocks]` — Shows or sets how much wider than an explosive round's the explosion of Bomb I to III is, in blocks of radius. Default 0.75,1.5,2.25. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald boarding-damage [points]` — Shows or sets what a Boarding round costs the one it brings along, 2 points to a heart. Default 5, like an ender pearl. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald boarding-shield [seconds]` — Shows or sets how long nothing can hurt them after they arrive. Default 0.6. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald boarding-gunner [seconds]` — Shows or sets how long a crew gunner stays where his Boarding round took him before he is back at his gun. Default 5. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald windburst-range [blocks]` — Shows or sets how far Windburst I to V reaches. Default 10,20,30,40,50. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald windburst-lift [blocks]` — Shows or sets how high Windburst I to V throws someone right at the impact. Default 2.5,5,7.5,10,12.5. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald windburst-throw [blocks]` — Shows or sets how far away Windburst I to V throws someone right at the impact. Default 4,8,12,16,20. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs emerald windburst-edge [percent]` — Shows or sets how much of its strength Windburst has left at the edge of its range. Default 50. (*operator (level 2)*, *all (0.1.5)*)
- `/armada cannonballs fire spreads [true|false]` — Shows or sets whether fire on ships spreads like normal fire. Off, a fire only burns the block it sits on and goes out, and crews only fight fires while this is off, default false. (*operator (level 2)*)
- `/armada cannonballs fire burn-min [seconds]` — Shows or sets the shortest time a fire on a ship takes to burn through its block. Default 3 seconds. (*operator (level 2)*)
- `/armada cannonballs fire burn-max [seconds]` — Shows or sets the longest time a fire on a ship takes to burn through its block. Raise both times to give a crew time to answer, default 20 seconds. (*operator (level 2)*)
- `/armada cannonballs fire watch-horizontal [blocks]` — Shows or sets how far along the deck a crew firefighter spots a fire. Default 28 blocks. (*operator (level 2)*)
- `/armada cannonballs fire watch-vertical [blocks]` — Shows or sets how far above or below them a crew firefighter spots a fire. Default 14 blocks. (*operator (level 2)*)
- `/armada cannonballs fire watch-douse [blocks]` — Shows or sets how close a firefighter must get to put a fire out, even through a deck. Default 4 blocks. (*operator (level 2)*)
- `/armada cannonballs fire watch-rest [seconds]` — Shows or sets how long a firefighter rests after putting out a fire before heading for the next one. Default 2 seconds. (*operator (level 2)*)

#### Ocean waves

- `/armada waves [info]` — Prints the ocean swell settings that make floating ships bob, pitch and roll. Changes save at once, to VS2's valkyrienskies-server.toml on 1.21.11 and 1.21.1 and to vs_eureka_armada.json on 1.20.1. (*operator (level 2)*)
- `/armada waves <on|off>` — Turns the wave bob for floating ships on or off. Turn it off on flat vanilla water with no wave shader, default on. (*operator (level 2)*)
- `/armada waves height [blocks]` — Shows or sets the swell height in blocks. It must match your wave shader's height so ships ride the visible waves, default 4. (*operator (level 2)*)
- `/armada waves speed [multiplier]` — Shows or sets how fast the swell travels. Match it to the shader, default 1. (*operator (level 2)*)
- `/armada waves scale [multiplier]` — Shows or sets the horizontal size of the waves, and higher packs them closer together. Match it to the shader, default 1. (*operator (level 2)*)
- `/armada waves stiffness [value]` — Shows or sets how strongly ships are pulled to follow the waves. Higher hugs the waves more tightly, default 8. (*operator (level 2)*)
- `/armada waves damping [value]` — Shows or sets how much the bob is calmed. Higher is steadier and stops a ship rocking on and on, default 3. (*operator (level 2)*)
- `/armada waves grid [points per side]` — Shows or sets how many points along each side of a hull are checked against the waves. More gives smoother pitch and roll for a little more server work, default 3. (*operator (level 2)*)
- `/armada waves iterations [count]` — Shows or sets the detail passes in the wave shape. Keep it the same as the shader, default 13. (*operator (level 2)*)
- `/armada waves phase [seconds]` — Shows or sets a time shift to line the ship's bob up with the visible waves. Default 0. (*operator (level 2)*)

#### Shipwright

- `/armada shipwright bench` — Shows both Shipwright's Bench settings below. (*operator (level 2)*)
- `/armada shipwright bench menu [on|off]` — Shows or sets whether right-clicking a Shipwright's Bench empty-handed opens the shipwright's book with no villager needed. Saved to the server's vs_eureka_armada.json, default on. (*operator (level 2)*)
- `/armada shipwright bench blueprint [on|off]` — Shows or sets whether a Shipwright's Bench takes blueprints and Hearts of the Sea with no villager needed. Default on. (*operator (level 2)*)
- `/armada shipwright villager [on|off]` — Shows or sets whether right-clicking a shipwright villager opens the shipwright's book. Off, the villager points you to a bench but still takes blueprints and sells shelf space, default on. (*operator (level 2)*)

#### Ship building helpers

- `/vs get-ship-weight <ship> floater` — Shows the ship's weight and how many floaters she needs to stay afloat and to ride high and dry, next to how many she has. The counts include the server's floater boost. On 1.21.11 and 1.21.1 (0.1.4), for a ship assembled since then, the counts are what her own blocks fall short of: floaters to keep her deck dry, and floaters for the Auto-Shipwright's waterline. Floaters and balloons only work on a ship with a helm aboard. (*anyone*)
- `/vs get-ship-weight <ship> balloon` — Shows the ship's weight and how many balloons she needs to climb, next to how many she has. The counts include the server's balloon boost. (*anyone*)
- `/vs auto-shipwright floater <true|false>` — When on, each ship you assemble from a helm has hull blocks swapped for floaters from your inventory so she floats at the waterline, free in creative. It stays on for you until you turn it off or the server restarts. (*anyone (players only)*)
- `/vs auto-shipwright balloon <true|false>` — When on, each ship you assemble from a helm has hull blocks swapped for balloons from your inventory so she can fly, free in creative. It stays on for you until you turn it off or the server restarts. (*anyone (players only)*)
- `/vs auto-shipwright balloon-replace-all <true|false>` — When on, every block that can become a balloon is turned into one at assembly, for ships built to be all lift. Turning it on also turns on balloon fitting. (*anyone (players only)*)

#### Ship templates

- `/vs template save <ship> <folder/name>` — Saves a loaded ship as a template in the world's generated/vs_eureka/structures folder. The name needs a folder, like pirate/my-sloop, and may only use lowercase letters, numbers, dashes, underscores, dots and slashes. (*operator (level 2)*)
- `/vs template load <name>` — Places a saved template as loose blocks at your position, without checking what is in the way. Assemble it with a helm to make it a ship. (*operator (level 2)*)
- `/vs template info <name>` — Shows a template's size, block count, weight, the floaters and balloons it needs, and the materials it uses most, up to 12 of them. (*operator (level 2)*)
- `/vs template check <name>` — Tests whether a template would fit at your position without placing anything. If not, it names the first block in the way. (*operator (level 2)*)
- `/vs template delete <name>` — Deletes a template saved in this world, from memory and from disk. Templates built into the mod cannot be deleted, and blueprint/ and bottled/ templates belong to players, so delete those with care. (*operator (level 2)*)
- `/vs template list` — Lists Armada's ship templates, the pirate hulls built into the mod included, grouped as pirate hulls, blueprints, bottled ships and hand-saved ones, up to 8 of each. (*operator (level 2)*)
- `/vs template <pirate|blueprint|bottled|other> list` — Lists every template in one group, up to 100. (*operator (level 2)*)

#### Pirates

- `/vs pirate set-mark <normal|pirate|taken>` — Changes the helm you are looking at to a normal (blue), pirate (black) or taken (white) wheel. For testing only, a hand-marked wheel never becomes a working pirate ship. A pirate wheel cannot be used or mined, and a pirate or taken wheel never drops as an item, so set it back to normal before you break it. (*operator (level 2)*)
- `/vs pirate test-hull` — Builds the reference pirate sloop, crew and all, as loose blocks in front of you. Assemble her at the wheel, then capture her. (*operator (level 2)*)
- `/vs pirate capture <ship> <folder/name>` — Saves a ship as a pirate hull together with the crew standing aboard, who can be illagers, witches, zombies, drowned, skeletons, strays or piglins. She needs exactly one wheel, and the name needs a folder, like pirate/sloop. Pirate generation only uses the hull once a datapack adds it to the pirate ship pool. (*operator (level 2)*)
- `/vs pirate list` — Lists every pirate site in your dimension with its position, hull and what it is doing. (*operator (level 2)*)
- `/vs pirate prune` — Removes leftover pirate sites that no longer have a wheel. Real sites, including ones whose ship has sailed away, are left alone. (*operator (level 2)*)
- `/vs pirate arm` — Wakes the nearest loaded sleeping pirate ship at once, with you as the intruder. The pirate limit or cooldown can still refuse it. (*operator (level 2)*)
- `/vs pirate regen` — Makes the nearest pirate site that is waiting to bring its ship back do it now. The usual placement checks still apply. (*operator (level 2)*)
- `/vs pirate aim <x> <y> <z>` — Every cannon on the ship you are standing on aims at that point and fires, and chat shows each gun's angle or why it could not fire. A gunnery test with no pirates needed. (*operator (level 2)*)

#### Ship upkeep

- `/vs set-keep-active <true|false>` — Sets Keep Active on the ship you are looking at, the same as the helm's checkbox. A kept-active ship keeps moving and simulating with no player nearby. (*config-controlled: VS2's setStaticShipCommandPerms (default level 2)*, *1.20.1 only*)
- `/vs set-keep-active <ships> <true|false>` — Sets Keep Active on the ships you name, by ship name or VS2 selector. Reports how many ships changed. (*config-controlled: VS2's setStaticShipCommandPerms (default level 2)*, *1.20.1 only*)
- `/vs desnow` — Clears every snow layer off the ship you are on, sitting in or looking at. Full snow blocks are building material and stay. (*anyone*, *1.20.1 only*)
- `/vs desnow <ships>` — Clears snow layers off the ships you name, for example @v for every ship. (*operator (level 2)*, *1.20.1 only*)
- `/vs snow-accumulation` — Says whether snow is allowed to settle on ships. (*anyone*, *1.20.1 only*)
- `/vs snow-accumulation <on|off>` — Lets snow settle on ships in snowy weather or keeps it off them. Saved to the server's vs_eureka_armada.json, default on. (*operator (level 2)*, *1.20.1 only*)

#### Ship Bottles

- `/armada bottles return-seconds [seconds]` — Shows or sets how many seconds a thrown Ship Bottle (or Splash Ship Bottle, 0.1.4) has to get back to its thrower before it appears in their inventory (shipBottleReturnSeconds). 0 sends it straight to the inventory, and -1 lets a waiting bottle stay put until a player comes to it. Saved to the server's vs_eureka_armada.json at once. (*operator (level 2)*, *all (0.1.4)*)

#### Ships and plants

- `/armada kelp-mower [on|off|occlude]` — Shows or sets what moving ships do to the plants their hulls pass through (kelpMower). on: ships quietly cut away kelp, cactus and sugar cane, and the rest of the plant above the cut. off: ships cut no plants. occlude: kelp and seagrass are left standing, and each player's game hides the kelp, seagrass and sea pickles inside a ship's dry air (not with a shader pack, where they stay visible), while cactus and sugar cane are still cut. Saved to the server's vs_eureka_armada.json at once, and every player's game is told straight away. The occlude mode is 1.21.11 and 1.21.1 only, and on 1.21.11 the hiding needs Sodium. On 1.20.1, where official VS2 has no plant mower, this mower is new and takes on or off: occlude is refused ("1.21.x only") and nothing is saved. (*operator (level 2)*, *all (0.1.4)*)

#### Cannonball display

- `/vs cannonball-render-distance [blocks]` — Shows or sets how far away you can see cannonballs in flight, saved to your own config. The server stops sending shots past 1024 blocks anyway, default 1024. (*anyone (client-side, no server check)*, *client command*)

#### Ship influence border

- `/vs influence-border [true|false]` — With no value, prints how far past each face of a hull you stay carried by a ship while in the air. true or false shows or hides a blue wireframe of that border around every loaded ship, off at every launch. (*anyone (client-side, no server check)*, *client command*, *1.20.1 only*)
- `/vs expand-influence <blocks> <Top|Bottom|Left|Right|Front|Back>` — Grows one face of the influence border by that many blocks and saves it to your config. Front is always the bow, default 2 blocks on every face. (*anyone (client-side, no server check)*, *client command*, *1.20.1 only*)
- `/vs contract-influence <blocks> <Top|Bottom|Left|Right|Front|Back>` — Shrinks one face of the influence border by that many blocks and saves it to your config. It never goes below 0, the bare hull. (*anyone (client-side, no server check)*, *client command*, *1.20.1 only*)

#### Submarine and hull fog rendering

- `/vs sub-occluder <on|off>` — Turns on or off the fix that hides the sea showing inside a hull at the waterline. Saved to your own config, default on. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs sub-occluder debug` — Turns the occluder on and tints the pixels it fixes green. The tint lasts until you switch the occluder on or off again or restart the game. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs sub-occluder iris <true|false>` — With a shaderpack, also runs the waterline fix by drawing the sea twice, behind the hull and in front of it. Experimental, default off. (*anyone (client-side, no server check)*, *client command*, *1.21.11 only*)
- `/vs sub-occluder mask <true|false>` — With a shaderpack, keeps the sea's surface from cutting through a hull's dry rooms. Default on. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-sub-fog <true|false>` — Turns on or off the underwater fog seen through the windows of a submerged submarine, without a shaderpack. The inside of the hull stays clear, default on. Called `/vs sub-fog` before 0.1.5, as were the three below. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-sub-fog <start> <end>` — Sets where that underwater fog starts and where it is full, in blocks from the camera. A smaller end is murkier, defaults 10 and 48. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-sub-fog radius <chunks>` — Sets how far the clearer water around a submerged submarine reaches past her hull, from 0 to 2048 chunks. 0 turns the clear sphere off, default 16. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-sub-fog strength <center> <edge>` — Sets how thick the sea is at the middle and at the edge of that clear sphere, in percent of the plain sea from 1 to 100. The edge cannot be lower than the center, defaults 10 and 100. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-hull-fog <true|false>` — Turns on or off the fog on the sea seen from aboard a boat with hull air, without a shaderpack. It uses the vanilla sub fog's start, end and strengths, default on. Called `/vs hull-fog` before 0.1.5. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-hull-fog radius <chunks>` — Sets how far the hull fog's clearer water reaches past the hull, from 0 to 2048 chunks. 0 is the plain sea, default 4. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-sub-fog2 <true|false>` — Turns on or off the sub surface fog, the hull fog's look aboard a submarine while the camera is not under water in her air, such as on her deck. Without a shaderpack, default on. Called `/vs sub-fog2` before 0.1.5. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs vanilla-sub-fog2 radius <chunks>` — Sets how far the sub surface fog's clearer water reaches past the hull, from 0 to 2048 chunks. 0 is the plain sea, default 4. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs shader-sub-fog <true|false>` — Turns on or off the underwater fog seen from under the water inside a submarine, with a shaderpack. Works with any pack. Off leaves that view to the pack, default on. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-sub-fog <start> <end>` — Sets how many blocks of sea past her hull stay clear, and after how many the view is wholly the sea's colour. Also used by the two shader fogs below, defaults 0 and 96. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-sub-fog radius <chunks>` — Sets how far the clearer water around a submerged submarine reaches past her hull, from 0 to 2048 chunks. Bigger sees farther. It shows only with a center strength below 100. At the surface `/vs shader-sub-fog2 radius` counts instead, and the one goes over into the other as she dives. 0 turns it off, default 6. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-sub-fog strength <center> <edge>` — Sets how thick the sea is at the middle and at the edge of that clearer water, in percent of the plain sea from 1 to 100. The edge cannot be lower than the center. Lower sees farther. Also used by the two shader fogs below, defaults 30 and 90. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-sub-fog2 <true|false>` — Turns on or off the same fog for a submarine at the surface while the camera is not under water in her air, such as in her upper rooms, on her deck, on a dock beside her or in the air above her. Only the sea seen through her is fogged, the open water beside her stays the pack's. Default on. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-sub-fog2 radius <chunks>` — Sets how far that fog's clearer water reaches past the hull, from 0 to 2048 chunks. It shows only with a center strength below 100. 0 is the plain sea, default 6. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-hull-fog <true|false>` — Turns on or off the same fog for a boat with hull air, seen from her hold, her cabins, her deck or from outside. Only the sea seen through her is fogged. It uses the shader sub fog's start, end and strengths, default on. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-hull-fog radius <chunks>` — Sets how far the shader hull fog's clearer water reaches past the hull, from 0 to 2048 chunks. It shows only with a center strength below 100. 0 is the plain sea, default 6. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog <true|false>` — Turns all three shader fogs and the glass drawn with them on or off at once. Default on. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog color <hex>` — Sets the sea colour the shader fogs fade to where the pack's own has not been measured, as six hex digits without a #. It is the night colour, daylight brightens it. A boat, and a submarine with her top above the water, always use this one, and a dive goes over from it into the pack's own, or the darker one of the deep, within 48 blocks. Default 1D3554. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog day <brightness>` — Sets how much brighter that colour is at noon near the surface, from 1 to 10. Default 3. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog linear <true|false>` — Mixes the fog into the picture in linear light, the way its look was tuned. Default on. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog glass <true|false>` — Draws a ship's glass again over the fog so its frames stay visible, and keeps the pack's reflections off it. Default on. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog glass-brightness <brightness>` — Sets how bright that glass is, from 0 to 4. Default 1. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog swim-end <blocks>` — Sets how far a submerged submarine's glass can be seen while you swim near her, from 4 to 256 blocks. Default 48. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog depth-min <share>` — Sets how dark the sea colour gets deep down where the pack's own has not been measured, from 0 (black) to 1 (no darker). Default 0.35. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog measure <true|false>` — Lets the fog take the pack's own underwater colour, picked up while you swim. Default on. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog measure-reset` — Forgets the colours picked up so far. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog eye-light <level>` — Sets how much sky light the shaderpack is told there is at your eye inside a submerged submarine, from 0 to 15. Deep down the real answer is 0, and packs then take the submarine for a cave and lay a blue or grey haze over the seabed. 0 leaves it that way, default 15. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog hull-light <true|false>` — Lights the outside of a submerged submarine by the sea around her instead of the open sky, so she does not glow or mirror the sky deep down. Default off. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs shader-fog debug <view>` — Shows what the fog is doing, from 0 (off) to 3, until the game is restarted. (*anyone (client-side, no server check)*, *client command*, *0.1.5, 1.21.11, 1.21.1 only*)
- `/vs sub-shader <true|false>` — With a shaderpack, true lets the pack show its full underwater look inside a submerged hull, interior included. Does nothing without a shaderpack, default false. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)
- `/vs sub-window <true|false>` — With a shaderpack, shows a submerged hull's inside as dry air and draws her glass through the pack after the sea. Default on. (*anyone (client-side, no server check)*, *client command*, *1.21.11 only*)
- `/vs sub-sheets <true|false>` — With window water on, also lays a sheet of the shaderpack's water just inside each submerged window. Most packs make it look like an aquarium wall, so it is off by default. From 0.1.5 it does not show while the shader fog draws. (*anyone (client-side, no server check)*, *client command*, *1.21.11 only*)
- `/vs sub-status` — Prints what the submarine rendering is doing right now: the occluder (and from 0.1.4 its kelp hiding), the fogs, the shaderpack and more. Handy to paste into a bug report. (*anyone (client-side, no server check)*, *client command*, *1.21.11, 1.21.1 only*)

#### Reading the command list

- `<thing>` must be typed, `[thing]` can be left off, and `a|b` means type one of the words.
- **Ships.** Wherever a command asks for a ship (`<ship>`, `<parent>`, `<child>`, `<ships>`), type the ship's name as VS2 shows it (its slug, such as `the-mogus`) or a VS2 selector such as `@v[slug=the-mogus]`. `@v` alone means every ship. A command that needs one ship refuses a selector that matches more than one, unless just one of them is loaded, and then that one is used.
- **Operator (level 2)** means cheats on in single-player, or op on a server.
- **Server commands** run on the server and change the server's settings. **Client-only commands** run in your own game, change only what you see, and save to the `client` part of your own `config/vs_eureka_armada.json`. The `/vs influence-border` wireframe and the `/vs sub-occluder debug` tint are not saved and go away when you restart. Client-only commands work on any server.
- **Tuning commands** (`/armada cannons`, `/armada cannonballs`, `/armada waves`, `/armada shipwright`, and from 0.1.4 `/armada kelp-mower`): leave the value off to see the current setting. Give a value to change it at once and save it to the server's `config/vs_eureka_armada.json`. On 1.21.11 and 1.21.1, `/armada waves` saves to the `["Ocean Waves"]` section of VS2's `config/valkyrienskies-server.toml` instead. On 1.20.1, Armada's `/vs snow-accumulation` works the same way and also saves to `vs_eureka_armada.json`.
- Armada's `/vs ...` commands sit next to VS2's own `/vs` commands. On 1.21.11 and 1.21.1, `/vs set-keep-active`, `/vs desnow`, `/vs snow-accumulation`, `/vs influence-border`, `/vs expand-influence` and `/vs contract-influence` come from the VS2 port. On 1.20.1, official VS2 2.4.11 does not have them, so Armada adds them itself.
- No Armada command is bound to a key.

## Keybinds and controllers

Change these in **Options → Controls → Key Binds**.

### VS2

| Control | Default | Versions | What it does |
|---|---|---|---|
| Ascend | Not bound | 1.21.11 | Extra climb key while steering a ship from a helm. Space (Jump) always climbs as well, so this is mainly for putting climb on a controller button. |
| Descend | V | all | Hold while steering a ship from a helm to make it go down. |
| Cruise | C | all | Press while steering a ship from a helm to switch cruise control on or off, so the ship keeps going without holding the keys. |
| Sit Down (on Ship) | X | all | Sits you down as a passenger on the ship you are standing on, so you ride smoothly with it. Press Shift to stand up, and it does nothing when you are not on a ship. |

#### Controller (gamepad) controls, VS2 port (1.21.11 and 1.21.1)

No setup needed. VS2 reads the controller directly, so Xbox, PlayStation and Switch Pro pads work, and so do most unknown pads. A pad you plug in mid-game is picked up within about 2 seconds.

- **D-pad Up** (steering at a helm): climb. Same as Space (or the Ascend key on 1.21.11).
- **D-pad Down** (steering at a helm): go down. Same as the Descend key (V).
- **D-pad Left / Right** (seated, in the same views where the mouse wheel zooms, see below): zoom the ship camera in / out. Hold to sweep the whole range in under a second.
- **Your controller mod's change-view button** (seated): goes first person, behind, front, ship view, then back to first person.
- While you are seated, the D-pad belongs to the ship. Anything else your controller mod puts on the same button (Pick Block, for example) is skipped, and a chat box or radial menu it opens is closed again.
- The bumpers and right stick are read too, but only Eureka Armada uses them (ship screens). See the Armada section.
- Cruise and Sit Down have no fixed pad button. To put them on the pad, bind them in your controller mod's keybind screen. On 1.21.11 the unbound Ascend key is there for the same reason.
- 1.20.1: official VS2 2.4.11 has no controller support. Eureka Armada 1.20.1 brings its own (see the Armada section).

#### Keyboard and mouse while seated on a ship (1.21.11 and 1.21.1)

- **F5 (Toggle Perspective)**: first person, behind, front, ship view, Shoulder Surfing (if installed), then first person again. On foot, F5 works as normal.
- **Mouse wheel**: at a helm or ship seat, while the ship view is on screen, the wheel zooms the ship camera in and out instead of scrolling the hotbar. Riding anything else on a ship (a minecart, for example), every third-person view zooms. In every other view it scrolls the hotbar as normal. The limits are shipCameraZoomMin and shipCameraZoomMax in valkyrienskies_client.json.
- **Shift**: stand up from a seat. When you stand up, the camera goes back to first person. If you log out while seated, your camera comes back the same way when you log in.

#### Choosing ships in /vs commands

- `<ships>` and `<ship>` take a ship's name, for example `black-pearl` (Tab completes it), or `@v` for every ship on the server in every dimension, or `@v[slug=<name>,id=<number>,limit=<count>]` to narrow it down.
- Commands that say `<ship>` work on one ship only. If several ships match you get an error, unless just one of them is loaded, and then that one is used.
- `/vs get-ship` tells you the name and id of the ship you are looking at.
- Ships that are not loaded right now can still be picked, but set-keep-active, splitting, remass and desnow only change ships that are loaded.
- `/vs dry`, `/vs delete ... true`, `/vs remass` and `/vs desnow <ships>` work on blocks in the dimension you run them from. For a ship in another dimension, run them with `/execute in <dimension> run ...`.
- Some `/vs` commands run on your own game (client) and others on the server. Both kinds show up together when you press Tab after `/vs `.

### Eureka Armada

| Control | Default | Versions | What it does |
|---|---|---|---|
| Halt (at a helm) | H | all | Hold it at a helm and the ship comes to a gradual stop along her course, cruise or not. Turning, climbing and diving stay free, and a small Halting / Halted line shows above the hotbar. |
| Sway to port (at a helm) | Left Arrow | all | Slides the ship sideways to port while you sit at the helm and she is slower than her sway gate. Works while she handles as a boat, not while she flies as an airship or dives as a submarine. The gate and the sway speed are set in the helm's Sway Handling pop-up. |
| Sway to starboard (at a helm) | Right Arrow | all | Slides the ship sideways to starboard while you sit at the helm and she is slower than her sway gate. Works while she handles as a boat, not while she flies as an airship or dives as a submarine. |
| Drop Selected Item (vanilla key, at a helm) | Q | all | While you sit at a helm, your Drop key sways the ship to port, just like the left arrow, and drops nothing. Stand up if you want to drop items. |
| Open/Close Inventory (vanilla key, at a helm) | E | all | While you sit at a helm, your Inventory key sways the ship to starboard and does not open your inventory. Stand up if you want to open it. |
| Sneak (vanilla key, at a helm) | Left Shift | all | At a helm you stand up when you let go of SHIFT, not when you press it. If you used a SHIFT wheel or combo while holding it, you stay seated. |
| Routes wheel. With CTRL: record or cancel. (Sneak) | R (pressed as SHIFT+R) | all | SHIFT+R opens the Routes wheel, with the Routes List, Playback Route, Follow Route, show or hide lines, Record or Cancel Route, and Stop Route. It works standing on deck or seated at the helm. |
| CTRL+SHIFT+R (record or cancel a route) | CTRL+SHIFT+R | all | Starts recording a route for the ship you are aboard, or throws away the recording in progress, without opening the wheel. Fly the route and come back to where you started to save it. |
| Show saved routes. (Sneak) | H (pressed as SHIFT+H) | all | SHIFT+H hides or shows route lines. Aboard a ship that is flying a route it toggles just that route's line. Anywhere else it toggles every line. |
| Follow the ship you're looking at. (Sneak) | F (pressed as SHIFT+F) | all | Stand on your ship, look at another one and press SHIFT+F to open the Follow wheel. Pick Circling, Starboard, Behind or Port to keep station on her, or Break off in the middle to stop. |
| Sign on crew, or open the crew manifest. (Sneak) | C (pressed as SHIFT+C) | all | SHIFT+C opens the crew wheel, with Recruit, Pay off, Recruit all, Dismiss crew and Call Crewman, plus Markers in the middle. If you are looking at a ship's helm it opens that ship's crew manifest instead. |
| CTRL+SHIFT+C (sign on everyone aboard) | CTRL+SHIFT+C | all | Signs on every villager the ship is carrying. If you are looking at a villager it signs that one on or off, and if you are looking at a helm it opens the manifest. |
| Fire every manned gun aboard. Works at the wheel. | G | all | G carries out the gun order you picked on the SHIFT+G wheel. On Mark fires a broadside, under Fire at Will holding G holds the crews' fire, and under Cease Fire it only reminds you to pick an order with SHIFT+G. From 0.1.4 it skips guns players are manning. |
| G, tapped twice | G, G (double tap) | all | Two quick taps of G, within about a third of a second, cease fire on the ship you are aboard. |
| SHIFT+G (guns wheel) | SHIFT+G | all | Opens the guns wheel, with Fire at Will, On Mark and Cease Fire. Whatever order you pick is what G does from then on. |
| Fire (manning a cannon) | F | all (0.1.4) | Fires the gun you are manning. No flint and steel is needed, though a right-click with one in hand fires it too. Each press first loads the gun with just what one shot needs, from your inventory and the ship's holds. |
| Swing gun left / right (manning a cannon) | Q / E | all (0.1.4) | Turns the gun 5° left or right a press, up to 45° each way (0.1.5; 22.5° in one step before that). Holding the key does nothing more: press it again for the next 5°. The whole gun turns on the block its cart stands on (or only the barrel, with cannonTraverseWholeGun off). |
| Ammo menu (manning a cannon) | A | all (0.1.4) | Opens a thin bar of every kind of cannonball you can load, with how many there are. Click one to load it, or pick the charge along the bottom (1, 2 and 3 work here too). **Restock**, bottom right, fills the gun the same as R. Press A again, or Escape, to close it. |
| Arrow keys / Enter (in the ammo menu) | Arrow keys, Enter | all (0.1.4) | The arrow keys move a highlight around the ammo menu the same way a controller does (see "In the ammo menu (controller)" below), and Enter or Space picks what it is on. The mouse works the menu as before. |
| 1x / 2x / 3x charge (manning a cannon) | 1 / 2 / 3, number pad too | all (0.1.4) | Sets how much gunpowder each shot takes. |
| Restock the gun (manning a cannon) | R | all (0.1.4) | Fills all three powder wells and the shot slot to full, from your inventory first, then the ship's Powder and Shot holds. An empty shot slot is filled with the round you picked in the ammo menu, or else the first kind on hand. Works in the ammo menu too. |
| Mouse wheel (manning a cannon) | Mouse wheel | all (0.1.4) | Raises or lowers the barrel 5° a notch, from -45° to +45°. Your hotbar slot does not change. In the ship view (F5) the wheel zooms the camera instead, as in any ship seat. |
| SHIFT + mouse wheel (looking at a cannon) | Left Shift + mouse wheel | all (0.1.4) | When you are not manning a gun, hold SHIFT and scroll while looking at one to raise or lower its barrel 5° a notch, from -45° to +45°, without manning it. It stops at the top and the bottom instead of wrapping round, and the new angle shows above your hotbar. Your hotbar slot does not change. It works on guns ashore and on guns a crew works (the crew lays the gun again for its next shot), within your normal reach. A pirate's guns refuse until she is taken, and so does a gun another player is manning. |
| Sneak (vanilla key, manning a cannon) | Left Shift | all (0.1.4) | You stand up from the gun when you let go of SHIFT, as at a helm. |
| Fire (manning a cannon, controller) | RT (ZR on a Switch pad) | 1.21.x (0.1.4) | Fires the gun, the same as F. Needs Controlify 3.x, as do the other 1.21.x controller rows for cannons (see the note under the cannon rows). |
| Swing left / right (manning a cannon, controller) | LB / RB (L / R on a Switch pad), and D-pad Left / Right | all (0.1.4) | Turns the gun 5° left or right a press, up to 45° each way, the same as Q and E. Holding the button does nothing more. The bumpers and the D-pad both do it. |
| Raise / lower barrel (manning a cannon, controller) | D-pad Up / D-pad Down | all (0.1.4) | Raises or lowers the barrel 5° a press, from -45° to +45°. Hold the button and it keeps going. |
| Left stick (manning a cannon, controller) | Left stick up / down | 1.21.x (0.1.4) | Raises or lowers the barrel while you hold it, faster the further you push. After you man the gun or close a menu, let the stick come back to the middle once before it moves the barrel. |
| Ammo menu (manning a cannon, controller) | LT (ZL on a Switch pad) | 1.21.x (0.1.4) | Opens the ammo menu, the same as A. Press it again to close the menu. |
| In the ammo menu (controller) | D-pad or left stick to move, Controlify's select button (B on a Switch pad, A on an Xbox pad) or RT to pick, Controlify's back button (A on a Switch pad, B on an Xbox pad) or LT to close | 1.21.x (0.1.4) | A highlight shows where you are, starting on the cannonball the gun is loading. Left and right move along the cannonballs, or along 1x, 2x, 3x and Restock, and wrap round at the ends. Down goes from the cannonballs to the lit charge, and up goes back to the cannonball you were on. So from a fresh gun, Down then Left twice lands on 3x. Picking a cannonball loads it and closes the menu. Picking a charge sets it and picking Restock fills the gun, and the menu stays open for both. The highlight stays put when Restock refreshes the menu. |
| Restock / Next charge (manning a cannon, controller) | Not bound | 1.21.x (0.1.4) | Restock fills the gun the same as R. Next charge steps the powder 1x, 2x, 3x and back to 1x. Both work in the ammo menu too. Bind them in Controlify's controls if you want them on the pad. |
| Crouch (manning a cannon, controller) | Controlify's crouch button (right stick click) | 1.21.x (0.1.4) | Stands you up from the gun. |
| Tab buttons (helm menu, controller) | Controlify's tab buttons (R / L on a Switch pad, RB / LB on an Xbox pad) | 1.21.x (0.1.4) | R steps right through Boats & Ships, Air Ships and Submarine (while her tab is live) and L steps back, wrapping round at the ends, the same as clicking the tab. They do nothing while a Handling pop-up is open, and an open crew list folds first. Needs Controlify 3.x, as do the other menu rows for a controller. |
| Tab buttons (Crews & Operations book, controller) | Controlify's tab buttons (R / L on a Switch pad, RB / LB on an Xbox pad) | 1.21.x (0.1.4) | R steps through Operations, Roster and Crews and L steps back, wrapping round at the ends. They do nothing on a crew card, while you rename a crew, or with an Operations pop-up open. A book opened from a wheel in your hand has only the Crews tab. |
| Cursor (Crews & Operations book, controller) | Left stick, Controlify's select button (B on a Switch pad, A on an Xbox pad) | 1.21.x (0.1.4) | The book has Controlify's free cursor on all three tabs and the crew card, the same as the helm menu. Move it with the left stick and click with the select button. Clicking a text box opens Controlify's on-screen keyboard. Controlify's back button (A on a Switch pad, B on an Xbox pad) closes the book, and the − button can't turn the cursor off here. |
| Scroll (Crews & Operations book, controller) | Right stick, or D-pad Up / Down | 1.21.x (0.1.4) | The right stick scrolls, faster the further you push it. D-pad Up and Down scroll a row a press, and keep going while you hold them, in the roster, a crew's list, the Crews list, the Operations page and any open dropdown. On a crew card with no dropdown open, and in the fuel pop-up, the D-pad moves the cursor between the buttons instead. D-pad Left and Right always move the cursor between the buttons. |
| Scroll (helm menu, controller) | Right stick, or D-pad Up / Down with the crew list open | 1.21.x (0.1.4) | The right stick scrolls the crew list under the cursor. While the crew list is open, D-pad Up and Down scroll it a row a press. Otherwise the D-pad moves the cursor between the buttons, as before. |
| CTRL for controllers: record a route, or sign on all crew. | Not bound | all | A stand-in for CTRL, for players who have no CTRL key. Bind it to a pad button and hold it with the Routes or crew key to record a route or sign on all crew. |
| Sit Down (on Ship) | X | 1.20.1 | Sits you down wherever you are standing on a ship's deck. Press SHIFT to stand up. |
| Toggle Perspective (vanilla F5, in a ship seat) | F5 | 1.20.1 | In a helm or deck seat, F5 steps through first person, behind, in front and then the ship view, a pulled-back camera behind you that moves with the hull. You go back to first person when you stand up. |
| Mouse wheel (in the ship view) | Mouse wheel | 1.20.1 | While the ship view camera is showing, the scroll wheel zooms it in and out and does not change your hotbar slot. The limits are shipCameraZoomMin (default 0.125) and shipCameraZoomMax (default 2) in Armada's client config. |
| Jump / Descend (VS2's climb and dive keys, on Armada ships) | Space / V | all | Space climbs and V descends or dives, at the full rate the ship is set to, never faster than 10 m/s. Holding V on the water settles a floating hull a little lower, and bringing a hybrid down onto water with V keeps her a boat until you climb again. |
| Crouch + D-pad Up (on deck, controller) | Crouch + D-pad Up | all | Opens the Follow wheel for the ship you are looking at, the same as SHIFT+F. Works on foot only, not seated. |
| Crouch + D-pad Right (on deck, controller) | Crouch + D-pad Right | all | Opens the Routes wheel, the same as SHIFT+R. From 0.1.4, standing on a ship's deck it opens the ship orders wheel instead (next row). Ashore it still opens the Routes wheel. |
| Ship orders wheel (crouching on a ship, controller) | Crouch + D-pad Right | all (0.1.4) | Crouch on a ship's deck (on foot, not seated) and press D-pad Right to open the ship orders wheel: Follow at the top, Routes on the right, Guns at the bottom and Crew on the left. Picking one opens that wheel in its place. Everything the wheels look at is taken when you first press the button: Follow follows the ship you were looking at then, even after she sails off your crosshair, and Crew acts on the villager, crewman or helm you were looking at. That lasts 60 seconds from the press. If that ship is gone by the time you pick Follow, the Follow wheel says it lost sight of her. Follow is grey off a ship and Guns when there is no ship to order. With Controlify (1.21.x) this is Controlify's **Ship orders wheel** binding under **Eureka Ship Paths**, which you can rebind, and while you crouch on a ship Controlify's own radial menu on that button stays shut. |
| In a wheel (controller) | Either stick or the D-pad to point, Controlify's select button (B on a Switch pad, A on an Xbox pad) to choose, its back button (A on a Switch pad, B on an Xbox pad) to close | all (0.1.4) | Works in every wheel: Follow, Guns, Crew, Routes and ship orders. Push a stick past halfway and the option it points at lights, and stays lit when you let go. The D-pad lights the option in its direction. Press Right or Left again to step round to the next option on that side, which reaches the in-between options of the Crew and Routes wheels, and press Down again on the bottom option to light the button in the middle (Break off, Markers). Clicking a stick lights the middle button too. Nothing is lit when a wheel opens, and a stick still pushed from walking points nowhere until it comes back to the middle. The hint under the wheel shows your select and back buttons. Without Controlify, a pad the game can see on its own points with the sticks and D-pad, and its bottom face button chooses and right face button closes. Enter also chooses whatever is lit, with the mouse too. |
| Crouch + D-pad Left (on deck, controller) | Crouch + D-pad Left | all | Signs on everyone the ship is carrying, the same as CTRL+SHIFT+C. If you are looking at a villager or a helm it acts on that instead. |
| Crouch + D-pad Down (on deck, controller) | Crouch + D-pad Down | all | Gives the gun order, the same as pressing G. |
| D-pad Up / Down (at a helm, controller) | D-pad Up / D-pad Down | all | Climb and dive. On a boat that is slower than her sway gate they sway her instead, with up going to starboard and down to port. |

The cannon keys have their own **Eureka Cannon** section in the Controls screen and only act while you man a gun, so they can share keys with anything else. While you man a gun only SHIFT, chat, commands, screenshots, fullscreen, F5, Escape and the F3 keys keep working. Movement, inventory, the hotbar, attack and use, the player list and every Armada and VS2 key (G, SHIFT+G, H, the Routes, Crew and Follow keys, X, V, C) do nothing. Other mods' keys keep working unless they share a key with the gun. The Controls screen shows the cannon keys in red against vanilla's F, Q, E, A and 1 to 3. That is expected: the cannon keys only act while you man a gun, and vanilla keeps those keys everywhere else. With a flint and steel in either hand, a right-click fires the gun too. From 0.1.4 a controller works the gun as well, see below.

Most cannon controls on a controller (0.1.4) need **Controlify** 3.x, on 1.21.11 and 1.21.1 only. 1.20.1 has no Controlify support: Controlify 2.1.1, the last Controlify for 1.20.1, crashes the game at launch on its own, so leave it out there. Armada does not need Controlify, and without it nothing changes for keyboard and mouse. The controller rows are in Controlify's own controls list under **Eureka Cannon (while manning a gun)**, and you can rebind them there. While you man a gun, Controlify's own actions on those buttons do nothing: the bumpers don't change your hotbar slot, X doesn't open your inventory, the D-pad doesn't open chat or the radial menu, drop your item or pick a block, and the triggers don't attack or use. Jump, swap hands, walking and the player list do nothing either. The camera stick, change view, pause, screenshots and crouch keep working. If you hold one of those buttons while you stand up, it stays quiet until you let go, so holding D-pad Down as you stand doesn't drop your item. Without Controlify, a pad the game can see on its own swings and lays the gun on the bumpers and the D-pad only.

## In-game settings (no config file)

These are changed in game, not in a config file. Each line works the same on 1.20.1, 1.21.1 and 1.21.11 unless it says otherwise. "1.21.x" means 1.21.1 and 1.21.11.

#### The helm menu

**Opening it:** crouch and right-click a Ship Helm. A plain right-click sits you at the wheel of an assembled ship. To rename a helm without placing it, crouch and right-click with it in your hand. That also lets you read its crews.

**Where settings are kept:** ship settings are stored by the server on the ship and copied to every helm aboard, so they survive a disassembly. On an armada child's helm everything is locked except the Armada Child box. A pirate helm can't be opened until she is taken.

| Control | What it does | Range and default |
|---|---|---|
| Name / Rename | Names the ship, or the wheel if she isn't built yet. | Up to 32 characters (anything longer is cut off) |
| Tabs: Boats & Ships, Airships, Submarine | Show the settings for each ship type. The tab follows the ship by itself. Clicking another tab only shows it and doesn't change how she handles. Her type comes from what she is built of: floaters make a boat, balloons make an airship, and both make a boat on the water and an airship in the air. | The Submarine tab only works for a submarine (1.21.x) |
| Cruise Control | Turns cruise on or off. It reads Auto-Pilot while it is also holding a turn or a climb. | Off |
| Speed row and box | Holds a speed. Type a number and press Enter to set it and start cruising. | m/s, minus means astern, capped at her speed limits from the config |
| Turn / Rudder / Yaw row and box | Holds a steady turn. | Degrees a second, at most 16 or her top turn speed, whichever is lower. On Dynamic (0.1.4) the 16 is scaled down with her top turn speed (as low as 4 for a massive ship at the default dynamicMassiveTurnTop) |
| Sway row and box (Boats tab) | Holds a sideways slide for docking. Only works while she handles as a boat (not flying or diving) and is slower than her sway gate. | m/s, plus means starboard, up to her top sway speed |
| Climb / Dive row and box (Airships and Submarine tabs) | Holds a steady climb or dive. | m/s, plus means up, at most 10 |
| ▼ in front of a row | Opens that row's handling pop-up (see below). | |
| Handling: Default, Manual, Dynamic (0.1.4) | How she handles. **Default** uses her category's defaults and ignores her own pop-up values, which are kept for later. **Manual** uses her own pop-up values, with the defaults for anything left empty. Typing a value into a pop-up switches her to Manual. **Dynamic** works her handling out from her size, weight, engines and lift, so the bigger she is the slower she turns and gets up to speed. A ship at or under both small points (heft 0) handles exactly as on Default, and even a ship labelled Small above that is a little slower. Hover over Dynamic to see her heft and size: Small under 25%, Medium under 55%, Large under 80%, Massive from 80%. It can only be changed once she is built, and not on an armada child. The setting stays with the ship and her helms, so it survives a disassembly. | Default, or Manual for a ship that already had a pop-up value of her own when 0.1.4 arrived. Pirate ships always use Dynamic (pirateDynamicHandling) |
| Ship's Weight | Shows her mass. You can't edit it. | kg |
| Crews & Operations | Opens the crew manifest. Works at any wheel, but is read only if she isn't built. | |
| Crew list, Summon Crew, Return Crew | The list picks which crew Assemble brings aboard and which crew Summon calls to the deck. Return sends them back onto the articles. Calling a crew who aren't already serving on this ship costs ender pearls per head (set in the server config). | No crew |
| Eureka Auto-Shipwright, Fit Floaters, Fit Balloons | When you assemble, adds exactly the floaters or balloons she needs, taken from your inventory (free in creative). These are your own settings. The server keeps them until it restarts. <br>On 1.21.11 and 1.21.1 (0.1.4): **Fit Floaters** counts the lift her own blocks already give first (planks, stairs and slabs float, at half the density of water) and only fits floaters for what they fall short of, to sit her waterline assemblerFloaterDraftShare up her side (50%, measured from her real keel, so a rudder or fin hanging below does not count as the keel), always at least one and never more than the old count. The helm readout, /vs get-ship-weight and the blueprint card use the same number, and she is measured again if she is built onto or shot away by a tenth. On 1.20.1 Fit Floaters keeps the count it has always used. On all versions (0.1.4), in survival the blocks it swaps out are handed back: to your main inventory, then the hotbar, then the shulker boxes in your inventory, then any chest or barrel aboard (named in the message). If there is no room anywhere it refuses and changes nothing. The only way to undo floaters is a shipwright repair from plans drawn before the change. **Fit Balloons** hands back the wool or concrete the same way. Once it has fitted balloons the box reads **Fit Sails**: tick it and the next Assemble puts every balloon back to the sail it replaced (red concrete where there was red concrete), taking the sails from your inventory, its shulker boxes or any chest or barrel aboard and handing the balloons back. The box unticks itself after fitting balloons and after putting the sails back, so the next assembly neither undoes nor redoes it. Releasing a ship from a Ship Bottle never runs the Auto-Shipwright: she was fitted when she was first built. | Off |
| Replace All | Turns every block that can become a balloon into one, instead of fitting just enough. While the balloon box reads Fit Sails (0.1.4) it shows ticked and can't be changed, since Fit Sails puts every balloon back. | Off |
| + N% boxes | Extra floaters or balloons for the next assembly only. They go back to 0 after you assemble. | 0 to 999 % |
| Keep Active | Keeps her running when no player is near, the same as `/vs set-keep-active`. Every ship Armada assembles starts with it on, and marking an Armada Parent or Child turns it on too. It costs server time, so untick it for ships you leave parked. | On |
| HUD | Shows a small line at the top of the screen while you pilot: speed, height and compass heading. This is your own client setting (`displayHud`). | On |
| Armada Parent / Armada Child | Tick Parent at the lead ship, then tick Child at each ship you want welded into her formation. Unticking Parent frees the whole armada. Unticking Child frees just that ship. | Off |
| Submarine (1.21.x) | Tick it before you assemble, with the helm sealed in, to make her a submarine. The helm tells you how many openings are still open. It locks once she is built. | Off |
| Flight Off | For any ship with a balloon. Tick it while she is on the water or the ground and she stays there, with her balloons floating her like a boat. Space, cruise and routes can't lift her until you untick it. | Off |
| Assemble / Align / Disassemble | Builds the ship, turns her square to the nearest compass direction, or takes her apart. The server can switch Disassemble off (`allowDisassembly`). | |
| Helm cap (0.1.4) | A ship can carry at most 3 helms. Each ship of a welded armada counts on her own, and pirate ships are held to the same 3. Placing a 4th helm on a built ship is refused with a message above your hotbar, and the helm stays in your hand. Assembling a hull with more than 3 is refused: the menu closes and chat says how many helms she has and how many to take off. A ship that already has more than 3 (an older save, or a ship let out of a bottle) keeps them all but can't take another: her **Helm: 2/5** label reads **Helm: 2/5 (max 3)** in red, and the Disassemble button's tooltip warns that once she is taken apart she can only be assembled again with 3 or fewer. Bottling her instead keeps every helm, since a Ship Bottle always lets a ship out as she went in. | 3, fixed (not a setting) |

Along the bottom are readouts for top speed, block count, size, engine power, and two distances that change with the tab: depth and shore, altitude and ground, or seabed and surface.

**Helm keys that have no menu control:**
- **H** halts her while held.
- The **arrows**, or **Q / E**, sway her.
- **C** toggles cruise (VS2's key).
- Holding the opposite W/S, A/D or Space/V for 4 seconds cancels that part of a cruise. The times are in the server config.
- While following another ship, holding turn, throttle, sway or halt for 4 seconds takes the helm back.

##### Handling pop-ups (the ▼ buttons)

Grey numbers are defaults and white numbers are this ship's own. From 0.1.4, while she is set to Default or Dynamic every number is grey and shows what she actually runs on, which on Dynamic is her Dynamic values. Her own values are kept and come back when she is set to Manual. Enter, Tab or clicking elsewhere saves a value. Empty a box to put it back to its default, or press **Defaults** to reset the whole pop-up. Each ship keeps her own values. The defaults come from the server config, so a server owner can change them.

| Pop-up | Value | Unit and range | Default |
|---|---|---|---|
| **Speed Handling** (Speed row, every tab) | Hold time: how long W or S is held before she speeds up past a crawl | 0 to 5 s | 0 (no crawl) |
| | Ramp time: from a stop to top speed | 0 to 60 s | Worked out from her weight and engines |
| | Release cut-off: how long she coasts to a stop from top speed once W and S are let go | 0 to 300 s | Worked out from her weight, at most 20 s |
| | Brake time: how long S takes to stop her from top speed | 0 to 60 s | Worked out from her weight |
| | Astern delay: how long she waits after S stops her before going astern | 0 to 10 s | 0 |
| | Halt time: how long H takes to stop her from top speed | 0 to 300 s | Same as her release cut-off |
| **Turn Handling** (Turn row) | Top turn speed | 1 to 1000 °/s | Worked out from her hull size |
| | Hold time: how long a turn key is held before the turn speeds up | 0 to 20 s | 0.8 |
| | Ramp time: how long the turn takes to reach top speed | 0 to 20 s | Worked out from the config's turn acceleration |
| | Release cut-off: how long a turn takes to stop after you let go | 0 to 20 s | 1.6 |
| **Sway Handling** (Boats tab, third row) | Sway below: she only sways under this speed | 0 m/s up to the boat speed cap (25 by default) | 0.5 |
| | Top sway speed | 0 to 5 m/s | 2.0 |
| | Turn reduction: turning she gives up while swaying | 0 to 100 % | 80 |
| | Speed reduction: speed ahead and astern she gives up while swaying | 0 to 100 % | 80 |
| **Climb Handling** (Airships tab, needs a balloon, 1.21.x) | Top climb / Top descent | 0 to 10 m/s | Worked out from her balloons / 7.5 |
| | Climb ramp / Descent ramp | 0 to 20 s | 0 / about 1.9 |
| | Stop time | 0 to 20 s | 0 |
| **Dive Handling** (Submarine tab, 1.21.x) | Top rise / Top dive | 0 to 10 m/s | 3 / 6 |
| | Rise ramp / Dive ramp | 0 to 20 s | 0 / 0 |
| | Stop time | 0 to 20 s | 0 |

On 1.20.1 the Airships tab's third ▼ is greyed out.

#### Cannons

| Control | What it does | Range and default |
|---|---|---|
| Right-click the gun with an empty hand | (0.1.4) Mans the gun: you stand behind it and work it with the cannon keys (see Keybinds). From 0.1.5 it works on a gun that is not on an assembled ship too (before that, only aboard a ship). Not at a gun a crewman or mob gunner is already manning, nor at a sleeping pirate ship's guns. A crewman stationed there but away from his seat waits until you stand up. Before 0.1.4 it opened the magazine. | |
| Crouch + right-click with an empty hand (0.1.4) | Opens the magazine, which has three powder wells and a shot slot. | |
| Right-click with gunpowder or a cannonball | Loads the gun without opening the screen. | |
| **Power** button | Sets how much gunpowder goes into each shot. More powder throws the ball faster and flatter. Each charge has its own arc and reload time. | 1x, 2x or 3x. Default 1x |
| **Angle** button | Raises the barrel one step. After the top it wraps back to the bottom. From 0.1.4 the scroll wheel sets it while you man the gun, and SHIFT + scroll while looking at the gun does too. Before 0.1.4, crouch + right-click the gun did it too. | -45° to +45° in 5° steps. Default 0° (level) |
| SHIFT + scroll while looking at the gun (0.1.4) | Raises or lowers the barrel one step a notch without manning the gun, stopping at the top and the bottom. The new angle shows above your hotbar, and your hotbar slot stays put. Works on a gun ashore and on a crewed gun, within your normal reach. A pirate's guns refuse until she is taken, and so does a gun another player is manning. | -45° to +45° in 5° steps |
| Flint and steel on the gun | Fires it. | |

The Power setting stays on the gun. From 0.1.5 the Angle does not: the barrel goes back to level whenever the gun goes back to its normal pose (see "When a gun is plain blocks" below). The Operations book's Set Angle and Set Power change the same settings for a whole battery. A pirate's guns stay shut until she is taken.

**Manning a gun (0.1.4):** R (or Restock in the ammo menu) fills the gun to full. Otherwise each press of Fire first tops the gun up with just what one shot needs, the gunpowder for her charge and one cannonball, using anything already in the magazine first. So after a shot she is empty again, and a press made during the reload loads her and leaves her ready. It takes them from your own inventory first, then from the ship's chests and barrels tagged Powder or Shot, including shulker boxes in either. In creative your own inventory is not used up. It keeps loading the kind of cannonball you picked in the ammo menu while there are any, then the first kind it can find. A small line above your hotbar shows the charge, the round and how many are left, where the barrel points, and Ready or the reload time. A crew volley never fires a gun a player is manning, and that gun's crewman waits until you stand up. A crewman can't be stationed at a gun a player is manning, and a summoned crew is dealt other guns first.

**Manning a gun ashore (0.1.5):** a gun that is not on an assembled ship, on a hull you are still building or set down on a wall, is manned, swung, laid and fired the same way. It has no ship's holds to draw on, so Restock and the ammo menu use your own inventory only. Its shot can hole the hull it stands on, as flint and steel already could.

**When a gun is plain blocks (0.1.5):** a gun on an assembled ship is simulated, so it can be laid and swung in 5° steps. A gun on anything else, a pirate ship nobody has woken included, is plain blocks, barrel and all, and is seen from as far away as the hull it stands on. Manning such a gun, or laying it with SHIFT + scroll or the Angle button, makes it simulated until every player has gone far enough away that its chunk is at the edge of their view, then it turns back into blocks. A gun always goes back to its normal pose, level and straight ahead, when its ship is assembled, disassembled or bottled, when every player has gone out of range of it, and when it turns back into blocks.

#### Ship Bottles

- **Ship name above the hotbar (0.1.4):** when you scroll the hotbar onto a Bottled Ship, the ship's name shows in blue under the white item name above your hotbar, the same name its tooltip shows, so you can tell several bottles apart. The white name moves up a line to make room, and both fade together. Scrolling from one filled bottle straight onto another shows the name again. While a message is showing in the action bar (such as "Press Shift to dismount"), only the white name shows. The gunner's line and the helm-lost countdown move up out of the way while the ship's name shows.
- **Ship owners (0.1.4):** a ship belongs to the player who last assembled her at a helm. That includes letting her out of a bottle (the player whose bottle released her), a hull the Shipwright built (whoever assembles it or releases its bottle), and a pirate ship you claim by placing a helm on her (the player aboard nearest her middle when she answers to the new wheel). Only her owner can mark her with a Ship Bottle, take her with a marked bottle or hit her with a Splash Ship Bottle. Anyone else is told whose she is and the bottle comes back empty. A ship saved before owners existed has none, so anyone can bottle her, and whoever lets her out becomes her owner. Single player and the host of a LAN world are players like any other here: there is no exception for operators.
- **Splash Ship Bottle (0.1.4):** a quicker Ship Bottle with nothing to mark, handy from an elytra. Throw it (right-click) and it takes the first ship it hits. It hangs in the air where it hit for a second, then flies back to you as a Bottled Ship with her name in blue on it: the very same item a Ship Bottle makes, same name, icon and tooltip, so you can't tell which bottle took her. Throw it to let her out, and if she can't come out it comes back to you still full. It keeps the Ship Bottle's rules: pirate ships, ships with no wheel and ships too big to bottle are refused. A hull with no wheel that is welded to a vessel takes the hull carrying the vessel's wheel. The other welded hulls, the one it hit included, are let go, as with a marked Ship Bottle. Only her owner can take her (see "Ship owners" above), and anyone aboard is left where she was. It flies the Ship Bottle's arc, plus your own speed when you throw it on the move, like a splash potion (on 1.20.1 your speed as the server works it out, vanilla 1.20.1's rule for thrown potions). It passes through mobs and players, and through the ship you are riding when you throw it, seated at her helm or manning one of her guns, so a captain can throw at another ship from the wheel. Standing on a ship's deck does not protect her: a throw that hits the ship under your feet takes her (or refuses her) like any other, and you are left in the water. Thrown while you are in the air (jumping, falling or gliding), it passes through no ship at all, so the ship you just left can be taken. If it hits another hull welded to your ship, it comes straight back. If the first thing it hits isn't a ship, or the ship is refused, the empty bottle comes back to you the way every thrown bottle does (see `shipBottleReturnSeconds`). It stacks like the Ship Bottle (`shipBottleStackSize`). How to brew one: see "Recipes this file doesn't control".

#### Emerald cannonballs (0.1.5)

- **The ball:** crafted like an armor-piercing round with emeralds for the diamonds, in all five metals. It breaks at least 2 more blocks than the plain ball and never more at most, and stacks to 16.
- **Enchanting:** put a stack in an enchanting table and every ball in it takes the same enchantment. Each one costs 1 level and the usual 1 to 3 lapis lazuli, though a row still needs the level it shows. A ball holds up to 3, one per visit, never the same one twice, and the table never puts Homing and Velocity on the same ball (commands can). It doesn't hint at what you will get.
- **Nowhere else:** the enchantments never appear on books, an anvil won't put a book on an emerald ball, and a grindstone won't take one off.
- **Naming:** an anvil names the whole stack for 1 level. Named balls keep their name in guns, holds and the ammo menu, and are listed as a kind of their own.
- **By command:** `/enchant @s vs_eureka:velocity 5` with the balls in your hand, or `/give @s vs_eureka:emerald_iron_cannonball[enchantments={"vs_eureka:velocity":5,"vs_eureka:bomb":3}] 16`. On 1.20.1 the second is `/give @s vs_eureka:emerald_iron_cannonball{Enchantments:[{id:"vs_eureka:velocity",lvl:5s},{id:"vs_eureka:bomb",lvl:3s}]} 16`.
- **Homing:** needs level 30. Curves in on the ship nearest its line of flight, never one of the vessel that fired it, and always hits unless something is in the way. Aimed lower than 30 degrees it goes for the hull. Aimed at 30 degrees or higher it flies over the ship and drops straight down on her open deck.
- **Velocity I to V:** faster and flatter, up to a near-straight shot at V. It loads the chunks ahead of it, so it lands past simulation distance.
- **Incendiary I to III:** sets 6, 11 or 16 blocks alight, and fire spreads on that ship for 10, 20 or 30 seconds. A ship with Marine Fire Resistance when it hits takes only the ball's own damage.
- **Storm Caller I to III:** 6, 10 or 14 lightning bolts strike all over the ship, in any weather. Each sets 1 to 3 blocks alight, which don't spread. A bolt does 2.5 hearts to every player and mob within about 3 blocks. On a ship with Marine Fire Resistance the bolts still strike and hurt, but light nothing for as long as it lasts.
- **Freeze:** needs level 30. Freezes the water round the hull, ends her cruise and holds her still for up to 20 seconds, or until most of the ice is gone. Marine Thawing frees her at once, and a ship that already has it can't be frozen: she takes only the ball's own damage. A ship with no water round her is held for 2 seconds.
- **Breach I to III:** goes through 1, 2 or 3 walls and explodes at the next, a little harder than an explosive round. A wall is blocks with air before and behind them, or every 2 blocks of a thick hull. It never goes through the last wall, so it always explodes on the ship.
- **Bomb I to III:** needs level 30. An explosive round's blast, 0.75, 1.5 or 2.25 blocks wider in radius.
- **Boarding:** needs level 30. Whoever is at the gun is taken to where the ball lands, for 2.5 hearts, and nothing can hurt them for the first 0.6 seconds. A hit on a ship always puts them on that ship: through the hole from the side, on the deck from above, deeper in with Breach. A miss leaves them on the water. Fire a gun yourself and you go. Order a broadside and the gunners go, then come back to their guns after 5 seconds. Pirates stay and fight.
- **Windburst I to V:** throws every player and mob within 10, 20, 30, 40 or 50 blocks up and away, up to 2.5 blocks high and 4 out at I and 12.5 high and 20 out at V. Half as strong at the edge. It goes through walls and spares nobody, except anyone seated, at a helm or at a gun, and whoever came with the same ball's Boarding.
- **Order:** Breach goes through its walls, then the ball explodes, then fires, ice and lightning start, then Windburst, and Boarding is always last.
- An enchanted round goes through people and mobs, hurting them, and always reaches the hull. Rounds with different enchantments are listed apart in the ammo menu, the crew's Operations tab and the ship's stores.

#### Marine potions

- **Can't be drunk (0.1.4):** no marine potion can be drunk, the plain Marine Potion included. They are poured on a ship or thrown at one, and work on the ship. Using one without crouching only shows a reminder above your hotbar.
- **Pouring (0.1.4):** hold a drinkable marine potion, stand on or touch an assembled ship (standing on her deck or pressed against her side, anywhere on her), crouch and use it. You can't pour from a seat, a helm or a manned gun, because crouching there gets you up instead, so stand up first. It pours onto her with a splash, and in survival you get the glass bottle back. If you aren't touching a ship nothing happens, and a line above your hotbar tells you so. A plain Marine Potion does nothing to a ship, so it isn't used up.
- **Splash (0.1.4):** a splash marine potion works on the ship it hits, and hitting someone aboard her counts too. It only affects that ship, not other ships close by. Off a ship it does nothing.
- **Lingering (0.1.4):** a lingering marine potion works on the ship it hits, like a splash one, and leaves its cloud on her for as long as the effect lasts. The cloud is a 1-block ring of the potion's swirls that follows the shape of her hull where it meets the water, not her bounding box, lying flat on the water at her waterline (at her keel when she is out of the water, like an airship), and a trail behind her while she moves, each bit of which fades after 7 seconds. Any other ship whose own ring (the same ring round her hull) comes within a block of hers, or that touches her trail, gets the same effect for as long as she still has it, never longer, but no cloud of her own, so it doesn't spread on from ship to ship. Her own hulls never pick up her cloud, and in a welded armada each hull carries its own ring. The ring follows changes to her hull within a few seconds. Her cloud is saved with her, so it comes back after a restart, and a new dose that makes the effect last longer keeps the cloud going too.
- **Lingering cloud on the water (0.1.4):** a lingering marine potion that lands off any ship, or on a hull that can't take one, leaves a cloud on the water where it landed. It sits on the surface even though the bottle sinks before it breaks, and on land it sits where the bottle broke. Like a vanilla lingering cloud it starts 6 blocks across, shrinks away within about 25 seconds and gets smaller each time it gives its effect. Any ship that touches it gets the effect once, for the bottle's full time (3 or 8 minutes; Marine Defense's shorter lingering times), but no cloud of her own. It isn't saved, so a restart clears it. The swirls show up to 80 blocks away, with fewer of them on Decreased or Minimal particles.
- **Ship Thawing (0.1.4):** from the Marine Thawing Potion. While it lasts, ice and frosted ice within 6 blocks of her hull melt into water as she sails (measured from the shape of her hull where it meets the water, not from her bounding box, so the channel follows her shape), and no new ice forms anywhere inside her influence border, so she keeps her own channel open through a frozen sea. It keeps up at sailing speeds. A big ship going faster than about 12 m/s (a small one faster than about 24 m/s) can reach ice before it melts and bump into it. Packed ice, blue ice and ice that is part of a ship are left alone, and unloaded chunks aren't touched.
- **Ship Fire Resistance (0.1.4):** from Marine Fire Resistance. While it lasts her blocks can't catch fire or burn. Fire spreading from her own fires or from a fire beside her, incendiary cannonballs, lava, flint and steel, fire charges and lightning all fail to light her, and any fire already on her goes out when the potion lands. A fire on netherrack or magma (a hearth) stays lit, and so do soul fire and campfires, since they can't burn her. It doesn't protect people or mobs aboard, who still burn in fire and lava.
- **Ship Cannon Resistance (0.1.4):** from the Marine Defense Potion (Splash Potion of Marine Defense, Lingering Potion of Marine Defense). While it lasts, every cannonball hit on her breaks 4 fewer of her blocks at level I, which fully stops a plain copper cannonball, or 6 fewer at level II, never fewer than none. It works on every kind of ball: a round shot, an explosive shell's burst (a smaller crater) and each wall an armor-piercing ball goes through. A spared hit shows a puff of green and still counts as a hit. Incendiary fire is not stopped (Ship Fire Resistance does that). It is the only marine potion with a level: 3 minutes at level I, 8 with Redstone, 2 minutes at level II and 4 minutes for level II with Redstone. A lingering one lasts 1 minute at level I, 2 minutes with Redstone, 30 seconds at level II and 1 minute for level II with Redstone, and ships that touch its cloud get the same level. A new dose keeps the stronger level, and at the same level the longer time.
- **How long (0.1.4):** 3 minutes, or 8 minutes for one brewed with Redstone, whether it is poured, splashed or lingering (Marine Defense has its own times, see above). A new dose sets her time to whichever is longer, the time she has left or the new dose. Her time is saved with her, so it carries on after a restart. Taking her apart ends it. Bottling her (with a Ship Bottle or a Splash Ship Bottle) pauses it: the bottle keeps the time each effect had left and her lingering cloud, and she gets them back, counting on from there, when she comes out.
- **Effect icon (0.1.4):** while you are inside the influence border of a ship with Ship Thawing, Ship Fire Resistance or Ship Cannon Resistance (shown with its level, I or II), you see its icon at the top right of the screen like any potion effect, and in your inventory with the time she has left. It does nothing to you. It goes within a second of leaving her border, and comes back within a second after drinking milk, dying or changing dimension if you are still inside one.
- **Which ships (0.1.4):** a welded armada is one vessel, so a dose on any of her hulls covers them all. A hull with no helm, floater, balloon or anchor (one made with VS2's own tools, for example) can't take a marine potion, and you are told so.
- **Tooltips (0.1.4):** players and mobs feel nothing from a marine potion. Its tooltip says what it does to a ship, for how long, and how to use it. Tipped arrows made from them do nothing.
- How to brew them: see "Recipes this file doesn't control".

#### Shipwright's Bench and shipwright villager

- **Opening it:** right-click a shipwright villager, or right-click a Shipwright's Bench with an empty hand. To file a set of plans, hold a blueprint out to either one. A Heart of the Sea buys another plan slot.
- **Plans tab:** your plans, each with a progress bar. Click one to open its card, where you can Give Materials, Build, Bottle (needs an unmarked Ship Bottle or a Splash Ship Bottle) or Delete. Building at a bench charges no build fee.
- **Sort button** (A-Z, Hi-Lo, Lo-Hi): orders every material list. This is your own client setting and lasts until you quit.
- **Click a material** to get **Leave out**, which drops it from the build (anything that isn't hull structure), and **Build it from…**, which swaps it for another block of the same kind, Anything of the kind, or As drawn. Changed plans can then be filed with **Save as New**, put on a page with **Take Blueprint** (needs a blank blueprint), or undone with **Reset Plans**.
- **Yard tab:** the hulls in reach of the bench or villager (100 blocks by default). Pick plans for a hull, then **Repair** her (pay toward the bill, then press Repair) or **Dismantle** her (press twice. Hulls under 1000 blocks are free, bigger ones cost an emerald per 1000 blocks by default). A dismantled ship's claim list has three tabs: **Ship**, **Cargo** and **Kept**. Click a row to claim it, or use **Claim All**. **Dismiss** and **Dismiss All** throw rows away (press twice). **Use Shulkers** fills your empty shulker boxes first.
- **Helm cap (0.1.4):** a ship can carry at most 3 helms (see the helm menu). **Build** still lays plans with more, as loose blocks, and says in chat how many helms to take off before she can be assembled. Broken helms drop as items, so nothing you paid for is lost. **Bottle** refuses those plans before anything is spent or the bottle is used, because a bottle lets her out already built. **Repair** puts helms back only while she has fewer than 3, and says in chat how many it left off. Those helms are not on the bill and do not count against the match.
- **Operator switches**, saved to the config:
  - `/armada shipwright bench menu on|off`: whether the bench opens the plans.
  - `/armada shipwright bench blueprint on|off`: whether the bench takes blueprints and Hearts of the Sea.
  - `/armada shipwright villager on|off`: whether the villager opens the book.
- The server config can also switch off Leave out, material swaps, repair and dismantling. Swapping hull structure is allowed by default, and the server can turn that off on its own.

#### Crew manifest

- **Opening it:** press SHIFT+C while looking at a helm, or use the **Crews & Operations** book in the helm menu.
- **Roster tab:** one row per berth, up to the server's berth limit (64 by default). Grey rows are locked berths. To unlock one, offer a Heart of the Sea to the wheel. Click a crewman to open his card.
- **Crewman card:**
  - **Rename** names the crewman.
  - **Assignment** cycles Crewman, Gunner and Firefighter.
  - **Station** picks a gunner's gun. The choice is sent when you leave the card.
  - **Lock / Unlock**: bulk orders leave a locked crewman and his gun alone.
  - A stationed gunner's card also sets his gun's powder charge (1x to 3x), elevation (-45° to +45°) and ammunition.
  - **Dismiss** pays him off (press twice).
- **Crew name:** **Rename Crew** in the header names the crew. It does not rename the ship or the wheel.
- **Operations tab:**
  - **Crew:** set the number of Gunners with − and +, pick a mode (**Keep Assigned** only uses idle hands, **Reassign** takes the whole gun crew off and deals them out again, **Release** frees the guns in scope), choose a side (Left, Both or Right) and a deck (All decks or Deck N), then press **Assign**. Fire watch works the same way.
  - **Cannon controls:** a side and deck scope, **Set Angle**, **Set Power**, **Ammunition** (pick a round from the holds), and **Fire at Will** On or Off. Under Fire at Will, the gun crews aim at the nearest raider by themselves.
  - **Restock:** **Restock Cannonballs** (with its own side and deck), **Refuel Engines** (**Fuel…** lists what is in the holds), and **Restock Gunpowder** (shared evenly across every gun). **Empty Cannonballs** (0.1.5) unloads every gun on the ship and puts the balls back in the chests, the ones marked for shot first. Powder stays in the guns, a locked gunner's gun keeps its balls, and anything the chests have no room for stays in its gun. Restocks and Empty need at least one Crewman aboard.
  - Your counts, modes, sides and chosen round are remembered until you leave the world.
- **Crews tab:** every crew you keep. Click one to read their articles. Each crew shows the ender pearls it costs to call them, and has a **Delete** button.

#### Radial wheels

Open a wheel with SHIFT plus its key, standing on deck or seated at the helm. You pick an option by the direction you point, so a small flick is enough. Click to choose, or keep the key held, point, and let go. Esc, a right-click or pressing the key again closes the wheel. Grey options can't be picked. A wheel acts on whatever you were looking at when you pressed the key, for up to 60 seconds.

| Wheel | Options | Centre |
|---|---|---|
| **Follow** (SHIFT+F, or crouch + D-pad Up) | Circling, Starboard, Behind, Port. Pick your current station again to stop. You can't follow a ship that leads an armada. Tick Armada Child at your helm to join her instead. | Break off |
| **Guns** (SHIFT+G) | Fire at Will, On Mark, Cease Fire. G then carries out that order. Ships start at Cease Fire. | |
| **Crew** (SHIFT+C) | Recruit, Pay off, Recruit all, Dismiss crew (sends the crew on deck back onto the articles until you summon them at the helm), Call Crewman (one of your crew comes and stands by you for 30 seconds). | Markers (turns nameplates over your crew on this deck on or off) |
| **Routes** (SHIFT+R, or crouch + D-pad Right) | Routes List, Playback Route (repeats the recorded run), Follow Route (flies the route's line), Hide All / Show Route / Show All, Record Route / Cancel Route, Stop Route | |
| **Ship orders** (crouch + D-pad Right on a ship's deck, controller, 0.1.4) | Follow, Routes, Guns, Crew. Each opens that wheel in the ship orders wheel's place, acting on what you were looking at when you first pressed the button, for up to 60 seconds from that press. Its title names your ship, and the line under it names the ship you were looking at, or says there was none. There is no keyboard key for it: SHIFT+F, SHIFT+R, SHIFT+G and SHIFT+C open their wheels directly. | |

**Routes List** (top of the Routes wheel): the eye button shows or hides one route's line. **Use** picks a route for the wheel's Playback and Follow, and the picked route's name shows in gold. **Rename**, **Delete** (press twice), **Use nearest** clears your pick, and **Done** closes the list.

#### Controller (gamepad)

Armada reads the D-pad, bumpers and right stick straight from the gamepad, so it works alongside a controller mod with nothing to bind. These buttons can't be rebound.

- **On deck, crouched (not seated):** D-pad Up opens the Follow wheel, D-pad Right opens the Routes wheel, D-pad Left signs on everyone aboard, and D-pad Down gives the gun order. While you are crouched, a press counts only as the ship action, and the button's usual meaning is dropped. From 0.1.4, D-pad Right on a ship's deck opens the ship orders wheel instead, which leads to all four wheels (Routes stays one pick away). Ashore it still opens the Routes wheel.
- **At the helm:** D-pad Up and Down climb and dive. On a boat below her sway gate they sway her instead, with Up going to starboard. On 1.20.1 Armada adds this climb itself.
- **Helm menu:** the bumpers switch tabs and D-pad Right opens the Crews & Operations book.
- **Crew manifest and shipwright:** the right stick scrolls, D-pad Up and Down move the highlight, D-pad Right picks, D-pad Left goes back, and the bumpers switch tabs. From 0.1.4 the crew manifest's R goes forward through Operations, Roster and Crews and L goes back.
- **Wheels and Routes List:** point with your controller mod's cursor. Any pad press made while one is open is ignored, so it can't fire a deck action as the screen closes. From 0.1.4 the wheels take the pad themselves: the sticks and the D-pad point, the bottom face button chooses and the right face button closes (see "In a wheel (controller)" under Keybinds).
- **Optional bindings:** bind **CTRL for controllers** to a pad button to record routes and sign on all crew. Set `hotkeysNeedSneak` to false in the client config so bound buttons work without crouching. **Halt (at a helm)** has no pad button of its own, but a controller mod can bind it.

From 0.1.4, with **Controlify** 3.x installed (1.21.x only), Controlify runs the controller in the helm menu and the Crews & Operations book, and Armada's own reads in those two screens stand down. A Switch Pro pad that Controlify drives is invisible to those reads anyway. Both screens have Controlify's free cursor. Controlify's tab buttons switch their tabs, the right stick scrolls, and D-pad Up and Down scroll the book's lists and the helm's open crew list (see the "controller" rows under Keybinds). The book's D-pad highlight is not used then: the cursor does that job. In the helm menu D-pad Right moves the cursor too, so click Crews & Operations to open the book. Without Controlify these screens work as listed above. The shipwright's book still reads the pad itself, with or without Controlify. Armada's lists now also add up small scroll steps, so a trackpad or a Scroll Sensitivity under 1.00 scrolls them too. A notched wheel at the default Scroll Sensitivity scrolls as before.

Also from 0.1.4 with Controlify: crouch + D-pad Right on a ship's deck comes from Controlify's **Ship orders wheel** binding (under **Eureka Ship Paths**, rebindable), and while you crouch on a ship Controlify's own radial menu and anything else on that button stay quiet. Ashore, crouch + D-pad Right is Controlify's radial menu as usual. The other crouched D-pad presses (Follow, sign on everyone, the gun order) are still Armada's own reads, which a Switch Pro pad driven by Controlify does not reach. In a wheel there is no cursor: the sticks and the D-pad point, and Controlify's select and back buttons choose and close.

## VS2 config files

These are VS2's own TOML files in your config folder. valkyrienskies-client.toml only affects your own game, valkyrienskies-server.toml comes from the server in multiplayer (a world's serverconfig folder can override it), and valkyrienskies-common.toml exists on 1.21.1 and 1.20.1 but not on 1.21.11. Options marked "port only" exist only in this unofficial VS2 port. On 1.20.1, Armada runs on official VS2 2.4.11, whose files in config/valkyrienskies/ hold the official subset of these options (everything not marked port only). There the core file is named vs-core-server.toml.

### valkyrienskies-client.toml

#### VS2 client: HUD and tooltips

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `renderDebugText` | false | all | Shows a small VS2 debug readout in the top left of the screen. In singleplayer it includes physics TPS and loaded voxel chunks, and it always says whether UDP is in use. |
| `[Tooltips] massTooltipVisibility` | ADVANCED | all | When block items show their VS2 mass in the tooltip. ALWAYS shows it, ADVANCED shows it only with advanced tooltips on (F3+H), DISABLED hides it. <br>*Range:* ALWAYS, ADVANCED, DISABLED |
| `[Tooltips] useImperialUnits` | false | all | Shows block mass in the tooltip as pounds and ounces instead of kilograms. |
| `recommendSlugsInMcCommands` | true | all | Meant to suggest ship names in vanilla commands that take a player name, like /tp. It is not used. <br>Does nothing, in this port or in official VS2. |

#### VS2 client: ship rendering

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `defaultRenderer` | VANILLA | all | Which renderer draws ships. Keep it on VANILLA. <br>*Range:* VANILLA, FLYWHEEL <br>Flywheel ship rendering is not included in this port, so FLYWHEEL is not useful. On 1.21.1 without Sodium, FLYWHEEL makes ships invisible. |
| `[Block Tint] fixBlockTinting` | false | all | Colors grass, leaves, water and other tinted blocks on a ship using the biome the ship is in right now. It is a partial fix, so it is off by default. |
| `shipMaxSectionBakesPerFrame` | 8 | 1.21.11 | How many ship sections (16x16x16 pieces of a ship) your game builds per frame when they first come into view or after a block changes. Higher makes ships appear and update faster but can cause frame stutters. <br>*Range:* at least 1 <br>Port only. Applies with or without shaders. |
| `shipLightRebakesPerFrame` | 2 | 1.21.11 | How many ship sections per frame get their lighting refreshed after light-only changes, like a torch placed nearby or day turning to night. 0 means ship lighting only updates when its blocks change. <br>*Range:* at least 0 <br>Port only. The old look keeps drawing while lighting refreshes, so nothing blinks. |

**Fog on ship hulls (1.21.11 and 1.21.1, v3.3.4):** with no shaderpack (with Sodium on 1.21.1, with or without it on 1.21.11), a ship's blocks now fade into fog by their real distance from you, the same as the land, mobs and the ship's own cannons. Before, a hull was fogged by its distance from the ship's middle, so it stayed sharp however far away it was: under water a sinking ship's cannon barrels turned flat water-blue next to a crisp hull, ships did not fade at the edge of your render distance, and Blindness or Darkness did not hide them. On 1.21.1 without Sodium ships already fogged this way. With a shaderpack the pack draws its own fog, so nothing changes there.

#### VS2 client: shaders (Iris)

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `renderShipShadows` | true | 1.21.11 | With an Iris shaderpack, ships cast shadows and shade themselves like the rest of the world. <br>Port only. Change it live with /vs ship-shadows true or false (resets to the file value on restart). Turns itself off if a future Iris version is not compatible. |
| `shipShadowDistanceCap` | true | 1.21.11 | Only ships near you cast shadows, which saves FPS with many ships loaded. Off lets every ship the sun can see cast a shadow. <br>Port only. Only matters while ship shadows are on. |
| `shipShadowDistance` | 128.0 | 1.21.11 | How far away ships still cast shadows when the distance cap is on, in blocks from your camera to the ship's center. Lower saves more FPS. <br>Port only. 0 means no limit. |
| `renderShipBlockIds` | true | 1.21.11 | Tells your shaderpack which block each ship block is, so glowstone, lanterns, lava and similar blocks glow and get their special materials on ships just like on land. Can cost some FPS with heavy lighting. <br>Port only. Change it live with /vs ship-emissive true or false (resets to the file value on restart). |
| `renderShipTranslucentViaShaderpack` | true | 1.21.11 | With a shaderpack, ship glass and water are drawn like world glass and water, tinted and reflective. Off uses the older look where they are shaded like solid blocks. <br>Port only. Only matters with shaders on. |

#### VS2 client: sealed spaces

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `[Connectivity] enableClientConnectivity` | false | all | Lets your game work out sealed air spaces inside ships by itself, so the inside of a sealed hull underwater looks and acts dry on your screen. Costs some extra client CPU. |
| `sealedAreaCameraGracePeriod` | 2 | all | Meant to set how many ticks your view still counts as inside a sealed ship space after you leave it, to stop underwater fog from flickering. <br>Does nothing on the 1.21.x port. Works on 1.20.1 with official VS2. |

#### VS2 client: sound

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `[SoundEffect] enableDopplerEffect` | true | all | Meant to turn the doppler pitch shift on sounds from moving ships on or off. <br>Does nothing on the 1.21.x port, where ship sounds always get the doppler shift at the normal strength. Works on 1.20.1 with official VS2. |
| `[SoundEffect] dopplerEffectScale` | 0.05 | all | Meant to set how strong the doppler shift is. 1.0 is realistic and smaller values are weaker. <br>Does nothing on the 1.21.x port. Works on 1.20.1 with official VS2. |

### valkyrienskies-server.toml

#### VS2 server: players

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `enableMovementChecks` | false | all | Turns the vanilla movement anti-cheat back on (the 'moved too quickly' and 'moved wrongly' checks and the flying kick). Keep it off, or players on moving ships get rubber-banded. |
| `transformTeleports` | true | all | When a player is teleported to a spot in a ship's hidden storage area far away (for example waking up in a bed on a ship), they are sent to where that ship really is instead. |
| `teleportReconnectedPlayers` | true | all | Remembers where you stood on a ship when you log out and puts you back on the ship when you rejoin, even if it has moved. |
| `enableInteractDistanceChecks` | true | all | Makes the server measure your reach to a ship block from where the ship really is when you break it. Leave it on. <br>Does nothing on the 1.21.x port. On 1.20.1 with official VS2, turning it off stops you breaking blocks on ships. |

#### VS2 server: mobs on ships

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `allowMobSpawns` | true | all | Lets mobs spawn naturally on ships like on normal ground. Off stops natural spawning on ships. |
| `aiOnShips` | true | all | Lets mobs find paths and walk around on ships. Off makes mobs ignore ship decks when path-finding. |
| `saveMobsPositionOnShip` | true | all | Remembers where a mob stood on a ship when it unloads, so it comes back on the ship instead of falling off after the ship has moved. |

#### VS2 server: world and weather

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipsDestroyPlants` | true | 1.21.11, 1.21.1 | Moving ships quietly remove the kelp their hull passes through, so it does not clip inside the boat. Only the touched kelp goes, nothing drops, and seagrass and other plants are left alone. <br>Port only. From 0.1.4 Armada does this itself (kelpMower in vs_eureka_armada.json, which also cuts cactus and sugar cane and the rest of a plant above the cut) and switches this setting off while the game runs, so it has no effect there. Your file is not changed. |
| `snowOnShips` | true | 1.21.11, 1.21.1 | Lets snow settle on ships in snowy weather like on any other ground. Off keeps every ship clear of new snow. <br>Port only. On 1.20.1 Armada's own snowOnShips setting does this. /vs snow-accumulation on or off changes it live and saves it to the file (operators only). /vs desnow clears snow already lying on your ship. |
| `preventFluidEscapingShip` | true | all | Stops water, lava and other fluids on a ship from flowing out past the ship's outer box. |
| `preventVinesEscapingShip` | true | all | Stops vines on a ship from growing out past the ship's outer box. |
| `explosionBlastForce` | 500000.0 | all | How hard TNT and other explosions push ships, in newtons at the center of the blast. Higher flings ships further. <br>On 1.21.11 explosions do not push ships yet, so this does nothing there. |

#### VS2 server: ship physics

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `enablePocketBuoyancy` | false | all | Sealed air pockets inside a ship add extra buoyancy, so a closed hull floats higher. <br>Relies on VS2's sealed-space detection (the connectivity settings in valkyrienskies-core-server.toml). |
| `buoyancyFactorPerPocketVolume` | 0.05 | all | Extra buoyancy each block of sealed air adds when pocket buoyancy is on. Higher makes air-filled hulls float higher. |
| `defaultBlockMass` | 1000.0 | all | Mass in kilograms for any block that VS2's mass data does not list. Heavier blocks make ships sit lower and speed up more slowly. <br>Best changed before loading the world. Existing ships keep their old mass until you run /vs remass on them. |
| `defaultBlockElasticity` | 0.3 | all | How bouncy blocks are in ship collisions when the mass data does not say. Higher is bouncier. |
| `defaultBlockFriction` | 0.5 | all | How grippy blocks are in ship collisions when the mass data does not say. Lower is more slippery. |
| `defaultBlockHardness` | 1.0 | all | Placeholder for a future feature. It has no effect yet. |

#### VS2 server: ship splitting

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `defaultSplitGraceTimer` | 2 | all | Ticks to wait after a block on a ship is broken before checking whether the ship has broken into separate pieces. Too high can stop explosions from flinging the split-off parts. <br>Ship splitting needs the connectivity settings in valkyrienskies-core-server.toml turned on. /vs splitting turns it on or off per ship. |
| `enableWorldSplitting` | false | all | Meant to turn pieces of normal terrain that get cut loose into ships. Experimental. <br>Has no effect right now, in this port or in official VS2. |

#### VS2 server: ship creator items

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `miniShipSize` | 0.5 | all | Scale of ships made with the smaller ship creator item. 0.5 makes a half-size ship. |
| `minScaling` | 0.25 | all | Smallest scale a ship can get when you use a ship creator on a block that is already on a ship, since each nested ship is scaled down again. <br>Does not limit /vs scale. |

#### VS2 server: ocean waves

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `[Ocean Waves] enableWaveBuoyancy` | true | 1.21.11, 1.21.1 | Makes ships on water physically bob, pitch and roll with ocean waves, in step with shaderpack or Physics Mod waves. Players and mobs stay on the deck. <br>Port only. On 1.20.1 Armada's own waveBuoyancy and wave settings do this. On by default. Turn it off if your water has no visible waves, or ships rock on waves you cannot see. |
| `[Ocean Waves] waveHeight` | 4.0 | 1.21.11, 1.21.1 | Wave height in blocks, from trough to crest. Set it to match your shaderpack's wave height (VS_WAVE_HEIGHT) so ships ride the waves you see. <br>Port only. 0 means flat water with no bobbing. |
| `[Ocean Waves] horizontalScale` | 1.0 | 1.21.11, 1.21.1 | How stretched the waves are across the water. Higher values make waves shorter and closer together. Match Physics Mod's oceanHorizontalWaveScale. <br>Port only. |
| `[Ocean Waves] waveSpeed` | 1.0 | 1.21.11, 1.21.1 | How fast the waves move. Raise or lower it until the ship's bob matches the waves you see. <br>Port only. |
| `[Ocean Waves] iterations` | 13 | 1.21.11, 1.21.1 | How many wave layers are added together for detail. 13 matches Physics Mod, and more layers cost a little more server time. <br>*Range:* 1 to 40 <br>Port only. |
| `[Ocean Waves] stiffness` | 8.0 | 1.21.11, 1.21.1 | How strongly ships are pulled to follow the wave surface. Higher makes them track the waves more tightly. <br>Port only. |
| `[Ocean Waves] damping` | 3.0 | 1.21.11, 1.21.1 | How quickly the up and down bobbing settles. Higher is calmer and stops runaway rocking. <br>Port only. |
| `[Ocean Waves] heaveAttenuationStartSize` | 24.0 | 1.21.11 | Ship size in blocks (its longest side) where the up and down heave starts to shrink. Smaller ships bob at full height, and tilting is never reduced. <br>Port only. |
| `[Ocean Waves] heaveAttenuationEndSize` | 96.0 | 1.21.11 | Ship size in blocks (its longest side) where the heave reaches its smallest amount. <br>*Range:* forced above heaveAttenuationStartSize <br>Port only. |
| `[Ocean Waves] heaveAttenuationMinScale` | 0.35 | 1.21.11 | How much heave the biggest ships keep, from 0 to 1. At 0.35 big ships rise and fall about a third as much and respond more slowly, like a heavy hull. <br>*Range:* 0 to 1 <br>Port only. |
| `[Ocean Waves] sampleGrid` | 3 | 1.21.11, 1.21.1 | How many points per side are checked on the hull (3 means a 3 by 3 grid). Higher gives smoother pitch and roll for a little more server time. <br>*Range:* 1 to 8 <br>Port only. |
| `[Ocean Waves] phaseOffset` | 0.0 | 1.21.11, 1.21.1 | Time shift in seconds to line the ship's bob up with the visible waves. <br>Port only. |
| `[Ocean Waves] offsetX` | 0.0 | 1.21.11, 1.21.1 | Shifts the wave pattern along the X axis, in blocks, to line it up with Physics Mod. Advanced. <br>Port only. |
| `[Ocean Waves] offsetZ` | 0.0 | 1.21.11, 1.21.1 | Shifts the wave pattern along the Z axis, in blocks, to line it up with Physics Mod. Advanced. <br>Port only. |

#### VS2 server: command permissions

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `[Commands] deleteShipCommandPerms` | 2 | all | Permission level needed for /vs delete, which removes ships, and /vs splitting, which turns splitting on or off per ship. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored: operators can always use it and other players never can. |
| `[Commands] getShipCommandPerms` | 0 | all | Permission level needed for /vs get-ship, which names the ship you are looking at. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored, so only operators can use it there, even at 0. |
| `[Commands] getAirValuesPerms` | 0 | all | Permission level needed for /vs get-air (air density, temperature and pressure) and /vs get-gravity. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored, so only operators can use these there, even at 0. |
| `[Commands] renameShipCommandPerms` | 2 | all | Permission level needed for /vs rename, which gives a ship a new name. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored: operators can always use it and other players never can. |
| `[Commands] remassShipCommandPerms` | 2 | all | Permission level needed for /vs remass, which recalculates a ship's mass from its blocks. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored: operators can always use it and other players never can. |
| `[Commands] scaleShipCommandPerms` | 2 | all | Permission level needed for /vs scale, which resizes a ship. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored: operators can always use it and other players never can. |
| `[Commands] setStaticShipCommandPerms` | 2 | all | Permission level needed for /vs set-static, which freezes a ship in place, and /vs set-keep-active, which keeps a ship simulating with no players nearby. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>/vs set-keep-active is a port only command. On 1.21.11 the number is ignored: operators can always use these and other players never can. |
| `[Commands] teleportShipCommandPerms` | 2 | all | Permission level needed for /vs teleport, which moves ships to a position and can also set their rotation and velocity. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored: operators can always use it and other players never can. |
| `[Commands] changeBackendCommandPerms` | 4 | all | Permission level needed for /vs backend, which switches the physics engine and its level of detail. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored: any operator can use it and other players never can. |
| `[Commands] dryShipCommandPerms` | 2 | all | Permission level needed for /vs dry, which removes all water and other fluids inside a ship. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>On 1.21.11 the number is ignored: operators can always use it and other players never can. |
| `[Commands] desnowShipCommandPerms` | 2 | 1.21.11, 1.21.1 | Permission level needed to run /vs desnow on chosen ships. Plain /vs desnow on the ship you stand on or look at needs no permission. 0 is everyone, 2 is operators, 4 is the server owner or console. <br>Port only. On 1.21.11 the number is ignored: operators can always use it and other players never can. |

#### VS2 server: mod compatibility

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `[FTB Chunks] shipsProtectedByClaims` | true | all | A ship over land claimed with FTB Chunks is protected by that claim, so outsiders cannot break or use its blocks. <br>Only with FTB Chunks installed. Does nothing on 1.21.11 yet. |
| `[FTB Chunks] shipsProtectionOutOfBuildHeight` | false | all | Keeps that claim protection while a ship is above or below the world's build height. <br>Only with FTB Chunks installed. Does nothing on 1.21.11 yet. |
| `[ComputerCraft] canTurtlesLeaveScaledShips` | false | all | Lets ComputerCraft turtles move off a ship that is scaled up or down. Off by default because it can cause problems. <br>Only with CC: Tweaked installed. Does nothing on 1.21.11 yet. |
| `[Weather 2] enableWeatherCompat` | true | all | Lets Weather 2 storms and tornadoes push VS2 ships. <br>Weather 2 is a Forge/NeoForge mod, so on Fabric this normally does nothing. |
| `[Weather 2] windMultiplier` | 0.1 | all | How strongly Weather 2 wind feeds into the push on ships. Higher pushes harder. <br>Weather 2 is a Forge/NeoForge mod, so on Fabric this normally does nothing. |
| `[Weather 2] windMaxVel` | 20.0 | all | Top speed a ship can be pushed to by Weather 2 wind. <br>Weather 2 is a Forge/NeoForge mod, so on Fabric this normally does nothing. |
| `[Weather 2] stormRange` | 150.0 | all | How close a Weather 2 storm has to be, in blocks, to affect a ship. <br>Weather 2 is a Forge/NeoForge mod, so on Fabric this normally does nothing. |
| `[Weather 2] stormDampening` | 0.0 | all | Softens how hard tornadoes spin and throw ships. 0 is full strength and 1 removes the effect. <br>Weather 2 is a Forge/NeoForge mod, so on Fabric this normally does nothing. |
| `[Dynmap] showIconMarkers` | true | all | Shows each ship as an icon on the Dynmap web map. <br>Does nothing on the 1.21.x port right now because the Dynmap link is not switched on. Works on 1.20.1 with official VS2. |
| `[Dynmap] showPolylineMarkers` | true | all | Draws each ship's outline on the Dynmap web map. <br>Does nothing on the 1.21.x port right now. Works on 1.20.1 with official VS2. |
| `[Dynmap] showShipId` | true | all | Adds the ship's ID number to its label on the Dynmap web map. <br>Does nothing on the 1.21.x port right now. Works on 1.20.1 with official VS2. |
| `[Dynmap] showShipMass` | true | all | Adds the ship's mass to its label on the Dynmap web map. <br>Does nothing on the 1.21.x port right now. Works on 1.20.1 with official VS2. |
| `[CBC] shellRecoil` | false | all | Firing a Create Big Cannons cannon pushes its ship back with recoil. <br>Create Big Cannons support is not in the 1.21.x port, so this does nothing. |
| `[CBC] shellRecoilMult` | 500000.0 | all | How strong the Create Big Cannons recoil push is. Higher pushes the ship harder. <br>Create Big Cannons support is not in the 1.21.x port, so this does nothing. |

### valkyrienskies-common.toml

#### VS2 debug

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `[Advanced] renderPathfinding` | false | 1.21.1, 1.20.1 | Developer debug view that draws mob path-finding points. It needs a special Java launch flag and must be on for both client and server. <br>Not useful in normal play and does not work in this port. Official VS2 on 1.20.1 has the same option. 1.21.11 has no common file at all. |

### valkyrienskies-core-server.toml

#### Ship loading &amp; network

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `enableUdp` | false | all | Sends ship movement updates to players over a separate UDP connection. Off sends everything over the normal game connection. <br>Server setting, read when the server starts. The server's firewall or router must let UDP through on udpPort. If that port cannot be opened, VS2 falls back to the normal connection. |
| `udpPort` | 25565 | all | The network port the server opens for UDP when enableUdp is on. It can share the game's port number because UDP and the normal connection are separate. <br>Only used when enableUdp is true. |
| `shipLoadDistance` | 1.21.11: 8192, 1.21.1: 4096, 1.20.1 (official VS2): 128 | all | How close, in blocks, a player has to be for a ship to stay loaded and send its blocks to them. Higher keeps distant ships loaded and visible, but every loaded ship costs server time. <br>The port raised this from VS2's 128. On 1.21.x, ships you pilot, stand on, have on cruise or have set with /vs set-keep-active keep running wherever they are, so use that command for a ship that must keep flying with nobody near it. An existing config file keeps whatever value it already has. Keep it below shipUnloadDistance. |
| `shipUnloadDistance` | 1.21.11: 8704, 1.21.1: 4480, 1.20.1 (official VS2): 196 | all | How far, in blocks, every player has to be before a loaded ship unloads again. Keep it a bit above shipLoadDistance so ships do not pop in and out at the edge. <br>On 1.21.11 this is also about the farthest the extended ship render distance can show a ship. |

#### Drag &amp; lift

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `Drag Settings.enableDrag` | true | all | Turns air drag on or off for every ship and physics body. Drag is the resistance that slows a ship as it moves. |
| `Drag Settings.enableLift` | true | all | Turns lift on or off for every ship and physics body. Lift is the push a ship's surfaces get from the air as it moves, like a wing. |
| `Drag Settings.liftMultiplier` | 10.0 | all | Multiplies every lift force. Raise it if your blocks weigh more than default so ships still get the same lift, lower it for less lift. |
| `Drag Settings.dragMultiplier` | 10.0 | all | Multiplies every drag force. Higher slows moving ships more, lower lets them hold their speed longer. |
| `Drag Settings.biasFactor` | 0.3 | all | Tilts lift toward straight up instead of straight out from the hull. 0 is no tilt and 1 is fully up. Higher feels more arcade-like but can make ships loop, and 0.3 to 0.7 works best. <br>The 0 to 1 range is a guide only, the value is not checked. |
| `Drag Settings.dragCoefficient` | 2.18 | all | How much drag one solid block gives. It is set high on purpose because Minecraft builds are huge next to real vehicles. Higher slows ships more. |

#### Physics engine

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `Krunch Konfig.krunchIterations` | 1 | all | How many solving passes the Krunch Classic engine makes per sub-step. 1 is usually enough, and raising physicsSubSteps helps more than raising this. <br>Only used by KRUNCH_CLASSIC. |
| `Krunch Konfig.lodDetail` | 8192 | all | How detailed each ship's collision shape is. Higher gives more exact contact but costs more per ship, lower makes collision coarser and much cheaper when you have many ships. <br>*Range:* -1 or more through the command, not checked in the file <br>Change it with /vs backend lodDetail &lt;number&gt;, or leave out the number to see the current value. On 1.21.11 any operator can use the command. On 1.21.1 and 1.20.1 it needs permission level 4 by default (changeBackendCommandPerms in the VS2 server config). On 1.20.1 the command also saves the file, but on 1.21.x the change only lasts until the server restarts. If several ships stutter, try 1024. The file's own note says 0 turns the detail limit off, while the command calls -1 'disabled'. The number goes to the physics engine unchanged. Off means no simplification at all, so it is not a performance saver. |
| `Krunch Konfig.maxDePenetrationSpeed` | 10.0 | all | The top speed, in blocks per second, at which overlapping ships and blocks are pushed apart. It stops bodies from shooting apart when they end up inside each other. Lower is gentler, higher clears overlaps faster. |
| `Krunch Konfig.physicsBackend` | KRUNCH_CLASSIC | all | Which physics engine simulates ships. Krunch Classic is the default and what these mods are tuned on. <br>*Range:* KRUNCH_CLASSIC, KRUNCH_PHYSX, KRUNCH_JOLT <br>Switch with /vs backend engine krunch, physx or jolt. DEFAULT also picks Krunch Classic. /vs backend engine alone shows the current engine. On 1.21.11 any operator can use the command. On 1.21.1 and 1.20.1 it needs permission level 4 by default (changeBackendCommandPerms in the VS2 server config). On 1.20.1 the switch is saved to the file, but on 1.21.x it only lasts until the server restarts. |
| `Krunch Konfig.physicsSpeed` | 1.0 | all | How fast physics time runs for every ship. 1.0 is normal speed and 0.5 is half-speed slow motion. |
| `Krunch Konfig.physicsSubSteps` | 20 | all | How many smaller steps each physics step is split into. More gives steadier collisions and joints but costs CPU, fewer is cheaper but jumpier. <br>Used by KRUNCH_CLASSIC and KRUNCH_JOLT. PhysX always uses 1. |
| `Krunch Konfig.physicsThreads` | your CPU thread count minus 4, never below 0 (12 on a 16-thread CPU) | all | How many CPU threads the physics engine may use. 0 runs everything on one thread. More helps with many ships but leaves fewer threads for the rest of the game. <br>Takes effect while the game runs. The engine resizes its thread pool on the next physics step after the value changes, and the config file is watched for edits. |
| `Krunch Konfig.positionIterations` | 8 | all | How many passes the PhysX and Jolt engines make to settle positions each step. Higher is more accurate but heavier. <br>*Range:* 1 to 30 <br>Not used by Krunch Classic. A value outside 1 to 30 is pulled back to 1 or 30 when the file loads. |
| `Krunch Konfig.shipLoadFreezeSeconds` | 1.21.11/1.21.1: 0 (forced), 1.20.1 (official VS2): 5 | all | How many seconds a ship is held still right after it loads, so physics and joints can settle first. 0 turns the hold off. <br>Port only behaviour: on 1.21.11 and 1.21.1 VS2 resets this to 0 every server tick, because the hold kept stopping ships on autopilot, so changing it there does nothing. On 1.20.1 it works as written. |
| `Krunch Konfig.velocityIterations` | 2 | all | How many passes the PhysX and Jolt engines make to settle speeds each step. Higher is more accurate but heavier. <br>*Range:* 1 to 30 <br>Not used by Krunch Classic. A value outside 1 to 30 is pulled back to 1 or 30 when the file loads. |

#### Physics threads

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `Physics Thread Settings.physicsTicksPerGameTick` | 3 | all | How many physics steps run per game tick when synchronizePhysics is on. 3 means 60 steps a second, since the game runs 20 ticks a second. <br>Does nothing while synchronizePhysics is off, which is the default. Physics then runs its own steady 60 steps a second. |
| `Physics Thread Settings.synchronizePhysics` | false | all | Runs physics in step with the game tick instead of on its own clock. Off keeps ships moving smoothly through server lag spikes. On ties physics to the game, so a lag spike freezes ships too. <br>Only turn it on if you need physicsTicksPerGameTick. |
| `Physics Thread Settings.terrainBakingThreadPriority` | 5 | all | Priority of the terrain baking threads, from 1 (lowest) to 10 (highest). 5 is normal priority. <br>*Range:* 1 to 10 <br>Read when a world or server starts. Values outside 1 to 10 are not checked and stop the terrain baking threads from starting. |
| `Physics Thread Settings.terrainBakingThreads` | your CPU thread count minus 4 (12 on a 16-thread CPU) | all | How many threads turn the world's blocks into collision for ships. More prevents stutter when flying fast over new ground, too many can overload the CPU and lag the game. <br>*Range:* 1 to your CPU thread count minus 2 (values outside are pulled back in) <br>Read when a world or server starts. |
| `Physics Thread Settings.terrainDeletionThreadPriority` | 4 | all | Priority of the cleanup threads, from 1 to 10. It sits a little below normal because freeing memory is not urgent. <br>*Range:* 1 to 10 <br>Used each time a cleanup thread starts. Values outside 1 to 10 are not checked and stop the cleanup thread from starting. |
| `Physics Thread Settings.terrainDeletionThreads` | 1 | all | How many threads free the memory of ship collision terrain that is no longer needed. 1 is usually enough. <br>*Range:* 1 to your CPU thread count minus 2 (values outside are pulled back in) <br>Read when a world or server starts. |

#### Ship splitting &amp; connectivity

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `Connectivity Settings (Experimental).enableBlockCornerConnectivity` | false | all | Counts blocks that touch only at a corner as joined. Can raise memory use a lot. <br>Only matters with enableConnectivity on. It decides what breaks off as a separate ship. |
| `Connectivity Settings (Experimental).enableBlockEdgeConnectivity` | true | all | Counts blocks that touch only along an edge as joined, so a diagonal line of blocks stays one piece. Can raise memory use. <br>Only matters with enableConnectivity on. |
| `Connectivity Settings (Experimental).enableConnectivity` | false | all | Tracks which blocks of each ship are joined to each other. Ship splitting and VS2's own sealed air pockets need it, and leaving it off saves memory. <br>Armada's submarine air works without it. Turn it on together with enableSplitting if you want ships to break apart. |
| `Connectivity Settings (Experimental).enableSplitting` | false | all | Lets a ship break into separate ships when part of it is cut off by mining or an explosion. Off keeps every ship in one piece. <br>Needs enableConnectivity on too. With it on, /vs splitting &lt;ships&gt; &lt;true\|false&gt; turns splitting on (true) or off (false) for single ships (operator). Every ship goes back to splitting on the next time it loads. |
| `Connectivity Settings (Experimental).enableWorldConnectivity` | false | all | Experimental. Also tracks how normal world blocks are joined, not just ship blocks. <br>Leave it off unless you are testing. |
| `Connectivity Settings (Experimental).verboseConnectivityLogging` | false | all | Writes detailed connectivity messages to the log. For debugging only, as the log can grow very large. |

### valkyrienskies_client.json

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipRenderDistance` | 2048 | 1.21.11 | How far away, in blocks, ships stay visible. While any ship is loaded it pushes the far edge of your view out to this distance, so ships show well past your normal render distance. <br>Port only, 1.21.11 only. A value below about four times your render distance in blocks changes nothing, because the game already draws that far. With Voxy or Distant Horizons a big value can cost FPS while ships are loaded, because LOD terrain is drawn out that far too. Ships unload on the server past shipUnloadDistance (8704 by default), so going beyond that shows nothing more. Read at game start. |
| `shipCameraZoomMin` | 0.125 | 1.21.11, 1.21.1 | How far in the scroll wheel can zoom the ship view camera, as a fraction of the distance VS2 picks from the ship's size. 0.125 lets you zoom in to an eighth of it. <br>*Range:* 0.1 or more (lower values count as 0.1) <br>Port only. On 1.20.1 Armada has its own copy in vs_eureka_armada.json. Scroll while in the ship view at a helm or ship seat, and a controller's D-pad left and right zoom too. The zoom goes back to this closest setting each time you leave the seat, and it is remembered across a relog. Read at game start. |
| `shipCameraZoomMax` | 2.0 | 1.21.11, 1.21.1 | How far out the scroll wheel can zoom the ship view camera, as a multiple of the distance VS2 picks from the ship's size. 2.0 lets you pull back to twice that distance. <br>*Range:* shipCameraZoomMin or more (lower values count as shipCameraZoomMin) <br>Port only. On 1.20.1 Armada has its own copy in vs_eureka_armada.json. Eight scroll notches go from closest to farthest, so a wider range means bigger steps. The camera still stops short of terrain. Read at game start. |
| `influenceExtendFront` | 2.0 | 1.21.11, 1.21.1 | How far past the bow, in blocks, a moving ship keeps carrying you while you are airborne: jumping or falling off, gliding with an elytra or flying in creative. 0 is the bare hull edge, higher lets you drift farther before the ship lets go. <br>*Range:* 0 or more (the commands stop at 0, the file is not checked) <br>Port only. On 1.20.1 Armada has its own copy in vs_eureka_armada.json. Front follows the helm the ship was assembled with. After the game or server restarts, every ship falls back to one fixed direction, which may not be its bow, until it is assembled again. Change it live with /vs expand-influence &lt;amount&gt; front or /vs contract-influence &lt;amount&gt; front, which save to this file. /vs influence-border true draws every border as a blue wireframe, and /vs influence-border alone lists all six values. Touching ground or water off the ship always lets go. In single player this also sets the world's own carry border. A dedicated server does not read this file and always uses 2 on its side, so there your values only change your own game's side of the carry. Armada uses the same border to decide when a crewman is overboard and where you can give gun orders. From 0.1.4, with Armada's dynamicInfluence on (the default), each ship's border on the four sides and the top is sized by her length (2 to 12 blocks) instead of 2, and these values shift it: 3 adds a block, 0 takes two off. The bottom is not sized that way. Gun orders follow each ship's own border, but a crewman thrown off is fetched back once he is past the plain values above, as in 0.1.3, however big the ship. |
| `influenceExtendBack` | 2.0 | 1.21.11, 1.21.1 | How far past the stern, in blocks, a moving ship keeps carrying you while you are airborne. 0 is the bare hull edge, higher lets you drift farther before the ship lets go. <br>*Range:* 0 or more (the commands stop at 0, the file is not checked) <br>Port only. Works like influenceExtendFront: change it live with /vs expand-influence &lt;amount&gt; back or /vs contract-influence &lt;amount&gt; back. A dedicated server keeps 2. |
| `influenceExtendLeft` | 2.0 | 1.21.11, 1.21.1 | How far past the port side (left when facing the bow), in blocks, a moving ship keeps carrying you while you are airborne. 0 is the bare hull edge, higher lets you drift farther before the ship lets go. <br>*Range:* 0 or more (the commands stop at 0, the file is not checked) <br>Port only. Works like influenceExtendFront: change it live with /vs expand-influence &lt;amount&gt; left or /vs contract-influence &lt;amount&gt; left. A dedicated server keeps 2. |
| `influenceExtendRight` | 2.0 | 1.21.11, 1.21.1 | How far past the starboard side (right when facing the bow), in blocks, a moving ship keeps carrying you while you are airborne. 0 is the bare hull edge, higher lets you drift farther before the ship lets go. <br>*Range:* 0 or more (the commands stop at 0, the file is not checked) <br>Port only. Works like influenceExtendFront: change it live with /vs expand-influence &lt;amount&gt; right or /vs contract-influence &lt;amount&gt; right. A dedicated server keeps 2. |
| `influenceExtendTop` | 2.0 | 1.21.11, 1.21.1 | How far above the ship's highest block, in blocks, a moving ship keeps carrying you while you are airborne. Raise it if you jump or fly high above the deck and want to stay with the ship. <br>*Range:* 0 or more (the commands stop at 0, the file is not checked) <br>Port only. Works like influenceExtendFront: change it live with /vs expand-influence &lt;amount&gt; top or /vs contract-influence &lt;amount&gt; top. A dedicated server keeps 2. |
| `influenceExtendBottom` | 2.0 | 1.21.11, 1.21.1 | How far below the keel, in blocks, a moving ship keeps carrying you while you are airborne. Raise it if you fall or glide under the hull and want to stay with the ship. <br>*Range:* 0 or more (the commands stop at 0, the file is not checked) <br>Port only. Works like influenceExtendFront: change it live with /vs expand-influence &lt;amount&gt; bottom or /vs contract-influence &lt;amount&gt; bottom. A dedicated server keeps 2. Armada's dynamicInfluence (0.1.4) leaves the bottom at this value. |

## Armada config: vs_eureka_armada.json

### Client block (`client`)

These are your own settings, kept in config/vs_eureka_armada.json on your computer. The client block covers visuals, the HUD and hotkeys. The clientMessages block switches each kind of Armada message (the small stacked lines above the hotbar) on or off. Most lines explaining why an order did not happen always show, but a few reminders belong to a topic and hide along with it. In multiplayer each player sets these in their own file, so changing the server's copy does not change what you see. The exceptions are the 1.20.1 ship influence border and, from 0.1.4, dynamicInfluence, which the server also reads from its own file.

#### HUD &amp; messages

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `displayHud` | true | all | Shows a small line at the top of the screen with speed (m/s), height (Y) and compass heading while you are seated at a ship's helm. One switch for the whole line. <br>Toggle it live with the HUD checkbox in the helm menu, which saves to your file. |
| `messageSeconds` | 3.5 | all | How many seconds each Armada message stays on screen before it fades. Messages stack above the hotbar (up to six lines), so raise this if you want more time to read. <br>*Range:* 0.5 to 30 <br>Which messages show at all is the clientMessages block. Countdown prompts and the Halting line keep their own short timing. |

#### Cannons

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `cannonShotRenderDistance` | 1024 | all | How far away, in blocks, you can still see a cannonball in flight. The server stops sending shots past 1024 blocks, so higher values show nothing more. <br>*Range:* 0 or more (1024 is the effective maximum) <br>Change it live with /vs cannonball-render-distance &lt;blocks&gt;, or run it with no number to see the current value. It only affects your own screen, so it works on any server. |
| `cannonBarrelSlewDegreesPerSecond` | 35.0 | all | How fast a cannon barrel visibly swings to a new elevation, in degrees per second, and from 0.1.5 how fast the gun turns left or right too. Purely cosmetic, shots always fly at the ordered angle even while the gun is still moving. <br>*Range:* 0 or below = instant <br>At 35 a swing from level to full elevation takes about 1.3 seconds. 0 or below snaps the gun instantly. |
| `cannonRenderDistance` | 1024 | all (0.1.5) | How far away, in blocks, the barrels of cannons on assembled ships are drawn, and whole guns that are manned or swung. It was 64 before 0.1.5, so a ship further off showed no barrels. Cannons on ships that are not assembled are ordinary blocks and are seen as far as the ship is. <br>*Range:* 64 or more, anything lower counts as 64 <br>Lower it if large fleets cost too much frame rate. |
| `cannonBarrelCullBehindCamera` | true | all | Skips drawing cannon barrels that are behind you, which saves a lot of frame time on ships with many guns. Nothing that could appear on screen is ever skipped, so there is no popping. <br>Turn it off only if you ever see barrels missing. |
| `cannonTraverseWholeGun` | true | all (0.1.4) | When a manned cannon is swung left or right (Q / E), turn the whole gun, carriage and all, on the block its cart stands on. Off, only the barrel swings and the carriage stays square to the deck. Looks only, the shot flies the same either way. |
| `cannonBarrelCastsShadows` | false | all | With a shader pack, lets cannon barrels cast their own shadows. Off by default because it costs a lot of frame rate on big gun decks, and the gun carriage still casts its shadow either way (except, on 1.21.11, a gun aboard a ship while it is manned or swung). <br>Does nothing without a shader pack. |

#### Routes

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `showAllPaths` | false | all | Shows every saved route in your current dimension as a glowing line. A route that is being recorded or flown is drawn either way, unless you hide it. <br>Toggled in game with Show saved routes (Sneak+H) or from the Routes wheel (Sneak+R). The game writes your choice here but never reads it back, so every launch starts with saved routes hidden and changing this value by hand does nothing. |
| `pathRenderDistance` | 4096.0 | all | How far away, in blocks, route lines are drawn. The lines still fade into the fog like the rest of the world, so in practice they stop at about your render distance even when this is set higher. <br>Set it below your render distance to hide far routes sooner. |
| `pathLineWidth` | 2.0 | all | Thickness of route lines on 1.21.11. Higher is thicker. <br>*Range:* 0.5 to 16 <br>On 1.21.1 and 1.20.1 this does nothing. Route lines there are always drawn at the game's normal line width. |
| `pathHoldSeconds` | 2.0 | all | Does nothing. It timed the old held route keys, which the Routes wheel (Sneak+R) replaced in 0.1.3, and it stays only so older config files still load. |

#### Crew

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `crewNameplateRange` | 48.0 | all | How far away, in blocks, crew nameplates are still drawn. Lower it if a big crew seen from across the water turns into a wall of names. <br>*Range:* 0 to 64 (higher values still stop at 64, vanilla's own name tag limit) <br>Turn nameplates on or off with Markers, the middle of the Crew wheel (Sneak+C), while standing on your ship. They show only your own crew on that ship. Past this range a crew member shows no name at all, even under your crosshair. |

#### Controls

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `hotkeysNeedSneak` | true | all | Whether the ship hotkeys (Routes wheel R, Show routes H, Follow F, Crew C) need Sneak held. Keep it on for a keyboard so those keys do nothing in normal play, and turn it off for a controller so each bound button works on a plain press. <br>With it off, the bare keyboard keys fire ship actions too, so only turn it off on the computer the controller is plugged into. Broadside (G) never needs Sneak. |

#### Submarine &amp; hull visuals

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `submarineOccluder` | true | 1.21.11, 1.21.1 | Hides the sea's surface where it would cut through the dry rooms (sub air or hull air) of a ship sitting at the waterline. This is the master switch, so turning it off also turns off the shader pack mask below. <br>Stands down with Fabulous graphics. Change it live with /vs sub-occluder on or off (/vs sub-occluder debug shows the fixed pixels in green). /vs sub-status shows what all the submarine visuals are doing. <br>From 0.1.4, while the server's kelpMower is OCCLUDE, it also hides the kelp, seagrass and sea pickles standing inside a ship's dry rooms, from inside her and from outside, and they show as usual outside her. On 1.21.1 this works with or without Sodium. On 1.21.11 it needs Sodium, like the water fix there, and without it nothing is hidden. It works with Fabulous graphics, but not with a shader pack, where they stay visible. While a ship's dry rooms reach water with these plants, other world blocks of the same kind inside those rooms (coral, flowers, and with Sodium leaves) are hidden too. |
| `submarineExteriorFog` | true | 1.21.11, 1.21.1 | Gives the sea outside a dived submarine its proper underwater fog and colour while you stand dry inside her. Off, the sea past the glass looks crisp and sky-blue as if seen through air. <br>This is also the on switch for the clarity bubble below. Without a shader pack only: with one, shaderSubFog below does this. Change it live with /vs vanilla-sub-fog true or false (/vs sub-fog before 0.1.5). |
| `submarineFogStart` | 10.0 | 1.21.11, 1.21.1 | Where the underwater fog starts, in blocks from your view, while you are inside a dived submarine. Everything nearer is clear. <br>*Range:* 0 or more <br>With a shader pack it only matters with the legacy underwater look (submarineShaderLegacyUnderwater), and then keep it about the size of the sub's interior so her rooms are not fogged. Without a shader pack the fog always starts past her interior anyway. Set start and end together with /vs vanilla-sub-fog &lt;start&gt; &lt;end&gt;. |
| `submarineFogEnd` | 48.0 | 1.21.11, 1.21.1 | Where the underwater fog becomes fully thick, in blocks from your view, while inside a dived submarine. Smaller is murkier. <br>*Range:* 1 or more, and always kept at least 2 blocks past the start (1 block with a shader pack, where it only matters with the legacy underwater look) <br>Without a shader pack, start and end are the plain sea outside the clarity bubble, and the whole look when the bubble is 0. Set with /vs vanilla-sub-fog &lt;start&gt; &lt;end&gt;. |
| `submarineFogClarityChunks` | 16 | 1.21.11, 1.21.1 | Size of the clear bubble around a dived submarine, in chunks past her hull (no shader pack only). Inside it the sea is thinner so you can see around her, while things farther out stay hidden. 0 turns the bubble off. <br>*Range:* 0 to 2048 <br>Change it live with /vs vanilla-sub-fog radius &lt;chunks&gt;. Nothing past your render distance is drawn with this fog, so the bubble is cut there, except Voxy's distant terrain, which Armada fogs to match. |
| `submarineFogCenterStrength` | 10.0 | 1.21.11, 1.21.1 | How thick the sea is at the centre of the clear bubble, in percent of the plain sea (no shader pack only). Lower lets you see farther, and 100 means no clearing. <br>*Range:* 1 to 100 <br>It thickens evenly out to the edge strength. Set both with /vs vanilla-sub-fog strength &lt;center&gt; &lt;edge&gt;. |
| `submarineFogEdgeStrength` | 100.0 | 1.21.11, 1.21.1 | How thick the sea is at the edge of the clear bubble, in percent of the plain sea (no shader pack only). Lower lets the fog end farther out, with no hard step at the edge. <br>*Range:* 1 to 100, at least the centre strength <br>Never thinner than the centre (a lower value counts as the centre's). Set both with /vs vanilla-sub-fog strength &lt;center&gt; &lt;edge&gt;. |
| `hullFog` | true | 1.21.11, 1.21.1 | Fogs the sea seen from aboard a boat with hull air, through her glass or over her side, like the sea around a dived submarine (no shader pack only). Her inside stays clear, and swimming or leaving her gives vanilla's sea again. <br>Off with Fabulous graphics. Uses the sub fog's start, end and strengths with its own bubble size. Change it live with /vs vanilla-hull-fog true or false (/vs hull-fog before 0.1.5). |
| `hullFogClarityChunks` | 4 | 1.21.11, 1.21.1 | Size of the hull fog's clear bubble, in chunks past the boat's hull. 0 gives just the plain sea fog. <br>*Range:* 0 to 2048 <br>Change it live with /vs vanilla-hull-fog radius &lt;chunks&gt;. |
| `submarineSurfaceFog` | true | 1.21.11, 1.21.1 | The same fog for a submarine while your view is not under water inside her, for example on her deck or bridge or in her rooms above the surface (no shader pack only). Once your view goes under inside her, her normal sub fog takes over. <br>Off with Fabulous graphics. Change it live with /vs vanilla-sub-fog2 true or false (/vs sub-fog2 before 0.1.5). |
| `submarineSurfaceFogClarityChunks` | 4 | 1.21.11, 1.21.1 | Size of the surfaced submarine fog's clear bubble, in chunks past her hull. 0 gives just the plain sea fog. <br>*Range:* 0 to 2048 <br>Change it live with /vs vanilla-sub-fog2 radius &lt;chunks&gt;. |
| `shaderFog` | true | 1.21.11, 1.21.1 (0.1.5) | With a shader pack, gives the sea seen from inside a ship, or through her from outside, its underwater fog, in any pack, while her inside stays as the pack draws it. This is the switch for all of it: the three fogs below and the glass drawn with them. <br>Under the water inside a submarine, submarineShaderLegacyUnderwater gives the pack's own look instead. Off with Fabulous graphics, and on 1.21.11 also while VS2's renderShipTranslucentViaShaderpack is off. Change it live with /vs shader-fog true or false. |
| `shaderSubFog` | true | 1.21.11, 1.21.1 (0.1.5) | The shader fog while your view is under water inside a submarine. Off leaves that view to the pack. <br>Change it live with /vs shader-sub-fog true or false. |
| `shaderSubFogStart` | 0.0 | 1.21.11, 1.21.1 (0.1.5) | How many blocks of sea past her hull stay clear before the shader fog begins. A seabed nearer than this shows no fog. <br>*Range:* 0 or more, below the end <br>Used by all three shader fogs. Set with /vs shader-sub-fog &lt;start&gt; &lt;end&gt;. |
| `shaderSubFogEnd` | 96.0 | 1.21.11, 1.21.1 (0.1.5) | After how many blocks of sea the view is wholly the sea's colour. Smaller is murkier. <br>*Range:* more than the start <br>Used by all three shader fogs. Set with /vs shader-sub-fog &lt;start&gt; &lt;end&gt;. |
| `shaderSubFogClarityChunks` | 6 | 1.21.11, 1.21.1 (0.1.5) | Size of the clear bubble around a dived submarine under a shader pack, in chunks past her hull. Bigger sees farther, past the render distance too with Voxy. It shows only with a centre strength below 100. At the surface shaderSubFog2ClarityChunks counts instead. 0 turns it off. <br>*Range:* 0 to 2048 <br>Change it live with /vs shader-sub-fog radius &lt;chunks&gt;. |
| `shaderSubFogCenterStrength` | 30.0 | 1.21.11, 1.21.1 (0.1.5) | How thick the sea is at the centre of the clear bubble, in percent of the plain sea. Lower lets you see farther, and 100 means no clearing. <br>*Range:* 1 to 100 <br>Used by all three shader fogs. Set both with /vs shader-sub-fog strength &lt;center&gt; &lt;edge&gt;. |
| `shaderSubFogEdgeStrength` | 90.0 | 1.21.11, 1.21.1 (0.1.5) | How thick the sea is at the edge of the clear bubble, in percent of the plain sea. <br>*Range:* 1 to 100, at least the centre strength <br>Used by all three shader fogs. Set both with /vs shader-sub-fog strength &lt;center&gt; &lt;edge&gt;. |
| `shaderSubFog2` | true | 1.21.11, 1.21.1 (0.1.5) | The shader fog of a submarine at the surface while your view is not under water inside her, for example in her rooms above the surface, on her deck, or from a dock or the air. Only the sea seen through her is fogged, and the open water beside her stays the pack's. <br>Seen from above the water it needs submarineOccluder and submarineShaderMask on. Change it live with /vs shader-sub-fog2 true or false. |
| `shaderSubFog2ClarityChunks` | 6 | 1.21.11, 1.21.1 (0.1.5) | Size of that fog's clear bubble, in chunks past her hull. It shows only with a centre strength below 100. <br>*Range:* 0 to 2048 <br>Change it live with /vs shader-sub-fog2 radius &lt;chunks&gt;. |
| `shaderHullFog` | true | 1.21.11, 1.21.1 (0.1.5) | The shader fog of a boat with hull air, seen from her hold, her cabins, her deck or from outside. Only the sea seen through her is fogged, and the open water beside her stays the pack's. <br>Seen from above the water it needs submarineOccluder and submarineShaderMask on. Change it live with /vs shader-hull-fog true or false. |
| `shaderHullFogClarityChunks` | 6 | 1.21.11, 1.21.1 (0.1.5) | Size of the shader hull fog's clear bubble, in chunks past the boat's hull. It shows only with a centre strength below 100. <br>*Range:* 0 to 2048 <br>Change it live with /vs shader-hull-fog radius &lt;chunks&gt;. |
| `shaderFogColor` | 1D3554 | 1.21.11, 1.21.1 (0.1.5) | The sea colour the shader fogs fade to where the pack's own underwater colour has not been measured, at night near the surface, as six hex digits. A boat, and a submarine with her top above the water, always use this colour, and a dive goes over from it into the pack's own, or the darker one of the deep, within 48 blocks. <br>Change it live with /vs shader-fog color &lt;hex&gt;. |
| `shaderFogDayBrightness` | 3.0 | 1.21.11, 1.21.1 (0.1.5) | How much brighter that colour is at noon near the surface. <br>*Range:* 1 to 10 <br>Change it live with /vs shader-fog day &lt;brightness&gt;. |
| `shaderFogLinearBlend` | true | 1.21.11, 1.21.1 (0.1.5) | Mixes the shader fog into the picture in linear light, the way its look was tuned. <br>Change it live with /vs shader-fog linear true or false. |
| `shaderFogGlass` | true | 1.21.11, 1.21.1 (0.1.5) | Draws a ship's glass again over the shader fog so its frames stay visible, and keeps the pack's sky reflections off it. It also covers a dived submarine's glass seen while you swim near her. <br>In the two fogs above the water it is used under the waterline, and from above for all of her glass that looks onto the sea. Change it live with /vs shader-fog glass true or false. |
| `shaderFogGlassBrightness` | 1.0 | 1.21.11, 1.21.1 (0.1.5) | How bright that glass is. <br>*Range:* 0 to 4 <br>Change it live with /vs shader-fog glass-brightness &lt;brightness&gt;. |
| `shaderFogSwimEnd` | 48.0 | 1.21.11, 1.21.1 (0.1.5) | How many blocks of sea it takes for a dived submarine's glass to fade into the water while you swim near her. <br>*Range:* 4 to 256 <br>Change it live with /vs shader-fog swim-end &lt;blocks&gt;. |
| `shaderFogDepthMin` | 0.35 | 1.21.11, 1.21.1 (0.1.5) | How dark the sea colour gets deep down where the pack's own has not been measured. 1 is no darker than at the surface, 0 is black. <br>*Range:* 0 to 1 <br>Change it live with /vs shader-fog depth-min &lt;share&gt;. |
| `shaderFogMeasure` | true | 1.21.11, 1.21.1 (0.1.5) | Takes the pack's own underwater colour for the fog, picked up now and then while you swim at least 4 blocks down looking out to the open sea. It is kept until the game is closed. <br>Change it live with /vs shader-fog measure true or false (/vs shader-fog measure-reset forgets it). |
| `shaderFogEyeLight` | 15 | 1.21.11, 1.21.1 (0.1.5) | The sky light the shader pack is told there is at your eye inside a dived submarine. Deep down the real answer is 0, and packs then take her for a cave: a few seconds after a dive they lay a haze over the seabed and take the sun off it. 0 leaves it that way. <br>*Range:* 0 to 15 <br>Change it live with /vs shader-fog eye-light &lt;level&gt;. |
| `shaderFogHullLight` | false | 1.21.11, 1.21.1 (0.1.5) | With a shader pack, lights the outside of a dived submarine by the sea around her instead of the open sky, so she does not glow or mirror the sky deep down. Her cabin keeps its light. <br>Change it live with /vs shader-fog hull-light true or false (ship meshes are rebuilt). |
| `submarineWindowWater` | true | 1.21.11 | With a shader pack, shows the inside of a dived submarine as dry air while the sea past her glass still looks like water. If the pack or VS2 cannot support it, or with this off, the whole-screen underwater look is used instead, from 0.1.5 only while the shader fog (shaderFog) is off or cannot draw. <br>Change it live with /vs sub-window true or false (ship meshes are rebuilt). |
| `submarineWindowSheets` | false | 1.21.11 | With window water on, also lays a thin sheet of the shader pack's water just inside each submerged window so the sea outside gets the pack's full water shading. Off by default because in most packs it looks like an aquarium wall. From 0.1.5 the sheets are not shown while the shader fog (shaderFog) draws. <br>Toggle it live with /vs sub-sheets true or false. |
| `submarineShaderOccluder` | false | 1.21.11 | Experimental. With a shader pack, draws the water twice to keep the sea's surface out of the rooms of a ship sitting at the waterline, in place of the shader mask below. <br>Needs submarineOccluder on. Toggle it live with /vs sub-occluder iris true or false. |
| `submarineShaderMask` | true | 1.21.11, 1.21.1 | With a shader pack, keeps the sea's surface from cutting through the dry rooms of a ship sitting at the waterline, also where a room has glass walls or an open hatch. Pack waves that move more than a few centimetres can still show through. <br>Needs submarineOccluder on. On 1.21.11 it is skipped while submarineShaderOccluder is on. Toggle it live with /vs sub-occluder mask true or false. |
| `submarineShaderLegacyUnderwater` | false | 1.21.11, 1.21.1 | With a shader pack, makes the pack treat your view as under water while inside a dived submarine, so the whole screen, rooms included, gets its underwater look. Off keeps the inside looking dry. <br>On 1.21.11 this look is also used automatically when window water is off or cannot work, from 0.1.5 only while the shader fog (shaderFog) is off or cannot draw too. Toggle it live with /vs sub-shader true or false. Does nothing without a shader pack. |
| `shipLampsLightMobs` | true | all (0.1.4) | Lets mobs swimming or walking near a ship take the light of her lamps, so a fish, squid or drowned beside a lit submarine, or a mob passing a lantern-hung hull, shows lit instead of dark. The light fades over the same distance a lamp's light does (up to 15 blocks), her hull shades it and her glass lets it out. <br>Players, dropped items and other entities take it too, but the seabed, kelp and the rest of the world around her stay dark. It only changes how your own game draws them: mob spawning and plant growth are not affected. Off, only things standing inside her outline take her light, as before. On 1.20.1, where official VS2 doesn't light things inside a ship's box, that light comes from Armada too. |

#### Ship influence &amp; camera

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `influenceExtendFront` | 2.0 | 1.20.1 | How far past the bow, in blocks, a ship keeps carrying you while you are in the air (jumping or falling off, gliding with an elytra, or flying in creative). Leave that border and the ship lets you go, and 0 is the bare hull. <br>*Range:* 0 or more (the commands never go below 0) <br>Front, Back, Left and Right follow the ship's helm. Change any face live with /vs expand-influence &lt;blocks&gt; &lt;face&gt; or /vs contract-influence &lt;blocks&gt; &lt;face&gt;, list them with /vs influence-border, and draw the border with /vs influence-border true. On a server, the server's own file also sets this border on its side, including which crew count as overboard and how far from the ship your gun orders still hold. On 1.21.11 and 1.21.1 these settings are in the VS2 client config instead. |
| `influenceExtendBack` | 2.0 | 1.20.1 | How far past the stern, in blocks, a ship keeps carrying you while you are in the air. 0 is the bare hull. <br>*Range:* 0 or more (the commands never go below 0) <br>Face name Back in /vs expand-influence and /vs contract-influence. See influenceExtendFront. |
| `influenceExtendLeft` | 2.0 | 1.20.1 | How far past the port side (left, looking toward the bow), in blocks, a ship keeps carrying you while you are in the air. 0 is the bare hull. <br>*Range:* 0 or more (the commands never go below 0) <br>Face name Left in /vs expand-influence and /vs contract-influence. See influenceExtendFront. |
| `influenceExtendRight` | 2.0 | 1.20.1 | How far past the starboard side (right, looking toward the bow), in blocks, a ship keeps carrying you while you are in the air. 0 is the bare hull. <br>*Range:* 0 or more (the commands never go below 0) <br>Face name Right in /vs expand-influence and /vs contract-influence. See influenceExtendFront. |
| `influenceExtendTop` | 2.0 | 1.20.1 | How far above the ship's highest block, in blocks, she keeps carrying you while you are in the air. 0 is the bare hull. <br>*Range:* 0 or more (the commands never go below 0) <br>Face name Top in /vs expand-influence and /vs contract-influence. See influenceExtendFront. |
| `influenceExtendBottom` | 2.0 | 1.20.1 | How far below the keel, in blocks, a ship keeps carrying you while you are in the air. 0 is the bare hull. <br>*Range:* 0 or more (the commands never go below 0) <br>Face name Bottom in /vs expand-influence and /vs contract-influence. See influenceExtendFront. |
| `dynamicInfluence` | true | all (0.1.4) | Sizes each ship's influence border by her length: how far past her hull a moving ship keeps carrying you while you are in the air. A raft or small boat gets 2 blocks, a medium ship about 4 to 6, a large one 6 to 8, and the biggest up to 12. It goes by the longest side of her block box (up to 26 blocks long gives 2, 27 to 35 gives 3, 36 to 47 gives 4, 48 to 59 gives 5, 60 to 74 gives 6, 75 to 89 gives 7, 90 to 107 gives 8, and so on to 12 from 168 blocks). <br>It replaces the fixed 2 blocks on the four sides and the top, and the bottom keeps its own value. VS2's influenceExtend settings in valkyrienskies_client.json (on 1.20.1, Armada's own six in the client block of vs_eureka_armada.json) still shift it: a side set to 3 adds a block on that side of every ship, and 0 takes two off. /vs influence-border true draws each ship's own border (Armada's own wireframe on 1.20.1). Off, every ship uses the influenceExtend values as they are. A dedicated server reads this from its own file (on by default), so with the default values both sides agree. Each part of a welded armada is its own ship and gets its own border, and a ship that loses blocks at her ends shrinks a little. Gun orders use the same border. Crew overboard does not: a crewman thrown off is fetched back once he is past the fixed influenceExtend values (2 by default), however big the ship. |
| `shipCameraZoomMin` | 0.125 | 1.20.1 | How far in the scroll wheel can zoom the ship camera, as a fraction of the distance VS2 picks from the ship's size. 0.125 lets you zoom in to an eighth of that distance. <br>*Range:* 0.1 or more <br>The wheel zooms instead of changing hotbar slot only while seated on a ship in the ship view (one of the F5 views), and the zoom resets when you leave the seat. On 1.21.11 and 1.21.1 this setting is in the VS2 client config instead. |
| `shipCameraZoomMax` | 2.0 | 1.20.1 | How far out the scroll wheel can zoom the ship camera, as a multiple of the distance VS2 picks from the ship's size. 2 lets you pull back to twice that distance. <br>*Range:* at least shipCameraZoomMin <br>Zooming out never pushes the camera through walls. On 1.21.11 and 1.21.1 this setting is in the VS2 client config instead. |

### Messages block (`clientMessages`)

Each switch turns one kind of Armada message on or off on your own screen.

#### Messages: crew

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `crewRecruiting` | true | all | Shows a line when a villager signs on to your crew or is paid off, and what the crew list then holds. <br>Turn it off if you recruit in batches and would rather check the crew menu. |
| `crewDeaths` | true | all | Shows a line when a crew member dies and their berth falls vacant. The noisiest message in a boarding fight. <br>Turning it off only hides the line. The crew menu still shows the empty berth. |
| `crewBerths` | true | all | Shows a line when you buy a new berth with a Heart of the Sea, with your new maximum crew size. <br>The message saying your berths are already full always shows. |
| `crewMuster` | true | all | Shows one summary line after a muster (assembling a ship, summoning crew or releasing a bottled ship): who came aboard, who was already there and who was paid off for lack of a berth. |
| `crewDuties` | true | all | Shows a line when a crew member changes duty (guns, fire watch, off duty) or is locked or unlocked against group orders, one line per villager. Posting or releasing the fire watch as a group gives one summary line. |
| `crewFireBrigade` | true | all | Shows a line each time your fire party puts out fires. Sent to everyone aboard, so it gets busy when the ship is burning. |
| `crewMarkers` | true | all | Shows the confirmation when you turn your crew's nameplates on or off with Markers in the middle of the Crew wheel (Sneak+C). |
| `crewStandDown` | true | all | Shows a line when your crew stands down into the articles because the ship was disassembled, bottled or broken up by a shipwright. |

#### Messages: gunnery &amp; stores

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `gunneryBroadside` | true | all | Shows a line when a broadside fires. Whoever ordered it sees how many guns fired out of how many and how many stood unmanned, and everyone else aboard is told the ship is firing. |
| `gunneryFireAtWill` | true | all | Shows lines about your guns' standing order: Fire at Will, On my mark or Cease fire being given, who Fire at Will is engaging or why it is holding, and the guns falling silent when the captain leaves or the ship goes down. <br>Turning it off also hides the reminder that the guns are at cease fire when you press G. |
| `gunneryStations` | true | all | Shows a line when gunners take or leave their guns. Posting one villager from the crew menu gives a line for that villager, and manning or releasing a whole battery in one order gives a single summary line. |
| `gunneryOrders` | true | all | Shows a line when a battery is laid to an elevation or set to a powder charge. One line per group order, not per gun. |
| `gunneryGunLost` | true | all | Shows a line when a gunner stands down because their gun was destroyed. |
| `storesResults` | true | all | Shows the first line of a restock or refuel report: how many guns were loaded with what, or how many engines were stoked. |
| `storesReceipts` | true | all | Shows the second line of a restock report: which numbered chests the supplies came out of and went back into. <br>Replaces the old server-wide restockMessages option. |

#### Messages: pirates

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `piratesPursuit` | true | all | Shows a line when a pirate ship starts chasing you or loses you. |
| `piratesConquest` | true | all | Shows the turning points of a fight with a pirate ship: her crew wiped out, her wheel open to capture, a fresh crew mustered, her wheel finally given up with the countdown before she founders, and her answering to your own helm once you claim her. <br>From 0.1.4 the countdown lines come only with a capture window (her crew killed, her white wheel broken). A pirate whose wheel breaks while her crew lives shows the helmLost countdown above the hotbar instead. |
| `piratesZones` | true | all | Shows the countdown while your ship sits inside a sleeping pirate's waters, before they wake. <br>Turning it off only hides the warning. The pirates still wake. |

#### Messages: routes, follow &amp; helm

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `followBinding` | true | all | Shows a line when a ship starts or stops following another. Both ships' decks get it. |
| `followStatus` | true | all | Shows how a follow is going: coming alongside, circling a stopped leader, falling behind or losing contact. |
| `routesRecording` | true | all | Shows a line when a route recording starts, is saved or is thrown away, and when a saved route is renamed or deleted. |
| `routesReplay` | true | all | Shows lines while a ship flies a route: starting, waiting at a recorded stop, being released, and resuming after a world reload. |
| `routesVisibility` | true | all | Shows a line when routes are shown or hidden with Show saved routes (Sneak+H) or the Routes wheel. |
| `cruiseStatus` | true | all | Shows a line when cruise control or the autopilot is turned on or off, and when a cruise is held while the ship is at anchor. |
| `helmHalt` | true | all | Shows the small Halting / Halted line above the hotbar while you hold the Halt key (H) at a helm. |
| `helmLost` | true | all (0.1.4) | Shows the small countdown above the hotbar when a ship you are on or near loses her last helm: Helm lost - sinking in 5, 4, 3, 2, 1, or falling for an airship in the air. Not shown for a ship with no ship parts at all, unless she is marked as a submarine (sealed, with the Submarine box ticked on her helm, 1.21.11 and 1.21.1 only), which always shows it. |

#### Messages: shipwright, repair &amp; salvage

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipwrightPlans` | true | all | Shows a line when ship plans are filed with a shipwright, thrown away, or saved as a copy beside the original. |
| `shipwrightMaterials` | true | all | Shows a line each time you hand materials to a shipwright: what was taken, the fee, and how much of the bill is paid. |
| `shipwrightDelivery` | true | all | Shows a line when a commissioned ship is built beside the Shipwright's Bench or handed over in a bottle. |
| `shipwrightAlterations` | true | all | Shows a line when plans are changed, reset or redrawn on a fresh page, and when materials are handed back after a row is struck off. |
| `repairProgress` | true | all | Shows a line when you hand over materials for a repair, and how much of the repair they cover. |
| `repairComplete` | true | all | Shows a line when a hull is fully repaired, with how many blocks were put back. |
| `repairPartial` | true | all | Shows a line after a partial repair: what the materials covered and how much of the hull still needs mending. |
| `salvageDismantle` | true | all | Shows a line when a hull is broken up for salvage: how many kinds of items are waiting to be claimed and what is kept whole. |
| `salvageClaims` | true | all | Shows a line for each salvage claim carried aboard or thrown back into the sea. <br>Turn it off if you clear long claim lists. |

#### Messages: bottles &amp; blueprints

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `bottleMarking` | true | all | Shows a line when a bottle is marked with a ship's wheel, ready to be thrown to take that ship. |
| `bottleCapture` | true | all | Shows a line when a ship goes into the bottle along with her crew. |
| `bottleRelease` | true | all | Shows a line when a ship comes back out of a bottle. |
| `blueprintDrafting` | true | all | Shows a line when a blueprint is drafted from a ship's wheel. |

### Server block (`server`)

Everything here is decided by the server in multiplayer.

#### Engines

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `enginePowerAngular` | 1.0 | all | Meant to be the turning power each fully heated engine adds. It does nothing, because a ship's turning comes from the helm's turn settings, not from her engines. |
| `enginePowerAngularMin` | 0.0 | all | Meant to be the turning power a barely warm engine adds. Like enginePowerAngular, it does nothing. |
| `engineHeatLoss` | 0.01 | all | How fast an engine cools, in heat points per game tick on its 0 to 100 heat scale. Hot engines cool faster (see engineHeatChangeExponent). Raising it makes engines run cooler under load, so they push less. <br>The top speed the helm shows already allows for the heat an engine settles at, so it follows this setting. |
| `engineHeatChangeExponent` | 0.1 | all | Shapes the heat curve. Raising it makes a cold engine heat up faster and a hot engine cool faster. At 0, how fast an engine heats or cools no longer depends on how hot it is. |
| `engineRedstoneBehaviorPause` | false | all | What a redstone signal does to an engine. At false, a powered engine stops burning fuel and cools down, still pushing from the heat it has left until it goes cold. It cools faster while the ship is under way. At true, it freezes: no fuel burned, no power and no cooling, until the signal stops. <br>While paused, the engine's fuel still counts toward the helm's Engine Power readout. |
| `maxBalloonsPerEngine` | 0 | all | How many balloons one fully heated engine can keep lifting. If a ship has more balloons than her engines can power, all of her balloon lift is scaled down to match, and cold engines power fewer. 0 means balloons need no engines. <br>When this is on, /vs get-ship-weight warns that lift is also limited by engine power. |
| `engineFuelSaving` | false | all | At true, an engine at full heat stops burning fuel until it cools a little. At false, it burns fuel the whole time it is lit. |
| `engineMinCapacity` | 2000 | all | Size of an engine's internal fuel store, in ticks of burn time (20 ticks = 1 second). A burning engine only takes its next fuel item when that item fits in the room left, so a bigger store holds more burn time. <br>An empty engine always takes one item, even a fuel bigger than the store. |
| `engineFuelMultiplier` | 2.0 | all | How long one fuel item burns in an engine, compared with a furnace. At 2, a piece of coal keeps an engine going for 160 seconds, against 80 in a furnace. |

#### Floaters &amp; balloons

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `floaterBuoyantFactorPerKg` | 50000 | all | How much lift each floater gives, measured against the ship's weight. At the default, one floater only just stops 50 t of ship from sinking, and a dry deck takes about 8 floaters per 50 t. Raise it to need fewer floaters. <br>A floater powered by redstone lifts less, down to nothing at full power. /vs get-ship-weight and the Auto-Shipwright read the live value. |
| `maxFloaterBuoyantFactor` | 1.0 | all | Caps how much one floater can lift on a very light ship, so tiny rafts don't shoot out of the water. At the defaults, the cap only matters for ships under about 3.3 t. <br>The floater boost cannot push a floater past this cap either, so ships light enough to hit the cap get nothing from the boost. |
| `floatersPerBoostStep` | 10 | all | Floater boost: every this many floaters on board make one step, and each step makes all of the ship's floaters lift a bit more (see floaterBoostPerStep). Ships with fewer floaters than this float as normal. 0 turns the boost off. <br>Ships welded into an armada count their floaters together. Floaters dimmed by redstone count for the share they still lift, rounded to the nearest whole floater. |
| `floaterBoostPerStep` | 1.21.11/1.21.1: 0.01, 1.20.1: 0.05 | all | Floater boost: the extra lift each step gives, as a share of what the floaters lift (0.01 = 1%). At 0.01, 100 floaters lift 10% more and 200 lift 20% more. 0 turns the boost off. <br>The Auto-Shipwright, /vs get-ship-weight and the helm's fit readout all count the boost. On 1.20.1 the default is 0.05, so there 100 floaters lift 50% more and 200 lift twice as much. |
| `massPerBalloon` | 5000.0 | all | How many kg of ship one balloon can hold up. A ship needs her mass divided by this many balloons just to hover, and more to climb. |
| `balloonLiftMultiplier` | 1.0 | all | Multiplies the lift of every balloon. 1 is normal, and 0 means balloons lift nothing. Floaters are not affected. |
| `balloonsPerBoostStep` | 10 | all | Balloon boost: every this many balloons on board make one step, and each step makes all of the ship's balloons lift a bit more. It only matters once balloonBoostPerStep is above 0. 0 here also turns the boost off. <br>Ships welded into an armada count their balloons together. |
| `balloonBoostPerStep` | 0.0 | all | Balloon boost: the extra lift each step gives, as a share of what the balloons lift (0.05 = 5%). The default 0 means no boost. At 0.05, 100 balloons lift 50% more. <br>The Auto-Shipwright and /vs get-ship-weight count it in. If maxBalloonsPerEngine is on, the engine limit then scales the boosted lift. |
| `waterAltitudeHoldMinOverlap` | 0.05 | all | How much of a hull (0 to 1) must be below sea level before a ship with balloons counts as on the water and handles as a boat. She stays a boat until her hull is fully clear of the water. Water under the keel in rivers and lakes always counts. <br>On 1.20.1 this only applies to hybrids (ships with both floaters and balloons). On 1.21.x it also applies to ships with balloons only. |
| `popSideBalloonChance` | 0.3 | all | When a projectile pops a balloon, the chance (0 to 1) that each touching balloon of the same colour pops too. 0 pops only the balloon that was hit, and 1 pops every touching balloon of that colour. <br>Only the six balloons sharing a face with the hit one can pop, and it does not spread further. Popped balloons drop nothing. |

#### Submarines

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `submarineNeutralBuoyancy` | 0.0 | 1.21.11, 1.21.1 | Natural water lift a submarine gets while dived (0 = none, 1 = full). At 0, the depth hold alone keeps her at depth. Raise it toward 1 if subs should drift up when you let go of the helm. <br>Only ships assembled with the helm's Submarine box ticked, and sealed so they hold air, can dive. |
| `submarineSurfaceShare` | 0.25 | 1.21.11, 1.21.1 | How much of a submarine's height must be above water before she handles as a boat again (0 to 1). The default lets a periscope or a low tower stick out while she still holds her depth. At 0, she becomes a boat the moment her top breaks the surface. <br>Her whole height counts, tower included, so raise it for a tall conning tower. |
| `submarineWaveShare` | 0.25 | 1.21.11, 1.21.1 | How much of the ocean swell a dived submarine feels when she is just under the surface (0 to 1). It fades the deeper she goes (see submarineWaveFadeDepth). <br>The swell is VS2's ocean wave bob. A surfaced sub bobs like any boat. |
| `submarineWaveFadeDepth` | 4.0 | 1.21.11, 1.21.1 | How deep, in blocks, a dived sub's top must be for the swell she feels to drop to about a third. At the defaults she feels 25% of it just under the surface, 9% at 4 blocks and about 1% at 12. 0 means no fade. |

#### Cruise control

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `turnCancelHold` | 4.0 | all | Seconds you must hold the opposite turn key (A/D) to cancel a locked cruise turn. The rest of cruise keeps running, and shorter presses only adjust the turn. <br>Cruise itself stays on until you switch it off with C or the helm's Cruise Control. A file still on the old default of 3.0 is moved to 4.0 when it loads. |
| `horizontalCancelHold` | 4.0 | all | Seconds you must hold the opposite forward or back key (W/S) to cancel the locked cruise speed. Turning and climbing keep running, and short taps only nudge the speed. <br>A file still on the old default of 3.0 is moved to 4.0 when it loads. |
| `verticalCancelHold` | 4.0 | all | Seconds you must hold the opposite climb or dive key (Space/V) to cancel a locked cruise climb or dive. It also sets how long you hold the opposite sway key to cancel a cruise sway. <br>A file still on the old default of 3.0 is moved to 4.0 when it loads. |
| `enableTurnCruise` | true | all | At true, cruise can hold a turn. Hold A or D as you switch cruise on, or set the helm's Yaw row, and the ship keeps circling hands-off at the rate she was turning when you let go. A tap gives a wide circle and a longer hold a tight one. At false, cruise never holds a turn and A/D only steer while held. <br>While a turn is held, tapping A or D adjusts the circle, and steering the other way widens or straightens it. Holding the other way for turnCancelHold seconds drops the held turn. |

#### Sway

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `swayGateSpeed` | 0.5 | all | Speed ahead or astern, in m/s, under which a boat can start to sway (slide sideways without turning). Above it the sway keys do nothing, though a sway already going keeps going as she picks up speed. 0 means boats never sway. <br>*Range:* 0 to the boat top speed cap (serverBoat.topSpeedCap, 25 by default) <br>Each ship can set her own value as 'Sway below' in the helm's Sway Handling pop-up (Boats &amp; Ships tab). The sway keys are 'Sway to port (at a helm)' and 'Sway to starboard (at a helm)', the left and right arrow keys by default. Drop and Inventory (Q and E by default) also sway her at a helm. |
| `swayMaxSpeed` | 2.0 | all | How fast a boat slides sideways when swaying, in m/s. <br>*Range:* 0 to 5 <br>Each ship can set her own as 'Top sway speed' in the helm's Sway Handling pop-up. |
| `swayTurnReduction` | 80.0 | all | Percent of her turning a boat gives up while swaying, for fine positioning. 0 keeps all her turning, and 100 stops her turning while she sways. <br>*Range:* 0 to 100 <br>Each ship can set her own as 'Turn reduction' in the helm's Sway Handling pop-up. |
| `swaySpeedReduction` | 80.0 | all | Percent of her speed ahead and astern a boat gives up while swaying, so the throttle can ease her into a berth. 0 keeps full speed, and 100 leaves only the sideways slide. <br>*Range:* 0 to 100 <br>Each ship can set her own as 'Speed reduction' in the helm's Sway Handling pop-up. |

#### Dynamic handling

Used by ships whose helm is set to Dynamic, and by every pirate ship while pirateDynamicHandling is on. A ship's heft runs from 0 (handles exactly as her category's defaults) to 1 (massive). It is the larger of her mass reading and her block reading, each on a log scale between the small and massive values, then nudged by her lift. Each Massive setting is what that part of her handling is multiplied by at heft 1, and a ship in between gets a share of it. Dynamic changes turning and how quickly she gets up to speed, brakes and coasts. Her top speed and her climb and dive stay as they are.

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `dynamicSmallMassKg` | 500000 | all (0.1.4) | Mass in kg at or under which her mass adds no heft. |
| `dynamicMassiveMassKg` | 15000000 | all (0.1.4) | Mass in kg at or over which a ship counts as massive. |
| `dynamicSmallBlocks` | 1000 | all (0.1.4) | Block count at or under which her size adds no heft. |
| `dynamicMassiveBlocks` | 30000 | all (0.1.4) | Block count at or over which a ship counts as massive. |
| `dynamicMassiveTurnTop` | 0.25 | all (0.1.4) | A massive ship's top turn speed, as a multiple of her category's. 0.25 is a quarter as fast. |
| `dynamicMassiveTurnRamp` | 4.0 | all (0.1.4) | How long a massive ship's turn takes to wind up and reach full speed, as a multiple of her category's. |
| `dynamicMassiveTurnCutoff` | 2.0 | all (0.1.4) | How long a massive ship keeps swinging after the turn key is let go, as a multiple of her category's. |
| `dynamicMassiveSpeedRamp` | 5.0 | all (0.1.4) | How long a massive ship takes to get up to speed, as a multiple of her category's. |
| `dynamicMassiveBrake` | 3.0 | all (0.1.4) | How long a massive ship takes to brake, as a multiple of her category's. |
| `dynamicMassiveCoast` | 2.5 | all (0.1.4) | How long a massive ship coasts once let go, as a multiple of her category's. |
| `dynamicLiftInfluence` | 0.15 | all (0.1.4) | How much spare or missing floater and balloon lift changes a ship's heft. From heft 0.15 up, at 0.15, a hull with double the lift she needs (or more) handles 0.15 heft lighter, and one with almost none 0.15 heavier. Below that the nudge fades with her heft, so a ship just past heft 0 changes by next to nothing. A hull with no floaters (and, in the air, no balloons) is not nudged. <br>*Range:* 0 to 1 |
| `dynamicEngineInfluence` | 0.5 | all (0.1.4) | How much spare or missing engine power changes how quickly a ship gets up to speed, more so the heavier she is: a ship at heft 0 is unaffected and a massive one feels it fully. A ship with no engines is unaffected. 0 turns it off. <br>*Range:* 0 to 2 |
| `pirateDynamicHandling` | true | all (0.1.4) | Whether pirate ships always use Dynamic handling, so a big raider turns and gets under way slowly and a small ship can get away from her. |

#### Running aground

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `landSpeedLight` | 3.0 | all | Speed in m/s that a light water ship crawls at when run aground, with or without engines. This applies at landMassLight and under. Heavier ships crawl slower, down to landSpeedHeavy. <br>A water ship is one with floaters that her balloons, if she has any, are not carrying. A ship with Flight Off ticked counts too. She counts as aground after half a second out of the water with her keel on the ground. Ground friction takes a little off, about 0.25 m/s on grass. |
| `landSpeedHeavy` | 1.3 | all | Speed in m/s that a heavy water ship crawls at when run aground, at landMassHeavy and over. Between the two masses, every tenfold increase in weight takes off the same amount of speed. <br>With ground friction, the default leaves the heaviest hulls at about 1 m/s. |
| `landMassLight` | 50000 | all | Mass in kg at and under which a grounded water ship crawls at landSpeedLight. The default is 50 t, about a raft. <br>*Range:* at least 1 |
| `landMassHeavy` | 5000000 | all | Mass in kg at and over which a grounded water ship crawls at landSpeedHeavy. The default is 5,000 t. <br>*Range:* at least landMassLight |
| `landTurnFactor` | 0.5 | all | How fast a grounded water ship turns: her ends swing at this share of her land speed, never faster than she turns afloat. Raising it turns heavy hulls faster. 0 gives her normal afloat turning, which ground friction mostly stops. <br>*Range:* 0 or more <br>At the default, hulls under about 750 t already turn at their afloat rate. |

#### Lowering in water

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `waterSinkDepthShare` | 0.5 | all | How deep holding V on the water can lower a hull, as a share of her freeboard (the height from her keel to where water would come aboard). Letting go of V floats her back up. 0 turns this off. <br>Works on boats, hybrids that have stopped flying on the water, and ships with Flight Off ticked. A submarine dives on V instead. It never goes deeper than waterSinkDeckGuard allows. |
| `waterSinkDeckGuard` | 0.5 | all | Blocks of freeboard that V on the water always leaves above the waterline, so the deck never floods. At the default, a raft one block thick goes at most half a block under. |
| `waterSinkSpeed` | 0.75 | all | How fast V on the water lowers a hull near the surface, in blocks per second. She slows as she nears her limit. Lower it for a gentler sink. <br>*Range:* 0 to 0.75 (higher values count as 0.75) |
| `waterSinkNeedsBalloons` | false | all | At true, V on the water only lowers ships with a balloon (a hybrid that has stopped flying on the water, or a ship with Flight Off ticked). At false, it lowers every hull that is afloat and not flying. |

#### Assembly

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `diagonals` | true | all | At true, assembling at the helm also picks up blocks that only touch the ship at an edge or corner. At false, only blocks sharing a full face join the ship. |
| `ballastWeight` | 10000.0 | all | Sets how heavy a ballast block is, in kg. The stronger its redstone signal, the lighter it gets, down to ballastNoWeight at full power (15). Even with no signal it sits one sixteenth of the way toward ballastNoWeight, so it weighs 9,437.5 kg at the defaults, not 10,000. |
| `ballastNoWeight` | 1000.0 | all | Mass in kg of a ballast block at full redstone power (15). Lower signal strengths weigh somewhere between this and ballastWeight. |
| `allowDisassembly` | true | all | At false, ships cannot be turned back into blocks with the helm's Disassemble button. <br>The server enforces its own value. Whether the button looks greyed out follows each player's own config file. |
| `maxShipBlocks` | 50000 | all | The most blocks a single ship may have. Assembling anything bigger fails with a message. 0 means no limit. <br>It is only checked when you assemble. Blocks built onto a ship afterwards are not limited. |
| `blockBlacklist` | ["minecraft:water", "minecraft:lava", "minecraft:fire", "minecraft:bedrock"] | all | Block ids that never become part of a ship when you assemble, on top of the vs_eureka:assemble_blacklist block tag. Nothing overrides an entry here. <br>Loose fluid blocks never assemble anyway. Waterlogged blocks still come aboard, dry. A datapack can add blocks to the tag instead. |
| `terrainPocketMaxBlocks` | 4096 | all | The largest connected patch of natural blocks (stone, dirt, sand, ice, plants) that still assembles as part of a ship. Smaller patches count as your build and sail with it, while bigger ones count as the landscape and stay behind. 0 means natural blocks never assemble. <br>The trade-off works both ways: a small natural islet touching the hull may get taken, and a deck touching the shore may be left behind. Which blocks count as natural comes from the vs_eureka:assemble_terrain block tag. |

#### Auto-Shipwright

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `assemblerFloaterDraftShare` | 0.5 | 1.21.11, 1.21.1 (0.1.4) | How far up her freeboard (the height above her keel where water would come aboard) the Auto-Shipwright sets a ship's waterline. 0.5, halfway, matches the hand-tuned pirate ships with their hull air showing. Her own blocks' lift is counted first, and floaters only make up what they fall short of, so a light wooden hull takes few or none (always at least one). Higher sits her deeper on fewer floaters. Hull air keeps the hold dry either way. <br>*Range:* 0.05 to 1 |
| `assemblerFloaterMargin` | 0.1 | 1.21.11, 1.21.1 (0.1.4) | How much more lift than her waterline strictly needs the floater fill adds, as a share of what her floaters must add (0.1 = 10% more). The helm's + % box adds its own share on top, for one assembly. |
| `assemblerBalloonAscendRate` | 2.0 | all | Climb speed in m/s that the Auto-Shipwright fits balloons for. Raising it fits more balloons for a faster climb, and 0 fits just enough to hover. <br>*Range:* negative values count as 0 <br>/vs get-ship-weight uses the same target. Turn the Auto-Shipwright on in the helm menu, or with /vs auto-shipwright &lt;floater\|balloon\|balloon-replace-all&gt; &lt;true\|false&gt;. |
| `assemblerFloaterReplaceWhitelist` | Every vanilla plank (oak through pale oak), then every log, wood, stripped log and stripped wood, crimson and warped stems and hyphae, and bamboo blocks | all | Blocks the Auto-Shipwright may turn into floaters, filling from the keel up. Within each layer, blocks earlier in the list are used first. Add modded wood ids to make them usable. <br>Slabs are left out on purpose, because a double slab is not a plank. It only swaps existing hull blocks and never adds new ones. Survival players need the floaters in their inventory, while creative is free. From 0.1.4 survival players get the swapped-out blocks back. |
| `assemblerBalloonReplaceWhitelist` | All 16 wool colours, then all 16 concrete colours | all | Blocks the Auto-Shipwright may turn into balloons, filling from the top down. Within each layer, blocks earlier in the list are used first. Add block ids to widen what balloons can be made from. <br>Balloon-replace-all mode converts every listed block in the hull instead of a sized amount. Each balloon takes the colour named in the block it replaces (red wool gives a red balloon), and blocks with no colour in their name give plain balloons. Survival players need balloons of each of those colours in their inventory, while creative is free. |

#### Route recording

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pathSampleSpacing` | 2.0 | all | How far a ship travels, in blocks, between recorded route points. Corners are always recorded. Lower gives finer detail but bigger saves. <br>Record a route from the Routes wheel (Sneak + R), or start and cancel one with Ctrl + Sneak + R. |
| `pathMaxPoints` | 8192 | all | The most points a route recording may hold. Going past it cancels the recording, which at the default spacing is about 16 km of route. |
| `pathMinLoopLength` | 48.0 | all | The shortest route, in blocks, that a recording needs before its loop can close, so it doesn't snap shut as you set off. Big ships get a longer minimum automatically. |
| `pathSnapRadius` | 2.0 | all | Radius in blocks of the glowing sphere at a route's start, for the smallest ships. The loop closes when the ship's own sphere touches it, so bigger is easier to close but less exact. <br>Scaled up for bigger ships by pathMarkerScaleStep. |
| `pathMarkerScaleStep` | 0.5 | all | How much bigger the route's start spheres get for every 5 blocks of ship size, so big ships can still close a loop. At 0.5, a 10-block hull gets spheres 1.5 times as big. 0 keeps them one size. |
| `pathRecordTiming` | true | all | At true, routes also record how fast the ship went and where she stopped, so Playback Route can replay them as flown. Follow Route doesn't need this. <br>Routes recorded with this off cannot use Playback Route. |
| `pathTimeEpsilon` | 0.15 | all | How much the recorded timing may be simplified, in seconds. Lower is more faithful but makes bigger saves. |
| `pathDwellSpeed` | 0.4 | all | Speed in m/s under which a recording ship counts as stopped rather than just slow. Rising straight up counts as moving. |
| `pathDwellMinSeconds` | 1.5 | all | How many seconds a recording ship must sit still before the stop is saved as a pause that Playback Route will repeat. Shorter stops are ignored. |
| `pathDwellMaxSeconds` | 300.0 | all | The longest pause a recording can save, in seconds. Longer waits are cut down to this. |
| `pathSeamBlend` | 16.0 | all | How many blocks at the end of a route are reshaped to curve smoothly into the start, so a looping ship gets no steering kick each lap. About a chunk works well. <br>This and the smoothing settings below apply when a recording is saved, not to routes already saved. |
| `pathSmoothWindow` | 8.0 | all | Smoothing width in blocks for a newly recorded route. Wobbles shorter than about twice this are erased. Raise it if your steering corrections still show, and lower it if real curves get rounded off. |
| `pathSmoothIterations` | 3 | all | How many smoothing passes a new route gets. More passes smooth deeper without widening the window. |
| `pathSmoothJagThreshold` | 6.0 | all | How jagged a stretch of route must be, in average degrees of turn per point, to be fully smoothed. Calmer stretches are smoothed less and dead-straight ones not at all. Lower values smooth more of the route. |
| `pathMaxSmoothDeviation` | 2.5 | all | The furthest, in blocks, that smoothing may move any point from where it was recorded. This stops a smoothed corner from cutting through terrain you steered around. |

#### Route playback

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pathEngageRange` | 32.0 | all | How close, in blocks, a ship must be to a route to start Follow Route or Playback Route on it. Follow Route also lets go of a ship that stays further off the line than this for a second. <br>Both are on the Routes wheel (Sneak + R). |
| `pathLookaheadSeconds` | 1.5 | all | How many seconds of travel ahead Follow Route aims. Higher gives smoother, wider corners, while lower tracks the line tighter but twitchier. |
| `pathLookaheadMin` | 8.0 | all | Shortest aim-ahead distance in blocks for Follow Route, used at low speed. <br>*Range:* must not be larger than pathLookaheadMax <br>Nothing checks this. If it is set above pathLookaheadMax, Follow Route breaks and can crash the server, so keep the two in order. |
| `pathLookaheadMax` | 40.0 | all | Longest aim-ahead distance in blocks for Follow Route, used at high speed. <br>*Range:* must not be smaller than pathLookaheadMin <br>Nothing checks this. If it is set below pathLookaheadMin, Follow Route breaks and can crash the server, so keep the two in order. |
| `pathTurnGain` | 1.2 | all | How hard Follow Route steers back toward the line. Higher corrects harder, but too high makes the ship weave. |
| `pathVerticalGain` | 0.5 | all | How hard Follow Route corrects height errors, in m/s of climb or dive per block the ship is above or below the route. Most of a climb comes from the route's own slope, so this can stay small. |
| `pathVerticalLookahead` | 4.0 | all | How far ahead, in blocks, Follow Route reads the route's height. Raise it if the ship pitches into dips too abruptly. |

#### Routes

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pathVerticalDeadband` | 0.15 | all | Follow Route: climb or dive speeds smaller than this (in m/s) count as zero, so the ship holds its height instead of bobbing on tiny corrections. Raise it if a ship on a route keeps twitching up and down. <br>On 1.21.11 and 1.21.1 this also keeps a submarine's depth hold from slipping while it flies a route. |
| `pathVerticalSlowdown` | true | all | Follow Route: the ship slows down before a climb or dive steeper than it can manage, so it follows the slope instead of sailing over it. Turn off to keep full speed and let it skim over dips. <br>It only ever lowers your speed, never raises it. |
| `pathOffsetDecay` | 0.0 | all | Does nothing since 0.1.3. It is kept only so older config files still load. |
| `pathCornerSlowdown` | true | all | Follow Route: the ship slows into corners too tight for its current speed, so it stays on the line instead of swinging wide. It only ever slows you down, your own speed setting is still the top limit. |
| `pathCornerSpeedMargin` | 0.8 | all | Follow Route: how close to the ship's real turning and climbing limits the corner and slope slowdowns let it go, as a fraction. 1.0 runs right at the limit, lower values slow down more and hug the line tighter. <br>Used by both pathCornerSlowdown and pathVerticalSlowdown. |
| `pathCornerMinSpeed` | 2.0 | all | Follow Route: the slowest speed, in m/s, the corner and slope slowdowns will drop a ship to, so a hairpin slows it rather than stopping it dead. |
| `pathReplaySpeedScale` | 1.0 | all | Playback Route: plays a recording faster or slower than it was flown, without re-recording. 1.0 is as recorded, 2.0 is twice as fast and 0.5 is half speed, while recorded stops still last as long as they did. <br>*Range:* 0.05 to 10 (clamped) <br>A ship never replays faster than its own speed and climb limits allow. If a stretch is too fast for it, the whole replay slows down there instead of leaving the line. |
| `pathReplayJoinSeconds` | 3.0 | all | Playback Route: seconds the ship takes to ease from where it is onto the recorded line when a replay starts. Lower joins faster but more abruptly. <br>*Range:* at least one tick (0.05 s) |
| `pathServoPosGain` | 2.0 | all | Playback Route: how strongly the ship pulls back when it drifts off the recorded line (per second). Higher tracks tighter but reacts harder when the ship gets bumped. <br>Fine tuning for replays. Most players never need to touch the pathServo options. |
| `pathServoVelGain` | 12.0 | all | Playback Route: how quickly the ship matches the recorded speed (per second). This is what makes a replay copy the recording closely, lower values make it softer and laggier. |
| `pathServoMaxSpeed` | 60.0 | all | Playback Route: the top speed, in m/s, a replay will ever ask for, even when the ship has been pushed far off its line. |
| `pathServoMaxAccel` | 40.0 | all | Playback Route: the hardest a replay will accelerate the ship, in m/s per second, so a collision cannot fling it back toward the line. |
| `pathServoRotGain` | 3.0 | all | Playback Route: how strongly a wrong heading or tilt is turned into turning (per second). Higher snaps back to the recorded heading faster. |
| `pathServoOmegaGain` | 12.0 | all | Playback Route: how quickly the ship reaches the turn rate it wants (per second). Higher feels stiffer, lower feels softer. |
| `pathServoMaxOmega` | 1.5 | all | Playback Route: the fastest turn rate a replay will ask for, in radians per second. 1.5 is about 86 degrees a second. |
| `pathServoMaxAlpha` | 8.0 | all | Playback Route: how sharply a replay may start or stop a turn, in radians per second squared. Lower makes turns ease in and out more gently. |
| `pathReplayMaxError` | 8.0 | all | Playback Route: how far off its line, in blocks, a ship can be before it counts as blocked, for example by terrain or a build that was not there when the route was recorded. <br>It counts as blocked when the ship is this far off and not making progress, or five times this far off no matter what. |
| `pathReplayBlockedSeconds` | 4.0 | all | Playback Route: seconds a ship must stay blocked before it gives up, stops where it is and tells you the route is blocked. <br>The on-screen message says how far off the line the ship was. |
| `pathManualCancelHold` | 0.6 | all | Playback Route: seconds you must hold a helm key (turn, forward or back, climb or dive, sway or halt) to take the wheel back and end the replay. Shorter presses do not end it. 0 = a held key never ends a replay. <br>Follow Route ignores this. There you can steer off the line freely and the route pulls the ship back when you let go, and it only lets go if the ship stays more than pathEngageRange off the line. |
| `pathResumeOnLoad` | true | all | A ship on a route keeps following it after a world reload, or after it unloads and loads back in. Turning this off does not stop the ship, it keeps its cruise speed but stops steering along the route. |

#### Ship following

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `followTargetRange` | 80.0 | all | How far, in blocks, Sneak+F can pick out a ship to follow, for the smallest ships. Bigger ships reach further (see followTargetRangeStep), and terrain or other hulls in the way block the aim. <br>Sneak+F is the 'Follow the ship you're looking at' key. A chase started beyond followBreakRange keeps going as long as it is still closing in (see followBreakSlack). |
| `followTargetRangeStep` | 40.0 | all | Extra Sneak+F reach, in blocks, for every 5 blocks of size of your own ship (size is the average of its length and width). At the defaults a 5-block raft reaches 80, a 20-block hull 200 and a 40-block ship 360. |
| `followTargetRangeMax` | 520.0 | all | The furthest Sneak+F will ever reach, in blocks, however big your ship is. <br>*Range:* never below followTargetRange <br>At the defaults, ships 56 blocks or more in size (length and width averaged) all reach this far. |
| `followGapBase` | 4.0 | all | The smallest gap of clear water, in blocks, kept hull to hull when following alongside. Bigger ships add more on top (see followGapStep), and the gap kept when following behind starts from this too. |
| `followGapStep` | 5.0 | all | How many blocks of ship size add one more block of gap alongside, using the average size of the two ships. At the defaults a pair averaging 40 blocks keeps 12 blocks apart. 0 = always use followGapBase. |
| `followGapMax` | 12.0 | all | The widest gap, in blocks, a follower ever keeps alongside its leader, however big the ships are. <br>*Range:* never below followGapBase |
| `followBreakRange` | 180.0 | all | How far, in blocks, a follower can fall from its station before it gives up and coasts to a stop. This is what ends a follow when the leader is simply faster. <br>Measured from the follower's spot beside or behind the leader, not from the leader's centre. It has to stay that far out for followBreakGrace seconds, and the timer does not run while you are holding a helm key. Config files still on the old 160 or 200 are moved to 180 automatically. |
| `followBreakDepth` | 100.0 | all | How far below the leader, in blocks, a follower can be before the follow is called off. A follower can dive freely within this. <br>It has to stay past the limit for followBreakGrace seconds. Config files still on the old 120 are moved to 100 automatically. Submarines (1.21.11 and 1.21.1) can follow a surface ship while diving within this depth. |
| `followBreakHeight` | 160.0 | all | How far above the leader, in blocks, a follower can be before the follow is called off. An airship can climb freely within this while following. <br>It has to stay past the limit for followBreakGrace seconds. Config files still on the old 280 are moved to 160 automatically. |
| `followManualBreakHold` | 4.0 | all | Seconds you must hold turn, forward or reverse, sway or halt to take your ship off a follow. Shorter presses still steer and the follow takes over again. 0 = holding a key never ends a follow. <br>Space and V (climb and dive) never end a follow, so subs and airships can change height freely while following. |
| `followBreakGrace` | 4.0 | all | Seconds a follower must stay out of range without a break before the follow is called off. It stops a hard turn by the leader from ending the follow. 0 = break off the moment it is out of range. <br>Applies to the distance limit and to the above and below limits. The timer resets as soon as the follower is back in range. |
| `followBreakSlack` | 20.0 | all | For a chase that starts further away than followBreakRange, how many blocks the follower may lose from its closest approach before it counts as falling behind. While it keeps closing in, the long chase goes on. <br>It works the same way for a follow that starts too far above or below the leader (see followBreakDepth and followBreakHeight). |
| `followLookahead` | 30.0 | all | How far ahead, in blocks, a follower aims when steering sideways onto its station. Higher gives a lazier, straighter join, lower cuts in more sharply. |
| `followTurnGain` | 0.8 | all | How hard a follower turns to fix its heading, as turn rate per radian of heading error. Higher corrects faster but can overshoot and weave. |
| `followTurnDamping` | 0.6 | all | How much a follower holds back its own turning so it does not overshoot. Raise it if a follower weaves side to side, lower it if it is slow to answer. <br>Higher values also soften steady turns a little. |
| `followClosingGain` | 0.2 | all | Extra speed, in m/s, a follower asks for per block it is behind or ahead of its station. Lower gives a more patient approach, higher closes the gap faster. |
| `followClosingSpeed` | 6.0 | all | The most, in m/s, a follower will go faster than its leader while catching up. It can still chase a fast leader, this only limits how hard it rushes in. |
| `followReverseSpeed` | 2.0 | all | How much slower than its leader, in m/s, a follower may go when it has overshot its station. Next to a stopped leader that means backing up at this speed. It is also how much slower than the leader it drops back when changing sides (at least 1.0 there). |
| `followMatchKeel` | true | all | Line up the bottoms of the two hulls instead of their centres, so a deep ship next to a shallow one does not sit half under water. Turn off to match centre heights instead. <br>Used when a boat follows, and when an airship or submarine follows its own kind. An airship or submarine following a different kind of ship holds its own height, so this does nothing there. |
| `followVerticalGain` | 0.5 | all | Climb or dive speed, in m/s, a follower asks for per block it is off the height it is aiming for. Higher reaches that height faster. <br>A boat aims for the leader's level. An airship or submarine following its own kind starts at the leader's height and keeps any height gap you set with Space or V. One following a different kind of ship holds its own height. |
| `followVerticalDeadband` | 1.5 | all | Height differences smaller than this, in blocks, between a follower and the height it is aiming for are ignored, so it is not always chasing tiny changes. <br>On 1.21.11 and 1.21.1 this also keeps a following submarine's depth hold steady. |
| `followAcceleration` | 5.0 | all | How fast a follower may speed up, in m/s per second, so it spools up instead of jumping straight to the leader's speed. Slowing down is never limited. 0 or a very large value = instant speed. |
| `followCircleBelow` | 2.0 | all | Leader speed, in m/s, below which it counts as stopped for circling. A ship given the Circling order trails behind a moving leader and starts circling once the leader stays below this. <br>Pirate ships chasing you start their laps once they have caught up and you are below this speed. Two ships following each other always circle. |
| `followCircleSpeed` | 4.0 | all | How fast, in m/s, a ship circles a stopped leader, or a partner that is following it back. <br>Also the lap speed of a pirate circling you. |
| `followCircleGap` | 0.0 | all | Extra clear water, in blocks, kept while circling, on top of both ships' sizes. It can be negative to tighten the circle, but ships will never circle through each other. |
| `followCircleMaxDiameter` | 140.0 | all | The widest a circle can get, in blocks across, which keeps big ships orbiting inside cannon range. 0 = no limit. <br>The ships' own sizes still set the smallest circle, so a limit tighter than that is ignored. |
| `followSideFlipMargin` | 0.5 | all | How far onto the leader's other side a Circling follower must drift before it switches to that side, as a fraction of its distance out from the leader. Raise it to make sides stickier. <br>Only the Circling order picks its side this way. Port, Starboard and Behind always keep the station you chose. |
| `followTrailGapStep` | 2.5 | all | How many blocks of ship size add one more block of gap when following behind, using the average size of the two ships. At the defaults two 5-block rafts trail 6 blocks apart and two 40-block ships 20. 0 = always use followGapBase. <br>Also used by a Circling order trailing a moving leader, and by a ship crossing behind the leader to change sides. |
| `followTrailGapMax` | 32.0 | all | The most clear water, in blocks, a follower ever leaves behind its leader, hull to hull. At the defaults it is reached by pairs averaging about 70 blocks in size. <br>*Range:* never below followGapBase |
| `followSwapVeer` | 3.0 | all | How many blocks a ship swings out to the side as it drops back to change sides behind the leader. 0 = drop straight back along its own line. <br>*Range:* 0 or more (negative acts as 0) <br>A follower never cuts across the leader's hull when switching sides, it always goes round astern. |
| `followStopSeconds` | 2.0 | all | Seconds the leader must stay below followCircleBelow before a ship with the Circling order starts circling. Until then it trails astern. <br>The leader counts as moving again once it holds 0.5 m/s above followCircleBelow for a second. |

#### Crew

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `crewmanHelmPoiTickets` | 64 | all | How many villager crewmen one ship helm can employ at once. Unlike a vanilla job block, a helm hires a whole crew. <br>Needs a full restart. Each helm keeps the number it had when it was first seen, so lowering this never fires existing crew. Jobless villagers notice a helm up to 48 blocks away, so a helm parked near a village can pull villagers away from their own jobs. |
| `crewmanHelmPoiRange` | 1 | all | How close, in blocks, a villager must get to a helm to count as at work. 1 matches every vanilla job block, raising it lets crew work from further down the deck. <br>Needs a full restart. |
| `shipwrightsBenchPoiTickets` | 2 | all | How many shipwright villagers one Shipwright's Bench can employ at once. The whole six-block desk counts as one job site. <br>Needs a full restart, and benches that already exist keep their old number. Jobless villagers notice a bench up to 48 blocks away, so one built near a village can pull villagers away from their own jobs. |
| `crewSlotsBase` | 4 | all | How many crew each player can command on any one ship before spending Hearts of the Sea. The limit is per ship, not shared between ships. <br>Raising it also applies to players who have never spent a heart. Players who have bought berths keep their saved count. |
| `crewSlotsMax` | 64 | all | The most crew berths any player can ever hold, so the biggest crew one ship can have. Each Heart of the Sea offered to a helm buys one more berth. <br>Right-click a helm with a Heart of the Sea to buy a berth. At the defaults (4 free, 64 max) a full crew costs 60 hearts. |
| `crewPassagePearls` | 1 | all | Ender pearls charged per crewman when you call a crew to a ship they were not already serving on. Calling a ship's own crew is always free. 0 = free crew swaps. <br>Paid from the ship's chests and barrels first, then from your own inventory. Free in Creative mode. |
| `villagersFollowEmeralds` | true | all (0.1.4) | Villagers follow a player holding an emerald, the way cows follow wheat. An emerald in your main hand or off hand draws every villager within 10 blocks: they walk to about 2.5 blocks from you and stand looking at you while you hold it, following when you move. They go back to their day when you put it away, leave, change dimension or get more than 16 blocks ahead. <br>Your hired crewmen follow too, on a ship or ashore, which is an easy way to lead one somewhere. Babies and nitwits follow, wandering traders do not. A villager who is seated (a stationed gunner or a passenger), asleep, trading, panicking or caught up in a raid is left alone, and so is a crewman answering a call or running to a fire, or a shipwright serving a captain. With two players holding emeralds, a villager follows the nearer one. Off: villagers ignore emeralds. |

#### Cannons

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `cannonShotSpeed1x` | 3.5 | all | 1x charge (1 gunpowder): how fast a cannonball leaves the gun, in blocks per tick. Higher shoots further and flatter. <br>Change it live with /armada cannons speed 1x &lt;value&gt; (operators only). /armada cannons speed all &lt;value&gt; sets all three charges at once. |
| `cannonShotGravity1x` | 0.025 | all | 1x charge: how fast the shot falls, in blocks per tick squared. Raise it for a high lobbing arc, lower it for a straighter shot. <br>Change it live with /armada cannons gravity 1x &lt;value&gt;. |
| `cannonShotDrag1x` | 0.97 | all | 1x charge: the fraction of its speed a shot keeps each tick. Lower values slow the ball in flight and shorten the range, 1.0 means no air drag. <br>Change it live with /armada cannons drag 1x &lt;value&gt;. |
| `cannonReloadSeconds1x` | 2.0 | all | 1x charge: seconds each cannon takes to reload. This is per gun, so a ship's firepower comes mostly from how many guns it carries. <br>Change it live with /armada cannons reload 1x &lt;value&gt;. Never faster than one tick. |
| `cannonShotSpeed2x` | 5.0 | all | 2x charge (2 gunpowder): how fast a cannonball leaves the gun, in blocks per tick. Higher shoots further and flatter. <br>Change it live with /armada cannons speed 2x &lt;value&gt;. |
| `cannonShotGravity2x` | 0.05 | all | 2x charge: how fast the shot falls, in blocks per tick squared. Raise it for a higher arc, lower it for a straighter shot. <br>Change it live with /armada cannons gravity 2x &lt;value&gt;. |
| `cannonShotDrag2x` | 0.98 | all | 2x charge: the fraction of its speed a shot keeps each tick. Lower values slow the ball in flight and shorten the range, 1.0 means no air drag. <br>Change it live with /armada cannons drag 2x &lt;value&gt;. |
| `cannonReloadSeconds2x` | 4.0 | all | 2x charge: seconds each cannon takes to reload, per gun. <br>Change it live with /armada cannons reload 2x &lt;value&gt;. Never faster than one tick. |
| `cannonShotSpeed3x` | 6.5 | all | 3x charge (3 gunpowder): how fast a cannonball leaves the gun, in blocks per tick. Higher shoots further and flatter. <br>Change it live with /armada cannons speed 3x &lt;value&gt;. |
| `cannonShotGravity3x` | 0.075 | all | 3x charge: how fast the shot falls, in blocks per tick squared. Raise it for a higher arc, lower it for a straighter shot. <br>Change it live with /armada cannons gravity 3x &lt;value&gt;. |
| `cannonShotDrag3x` | 0.99 | all | 3x charge: the fraction of its speed a shot keeps each tick. Lower values slow the ball in flight and shorten the range, 1.0 means no air drag. <br>Change it live with /armada cannons drag 3x &lt;value&gt;. |
| `cannonReloadSeconds3x` | 6.0 | all | 3x charge: seconds each cannon takes to reload, per gun. <br>Change it live with /armada cannons reload 3x &lt;value&gt;. Never faster than one tick. |
| `cannonShotMaxFlightSeconds` | 24.0 | all | Seconds a cannonball can fly before it vanishes. Raise it for very long, slow lobs. Crews only aim shots of up to 10 seconds of flight, but guns you aim yourself can use the full time. <br>*Range:* at least one tick (0.05 s) <br>Change it live with /armada cannons max-flight-seconds &lt;value&gt;. |
| `cannonballChunkLoading` | true | all | Flying cannonballs keep the chunks along their path loaded, like ender pearls, so a long shot keeps flying and lands on time. Off saves that chunk loading, but a shot that leaves the loaded area freezes in the air until a player comes near. <br>Toggle it live with /armada cannons chunk-loading on or off (operators only). |
| `cannonballStackSize` | 64 | all | How many cannonballs stack in one inventory slot. Emerald cannonballs have their own setting, emeraldCannonballStackSize. The guns' own magazines still hold 64 per slot whatever this is. <br>*Range:* 1 to 99 (on 1.20.1 a slot still holds at most 64) <br>Needs a game restart. Each game reads it from its own config file at startup and the server does not send it, so players on a server should use the same value as the server. On 1.20.1 inventory slots stop at 64, so values above 64 act as 64 there. |

#### Ship Bottles

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipBottleReturnSeconds` | 30 | all (0.1.4) | How many seconds a thrown Ship Bottle has to get back to its thrower, counted from when it heads home. A thrown Splash Ship Bottle (0.1.4) comes home the same way, full or empty. When time runs out it appears in their inventory, wherever they are. While it is out, and its thrower is online, it keeps its own chunk loaded, like an ender pearl. If the thrower logs off it goes into their inventory, unless they leave dead or falling into the void, when it waits for their next login. It flies home while the thrower is in the same dimension and within 256 blocks. Otherwise it waits in the air, still counting, until they come back in range, the time runs out, or another player walks into its chunk, which sends it to the thrower at once. <br>*Range:* -1, 0, or 1 and up. Below -1 is corrected to -1. <br>0 sends it straight to the inventory. -1 never runs out: a bottle that has had to wait stays put until a player walks into that chunk, keeping the chunk loaded while its thrower is online. The thrower gets it back in flight and anyone else sends it to the thrower. At -1 it also waits when its thrower logs off, and wakes at their next login. Live: /armada bottles return-seconds |
| `shipBottleStackSize` | 16 | all | How many empty Ship Bottles fit in one inventory slot, and empty Splash Ship Bottles too (0.1.4). A filled bottle only stacks with bottles holding the same ship. <br>*Range:* 1 to 64 <br>Read when the game starts, so a change needs a restart. Each game reads its own config file, so keep the client and server values the same. |

#### Cannonball damage

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `cannonballCopperGuaranteed` | 1 | all | How many blocks a copper cannonball always destroys when it hits. The extra-chance rolls are added on top of this. <br>*Range:* 0 or more <br>Change it live with /armada cannonballs copper guaranteed &lt;blocks&gt; (operators only). /armada cannonballs on its own lists every metal's current numbers. |
| `cannonballCopperExtraChances` | "75,50,25" | all | Percent chances for a copper ball to destroy extra blocks. Each number is rolled on its own for one more block, so more numbers raise the top damage and bigger numbers make extra blocks more likely. <br>*Range:* Comma-separated percents. 100 or more is a sure extra block, entries that are not numbers are ignored. <br>The default gives 1 to 4 blocks, about 2.5 on average. Live: /armada cannonballs copper extra-chances 75,50,25 |
| `cannonballCopperIncendiary` | 2 | all | How many fires an incendiary copper round starts around the hit, after the hole is made. Fires go in empty spots beside the blocks still standing, so a timber hull catches far more easily than a stone one. <br>*Range:* 0 or more <br>Live: /armada cannonballs copper incendiary &lt;fires&gt; |
| `cannonballIronGuaranteed` | 2 | all | How many blocks an iron cannonball always destroys when it hits. The extra-chance rolls are added on top of this. <br>*Range:* 0 or more <br>Live: /armada cannonballs iron guaranteed &lt;blocks&gt; |
| `cannonballIronExtraChances` | "80,70,50" | all | Percent chances for an iron ball to destroy extra blocks, each rolled on its own for one more block. More numbers raise the top damage, bigger numbers make extra blocks more likely. <br>*Range:* Comma-separated percents. 100 or more is a sure extra block, entries that are not numbers are ignored. <br>The default gives 2 to 5 blocks, about 4 on average. Live: /armada cannonballs iron extra-chances 80,70,50 |
| `cannonballIronIncendiary` | 3 | all | How many fires an incendiary iron round starts around the hit, after the hole is made. <br>*Range:* 0 or more <br>Live: /armada cannonballs iron incendiary &lt;fires&gt; |
| `cannonballSteelGuaranteed` | 3 | all | How many blocks a steel cannonball always destroys when it hits. The extra-chance rolls are added on top of this. <br>*Range:* 0 or more <br>Live: /armada cannonballs steel guaranteed &lt;blocks&gt; |
| `cannonballSteelExtraChances` | "80,60,40,20" | all | Percent chances for a steel ball to destroy extra blocks, each rolled on its own for one more block. More numbers raise the top damage, bigger numbers make extra blocks more likely. <br>*Range:* Comma-separated percents. 100 or more is a sure extra block, entries that are not numbers are ignored. <br>The default gives 3 to 7 blocks, about 5 on average. Live: /armada cannonballs steel extra-chances 80,60,40,20 |
| `cannonballSteelIncendiary` | 4 | all | How many fires an incendiary steel round starts around the hit, after the hole is made. <br>*Range:* 0 or more <br>Live: /armada cannonballs steel incendiary &lt;fires&gt; |
| `cannonballGoldGuaranteed` | 2 | all | How many blocks a gold cannonball always destroys when it hits. Gold has a low floor and a long list of extra chances, so it swings between weak and huge hits. <br>*Range:* 0 or more <br>Live: /armada cannonballs gold guaranteed &lt;blocks&gt; |
| `cannonballGoldExtraChances` | "90,85,75,65,50,25,10" | all | Percent chances for a gold ball to destroy extra blocks, each rolled on its own for one more block. The long falling tail gives gold its rare, very high best hits. <br>*Range:* Comma-separated percents. 100 or more is a sure extra block, entries that are not numbers are ignored. <br>The default gives 2 to 9 blocks, about 6 on average. Live: /armada cannonballs gold extra-chances 90,85,75,65,50,25,10 |
| `cannonballGoldIncendiary` | 5 | all | How many fires an incendiary gold round starts around the hit, after the hole is made. <br>*Range:* 0 or more <br>Live: /armada cannonballs gold incendiary &lt;fires&gt; |
| `cannonballNetheriteGuaranteed` | 6 | all | How many blocks a netherite cannonball always destroys when it hits. The high floor is what makes netherite hurt on every shot. <br>*Range:* 0 or more <br>Live: /armada cannonballs netherite guaranteed &lt;blocks&gt; |
| `cannonballNetheriteExtraChances` | "80,70,60,40,20,10" | all | Percent chances for a netherite ball to destroy extra blocks, each rolled on its own for one more block. More numbers raise the top damage, bigger numbers make extra blocks more likely. <br>*Range:* Comma-separated percents. 100 or more is a sure extra block, entries that are not numbers are ignored. <br>The default gives 6 to 12 blocks, about 8.8 on average. Live: /armada cannonballs netherite extra-chances 80,70,60,40,20,10 |
| `cannonballNetheriteIncendiary` | 9 | all | How many fires an incendiary netherite round starts around the hit, after the hole is made. <br>*Range:* 0 or more <br>Live: /armada cannonballs netherite incendiary &lt;fires&gt; |
| `cannonExplosiveBonusGuaranteed` | 3 | all | Extra blocks every explosive round always destroys, on top of its metal's own guaranteed blocks. It is the same bonus for every metal. <br>*Range:* 0 or more <br>Live: /armada cannonballs explosive guaranteed &lt;blocks&gt; |
| `cannonExplosiveBonusChances` | "60,30" | all | Extra percent chances an explosive round rolls on top of its metal's own list, each for one more block. With the defaults an explosive round adds 3 to 5 blocks to the metal's damage. <br>*Range:* Comma-separated percents. 100 or more is a sure extra block, entries that are not numbers are ignored. <br>Live: /armada cannonballs explosive chances 60,30 |
| `cannonExplosiveBlastSphere` | true | all | On, an explosive round blows a round crater where it hits, sized by how many blocks it rolled. Off, it bores into the target like a solid shot instead. <br>Live: /armada cannonballs explosive sphere on\|off |
| `cannonExplosiveBlastRadius` | 0.0 | all | Forces every explosive crater to this radius in blocks, whatever the round rolled and whatever metal it was. 0 lets the damage roll pick the size. <br>*Range:* 0 or more, capped by cannonExplosiveMaxBlastRadius <br>Only used while cannonExplosiveBlastSphere is on. Live: /armada cannonballs explosive radius &lt;blocks&gt; |
| `cannonExplosiveMaxBlastRadius` | 24.0 | all | The biggest crater radius any explosive round may make, in blocks. It protects the server from lag spikes, and past about 12 blocks a single shell already causes a visible hitch. <br>*Range:* 0 or more <br>Live: /armada cannonballs explosive max-radius &lt;blocks&gt; |
| `cannonArmorPiercingStrikePercents` | "100,75,50,25" | all | How many times an armor-piercing round hits before it is spent, and how hard each later hit is. Each number is a percent of the first hit's damage, and every hit breaks at least one block. <br>*Range:* Comma-separated percents. The number of entries is the number of hits. <br>The default is four hits at full, 3/4, 1/2 and 1/4 strength. Live: /armada cannonballs armor-piercing strikes 100,75,50,25 |
| `emeraldCannonballStackSize` | 16 | all (0.1.5) | How many emerald cannonballs stack in one slot, and so how many one enchanting covers. <br>*Range:* 1 to 99 (1 to 64 on 1.20.1) <br>Needs a game restart, and players on a server should use the server's value. |
| `cannonEmeraldBonusGuaranteed` | 2 | all (0.1.5) | How many of the metal's extra-block chances an emerald round makes certain. Raises the lowest roll, never the highest. <br>Live: /armada cannonballs emerald guaranteed &lt;rungs&gt; |
| `emeraldCannonballMaxEnchantments` | 3 | all (0.1.5) | The most enchantments an enchanting table puts on one ball. <br>Live: /armada cannonballs emerald max-enchantments &lt;count&gt; |
| `cannonEnchantHomingStrength` | 100 | all (0.1.5) | Homing: how hard a round steers. 0 not at all, 100 always hits unless something is in the way. The turn grows with the square of it. <br>*Range:* 0 to 100 <br>Live: /armada cannonballs emerald homing-strength &lt;strength&gt; |
| `cannonEnchantHomingRange` | 256.0 | all (0.1.5) | Homing: how far a round looks for a ship, in blocks. <br>Live: /armada cannonballs emerald homing-range &lt;blocks&gt; |
| `cannonEnchantHomingHighAngle` | 30.0 | all (0.1.5) | Homing: aimed this many degrees up or more, a round goes over the top of the ship and drops straight down on her open deck. Lower, it goes for the hull. Over 90 turns the drop off. <br>Live: /armada cannonballs emerald homing-high-angle &lt;degrees&gt; |
| `cannonEnchantVelocitySpeedPercents` | "25,50,80,115,160" | all (0.1.5) | Velocity I to V: extra speed, in percent. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald velocity-speed |
| `cannonEnchantVelocityDropPercents` | "85,65,45,25,8" | all (0.1.5) | Velocity I to V: how much of the usual gravity and drag the round still feels, in percent. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald velocity-drop |
| `cannonEnchantVelocityRange` | 1024.0 | all (0.1.5) | Velocity: how far a round flies before it vanishes, in blocks. cannonShotMaxFlightSeconds still applies. <br>Live: /armada cannonballs emerald velocity-range &lt;blocks&gt; |
| `cannonEnchantIncendiaryBlocks` | "6,11,16" | all (0.1.5) | Incendiary I to III: how many blocks the hit sets alight. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald incendiary-blocks |
| `cannonEnchantIncendiarySpreadSeconds` | "10,20,30" | all (0.1.5) | Incendiary I to III: how long fire spreads on the ship it hit, in seconds. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald incendiary-spread |
| `cannonEnchantStormStrikes` | "6,10,14" | all (0.1.5) | Storm Caller I to III: how many lightning bolts strike the ship. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald storm-strikes |
| `cannonEnchantStormFires` | 3 | all (0.1.5) | Storm Caller: the most blocks one bolt sets alight. Each sets 1 to this many. <br>Live: /armada cannonballs emerald storm-fires &lt;count&gt; |
| `cannonEnchantStormDamage` | 5.0 | all (0.1.5) | Storm Caller: what one bolt does to every player and mob within about 3 blocks, in points of damage (2 to a heart). 0 for none. <br>Live: /armada cannonballs emerald storm-damage &lt;points&gt; |
| `cannonEnchantFreezeSeconds` | 20.0 | all (0.1.5) | Freeze: the longest a ship is held in the ice, in seconds. 0 turns Freeze off. <br>Live: /armada cannonballs emerald freeze-seconds &lt;seconds&gt; |
| `cannonEnchantBreachBonusBlocks` | 1 | all (0.1.5) | Breach: how many more blocks its explosion is worth than an explosive round's of the same metal. <br>Live: /armada cannonballs emerald breach-bonus &lt;blocks&gt; |
| `cannonEnchantBombRadius` | "0.75,1.5,2.25" | all (0.1.5) | Bomb I to III: how much wider than an explosive round's the explosion is, in blocks of radius. cannonExplosiveMaxBlastRadius still caps it. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald bomb-radius |
| `cannonEnchantBoardingDamage` | 5.0 | all (0.1.5) | Boarding: what the trip costs whoever fired the gun, in points of damage (2 to a heart). It never kills a mob. <br>Live: /armada cannonballs emerald boarding-damage &lt;points&gt; |
| `cannonEnchantBoardingShieldSeconds` | 0.6 | all (0.1.5) | Boarding: how long nothing can hurt them after they arrive, in seconds. <br>Live: /armada cannonballs emerald boarding-shield &lt;seconds&gt; |
| `cannonEnchantBoardingGunnerSeconds` | 5.0 | all (0.1.5) | Boarding: how long a crew gunner stays where his round took him before he is back at his gun, in seconds. A pirate stays as long as he is aboard. <br>Live: /armada cannonballs emerald boarding-gunner &lt;seconds&gt; |
| `cannonEnchantWindburstRange` | "10,20,30,40,50" | all (0.1.5) | Windburst I to V: how far it reaches, in blocks. It goes through walls. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald windburst-range |
| `cannonEnchantWindburstLift` | "2.5,5,7.5,10,12.5" | all (0.1.5) | Windburst I to V: how high it lifts someone right at the impact, in blocks. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald windburst-lift |
| `cannonEnchantWindburstThrow` | "4,8,12,16,20" | all (0.1.5) | Windburst I to V: how far away it throws someone right at the impact, in blocks. <br>*Range:* Comma-separated numbers, level I first. A level past the end uses the last one. <br>Live: /armada cannonballs emerald windburst-throw |
| `cannonEnchantWindburstEdgePercent` | 50.0 | all (0.1.5) | Windburst: how much of its strength is left at the edge of its range, in percent. <br>Live: /armada cannonballs emerald windburst-edge &lt;percent&gt; |
| `cannonballVoxyLodUpdates` | true | 1.21.11, 1.21.1 | When a cannonball blasts world terrain, update Voxy's far-away terrain right away so the crater also shows from a distance. Hits on ships never need it, and it does nothing without Voxy installed. <br>Only works in single player or for the player hosting a LAN world, because a dedicated server never has Voxy installed. Costs some extra work per hit chunk, so turn it off if big battles lag. Live: /armada cannons voxy-lod on\|off (operators only). Not in the 1.20.1 version. |

#### Fire on ships

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipFireSpreads` | false | all | Off, a fire on a ship only burns away the block it is attached to and then goes out, never spreading. On, fire aboard ships behaves like normal Minecraft fire and a wooden ship can burn to the waterline. From 0.1.5 a ship helm never catches fire or burns, whichever this is. <br>Ships only, fire on land is never changed. Firefighter crew only fight fires while this is off. Live: /armada cannonballs fire spreads true\|false (operators only). |
| `shipFireBurnSecondsMin` | 3.0 | all | The shortest time, in seconds, a fire on a ship takes to burn through the block it is on. Each fire picks a random time between this and the max. <br>*Range:* 0 or more <br>Ignored while shipFireSpreads is on. Live: /armada cannonballs fire burn-min &lt;seconds&gt; |
| `shipFireBurnSecondsMax` | 20.0 | all | The longest time, in seconds, a fire on a ship takes to burn through its block. Raise both times to give the crew time to answer a fire, lower them to make incendiary rounds bite at once. <br>*Range:* Never less than shipFireBurnSecondsMin <br>Ignored while shipFireSpreads is on. Live: /armada cannonballs fire burn-max &lt;seconds&gt; |
| `fireWatchHorizontalBlocks` | 28.0 | all | How far along the deck, in blocks, a Firefighter crew member notices a fire on their ship. Raise it so fewer firefighters cover a bigger ship. <br>Firefighters only respond while shipFireSpreads is off. Live: /armada cannonballs fire watch-horizontal &lt;blocks&gt; |
| `fireWatchVerticalBlocks` | 14.0 | all | How far above or below them, in blocks, a Firefighter notices a fire. It is kept shorter than the deck reach so a burning sail up the mast does not pull the whole fire party into the rigging. <br>Live: /armada cannonballs fire watch-vertical &lt;blocks&gt; |
| `fireWatchDouseBlocks` | 4.0 | all | How close, in blocks, a Firefighter must get to a fire to put it out. It counts in any direction, so a fire one deck below can be doused through the planks. <br>Live: /armada cannonballs fire watch-douse &lt;blocks&gt; |
| `fireWatchRestSeconds` | 2.0 | all | Seconds a Firefighter rests after putting out a fire before heading for the next one. <br>Live: /armada cannonballs fire watch-rest &lt;seconds&gt; |

#### Shipwright

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipwrightSlotsStart` | 3 | all | How many sets of ship plans each player can keep with the shipwrights before buying more space. Plans belong to the player and can be used at any bench in the world. <br>Only affects players who have not used a shipwright yet. Players who already have a shelf keep the slots they have. |
| `shipwrightSlotsMax` | 32 | all | The most sets of ship plans one player can ever hold. Each extra slot costs one Heart of the Sea given to a shipwright or a Shipwright's Bench. <br>At the defaults a full shelf costs 29 Hearts of the Sea, the same currency and ceiling as crew berths. |
| `shipwrightRepair` | true | all | Whether shipwrights repair ships at all. Off, the shipwright only builds from plans. <br>Turning it off also stops ships being listed in the Yard, so dismantling is unavailable too. |
| `shipwrightPartialRepair` | true | all | Whether a shipwright starts repairing before the whole repair bill is paid. On, blocks go back from the keel up as far as the materials handed over allow. Off, a repair waits for full payment, like a build. |
| `shipwrightCrew` | true | all | Whether a villager with the Shipwright profession can be signed on as crew. Off, they refuse to join. <br>Uses the Sign on crew key (Sneak + C by default). A shipwright signed on before the change can still be paid off. |
| `shipwrightRepairPercentage` | 20 | all | How much of a ship, as a percent of the plans' blocks, must still match a set of plans before a shipwright will repair it as that ship. Lower it to rescue badly wrecked ships, raise it to stop one set of plans rebuilding a different ship. <br>*Range:* 1 to 99 (values outside are clamped) |
| `shipwrightRepairBlockRange` | 100.0 | all | How far, in blocks, from their bench a shipwright villager can see and work on ships. Every ship inside the range is listed at once, so a whole fleet moored nearby can be handled together. <br>*Range:* 0 or more <br>Armada child ships are included whenever their parent is in range. A bench opened on its own uses shipwrightBenchBlockRange instead. |
| `shipwrightVillagerAccess` | true | all | Whether right-clicking a shipwright villager opens the shipwright's book. Off, they point you to a bench but still file blueprints and sell plan slots. <br>Live: /armada shipwright villager on\|off (operators only). |
| `shipwrightBenchAccess` | true | all | Whether right-clicking a Shipwright's Bench with an empty hand opens the shipwright's book, no villager needed. Building from the bench charges no build fee. <br>Uses shipwrightBenchBlockRange for its reach. Live: /armada shipwright bench menu on\|off (operators only). |
| `shipwrightBenchOffering` | true | all | Whether a Shipwright's Bench accepts what a shipwright would, with no villager around. Use a blueprint on it to file the plans, or a Heart of the Sea to buy a plan slot. <br>Separate from shipwrightBenchAccess, so either can be on alone. Live: /armada shipwright bench blueprint on\|off (operators only). |
| `shipwrightBenchBlockRange` | 100.0 | all | How far, in blocks, a Shipwright's Bench opened directly can see and work on ships. <br>*Range:* 0 or more <br>The villager's own reach is shipwrightRepairBlockRange. |
| `shipwrightExclude` | true | all | Whether you may leave decoration and furniture off a design when a shipwright builds it. Off, every block on the plans must be paid for. |
| `shipwrightSwapMaterials` | true | all | Whether a material in the plans can be swapped for another of the same kind, such as any slab for any slab. Swaps never cross kinds, so a slab never becomes a plank. |
| `shipwrightSwapFoundational` | true | all | Whether material swaps also apply to the hull itself (planks, logs, stone), not just decoration and furniture. This is what lets you rebuild a design in a different wood. <br>Only matters while shipwrightSwapMaterials is on. |
| `shipwrightDismantle` | true | all | Whether a shipwright will break a ship up for its materials. The blocks go on a claim list you collect at your own pace, but the ship is gone for good. <br>Needs shipwrightRepair on as well, since ships are picked from the Yard list. |

#### Shipwright fees

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipwrightDismantleFeeBlocks` | 1000 | all | How many blocks of ship one unit of the dismantle fee covers. Only whole multiples count, so at 1000 a 1,278-block ship pays 1 unit and a 19,879-block ship pays 19. <br>*Range:* 0 or less makes dismantling free <br>Counted from the ship as she stands when you dismantle, so a battered ship costs less. Cargo is not counted. |
| `shipwrightDismantleFeeFreeBelow` | 1000 | all | Ships smaller than this many blocks are dismantled for free. Set it to 0 to charge every ship at least one unit. |
| `shipwrightDismantleFeeItem` | minecraft:emerald | all | The item the dismantle fee is paid in, written as an item id. Leave it blank to charge nothing. <br>Taken from your inventory only after the ship is broken up. Creative players pay nothing. |
| `shipwrightDismantleFeeCount` | 1 | all | How many of the dismantle fee item each unit of the fee costs. <br>*Range:* 0 or less skips this item |
| `shipwrightDismantleFeeItem2` | "" (blank) | all | An optional second item charged alongside the first for each dismantle unit. Blank charges only the first item. |
| `shipwrightDismantleFeeCount2` | 0 | all | How many of the second dismantle fee item each unit of the fee costs. <br>*Range:* 0 or less skips this item |
| `shipwrightBuildFeeBlocks` | 1000 | all | How many blocks of ship one unit of the build fee covers, counted from the plans as drawn. Only whole multiples count, so at 1000 a 2,999-block ship pays 2 units. <br>*Range:* 0 or less makes building free <br>Paid up front, once per build. Leaving decoration off lowers the materials but not the fee. |
| `shipwrightBuildFeeFreeBelow` | 1000 | all | Ships smaller than this many blocks are built with no fee. Set it to 0 to charge every build at least one unit. |
| `shipwrightBuildFeeItem` | minecraft:emerald | all | The item the build fee is paid in, written as an item id. Leave it blank for a shipwright who only asks for materials. <br>Only charged when building through a shipwright villager. Building straight from a Shipwright's Bench is fee-free, and creative players pay nothing. |
| `shipwrightBuildFeeCount` | 1 | all | How many of the build fee item each unit of the fee costs. <br>*Range:* 0 or less skips this item |
| `shipwrightBuildFeeItem2` | "" (blank) | all | An optional second item charged alongside the first for each build unit. Blank charges only the first item. |
| `shipwrightBuildFeeCount2` | 0 | all | How many of the second build fee item each unit of the fee costs. <br>*Range:* 0 or less skips this item |

#### Ship damage

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `shipDamageRepercussions` | true | all | Whether battle damage slows ships, makes them sink and can leave them unsteerable. Off, a badly damaged ship sails exactly like a new one. <br>Integrity, used by all the damage settings, is the percent of a ship's assembled blocks still standing, and 100 is undamaged. Placing blocks back raises it again. From 0.1.4, integrity is 100 minus her damage, as a percent of her assembled blocks, and only a block put back where one was lost repairs that loss. A block placed anywhere else repairs nothing, with damageHullWeighting on or off, except damage carried over from before 0.1.4. A lost block can count more or less than one, depending on where it was (damageHullWeighting), and blocks players break are not damage unless she is in a fight (damageCombatSeconds). |
| `damageHullWeighting` | true | all (0.1.4) | Whether where a block was decides how much losing it costs. On, a lost block counts damageWeightKeel in the keel layers, damageWeightBottomHalf in the rest of the bottom half of the ship's height, damageWeightTopHalf in the top half, and wool and balloons count damageWeightSoft wherever they are. So a holed hull sinks long before shot-up sails matter. Off, every block counts as one. <br>A submarine (Submarine box ticked, with an air pocket, 1.21.11 and 1.21.1 only) always counts every block as one. Repairing a hole takes back exactly what losing it cost. |
| `damageWeightTopHalf` | 0.5 | all (0.1.4) | How much one lost block in the top half of the ship's height counts. A plain block counts 1. |
| `damageWeightBottomHalf` | 2.0 | all (0.1.4) | How much one lost block in the bottom half of the ship's height counts, above the keel. |
| `damageWeightKeel` | 3.0 | all (0.1.4) | How much one lost block in the keel layers counts. |
| `damageWeightSoft` | 0.5 | all (0.1.4) | How much one lost wool or balloon block counts, wherever it is on the ship. |
| `damageKeelLayerStep` | 12 | all (0.1.4) | How many blocks of ship height buy one keel layer. With 12, a ship 1 to 12 blocks tall has a 1-layer keel, 13 to 24 a 2-layer keel, and so on. A one-layer raft is all keel. |
| `damageCombatSeconds` | 30 | all (0.1.4) | How long a ship counts as in a fight after she last took a hostile hit: a cannonball, any explosion (your own TNT and creepers included), fire burning through a block, or a projectile popping a balloon. Blocks players break by hand, with tools or in creative, or take with a right-click, are not damage, except while she is in a fight, and on a pirate ship, where they always count. A block that falls because a player just broke the one holding it up counts as the player's. Other blocks lost to nobody's attack, like ice melting or a cactus breaking itself, still count but do not start a fight. <br>*Range:* seconds |
| `damageSpeedLossStart` | 95 | all | Ship integrity at which damage starts to cost speed. Lower it to let ships take more hits before they slow down. <br>*Range:* 1 to 100 |
| `damageSpeedLossFull` | 45 | all | Ship integrity at which the speed loss reaches its full amount (damageSpeedLossMaxPercent). The slowdown ramps evenly between the start value and this one, and worse damage costs no more. <br>*Range:* 0 to one below damageSpeedLossStart |
| `damageSpeedLossMaxPercent` | 50 | all | The most speed a damaged ship can lose, as a percent of her top speed. <br>*Range:* 0 to 99 |
| `damageSinkStart` | 85 | all | Ship integrity at which a damaged ship starts to settle. Airships lose height and boats lose buoyancy while in water, faster as integrity drops. <br>*Range:* 1 to 100 <br>Ascend still pushes at full strength, so a ship with spare lift can fight the sinking while you repair. |
| `damageSinkFull` | 45 | all | Ship integrity at which settling reaches its fastest rate (damageSinkMaxMetersPerSecond). Worse damage does not sink her any faster. <br>*Range:* 0 to one below damageSinkStart |
| `damageSinkMaxMetersPerSecond` | 2.5 | all | The fastest a damaged ship settles, in blocks per second. Lower it to give crews more time for repairs. <br>*Range:* 0 or more |
| `damageFreefallBelow` | 45 | all | Below this integrity the ship goes out of control as if every helm were broken, so an airship falls and a boat sinks. Repair her back up to this line, with a helm aboard, and she rights herself and steers again. <br>*Range:* 0 to 100 <br>With damageFreefallBreaksHelm on (the default) her helms break as she crosses the line, so she needs repairs and a new helm. A new helm on its own does not save her. With the default settings a player ship left below the line breaks up where she comes to rest. |
| `damageFreefallBreaksHelm` | true | all | Whether a ship that goes out of control from damage has every helm aboard broken and her gunners taken off their cannons. It happens once per fall, so a new helm placed on the falling ship is not smashed. <br>Applies to pirate and player ships alike, but not to armada child ships. The broken helms drop nothing. A new helm only brings her back once her integrity is at or above damageFreefallBelow, so your own ship needs repairs first. |
| `pirateDamageSinkMaxMetersPerSecond` | 2.5 | all | The fastest a badly damaged pirate ship sinks, in blocks per second. She reaches this rate once her integrity falls to pirateDamageSinkFull. Higher makes shot-up raiders go under faster. <br>*Range:* 0 or more <br>Only used while pirateDamageOwnThresholds and shipDamageRepercussions are on. Integrity is the percent of her original blocks still standing. |
| `pirateDamageFreefallBelow` | 60 | all | Integrity percent below which a pirate ship stops answering her wheel and goes limp. Higher means raiders give up sooner, so you can board and take them before they are scrap. <br>*Range:* 0 to 100 <br>Only used while pirateDamageOwnThresholds and shipDamageRepercussions are on. With damageFreefallBreaksHelm on (the default), her wheel also breaks at this point, which starts the conquest window (pirateConquestFreezeMinutes). Player ships use damageFreefallBelow (45) instead. From 0.1.4 the window only opens if her crew is already dead. With her crew alive she gets the short helmless grace with its countdown (helmlessGraceSeconds), then sinks or falls and becomes a shipwreck. |
| `pirateHelmBreaksBelow` | 60 | all | Integrity percent below which a pirate ship's wheel breaks by itself. A raider shot to pieces at sea then sinks and frees her spot for a new ship instead of drifting forever. 0 turns this off. <br>*Range:* 0 (off) or 1 to 100 <br>By default her whole crew must be dead first (wreckPirateHelmNeedsCrewDead). At the defaults pirateDamageFreefallBelow already breaks the wheel at the same line, so this mostly matters if you lower that or turn damageFreefallBreaksHelm off. |

#### Pirate ship damage

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pirateDamageOwnThresholds` | true | all | Whether pirate ships use their own damage settings (the pirateDamage keys) instead of the player-ship ones. Off, every ship uses the same numbers. <br>A ship counts as a pirate while a pirate helm is aboard. Once that helm is broken she uses the player numbers from then on. |
| `pirateDamageSpeedLossStart` | 100 | all | Pirate ship integrity at which damage starts to slow her. At 100 she slows from the very first lost block. <br>*Range:* 1 to 100 |
| `pirateDamageSpeedLossFull` | 65 | all | Pirate ship integrity at which her speed loss reaches the full pirateDamageSpeedLossMaxPercent. The slowdown ramps evenly between the start value and this one. <br>*Range:* 0 to one below pirateDamageSpeedLossStart |
| `pirateDamageSpeedLossMaxPercent` | 50 | all | The most speed a damaged pirate ship can lose, as a percent of her top speed. <br>*Range:* 0 to 99 |
| `pirateDamageSinkStart` | 75 | all | Pirate ship integrity at which she starts to sink or lose height, faster as integrity drops. <br>*Range:* 1 to 100 |
| `pirateDamageSinkFull` | 65 | all | Pirate ship integrity at which she sinks at her fastest (pirateDamageSinkMaxMetersPerSecond). Worse damage does not sink her any faster. <br>*Range:* 0 to one below pirateDamageSinkStart |

#### Helmless ships

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `helmlessGraceEnabled` | true | all | When a ship loses her last helm, she gets a grace period first and keeps floating or hovering just as she was. Off, she goes limp and starts falling or sinking at once. <br>Applies to player and pirate ships alike. Ships shot down as wrecks get no grace. Placing any helm aboard, even underwater, makes her a working ship again. <br>From 0.1.4: everyone aboard her or within a few blocks of her sees the grace count down in a small line above the hotbar, Helm lost - sinking in 5, 4, 3, 2, 1 (falling, for an airship in the air). A ship with no ship parts at all (no floaters, balloons, engines, anchors, ballast or VS2 blocks) gets no countdown, unless she is marked as a submarine (sealed, with the Submarine box ticked on her helm): a submarine always gets it (1.21.11 and 1.21.1, since 1.20.1 has no submarines). A pirate ship whose wheel is broken while her crew is still alive gets this grace too, not the conquest window. |
| `helmlessGraceSeconds` | 5.0 | all | How long that grace lasts, in seconds. 0 means forever, so a ship without a helm floats as a derelict until someone places a helm on her. <br>*Range:* 0 (forever) or more <br>Conquered pirate ships use pirateConquestFreezeMinutes instead. From 0.1.4 that is only a pirate whose crew you killed before breaking her white wheel. The default is 5.0 (0.1.3 used 15.0), the same for boats, airships, submarines and pirate ships, and older config files still on 15.0 are moved to 5.0 automatically. |
| `helmlessBuoyancyLossSeconds` | 10.0 | all | How long a helmless ship in water takes to lose all her buoyancy, in seconds. Floaters and balloons cannot keep her up once the helm is gone, this only sets how slowly she goes down. <br>*Range:* 1 or more (lower values count as 1) <br>From 0.1.4 a helmless ship that falls into water from the air, such as an airship that lost her helm, loses all of it at once: the splash cuts her fall short and she sinks at the same speed as a boat, then becomes a shipwreck on the bottom. |
| `helmlessSettleSeconds` | 10.0 | all | How long a helmless ship must lie still on the seabed or the ground before she breaks apart into blocks where she lies, in seconds. This is the last chance to place a helm and save her. <br>From 0.1.4 this is for ships that come to rest on land, which now end in a crash (see crashTopShatterScale). A ship that sinks in water becomes a shipwreck instead and uses the wreck timer (wreckGroundTimerSeconds), unless wreckBurialEnabled is off. A ship with no ship parts at all that loses her helm on land is never broken apart: she stays a ship until a player removes her or places a helm on her. |
| `crashTopShatterScale` | 0.2 | all (0.1.4) | When a helmless ship comes to rest on land (an airship that fell, a boat on a beach), she is broken apart upright and in place, like a ship taken apart at her helm, but damaged. Blocks in the bottom half of her height can be destroyed with the full wreckShatterChances. Blocks in the top half can be destroyed with those chances times this number, so at 0.2 a balloon (60%) is lost 12% of the time. Sail blocks that no line names, such as concrete sails, use the chance of the wreck_wood line. This applies with wreckBurialEnabled on or off. Set wreckShatterChances to an empty list to stop all lost blocks. <br>*Range:* 0.0 (top half undamaged) to 1.0 (top half as damaged as the bottom) |

#### Shipwrecks

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `wreckBurialEnabled` | true | all | Whether a ship that was shot down is tipped on her side and sunk partly into the ground when she breaks apart. Off, she is treated like any ship that lost her helm and breaks apart upright on the surface. <br>Off also turns off the other wreck rules, such as lost blocks (wreckShatterChances) and the touch-down timer. A ship counts as shot down when her integrity drops below the freefall line, or when a pirate loses her wheel and nobody claims her. <br>From 0.1.4: any ship that loses her helm and sinks in water is a shipwreck too, your own ships included. She waits until she reaches the bottom, then the wreck timer, then breaks apart as a wreck, lost blocks and all. Under water the wreck's slabs, stairs, fences and other waterloggable blocks come out waterlogged, and campfires and candles are put out. Ships broken apart on land stay dry. With this off, a ship sunk in water breaks apart upright with no lost blocks, but a helmless ship that comes to rest on land still ends in the land crash and still loses blocks (wreckShatterChances, top half scaled by crashTopShatterScale), a shot-down one included. |
| `wreckBoxSmall` | [1, 2, 3] | all | Currently has no effect in game. It is left over from an earlier wreck design, and how deep a wreck is buried is now set by wreckBurialFraction. |
| `wreckBoxMedium` | [1, 3, 5] | all | Currently has no effect in game. It is left over from an earlier wreck design, and how deep a wreck is buried is now set by wreckBurialFraction. |
| `wreckBoxLarge` | [2, 5, 7] | all | Currently has no effect in game. It is left over from an earlier wreck design, and how deep a wreck is buried is now set by wreckBurialFraction. |
| `wreckBoxMediumMinBlocks` | 5000 | all | Currently has no effect in game. It picked the size of the old wreck box, which is no longer used. |
| `wreckBoxLargeMinBlocks` | 15000 | all | Currently has no effect in game. It picked the size of the old wreck box, which is no longer used. |
| `wreckBurialFraction` | 0.5 | all | How much of a wreck ends up below the ground she came to rest on, as a fraction of her height after she is tipped over (0.5 leaves half of her showing). Above about 0.6 whole hulls start to disappear. <br>*Range:* 0.0 to 1.0 <br>A wreck is never pushed below the bottom of the world. |
| `wreckRollDegrees` | 90 | all | How far a wreck is rolled onto her side as she breaks apart, in degrees. It is rounded to a multiple of 90, and 0 buries her upright. <br>*Range:* rounded to 0, 90, 180 or 270 <br>Blocks keep their original facing when a wreck is rolled, so some doors, ladders and torches may pop off. |
| `wreckShatterChances` | ["#vs_eureka:balloons 60", "#minecraft:wool 60", "#vs_eureka:wreck_lights 50", "vs_eureka:engine 40", "minecraft:chest 30", "minecraft:trapped_chest 30", "#vs_eureka:wreck_wood 20"] | all | Blocks that may be destroyed when a wreck breaks apart, so salvaging a wreck is worth less than capturing the ship. Each line is a block id or #tag, a space, then the percent chance that each such block is lost. <br>*Range:* percent 0 to 100 per line <br>Lines are checked top to bottom and the first match wins. A line at 0 percent is ignored, so it cannot shield a block from a later line. An empty list turns it off. Only shot-down wrecks lose blocks, never a ship you take apart at your own helm. <br>From 0.1.4: every shipwreck loses blocks, including a ship of yours that lost her helm and sank. A helmless ship that crashes on land loses blocks too, the bottom half at these chances and the top half less (crashTopShatterScale). |
| `wreckLandedEpsilon` | 0.35 | all | How slowly a sinking wreck must be moving, in blocks per second, to count as having touched down. Higher counts her as landed sooner, even while she is still sliding. <br>From 0.1.4 she must also have solid ground under her keel (or have lain still for 5 seconds), so a ship slowed by her splash in open water is not taken for one on the bottom. |
| `wreckGroundTimerSeconds` | 30.0 | all | How long a wreck waits after touching down before she breaks apart, in seconds. The timer never restarts, but she still waits for any player aboard or nearby to leave. <br>Older config files still on the old default of 15 are moved to 30 automatically. |
| `wreckPlayerInfluenceMargin` | 5.0 | all | How far outside a wreck, in blocks, a player still counts as aboard and keeps her from breaking apart. It is generous because sunken wrecks are looted by swimming through them. <br>*Range:* 0 or more |
| `wreckPirateHelmNeedsCrewDead` | true | all | Whether a pirate's wheel holds out against damage while any of her crew are still alive, so a raider must be cleared of hands before she can be shot down. Off, damage alone can break it. <br>This applies to pirateHelmBreaksBelow. At the defaults damageFreefallBreaksHelm breaks the wheel at the same integrity whatever the crew, so this rarely matters unless you change those settings. |
| `wreckPirateHoldNeedsPlayer` | false | all | Whether the conquest window only happens when a player is aboard as a pirate's wheel breaks. On, a prize nobody boarded sinks at once as a wreck to salvage. Off, every conquest gets the full window. <br>Older config files still on the old default (true) are switched to false automatically. From 0.1.4 there is only a conquest window when her crew was killed first and her white wheel broken. |

#### Pirate spawning

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pirateShipsEnabled` | true | all | Master switch for pirate ships: whether new ones generate, and whether they wake up, chase and fight. Off, no pirate ships appear in newly generated ground. <br>Takes effect on the next server start. Pirate ships already in existing chunks stay where they are but no longer wake or chase. Their black wheels also stay unbreakable in survival while this is off, because the crew watch that turns a wheel white is switched off too. |
| `pirateShipSpacing` | 30 | all | How rare pirate ships are: the size in chunks of the grid square each one is placed in. Bigger is rarer (vanilla uses 34 for villages and 80 for woodland mansions). <br>*Range:* 1 or more <br>Takes effect on the next server start, and only in newly generated chunks. |
| `pirateShipSeparation` | 10 | all | The minimum gap in chunks between two pirate ships. The closer this is to pirateShipSpacing, the more evenly spread and less clustered they are. <br>*Range:* 0 to pirateShipSpacing minus 1 (clamped) <br>Takes effect on the next server start, and only in newly generated chunks. |
| `pirateShallowMix` | ["small*100", "medium*85", "large*30"] | all | How often each size of pirate ship appears in shallow oceans, written as size*share. The size is the word at the end of a ship's template name, just before its number (pillager-pirate-small2 is small). <br>Shallow means every ocean except deep and frozen ones. Takes effect on the next server start, for newly generated ships and for sites that regenerate after it. |
| `pirateDeepMix` | ["small*80", "medium*100", "large*100"] | all | How often each size of pirate ship appears in deep oceans, written as size*share. Frozen oceans get no pirate ships at all. <br>Takes effect on the next server start, for newly generated ships and for sites that regenerate after it. |
| `pirateRankFalloffPercent` | 5.0 | all | How much rarer each harder ship of a size is, in percent of the easiest one's chance. The number at the end of a template name is its rank (1 is the easiest), so at 5 small2 appears 95% as often as small1 and small3 90%. <br>*Range:* 0 to 100 |
| `pirateSpecialHulls` | [] (empty) | all | Template names of special pirate ships that only appear in deep oceans and share pirateSpecialDeepChancePercent between them. Write name*weight to split that share (a plain name counts as weight 1). <br>A ship must also be in the deep pirate ship pool (added with a datapack) to appear, because this list only changes the odds of ships the pool already holds. Names with no matching template are skipped. Empty by default, so no special ships spawn (on 1.21.x the Ashen Pearl is a shipwright commission only, never a pirate). |
| `pirateSpecialDeepChancePercent` | 1.0 | all | Percent of deep-ocean pirate ships that are special ships from pirateSpecialHulls. Does nothing while that list is empty. <br>*Range:* 0 to 99 |

#### Pirate encounters

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pirateZoneScale` | 3.0 | all | Size of a sleeping pirate ship's wake-up zone, as a multiple of half her diagonal length. Bigger ships get bigger zones, and a higher value makes pirates notice you from further away. <br>Your ship counts as inside the moment any part of its hull crosses the line. |
| `pirateZoneMinRadius` | 64.0 | all | The smallest a pirate ship's wake-up zone can be, in blocks, however small her hull is. |
| `pirateCountdownSeconds` | 15 | all | How many seconds you get to sail clear once a ship with you aboard enters a sleeping pirate ship's zone, before she assembles and gives chase. <br>Climbing onto her hull wakes her at once with no countdown. On Peaceful, sleeping pirate ships never wake. |
| `pirateMaxAssembled` | 3 | all | The most pirate ships that can be awake and sailing at once across the whole server. It is a performance safety limit rather than a difficulty setting, and extra pirates wait their turn. |
| `pirateAssemblyCooldownSeconds` | 15.0 | all | Minimum time between any two pirate ships waking up, in seconds, so a group of sleeping ships cannot all assemble at the same moment. <br>Boarding a sleeping pirate ship skips this wait, though pirateMaxAssembled still applies. |
| `pirateLingerMinutes` | 2.0 | all | How long a pirate ship that lost her quarry stays awake, in minutes, waiting for you to come back. Re-entering her zone in that time restarts the chase with no countdown, and after it she goes back to sleep. |
| `pirateStandDownRange` | 400.0 | all | An awake pirate ship with no player within this many blocks goes back to sleep at once, ignoring the linger time. This saves server performance. |
| `pirateRespawnMinutes` | 5.0 | all | How long after a pirate crew's last member dies before a fresh crew appears on deck, in minutes, if her wheel is still standing. Killing the crew turns the wheel white and breakable, and this is your window to break it. |
| `pirateConquestFreezeMinutes` | 0.5 | all | How long a conquered pirate ship stays afloat after her wheel breaks, in minutes (0.5 is 30 seconds). Place any helm aboard in that time to claim her, guns and all, or she sinks and breaks apart. <br>Everyone nearby sees a countdown. If she is shot below the player-ship line (damageFreefallBelow, 45 by default), a new helm alone is not enough, so you must also repair her above that line before the window closes. Older config files still on an old default (0.25 or 1.0) are moved to 0.5 automatically. <br>From 0.1.4 this window is only for a capture by her crew: kill them all, the wheel turns white, then break it. A wheel broken while her crew is alive (shot out, or broken as she goes limp) opens no window. She gets the short helmless grace (helmlessGraceSeconds), then sinks or falls and becomes a shipwreck. |
| `pirateRegenDays` | 1.0 | all | How long a conquered pirate site waits before a fresh pirate ship appears there, in Minecraft days (1.0 is one full day, dawn to dawn). <br>/time set moves the wait forward. Setting the time backwards restarts the wait rather than freezing it. The new ship only appears while the site's chunks are loaded, so after the wait she turns up the next time someone comes near. |
| `pirateRegenPlayerClearRadius` | 16.0 | all | A pirate site will not regenerate while a player is within this many blocks of it, so no ship appears on top of anyone. |

#### Pirate gunnery

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pirateGunneryEnabled` | true | all | Whether pirate ships fire their cannons. Guns with a living gunner aim real arcs at any ship with a player aboard inside engage range, and off, pirates only chase. <br>Pirate cannons stay silent on Peaceful difficulty. |
| `pirateCannonStaggerTicks` | 10 | all | Ticks between one pirate gun firing and the next on the same ship (20 ticks is one second). Lower gives a faster rolling broadside. <br>*Range:* 1 or more |
| `pirateFireAtWillFireRateSeconds` | 3.0 | all | How long each pirate gun takes to reload in battle, in seconds, replacing its normal powder-based reload. Lower means heavier fire, and 0 or less keeps each gun's own reload. <br>Change it live with /armada cannons fire-at-will pirate &lt;seconds&gt; (operator only). |
| `pirateCannonEngageRange` | 160.0 | all | How far away, in blocks, pirate guns will open fire on a ship. Guns only fire when a real shot can reach, so this is a trigger distance rather than the cannon's true range. |
| `pirateCannonBearingToleranceDegrees` | 7.5 | all | How many degrees off a gun's line of fire a target can be and still be shot at. Pirate guns never turn (the ship aims them), so wider means they fire sooner but scatter more. |
| `pirateCannonJitterBlocks` | 1.5 | all | Random aim scatter on each pirate shot, in blocks, so shots spread across a deck instead of hitting one spot. 0 is perfect aim. |
| `pirateCannonSwing` | true | all (0.1.4) | Pirate gunners swing each gun 22.5° left, straight ahead or right to whichever is likeliest to hit. Their guns swing back when they lose their target. Off, they fire only straight ahead. |
| `pirateCannonAdaptiveAim` | true | all (0.1.4) | Pirate gunners learn where to aim on the ship they are shooting at. They start at her deck, and as their shots miss they lay more and more of them low at her keel, where a hit counts three times (damageWeightKeel). They always mix the two, and a minute without a shot at her makes them start over. Off, they always aim at her deck. |
| `pirateCannonInfiniteAmmo` | true | all | Pirate guns never use up powder or shot, though a gun still needs some loaded to fire. Off, pirate magazines run down like yours. <br>Pirate guns give no ammo while her wheel stands. Once it breaks, each gun is cut once to 4-8 powder and 1-4 shot. |
| `pirateEngineInfiniteFuel` | true | all | Pirate engines never burn up their fuel, though each engine still needs some fuel in it to run. Off, a long chase can leave a raider out of coal. <br>Breaking a pirate engine gives nothing while her wheel stands. Once it breaks, each engine is cut once to 2-8 coal. |

#### Gun crews &amp; Fire at Will

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `crewBroadsideStaggerTicks` | 2 | all | Ticks between each gun firing when your crew fire a broadside on your mark (20 ticks is one second). 2 is a fast rolling broadside, and 40 fires one gun every two seconds. <br>*Range:* 1 or more <br>Set the guns to On Mark on the guns wheel (Shift+G), then press G to fire. A new broadside is refused while the last one is still firing, and a quick double-tap of G ceases fire. |
| `fireAtWillEnabled` | true | all | Whether the Fire at Will order exists. With it on, your gun crews aim and fire at the nearest pirate ship by themselves, and off, they only fire when you call a broadside. <br>Give the order per ship from the guns wheel (Shift+G) or the Fire at Will switch in the crew menu's Operations tab. Hold G to make the crews hold their fire. Crews only target pirate ships, never other players or your own armada. |
| `fireAtWillEngageRange` | 160.0 | all | How far away, in blocks, your crews under Fire at Will will open up on a pirate ship, measured hull to hull. Guns that cannot reach still hold fire. |
| `fireAtWillBearingToleranceDegrees` | 7.5 | all | How many degrees off a gun's line of fire a target can be before your crew waits for a better angle under Fire at Will. Wider fires sooner but less accurately. |
| `fireAtWillJitterBlocks` | 1.0 | all | Random aim scatter on each Fire at Will shot, in blocks. The default is a little steadier than the pirates' 1.5, and 0 is perfect aim. |
| `fireAtWillSwing` | true | all (0.1.4) | Under Fire at Will your gunners swing each gun 22.5° left, straight ahead or right to whichever is likeliest to hit. A locked berth keeps its gun as it is. The guns swing back when the crew lose the target or the order ends. On Mark volleys fire the guns as they are laid. |
| `fireAtWillAdaptiveAim` | true | all (0.1.4) | Under Fire at Will your gunners learn where to aim on the raider, as pirates do: her deck first, then more of them low at her keel as shots miss. |
| `fireAtWillStaggerTicks` | 10 | all | Ticks between one gun and the next under Fire at Will (20 ticks is one second). Each gun still has its own reload, so this can only slow a ship's fire (40 means one gun every two seconds). <br>*Range:* 1 or more <br>Separate from crewBroadsideStaggerTicks, so slowing Fire at Will does not slow the broadsides you call by hand. |
| `cannonFireAtWillFireRateSeconds` | 3.0 | all | How long each of your guns takes to reload while Fire at Will is on, in seconds, replacing its normal powder-based reload. 0 or less keeps each gun's own reload. <br>Change it live with /armada cannons fire-at-will crew &lt;seconds&gt; (operator only). |
| `crewGunnerFreeze` | true | all | Puts villagers seated at a gun fully to sleep so they cost almost no server time, and wakes them when they are stood down. They still take damage and hold their post, but stop looking around and cannot be traded with while stationed. <br>A big performance saver on ships with many gunners. |

#### Pirate crew

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `pirateCrewShootRange` | 24.0 | all | How far away, in blocks, pirate crossbowmen and archers open fire. Vanilla uses 8 to 15 blocks, so this gives them deck-to-deck reach. |
| `pirateCrewSightRange` | 48.0 | all | How far a pirate crew member can spot a target, in blocks. The shoot range decides when they actually fire. <br>Applied when a crew is placed or respawns, so existing crews keep their old value until then. |
| `pirateCrewProjectileSpeedMultiplier` | 1.5 | all | How much faster pirate crew arrows and bolts fly than normal, with a flatter arc so they can reach the shoot range. 1.0 is vanilla speed. <br>Their shots are also twice as accurate as vanilla. |
| `pirateGunnerDismountMinHits` | 1 | all (0.1.4) | Pirate gunners leave their cannons when you fight them. Each gunner takes between this many and pirateGunnerDismountMaxHits hits (1 or 2 by default, rolled per gunner), then steps off his gun to fight you like the rest of her crew, and his gun goes silent. <br>Any melee hit from a player counts, wherever you stand, even reaching across from your own ship. A ranged hit (arrow, crossbow bolt, trident, potion, TNT you lit, a cannonball you fired) counts only while you are inside her influence border and touching her: standing on her deck, seated aboard, in the air just after jumping from her deck, or pressed against her side, rail or ladder. Shooting her gunners from your own ship alongside never takes them off their guns, though it still hurts and kills them. In practice cannon fire never does it either, since you cannot fire her guns while her wheel stands. <br>Only hits from players count, not from pets or other mobs, and a hit that does no damage (a snowball or an egg) counts for nothing. A hit landing within half a second of the last hit that counted on that gunner (the moment a mob flashes red) does not count either. |
| `pirateGunnerDismountMaxHits` | 2 | all (0.1.4) | The most hits a pirate gunner takes before he leaves his cannon (see pirateGunnerDismountMinHits). 0 keeps every gunner at his gun whatever hits him, as in 0.1.3. <br>*Range:* 0 or more. If the minimum is set higher than this, the maximum is used for both. |
| `pirateGunnerReturnSeconds` | 15.0 | all (0.1.4) | How long a pirate gunner who left his cannon stays away from it, in seconds. The wait starts again every time a player touches her (the same touching as above) or lands a hit on him that would have counted, so he stays off his gun for as long as anyone is aboard. Once she has been clear this long he is back at his post at once and his gun fires again. <br>If his gun was shot away or another gunner took it, he takes a free gun aboard or stays on deck as crew. If her wheel is gone, he never goes back. Saving and quitting, or leaving the area so she unloads, puts every gunner back at his gun. -1 keeps him away until then. |

#### Ships and plants

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `kelpMower` | ON | all (0.1.4) | What a moving ship does to the plants her hull passes through. ON: she quietly cuts away kelp, cactus and sugar cane, nothing drops, and the rest of the plant above the cut goes too, so no loose top is left floating in her hold. What is below the cut stays, and a cut kelp stalk gets a top that no longer grows. Kelp standing in her dry hold (hull air or sub air) is cut too. OFF: ships cut no plants. OCCLUDE: kelp and seagrass are left standing, and each player's game hides the kelp, seagrass and sea pickles that stand inside her dry air from view, while cactus and sugar cane are still cut. Outside her they show as usual. <br>*Range:* ON, OFF or OCCLUDE, in any case. Anything else stops the file loading, like any other typo. <br>Seagrass is never cut, and a parked ship cuts nothing. In OCCLUDE the plants are not hidden with a shader pack (they stay visible), or for a player who has turned submarineOccluder off. /armada kelp-mower changes it live (operators only). On 1.21.11 and 1.21.1 this takes over from VS2's shipsDestroyPlants, which Armada switches off. OCCLUDE is 1.21.11 and 1.21.1 only, and on 1.21.11 the hiding needs Sodium: without it nothing is hidden. On 1.20.1, where official VS2 has no plant mower, Armada's mower is new and runs ON or OFF: /armada kelp-mower refuses OCCLUDE, and an OCCLUDE value in the file mows as ON. |
| `shipsPhaseThroughFoliage` | true | all (0.1.4) | Ships sail through foliage instead of stopping on it: leaves of every kind, azaleas, berry bushes, dead bushes, cactus, sugar cane, flowers, grass, ferns, saplings, crops, lily pads, vines and other bush-type plants (on 1.21.11 also leaf litter, bushes, firefly bushes, cactus flowers, short and tall dry grass and wildflowers). Of a tree, only the logs stop a ship. Waterlogged leaves count as plain water, so ships still float there. <br>Blocks like these built into a ship are not changed: they still touch the ground and other ships as part of her, and the Ship Bottle, blueprints and ship templates keep them. Block weights do not change. Needs a game restart after changing it. |

#### Snow on ships

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `snowOnShips` | true | 1.20.1 | Whether snow settles on ships during snowfall, like on any other ground. Off keeps every ship clear of new snow. <br>Change it live with /vs snow-accumulation on\|off (operator only). /vs desnow clears snow layers from the ship you are on. On 1.21.11 and 1.21.1 this setting lives in VS2's own config instead. |

#### Ocean waves

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `waveBuoyancy` | true | 1.20.1 | Makes floating ships bob, pitch and roll with the ocean swell, carrying everyone aboard. It is meant to match a wave shader's swells, so on flat vanilla water you may want it off. <br>Toggle live with /armada waves on\|off (operator only), and /armada waves shows all wave settings. The swell matches the VS2 Ocean Swells option of the modified Eclipse shader pack. On 1.21.11 and 1.21.1 these wave settings live in VS2's own config (Ocean Waves), and /armada waves edits those there. |
| `waveHeight` | 4.0 | 1.20.1 | Height of the swell in blocks, from crest to trough. Match it to the shader's Swell Height so ships ride the waves you see. <br>*Range:* 0 or more (0 means no swell) <br>/armada waves height &lt;blocks&gt; |
| `waveHorizontalScale` | 1.0 | 1.20.1 | Horizontal size of the swell. Above 1 packs the waves closer together and below 1 spreads them out, and it should match the shader's Swell Scale. <br>/armada waves scale &lt;value&gt; |
| `waveSpeed` | 1.0 | 1.20.1 | How fast the swell travels, as a multiplier. Match it to the shader's Swell Speed. <br>/armada waves speed &lt;value&gt; |
| `waveIterations` | 13 | 1.20.1 | Detail passes in the wave pattern. The shader uses 13, so change both together if you change it. <br>*Range:* 1 to 40 <br>/armada waves iterations &lt;number&gt; |
| `waveStiffness` | 8.0 | 1.20.1 | How strongly a ship is pulled to follow the swell. Higher hugs the waves more tightly. <br>/armada waves stiffness &lt;value&gt; |
| `waveDamping` | 3.0 | 1.20.1 | How much the bobbing is calmed. Higher is steadier and stops a ship rocking on and on. <br>/armada waves damping &lt;value&gt; |
| `waveSampleGrid` | 3 | 1.20.1 | How many points per side of the hull are checked against the waves (the total is this number squared). More gives smoother pitch and roll for a little more server work. <br>*Range:* 1 to 8 <br>/armada waves grid &lt;number&gt; |
| `wavePhaseOffset` | 0.0 | 1.20.1 | Shifts the swell in time, in seconds, to line the bobbing up with the waves you see. <br>/armada waves phase &lt;seconds&gt; |
| `waveOffsetX` | 0.0 | 1.20.1 | Shifts the swell along the world X axis, in blocks, to line it up with the shader. An advanced setting that is normally left at 0. <br>No command for this one. Set it in the config file. |
| `waveOffsetZ` | 0.0 | 1.20.1 | Shifts the swell along the world Z axis, in blocks, to line it up with the shader. An advanced setting that is normally left at 0. <br>No command for this one. Set it in the config file. |

### Ship handling (`server`, `serverBoat`, `serverAirship`, `serverSubmarine`)

Ship handling lives in four blocks of config/vs_eureka_armada.json: "server", "serverBoat", "serverAirship" and "serverSubmarine". All four are server settings, so in multiplayer the server's file decides. Every block carries the same handling keys: 40 on 1.21.11 and 1.21.1, and 39 on 1.20.1, which has no waterAltitudeHoldStiffness. The file is read at startup, so edit it while the game or server is stopped.

WHICH BLOCK A SHIP USES (1.21.11 and 1.21.1). At any moment a ship steers by exactly one of the three category blocks. It is picked automatically from where she is and what she is built from. You never choose it, and nothing is layered at runtime: the category block always wins.
- serverSubmarine: a submarine (Submarine box ticked before assembly, helm sealed inside a dry hull) that has gone completely under water. She stays a submarine until submarineSurfaceShare of her height is back above the surface.
- serverAirship: a ship with at least one balloon that is clear of the water and does not have Flight Off ticked.
- serverBoat: everything else. That means a ship in the water (even one carried only by balloons), a ship with Flight Off ticked, a hybrid her pilot has brought down onto the water with V (she stays a boat until she is told to climb again, even if the water drops away under her), and a hull with no balloons at all.

A ship counts as in the water from the moment her keel touches it and only counts as clear once she is fully out of it, so a ship skimming the surface does not flicker between categories. The hard speed caps ease from one category's value to the other's instead of jumping. A welded armada counts as one vessel and takes one category from the whole formation.

Climbing and diving have their own rule on 1.21.11 and 1.21.1. Any ship her balloons are flying climbs and descends on serverAirship's climb numbers, whatever her category. The one exception is a hybrid (floaters plus balloons) still on the water, which climbs on serverBoat's numbers until she is clear. A submarine's depth hold, which takes over from her first press of V on the water, always runs on serverSubmarine's climb numbers and its waterAltitudeHoldStiffness, whatever her category.

1.20.1 is simpler. It has no submarines, so serverSubmarine is written to the file but never read. A ship with balloons and no floaters is always an airship, even on the water. A ship with floaters and balloons is a boat on the water and an airship once she is clear of it, and once her pilot has landed her on the water with V she stays a boat until she climbs again. A ship with no balloons, or with Flight Off ticked, is a boat. Climb numbers always come from the ship's own category.

WHAT server.&lt;key&gt; DOES. The server copy is NOT the live setting for ships. Editing server.turnSpeed changes nothing, so edit serverBoat.turnSpeed (or the airship or submarine copy) instead. The server copy has three small jobs:
1) It is a template. If a key, or a whole category block, is missing when the file loads, it is filled in from the server value. The exception is the keys that category's built-in preset sets itself, which come back as the preset's value. The file is then written back out complete.
2) server.topSpeedCap and server.reverseSpeedCap are the hard speed caps of a bare hull (no floaters and no balloons) out of the water. On the water a bare hull counts as a boat.
3) An engine block that is not on an assembled ship heats up using server.engineHeatGain.

PER-SHIP OVERRIDES AT THE HELM. The small ▼ buttons on the helm's cruise rows open handling pop-ups that change these values for one ship only. Grey values are defaults from the config for her current category, so they follow category switches and config edits. White values are the ship's own and apply in every category. Empty a box, or press Defaults, to go back to the config value. The values are saved on the ship's wheels and survive disassembly. Pirate wheels and the bound members of an armada can't be tuned.
- Speed Handling (▼ on the Speed or Airspeed row, all versions): Hold time, Ramp time, Release cut-off, Brake time, Astern delay and Halt time. Its defaults come from throttleHoldSeconds, throttleRampSeconds and throttleAsternDelay, plus her engines, and her weight through linearMassScaling, linearBaseMass and linearMaxMass. The coast-down is capped at throttleCoastMaxSeconds.
- Turn Handling (▼ on the Rudder or Yaw row, all versions): Top turn speed, Hold time, Ramp time and Release cut-off. Its defaults come from the size of the hull, turnSpeed, turnHoldTime, turnAcceleration and turnReleaseCutoff.
- Sway Handling (▼ on the Sway row of the Boats & Ships tab, all versions): Sway below, Top sway speed, Turn reduction and Speed reduction. Its defaults come from the server block's own sway settings (swayGateSpeed, swayMaxSpeed, swayTurnReduction, swaySpeedReduction), not from these handling blocks. Sway below can't go above serverBoat.topSpeedCap, and Top sway speed can't go above 5 m/s.
- Climb Handling (▼ on the Airships tab's Climb row, 1.21.11 and 1.21.1): Top climb, Top descent, Climb ramp, Descent ramp and Stop time. Its defaults come from serverAirship, or from serverBoat for a hybrid still on the water.
- Dive Handling (▼ on the Submarine tab's Dive row, 1.21.11 and 1.21.1): Top rise, Top dive, Rise ramp, Dive ramp and Stop time. Its defaults come from serverSubmarine.

| Setting | server | serverBoat | serverAirship | serverSubmarine | Versions | What it does |
|---|---|---|---|---|---|---|
| `enginePowerLinear` | 100000 | 120000 | 4900000 | 60000 (1.20.1: 100000, unused there) | all | How hard each engine pushes once it is fully hot. More push means quicker acceleration and a higher top speed, up to the speed caps. <br>*Range:* 0 or more <br>Airships use far bigger numbers because they carry their weight on engines instead of on water. An engine warms up from enginePowerLinearMin to this value as it heats. The engineBoostOffset threshold counts engines of this size. |
| `enginePowerLinearMin` | 10000 | 10000 | 245000 | 10000 | all | How hard each engine pushes while it is still cold. The push climbs toward enginePowerLinear as the engine heats up. <br>*Range:* 0 or more |
| `engineHeatGain` | 0.09 | 0.09 | 0.09 | 0.09 | all | The base amount of heat (out of 100) an engine gains each tick while it burns fuel. A cold engine heats several times faster than this and slows down as it gets hot. Higher heats engines faster, so they reach full push sooner and settle hotter. <br>*Range:* 0 or more <br>Treat it as a minimum, not a dial. Below roughly 0.05 an engine can't keep up with the heat it burns off at full throttle, so it stays cold at enginePowerLinearMin. To make a ship faster, raise enginePowerLinear instead. An engine block that is not on an assembled ship uses the server copy. |
| `engineBoost` | 4.0 | 4.0 | 1.0 | 4.0 | all | Bonus push for a big bank of engines. Whatever her engines make beyond engineBoostOffset fully hot engines is multiplied by this and added on top, and 0 turns the bonus off. <br>*Range:* 0 or more <br>Airships default to 1, so each extra engine adds a steady amount. |
| `engineBoostOffset` | 5.0 | 5.0 | 8.0 | 5.0 | all | How many fully hot engines' worth of push a ship needs before the engineBoost bonus starts. Higher means only bigger engine banks get the bonus. <br>*Range:* 0 or more <br>Engines usually settle short of fully hot under load, so in practice a ship needs a few more engines than this number before the bonus starts. |
| `engineBoostExponentialPower` | 0.000001 | 0.000001 | 0.0 | 0.000001 | all | Adds the bonus squared, times this, on top of engineBoost, so very large engine banks pull ahead faster and faster. Keep it tiny, and 0 turns it off. <br>*Range:* 0 or more <br>The file shows 0.000001 as 1.0E-6. Airships default to 0 because squaring turned a few extra engines into a sudden jump in speed. |
| `maxSpeedFromEngines` | 40 (1.21.1 and 1.20.1: 70) | 40 (1.21.1 and 1.20.1: 50) | 40 (1.21.1 and 1.20.1: 50) | 40 (1.20.1: 50, unused there) | all | The speed in m/s her engines can work up to going ahead. More engines and a lighter hull get closer to it, but her real top speed is still limited by topSpeedCap. <br>*Range:* 0 or more (m/s) <br>On 1.21.11 every block uses 40. On 1.21.1 the server copy is 70, boat and airship are 50, and submarine is 40. On 1.20.1 the server copy is 70 and all three categories are 50. Setting this far above the speed cap makes a little throttle give nearly full speed. |
| `maxReverseSpeedFromEngines` | 36 | 40 (1.21.1 and 1.20.1: 50) | 40 (1.21.1 and 1.20.1: 50) | 40 (1.20.1: 50, unused there) | all | The same engine limit going astern, in m/s. Her real top speed astern is still limited by reverseSpeedCap. <br>*Range:* 0 or more (m/s) |
| `topSpeedCap` | 30 | 25 | 30 | 15 | all | Hard top speed ahead in m/s. However many engines she has, a ship goes no faster, and the helm's Top Speed and a typed cruise speed stop here. <br>*Range:* 0 or more (m/s) <br>A hybrid eases from one cap to the other as she crosses the waterline. The server copy is the cap for a bare hull (no floaters, no balloons) out of the water. On the water a bare hull uses the boat's cap instead. Sway Handling's Sway below can't go above serverBoat's value. |
| `reverseSpeedCap` | 20 | 20 | 20 | 15 | all | Hard top speed astern in m/s. It is never allowed above topSpeedCap. <br>*Range:* 0 or more (m/s) <br>The server copy is the astern cap for a bare hull out of the water. |
| `stabilizationSpeed` | 10.0 | 10.0 | 10.0 | 10.0 | all | How quickly the ship swings round to the nearest compass direction when you press Align at the helm, and just before she is taken apart. Higher turns her faster. <br>*Range:* 0 or more |
| `speedMassScale` | 1.0 | 1.0 | 2.0 | 1.0 | all | How strongly a ship's weight holds her engines back. Higher means the same engines give less speed, but she picks up and sheds speed more firmly. <br>*Range:* above 0 <br>Airships default to 2 for firmer stopping, and their engine power is scaled up to match. |
| `baseSpeed` | 3.0 | 3.0 | 3.0 | 3.0 | all | Speed in m/s a ship can make with no engines at all. It is also added on top of whatever her engines give. <br>*Range:* 0 or more (m/s) <br>The engine-less speed is really baseSpeed times linearCasualSpeed divided by 3. When a Hold time is set (throttleHoldSeconds or Speed Handling), a short tap only reaches this crawl speed. |
| `landThrustAssist` | 5.33 | 5.33 | 5.33 | 5.33 | all | How hard a ship on dry land is pushed toward the speed you ask for, to beat ground friction. 1 means no help. <br>*Range:* 1 or more <br>A ship with floaters, or with Flight Off ticked, that has sat aground for half a second switches to a slow land crawl instead. So this mostly matters for hulls without floaters, and for the first moments after running aground. A ship her balloons are carrying gets no help. |
| `waterThrustAssist` | 8.0 | 8.0 | 8.0 | 8.0 | all | How hard a ship on water is pushed toward the speed you ask for, against the water's drag. 1 means no help, and higher gets her up to speed and stopped sooner. <br>*Range:* 1 or more <br>Not used while her balloons carry her in flight, when she gets 1. A dived submarine does use it. |
| `baseImpulseElevationRate` | 5.0 | 5.0 | 15.0 | 3.0 | all | Climb rate in m/s with Space held, before the balloons' bonus. A ship never climbs faster than 10 m/s or her current engine top speed, and only as fast as her spare balloon lift allows. <br>*Range:* 0 or more (m/s) <br>Since 0.1.3 the full rate is delivered, where ships used to make half of it. Halve any value you set by hand before then to keep the old feel. On 1.21.11 and 1.21.1, any ship her balloons fly uses serverAirship's value. A hybrid still on the water uses serverBoat's until she is clear, and a dived submarine rises on serverSubmarine's. Climb Handling and Dive Handling at the helm can give a ship her own. On 1.20.1 the ship's own category is used. |
| `baseImpulseDescendRate` | 10.0 | 10.0 | 7.5 | 6.0 | all | Descent rate in m/s with V held. It eases in so the balloons never let go all at once, and it is never faster than 10 m/s. <br>*Range:* 0 or more (m/s) <br>Since 0.1.3 the full rate is delivered. An airship still on the old 15 is moved to 7.5 for you, and any other value you set by hand before then should be halved. Which block applies works the same as baseImpulseElevationRate, so a diving submarine dives on serverSubmarine's value. A submarine's dive is not eased in. It starts at the full rate unless Dive Handling sets her a Dive ramp. |
| `balloonElevationMaxSpeed` | 5.5 | 5.5 | 15.0 | 5.5 | all | The most her balloons add on top of the climb rate, in m/s. Nearly all of it comes with any balloons aboard, and the climb still stops at 10 m/s or her top speed. <br>*Range:* 0 or more (m/s) <br>The full value is delivered since 0.1.3, so halve an older hand-set value. A dived submarine gets no balloon bonus. Which block applies works the same as baseImpulseElevationRate. |
| `elevationSnappiness` | 1.0 | 1.0 | 1.0 | 1.5 | all | How quickly a climb or descent reaches the rate you ask for. Higher is snappier, lower is floatier. <br>*Range:* above 0 <br>On 1.21.11 and 1.21.1, a ship her balloons fly uses serverAirship's value, and a hybrid still on the water uses serverBoat's. A dived submarine always uses serverSubmarine's, whatever her category. |
| `doFluidDrag` | false | false | false | true | all | Lets Valkyrien Skies' own water drag slow a ship that has a working helm, piloted or not. It is off for boats and airships because it makes them hard to drive, and on for submarines. <br>*Range:* true or false |
| `waterAltitudeHoldStiffness` | 9.0 | 9.0 | 9.0 | 9.0 | 1.21.11, 1.21.1 | How firmly a submarine holds her depth once Space and V are let go, from her first dive on. Higher holds the depth tighter and faster but can feel abrupt, and lower is softer but may sag slightly. <br>*Range:* above 0 <br>It never bounces. Only serverSubmarine's value is read, so the copies in the other blocks do nothing. This key is not on 1.20.1, which has no submarines. |
| `turnSpeed` | 0.5 | 1.0 | 2.0 | 0.4 | all | Base turn rate for taps and short holds, roughly how fast in m/s the far end of the hull swings. Higher turns faster, and bigger hulls turn slower at the same value. <br>*Range:* 0 or more <br>Engines don't affect turning. Hull size only counts up to maxSizeForTurnSpeedPenalty. The fastest a held turn can get is fixed (the far end swinging at 24 m/s), unless Turn Handling gives the ship her own Top turn speed. |
| `turnAcceleration` | 8.0 | 7.0 | 4.0 | 6.0 | all | How quickly a held turn speeds up from the base rate to its top turn speed once the hold time has passed. Higher gets there sooner, and 0 means a held turn never speeds up. <br>*Range:* 0 or more <br>This sets the default Ramp time in Turn Handling. With default values that is about 3.3 s for boats, 5.5 s for airships and 3.9 s for submarines. |
| `turnAccelDelay` | 0.6 | 1.2 | 0.6 | 0.6 | all | Sets the size of a tap: about how many seconds a turn takes to reach the base turn rate. Higher makes each tap turn less, for finer steering. <br>*Range:* 0.05 or more (seconds) <br>Boats default to 1.2 for finer taps. Turn Handling's Hold time does not change this. |
| `turnHoldTime` | 0.8 | 0.8 | 0.8 | 0.8 | all | How many seconds a turn key must be held before the turn starts to speed up past the base rate. A shorter tap stays a gentle nudge. <br>*Range:* 0 or more (seconds) <br>This is the default Hold time in Turn Handling. |
| `turnReleaseCutoff` | 1.6 | 1.6 | 1.6 | 1.6 | all | How many seconds a turn takes to stop once the turn key is let go. It tapers straight down however fast she was turning, and 0 stops at once. <br>*Range:* 0 or more (seconds) <br>Holding the opposite turn key brakes at least as hard. A turn held by cruise keeps its rate. This is the default Release cut-off in Turn Handling. |
| `maxSizeForTurnSpeedPenalty` | 16.0 | 16.0 | 16.0 | 16.0 | all | Bigger ships turn slower, measured by the distance in blocks from the centre of mass to the farthest corner of the hull. Past this distance there is no further slowdown, so huge ships don't turn painfully slowly. <br>*Range:* 0.5 or more (blocks) <br>Lower makes big ships turn more like small ones. |
| `stabilizationTorqueConstant` | 15.0 | 15.0 | 15.0 | 15.0 | all | How strongly a ship rights herself to level when she pitches or rolls. Higher snaps her upright faster, and lower lets her lean and rock more. <br>*Range:* 0 or more <br>It works whether or not anyone is at the helm. It also sets how quickly a ship nobody is steering stops spinning. |
| `linearStabilizeMaxAntiVelocity` | 1.0 | 1.0 | 8.0 | 1.0 | all | How hard a ship nobody is steering is braked to a stop. Higher stops her sooner, and 0 lets her drift. <br>*Range:* 0 or more <br>It only acts when nobody is at the helm and nothing else (cruise, a route or a coast-down) is driving her. Airships default to 8 for a firmer brake. |
| `scaledInstability` | 70.0 | 70.0 | 70.0 | 70.0 | all | How much speed weakens the self-levelling, mostly on light ships. Higher lets a fast, light ship lean and rock more, while heavy ships barely notice. <br>*Range:* 0 or more |
| `unscaledInstability` | 0.1 | 0.1 | 0.1 | 0.1 | all | How much speed weakens the self-levelling, whatever the ship weighs. Higher means less levelling at speed. <br>*Range:* 0 or more |
| `linearMassScaling` | 0.0002 | 0.0002 | 0.0001 | 0.0002 | all | How much a ship's weight lengthens her coast-down once W and S are let go. Higher lets heavy ships carry their speed longer. <br>*Range:* 0 or more <br>It sets her default Release cut-off in Speed Handling, never longer than throttleCoastMaxSeconds, and it also affects the brake used when nobody is steering. The file shows these values as 2.0E-4 and 1.0E-4. Airships default to half the boat value, so they settle sooner than a boat of the same weight. |
| `linearBaseMass` | 50.0 | 50.0 | 70.0 | 50.0 | all | The coast-down every ship gets before her weight is added on. Higher gives light ships a longer, gentler coast and a slower run-up to speed. <br>*Range:* above 0 <br>Together with linearMassScaling and linearMaxMass it sets the default Release cut-off. For light ships it also sets the default Ramp time, which throttleRampSeconds caps. |
| `linearMaxMass` | 10000.0 | 10000.0 | 10000.0 | 10000.0 | all | A soft ceiling on the weight-based coast-down. As a ship's weight figure nears this it stops growing, so the heaviest ships don't coast forever. <br>*Range:* above 0 <br>It also affects the brake used when nobody is steering. In practice throttleCoastMaxSeconds usually ends the coast first. |
| `throttleRampSeconds` | 1.5 | 1.5 | 1.5 | 1.5 | all | Roughly how many seconds a held W or S takes to open the throttle, whatever the ship weighs. 0 means at once. <br>*Range:* 0 or more (seconds) <br>The throttle is two thirds open after this time and nearly fully open after three times as long. The same time applies when S, held against her way, swings the throttle from full ahead to nothing. A light ship whose own run-up is quicker keeps hers. This sets the default Ramp time and Brake time in Speed Handling. |
| `throttleHoldSeconds` | 0.0 | 0.0 | 0.0 | 0.0 | all | How long W or S must be held before a ship speeds up past her base speed. A shorter tap only nudges her, and 0 means there is no crawl stage. <br>*Range:* 0 or more (seconds) <br>This is the default Hold time in Speed Handling. |
| `throttleCoastMaxSeconds` | 20.0 | 20.0 | 20.0 | 20.0 | all | The longest a ship takes, by default, to coast to a stop from top speed once W and S are let go with no cruise holding her. 0 means no limit. <br>*Range:* 0 or more (seconds) <br>Light ships whose weight-based coast is quicker keep theirs, and heavy ships stop within this time. It caps the default Release cut-off in Speed Handling, and the default Halt time, which follows it. |
| `throttleAsternDelay` | 0.0 | 0.0 | 0.0 | 0.0 | all | Once S, held against her way, has braked a ship to a stop, how many seconds she waits before going astern. W works the same way when she is going astern, and 0 means she reverses at once. <br>*Range:* 0 or more (seconds) <br>S pressed from a standstill always backs her up at once. This is the default Astern delay in Speed Handling. |
| `linearCasualSpeed` | 3.0 | 3.0 | 3.0 | 3.0 | all | Scales the engine-less speed: a ship without engines makes baseSpeed times this, divided by 3, in m/s. The default of 3 leaves baseSpeed as it is. <br>*Range:* 0 or more |
| `antiVelocityMassRelevance` | 0.8 | 0.8 | 0.8 | 0.8 | all | How much of her momentum a ship nobody is steering keeps, from 0 to 10. Higher means a weaker brake and a longer drift, and 10 means no brake at all. <br>*Range:* 0 to 10 |

### Bookkeeping (`defaultsVersion`)

| Setting | Default | Versions | What it does |
|---|---|---|---|
| `defaultsVersion` | 14 in a newly written file (all versions) | all | Bookkeeping, not a setting. It records which rounds of default changes this file has already been through, so an update can move settings you never touched to their new defaults once and leave your own edits alone. <br>Do not edit or delete it. Deleting or lowering it makes the next launch recheck every past default change, and raising it makes the file skip future ones. |

## Armada recipe and loot files

### Recipe file: `config/vs_eureka_armada_recipes.json`

All of Armada's crafting recipes live in this file. A server owner or modpack can change them, switch them off or add new ones without making a datapack.

**Whose file counts.** Recipes are set up by the server. In multiplayer only the server's copy is used, and players get the recipes from the server. In singleplayer (or when you host a LAN game) your own copy is used.

**When it is read.** The file is created the first time a world or server loads, not when the game starts. After that it is read every time recipes load: when a server starts, when you open a singleplayer world, and when someone runs `/reload` (needs operator, or cheats in singleplayer). Edit, save, then `/reload` to see the change straight away.

If you also have `config/vs_eureka_recipes.json`, that file belongs to the Eureka Ships mod. Armada never reads or changes it.

#### Format

The file is one JSON object. Each key is a recipe id, and each value describes that recipe as a simple 3x3 grid.

```json
{
  "vs_eureka:floater": {
    "type": "shaped",
    "slots": [
      "#minecraft:wooden_slabs", "minecraft:barrel", "#minecraft:wooden_slabs",
      "minecraft:barrel",        "",                 "minecraft:barrel",
      "#minecraft:wooden_slabs", "minecraft:barrel", "#minecraft:wooden_slabs"
    ],
    "result": "vs_eureka:floater",
    "count": 16
  },
  "vs_eureka:ship_bottle": "remove"
}
```

| Field | What it does |
|---|---|
| `type` | `"shaped"` (the default) keeps the layout as written. `"shapeless"` lets the ingredients go anywhere in the grid. |
| `slots` | Required. Exactly 9 entries, read like the crafting grid: 1 to 3 are the top row, 4 to 6 the middle row, 7 to 9 the bottom row. |
| `result` | Required. The item the recipe makes. |
| `count` | How many it makes. Default 1. |
| `group` | Optional. Recipes with the same group share one button in the recipe book. |

A slot can be any of these:

- **An item:** `"minecraft:stick"`. A name without a `namespace:` in front means `minecraft:`, so `"stick"` works too.
- **A tag**, with `#` in front: `"#minecraft:planks"` accepts any item in that tag.
- **A list of choices:** `["minecraft:coal", "minecraft:charcoal"]` accepts any one of them. On 1.21.11 a list can only hold items, not tags, so give a tag a slot of its own. 1.21.1 and 1.20.1 accept tags inside a list.
- **Empty:** `""` or `null`.

A shapeless recipe ignores its empty slots, but `slots` still needs all 9 entries, so fill the unused ones with `""`. In a shaped recipe, empty rows and columns around the shape are trimmed the same way vanilla does it, so a small shape works anywhere in the grid.

JSON has no comments. Any key that starts with `_` is ignored, so `"_note": "anything you like"` is a safe place for a note. Armada rewrites the `_README` key itself, so put your own notes under a different name.

When Armada saves the file, a few characters such as `=` and `'` are written as codes made of a backslash, the letter u and four letters or digits (`=` becomes u003d with a backslash in front). That is normal JSON. You can type the plain characters.

#### Changing, switching off and adding recipes

- **Change a recipe:** edit its entry, save, `/reload`. Updates never overwrite an entry you have edited.
- **Switch a recipe off:** set its value to `"remove"` (or `{ "remove": true }`). The item stays in the game but can't be crafted. Don't delete the entry instead, because a deleted default recipe comes back the next time the file is read. Only the word `"remove"` switches a recipe off. Any other plain value, such as `false`, is ignored without a warning.
- **Add a recipe:** add an entry under any unused id, such as `"mypack:cannon"`. It works alongside all the others.
- **Vanilla and other mods:** this works for any recipe id in the game, not only Armada's. An entry called `"minecraft:lodestone"` replaces vanilla's Lodestone recipe, and `"minecraft:lodestone": "remove"` takes it out.

Example: giving the Cannon a crafting recipe (it has none by default).

```json
"mypack:cannon": {
  "slots": [
    "minecraft:iron_block", "minecraft:iron_block", "minecraft:iron_block",
    "",                     "minecraft:gunpowder",  "",
    "#minecraft:planks",    "",                     "#minecraft:planks"
  ],
  "result": "vs_eureka:cannon"
}
```

#### How updates merge with your edits

Each time the file is read, Armada checks it against the current defaults:

- **Missing default recipes are added** at the end of the file. That is how a recipe for a new item reaches people who already have the file.
- **Untouched old defaults are upgraded.** If an entry still matches an older version's default exactly (so you never edited it), it is swapped for the new default and keeps its place in the file. Since 0.1.3 this applies to two recipes:
  - `vs_eureka:blueprint`: paper + lapis lazuli becomes paper + lapis lazuli + feather.
  - `vs_eureka:ship_bottle`: the old crafting recipe (Eye of Ender over Heart of the Sea over Glass Bottle) becomes `"remove"`, because from 0.1.3 the Ship Bottle is brewed instead.
- **Entries you edited are left exactly as you wrote them**, even when the default has changed.
- **The `_README` note is refreshed.**

Armada only saves the file when one of these steps actually changed something.

#### If something goes wrong

- **One broken entry** (an unknown item, not exactly 9 slots, or no `result`): that entry is skipped with a warning or error in `logs/latest.log`, and every other entry still loads. For Armada's items on 1.21.11 and 1.21.1, the item can't be crafted until you fix it. What happens to the game's own recipe with that id depends on the mistake. A missing `result` or the wrong number of slots leaves it in place (so on 1.20.1 the old Eureka recipe for a helm, the engine, floater, anchor, ballast or a coloured balloon comes back). An unknown item leaves it in place on 1.21.11, but on 1.21.1 and 1.20.1 it leaves no recipe at all under that id.
- **The whole file isn't valid JSON** (for example a missing comma or bracket): Armada logs a warning, uses none of the file and leaves your file alone. On 1.21.11 and 1.21.1, Armada's items then have no crafting recipes until you fix the file and `/reload`. On 1.20.1 only the old Eureka recipes built into the jar work (helms, engine, floater, anchor, ballast and balloons, see below), and everything else, such as blueprints, cannonballs and the Shipwright's Bench, has none. Copying a blueprint keeps working on every version.

#### Version differences

You write the file the same way on 1.21.11, 1.21.1 and 1.20.1. Armada converts each entry into that version's own recipe format. The one exception is lists of choices, which can't hold tags on 1.21.11 (see the slot types above).

- **Pale Oak Ship Helm:** 1.21.11 only, because pale oak doesn't exist in the older versions. 1.21.1 and 1.20.1 ship 8 helm recipes instead of 9.
- **Ship Engine:** on 1.21.11 the middle slot takes any lightning rod (`#minecraft:lightning_rods`, so weathered and waxed rods count). 1.21.1 and 1.20.1 have only one lightning rod and use `minecraft:lightning_rod`.
- **1.20.1 only, old Eureka recipes:** the 1.20.1 jar still contains Eureka's original recipe files, and Minecraft 1.20.1 loads them. Each Armada entry replaces the original with the same id, so normally you never see them. Four of them have no Armada entry, though, so on 1.20.1 they still work and make plain Balloons without the Nether Star: `vs_eureka:balloon_leather` (4 leather in a diamond shape, makes 4), `vs_eureka:balloon_membrane` (4 phantom membranes, makes 32), `vs_eureka:balloon_paper` (4 paper, makes 2) and `vs_eureka:balloon_wool` (4 of any wool, makes 4). To keep only the Nether Star recipe, add all four ids with the value `"remove"`.
- **Moving a file between versions:** a file copied from 1.21.11 to 1.21.1 or 1.20.1 keeps the pale oak helm and the lightning rod tag, and neither exists there. Delete the pale oak helm entry and set the engine's middle slot to `"minecraft:lightning_rod"`, or start over with a fresh file. A file moved the other way, to 1.21.11, gets the pale oak helm added by itself, but the engine keeps the plain lightning rod, and any list with a tag in it has to be split up.

#### Recipes this file doesn't control

- **Copying a blueprint** (`vs_eureka:blueprint_copy`): put one drafted Ship Blueprint and any number of blank ones in the grid, one page per slot, to get that many copies. The original comes back, the same as copying a written book. What it makes depends on the page you put in, so it can't be written as 9 fixed slots. You can still switch it off with `"vs_eureka:blueprint_copy": "remove"`.
- **Ship Bottle:** brewed in a brewing stand, not crafted. Water Bottle + Heart of the Sea makes a Marine Potion, then Marine Potion + Nautilus Shell makes a Ship Bottle.
- **Splash Ship Bottle (0.1.4):** brewed like any splash potion. Ship Bottle + Gunpowder makes a Splash Ship Bottle, and so does Marine Splash Potion + Nautilus Shell. A Ship Bottle goes into the brewing stand's bottle slots by hand, by shift-click or from a hopper at the side, one per slot. A marked Ship Bottle comes out unmarked. Recipe viewers such as EMI, JEI and REI don't show these brews.
- **Marine potions (0.1.4):** brewed in a brewing stand like vanilla potions. Marine Potion + Magma Cream makes Marine Fire Resistance, and Marine Fire Resistance + Fermented Spider Eye makes the Marine Thawing Potion. Redstone makes either last 8 minutes instead of 3, and the longer one keeps the same name. Marine Potion + Turtle Scute (called Scute on 1.20.1) makes the Marine Defense Potion: Redstone makes it last 8 minutes, Glowstone Dust makes it level II (2 minutes), and unlike vanilla a level II one still takes Redstone (and a long one still takes Glowstone) for a 4 minute level II. All of them keep the same name. Gunpowder turns any of them into its splash form (Splash Potion of Marine Fire Resistance, Splash Potion of Marine Thawing, Splash Potion of Marine Defense), and Dragon's Breath turns a splash one into its lingering form (Lingering Potion of Marine Fire Resistance, Lingering Potion of Marine Thawing, Lingering Potion of Marine Defense), as in vanilla. What they do: see "Marine potions" under In-game settings.
- **Cannon:** has no crafting recipe by default. You find Cannons in pirate ship loot (see the loot file below).

#### Default recipes

Grids are read top row / middle row / bottom row, left to right. "Any" means a tag or a list of choices.

| Recipe id | Makes | Grid |
|---|---|---|
| `vs_eureka:<wood>_ship_helm` (oak, spruce, birch, pale_oak *(1.21.11 only)*, jungle, acacia, dark_oak, crimson, warped) | 1 Ship Helm of that wood | iron bars, fence, iron bars / fence, Heart of the Sea, fence / slab, lodestone, slab. The fence and slab are the helm's own wood. |
| `vs_eureka:engine` | 1 Ship Engine | 3 smooth stone / blast furnace, lightning rod, any glass pane (clear or stained) / iron block, iron block, iron trapdoor |
| `vs_eureka:floater` | 16 Floaters | any wooden slab, barrel, slab / barrel, empty, barrel / slab, barrel, slab |
| `vs_eureka:anchor` | 1 Anchor | lead, iron ingot, lead / empty, iron ingot, empty / iron ingot, iron block, iron ingot |
| `vs_eureka:shipwrights_bench` | 1 Shipwright's Bench | grindstone, any anvil (chipped or damaged is fine), crafting table / stonecutter, cartography table, smithing table / 3 of any planks. Set it to `"remove"` to make the bench something players can only find. |
| `vs_eureka:ballast` | 8 Ballast | stone, cobblestone, stone / cobblestone, empty, cobblestone / stone, cobblestone, stone |
| `vs_eureka:balloon` | 10 Balloons | leather, phantom membrane, leather / membrane, Nether Star, membrane / leather, membrane, leather |
| `vs_eureka:<colour>_balloon` (white, light_gray, gray, black, red, orange, yellow, lime, green, light_blue, cyan, blue, purple, magenta, pink, brown) | 1 Balloon of that colour | shapeless: any balloon + that dye |
| `vs_eureka:ship_bottle` | nothing (`"remove"`) | Brewed instead (see above). Write a recipe here to bring crafting back. |
| `vs_eureka:blueprint` | 1 blank Ship Blueprint | shapeless: paper + lapis lazuli + feather |
| `vs_eureka:lapis_lazuli_from_heart_of_the_sea` | 4 Lapis Lazuli | shapeless: 1 Heart of the Sea. One way only, hearts can't be crafted. |
| `vs_eureka:copper_cannonball` | 8 | iron nugget, copper ingot, iron nugget / 3 copper ingots / iron nugget, copper ingot, iron nugget |
| `vs_eureka:iron_cannonball` | 8 | same shape: iron ingots with iron nuggets in the corners |
| `vs_eureka:gold_cannonball` | 8 | same shape: gold ingots with gold nuggets in the corners |
| `vs_eureka:netherite_cannonball` | 8 | same shape: netherite ingots with raw gold in the corners |
| `vs_eureka:steel_cannonball` | 8 | coal or charcoal, raw iron, coal or charcoal / raw iron, iron ingot, iron ingot / coal or charcoal, iron ingot, iron ingot |
| `vs_eureka:explosive_<metal>_cannonball` | 4 | raw metal, filler, filler / filler, ball, ball / filler, ball, ball. The filler is gunpowder, and each ball slot takes one plain cannonball of that metal (4 in all). |
| `vs_eureka:incendiary_<metal>_cannonball` | 4 | same shape, blaze powder as the filler |
| `vs_eureka:armor_piercing_<metal>_cannonball` | 4 | same shape, diamonds as the filler |
| `vs_eureka:emerald_<metal>_cannonball` | 4 | same shape, emeralds as the filler (0.1.5) |

The four charged rounds come in five metals each (copper, iron, steel, gold, netherite), which makes 20 recipes. The "raw metal" slot is raw copper for copper, raw iron for iron and steel, raw gold for gold, and netherite scrap for netherite.

In total: 59 entries on 1.21.11 (58 recipes and 1 `"remove"`), and 58 on 1.21.1 and 1.20.1.

---

### Loot file: `config/vs_eureka_armada_loottable.json`

This file holds what pirate ships carry in their chests and barrels, the ready-drafted blueprints a lucky find can hold, and every Crewman trade. All of it happens on the server, so in multiplayer only the server's copy counts. In singleplayer your own copy is used.

**When it is read.** Once, when the game or server starts. The file is created on the first start. `/reload` doesn't re-read this file, so after editing it, restart the server (or the game, in singleplayer).

- **Pirate holds** are filled once, when a newly spawned pirate ship first loads. Ships that are already stocked keep what they have, so an edit only shows up on pirate ships that spawn after the restart. Parts of a big ship that weren't loaded yet are filled once they load.
- **Crewman offers** are rolled when a Crewman takes the job or reaches a new level. Offers he already has don't change.

After a successful load, Armada saves the file again in its own layout. When it saves, table entries and Crewman trades leave out any field that is at its default value (a `weight` of 10, for example), and any key it doesn't recognise is dropped. So a misspelled key name is silently ignored and disappears after a restart. A misspelled container or table name is different: it stays in the file, but nothing uses it. If an edit seems to do nothing, check that it is still in the file.

#### How a container is filled

1. The container is emptied first.
2. It gets a random number of rolls, between `rollsMin` and `rollsMax`.
3. Each roll is one draw from a single pool made of every table the container has switched on. An entry's chance is its `weight` divided by the total weight of the pool. An entry with no weight counts as 10, and an entry with a weight of 0 or less is never drawn.
4. The items go into random slots. If the container fills up, the rest is lost.

A double chest is filled as one big container, not as two small ones.

#### `containers`

```json
"containers": {
  "single_chest": { "rollsMin": 5, "rollsMax": 16, "tables": { "eureka": true, "common": false, "weapons": false, "food": false } },
  "double_chest": { "rollsMin": 9, "rollsMax": 28, "tables": { "eureka": true, "common": false, "weapons": false, "food": false } },
  "barrel":       { "rollsMin": 8, "rollsMax": 20, "tables": { "eureka": false, "common": false, "weapons": false, "food": true } }
}
```

| Key | What it does |
|---|---|
| `single_chest`, `double_chest`, `barrel` | The three kinds of container a pirate ship can carry. These names are fixed. Other names are ignored. |
| `rollsMin` | The fewest rolls the container gets. Raise it for fuller holds. If you leave it out, it is 3. |
| `rollsMax` | The most rolls the container gets. If you leave it out, it is 5. Set it to 0 to leave that kind of container empty. If it is above 0 but lower than `rollsMin`, the container gets exactly `rollsMin` rolls. |
| `tables` | Table name followed by `true` or `false`. Every table set to `true` adds all its entries straight into this container's pool. |

By default the chests only switch on `eureka`. They still get common goods and weapons, because the eureka table has entries that pass a roll on to those tables (weights 70 and 8). Setting `"common": true` on a chest adds the common table's 32 entries directly as well, which makes common goods much more frequent.

#### `tables`

Each table is a list of entries. You can add entries, remove them, change their weights, and create new tables. A new table is used as soon as a container or a `table` entry names it.

```json
"my_extras": [
  { "item": "minecraft:spyglass", "weight": 4 },
  { "type": "pool", "items": ["minecraft:map", "minecraft:compass"], "countMax": 2 },
  { "type": "table", "table": "weapons", "weight": 8 },
  { "item": "minecraft:diamond_sword", "weight": 10, "enchantRandomly": true, "enchantLevelMin": 20, "enchantLevelMax": 39, "treasureAllowed": true },
  { "item": "minecraft:fishing_rod", "weight": 6, "enchantments": [ { "id": "minecraft:lure", "level": 3 } ] }
]
```

Entry types (`type`):

| Type | What a roll on it gives |
|---|---|
| `item` (the default) | The item named in `item`. |
| `pool` | One item picked at random from `items`, each equally likely. The default balloon colours and helm woods work this way. |
| `table` | Passes the roll on to the table named in `table`, which then draws one of its own entries. |
| `cannonball` | Cannonballs. First a metal is picked by `metalWeights`, then there is an `effectChance` that the round is charged, with the charge picked by `effectWeights`. |
| `blueprint` | Blank Ship Blueprints. In a double chest, there is a `specialChance` that the roll gives one ready-drafted ship blueprint instead (see Commissions). |

Entry fields:

| Field | What it does |
|---|---|
| `item` | The item id, for an `item` entry. |
| `items` | The list to pick from, for a `pool` entry. |
| `table` | The table to pass the roll to, for a `table` entry. |
| `weight` | The entry's share of the draw. Default 10. Double it and the entry comes up about twice as often. |
| `countMin` / `countMax` | The smallest and largest stack a roll gives. Default 1 and 1. For a `blueprint` entry, this is the number of blank pages. A `table` entry ignores it, because the entry it lands on sets the count. |
| `metalWeights` | Cannonball only. The weight of each metal: `copper`, `iron`, `steel`, `gold`, `netherite`. |
| `effectChance` | Cannonball only. The chance from 0 to 1 that the round is charged. Default 0, which means always plain. |
| `effectWeights` | Cannonball only. The weight of each charge: `explosive`, `incendiary`, `armor_piercing`, and from 0.1.5 `emerald` (not enchanted, and not in the defaults). |
| `specialChance` | Blueprint only. The chance from 0 to 1 that the roll gives one ready-drafted ship instead of blank pages. Default 0. The blueprint entry in the default eureka table uses 0.2. Only used in double chests. |
| `enchantRandomly` | `true` enchants the item at random, the same way end city loot is enchanted. A plain book becomes an enchanted book. |
| `enchantLevelMin` / `enchantLevelMax` | How strong the random enchanting is. Default 20 and 30. It works like enchanting table levels, where 30 is the table's best, and higher numbers give stronger enchantments. |
| `treasureAllowed` | `true` also allows treasure enchantments such as Mending, and curses. |
| `enchantments` | A fixed list of enchantments put on the item, written as `{ "id": "minecraft:lure", "level": 3 }`. For a fixed enchanted book, use `minecraft:enchanted_book` as the item. A plain book is only turned into one for you on 1.20.1. |

An item that doesn't exist (a typo, or a mod that isn't installed) is skipped with a warning in `logs/latest.log`, and that roll gives nothing. A `table` entry that names a missing table also gives nothing. Tables can pass a roll on at most 4 times in a row. After that the roll gives nothing, so a table that names itself can't loop forever.

Write every id in lowercase with no spaces, as the defaults do. An id with a capital letter or a space isn't a valid id at all, and instead of being skipped it can crash the game.

#### Commissions: `commissionTemplatePool` and `specialBlueprintName`

When a `blueprint` entry is drawn in a **double chest**, its `specialChance` (0.2 in the default table, so 1 in 5) can turn the roll into a **commission**: one blueprint already drafted with a whole ship, which a Shipwright can build. Single chests and barrels only ever give blank pages.

- `commissionTemplatePool` lists the ships a commission can be. Each line is `"name*weight"`. A higher weight comes up more often, and a name without `*weight` counts as 1. Names are written without the `vs_eureka:` prefix (a name with a prefix is skipped). They can be the pirate ships bundled with Armada, ships a datapack adds under the `vs_eureka` namespace, or a ship an operator saved in the world with `/vs template save`.
- You get a civilian copy of the ship, with no crew and a plain wheel. A commission is never a copy of the ship it was found on.
- A name that doesn't match any ship is skipped. If no name is left, the roll gives blank pages instead.
- `specialBlueprintName` is the gold name the commissioned page carries. Default `"Captain's Commission"`.

#### Crewman trades: `crewmanTrades`

The levels are the keys `"1"` to `"5"` (Novice, Apprentice, Journeyman, Expert, Master). Each level is a weighted list. At each level a Crewman draws two offers by weight. When he can, he skips an offer that would hand you the same item as one of his current offers already does. Every buy offer pays out emeralds, so once he has one buy offer he almost never gets another, and he rarely carries two Heart of the Sea or two engine offers.

```json
"4": [
  { "type": "buy", "item": "minecraft:prismarine_crystals", "count": 6, "weight": 25.0, "xp": 15 },
  { "item": "minecraft:heart_of_the_sea", "emeralds": 6, "emeraldsMax": 12, "currency": "minecraft:lapis_lazuli", "weight": 6.4, "maxUses": 2, "xp": 15 }
]
```

| Field | What it does |
|---|---|
| `type` | `sell` (the default): you pay and get the item. `buy`: you hand over the item and get paid. `balloon`: you pay and get one Balloon in a random colour, each of the 17 equally likely. |
| `item` | The item id. It is what you receive in a sell, and what you hand over in a buy. |
| `count` | How many of the item. Default 1. A balloon offer always gives one. |
| `emeralds` | The price. Default 1. It is counted in the `currency` item, which doesn't have to be emeralds. |
| `emeraldsMax` | If this is higher than `emeralds`, each new offer asks a random price between the two. If you leave it out, the price is fixed. |
| `currency` | The item the price is paid in. Default `minecraft:emerald`. An id that doesn't exist falls back to emeralds. |
| `weight` | How often this offer turns up compared with the others at its level. Default 10. A weight of 0 or less removes the offer. |
| `maxUses` | How many trades before the Crewman has to restock. Default 12. |
| `xp` | Trading experience the Crewman earns per trade. Default 5. |

Delete an entry to remove that trade completely, balloons included. A level with no entries gives no Armada offers. An entry naming an item that doesn't exist is skipped.

#### How updates merge with your edits

This file works differently from the recipe file. It has five sections: `containers`, `tables`, `crewmanTrades`, `commissionTemplatePool` and `specialBlueprintName`. A section that is in your file is used exactly as written and replaces the default completely. A section that is missing is filled in with the defaults and saved.

- **New defaults from an update don't reach a section you already have.** To pick up the current defaults for one section, delete that section (its key and value) and restart. It is written back fresh, and the other sections are untouched.
- **Keep everything you want when you edit a section.** For example, if you leave the `barrel` container out of `containers`, barrels on pirate ships are no longer stocked at all.
- **The one automatic upgrade (0.1.3):** if your Expert or Master Crewman still has the old Heart of the Sea offer exactly as it shipped (32 emeralds at Expert, 24 at Master), it is replaced by the new pair: 6 to 12 lapis lazuli, or 3 to 6 emeralds. An offer you edited is kept.

#### If something goes wrong

The file is read strictly. Any of these makes the load fail: a JSON mistake such as a missing comma, a stray `}`, the same key written twice, anything after the final `}`, a file that isn't one JSON object, a value of the wrong kind (text where a number belongs, for example), or `null` or `""` where a number or `true`/`false` belongs. When that happens, Armada logs a warning in `logs/latest.log`, uses the built-in defaults for whatever it couldn't read, and doesn't touch your file, even later in the same session. Fix the file and restart.

A misspelled key name is not an error. It is ignored and dropped the next time the file is saved.

#### Default loot

**Containers**

| Container | Rolls | Tables switched on |
|---|---|---|
| `single_chest` | 5 to 16 | `eureka` |
| `double_chest` | 9 to 28 | `eureka` (the only container where commissions can turn up) |
| `barrel` | 8 to 20 | `food` |

**`eureka` table** (total weight 185)

| Entry | Gives | Weight | Chance per roll |
|---|---|---|---|
| Cannon | 1 | 2 | 1.1% |
| Balloon (pool of all 17 colours, plain included) | 3 to 18 of one colour | 5 | 2.7% |
| Ship Bottle | 1 to 4 | 5 | 2.7% |
| Ship Helm (pool of all 9 woods) | 1 | 10 | 5.4% |
| Cannonballs | 1 to 18 | 17.5 | 9.5% |
| Ship Engine | 1 to 5 | 12.5 | 6.8% |
| Blueprint | 1 to 8 blank pages, or 1 commission (20% of the time, double chests only) | 15 | 8.1% |
| Floater or Ballast (pool) | 1 to 28 | 30 | 16.2% |
| Heart of the Sea | 1 to 3 | 10 | 5.4% |
| Roll on the `common` table | see below | 70 | 37.8% |
| Roll on the `weapons` table | see below | 8 | 4.3% |

Cannonball metal: copper 40, iron 30, steel 15, gold 10, netherite 5. A round has a 15% chance to be charged: explosive 5, incendiary 3, armor-piercing 2.

**`common` table:** 32 entries, all at weight 10, so each has about a 3.1% chance whenever this table is rolled.

- Planks, 4 to 32, in 12 woods: oak, spruce, birch, jungle, acacia, dark oak, mangrove, cherry, pale oak, bamboo, crimson, warped.
- Logs, 2 to 16, in 9 woods: oak, spruce, birch, jungle, acacia, dark oak, mangrove, cherry, pale oak.
- Torches 4 to 24. Iron, copper and gold ingots 1 to 8 each. Diamonds, emeralds and amethyst shards 1 to 4 each.
- Gunpowder 1 to 48, coal 1 to 52, buckets 1 to 4, string 1 to 16.

**`food` table** (total weight 398)

- 37 everyday items at weight 10 each (about 2.5% each): milk bucket, wheat, bread, raw and cooked cod, salmon, beef, porkchop, mutton and chicken, apple, carrot, potato, baked potato, beetroot, melon slice, sweet berries, dried kelp, cookie, pumpkin, pumpkin pie, mushroom stew, beetroot soup, rabbit stew, bowl, glass bottle, honey bottle, egg, and wheat, pumpkin, melon and beetroot seeds.
- The special finds: Golden Carrot 1 to 4 (weight 15, about 3.8%), Golden Apple 1 to 2 (weight 10, about 2.5%), Enchanted Golden Apple 1 (weight 3, about 0.75%).

**`weapons` table** (total weight 153)

| Item | Weight | Enchanting |
|---|---|---|
| Diamond sword | 10 | power 20 to 39, treasure and curses allowed |
| Diamond axe, Diamond pickaxe | 8 each | power 20 to 39, treasure and curses allowed |
| Diamond shovel, helmet, chestplate, leggings, boots | 6 each | power 20 to 39, treasure and curses allowed |
| Iron sword | 12 | power 15 to 25 |
| Iron helmet, chestplate, leggings, boots | 10 each | power 15 to 25 |
| Bow, Crossbow | 10 each | power 20 to 30, treasure and curses allowed |
| Trident | 3 | power 20 to 39, treasure and curses allowed |
| Book (becomes an enchanted book) | 12 | power 20 to 30, treasure and curses allowed |
| Fishing rod | 6 | always Lure III |
| Diamond horse armor | 4 | none |

**Commission pool** (1.21.11 and 1.21.1). The weights add up to 100, so each is its percent of commissions.

| Ship | Weight |
|---|---|
| `pirate/pillager-pirate-small1`, `small2`, `small3` | 22, 20, 18 |
| `pirate/pillager-pirate-medium1`, `medium2`, `medium3` | 11, 10, 9 |
| `pirate/pillager-pirate-large1`, `large2`, `large3` | 4, 3, 2 |
| `pirate/ashenpearl` (the Ashen Pearl) | 1 |

**Default Crewman trades**

| Level | Offer | Price | Weight | Uses | XP |
|---|---|---|---|---|---|
| 1 Novice | Buys 32 Kelp | pays 1 emerald | 20 | 16 | 2 |
| 1 Novice | Buys 20 String | pays 1 emerald | 20 | 16 | 2 |
| 1 Novice | Sells 4 Floaters | 1 emerald | 30 | 16 | 1 |
| 1 Novice | Sells 1 Ballast | 2 emeralds | 30 | 12 | 1 |
| 2 Apprentice | Buys 16 Coal | pays 1 emerald | 25 | 16 | 5 |
| 2 Apprentice | Sells 1 Anchor | 12 emeralds | 15 | 5 | 5 |
| 2 Apprentice | Sells 1 Balloon (random colour) | 6 emeralds | 20 | 8 | 5 |
| 3 Journeyman | Buys 8 Copper Ingots | pays 1 emerald | 25 | 12 | 10 |
| 3 Journeyman | Sells 1 Ship Engine | 20 emeralds | 10 | 4 | 10 |
| 3 Journeyman | Sells 1 Balloon (random colour) | 8 emeralds | 15 | 6 | 10 |
| 4 Expert | Buys 6 Prismarine Crystals | pays 1 emerald | 25 | 12 | 15 |
| 4 Expert | Sells 1 Oak Ship Helm | 24 emeralds | 12 | 3 | 15 |
| 4 Expert | Sells 1 Heart of the Sea | 6 to 12 lapis lazuli | 6.4 | 2 | 15 |
| 4 Expert | Sells 1 Heart of the Sea | 3 to 6 emeralds | 1.6 | 2 | 15 |
| 5 Master | Sells 1 Heart of the Sea | 6 to 12 lapis lazuli | 9.6 | 3 | 30 |
| 5 Master | Sells 1 Heart of the Sea | 3 to 6 emeralds | 2.4 | 3 | 30 |
| 5 Master | Sells 2 Ship Engines | 32 emeralds | 15 | 3 | 30 |
| 5 Master | Sells 1 Balloon (random colour) | 12 emeralds | 20 | 4 | 30 |

#### Version differences

- **1.20.1:** `commissionTemplatePool` is empty by default, so on 1.20.1 the blueprint's special roll always gives blank pages. The Ashen Pearl is a 1.21.x ship.
- **1.21.1 and 1.20.1:** the default tables still list pale oak items, which don't exist in those versions: `minecraft:pale_oak_planks` and `minecraft:pale_oak_log` in `common`, and `vs_eureka:pale_oak_ship_helm` in the eureka table's helm pool. A roll that lands on one of them gives nothing and logs a warning. Delete those three ids if you want every roll to pay out.
- **Fixed enchantments on a book:** only 1.20.1 turns a plain book into an enchanted book for you (see `enchantments` above).
- Everything else, including the file layout, the default weights and the Crewman trades, is the same on all three versions.

---

*Generated from the Eureka Armada 0.1.5 and VS2 v3.3.5 source and checked line by line against it. If something here doesn't match the game, please open an issue.*
