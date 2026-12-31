# API плагина DirtyShoe для Bukkit / Spigot / Paper

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <b>Русский</b> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

Версия API: `1` (`DirtyShoeApi.Const.API_VERSION`).

Плагин `DirtyShoe-Bukkit` предоставляет полный общий сервис `DirtyShoeApi` через `ServicesManager` в Bukkit, а также четыре нативных события Bukkit в пакете `io.github.bingkkni.dirtyshoe.bukkit.event`.

Полное описание `DirtyShoeApi`, `SoilActions`, `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`, снимков состояния и кодов статусов приведено в [public-api/ru_RU.md](../public-api/ru_RU.md).

## Настройка зависимости

В файле `plugin.yml` вашего плагина укажите `DirtyShoe` как зависимость (или мягкую зависимость):

```yaml
softdepend: [DirtyShoe]
```

## Получение `DirtyShoeApi`

`DirtyShoePlugin` регистрирует `DirtyShoeApi.class` в `onEnable()` с приоритетом `ServicePriority.Normal` и автоматически снимает регистрацию в `onDisable()`.

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### Автоматическая очистка по владельцу

При регистрации модификаторов, хуков, слушателей или правил окружения всегда передавайте экземпляр вашего `Plugin` в параметр `owner`. `DirtyShoePlugin` прослушивает `PluginDisableEvent` с приоритетом `EventPriority.MONITOR` и автоматически вызывает `api.unregisterOwner(event.getPlugin())`.

### Потоки и ключи миров

- **Только главный поток**: все вызовы `DirtyShoeApi` и обработчики событий выполняются в главном потоке Bukkit (`Bukkit.isPrimaryThread()`). Вызовы API из других потоков выбрасывают `IllegalStateException`.
- **`dimensionKey` и `worldKey`**:
  - `dimensionKey` — стабильный семантический ключ, формируемый из `World#getKey()` (либо с откатом к `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end` на основе `World.Environment`).
  - `worldKey` — значение `world.getUID().toString()`, однозначно разделяющее несколько миров с одинаковым типом среды (например, `world` и `world_event`).

## Нативные события Bukkit

Пакет: `io.github.bingkkni.dirtyshoe.bukkit.event`

Все события вызываются в главном потоке Bukkit и создаются/отправляются только при наличии хотя бы одного зарегистрированного слушателя.

### `DirtyShoeWashEvent` (отменяемое)

Вызывается непосредственно перед очисткой игрока подходящей моющей средой (после всех `WashHook`, зарегистрированных через `DirtyShoeEvents#beforeWash`).

| Метод | Возвращаемое значение | Описание |
| --- | --- | --- |
| `getPlayer()` | `Player` | Игрок, контактирующий с моющей средой. |
| `getContext()` | `WashContext` | Контекст только для чтения со средой, бронёй и базовой долей очистки (см. [public-api/ru_RU.md](../public-api/ru_RU.md)). |
| `getMultiplier()` | `double` | Множитель скорости отмывания (по умолчанию `1.0`). |
| `setMultiplier(double)` | `void` | Изменяет скорость отмывания. Неконечные значения или значения `<= 0.0` трактуются как отмена отмывания. Ограничивается сверху значением `1000.0`. |
| `isCancelled()` | `boolean` | Отменён ли текущий шаг отмывания. |
| `setCancelled(boolean)` | `void` | Отменяет или восстанавливает текущий шаг отмывания. |

### `DirtyShoeStateChangeEvent`

Вызывается при существенном изменении авторитетного состояния загрязнения или климата игрока (одно лишь уменьшение тиков обратного отсчёта событие не запускает).

| Метод | Возвращаемое значение | Описание |
| --- | --- | --- |
| `getPlayer()` | `Player` | Затронутый игрок Bukkit. |
| `getChange()` | `StateChange` | Неизменяемые снимок `previous`, снимок `current` и код причины `cause` (`StateChange.Cause`). |

### `DirtyShoePlayerReadyEvent`

Вызывается, когда данные загрязнения игрока завершают загрузку и становятся готовы к запросам и изменениям.

| Метод | Возвращаемое значение | Описание |
| --- | --- | --- |
| `getPlayer()` | `Player` | Готовый игрок Bukkit. |
| `getSnapshot()` | `PlayerSnapshot` | Авторитетный начальный снимок состояния. |

### `DirtyShoePlayerUnloadEvent`

Вызывается после выгрузки готовой сессии игрока (например, при выходе или отключении плагина).

| Метод | Возвращаемое значение | Описание |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | UUID выгруженного игрока. |
| `getPlayer()` | `Player` | Экземпляр игрока Bukkit, если он ещё доступен, либо `null`, когда игрок уже оффлайн. |

## Пример интеграции плагина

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
