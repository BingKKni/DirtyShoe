# DirtyShoe Bukkit / Spigot / Paper プラグイン API

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <b>日本語</b> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API バージョン：`1`（`DirtyShoeApi.Const.API_VERSION`）。

`DirtyShoe-Bukkit` プラグインは、Bukkit の `ServicesManager` を通じて完全な共通 `DirtyShoeApi` サービスを公開し、`io.github.bingkkni.dirtyshoe.bukkit.event` パッケージ内に 4 つのネイティブ Bukkit イベントを提供します。

`DirtyShoeApi`、`SoilActions`、`StainSpec`、`ModifierRegistry`、`DirtyShoeEvents`、`EnvironmentRegistry`、スナップショット、およびステータスコードの完全なリファレンスについては、[public-api/ja_JP.md](../public-api/ja_JP.md) を参照してください。

## 依存関係の設定

プラグインの `plugin.yml` で、`DirtyShoe` を依存関係（またはソフト依存関係）として宣言してください：

```yaml
softdepend: [DirtyShoe]
```

## `DirtyShoeApi` へのアクセス

`DirtyShoePlugin` は `onEnable()` で `DirtyShoeApi.class` を `ServicePriority.Normal` で登録し、`onDisable()` で自動的に登録を解除します。

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### 所有者の自動クリーンアップ

修飾子、フック、リスナー、または環境ルールを登録する際は、必ず自身の `Plugin` インスタンスを `owner` パラメータとして渡してください。`DirtyShoePlugin` は `EventPriority.MONITOR` で `PluginDisableEvent` を監視し、自動的に `api.unregisterOwner(event.getPlugin())` を呼び出します。

### スレッド要件とワールドキー

- **メインスレッド専用**：すべての `DirtyShoeApi` 呼び出しとイベントコールバックは Bukkit のメインスレッド（`Bukkit.isPrimaryThread()`）で実行されます。別スレッドからの API 呼び出しは `IllegalStateException` をスローします。
- **`dimensionKey` と `worldKey`**：
  - `dimensionKey` は `World#getKey()`（または `World.Environment` に基づく `minecraft:overworld`、`minecraft:the_nether`、`minecraft:the_end` へのフォールバック）から生成される安定したセマンティックキーです。
  - `worldKey` は `world.getUID().toString()` であり、同じ環境を共有する複数のワールド（例：`world` と `world_event`）を一意に区別します。

## ネイティブ Bukkit イベント

パッケージ：`io.github.bingkkni.dirtyshoe.bukkit.event`

すべてのイベントは Bukkit のメインスレッドで発火し、1 つ以上のリスナーが登録されている場合のみ構築・ディスパッチされます。

### `DirtyShoeWashEvent`（キャンセル可能）

有効な洗浄媒体によってプレイヤーが洗浄される直前に発火します（`DirtyShoeEvents#beforeWash` で登録されたすべての `WashHook` の後）。

| メソッド | 戻り値 | 説明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 洗浄媒体に接触しているプレイヤー。 |
| `getContext()` | `WashContext` | 媒体・防具・基本割合の読み取り専用コンテキスト（[public-api/ja_JP.md](../public-api/ja_JP.md) を参照）。 |
| `getMultiplier()` | `double` | 洗浄速度の倍率（デフォルトは `1.0`）。 |
| `setMultiplier(double)` | `void` | 洗浄速度を調整します。非有限値または `<= 0.0` の値は洗浄のキャンセルとして扱われます。上限は `1000.0` にクランプされます。 |
| `isCancelled()` | `boolean` | この洗浄処理がキャンセルされているかどうか。 |
| `setCancelled(boolean)` | `void` | この洗浄処理をキャンセルまたは復元します。 |

### `DirtyShoeStateChangeEvent`

プレイヤーの権威ある汚れ状態または気候状態に実質的な変化があったときに発火します（カウントダウンの tick 減少のみでは発火しません）。

| メソッド | 戻り値 | 説明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 影響を受ける Bukkit プレイヤー。 |
| `getChange()` | `StateChange` | 不変の `previous` スナップショット、`current` スナップショット、および `cause` コード（`StateChange.Cause`）。 |

### `DirtyShoePlayerReadyEvent`

プレイヤーの汚れデータの読み込みが完了し、クエリと変更が可能になったときに発火します。

| メソッド | 戻り値 | 説明 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 準備が完了した Bukkit プレイヤー。 |
| `getSnapshot()` | `PlayerSnapshot` | 権威ある初期状態のスナップショット。 |

### `DirtyShoePlayerUnloadEvent`

準備済みのプレイヤーセッションがアンロードされた後に発火します（例：退出時やプラグイン停止時）。

| メソッド | 戻り値 | 説明 |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | アンロードされたプレイヤーの UUID。 |
| `getPlayer()` | `Player` | まだ参照可能な場合は Bukkit プレイヤーインスタンス、すでにオフラインの場合は `null`。 |

## プラグイン統合例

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
