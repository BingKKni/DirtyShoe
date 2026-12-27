<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <b>English</b> | <a href="README_ZH.md">简体中文</a>
</p>

**DirtyShoe** is a lightweight, immersive visual mod with optional server-side multiplayer synchronization. As you walk and explore the world of Minecraft, your skin's feet and legs naturally pick up dust and stains, giving you a sense of having traveled. You can easily wash the stains off using water, snow, and more.

## Features

- **Natural Foot & Leg Dirt** — Walking and running around the world gradually builds up dust from the soles of your feet upward, giving your character a well-traveled look.
- **Terrain & Environment Matter** — Walking on dirt, sand, or rough ground gets you dirty faster, while smooth surfaces or glass stay relatively clean. Damp environments make dirt stick more easily, whereas dry environments like the Nether slow down accumulation significantly.
- **Armor Protection & Memory** — When wearing armor, your boots and leggings catch dirt first before it reaches your skin. Even if dirty armor is taken off and stored in a chest, its dirt progress is preserved and restored when you equip it again.
- **Easy Washing** — Moving through clean water, snow, powder snow, or even lava—as well as walking or jumping inside a water cauldron—gradually rinses the stains away. There are no extra utility blocks like "washing machines" that would add unnecessary complexity—just watch out for murky swamp water, which will stain you instead!
- **Wet & Dry Effects** — When you are in a wet or dry environment, corresponding status effect icons appear to indicate your current environmental condition.
- **Server-Authoritative & Client-Adaptive Dual Mode** — Works in singleplayer, vanilla/plugin servers, modded servers, and hybrid mod+plugin servers. Modded clients automatically switch between local simulation and server-driven rendering, and vanilla clients without the mod can join modded servers directly.

## Supported Play Modes

- **Singleplayer**: Physics and environment calculations run on the integrated server, and skin and armor dirt data are saved in your world files and restored upon restart.

- **Joining an Unmodded Plugin / Vanilla Server**: The client automatically enables local simulation and saves progress locally per server; all visual effects are visible only to you.

- **Joining a Modded Server / Host World**: Physics and environment calculations are authoritatively managed by the server and saved in the server world files. **Unmodded vanilla clients can also join directly** (they can run the server's `/dirtyshoe` commands, and their dirt progress is tracked by the server and visible in real time to modded players on the server). Clients with the mod installed automatically disable local simulation and focus on rendering dirt visuals and Wet/Dry status icons for everyone. Cross-version syncing is supported via ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge.

In addition, we also support hybrid mod + plugin servers including Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo. You can install the mod on these hybrid servers to play with friends. If you encounter any issues (such as dirt progress not syncing or the server failing to start after installing the mod), please open an issue to report it.

## Supported Versions

| Minecraft Version | Mod Loader |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |

> Fabric versions require **Fabric API**.
> Legacy versions (`1.8.9`, `1.12.2`, `1.16.5`) are archived in the `legacy` branch and receive critical bug fixes only (e.g., broken functionality or crashes with other mods).

## Commands

- `/dirtyshoe` — Show command help
- `/dirtyshoe current` — View your current dirt and wet/dry status
- `/dirtyshoe armorcheck <enable|disable>` — Enable or disable armor dirt accumulation
- `/dirtyshoe set coverage <0%~100%>` — Manually adjust dirt coverage
- `/dirtyshoe set concentration <0%~100%>` — Manually adjust dirt darkness
- `/dirtyshoe effect <wet|dry> <0~255> <seconds|infinity>` — Manually apply or clear Wet / Dry status

In some multiplayer environments, `/dirtyshoe set` and `/dirtyshoe effect` can only be executed by server operators or the world host.

## Download & Installation

You can download the compiled mod JAR from [Releases](https://github.com/BingKKni/DirtyShoe/releases). Simply place the JAR into your `mods` folder and you're ready to play.
