<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <b>English</b> | <a href="README_zh_CN.md">简体中文</a> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <a href="README_es_ES.md">Español</a> | <a href="README_pt_BR.md">Português (BR)</a> | <a href="README_de_DE.md">Deutsch</a> | <a href="README_fr_FR.md">Français</a> | <a href="README_ko_KR.md">한국어</a>
</p>

**DirtyShoe** is a lightweight, immersive visual mod with an optional companion **Bukkit / Spigot / Paper** plugin for server-authoritative multiplayer synchronization. As you walk and explore Minecraft, your character's feet, legs, and leg armor naturally pick up dust and stains, giving you a real sense of having traveled. Stains can be washed away in water, snow, and more.

## Features

- **Natural Foot & Leg Dirt** — Walking and running gradually build up dust from the soles of your feet upward across both outer and inner skin layers, giving your character a well-traveled look.
- **Terrain & Environment Matter** — Rough ground, gravel, sand, soil, and mud get your feet and legs dirty faster, while glass, ice, glazed blocks, and other smooth surfaces stay relatively clean. Rain and damp conditions make dust stick more easily, whereas dry dimensions like the Nether and the End slow accumulation down significantly.
- **Armor Protection & Memory** — When wearing armor, boots and leggings catch dirt first before it reaches your skin. Even if dirty armor is taken off and stored in a chest, its dirt progress is preserved and restored when you equip it again.
- **Natural Washing & Action Details** — Walking or swimming in clean water (including water cauldrons), moving through snow or powder snow, or stepping into lava, fire, or lit campfires gradually removes stains. Jumping and landing while dry shakes off some loose dust. Watch out for murky swamp and mangrove swamp water, which stains your feet instead!
- **Wet & Dry Effects & Splash Particles** — Wet and dry environments display corresponding status effect icons to indicate your current condition, and walking while damp spawns subtle splash particles underfoot.
- **Highly Configurable** — Open DirtyShoe's settings screen via Mod Menu (Fabric) or the mod config button (Forge / NeoForge) to customize blocks, dimensions, rain/environment rules, dirty-water biomes, and per-action multipliers. The companion plugin's `config.yml` supports the same full set of rules.
- **Multi-Language & Server Control** — Includes 42 built-in languages. In multiplayer, servers can follow each player's language (`follow_client`) or force the server language (`server_only`), and can optionally require clients to install the mod (`requireClientMod`).
- **Server-Authoritative & Client-Adaptive Dual Mode** — Works in singleplayer, unmodded vanilla/plugin servers, modded servers, and hybrid mod+plugin servers. Unmodded vanilla clients can join modded servers directly, and players with DirtyShoe installed can see dirt on the feet and legs of unmodded players in real time.
- **Companion Bukkit / Spigot / Paper Plugin** — `DirtyShoe-Bukkit` brings server-authoritative physics, syncing, commands, and localization to Spigot / Paper / Bukkit-compatible 1.20+ servers. It supports `file`, `SQLite`, `H2`, `MySQL`, `MariaDB`, `PostgreSQL`, and `MongoDB` storage backends; remote databases enable shared data across proxy networks (such as BungeeCord), with optional `Redis` notifications to speed up cross-server lease unlocks. Custom message overrides are supported via `lang/<locale>.yml`.
- **Optional Extra Gore Compatibility** — On Forge 1.20.1, when **Extra Gore 5.4** is installed on the client, stepping on ground bloodstains stains your feet, legs, and armor with blood, which can be washed away using the same methods.
- **Public Developer API** — Both modded servers and the Bukkit / Spigot / Paper plugin provide a server-authoritative public API for querying state snapshots, applying colored stains, registering dynamic modifiers, intercepting wash events, and overriding ground or water rules. See the documentation below.

## Supported Play Modes

- **Singleplayer**: Skin and armor dirt data are saved in your singleplayer world files and restored on restart.
- **Joining a Vanilla / Plugin Server Without DirtyShoe**: The client runs dirt simulation locally and saves progress per server; visuals are visible only to you.
- **Joining a Modded Server / Host World**: Physics and environment calculations are authoritatively managed by the server and saved in the server world files. **Unmodded vanilla clients can join directly** (they can use `/dirtyshoe` commands, and their dirt progress is tracked by the server and visible in real time to players with the mod installed). Clients with DirtyShoe installed follow the server's configuration and sync visuals with everyone in real time. Cross-version syncing is supported via ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge.
- **Deploying the Bukkit / Spigot / Paper Plugin**: Place `DirtyShoe-Bukkit` in `plugins/` to manage dirt data server-side without requiring players to install the mod; modded clients automatically enable live visual syncing upon joining.

DirtyShoe also supports hybrid mod + plugin servers including Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo. If you encounter any issues (such as desynced dirt progress or startup crashes), please open an issue.

## Supported Versions

| Minecraft Version | Platform / Loader |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Spigot / Paper / Bukkit Plugin (`DirtyShoe-Bukkit`) |

> Fabric versions require **Fabric API**.
> Legacy versions (`1.8.9`, `1.12.2`, `1.16.5`) are archived in the `legacy` branch and receive critical bug fixes only (e.g., broken functionality or crashes with other mods).

## Commands

- `/dirtyshoe` / `/dirtyshoe help` — Show command help
- `/dirtyshoe current` — View current multiplier, armor dirt toggle, per-layer coverage/concentration, and manual Wet/Dry status
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — Enable, disable, or reset armor dirt accumulation (`default` is server-side)
- `/dirtyshoe set coverage [targets] <0%~100%>` — Manually adjust dirt coverage
- `/dirtyshoe set concentration [targets] <0%~100%>` — Manually adjust dirt concentration
- `/dirtyshoe set effect [targets] <wet|dry> <seconds|infinity> [0~255] [hideParticles]` — Manually apply a Wet / Dry effect (use `clear` or `0` to remove)
- `/dirtyshoe reload` — Reload server configuration and messages (server / console)
- `/dirtyshoe status` — View active session and authenticated client counts (Bukkit console only)

When **Extra Gore 5.4** is installed on Forge 1.20.1 and permitted by the current environment, two local bloodstain commands are also available:

- `/dirtyshoe set bloodcoverage <0%~100%>` — Manually adjust local bloodstain coverage
- `/dirtyshoe set bloodconcentration <0%~100%>` — Manually adjust local bloodstain concentration

> Specifying `[targets]` (online player name or selector such as `@a`, `@p`, `@r`, `@s`) requires the corresponding `.others` permission or console/admin privileges.

### Permissions

| Node | Default | Description |
| --- | --- | --- |
| `dirtyshoe.*` | OP | All DirtyShoe permissions |
| `dirtyshoe.help` | Everyone | View `/dirtyshoe` help |
| `dirtyshoe.current` | Everyone | View `/dirtyshoe current` |
| `dirtyshoe.armorcheck` | OP | Toggle your own armor dirt setting |
| `dirtyshoe.set` | OP | Set your own dirt coverage and concentration |
| `dirtyshoe.effect` | OP | Set your own manual Wet / Dry status |
| `dirtyshoe.reload` | OP | Execute `/dirtyshoe reload` |
| `dirtyshoe.armorcheck.others` | OP | Change other players' armor dirt setting |
| `dirtyshoe.set.others` | OP | Change other players' dirt coverage and concentration |
| `dirtyshoe.effect.others` | OP | Change other players' manual Wet / Dry status |

## Developer API

- **Core & Mod Server API**: [docs/public-api/en_US.md](docs/public-api/en_US.md) — `DirtyShoeApiProvider`, snapshots, `SoilActions`, colored `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, and `EnvironmentRegistry`.
- **Bukkit / Spigot / Paper Plugin API**: [docs/bukkit-api/en_US.md](docs/bukkit-api/en_US.md) — `ServicesManager` lookup, automatic owner cleanup on plugin disable, and native Bukkit events.

## Download & Installation

Download compiled mod JARs and the plugin JAR from [Releases](https://github.com/BingKKni/DirtyShoe/releases). Place mod JARs into your `mods` folder, or place `DirtyShoe-Bukkit` into your server's `plugins` folder, and you're ready to play.
