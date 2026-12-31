# DirtyShoe Bukkit / Spigot / Paper 플러그인 API

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <b>한국어</b>
</p>

API 버전: `1` (`DirtyShoeApi.Const.API_VERSION`).

`DirtyShoe-Bukkit` 플러그인은 Bukkit의 `ServicesManager`를 통해 전체 공용 `DirtyShoeApi` 서비스를 제공하며, `io.github.bingkkni.dirtyshoe.bukkit.event` 패키지에 네 가지 네이티브 Bukkit 이벤트를 제공합니다.

`DirtyShoeApi`, `SoilActions`, `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`, 스냅샷 및 상태 코드의 전체 레퍼런스는 [public-api/ko_KR.md](../public-api/ko_KR.md)를 참조하세요.

## 의존성 설정

플러그인의 `plugin.yml`에 `DirtyShoe`를 의존성(또는 선택적 의존성)으로 선언하세요:

```yaml
softdepend: [DirtyShoe]
```

## `DirtyShoeApi` 접근

`DirtyShoePlugin`은 `onEnable()`에서 `ServicePriority.Normal` 우선순위로 `DirtyShoeApi.class`를 등록하고, `onDisable()`에서 자동으로 등록을 해제합니다.

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### 소유자 자동 정리

수정자, 훅, 리스너 또는 환경 규칙을 등록할 때는 항상 `Plugin` 인스턴스를 `owner` 매개변수로 전달하세요. `DirtyShoePlugin`은 `EventPriority.MONITOR`에서 `PluginDisableEvent`를 수신하여 자동으로 `api.unregisterOwner(event.getPlugin())`을 호출합니다.

### 스레드 및 월드 키

- **메인 스레드 전용**: 모든 `DirtyShoeApi` 호출과 이벤트 콜백은 Bukkit 메인 스레드(`Bukkit.isPrimaryThread()`)에서 실행됩니다. 다른 스레드에서 API를 호출하면 `IllegalStateException`이 발생합니다.
- **`dimensionKey` vs `worldKey`**:
  - `dimensionKey`는 `World#getKey()`에서 파생된 안정적인 의미론적 키입니다(`World.Environment`에 따라 `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end`로 폴백).
  - `worldKey`는 `world.getUID().toString()`으로, 같은 환경을 공유하는 여러 월드(예: `world`와 `world_event`)를 고유하게 구분합니다.

## 네이티브 Bukkit 이벤트

패키지: `io.github.bingkkni.dirtyshoe.bukkit.event`

모든 이벤트는 Bukkit 메인 스레드에서 발생하며, 리스너가 하나 이상 등록된 경우에만 생성 및 디스패치됩니다.

### `DirtyShoeWashEvent` (취소 가능)

플레이어가 유효한 세척 매체로 씻기기 직전에 발생합니다(`DirtyShoeEvents#beforeWash`로 등록된 모든 `WashHook` 이후).

| 메서드 | 반환값 | 설명 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 세척 매체와 접촉한 플레이어. |
| `getContext()` | `WashContext` | 읽기 전용 매체, 갑옷 및 기본 비율 컨텍스트([public-api/ko_KR.md](../public-api/ko_KR.md) 참조). |
| `getMultiplier()` | `double` | 세척 속도 배율(기본값 `1.0`). |
| `setMultiplier(double)` | `void` | 세척 속도를 조정합니다. 유한하지 않거나 `<= 0.0`인 값은 세척 취소로 처리됩니다. 최대 `1000.0`으로 제한됩니다. |
| `isCancelled()` | `boolean` | 이번 세척 단계가 취소되었는지 여부. |
| `setCancelled(boolean)` | `void` | 이번 세척 단계를 취소하거나 복원합니다. |

### `DirtyShoeStateChangeEvent`

플레이어의 권한 있는 오염 또는 기후 상태가 실질적으로 변경될 때 발생합니다(단순한 카운트다운 틱 감소만으로는 발생하지 않습니다).

| 메서드 | 반환값 | 설명 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 영향을 받은 Bukkit 플레이어. |
| `getChange()` | `StateChange` | 불변의 `previous` 스냅샷, `current` 스냅샷 및 `cause` 코드(`StateChange.Cause`). |

### `DirtyShoePlayerReadyEvent`

플레이어의 오염 데이터 로딩이 완료되어 조회 및 변경이 가능해지면 발생합니다.

| 메서드 | 반환값 | 설명 |
| --- | --- | --- |
| `getPlayer()` | `Player` | 준비된 Bukkit 플레이어. |
| `getSnapshot()` | `PlayerSnapshot` | 권한 있는 초기 상태 스냅샷. |

### `DirtyShoePlayerUnloadEvent`

준비된 플레이어 세션이 언로드된 후 발생합니다(예: 접속 종료 또는 플러그인 종료 시).

| 메서드 | 반환값 | 설명 |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | 언로드된 플레이어의 UUID. |
| `getPlayer()` | `Player` | 아직 참조 가능한 경우 Bukkit 플레이어 인스턴스, 이미 오프라인이면 `null`. |

## 플러그인 연동 예제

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
