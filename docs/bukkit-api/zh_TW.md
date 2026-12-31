# DirtyShoe Bukkit / Spigot / Paper 外掛 API

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <b>繁體中文</b> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API 版本：`1`（`DirtyShoeApi.Const.API_VERSION`）。

`DirtyShoe-Bukkit` 外掛透過 Bukkit 的 `ServicesManager` 公開完整的共用 `DirtyShoeApi` 服務，並在 `io.github.bingkkni.dirtyshoe.bukkit.event` 下提供四個原生 Bukkit 事件。

關於 `DirtyShoeApi`、`SoilActions`、`StainSpec`、`ModifierRegistry`、`DirtyShoeEvents`、`EnvironmentRegistry`、快照與狀態碼的完整參考說明，請參閱 [public-api/zh_TW.md](../public-api/zh_TW.md)。

## 相依性設定

在你的外掛 `plugin.yml` 中，將 `DirtyShoe` 宣告為相依外掛（或軟相依外掛）：

```yaml
softdepend: [DirtyShoe]
```

## 存取 `DirtyShoeApi`

`DirtyShoePlugin` 會在 `onEnable()` 中以 `ServicePriority.Normal` 註冊 `DirtyShoeApi.class`，並在 `onDisable()` 時自動註銷。

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### 自動清理歸屬物件

註冊修飾器、掛鉤、監聽器或環境規則時，請務必傳入你的 `Plugin` 實例作為 `owner` 參數。`DirtyShoePlugin` 會在 `EventPriority.MONITOR` 監聽 `PluginDisableEvent`，並在你的外掛停用時自動呼叫 `api.unregisterOwner(event.getPlugin())`。

### 執行緒要求與世界鍵值

- **僅限主執行緒**：所有 `DirtyShoeApi` 呼叫與事件回呼都執行在 Bukkit 主執行緒（`Bukkit.isPrimaryThread()`）。跨執行緒呼叫 API 會拋出 `IllegalStateException`。
- **`dimensionKey` 與 `worldKey`**：
  - `dimensionKey` 是源自 `World#getKey()`（或依 `World.Environment` 回退為 `minecraft:overworld`、`minecraft:the_nether`、`minecraft:the_end`）的穩定語意鍵值。
  - `worldKey` 是 `world.getUID().toString()`，用於唯一區分共用相同環境的多個世界（例如 `world` 與 `world_event`）。

## 原生 Bukkit 事件

套件：`io.github.bingkkni.dirtyshoe.bukkit.event`

所有事件皆在 Bukkit 主執行緒觸發，且僅在至少存在一個監聽器時才會建構並派發。

### `DirtyShoeWashEvent`（可取消）

在玩家即將被有效的清洗介質清潔前觸發（位於透過 `DirtyShoeEvents#beforeWash` 註冊的任何 `WashHook` 之後）。

| 方法 | 回傳值 | 說明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 接觸清洗介質的玩家。 |
| `getContext()` | `WashContext` | 唯讀的介質、護甲與基礎比例上下文（請參閱 [public-api/zh_TW.md](../public-api/zh_TW.md)）。 |
| `getMultiplier()` | `double` | 清洗速度倍率（預設 `1.0`）。 |
| `setMultiplier(double)` | `void` | 調整清洗速度。非有限值或 `<= 0.0` 會視為取消本次清洗。上限鉗制為 `1000.0`。 |
| `isCancelled()` | `boolean` | 本次清洗步驟是否已取消。 |
| `setCancelled(boolean)` | `void` | 取消或還原本次清洗步驟。 |

### `DirtyShoeStateChangeEvent`

在玩家的權威髒污或氣候狀態發生實質變更時觸發（僅倒數計時遞減不會觸發）。

| 方法 | 回傳值 | 說明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 受影響的 Bukkit 玩家。 |
| `getChange()` | `StateChange` | 不可變的 `previous` 快照、`current` 快照與 `cause` 代碼（`StateChange.Cause`）。 |

### `DirtyShoePlayerReadyEvent`

在玩家的髒污資料載入完成並可進行查詢與變更時觸發。

| 方法 | 回傳值 | 說明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 已就緒的 Bukkit 玩家。 |
| `getSnapshot()` | `PlayerSnapshot` | 權威的初始狀態快照。 |

### `DirtyShoePlayerUnloadEvent`

在已就緒的玩家工作階段卸載後觸發（例如離線或外掛關閉）。

| 方法 | 回傳值 | 說明 |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | 已卸載玩家的 UUID。 |
| `getPlayer()` | `Player` | 若仍可解析則回傳 Bukkit 玩家實例；玩家已離線時則為 `null`。 |

## 外掛整合範例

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
