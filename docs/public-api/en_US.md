# DirtyShoe Public Server API

<p align="center">
  <b>English</b> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API version: `1` (`DirtyShoeApi.Const.API_VERSION`).

This document describes the shared server-authoritative DirtyShoe API (`io.github.bingkkni.dirtyshoe.api.*`) available on all modern modded servers (**Fabric**, **NeoForge**, and **Forge**) and on the **Bukkit / Spigot / Paper** plugin. For Bukkit-specific service lookup, automatic plugin cleanup, and native Bukkit events, see [bukkit-api/en_US.md](../bukkit-api/en_US.md).

## Core Contracts

- **Server primary thread only**: Every method on `DirtyShoeApi`, `DirtyShoeApiProvider`, its registries, and `Registration#close()` (when active) must be called on the server main/primary thread. Calling from another thread throws `IllegalStateException`.
- **Owner-based lifecycle**: Every registration takes a non-null `owner` object matched by reference identity (`==`). Always keep your `Registration` handles or call `api.unregisterOwner(owner)` during shutdown/reload. (On Bukkit/Paper, passing your `Plugin` instance enables automatic cleanup on `PluginDisableEvent`.)
- **Idempotent handles**: `Registration` implements `AutoCloseable`. Calling `close()` more than once—or on an already replaced/inactive handle—is a safe no-op and never removes a newer registration.
- **No client handshake required**: `state(playerId)` and `actions()` work for any loaded, writable, online real player—including unmodded vanilla clients.
- **Reentrancy protection**: Calling any mutating method on `SoilActions` from inside a pre-physics hook (`ModifierProvider`, `GroundRule`, `WaterRule`, or `WashHook`) returns `ActionResult.Status.REENTRANT` without changing state.
- **Exception isolation**: Unchecked exceptions thrown by registered callbacks or listeners are caught and logged; they do not abort simulation for the player or break other integrations.
- **Event depth guard**: Nested post-event dispatches (`onStateChanged`, `onPlayerReady`, `onPlayerUnload`) are capped at a depth of `4`. State change events are queued and delivered in FIFO order so listeners never observe reversed revisions.
- **Zero-overhead idle paths**: Snapshot baselines are not built unless at least one state-change listener is registered; water rules are not queried per block unless at least one `WaterRule` is registered.
- **Closed state**: After the server stops, `api.isOpen()` returns `false`, new registrations return an inactive handle (`isActive() == false`), queries return `StateResult.Status.CLOSED`, and mutations return `ActionResult.Status.CLOSED`.

## Obtaining the API

### Modded Servers (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `DirtyShoeApiProvider.get(MinecraftServer server)` returns `null` when `server` is `null`, DirtyShoe is not yet initialized, or the server has stopped.
- Throws `IllegalStateException` if called off `server.isSameThread()`.

### Bukkit / Spigot / Paper Servers

Obtain `DirtyShoeApi` from Bukkit's `ServicesManager`. See [bukkit-api/en_US.md](../bukkit-api/en_US.md).

## Entry Interface: `DirtyShoeApi`

Package: `io.github.bingkkni.dirtyshoe.api`

| Method | Return | Description |
| --- | --- | --- |
| `apiVersion()` | `int` | Returns `DirtyShoeApi.Const.API_VERSION` (`1`). |
| `isOpen()` | `boolean` | Returns `true` while the backing server instance is active. |
| `state(UUID playerId)` | `StateResult` | Queries the immutable authoritative snapshot for an online player. |
| `actions()` | `SoilActions` | Active dirt, armor, colored stain, and manual climate mutations. |
| `modifiers()` | `ModifierRegistry` | Per-tick stateless modifiers and session-scoped modifiers. |
| `events()` | `DirtyShoeEvents` | Pre-wash hooks and lifecycle/state-change listeners. |
| `environment()` | `EnvironmentRegistry` | Static ground factor overrides, dynamic ground rules, and water classification rules. |
| `unregisterOwner(Object owner)` | `int` | Removes all registrations belonging to `owner` (by `==`) and returns how many were removed. |

## State Queries (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- Helper: `isReady()` returns `status == Status.READY && snapshot != null`.
- `StateResult.Status`:
  - `READY = 0` — Snapshot is valid and current.
  - `LOADING = 1` — Player session is still loading asynchronously.
  - `OFFLINE = 2` — Player is offline or not a real player (or `playerId == null`).
  - `FROZEN = 3` — Session lost its storage lease and is frozen.
  - `DEAD = 4` — Player is dead awaiting respawn.
  - `CLOSED = 5` — Server API instance is closed.

### `PlayerSnapshot`

| Field | Type | Description |
| --- | --- | --- |
| `playerId` | `UUID` | Player UUID. |
| `revision` | `long` | Monotonic session revision counter. |
| `gameTick` | `long` | Server simulation tick counter. |
| `dimensionKey` | `String` | Semantic dimension ID (e.g., `minecraft:overworld`). |
| `worldKey` | `String` | World identifier (matches dimension ID on modded servers, world UUID on Bukkit). |
| `authenticated` | `boolean` | `true` if the client completed a compatible protocol handshake. |
| `armorCheck` | `boolean` | Effective armor-dirt protection flag for this player. |
| `hasBoots` / `hasLeggings` | `boolean` | Whether boots / leggings are equipped. |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | Whether equipped armor layers are loaded and writable. |
| `inner` / `outer` | `LayerSnapshot` | Inner and outer skin layer statistics. |
| `boots` / `leggings` | `LayerSnapshot` | Nullable armor layer statistics (`null` when absent or unavailable). |
| `exposedCoverage` | `double` | Coverage across currently exposed leg pixels (`0.0`–`1.0`). |
| `exposedConcentration` | `double` | Mean concentration across dirty exposed pixels (`0.0`–`1.0`). |
| `bodyCoverage` | `double` | Overall leg body coverage (`0.0`–`1.0`). |
| `groundFactor` | `double` | Effective ground factor from the last simulation step. |
| `currentMultiplier` | `double` | Combined dust accumulation multiplier from the last step. |
| `climate` | `ClimateSnapshot` | Current automatic, manual, scoped, and effective climate state. |

### `LayerSnapshot`

`validPixels` (`int`), `dirtyPixels` (`int`), `coverage` (`double`), `concentration` (`double`), `totalDepth` (`double`), `looseDepth` (`double`), `averageTint` (`int`, RGB or `-1` when clean).

### `ClimateSnapshot`

`automaticWet` (`double`), `automaticDry` (`double`), `manualWetLevel` (`int`), `manualWetRemaining` (`double`), `manualDryLevel` (`int`), `manualDryRemaining` (`double`), `scopedWet` (`double`), `scopedDry` (`double`), `effectiveWet` (`double`), `effectiveDry` (`double`), `effectiveWetLevel` (`int`), `effectiveDryLevel` (`int`), `moist` (`boolean`).

## Actions (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- Helper: `isSuccess()` returns `status == Status.APPLIED || status == Status.UNCHANGED`.
- `ActionResult.Status`:
  - `APPLIED = 0` — Change took effect.
  - `UNCHANGED = 1` — Valid call, but state already matched the request (idempotent).
  - `INVALID_ARGUMENT = 2` — Null or out-of-range parameter.
  - `NO_STAIN = 3` — Target has no existing stain to adjust (e.g., `setConcentration` when clean).
  - `LOADING = 4` — Player data is still loading asynchronously.
  - `OFFLINE = 5` — Player is offline or not a real player.
  - `FROZEN = 6` — Session lost its storage lease and is frozen.
  - `DEAD = 7` — Player is dead.
  - `ARMOR_UNAVAILABLE = 8` — Target armor layer is loading or unavailable.
  - `REENTRANT = 9` — Called from inside a pre-physics hook.
  - `CLOSED = 10` — Server API instance is closed.

### `SoilActions`

| Method | Description |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | Sets effective layer coverage (`ratio` in `[0.0, 1.0]`). |
| `setConcentration(UUID playerId, double ratio)` | Adjusts mean concentration of existing stains (`ratio` in `[0.0, 1.0]`). Returns `NO_STAIN` if clean. |
| `clearSkin(UUID playerId)` | Clears inner/outer skin stains and pending dust/stain budgets. |
| `clearArmor(UUID playerId)` | Clears dirt on currently worn boots and leggings. |
| `clearSlot(UUID playerId, int slotKind)` | Clears one armor slot (`SlotKind.BOOTS = 0`, `SlotKind.LEGGINGS = 1`). |
| `clearAll(UUID playerId)` | Clears both skin and available worn armor. |
| `applyStain(UUID playerId, StainSpec spec)` | Applies server-authoritative colored stains weighted by leg-ground contact. Isolated from client-only bloodstains. |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Sets manual Wet effect (`level` in `0..255`; `seconds == 0` clears). |
| `clearWetEffect(UUID playerId)` | Clears manual Wet effect. |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Sets manual Dry effect (`level` in `0..255`; `seconds == 0` clears). |
| `clearDryEffect(UUID playerId)` | Clears manual Dry effect. |
| `setArmorOverride(UUID playerId, int override)` | Sets per-player armor dirt mode: `ArmorOverride.FOLLOW = 0`, `ENABLE = 1`, `DISABLE = 2`. |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

Canonical normalization applied by the record constructor:
- `rgb` is masked with `StainSpec.Const.RGB_MASK` (`0xffffff`).
- `hits` is clamped to `[0, 4096]` (`StainSpec.Const.MAX_HITS`).
- `maxHeight` is clamped to `[0.0, 12.0]` (`StainSpec.Const.MAX_HEIGHT`; non-finite values default to `12.0`).
- `targetMask` uses bit flags from `StainSpec.TargetMask`:
  - `EXPOSED = 0` — Lands on outermost visible pixel (refuses with `ARMOR_UNAVAILABLE` if `armorCheck` is enabled and any equipped slot is still loading/unavailable).
  - `SKIN = 1` — Currently visible skin layer.
  - `BOOTS = 2` — Currently equipped boots layer.
  - `LEGGINGS = 4` — Currently equipped leggings layer.
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`.
  - Unknown mask bits fall back to `EXPOSED`.
- `floating`: `true` deposits loose dust that can be shaken off on dry landings; `false` deposits firmly attached stain.

## Modifiers (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — Registers a stateless per-tick provider. Re-registering the same `(owner, id)` replaces the previous entry.
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — Attaches a non-persistent modifier to the player's current active session. Automatically invalidates on logout, death, session replacement, or server stop. Returns an inactive handle if the player is not currently ready and writable.

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`. Returning `null` is treated as no modification.

### `ModifierContext`

`playerId`, `dimensionKey`, `worldKey`, `x`, `y`, `z`, `onGround`, `sprinting`, `swimming`, `crouching`, `inWater`, `hasBoots`, `hasLeggings`, `baseGroundFactor`.

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`: finite, clamped to `[0.0, 100.0]` (non-finite defaults to `1.0`).
- `dirtyWaterStain`: finite, clamped to `[0.0, 1000.0]` (non-finite defaults to `1.0`).
- `scopedWet`: finite, clamped to `[0.0, 63.75]` (`255 * 0.25`; non-finite defaults to `0.0`).
- `scopedDry`: finite, clamped to `[0.0, 1.0]` (non-finite defaults to `0.0`).
- Combination semantics: `walkDirt` and `dirtyWaterStain` multiply across all active providers and scoped modifiers (product clamped to upper bound); `scopedWet` and `scopedDry` take the maximum.
- Factory helpers: `ModifierSet.dirtRate(multiplier)`, `ModifierSet.walkDirt(multiplier)`, `ModifierSet.wetBonus(wet)`, `ModifierSet.wetLevel(level)`, `ModifierSet.dryBonus(dry)`, `ModifierSet.dryLevel(level)`, and `ModifierSet.Const.NONE`.

## Events & Wash Hooks (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — Pre-wash interception/scaling hook.
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — Fires on substantive authoritative state or manual effect changes (ignores pure countdown tick decreases).
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — Fires once a player's dirt data finishes loading.
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — Fires after a ready player session is removed.

### `WashHook`, `WashContext`, and `WashDecision`

- `WashHook#decide(WashContext context)` is only evaluated when the player actually contacts a valid washing medium. Returning `null` leaves the multiplier unchanged.
- `WashContext` fields: `playerId`, `dimensionKey`, `worldKey`, `medium`, `hasBoots`, `hasLeggings`, `armorCheck`, `swimming`, `baseFraction`.
  - Helpers: `isCleanWater()`, `hasLegArmor()`.
  - `WashContext.Medium`: `WATER_WALK = 1`, `WATER_SWIM = 2`, `CAULDRON = 3`, `LAVA = 4`, `FIRE = 5`, `SNOW = 6`, `POWDER_SNOW = 7`.
- `WashDecision(boolean cancelled, double multiplier)`:
  - Non-finite or `<= 0.0` multipliers normalize to cancelled (`cancelled = true, multiplier = 0.0`).
  - Positive multipliers are clamped to `WashDecision.Const.MAX_MULTIPLIER` (`1000.0`).
  - Constants & factory: `WashDecision.Const.DEFAULT`, `WashDecision.Const.CANCEL`, `WashDecision.scale(multiplier)`.
  - Hooks execute in registration order; the first cancel short-circuits, and multipliers multiply (clamped to `1000.0`).

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`:
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## Environment Rules (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — Registers a static per-block multiplier override (clamped to `[0.0, 100.0]`). Entries are stacked per `blockId`; re-registering with the same `(owner, blockId)` replaces that owner's entry. Immediately invalidates the server block cache on register and unregister.
- `registerGroundRule(Object owner, String id, GroundRule rule)` — Registers a dynamic ground rule evaluated **after** the static cache lookup without polluting the cache. Rules chain sequentially with updated `baseFactor` and `ModifierContext.baseGroundFactor()`. Non-finite return values preserve the previous factor; finite values are clamped to `[0.0, 100.0]`.
- `registerWaterRule(Object owner, String id, WaterRule rule)` — Registers a per-block water classification rule. Evaluated in registration order; the last non-`DEFAULT` decision wins. Returning `null` keeps the previous decision.

### `WaterContext` & `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`.
- `WaterDecision(int mode, int waterColor)`:
  - `WaterDecision.Mode`: `DEFAULT = 0`, `CLEAN = 1`, `DIRTY = 2`.
  - Helpers & defaults: `WaterDecision.Const.DEFAULT`, `WaterDecision.clean()`, `WaterDecision.dirty(int rgb)`.
  - `rgb` is masked with `0xffffff`.

## Minimal Example (Modded Server)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import io.github.bingkkni.dirtyshoe.api.Registration;
import io.github.bingkkni.dirtyshoe.api.action.StainSpec;
import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import io.github.bingkkni.dirtyshoe.api.event.WashDecision;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierSet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

public final class ExampleIntegration {
    private final Object owner = new Object();

    public void register(MinecraftServer server) {
        DirtyShoeApi api = DirtyShoeApiProvider.get(server);
        if (api == null || !api.isOpen()) return;

        // Boost dust accumulation while sprinting
        Registration modReg = api.modifiers().register(owner, "sprint_boost", ctx ->
            ctx.sprinting() ? ModifierSet.walkDirt(1.5) : ModifierSet.Const.NONE
        );

        // Slow washing in cold snow
        api.events().beforeWash(owner, ctx ->
            ctx.medium() == WashContext.Medium.SNOW ? WashDecision.scale(0.5) : WashDecision.Const.DEFAULT
        );

        // Override dirt factor for a single block
        api.environment().registerGroundFactor(owner, "minecraft:coarse_dirt", 2.0);
    }

    public void splashMud(MinecraftServer server, ServerPlayer player) {
        DirtyShoeApi api = DirtyShoeApiProvider.get(server);
        if (api == null) return;
        api.actions().applyStain(
            player.getUUID(),
            new StainSpec(0x4a3520, 64, 6.0, false, StainSpec.TargetMask.EXPOSED)
        );
    }

    public void shutdown(MinecraftServer server) {
        DirtyShoeApi api = DirtyShoeApiProvider.get(server);
        if (api != null) api.unregisterOwner(owner);
    }
}
```
