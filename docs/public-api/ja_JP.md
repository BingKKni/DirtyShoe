# DirtyShoe サーバー公開 API

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <b>日本語</b> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API バージョン: `1` (`DirtyShoeApi.Const.API_VERSION`)。

このドキュメントでは、すべてのモダンな Mod サーバー (**Fabric**、**NeoForge**、**Forge**) および **Bukkit / Spigot / Paper** プラグインで利用できる、サーバー権威の共通 DirtyShoe API (`io.github.bingkkni.dirtyshoe.api.*`) について説明します。Bukkit 固有のサービス取得、プラグインの自動クリーンアップ、およびネイティブ Bukkit イベントについては [bukkit-api/ja_JP.md](../bukkit-api/ja_JP.md) を参照してください。

## コア契約

- **サーバーメインスレッド専用**: `DirtyShoeApi`、`DirtyShoeApiProvider`、各種レジストリ、およびアクティブな `Registration#close()` のすべてのメソッドはサーバーのメインスレッドから呼び出す必要があります。別スレッドから呼び出すと `IllegalStateException` がスローされます。
- **オーナーベースのライフサイクル**: すべての登録は `null` でない `owner` オブジェクトを受け取り、参照等価性 (`==`) で照合します。`Registration` ハンドルを保持するか、シャットダウン／リロード時に `api.unregisterOwner(owner)` を呼び出してください。(Bukkit / Paper では `Plugin` インスタンスを渡すと `PluginDisableEvent` 時に自動クリーンアップされます。)
- **べき等なハンドル**: `Registration` は `AutoCloseable` を実装しています。`close()` を複数回呼び出しても、すでに置換または無効化されたハンドルに対して呼び出しても安全な no-op となり、新しい登録を削除することはありません。
- **クライアントハンドシェイク不要**: `state(playerId)` および `actions()` は、Mod 未導入のバニラクライアントを含め、ロード済みで書き込み可能なオンラインの実プレイヤー全員に対して機能します。
- **再入防止**: 物理計算前のフック (`ModifierProvider`、`GroundRule`、`WaterRule`、または `WashHook`) 内から `SoilActions` の任意の変更メソッドを呼び出すと、状態を変更せずに `ActionResult.Status.REENTRANT` を返します。
- **例外の隔離**: 登録されたコールバックやリスナーが非チェック例外をスローした場合、例外は捕捉されてログ出力されます。対象プレイヤーのシミュレーションや他の連携機能を中断させることはありません。
- **イベント深度ガード**: ネストされた後処理イベント (`onStateChanged`、`onPlayerReady`、`onPlayerUnload`) のディスパッチ深度は上限 `4` に制限されています。状態変更イベントはキューに入れられ FIFO 順で配信されるため、リスナーが逆順のリビジョンを受け取ることはありません。
- **アイドル時のオーバーヘッドゼロ**: 状態変更リスナーが少なくとも 1 つ登録されていない限りスナップショットのベースラインは構築されません。`WaterRule` が少なくとも 1 つ登録されていない限りブロックごとの水ルール照会は行われません。
- **クローズ状態**: サーバー停止後は `api.isOpen()` が `false` を返し、新規登録は非アクティブなハンドル (`isActive() == false`) を返し、クエリは `StateResult.Status.CLOSED` を、変更操作は `ActionResult.Status.CLOSED` を返します。

## API の取得

### Mod サーバー (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `server` が `null` の場合、DirtyShoe が未初期化の場合、またはサーバーが停止済みの場合、`DirtyShoeApiProvider.get(MinecraftServer server)` は `null` を返します。
- `server.isSameThread()` 以外から呼び出すと `IllegalStateException` をスローします。

### Bukkit / Spigot / Paper サーバー

Bukkit の `ServicesManager` から `DirtyShoeApi` を取得します。詳細は [bukkit-api/ja_JP.md](../bukkit-api/ja_JP.md) を参照してください。

## エントリインターフェース: `DirtyShoeApi`

パッケージ: `io.github.bingkkni.dirtyshoe.api`

| メソッド | 戻り値 | 説明 |
| --- | --- | --- |
| `apiVersion()` | `int` | `DirtyShoeApi.Const.API_VERSION` (`1`) を返します。 |
| `isOpen()` | `boolean` | 対象のサーバーインスタンスが稼働中の間 `true` を返します。 |
| `state(UUID playerId)` | `StateResult` | オンラインプレイヤーの不変な権威スナップショットを照会します。 |
| `actions()` | `SoilActions` | 汚れ、防具、着色汚れ、および手動気候変更の操作エントリです。 |
| `modifiers()` | `ModifierRegistry` | 毎 tick のステートレス修飾子とセッションスコープ修飾子のレジストリです。 |
| `events()` | `DirtyShoeEvents` | 洗浄前フックおよびライフサイクル／状態変更リスナーです。 |
| `environment()` | `EnvironmentRegistry` | 静的地面係数オーバーライド、動的地面ルール、水分類ルールのレジストリです。 |
| `unregisterOwner(Object owner)` | `int` | `owner` に属するすべての登録 (`==` で一致) を削除し、削除件数を返します。 |

## 状態照会 (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- ヘルパー: `isReady()` は `status == Status.READY && snapshot != null` を返します。
- `StateResult.Status`:
  - `READY = 0` — スナップショットは有効で最新です。
  - `LOADING = 1` — プレイヤーセッションは非同期ロード中です。
  - `OFFLINE = 2` — プレイヤーはオフライン、実プレイヤーではない、または `playerId == null` です。
  - `FROZEN = 3` — セッションがストレージリースを失い凍結されています。
  - `DEAD = 4` — プレイヤーは死亡しておりリスポーン待ちです。
  - `CLOSED = 5` — サーバー API インスタンスはクローズされています。

### `PlayerSnapshot`

| フィールド | 型 | 説明 |
| --- | --- | --- |
| `playerId` | `UUID` | プレイヤーの UUID。 |
| `revision` | `long` | 単調増加するセッションリビジョンカウンタ。 |
| `gameTick` | `long` | サーバーシミュレーション tick カウンタ。 |
| `dimensionKey` | `String` | セマンティックディメンション ID (例: `minecraft:overworld`)。 |
| `worldKey` | `String` | ワールド識別子 (Mod サーバーではディメンション ID と同一、Bukkit ではワールド UUID)。 |
| `authenticated` | `boolean` | クライアントが互換プロトコルハンドシェイクを完了している場合 `true`。 |
| `armorCheck` | `boolean` | このプレイヤーに適用されている防具汚れ保護フラグ。 |
| `hasBoots` / `hasLeggings` | `boolean` | ブーツ／レギンスを装備しているかどうか。 |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | 装備中の防具レイヤーがロード済みで書き込み可能かどうか。 |
| `inner` / `outer` | `LayerSnapshot` | スキン内層と外層の統計情報。 |
| `boots` / `leggings` | `LayerSnapshot` | null 許容の防具レイヤー統計情報 (未装備または利用不可時は `null`)。 |
| `exposedCoverage` | `double` | 現在露出している脚ピクセルの被覆率 (`0.0`–`1.0`)。 |
| `exposedConcentration` | `double` | 汚れた露出ピクセルの平均濃度 (`0.0`–`1.0`)。 |
| `bodyCoverage` | `double` | 脚全体の被覆率 (`0.0`–`1.0`)。 |
| `groundFactor` | `double` | 直前のシミュレーションステップにおける有効な地面係数。 |
| `currentMultiplier` | `double` | 直前のステップにおける総合的な埃蓄積倍率。 |
| `climate` | `ClimateSnapshot` | 現在の自動、手動、スコープ、および有効な気候状態。 |

### `LayerSnapshot`

`validPixels` (`int`)、`dirtyPixels` (`int`)、`coverage` (`double`)、`concentration` (`double`)、`totalDepth` (`double`)、`looseDepth` (`double`)、`averageTint` (`int`、RGB または清潔時は `-1`)。

### `ClimateSnapshot`

`automaticWet` (`double`)、`automaticDry` (`double`)、`manualWetLevel` (`int`)、`manualWetRemaining` (`double`)、`manualDryLevel` (`int`)、`manualDryRemaining` (`double`)、`scopedWet` (`double`)、`scopedDry` (`double`)、`effectiveWet` (`double`)、`effectiveDry` (`double`)、`effectiveWetLevel` (`int`)、`effectiveDryLevel` (`int`)、`moist` (`boolean`)。

## アクション (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- ヘルパー: `isSuccess()` は `status == Status.APPLIED || status == Status.UNCHANGED` を返します。
- `ActionResult.Status`:
  - `APPLIED = 0` — 変更が反映されました。
  - `UNCHANGED = 1` — 有効な呼び出しですが、状態はすでに要求と一致しています (べき等)。
  - `INVALID_ARGUMENT = 2` — パラメータが `null` または範囲外です。
  - `NO_STAIN = 3` — 対象に調整可能な既存の汚れがありません (例: 清潔な状態で `setConcentration` を呼び出した場合)。
  - `LOADING = 4` — プレイヤーデータは非同期ロード中です。
  - `OFFLINE = 5` — プレイヤーはオフラインまたは実プレイヤーではありません。
  - `FROZEN = 6` — セッションがストレージリースを失い凍結されています。
  - `DEAD = 7` — プレイヤーは死亡しています。
  - `ARMOR_UNAVAILABLE = 8` — 対象の防具レイヤーがロード中または利用不可です。
  - `REENTRANT = 9` — 物理計算前のフック内から呼び出されました。
  - `CLOSED = 10` — サーバー API インスタンスはクローズされています。

### `SoilActions`

| メソッド | 説明 |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | 有効レイヤーの被覆率を設定します (`ratio` は `[0.0, 1.0]`)。 |
| `setConcentration(UUID playerId, double ratio)` | 既存の汚れの平均濃度を調整します (`ratio` は `[0.0, 1.0]`)。清潔な場合は `NO_STAIN` を返します。 |
| `clearSkin(UUID playerId)` | スキン内外層の汚れと保留中の埃／汚れ予算を消去します。 |
| `clearArmor(UUID playerId)` | 現在装備中のブーツとレギンスの汚れを消去します。 |
| `clearSlot(UUID playerId, int slotKind)` | 1 つの防具スロットを消去します (`SlotKind.BOOTS = 0`、`SlotKind.LEGGINGS = 1`)。 |
| `clearAll(UUID playerId)` | スキンと利用可能な装備中防具の両方を消去します。 |
| `applyStain(UUID playerId, StainSpec spec)` | 脚と地面の接触で重み付けされたサーバー権威の着色汚れを付与します。クライアント専用の血痕とは隔離されています。 |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 手動の湿潤効果を設定します (`level` は `0..255`、`seconds == 0` で解除)。 |
| `clearWetEffect(UUID playerId)` | 手動の湿潤効果を解除します。 |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 手動の乾燥効果を設定します (`level` は `0..255`、`seconds == 0` で解除)。 |
| `clearDryEffect(UUID playerId)` | 手動の乾燥効果を解除します。 |
| `setArmorOverride(UUID playerId, int override)` | プレイヤー別の防具汚れモードを設定します: `ArmorOverride.FOLLOW = 0`、`ENABLE = 1`、`DISABLE = 2`。 |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

record コンストラクタによって以下の正規化が適用されます:
- `rgb` は `StainSpec.Const.RGB_MASK` (`0xffffff`) でマスクされます。
- `hits` は `[0, 4096]` (`StainSpec.Const.MAX_HITS`) にクランプされます。
- `maxHeight` は `[0.0, 12.0]` (`StainSpec.Const.MAX_HEIGHT`、非有限値の既定値は `12.0`) にクランプされます。
- `targetMask` は `StainSpec.TargetMask` のビットフラグを使用します:
  - `EXPOSED = 0` — 最外層の可視ピクセルに付着します (`armorCheck` が有効かつ装備スロットのいずれかがロード中／利用不可の場合は `ARMOR_UNAVAILABLE` で拒否されます)。
  - `SKIN = 1` — 現在可視のスキンレイヤー。
  - `BOOTS = 2` — 現在装備中のブーツレイヤー。
  - `LEGGINGS = 4` — 現在装備中のレギンスレイヤー。
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`。
  - 未知のマスクビットは `EXPOSED` にフォールバックします。
- `floating`: `true` は乾燥時の着地で振り落とせる浮いた埃を堆積させ、`false` はしっかり定着する汚れを堆積させます。

## 修飾子 (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — 毎 tick 評価されるステートレスなプロバイダーを登録します。同じ `(owner, id)` で再登録すると前のエントリを置き換えます。
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — プレイヤーの現在アクティブなセッションに非永続の修飾子を付与します。ログアウト、死亡、セッション置換、サーバー停止時に自動的に無効化されます。プレイヤーが現在準備完了かつ書き込み可能でない場合は非アクティブなハンドルを返します。

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`。`null` を返すと修飾なしとして扱われます。

### `ModifierContext`

`playerId`、`dimensionKey`、`worldKey`、`x`、`y`、`z`、`onGround`、`sprinting`、`swimming`、`crouching`、`inWater`、`hasBoots`、`hasLeggings`、`baseGroundFactor`。

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`: 有限値、`[0.0, 100.0]` にクランプ (非有限値の既定値は `1.0`)。
- `dirtyWaterStain`: 有限値、`[0.0, 1000.0]` にクランプ (非有限値の既定値は `1.0`)。
- `scopedWet`: 有限値、`[0.0, 63.75]` (`255 * 0.25`、非有限値の既定値は `0.0`) にクランプ。
- `scopedDry`: 有限値、`[0.0, 1.0]` にクランプ (非有限値の既定値は `0.0`)。
- 合成規則: `walkDirt` と `dirtyWaterStain` は有効な全プロバイダーおよびスコープ修飾子にわたって乗算されます (積は上限にクランプ)。`scopedWet` と `scopedDry` は最大値を取ります。
- ファクトリヘルパー: `ModifierSet.dirtRate(multiplier)`、`ModifierSet.walkDirt(multiplier)`、`ModifierSet.wetBonus(wet)`、`ModifierSet.wetLevel(level)`、`ModifierSet.dryBonus(dry)`、`ModifierSet.dryLevel(level)`、および `ModifierSet.Const.NONE`。

## イベントと洗浄フック (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — 洗浄前のインターセプト／倍率調整フック。
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — 権威状態または手動効果に実質的な変化があったときに発火します (純粋なカウントダウン tick の減少は無視します)。
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — プレイヤーの汚れデータのロードが完了したときに発火します。
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — 準備完了状態のプレイヤーセッションが削除された後に発火します。

### `WashHook`、`WashContext`、`WashDecision`

- `WashHook#decide(WashContext context)` は、プレイヤーが実際に有効な洗浄媒体に接触したときのみ評価されます。`null` を返すと倍率は変更されません。
- `WashContext` フィールド: `playerId`、`dimensionKey`、`worldKey`、`medium`、`hasBoots`、`hasLeggings`、`armorCheck`、`swimming`、`baseFraction`。
  - ヘルパー: `isCleanWater()`、`hasLegArmor()`。
  - `WashContext.Medium`: `WATER_WALK = 1`、`WATER_SWIM = 2`、`CAULDRON = 3`、`LAVA = 4`、`FIRE = 5`、`SNOW = 6`、`POWDER_SNOW = 7`。
- `WashDecision(boolean cancelled, double multiplier)`:
  - 非有限値または `<= 0.0` の倍率はキャンセル (`cancelled = true, multiplier = 0.0`) に正規化されます。
  - 正の倍率は `WashDecision.Const.MAX_MULTIPLIER` (`1000.0`) にクランプされます。
  - 定数とファクトリ: `WashDecision.Const.DEFAULT`、`WashDecision.Const.CANCEL`、`WashDecision.scale(multiplier)`。
  - フックは登録順に実行されます。最初のキャンセルで短絡終了し、倍率は乗算されます (上限 `1000.0`)。

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`:
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## 環境ルール (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — ブロック単位の静的倍率オーバーライドを登録します (`[0.0, 100.0]` にクランプ)。エントリは `blockId` ごとにスタックされ、同じ `(owner, blockId)` で再登録するとそのオーナーのエントリを置き換えます。登録・解除時にサーバーのブロックキャッシュを即座に無効化します。
- `registerGroundRule(Object owner, String id, GroundRule rule)` — キャッシュを汚染せずに静的キャッシュ参照の**後**で評価される動的地面ルールを登録します。各ルールは更新された `baseFactor` と `ModifierContext.baseGroundFactor()` を伴って順に連鎖実行されます。非有限の戻り値は直前の係数を保持し、有限値は `[0.0, 100.0]` にクランプされます。
- `registerWaterRule(Object owner, String id, WaterRule rule)` — ブロック単位の水分類ルールを登録します。登録順に評価され、最後に返された `DEFAULT` 以外の判定が採用されます。`null` を返すと直前の判定を維持します。

### `WaterContext` & `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`。
- `WaterDecision(int mode, int waterColor)`:
  - `WaterDecision.Mode`: `DEFAULT = 0`、`CLEAN = 1`、`DIRTY = 2`。
  - ヘルパーと既定値: `WaterDecision.Const.DEFAULT`、`WaterDecision.clean()`、`WaterDecision.dirty(int rgb)`。
  - `rgb` は `0xffffff` でマスクされます。

## 最小例 (Mod サーバー)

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
