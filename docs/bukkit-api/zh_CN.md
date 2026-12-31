# DirtyShoe Bukkit / Spigot / Paper 插件 API

<p align="center">
  <a href="en_US.md">English</a> | <b>简体中文</b> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API 版本：`1`（`DirtyShoeApi.Const.API_VERSION`）。

`DirtyShoe-Bukkit` 插件通过 Bukkit 的 `ServicesManager` 暴露完整的共享 `DirtyShoeApi` 服务，并在 `io.github.bingkkni.dirtyshoe.bukkit.event` 下提供四个原生 Bukkit 事件。

关于 `DirtyShoeApi`、`SoilActions`、`StainSpec`、`ModifierRegistry`、`DirtyShoeEvents`、`EnvironmentRegistry`、状态快照与状态码的完整说明，请参阅 [public-api/zh_CN.md](../public-api/zh_CN.md)。

## 依赖配置

在你的插件 `plugin.yml` 中声明对 `DirtyShoe` 的依赖（或软依赖）：

```yaml
softdepend: [DirtyShoe]
```

## 获取 `DirtyShoeApi`

`DirtyShoePlugin` 会在 `onEnable()` 中以 `ServicePriority.Normal` 注册 `DirtyShoeApi.class`，并在 `onDisable()` 时自动注销。

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### 自动清理归属对象

注册修饰器、钩子、监听器或环境规则时，请始终传入你的 `Plugin` 实例作为 `owner`。`DirtyShoePlugin` 在 `EventPriority.MONITOR` 监听 `PluginDisableEvent`，会在你的插件卸载时自动调用 `api.unregisterOwner(event.getPlugin())`。

### 线程要求与世界标识

- **仅限主线程**：所有 `DirtyShoeApi` 调用与事件回调均运行在 Bukkit 主线程（`Bukkit.isPrimaryThread()`），跨线程调用会抛出 `IllegalStateException`。
- **`dimensionKey` 与 `worldKey`**：
  - `dimensionKey` 是基于 `World#getKey()`（无命名空间时按 `World.Environment` 回退为 `minecraft:overworld`、`minecraft:the_nether`、`minecraft:the_end`）的稳定语义维度键。
  - `worldKey` 是 `world.getUID().toString()`，用于唯一区分同环境的不同世界（例如 `world` 与 `world_event`）。

## 原生 Bukkit 事件

包名：`io.github.bingkkni.dirtyshoe.bukkit.event`

全部事件在 Bukkit 主线程触发，且仅在存在至少一个监听器时才会构建并派发。

### `DirtyShoeWashEvent`（可取消）

在玩家即将被有效清洗介质清洗前触发（位于 `DirtyShoeEvents#beforeWash` 钩子之后）。

| 方法 | 返回值 | 说明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 接触清洗介质的玩家。 |
| `getContext()` | `WashContext` | 只读介质、护甲与基础比例上下文（参见 [public-api/zh_CN.md](../public-api/zh_CN.md)）。 |
| `getMultiplier()` | `double` | 清洗速度倍率（默认 `1.0`）。 |
| `setMultiplier(double)` | `void` | 调整清洗速度；非有限值或 `<= 0.0` 视作取消清洗，正数上限为 `1000.0`。 |
| `isCancelled()` | `boolean` | 判断本次清洗是否已取消。 |
| `setCancelled(boolean)` | `void` | 取消或恢复本次清洗。 |

### `DirtyShoeStateChangeEvent`

在玩家权威污渍或气候状态发生实质变化时触发（仅倒计时递减不会触发）。

| 方法 | 返回值 | 说明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 受影响的 Bukkit 玩家。 |
| `getChange()` | `StateChange` | 不可变的 `previous` 快照、`current` 快照与 `cause` 分类码（`StateChange.Cause`）。 |

### `DirtyShoePlayerReadyEvent`

在玩家脏污数据加载就绪、可执行查询与修改后触发。

| 方法 | 返回值 | 说明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 已就绪的 Bukkit 玩家。 |
| `getSnapshot()` | `PlayerSnapshot` | 就绪时刻的权威初始状态快照。 |

### `DirtyShoePlayerUnloadEvent`

在已就绪玩家会话离场卸载后触发（例如退出服务器或停服）。

| 方法 | 返回值 | 说明 |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | 已卸载玩家的 UUID。 |
| `getPlayer()` | `Player` | 仍可解析时返回 Bukkit 玩家实例，离线时为 `null`。 |

## 插件集成示例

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
