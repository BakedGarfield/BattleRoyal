# Wevelgem Battle Royale — v0.1.1 (development version)

Server-side Fabric mod intended for Minecraft Java 26.3. Players bring their own equipment, join using a configured block or `/br join`, drop into an isolated arena with Slow Falling, and fight until one remains. No client-side mod required for vanilla clients using the normal game protocol. Custom items from other mods can still have their own client requirements.

## Build and installation

1. Extract this ZIP into a new GitHub repository. Upload the contents of the folder, including `.github/workflows/build.yml`, to the root of the repository (not inside an extra folder).
2. In GitHub, open **Actions → Build Fabric mod → Run workflow** (or push a commit to trigger it).
3. If the build is green, download the `WevelgemBattleRoyale` artifact, extract the `.jar`, and put it into the `mods` directory of a **test server** first.
4. The build targets Minecraft 26.3, Java 25, Fabric Loader 0.20.1, Fabric API 0.165.0+26.3 and Loom 1.19.3. Use a matching server installation; update an older loader if required. The server must have PvP enabled.
5. Back up your complete server (worlds, playerdata, config, mods) before installation. Restart. A config file is created in `config/wevelgem-battle-royale.json`.

Local build: install JDK 25 and Gradle 9.8.0 and run `gradle --no-daemon build`. Output: `build/libs/wevelgem-battle-royale-0.1.1.jar` (not the sources jar).

**Build status:** The independent Java rule tests pass. No Fabric dependencies or Java 25 compiler are available in the creation environment, so this project has not been compiled against Minecraft, launched or multiplayer-tested. The ZIP is source code, not an installed or validated mod. Review GitHub Actions errors, then run all tests below before deploying. In particular, test compatibility with Worlds, lobby/login plugins, and inventory switching. No guarantee against inventory loss or duplication until integration-tested.

## Arena

The bundled dimension resource is `wevelgembattle:arena`. It is a separate flat world with ground around Y=64. Spawn points are at Y=115 by default (or above the local surface), distributed around a ring. Confirm the dimension exists after restarting: as OP, run:

```
/execute in wevelgembattle:arena run tp @s 0 70 0
```

If it does not exist in an existing server save, install the provided `WevelgemBattleRoyale-arena-datapack.zip` in the main world's `datapacks` directory, then fully restart (not just reload). Alternatively, use Worlds to create a dedicated arena and set its **actual dimension ID** in `arenaDimension`. Do not point it at a populated world, lobby, Overworld, Nether, or End. The mod removes non-player entities in the loaded arena during cleanup, and journals player-placed cobwebs/shulkers for deletion. Do not keep NPCs, mobs, item frames, armor stands, permanent items, force-loaded chunks or player-accessible permanent containers in that dedicated dimension. Do not expose it through other teleport portals or commands. The first generation of the forced arena chunks may take time; pre-generate on a test server if necessary.

An OP in Creative can build in the arena while no round or cleanup is active. Leave before starting a match. Keep the arena free from portals, fire, explosives, permanent shulkers, containers and traps which can alter blocks. The arena only supports a protected map with temporary shulker/cobweb placements, not unrestricted terrain building. This is intentional to reduce persistent storage and duplication risks. Normal item use, weapons, armor, consumables, totems, and shulkers should work, subject to the restrictions. Existing vanilla interactions and other mods are not comprehensively sandboxed; do not allow untrusted plugins to teleport participants, change their inventories, or grant rewards during a round.

## Set up the join block

In the survival world, place a player head, button or any block you want as the entry point. Look at its coordinates (F3 targeted block), then run as OP, in that dimension:

```
/br setjoin 100 65 200
```

Replace the three example coordinates with those of the actual block. A player's right click on that exact block queues only that player. The join location is stored in the config. Alternatively, a player can run `/br join` directly; an NPC configured to run that command **as the clicking player** can also use it. The mod uses the player's currently loaded inventory; if your lobby has a separate inventory, put the join point in survival instead of the lobby.

## Updating from v0.1.0

Stop the server after the previous match has ended and cleanup is complete. Replace the old JAR with the new build. In an existing `config/wevelgem-battle-royale.json`, set `"countdownSeconds": 90` and optionally remove `maxMatchSeconds` (the new version ignores it). Preserve all other settings. `/br start` remains an administrator override that starts immediately.

## Gameplay

- Minimum two valid players, maximum sixteen, ninety-second (1 minute 30 seconds) countdown. Queue remains outside the arena. The mod validates again at the actual start, then takes a per-player snapshot before teleporting.
- Players spawn high in the arena; PvP/damage is disabled while landing. After everyone lands (or the configured drop timeout), combat begins. An actionbar reports remaining players and zone size. The zone shrinks from a radius of 48 to 12 blocks by default. Crossing the hard boundary eliminates the player. Staying outside the shrinking zone costs health.
- Lethal combat is intercepted at the real `ServerPlayer.die` call (designed to preserve vanilla totem activation); an eliminated player returns to their saved position and original inventory. The last surviving participant wins. No extra item reward is provided. There is no maximum combat duration; the match continues until one or no participants remain, or an administrator stops it. The final safe zone remains active.
- `/br leave` while queued cancels participation; while fighting it counts as elimination. A disconnect counts as elimination, and the original inventory is restored on the next login. A server crash leaves the snapshots active; reconnect to recover, then an OP must run `/br cleanup` to reopen the arena.
- The snapshot includes every vanilla inventory slot (hotbar, armor, offhand), full item data (including nested shulkers), selected slot, position/dimension, XP, health, absorption, hunger, saturation and active effects. Data is encoded using the game's item/effect codecs as SNBT strings, not just item IDs. Round inventory is discarded rather than merged on return. Backups are retained in an archive. Ender chest contents are neither copied nor touched; access is blocked in the arena. Mod-added external inventory slots are not supported.
- Commands other than `/br leave` and `/br status` are intended to be blocked for active participants to prevent `/home`, `/lobby`, shop commands, etc. The guard covers the vanilla command dispatcher. Commands triggered by external mods without the vanilla dispatcher may need their own integration restrictions.
- Temporary shulker/cobweb placements are recorded on disk and cleaned at the end, together with non-player entities in loaded chunks. The arena is locked during cleanup. After a crash, cleanup is deliberately admin-initiated. Do not change arena geometry/dimension until the previous round has been cleaned. A dirty marker is retained on cleanup errors.

## Entry rules (per player, combined across every inventory slot)

| Item | Maximum |
| --- | ---: |
| Ender Chest | Forbidden |
| Elytra (including equipped) | Forbidden |
| Breeze Rod | Forbidden |
| Golden Apple / Enchanted Golden Apple combined | 2 |
| Diamond Apple (custom/modded item) | 64 |
| Shulker Boxes, all 17 colors/types combined | 2 |
| Wind Charge | 64 |
| Bottle o' Enchanting | 64 |
| Totem of Undying | 1 |
| Cobweb | 64 |

Diamond Apple is not a vanilla item. The default matches any actual registry identifier ending in `:diamond_apple`. Set `diamondAppleIds` to the exact identifier of your server's modded item (e.g. `yourmod:diamond_apple`). If the custom apple is merely a renamed/retextured vanilla item, it needs a separate component-based matcher; the default cannot identify it reliably. The golden apple limit is shared by normal and enchanted versions, as a conservative default because their individual limits were not specified.

All vanilla `CONTAINER`, `BUNDLE_CONTENTS` and `CHARGED_PROJECTILES` item components are scanned recursively. For instance, 40 Wind Charges in inventory + 30 in shulker = 70 total, 6 over the limit. Counts include colored shulkers and boxes nested in other supported containers. Items with custom non-vanilla storage components need a dedicated integration. A pathological or unreadable nested inventory fails closed. Limits apply at admission; they are not continuous limits on loot picked up or crafted during the round. Forbidden items cannot be used in the arena; the map must not supply them as loot. Shulker use is permitted, except when the map cannot safely record a placement.

The rejected player's actionbar and private chat show exactly which rules were exceeded. Other players do not receive those messages.

## Commands

| Command | Who | Use |
| --- | --- | --- |
| `/br join` | Everyone | Join the next round |
| `/br leave` | Everyone | Leave queue or forfeit |
| `/br status` | Everyone | View queue and active count |
| `/br setjoin <x> <y> <z>` | OP, in-game | Set right-click entry block in current dimension |
| `/br start` | OP/console | Start once minimum players queued |
| `/br stop` | OP/console | Abort and restore players |
| `/br cleanup` | OP/console | Clean a stopped or dirty arena, then reopen |

Edit `config/wevelgem-battle-royale.json` while the server is stopped. See `examples/` for the defaults. Restart to load changes. Keep `arenaDimension`, `centerX`, `centerZ` and `radius` unchanged while a dirty journal exists.

## Backup storage

Inside the main world folder: `wevelgem-battle-royale/active/<uuid>.json` contains the pending inventory recovery. `archive/` holds completed recovery snapshots. `dirty.json` identifies a round requiring arena cleanup, and `placed.json` contains temporary placement positions. **Never delete active snapshots to clear a problem.** Archive files are sensitive server inventory data and should be access restricted. Keep full server backups independently. If a player's original dimension is unavailable, the recovery stays pending until the dimension is restored. Never manually replace an inventory from an archive while an active snapshot can still restore it.

## Acceptance tests (on a clone of the server)

1. Build with GitHub Actions; launch a test server with the resulting JAR and verify that the dimension loads and `/br status` works.
2. Test the entry block and `/br join` as a non-OP player. Confirm two players trigger a countdown and invalid players never teleport.
3. Place forbidden Elytra in an armor slot, Ender Chest and Breeze Rod in different shulkers, and one of the forbidden items in a bundle inside a shulker. Verify all appear in the private rejection message. Verify another player sees nothing.
4. Test every cap at exactly the limit and one above. Test multiple colors of shulker boxes; test 40 + 30 Wind Charges split between inventory and shulker. Test changing items after joining but before countdown ends.
5. Bring named and enchanted equipment, armor, a damaged item, food, XP bottles, a totem, bundles and two filled shulkers. Screenshot inventories and XP before joining. Confirm both land safely; use the totem and verify it saves the player once. Verify PvP begins only after landing.
6. Use food, wind charges, XP bottles, durability, and place a shulker/cobweb. Have one player die and the other win. Verify both inventories match the original exactly, including nested contents, stack sizes, armor, offhand, selected slot, XP and original position. Check no round loot is retained.
7. Disconnect during combat, reconnect; repeat with `/br leave`, `/br stop`, and a full forced server stop during combat. Confirm recovery after restart. Run `/br cleanup`; check that no placed shulkers/cobwebs or items remain. Test two consecutive rounds.
8. Check /home, /lobby, shops, portal access, shulker interaction, item dropping, inventory switching, any extra modded storage, and attempts to reach the arena as a nonparticipant. Verify Worlds and your lobby manager cannot override the restored inventory after a delayed tick. If they do, do not deploy until the integration is fixed.

The independent rule test can be run without Fabric using `javac -d out src/main/java/be/wevelgem/battleroyale/Rules.java tests/RulesTest.java` and `java -cp out be.wevelgem.battleroyale.RulesTest`. This checks count grouping and default limits only; it is not an in-game test.
