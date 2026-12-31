# DirtyShoe Bukkit / Spigot / Paper Plugin API

<p align="center">
  <b>English</b> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API version: `1` (`DirtyShoeApi.Const.API_VERSION`).

The `DirtyShoe-Bukkit` plugin exposes the full shared `DirtyShoeApi` service through Bukkit's `ServicesManager`, plus four native Bukkit events in `io.github.bingkkni.dirtyshoe.bukkit.event`.

For the complete reference of `DirtyShoeApi`, `SoilActions`, `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`, snapshots, and status codes, see [public-api/en_US.md](../public-api/en_US.md).

## Dependency Setup

In your plugin's `plugin.yml`, declare `DirtyShoe` as a dependency (or soft dependency):

```yaml
softdepend: [DirtyShoe]
```

## Accessing `DirtyShoeApi`

`DirtyShoePlugin` registers `DirtyShoeApi.class` in `onEnable()` at `ServicePriority.Normal` and unregisters it automatically in `onDisable()`.

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### Automatic Owner Cleanup

Always pass your `Plugin` instance as the `owner` parameter when registering modifiers, hooks, listeners, or environment rules. `DirtyShoePlugin` listens to `PluginDisableEvent` at `EventPriority.MONITOR` and automatically calls `api.unregisterOwner(event.getPlugin())`.

### Threading & World Keys

- **Primary thread only**: All `DirtyShoeApi` calls and event callbacks run on the Bukkit primary thread (`Bukkit.isPrimaryThread()`). Off-thread API calls throw `IllegalStateException`.
- **`dimensionKey` vs `worldKey`**:
  - `dimensionKey` is a stable semantic key derived from `World#getKey()` (or falling back to `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end` based on `World.Environment`).
  - `worldKey` is `world.getUID().toString()`, uniquely separating multiple worlds that share the same environment (e.g., `world` and `world_event`).

## Native Bukkit Events

Package: `io.github.bingkkni.dirtyshoe.bukkit.event`

All events fire on the Bukkit primary thread and only construct/dispatch when at least one listener is registered.

### `DirtyShoeWashEvent` (Cancellable)

Fired right before a player is cleaned by a valid washing medium (after any `WashHook` registered via `DirtyShoeEvents#beforeWash`).

| Method | Return | Description |
| --- | --- | --- |
| `getPlayer()` | `Player` | Player contacting the washing medium. |
| `getContext()` | `WashContext` | Read-only medium, armor, and base fraction context (see [public-api/en_US.md](../public-api/en_US.md#washhook-washcontext-and-washdecision)). |
| `getMultiplier()` | `double` | Washing speed multiplier (default `1.0`). |
| `setMultiplier(double)` | `void` | Adjusts washing speed. Non-finite or `<= 0.0` values are treated as cancelling the wash. Clamped to `1000.0`. |
| `isCancelled()` | `boolean` | Whether this wash step is cancelled. |
| `setCancelled(boolean)` | `void` | Cancels or restores this wash step. |

### `DirtyShoeStateChangeEvent`

Fired when a player's authoritative dirt or climate state changes substantively (countdown tick decreases alone do not trigger it).

| Method | Return | Description |
| --- | --- | --- |
| `getPlayer()` | `Player` | Affected Bukkit player. |
| `getChange()` | `StateChange` | Immutable `previous` snapshot, `current` snapshot, and `cause` code (`StateChange.Cause`). |

### `DirtyShoePlayerReadyEvent`

Fired once a player's dirt data finishes loading and becomes ready for queries and mutations.

| Method | Return | Description |
| --- | --- | --- |
| `getPlayer()` | `Player` | Ready Bukkit player. |
| `getSnapshot()` | `PlayerSnapshot` | Authoritative initial state snapshot. |

### `DirtyShoePlayerUnloadEvent`

Fired after a ready player session unloads (for example, on quit or plugin shutdown).

| Method | Return | Description |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | UUID of the unloaded player. |
| `getPlayer()` | `Player` | Bukkit player instance if still resolvable, or `null` when already offline. |

## Example Plugin Integration

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.action.StainSpec;
import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierSet;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoePlayerReadyEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoeStateChangeEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoeWashEvent;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class ExampleAddon extends JavaPlugin implements Listener {
    private DirtyShoeApi dirtyShoe;

    @Override
    public void onEnable() {
        RegisteredServiceProvider<DirtyShoeApi> reg =
            Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
        if (reg == null) return;
        dirtyShoe = reg.getProvider();
        if (!dirtyShoe.isOpen() || dirtyShoe.apiVersion() != DirtyShoeApi.Const.API_VERSION) return;

        // Pass `this` as owner so DirtyShoe automatically cleans up on plugin disable
        dirtyShoe.modifiers().register(this, "sprint_boost", ctx ->
            ctx.sprinting() ? ModifierSet.dirtRate(1.5) : ModifierSet.Const.NONE
        );

        dirtyShoe.environment().registerGroundFactor(this, "minecraft:coarse_dirt", 2.0);
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onReady(DirtyShoePlayerReadyEvent event) {
        if (event.getSnapshot().exposedCoverage() == 0.0) {
            dirtyShoe.actions().applyStain(
                event.getPlayer().getUniqueId(),
                new StainSpec(0x5b4631, 32, 4.0, true, StainSpec.TargetMask.EXPOSED)
            );
        }
    }

    @EventHandler
    public void onWash(DirtyShoeWashEvent event) {
        if (event.getContext().medium() == WashContext.Medium.CAULDRON) {
            event.setMultiplier(2.0);
        }
    }

    @EventHandler
    public void onStateChange(DirtyShoeStateChangeEvent event) {
        double coverage = event.getChange().current().exposedCoverage();
        if (coverage > 0.8) {
            // React to heavily soiled boots/legs
        }
    }
}
```
