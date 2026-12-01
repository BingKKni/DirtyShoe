<p align="center"><img src="banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <b>English</b> | <a href="README_ZH.md">简体中文</a>
</p>

**DirtyShoe** is a lightweight visual immersion mod with optional server-side multiplayer synchronization that makes your feet, legs, boots, and leggings gradually get dirty as you explore the world — and lets you wash them clean again!

## Features

- **Natural Foot & Leg Dirt** — Walking and running around the world naturally builds up dust and dirt starting from the bottom of your shoes and slowly spreading upward.
- **Terrain & Weather Matter** — Dusty, muddy, or rough ground gets you dirty faster than smooth surfaces or glass. Rain, snow, and wet conditions make dirt stick more easily, while dry environments like the Nether keep you cleaner.
- **Armor Protection & Memory** — Boots and leggings catch dirt first before it reaches your skin. Modded worlds persist each piece's dirt, including equipment stored in chests across restarts; client-only servers use the bounded session memory rules below.
- **Wash It Off** — Moving through clean water, snow, powder snow, or lava gradually rinses the dirt away. Watch out for murky swamp water, though — wading in it will leave stains instead!
- **Wet & Dry Indicators** — Subtle visual status icons appear on your HUD and inventory screen without changing vanilla gameplay attributes. Wet/dry state is persisted and synchronized when a modded server is present.
- **Client-Only or Synchronized Multiplayer** — Join unmodded/plugin servers without requiring a server mod, or install on both sides for shared player visuals and persistent armor ownership-independent dirt.

## Persistence & Multiplayer

- **Singleplayer and modded multiplayer:** skin dirt, full wet/dry state and armor dirt survive restarts. Each world has its own `<world>/dirtyshoe/` directory (`players/<uuid>.dat` and `armor.dat`), with no data shared between worlds. Armor stored in chests retains its dirt after restarting. Only vanilla-compatible `dirtyshoe_id` string metadata is added to equipment; no custom blocks, items, entities, effects or component types are registered. Removing the mod leaves the world loadable; its sidecar files and extra item metadata are ignored by vanilla.
- **Unmodded/plugin servers:** client-local data lives in `<gameDir>/dirtyshoe/servers/<sha256(normalizedServerKey)>/<uuid>.dat`, isolated by normalized server address (including port). Reconnecting restores skin, wet/dry state and equipped boots/leggings only when their item signatures match (ignoring durability and `dirtyshoe_id`). Unequipped inventory armor does not survive sessions.
- **Client-only armor memory:** inventory moves and taking armor back before closing an external container preserve dirt. Closing that container resets armor left inside. Dropped armor retains dirt only when picked up by yourself in the same session/dimension while its chunk remains loaded and the entity remains tracked; another player's pickup or loss of tracking resets it. Dimension/world changes clear unequipped, container and dropped-item history but preserve currently equipped armor. Disconnecting saves only equipped armor snapshots.
- **LAN hosts, official modded servers and hybrid servers:** use the same server core for two-way sync, mutually visible player appearances and dirty armor inheritance across players, with authoritative armor hydration preventing empty-upload overwrite races. Every real joining player must install a compatible DirtyShoe; missing/invalid play-stage handshakes are rejected after 100 ticks (5 seconds), while FakePlayers are exempt. A modded client can still join an unmodded host and fall back to client-only mode.
- **Hybrid compatibility targets:** Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo, on their respective supported Minecraft/loader versions (not every hybrid supports all nine targets). Shared-core smoke tests do not constitute live certification of each hybrid distribution.

## Supported Versions

| Minecraft Version | Mod Loader |
| --- | --- |
| `26.3` | Fabric |
| `26.2` | Fabric |
| `26.1` | Fabric |
| `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |
| `1.16.5` | Forge |
| `1.12.2` | Forge |
| `1.8.9` | Forge |

> Note: Fabric versions also require **Fabric API**.

## Commands

Commands use a client entry point. On LAN-published, dedicated modded and hybrid servers, `/dirtyshoe set` and `/dirtyshoe effect` require server OP permission level 2; `/dirtyshoe`, `/dirtyshoe current` and `/dirtyshoe armorcheck` remain available to ordinary players. Unpublished singleplayer and client-only/plugin-server mode allow local set/effect commands without OP.

- `/dirtyshoe` — Show command help
- `/dirtyshoe current` — View your current dirt and wetness status
- `/dirtyshoe armorcheck <enable|disable>` — Toggle whether boots and leggings catch dirt
- `/dirtyshoe set coverage <0%~100%>` — Manually set dirt coverage
- `/dirtyshoe set concentration <0%~100%>` — Manually set dirt darkness
- `/dirtyshoe effect <wet|dry> <0~255> <seconds|infinity>` — Manually apply or clear Wet / Dry effects

## Release Artifacts

Install the final JAR from `versions/<loader>-<MC version>/build/libs/`, named exactly `DirtyShoe-<MC version>-1.0-<Loader>.jar` (`Fabric`, `NeoForge` or `Forge`), for example `DirtyShoe-1.8.9-1.0-Forge.jar`. Do not install sources or development JARs.
