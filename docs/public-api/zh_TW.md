# DirtyShoe 伺服器公開 API

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <b>繁體中文</b> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API 版本：`1`（`DirtyShoeApi.Const.API_VERSION`）。

本文件說明所有現代模組伺服器（**Fabric**、**NeoForge**、**Forge**）與 **Bukkit / Spigot / Paper** 外掛共用的伺服器權威 DirtyShoe API（`io.github.bingkkni.dirtyshoe.api.*`）。關於 Bukkit 專屬的服務取得方式、自動清理與原生 Bukkit 事件，請參閱 [bukkit-api/zh_TW.md](../bukkit-api/zh_TW.md)。

## 核心契約

- **僅限伺服器主執行緒**：`DirtyShoeApi`、`DirtyShoeApiProvider`、各註冊表及活躍狀態的 `Registration#close()` 都必須在伺服器主執行緒上呼叫。跨執行緒呼叫會拋出 `IllegalStateException`。
- **基於擁有者物件的生命週期**：每次註冊皆須傳入非空的 `owner` 物件，並依參考相等（`==`）比對。請保存 `Registration` 控制代碼，或在停機／重新載入時呼叫 `api.unregisterOwner(owner)`。（在 Bukkit / Paper 上傳入 `Plugin` 實例即可在 `PluginDisableEvent` 時自動回收。）
- **冪等控制代碼**：`Registration` 實作了 `AutoCloseable`。重複呼叫 `close()`，或對已被取代／失效的控制代碼呼叫 `close()`，都是安全的空操作，且不會移除較新的註冊。
- **無需用戶端握手**：`state(playerId)` 與 `actions()` 對所有已載入、可寫入、線上的真人玩家均有效，包含未安裝模組的純淨原版用戶端。
- **防重入保護**：在前置物理掛鉤（`ModifierProvider`、`GroundRule`、`WaterRule` 或 `WashHook`）內呼叫 `SoilActions` 任意變更方法，皆會回傳 `ActionResult.Status.REENTRANT` 且不修改狀態。
- **例外隔離**：已註冊的回呼或監聽器拋出的未檢查例外會被攔截並記錄，不會中斷該玩家的模擬或影響其他整合端。
- **事件遞迴深度保護**：後置事件派發（`onStateChanged`、`onPlayerReady`、`onPlayerUnload`）的巢狀深度上限為 `4`。狀態變更事件會排入佇列並依 FIFO 順序派發，避免監聽器收到倒序的修訂號。
- **零額外閒置開銷**：未註冊任何狀態變更監聽器時不會建立快照基準線；未註冊任何 `WaterRule` 時不會對每個方塊查詢水體規則。
- **關閉狀態語意**：伺服器停止後，`api.isOpen()` 回傳 `false`，新註冊會回傳非活躍控制代碼（`isActive() == false`），查詢回傳 `StateResult.Status.CLOSED`，變更操作回傳 `ActionResult.Status.CLOSED`。

## 取得 API

### 模組伺服器（Fabric / NeoForge / Forge）

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- 當 `server` 為 `null`、DirtyShoe 尚未初始化或伺服器已停止時，`DirtyShoeApiProvider.get(MinecraftServer server)` 會回傳 `null`。
- 若在非 `server.isSameThread()` 執行緒上呼叫，會拋出 `IllegalStateException`。

### Bukkit / Spigot / Paper 伺服器

透過 Bukkit 的 `ServicesManager` 取得 `DirtyShoeApi`。詳見 [bukkit-api/zh_TW.md](../bukkit-api/zh_TW.md)。

## 進入點介面：`DirtyShoeApi`

套件：`io.github.bingkkni.dirtyshoe.api`

| 方法 | 回傳型別 | 說明 |
| --- | --- | --- |
| `apiVersion()` | `int` | 回傳 `DirtyShoeApi.Const.API_VERSION`（`1`）。 |
| `isOpen()` | `boolean` | 所屬伺服器實例仍處於啟用狀態時回傳 `true`。 |
| `state(UUID playerId)` | `StateResult` | 查詢線上玩家的不可變權威快照。 |
| `actions()` | `SoilActions` | 主動髒污、護甲、彩色污漬與手動氣候變更入口。 |
| `modifiers()` | `ModifierRegistry` | 每 tick 無狀態修飾器與工作階段作用域修飾器註冊表。 |
| `events()` | `DirtyShoeEvents` | 清洗前掛鉤及生命週期／狀態變更監聽器。 |
| `environment()` | `EnvironmentRegistry` | 靜態地面倍率覆寫、動態地表規則與水體分類規則註冊表。 |
| `unregisterOwner(Object owner)` | `int` | 依參考相等（`==`）移除屬於 `owner` 的全部註冊項，並回傳移除數量。 |

## 狀態查詢（`io.github.bingkkni.dirtyshoe.api.state`）

### `StateResult(int status, PlayerSnapshot snapshot)`

- 輔助方法：`isReady()` 在 `status == Status.READY && snapshot != null` 時回傳 `true`。
- `StateResult.Status`：
  - `READY = 0` — 快照有效且為最新狀態。
  - `LOADING = 1` — 玩家工作階段仍在非同步載入中。
  - `OFFLINE = 2` — 玩家離線、非真人玩家，或 `playerId == null`。
  - `FROZEN = 3` — 工作階段失去儲存租約並已凍結。
  - `DEAD = 4` — 玩家處於死亡等待重生狀態。
  - `CLOSED = 5` — 伺服器 API 實例已關閉。

### `PlayerSnapshot`

| 欄位 | 型別 | 說明 |
| --- | --- | --- |
| `playerId` | `UUID` | 玩家 UUID。 |
| `revision` | `long` | 單調遞增的工作階段修訂號計數器。 |
| `gameTick` | `long` | 伺服器模擬 tick 計數器。 |
| `dimensionKey` | `String` | 語意維度 ID（例如 `minecraft:overworld`）。 |
| `worldKey` | `String` | 世界識別碼（模組伺服器等同維度 ID，Bukkit 上為世界 UUID）。 |
| `authenticated` | `boolean` | 若用戶端已完成相容協定握手則為 `true`。 |
| `armorCheck` | `boolean` | 此玩家目前生效的護甲沾污保護旗標。 |
| `hasBoots` / `hasLeggings` | `boolean` | 是否裝備了靴子／護腿。 |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | 已裝備的護甲層是否已載入且可寫入。 |
| `inner` / `outer` | `LayerSnapshot` | 皮膚內層與外層統計資料。 |
| `boots` / `leggings` | `LayerSnapshot` | 可為 `null` 的護甲層統計資料（未裝備或不可用時為 `null`）。 |
| `exposedCoverage` | `double` | 目前外露腿部像素的覆蓋率（`0.0`–`1.0`）。 |
| `exposedConcentration` | `double` | 外露髒污像素的平均濃度（`0.0`–`1.0`）。 |
| `bodyCoverage` | `double` | 整體腿部覆蓋率（`0.0`–`1.0`）。 |
| `groundFactor` | `double` | 上一個模擬步的有效地面倍率。 |
| `currentMultiplier` | `double` | 上一個模擬步的綜合積灰倍率。 |
| `climate` | `ClimateSnapshot` | 目前的自動、手動、作用域與有效氣候狀態。 |

### `LayerSnapshot`

`validPixels`（`int`）、`dirtyPixels`（`int`）、`coverage`（`double`）、`concentration`（`double`）、`totalDepth`（`double`）、`looseDepth`（`double`）、`averageTint`（`int`，RGB 或乾淨時為 `-1`）。

### `ClimateSnapshot`

`automaticWet`（`double`）、`automaticDry`（`double`）、`manualWetLevel`（`int`）、`manualWetRemaining`（`double`）、`manualDryLevel`（`int`）、`manualDryRemaining`（`double`）、`scopedWet`（`double`）、`scopedDry`（`double`）、`effectiveWet`（`double`）、`effectiveDry`（`double`）、`effectiveWetLevel`（`int`）、`effectiveDryLevel`（`int`）、`moist`（`boolean`）。

## 主動操作（`io.github.bingkkni.dirtyshoe.api.action`）

### `ActionResult(int status, boolean changed, long revision)`

- 輔助方法：`isSuccess()` 在 `status == Status.APPLIED || status == Status.UNCHANGED` 時回傳 `true`。
- `ActionResult.Status`：
  - `APPLIED = 0` — 變更已生效。
  - `UNCHANGED = 1` — 呼叫有效，但狀態已符合要求（冪等）。
  - `INVALID_ARGUMENT = 2` — 參數為空或超出範圍。
  - `NO_STAIN = 3` — 目標沒有可調整的既有污漬（例如乾淨時呼叫 `setConcentration`）。
  - `LOADING = 4` — 玩家資料仍在非同步載入中。
  - `OFFLINE = 5` — 玩家離線或非真人玩家。
  - `FROZEN = 6` — 工作階段失去儲存租約並已凍結。
  - `DEAD = 7` — 玩家已死亡。
  - `ARMOR_UNAVAILABLE = 8` — 目標護甲層仍在載入或不可用。
  - `REENTRANT = 9` — 在前置物理掛鉤內重入呼叫。
  - `CLOSED = 10` — 伺服器 API 實例已關閉。

### `SoilActions`

| 方法 | 說明 |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | 設定有效圖層覆蓋率（`ratio` 介於 `[0.0, 1.0]`）。 |
| `setConcentration(UUID playerId, double ratio)` | 調整既有污漬的平均濃度（`ratio` 介於 `[0.0, 1.0]`）。若乾淨則回傳 `NO_STAIN`。 |
| `clearSkin(UUID playerId)` | 清除皮膚內外層污漬與待結算的灰塵／污漬預算。 |
| `clearArmor(UUID playerId)` | 清除目前穿戴的靴子與護腿上的髒污。 |
| `clearSlot(UUID playerId, int slotKind)` | 清除單一護甲槽位（`SlotKind.BOOTS = 0`、`SlotKind.LEGGINGS = 1`）。 |
| `clearAll(UUID playerId)` | 清除皮膚與可用的已穿戴護甲髒污。 |
| `applyStain(UUID playerId, StainSpec spec)` | 依腿部與地面接觸權重施加伺服器權威的彩色污漬，與用戶端專屬血漬隔離。 |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 設定手動潮濕效果（`level` 介於 `0..255`；`seconds == 0` 代表清除）。 |
| `clearWetEffect(UUID playerId)` | 清除手動潮濕效果。 |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 設定手動乾燥效果（`level` 介於 `0..255`；`seconds == 0` 代表清除）。 |
| `clearDryEffect(UUID playerId)` | 清除手動乾燥效果。 |
| `setArmorOverride(UUID playerId, int override)` | 設定單一玩家的護甲沾污模式：`ArmorOverride.FOLLOW = 0`、`ENABLE = 1`、`DISABLE = 2`。 |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

Record 建構子會套用標準化處理：
- `rgb` 會以 `StainSpec.Const.RGB_MASK`（`0xffffff`）遮罩。
- `hits` 會限制在 `[0, 4096]`（`StainSpec.Const.MAX_HITS`）。
- `maxHeight` 會限制在 `[0.0, 12.0]`（`StainSpec.Const.MAX_HEIGHT`；非有限值預設為 `12.0`）。
- `targetMask` 使用 `StainSpec.TargetMask` 位元旗標：
  - `EXPOSED = 0` — 落在最外層可見像素（若啟用 `armorCheck` 且任一已裝備槽位仍在載入／不可用，則以 `ARMOR_UNAVAILABLE` 拒絕）。
  - `SKIN = 1` — 目前可見的皮膚層。
  - `BOOTS = 2` — 目前裝備的靴子層。
  - `LEGGINGS = 4` — 目前裝備的護腿層。
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`。
  - 含有未知旗標位元時會退回 `EXPOSED`。
- `floating`：`true` 會沉積在乾燥落地時可抖落的浮塵；`false` 會沉積牢固附著的污漬。

## 修飾器（`io.github.bingkkni.dirtyshoe.api.modifier`）

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — 註冊每 tick 無狀態的提供者。以相同的 `(owner, id)` 重新註冊會取代先前的項目。
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — 將非持久性修飾器附加至玩家目前活躍的工作階段。登出、死亡、工作階段被取代或伺服器停止時會自動失效。若玩家目前尚未就緒且可寫入，則回傳非活躍控制代碼。

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`。回傳 `null` 視為無修改。

### `ModifierContext`

`playerId`、`dimensionKey`、`worldKey`、`x`、`y`、`z`、`onGround`、`sprinting`、`swimming`、`crouching`、`inWater`、`hasBoots`、`hasLeggings`、`baseGroundFactor`。

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`：有限值，限制在 `[0.0, 100.0]`（非有限值預設為 `1.0`）。
- `dirtyWaterStain`：有限值，限制在 `[0.0, 1000.0]`（非有限值預設為 `1.0`）。
- `scopedWet`：有限值，限制在 `[0.0, 63.75]`（`255 * 0.25`；非有限值預設為 `0.0`）。
- `scopedDry`：有限值，限制在 `[0.0, 1.0]`（非有限值預設為 `0.0`）。
- 合併語意：`walkDirt` 與 `dirtyWaterStain` 會在所有啟用的提供者與作用域修飾器間相乘（乘積限制在上限內）；`scopedWet` 與 `scopedDry` 取最大值。
- 工廠輔助方法：`ModifierSet.dirtRate(multiplier)`、`ModifierSet.walkDirt(multiplier)`、`ModifierSet.wetBonus(wet)`、`ModifierSet.wetLevel(level)`、`ModifierSet.dryBonus(dry)`、`ModifierSet.dryLevel(level)` 以及 `ModifierSet.Const.NONE`。

## 事件與清洗掛鉤（`io.github.bingkkni.dirtyshoe.api.event`）

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — 清洗前攔截／縮放掛鉤。
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — 在權威狀態或手動效果發生實質變更時觸發（忽略純倒數 tick 遞減）。
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — 在玩家髒污資料載入完成時觸發。
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — 在已就緒的玩家工作階段移除後觸發。

### `WashHook`、`WashContext` 與 `WashDecision`

- `WashHook#decide(WashContext context)` 僅在玩家實際接觸有效清洗介質時才會求值。回傳 `null` 表示保持倍率不變。
- `WashContext` 欄位：`playerId`、`dimensionKey`、`worldKey`、`medium`、`hasBoots`、`hasLeggings`、`armorCheck`、`swimming`、`baseFraction`。
  - 輔助方法：`isCleanWater()`、`hasLegArmor()`。
  - `WashContext.Medium`：`WATER_WALK = 1`、`WATER_SWIM = 2`、`CAULDRON = 3`、`LAVA = 4`、`FIRE = 5`、`SNOW = 6`、`POWDER_SNOW = 7`。
- `WashDecision(boolean cancelled, double multiplier)`：
  - 非有限或 `<= 0.0` 的倍率會標準化為取消清洗（`cancelled = true, multiplier = 0.0`）。
  - 正數倍率會限制在 `WashDecision.Const.MAX_MULTIPLIER`（`1000.0`）。
  - 常數與工廠方法：`WashDecision.Const.DEFAULT`、`WashDecision.Const.CANCEL`、`WashDecision.scale(multiplier)`。
  - 掛鉤依註冊順序執行；第一個取消會立即短路，倍率會相乘（上限 `1000.0`）。

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`：
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## 環境規則（`io.github.bingkkni.dirtyshoe.api.environment`）

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — 註冊單一方塊的靜態倍率覆寫（限制在 `[0.0, 100.0]`）。各項目依 `blockId` 堆疊；以相同的 `(owner, blockId)` 重新註冊會取代該擁有者的項目。註冊與註銷時都會立即使伺服器方塊快取失效。
- `registerGroundRule(Object owner, String id, GroundRule rule)` — 註冊動態地表規則，在靜態快取查表**之後**求值且不會污染快取。規則依序串聯並傳遞更新後的 `baseFactor` 與 `ModifierContext.baseGroundFactor()`。非有限回傳值會保留先前的倍率；有限值會限制在 `[0.0, 100.0]`。
- `registerWaterRule(Object owner, String id, WaterRule rule)` — 註冊單一方塊的水體分類規則。依註冊順序求值；最後一個非 `DEFAULT` 的決定生效。回傳 `null` 會保留先前的決定。

### `WaterContext` 與 `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`。
- `WaterDecision(int mode, int waterColor)`：
  - `WaterDecision.Mode`：`DEFAULT = 0`、`CLEAN = 1`、`DIRTY = 2`。
  - 輔助方法與預設值：`WaterDecision.Const.DEFAULT`、`WaterDecision.clean()`、`WaterDecision.dirty(int rgb)`。
  - `rgb` 會以 `0xffffff` 遮罩。

## 最小範例（模組伺服器）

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
