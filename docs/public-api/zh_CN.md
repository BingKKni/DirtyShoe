# DirtyShoe 服务端公开 API

<p align="center">
  <a href="en_US.md">English</a> | <b>简体中文</b> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API 版本：`1`（`DirtyShoeApi.Const.API_VERSION`）。

本文档介绍所有现代模组服务端（**Fabric**、**NeoForge**、**Forge**）与 **Bukkit / Spigot / Paper** 插件共用的服务端权威公开 API（`io.github.bingkkni.dirtyshoe.api.*`）。关于 Bukkit 插件专属的服务获取方式、自动清理与原生事件，请参阅 [bukkit-api/zh_CN.md](../bukkit-api/zh_CN.md)。

## 核心契约

- **仅限服务端主线程**：`DirtyShoeApi`、`DirtyShoeApiProvider`、各注册表及活跃态 `Registration#close()` 都必须在服务端主线程调用，跨线程调用会抛出 `IllegalStateException`。
- **基于归属对象的生命周期**：每次注册都需传入非空 `owner`，按引用相等（`==`）匹配。请保存 `Registration` 句柄或在停服/重载时调用 `api.unregisterOwner(owner)`（在 Bukkit / Paper 上传入 `Plugin` 实例即可在 `PluginDisableEvent` 时自动回收）。
- **幂等句柄**：`Registration` 实现 `AutoCloseable`。重复关闭或关闭已被覆盖/失效的句柄不会报错，也不会影响新的注册。
- **无需客户端装端握手**：`state(playerId)` 与 `actions()` 对所有已加载、可写、在线的真人玩家均有效，包括未安装 Mod 的纯净原版客户端。
- **防重入保护**：在前置物理钩子（`ModifierProvider`、`GroundRule`、`WaterRule`、`WashHook`）内调用 `SoilActions` 任意写操作都会返回 `ActionResult.Status.REENTRANT` 且不修改状态。
- **异常隔离**：外部回调或监听器抛出的未检查异常会被捕获并记录日志，不会中断玩家模拟或影响其他集成方。
- **事件递归深度保护**：后置事件（`onStateChanged`、`onPlayerReady`、`onPlayerUnload`）嵌套深度上限为 `4`。状态变化事件按 FIFO 顺序排队派发，避免监听器收到倒序修订号。
- **零额外空闲开销**：未注册任何状态变化监听器时不构建对比基线快照；未注册 `WaterRule` 时不对每个方块执行水体规则查询。
- **关闭态语义**：停服后 `api.isOpen()` 返回 `false`，新注册返回非活跃句柄（`isActive() == false`），查询返回 `StateResult.Status.CLOSED`，写操作返回 `ActionResult.Status.CLOSED`。

## 获取 API

### 模组服务端（Fabric / NeoForge / Forge）

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- 当 `server` 为 `null`、DirtyShoe 尚未就绪或服务端已停止时，`DirtyShoeApiProvider.get(MinecraftServer server)` 返回 `null`。
- 非 `server.isSameThread()` 线程调用会抛出 `IllegalStateException`。

### Bukkit / Spigot / Paper 服务端

通过 Bukkit 的 `ServicesManager` 获取 `DirtyShoeApi`，详见 [bukkit-api/zh_CN.md](../bukkit-api/zh_CN.md)。

## 入口接口：`DirtyShoeApi`

包名：`io.github.bingkkni.dirtyshoe.api`

| 方法 | 返回值 | 说明 |
| --- | --- | --- |
| `apiVersion()` | `int` | 返回 `DirtyShoeApi.Const.API_VERSION`（`1`）。 |
| `isOpen()` | `boolean` | 所属服务端实例仍处于运行状态时返回 `true`。 |
| `state(UUID playerId)` | `StateResult` | 查询在线玩家的不可变权威状态快照。 |
| `actions()` | `SoilActions` | 主动脏污、护甲、彩色污渍与手动气候操作入口。 |
| `modifiers()` | `ModifierRegistry` | 每刻无状态修饰器与会话级作用域修饰器注册表。 |
| `events()` | `DirtyShoeEvents` | 清洗前钩子及生命周期/状态变化监听器注册表。 |
| `environment()` | `EnvironmentRegistry` | 静态方块倍率覆写、动态地表规则与水体分类规则注册表。 |
| `unregisterOwner(Object owner)` | `int` | 按引用相等（`==`）一次性移除 `owner` 的全部注册项并返回移除数量。 |

## 状态查询（`io.github.bingkkni.dirtyshoe.api.state`）

### `StateResult(int status, PlayerSnapshot snapshot)`

- 辅助方法：`isReady()` 在 `status == Status.READY && snapshot != null` 时返回 `true`。
- `StateResult.Status`：
  - `READY = 0` — 快照有效且为最新。
  - `LOADING = 1` — 玩家数据仍在异步加载中。
  - `OFFLINE = 2` — 玩家离线、非真人或 `playerId == null`。
  - `FROZEN = 3` — 会话失去存储租约并已冻结。
  - `DEAD = 4` — 玩家处于死亡待重生状态。
  - `CLOSED = 5` — 服务端 API 实例已关闭。

### `PlayerSnapshot`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `playerId` | `UUID` | 玩家 UUID。 |
| `revision` | `long` | 单调递增的会话修订号。 |
| `gameTick` | `long` | 服务端模拟 tick 计数。 |
| `dimensionKey` | `String` | 语义维度 ID（如 `minecraft:overworld`）。 |
| `worldKey` | `String` | 世界标识（模组端同维度 ID，Bukkit 端为世界 UUID）。 |
| `authenticated` | `boolean` | 客户端已完成兼容协议握手时为 `true`。 |
| `armorCheck` | `boolean` | 该玩家当前生效的护甲沾灰开关。 |
| `hasBoots` / `hasLeggings` | `boolean` | 是否穿戴了靴子 / 护腿。 |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | 穿戴的护甲层是否已加载且可写。 |
| `inner` / `outer` | `LayerSnapshot` | 皮肤内层与外层统计。 |
| `boots` / `leggings` | `LayerSnapshot` | 护甲层统计（未穿戴或不可用时为 `null`）。 |
| `exposedCoverage` | `double` | 当前外露腿部像素覆盖率（`0.0`–`1.0`）。 |
| `exposedConcentration` | `double` | 外露脏污像素平均浓度（`0.0`–`1.0`）。 |
| `bodyCoverage` | `double` | 整体腿部覆盖率（`0.0`–`1.0`）。 |
| `groundFactor` | `double` | 上一模拟步的有效地面倍率。 |
| `currentMultiplier` | `double` | 上一模拟步的综合沾灰倍率。 |
| `climate` | `ClimateSnapshot` | 自动、手动、作用域及综合气候状态。 |

### `LayerSnapshot`

`validPixels`（`int`）、`dirtyPixels`（`int`）、`coverage`（`double`）、`concentration`（`double`）、`totalDepth`（`double`）、`looseDepth`（`double`）、`averageTint`（`int`，RGB 或干净时为 `-1`）。

### `ClimateSnapshot`

`automaticWet`（`double`）、`automaticDry`（`double`）、`manualWetLevel`（`int`）、`manualWetRemaining`（`double`）、`manualDryLevel`（`int`）、`manualDryRemaining`（`double`）、`scopedWet`（`double`）、`scopedDry`（`double`）、`effectiveWet`（`double`）、`effectiveDry`（`double`）、`effectiveWetLevel`（`int`）、`effectiveDryLevel`（`int`）、`moist`（`boolean`）。

## 主动操作（`io.github.bingkkni.dirtyshoe.api.action`）

### `ActionResult(int status, boolean changed, long revision)`

- 辅助方法：`isSuccess()` 在 `status == Status.APPLIED || status == Status.UNCHANGED` 时返回 `true`。
- `ActionResult.Status`：
  - `APPLIED = 0` — 修改已生效。
  - `UNCHANGED = 1` — 操作合法，但状态已满足目标（幂等）。
  - `INVALID_ARGUMENT = 2` — 参数为空或越界。
  - `NO_STAIN = 3` — 目标没有可调整的既有污渍（如干净时调用 `setConcentration`）。
  - `LOADING = 4` — 玩家数据仍在异步加载中。
  - `OFFLINE = 5` — 玩家离线或非真人。
  - `FROZEN = 6` — 会话已失去租约并冻结。
  - `DEAD = 7` — 玩家处于死亡状态。
  - `ARMOR_UNAVAILABLE = 8` — 目标护甲层正在加载或不可用。
  - `REENTRANT = 9` — 在前置物理钩子中重入调用。
  - `CLOSED = 10` — 服务端 API 实例已关闭。

### `SoilActions`

| 方法 | 说明 |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | 设置有效图层覆盖率（`ratio` 范围 `[0.0, 1.0]`）。 |
| `setConcentration(UUID playerId, double ratio)` | 调整既有污渍平均浓度（`ratio` 范围 `[0.0, 1.0]`），干净时返回 `NO_STAIN`。 |
| `clearSkin(UUID playerId)` | 清空皮肤内外层污渍与待结算预算。 |
| `clearArmor(UUID playerId)` | 清空当前穿戴的靴子与护腿污渍。 |
| `clearSlot(UUID playerId, int slotKind)` | 清空指定护甲槽（`SlotKind.BOOTS = 0`、`SlotKind.LEGGINGS = 1`）。 |
| `clearAll(UUID playerId)` | 同时清空皮肤与可用穿戴护甲污渍。 |
| `applyStain(UUID playerId, StainSpec spec)` | 按腿部着地权重施加服务端权威彩色污渍，与客户端血渍隔离。 |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 设置手动潮湿效果（`level` 范围 `0..255`；`seconds == 0` 清除）。 |
| `clearWetEffect(UUID playerId)` | 清除手动潮湿效果。 |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 设置手动干燥效果（`level` 范围 `0..255`；`seconds == 0` 清除）。 |
| `clearDryEffect(UUID playerId)` | 清除手动干燥效果。 |
| `setArmorOverride(UUID playerId, int override)` | 设置玩家护甲沾灰覆写：`ArmorOverride.FOLLOW = 0`、`ENABLE = 1`、`DISABLE = 2`。 |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

构造器自动执行规范化：
- `rgb` 按 `StainSpec.Const.RGB_MASK`（`0xffffff`）掩码。
- `hits` 钳制在 `[0, 4096]`（`StainSpec.Const.MAX_HITS`）。
- `maxHeight` 钳制在 `[0.0, 12.0]`（`StainSpec.Const.MAX_HEIGHT`，非有限值回退为 `12.0`）。
- `targetMask` 使用 `StainSpec.TargetMask` 位掩码：
  - `EXPOSED = 0` — 落到最外层可见像素（开启 `armorCheck` 且任意穿戴槽正在加载/不可用时返回 `ARMOR_UNAVAILABLE`）。
  - `SKIN = 1` — 当前可见皮肤层。
  - `BOOTS = 2` — 当前穿戴靴子层。
  - `LEGGINGS = 4` — 当前穿戴护腿层。
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`。
  - 包含未知位时回退为 `EXPOSED`。
- `floating`：`true` 沉积可被干燥跳跃抖落的浮尘；`false` 沉积牢固污渍。

## 修饰器（`io.github.bingkkni.dirtyshoe.api.modifier`）

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — 注册每刻无状态求值的修饰器；重复注册相同 `(owner, id)` 会覆盖旧条目。
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — 为当前在线就绪玩家挂载非持久化修饰器；离场、死亡、会话替换或停服时自动失效。玩家未就绪或不可写时返回非活跃句柄。

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`；返回 `null` 视作无修饰。

### `ModifierContext`

`playerId`、`dimensionKey`、`worldKey`、`x`、`y`、`z`、`onGround`、`sprinting`、`swimming`、`crouching`、`inWater`、`hasBoots`、`hasLeggings`、`baseGroundFactor`。

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`：有限值，钳制到 `[0.0, 100.0]`（非有限值默认 `1.0`）。
- `dirtyWaterStain`：有限值，钳制到 `[0.0, 1000.0]`（非有限值默认 `1.0`）。
- `scopedWet`：有限值，钳制到 `[0.0, 63.75]`（`255 * 0.25`；非有限值默认 `0.0`）。
- `scopedDry`：有限值，钳制到 `[0.0, 1.0]`（非有限值默认 `0.0`）。
- 叠加规则：`walkDirt` 与 `dirtyWaterStain` 在所有生效提供者与作用域修饰器间累乘（并钳制上限）；`scopedWet` 与 `scopedDry` 取最大值。
- 工厂方法：`ModifierSet.dirtRate(multiplier)`、`ModifierSet.walkDirt(multiplier)`、`ModifierSet.wetBonus(wet)`、`ModifierSet.wetLevel(level)`、`ModifierSet.dryBonus(dry)`、`ModifierSet.dryLevel(level)` 与 `ModifierSet.Const.NONE`。

## 事件与清洗钩子（`io.github.bingkkni.dirtyshoe.api.event`）

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — 清洗结算前拦截或缩放钩子。
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — 在权威污渍或手动气候发生实质变化时触发（忽略纯倒计时递减）。
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — 玩家数据加载就绪时触发。
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — 已就绪会话离场卸载后触发。

### `WashHook`、`WashContext` 与 `WashDecision`

- `WashHook#decide(WashContext context)` 仅在玩家实际接触有效清洗介质时求值；返回 `null` 保持倍率不变。
- `WashContext` 字段：`playerId`、`dimensionKey`、`worldKey`、`medium`、`hasBoots`、`hasLeggings`、`armorCheck`、`swimming`、`baseFraction`。
  - 辅助方法：`isCleanWater()`、`hasLegArmor()`。
  - `WashContext.Medium`：`WATER_WALK = 1`、`WATER_SWIM = 2`、`CAULDRON = 3`、`LAVA = 4`、`FIRE = 5`、`SNOW = 6`、`POWDER_SNOW = 7`。
- `WashDecision(boolean cancelled, double multiplier)`：
  - 非有限或 `<= 0.0` 的倍率会被规范化为取消清洗（`cancelled = true, multiplier = 0.0`）。
  - 正数倍率钳制到 `WashDecision.Const.MAX_MULTIPLIER`（`1000.0`）。
  - 常量与工厂：`WashDecision.Const.DEFAULT`、`WashDecision.Const.CANCEL`、`WashDecision.scale(multiplier)`。
  - 按注册顺序串联执行：首个取消立即短路，倍率累乘（上限 `1000.0`）。

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`：
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## 环境规则（`io.github.bingkkni.dirtyshoe.api.environment`）

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — 注册静态方块倍率覆写（钳制到 `[0.0, 100.0]`）。按 `blockId` 维护栈，相同 `(owner, blockId)` 会替换旧条目；注册与注销都会立即失效方块缓存。
- `registerGroundRule(Object owner, String id, GroundRule rule)` — 注册动态地表规则，在静态缓存查表**之后**求值且不污染缓存。多条规则按顺序传入更新后的 `baseFactor` 与 `ModifierContext.baseGroundFactor()`；非有限值保留上一倍率，有限值钳制到 `[0.0, 100.0]`。
- `registerWaterRule(Object owner, String id, WaterRule rule)` — 注册单格水体分类规则，按注册顺序求值，最后一个非 `DEFAULT` 决策生效；返回 `null` 保留上一决策。

### `WaterContext` 与 `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`。
- `WaterDecision(int mode, int waterColor)`：
  - `WaterDecision.Mode`：`DEFAULT = 0`、`CLEAN = 1`、`DIRTY = 2`。
  - 辅助与默认：`WaterDecision.Const.DEFAULT`、`WaterDecision.clean()`、`WaterDecision.dirty(int rgb)`。
  - `rgb` 按 `0xffffff` 掩码。

## 最小示例（模组服务端）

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
