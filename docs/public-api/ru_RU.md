# Публичный серверный API DirtyShoe

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <b>Русский</b> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

Версия API: `1` (`DirtyShoeApi.Const.API_VERSION`).

Этот документ описывает общий серверно-авторитетный API DirtyShoe (`io.github.bingkkni.dirtyshoe.api.*`), доступный на всех современных модовых серверах (**Fabric**, **NeoForge** и **Forge**), а также в плагине **Bukkit / Spigot / Paper**. Описание специфичного для Bukkit получения сервиса, автоматической очистки плагина и нативных событий Bukkit см. в [bukkit-api/ru_RU.md](../bukkit-api/ru_RU.md).

## Основные контракты

- **Только главный поток сервера**: все методы `DirtyShoeApi`, `DirtyShoeApiProvider`, его реестров и `Registration#close()` (когда дескриптор активен) должны вызываться в главном потоке сервера. Вызов из другого потока выбрасывает `IllegalStateException`.
- **Жизненный цикл на основе владельца**: каждая регистрация принимает ненулевой объект `owner`, сопоставляемый по равенству ссылок (`==`). Всегда сохраняйте дескрипторы `Registration` или вызывайте `api.unregisterOwner(owner)` при выключении/перезагрузке. (На Bukkit / Paper передача экземпляра `Plugin` включает автоматическую очистку при `PluginDisableEvent`.)
- **Идемпотентные дескрипторы**: `Registration` реализует `AutoCloseable`. Повторный вызов `close()` — или вызов на уже заменённом/неактивном дескрипторе — является безопасной пустой операцией и никогда не удаляет более новую регистрацию.
- **Рукопожатие клиента не требуется**: `state(playerId)` и `actions()` работают для любого загруженного, доступного для записи и находящегося в сети реального игрока, включая ванильных клиентов без модов.
- **Защита от повторного входа (reentrancy)**: вызов любого изменяющего метода `SoilActions` из перехватчика до расчёта физики (`ModifierProvider`, `GroundRule`, `WaterRule` или `WashHook`) возвращает `ActionResult.Status.REENTRANT` без изменения состояния.
- **Изоляция исключений**: непроверяемые исключения, выброшенные зарегистрированными колбэками или слушателями, перехватываются и записываются в журнал; они не прерывают симуляцию игрока и не нарушают работу других интеграций.
- **Ограничение глубины вложенных событий**: вложенные пост-события (`onStateChanged`, `onPlayerReady`, `onPlayerUnload`) ограничены глубиной `4`. События изменения состояния ставятся в очередь и доставляются в порядке FIFO, поэтому слушатели никогда не видят ревизии в обратном порядке.
- **Нулевые накладные расходы в простое**: базовые снимки для сравнения не строятся, пока не зарегистрирован хотя бы один слушатель изменения состояния; правила воды не запрашиваются для каждого блока, пока не зарегистрировано хотя бы одно `WaterRule`.
- **Закрытое состояние**: после остановки сервера `api.isOpen()` возвращает `false`, новые регистрации возвращают неактивный дескриптор (`isActive() == false`), запросы возвращают `StateResult.Status.CLOSED`, а операции изменения — `ActionResult.Status.CLOSED`.

## Получение API

### Модовые серверы (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `DirtyShoeApiProvider.get(MinecraftServer server)` возвращает `null`, если `server` равен `null`, DirtyShoe ещё не инициализирован или сервер остановлен.
- Выбрасывает `IllegalStateException`, если вызван вне `server.isSameThread()`.

### Серверы Bukkit / Spigot / Paper

Получите `DirtyShoeApi` через `ServicesManager` в Bukkit. См. [bukkit-api/ru_RU.md](../bukkit-api/ru_RU.md).

## Интерфейс точки входа: `DirtyShoeApi`

Пакет: `io.github.bingkkni.dirtyshoe.api`

| Метод | Возвращаемое значение | Описание |
| --- | --- | --- |
| `apiVersion()` | `int` | Возвращает `DirtyShoeApi.Const.API_VERSION` (`1`). |
| `isOpen()` | `boolean` | Возвращает `true`, пока связанный экземпляр сервера активен. |
| `state(UUID playerId)` | `StateResult` | Запрашивает неизменяемый авторитетный снимок для игрока в сети. |
| `actions()` | `SoilActions` | Операции управления грязью, бронёй, цветными пятнами и ручным климатом. |
| `modifiers()` | `ModifierRegistry` | Потиковые модификаторы без состояния и модификаторы уровня сессии. |
| `events()` | `DirtyShoeEvents` | Перехватчики до смывания и слушатели жизненного цикла/изменения состояния. |
| `environment()` | `EnvironmentRegistry` | Статические переопределения коэффициентов поверхности, динамические правила поверхности и правила классификации воды. |
| `unregisterOwner(Object owner)` | `int` | Удаляет все регистрации, принадлежащие `owner` (по `==`), и возвращает количество удалённых записей. |

## Запросы состояния (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- Вспомогательный метод: `isReady()` возвращает `status == Status.READY && snapshot != null`.
- `StateResult.Status`:
  - `READY = 0` — снимок действителен и актуален.
  - `LOADING = 1` — сессия игрока всё ещё загружается асинхронно.
  - `OFFLINE = 2` — игрок не в сети, не является реальным игроком или `playerId == null`.
  - `FROZEN = 3` — сессия потеряла аренду хранилища и заморожена.
  - `DEAD = 4` — игрок мёртв и ожидает возрождения.
  - `CLOSED = 5` — серверный экземпляр API закрыт.

### `PlayerSnapshot`

| Поле | Тип | Описание |
| --- | --- | --- |
| `playerId` | `UUID` | UUID игрока. |
| `revision` | `long` | Монотонно возрастающий счётчик ревизий сессии. |
| `gameTick` | `long` | Счётчик тиков серверной симуляции. |
| `dimensionKey` | `String` | Семантический ID измерения (например, `minecraft:overworld`). |
| `worldKey` | `String` | Идентификатор мира (совпадает с ID измерения на модовых серверах; UUID мира на Bukkit). |
| `authenticated` | `boolean` | `true`, если клиент завершил совместимое рукопожатие протокола. |
| `armorCheck` | `boolean` | Действующий флаг защиты бронёй от загрязнения для этого игрока. |
| `hasBoots` / `hasLeggings` | `boolean` | Надеты ли ботинки / поножи. |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | Загружены ли и доступны ли для записи слои надетой брони. |
| `inner` / `outer` | `LayerSnapshot` | Статистика внутреннего и внешнего слоёв скина. |
| `boots` / `leggings` | `LayerSnapshot` | Статистика слоёв брони (может быть `null`, если броня отсутствует или недоступна). |
| `exposedCoverage` | `double` | Покрытие открытых в данный момент пикселей ног (`0.0`–`1.0`). |
| `exposedConcentration` | `double` | Средняя концентрация загрязнённых открытых пикселей (`0.0`–`1.0`). |
| `bodyCoverage` | `double` | Общее покрытие поверхности ног (`0.0`–`1.0`). |
| `groundFactor` | `double` | Эффективный коэффициент поверхности на последнем шаге симуляции. |
| `currentMultiplier` | `double` | Итоговый множитель накопления пыли на последнем шаге. |
| `climate` | `ClimateSnapshot` | Текущее автоматическое, ручное, ограниченное областью и эффективное климатическое состояние. |

### `LayerSnapshot`

`validPixels` (`int`), `dirtyPixels` (`int`), `coverage` (`double`), `concentration` (`double`), `totalDepth` (`double`), `looseDepth` (`double`), `averageTint` (`int`, RGB или `-1`, если слой чист).

### `ClimateSnapshot`

`automaticWet` (`double`), `automaticDry` (`double`), `manualWetLevel` (`int`), `manualWetRemaining` (`double`), `manualDryLevel` (`int`), `manualDryRemaining` (`double`), `scopedWet` (`double`), `scopedDry` (`double`), `effectiveWet` (`double`), `effectiveDry` (`double`), `effectiveWetLevel` (`int`), `effectiveDryLevel` (`int`), `moist` (`boolean`).

## Действия (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- Вспомогательный метод: `isSuccess()` возвращает `status == Status.APPLIED || status == Status.UNCHANGED`.
- `ActionResult.Status`:
  - `APPLIED = 0` — изменение применено.
  - `UNCHANGED = 1` — корректный вызов, но состояние уже соответствовало запросу (идемпотентно).
  - `INVALID_ARGUMENT = 2` — параметр равен `null` или выходит за допустимый диапазон.
  - `NO_STAIN = 3` — у цели нет существующего пятна для изменения (например, вызов `setConcentration` для чистого игрока).
  - `LOADING = 4` — данные игрока всё ещё загружаются асинхронно.
  - `OFFLINE = 5` — игрок не в сети или не является реальным игроком.
  - `FROZEN = 6` — сессия потеряла аренду хранилища и заморожена.
  - `DEAD = 7` — игрок мёртв.
  - `ARMOR_UNAVAILABLE = 8` — целевой слой брони загружается или недоступен.
  - `REENTRANT = 9` — вызов выполнен внутри перехватчика до расчёта физики.
  - `CLOSED = 10` — серверный экземпляр API закрыт.

### `SoilActions`

| Метод | Описание |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | Устанавливает эффективное покрытие слоя (`ratio` в `[0.0, 1.0]`). |
| `setConcentration(UUID playerId, double ratio)` | Изменяет среднюю концентрацию существующих пятен (`ratio` в `[0.0, 1.0]`). Возвращает `NO_STAIN`, если чисто. |
| `clearSkin(UUID playerId)` | Очищает пятна на внутреннем/внешнем слоях скина и ожидающие бюджеты пыли/пятен. |
| `clearArmor(UUID playerId)` | Очищает грязь на надетых ботинках и поножах. |
| `clearSlot(UUID playerId, int slotKind)` | Очищает один слот брони (`SlotKind.BOOTS = 0`, `SlotKind.LEGGINGS = 1`). |
| `clearAll(UUID playerId)` | Очищает и скин, и доступную надетую броню. |
| `applyStain(UUID playerId, StainSpec spec)` | Наносит серверно-авторитетные цветные пятна с учётом веса контакта ног с землёй. Изолировано от клиентских пятен крови. |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Задаёт ручной эффект намокания (`level` в `0..255`; `seconds == 0` очищает эффект). |
| `clearWetEffect(UUID playerId)` | Снимает ручной эффект намокания. |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Задаёт ручной эффект высыхания (`level` в `0..255`; `seconds == 0` очищает эффект). |
| `clearDryEffect(UUID playerId)` | Снимает ручной эффект высыхания. |
| `setArmorOverride(UUID playerId, int override)` | Задаёт режим загрязнения брони для игрока: `ArmorOverride.FOLLOW = 0`, `ENABLE = 1`, `DISABLE = 2`. |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

Каноническая нормализация, выполняемая конструктором record:
- `rgb` маскируется с `StainSpec.Const.RGB_MASK` (`0xffffff`).
- `hits` ограничивается диапазоном `[0, 4096]` (`StainSpec.Const.MAX_HITS`).
- `maxHeight` ограничивается диапазоном `[0.0, 12.0]` (`StainSpec.Const.MAX_HEIGHT`; неконечные значения заменяются на `12.0`).
- `targetMask` использует битовые флаги из `StainSpec.TargetMask`:
  - `EXPOSED = 0` — попадает на самый внешний видимый пиксель (возвращает `ARMOR_UNAVAILABLE`, если включён `armorCheck` и любой надетый слот загружается/недоступен).
  - `SKIN = 1` — видимый в данный момент слой скина.
  - `BOOTS = 2` — слой надетых ботинок.
  - `LEGGINGS = 4` — слой надетых поножей.
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`.
  - Неизвестные биты маски сводятся к `EXPOSED`.
- `floating`: `true` наносит рыхлую пыль, которую можно стряхнуть при приземлении в сухих условиях; `false` наносит прочно закрепившееся пятно.

## Модификаторы (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — регистрирует потиковый провайдер без состояния. Повторная регистрация той же пары `(owner, id)` заменяет предыдущую запись.
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — прикрепляет непостоянный модификатор к текущей активной сессии игрока. Автоматически становится недействительным при выходе, смерти, замене сессии или остановке сервера. Возвращает неактивный дескриптор, если игрок сейчас не готов или недоступен для записи.

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`. Возврат `null` трактуется как отсутствие модификации.

### `ModifierContext`

`playerId`, `dimensionKey`, `worldKey`, `x`, `y`, `z`, `onGround`, `sprinting`, `swimming`, `crouching`, `inWater`, `hasBoots`, `hasLeggings`, `baseGroundFactor`.

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`: конечное значение, ограничивается `[0.0, 100.0]` (неконечное заменяется на `1.0`).
- `dirtyWaterStain`: конечное значение, ограничивается `[0.0, 1000.0]` (неконечное заменяется на `1.0`).
- `scopedWet`: конечное значение, ограничивается `[0.0, 63.75]` (`255 * 0.25`; неконечное заменяется на `0.0`).
- `scopedDry`: конечное значение, ограничивается `[0.0, 1.0]` (неконечное заменяется на `0.0`).
- Семантика объединения: `walkDirt` и `dirtyWaterStain` перемножаются между всеми активными провайдерами и сессионными модификаторами (произведение ограничивается верхней границей); для `scopedWet` и `scopedDry` выбирается максимум.
- Фабричные методы: `ModifierSet.dirtRate(multiplier)`, `ModifierSet.walkDirt(multiplier)`, `ModifierSet.wetBonus(wet)`, `ModifierSet.wetLevel(level)`, `ModifierSet.dryBonus(dry)`, `ModifierSet.dryLevel(level)` и `ModifierSet.Const.NONE`.

## События и перехватчики смывания (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — перехватчик перехвата/масштабирования перед смыванием.
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — срабатывает при существенном изменении авторитетного состояния или ручного эффекта (чистое уменьшение таймера по тикам игнорируется).
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — срабатывает после завершения загрузки данных о загрязнении игрока.
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — срабатывает после выгрузки готовой сессии игрока.

### `WashHook`, `WashContext` и `WashDecision`

- `WashHook#decide(WashContext context)` вызывается только тогда, когда игрок действительно контактирует с допустимой моющей средой. Возврат `null` оставляет множитель без изменений.
- Поля `WashContext`: `playerId`, `dimensionKey`, `worldKey`, `medium`, `hasBoots`, `hasLeggings`, `armorCheck`, `swimming`, `baseFraction`.
  - Вспомогательные методы: `isCleanWater()`, `hasLegArmor()`.
  - `WashContext.Medium`: `WATER_WALK = 1`, `WATER_SWIM = 2`, `CAULDRON = 3`, `LAVA = 4`, `FIRE = 5`, `SNOW = 6`, `POWDER_SNOW = 7`.
- `WashDecision(boolean cancelled, double multiplier)`:
  - Неконечные или `<= 0.0` множители нормализуются в отмену (`cancelled = true, multiplier = 0.0`).
  - Положительные множители ограничиваются `WashDecision.Const.MAX_MULTIPLIER` (`1000.0`).
  - Константы и фабрика: `WashDecision.Const.DEFAULT`, `WashDecision.Const.CANCEL`, `WashDecision.scale(multiplier)`.
  - Перехватчики выполняются в порядке регистрации; первая отмена прерывает цепочку, а множители перемножаются (с ограничением `1000.0`).

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`:
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## Правила окружения (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — регистрирует статическое переопределение множителя для блока (ограничивается `[0.0, 100.0]`). Записи складываются в стек по `blockId`; повторная регистрация с той же парой `(owner, blockId)` заменяет запись этого владельца. При регистрации и снятии немедленно сбрасывает серверный кэш блоков.
- `registerGroundRule(Object owner, String id, GroundRule rule)` — регистрирует динамическое правило поверхности, вычисляемое **после** обращения к статическому кэшу без его загрязнения. Правила применяются цепочкой с обновлёнными `baseFactor` и `ModifierContext.baseGroundFactor()`. Неконечные возвращаемые значения сохраняют предыдущий коэффициент; конечные ограничиваются `[0.0, 100.0]`.
- `registerWaterRule(Object owner, String id, WaterRule rule)` — регистрирует поблочное правило классификации воды. Вычисляется в порядке регистрации; побеждает последнее решение, отличное от `DEFAULT`. Возврат `null` сохраняет предыдущее решение.

### `WaterContext` и `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`.
- `WaterDecision(int mode, int waterColor)`:
  - `WaterDecision.Mode`: `DEFAULT = 0`, `CLEAN = 1`, `DIRTY = 2`.
  - Вспомогательные методы и значения по умолчанию: `WaterDecision.Const.DEFAULT`, `WaterDecision.clean()`, `WaterDecision.dirty(int rgb)`.
  - `rgb` маскируется с `0xffffff`.

## Минимальный пример (модовый сервер)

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
