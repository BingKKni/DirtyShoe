# DirtyShoe 공개 서버 API

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <b>한국어</b>
</p>

API 버전: `1` (`DirtyShoeApi.Const.API_VERSION`).

이 문서는 모든 최신 모드 서버(**Fabric**, **NeoForge**, **Forge**)와 **Bukkit / Spigot / Paper** 플러그인에서 사용할 수 있는 공용 서버 권한 DirtyShoe API(`io.github.bingkkni.dirtyshoe.api.*`)를 설명합니다. Bukkit 전용 서비스 조회, 자동 플러그인 정리 및 네이티브 Bukkit 이벤트는 [bukkit-api/ko_KR.md](../bukkit-api/ko_KR.md)를 참조하세요.

## 핵심 규약

- **서버 메인 스레드 전용**: `DirtyShoeApi`, `DirtyShoeApiProvider`, 각 레지스트리 및 활성 상태의 `Registration#close()`의 모든 메서드는 서버 메인 스레드에서 호출해야 합니다. 다른 스레드에서 호출하면 `IllegalStateException`이 발생합니다.
- **소유자 기반 수명 주기**: 모든 등록은 `null`이 아닌 `owner` 객체를 받으며 참조 동일성(`==`)으로 일치 여부를 판별합니다. 종료/리로드 시에는 항상 `Registration` 핸들을 보관하거나 `api.unregisterOwner(owner)`를 호출하세요. (Bukkit / Paper에서는 `Plugin` 인스턴스를 전달하면 `PluginDisableEvent` 발생 시 자동 정리됩니다.)
- **멱등 핸들**: `Registration`은 `AutoCloseable`을 구현합니다. `close()`를 여러 번 호출하거나 이미 대체되었거나 비활성화된 핸들에 호출해도 안전한 무동작(no-op)으로 처리되며 새 등록을 제거하지 않습니다.
- **클라이언트 핸드셰이크 불필요**: `state(playerId)`와 `actions()`는 모드가 설치되지 않은 바닐라 클라이언트를 포함해 로드되어 있고 쓰기 가능한 온라인 실제 플레이어 모두에게 동작합니다.
- **재진입 방지**: 물리 연산 전 훅(`ModifierProvider`, `GroundRule`, `WaterRule`, 또는 `WashHook`) 내부에서 `SoilActions`의 변경 메서드를 호출하면 상태를 변경하지 않고 `ActionResult.Status.REENTRANT`를 반환합니다.
- **예외 격리**: 등록된 콜백이나 리스너가 던진 언체크 예외는 포착되어 로그에 기록되며, 해당 플레이어의 시뮬레이션이나 다른 연동을 중단시키지 않습니다.
- **이벤트 깊이 가드**: 중첩된 후처리 이벤트(`onStateChanged`, `onPlayerReady`, `onPlayerUnload`) 디스패치는 깊이 `4`로 제한됩니다. 상태 변경 이벤트는 큐에 쌓여 FIFO 순서로 전달되므로 리스너가 역순 리비전을 관측하지 않습니다.
- **유휴 시 오버헤드 제로**: 상태 변경 리스너가 하나 이상 등록되지 않으면 스냅샷 기준선을 구축하지 않으며, `WaterRule`이 하나 이상 등록되지 않으면 블록마다 물 규칙을 조회하지 않습니다.
- **종료 상태**: 서버가 중지되면 `api.isOpen()`은 `false`를 반환하고, 새 등록은 비활성 핸들(`isActive() == false`)을 반환하며, 조회는 `StateResult.Status.CLOSED`, 변경 작업은 `ActionResult.Status.CLOSED`를 반환합니다.

## API 가져오기

### 모드 서버 (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `server`가 `null`이거나, DirtyShoe가 아직 초기화되지 않았거나, 서버가 중지된 경우 `DirtyShoeApiProvider.get(MinecraftServer server)`는 `null`을 반환합니다.
- `server.isSameThread()` 외부에서 호출하면 `IllegalStateException`을 던집니다.

### Bukkit / Spigot / Paper 서버

Bukkit의 `ServicesManager`에서 `DirtyShoeApi`를 가져옵니다. [bukkit-api/ko_KR.md](../bukkit-api/ko_KR.md)를 참조하세요.

## 진입 인터페이스: `DirtyShoeApi`

패키지: `io.github.bingkkni.dirtyshoe.api`

| 메서드 | 반환 타입 | 설명 |
| --- | --- | --- |
| `apiVersion()` | `int` | `DirtyShoeApi.Const.API_VERSION`(`1`)을 반환합니다. |
| `isOpen()` | `boolean` | 연결된 서버 인스턴스가 활성 상태인 동안 `true`를 반환합니다. |
| `state(UUID playerId)` | `StateResult` | 온라인 플레이어의 불변 권한 스냅샷을 조회합니다. |
| `actions()` | `SoilActions` | 오염, 방어구, 색상 얼룩 및 수동 기후 변경 작업 진입점입니다. |
| `modifiers()` | `ModifierRegistry` | 틱당 무상태 수정자와 세션 범위 수정자 레지스트리입니다. |
| `events()` | `DirtyShoeEvents` | 세척 전 훅 및 수명 주기/상태 변경 리스너입니다. |
| `environment()` | `EnvironmentRegistry` | 정적 지면 계수 재정의, 동적 지면 규칙 및 물 분류 규칙 레지스트리입니다. |
| `unregisterOwner(Object owner)` | `int` | `owner`에 속한 모든 등록(`==` 기준)을 제거하고 제거된 개수를 반환합니다. |

## 상태 조회 (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- 헬퍼: `isReady()`는 `status == Status.READY && snapshot != null`을 반환합니다.
- `StateResult.Status`:
  - `READY = 0` — 스냅샷이 유효하고 최신 상태입니다.
  - `LOADING = 1` — 플레이어 세션이 비동기적으로 로드 중입니다.
  - `OFFLINE = 2` — 플레이어가 오프라인이거나 실제 플레이어가 아닙니다(또는 `playerId == null`).
  - `FROZEN = 3` — 세션이 저장소 리스를 잃어 동결되었습니다.
  - `DEAD = 4` — 플레이어가 사망해 리스폰을 대기 중입니다.
  - `CLOSED = 5` — 서버 API 인스턴스가 닫혔습니다.

### `PlayerSnapshot`

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `playerId` | `UUID` | 플레이어 UUID. |
| `revision` | `long` | 단조 증가하는 세션 리비전 카운터. |
| `gameTick` | `long` | 서버 시뮬레이션 틱 카운터. |
| `dimensionKey` | `String` | 의미론적 차원 ID(예: `minecraft:overworld`). |
| `worldKey` | `String` | 월드 식별자(모드 서버에서는 차원 ID와 동일, Bukkit에서는 월드 UUID). |
| `authenticated` | `boolean` | 클라이언트가 호환 프로토콜 핸드셰이크를 완료한 경우 `true`. |
| `armorCheck` | `boolean` | 해당 플레이어에 적용 중인 방어구 오염 보호 플래그. |
| `hasBoots` / `hasLeggings` | `boolean` | 부츠 / 레깅스 착용 여부. |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | 착용한 방어구 레이어가 로드되어 있고 쓰기 가능한지 여부. |
| `inner` / `outer` | `LayerSnapshot` | 스킨 내부 및 외부 레이어 통계. |
| `boots` / `leggings` | `LayerSnapshot` | nullable 방어구 레이어 통계(미착용 또는 사용 불가 시 `null`). |
| `exposedCoverage` | `double` | 현재 노출된 다리 픽셀의 피복률(`0.0`–`1.0`). |
| `exposedConcentration` | `double` | 오염된 노출 픽셀의 평균 농도(`0.0`–`1.0`). |
| `bodyCoverage` | `double` | 전체 다리 피복률(`0.0`–`1.0`). |
| `groundFactor` | `double` | 직전 시뮬레이션 단계의 유효 지면 계수. |
| `currentMultiplier` | `double` | 직전 단계의 종합 먼지 축적 배율. |
| `climate` | `ClimateSnapshot` | 현재 자동, 수동, 범위 및 유효 기후 상태. |

### `LayerSnapshot`

`validPixels` (`int`), `dirtyPixels` (`int`), `coverage` (`double`), `concentration` (`double`), `totalDepth` (`double`), `looseDepth` (`double`), `averageTint` (`int`, RGB 또는 깨끗할 때 `-1`).

### `ClimateSnapshot`

`automaticWet` (`double`), `automaticDry` (`double`), `manualWetLevel` (`int`), `manualWetRemaining` (`double`), `manualDryLevel` (`int`), `manualDryRemaining` (`double`), `scopedWet` (`double`), `scopedDry` (`double`), `effectiveWet` (`double`), `effectiveDry` (`double`), `effectiveWetLevel` (`int`), `effectiveDryLevel` (`int`), `moist` (`boolean`).

## 작업 (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- 헬퍼: `isSuccess()`는 `status == Status.APPLIED || status == Status.UNCHANGED`를 반환합니다.
- `ActionResult.Status`:
  - `APPLIED = 0` — 변경 사항이 적용되었습니다.
  - `UNCHANGED = 1` — 유효한 호출이지만 상태가 이미 요청과 일치합니다(멱등).
  - `INVALID_ARGUMENT = 2` — 매개변수가 `null`이거나 범위를 벗어났습니다.
  - `NO_STAIN = 3` — 대상에 조정할 기존 얼룩이 없습니다(예: 깨끗한 상태에서 `setConcentration` 호출).
  - `LOADING = 4` — 플레이어 데이터가 비동기적으로 로드 중입니다.
  - `OFFLINE = 5` — 플레이어가 오프라인이거나 실제 플레이어가 아닙니다.
  - `FROZEN = 6` — 세션이 저장소 리스를 잃어 동결되었습니다.
  - `DEAD = 7` — 플레이어가 사망한 상태입니다.
  - `ARMOR_UNAVAILABLE = 8` — 대상 방어구 레이어가 로드 중이거나 사용할 수 없습니다.
  - `REENTRANT = 9` — 물리 연산 전 훅 내부에서 호출되었습니다.
  - `CLOSED = 10` — 서버 API 인스턴스가 닫혔습니다.

### `SoilActions`

| 메서드 | 설명 |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | 유효 레이어 피복률을 설정합니다(`ratio` 범위 `[0.0, 1.0]`). |
| `setConcentration(UUID playerId, double ratio)` | 기존 얼룩의 평균 농도를 조정합니다(`ratio` 범위 `[0.0, 1.0]`). 깨끗하면 `NO_STAIN`을 반환합니다. |
| `clearSkin(UUID playerId)` | 스킨 내/외부 레이어 얼룩과 대기 중인 먼지/얼룩 예산을 제거합니다. |
| `clearArmor(UUID playerId)` | 현재 착용 중인 부츠와 레깅스의 오염을 제거합니다. |
| `clearSlot(UUID playerId, int slotKind)` | 방어구 슬롯 하나를 비웁니다(`SlotKind.BOOTS = 0`, `SlotKind.LEGGINGS = 1`). |
| `clearAll(UUID playerId)` | 스킨과 사용 가능한 착용 방어구를 모두 비웁니다. |
| `applyStain(UUID playerId, StainSpec spec)` | 다리와 지면 접촉 가중치를 반영한 서버 권한 색상 얼룩을 적용합니다. 클라이언트 전용 혈흔과는 격리됩니다. |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 수동 습윤 효과를 설정합니다(`level` 범위 `0..255`; `seconds == 0`이면 해제). |
| `clearWetEffect(UUID playerId)` | 수동 습윤 효과를 해제합니다. |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | 수동 건조 효과를 설정합니다(`level` 범위 `0..255`; `seconds == 0`이면 해제). |
| `clearDryEffect(UUID playerId)` | 수동 건조 효과를 해제합니다. |
| `setArmorOverride(UUID playerId, int override)` | 플레이어별 방어구 오염 모드를 설정합니다: `ArmorOverride.FOLLOW = 0`, `ENABLE = 1`, `DISABLE = 2`. |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

레코드 생성자가 적용하는 정규화 규칙:
- `rgb`는 `StainSpec.Const.RGB_MASK`(`0xffffff`)로 마스킹됩니다.
- `hits`는 `[0, 4096]`(`StainSpec.Const.MAX_HITS`) 범위로 클램프됩니다.
- `maxHeight`는 `[0.0, 12.0]`(`StainSpec.Const.MAX_HEIGHT`; 유한하지 않은 값은 기본값 `12.0`) 범위로 클램프됩니다.
- `targetMask`는 `StainSpec.TargetMask` 비트 플래그를 사용합니다:
  - `EXPOSED = 0` — 가장 바깥쪽 가시 픽셀에 적용됩니다(`armorCheck`가 활성화되어 있고 착용한 슬롯 중 하나가 로드 중/사용 불가하면 `ARMOR_UNAVAILABLE`로 거부됨).
  - `SKIN = 1` — 현재 보이는 스킨 레이어.
  - `BOOTS = 2` — 현재 착용한 부츠 레이어.
  - `LEGGINGS = 4` — 현재 착용한 레깅스 레이어.
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`.
  - 알 수 없는 마스크 비트는 `EXPOSED`로 대체됩니다.
- `floating`: `true`는 건조한 착지 시 털어낼 수 있는 뜬 먼지를 쌓고, `false`는 단단히 달라붙은 얼룩을 쌓습니다.

## 수정자 (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — 틱당 무상태 제공자를 등록합니다. 동일한 `(owner, id)`로 다시 등록하면 이전 항목을 대체합니다.
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — 플레이어의 현재 활성 세션에 비영속 수정자를 부착합니다. 로그아웃, 사망, 세션 교체 또는 서버 중지 시 자동으로 무효화됩니다. 플레이어가 현재 준비 및 쓰기 가능 상태가 아니면 비활성 핸들을 반환합니다.

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`. `null`을 반환하면 수정 없음으로 취급됩니다.

### `ModifierContext`

`playerId`, `dimensionKey`, `worldKey`, `x`, `y`, `z`, `onGround`, `sprinting`, `swimming`, `crouching`, `inWater`, `hasBoots`, `hasLeggings`, `baseGroundFactor`.

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`: 유한 값, `[0.0, 100.0]`으로 클램프(유한하지 않은 값은 기본값 `1.0`).
- `dirtyWaterStain`: 유한 값, `[0.0, 1000.0]`으로 클램프(유한하지 않은 값은 기본값 `1.0`).
- `scopedWet`: 유한 값, `[0.0, 63.75]`(`255 * 0.25`; 유한하지 않은 값은 기본값 `0.0`)으로 클램프.
- `scopedDry`: 유한 값, `[0.0, 1.0]`으로 클램프(유한하지 않은 값은 기본값 `0.0`).
- 결합 방식: `walkDirt`와 `dirtyWaterStain`은 모든 활성 제공자와 범위 수정자 간에 곱해지며(곱은 상한으로 클램프), `scopedWet`과 `scopedDry`는 최댓값을 취합니다.
- 팩토리 헬퍼: `ModifierSet.dirtRate(multiplier)`, `ModifierSet.walkDirt(multiplier)`, `ModifierSet.wetBonus(wet)`, `ModifierSet.wetLevel(level)`, `ModifierSet.dryBonus(dry)`, `ModifierSet.dryLevel(level)` 및 `ModifierSet.Const.NONE`.

## 이벤트 및 세척 훅 (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — 세척 전 가로채기/배율 조정 훅.
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — 권한 상태나 수동 효과에 실질적인 변경이 있을 때 발생합니다(단순 카운트다운 틱 감소는 무시).
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — 플레이어 오염 데이터 로드가 완료되면 발생합니다.
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — 준비 상태였던 플레이어 세션이 제거된 후 발생합니다.

### `WashHook`, `WashContext`, `WashDecision`

- `WashHook#decide(WashContext context)`는 플레이어가 유효한 세척 매체에 실제로 접촉했을 때만 평가됩니다. `null`을 반환하면 배율이 변경되지 않습니다.
- `WashContext` 필드: `playerId`, `dimensionKey`, `worldKey`, `medium`, `hasBoots`, `hasLeggings`, `armorCheck`, `swimming`, `baseFraction`.
  - 헬퍼: `isCleanWater()`, `hasLegArmor()`.
  - `WashContext.Medium`: `WATER_WALK = 1`, `WATER_SWIM = 2`, `CAULDRON = 3`, `LAVA = 4`, `FIRE = 5`, `SNOW = 6`, `POWDER_SNOW = 7`.
- `WashDecision(boolean cancelled, double multiplier)`:
  - 유한하지 않거나 `<= 0.0`인 배율은 취소(`cancelled = true, multiplier = 0.0`)로 정규화됩니다.
  - 양수 배율은 `WashDecision.Const.MAX_MULTIPLIER`(`1000.0`)로 클램프됩니다.
  - 상수 및 팩토리: `WashDecision.Const.DEFAULT`, `WashDecision.Const.CANCEL`, `WashDecision.scale(multiplier)`.
  - 훅은 등록 순서대로 실행되며 첫 번째 취소에서 단락 평가되고, 배율은 곱해집니다(상한 `1000.0`).

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`:
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## 환경 규칙 (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — 블록별 정적 배율 재정의를 등록합니다(`[0.0, 100.0]`으로 클램프). 항목은 `blockId`별로 스택되며, 동일한 `(owner, blockId)`로 다시 등록하면 해당 소유자의 항목을 대체합니다. 등록 및 해제 시 서버 블록 캐시를 즉시 무효화합니다.
- `registerGroundRule(Object owner, String id, GroundRule rule)` — 캐시를 오염시키지 않고 정적 캐시 조회 **이후**에 평가되는 동적 지면 규칙을 등록합니다. 규칙들은 갱신된 `baseFactor`와 `ModifierContext.baseGroundFactor()`를 전달하며 순차적으로 연결됩니다. 유한하지 않은 반환값은 이전 계수를 유지하고, 유한 값은 `[0.0, 100.0]`으로 클램프됩니다.
- `registerWaterRule(Object owner, String id, WaterRule rule)` — 블록별 물 분류 규칙을 등록합니다. 등록 순서대로 평가되며 `DEFAULT`가 아닌 마지막 결정이 채택됩니다. `null`을 반환하면 이전 결정을 유지합니다.

### `WaterContext` & `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`.
- `WaterDecision(int mode, int waterColor)`:
  - `WaterDecision.Mode`: `DEFAULT = 0`, `CLEAN = 1`, `DIRTY = 2`.
  - 헬퍼 및 기본값: `WaterDecision.Const.DEFAULT`, `WaterDecision.clean()`, `WaterDecision.dirty(int rgb)`.
  - `rgb`는 `0xffffff`로 마스킹됩니다.

## 최소 예제 (모드 서버)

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
