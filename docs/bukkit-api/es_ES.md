# API de plugin DirtyShoe para Bukkit / Spigot / Paper

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <b>Español</b> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

Versión de la API: `1` (`DirtyShoeApi.Const.API_VERSION`).

El plugin `DirtyShoe-Bukkit` expone el servicio compartido completo `DirtyShoeApi` a través de `ServicesManager` de Bukkit, además de cuatro eventos nativos de Bukkit en `io.github.bingkkni.dirtyshoe.bukkit.event`.

Para la referencia completa de `DirtyShoeApi`, `SoilActions`, `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`, las instantáneas y los códigos de estado, consulta [public-api/es_ES.md](../public-api/es_ES.md).

## Configuración de dependencias

En el `plugin.yml` de tu plugin, declara `DirtyShoe` como dependencia (o dependencia opcional):

```yaml
softdepend: [DirtyShoe]
```

## Acceso a `DirtyShoeApi`

`DirtyShoePlugin` registra `DirtyShoeApi.class` en `onEnable()` con prioridad `ServicePriority.Normal` y lo anula automáticamente en `onDisable()`.

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### Limpieza automática por propietario

Pasa siempre tu instancia de `Plugin` como parámetro `owner` al registrar modificadores, hooks, listeners o reglas de entorno. `DirtyShoePlugin` escucha `PluginDisableEvent` con prioridad `EventPriority.MONITOR` y llama automáticamente a `api.unregisterOwner(event.getPlugin())`.

### Hilos y claves de mundo

- **Solo hilo principal**: todas las llamadas a `DirtyShoeApi` y los callbacks de eventos se ejecutan en el hilo principal de Bukkit (`Bukkit.isPrimaryThread()`). Las llamadas a la API fuera de este hilo lanzan `IllegalStateException`.
- **`dimensionKey` frente a `worldKey`**:
  - `dimensionKey` es una clave semántica estable derivada de `World#getKey()` (o que recurre a `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end` según `World.Environment`).
  - `worldKey` es `world.getUID().toString()`, lo que separa de forma única varios mundos que comparten el mismo entorno (por ejemplo, `world` y `world_event`).

## Eventos nativos de Bukkit

Paquete: `io.github.bingkkni.dirtyshoe.bukkit.event`

Todos los eventos se disparan en el hilo principal de Bukkit y solo se construyen y despachan cuando hay al menos un listener registrado.

### `DirtyShoeWashEvent` (cancelable)

Se dispara justo antes de que un jugador sea limpiado por un medio de lavado válido (después de cualquier `WashHook` registrado mediante `DirtyShoeEvents#beforeWash`).

| Método | Retorno | Descripción |
| --- | --- | --- |
| `getPlayer()` | `Player` | Jugador que entra en contacto con el medio de lavado. |
| `getContext()` | `WashContext` | Contexto de solo lectura con el medio, la armadura y la fracción base (consulta [public-api/es_ES.md](../public-api/es_ES.md)). |
| `getMultiplier()` | `double` | Multiplicador de velocidad de lavado (por defecto `1.0`). |
| `setMultiplier(double)` | `void` | Ajusta la velocidad de lavado. Los valores no finitos o `<= 0.0` se tratan como cancelación del lavado. Limitado a un máximo de `1000.0`. |
| `isCancelled()` | `boolean` | Indica si este paso de lavado está cancelado. |
| `setCancelled(boolean)` | `void` | Cancela o restaura este paso de lavado. |

### `DirtyShoeStateChangeEvent`

Se dispara cuando el estado autoritativo de suciedad o clima de un jugador cambia de forma sustantiva (la simple reducción de ticks de cuenta regresiva no lo activa).

| Método | Retorno | Descripción |
| --- | --- | --- |
| `getPlayer()` | `Player` | Jugador de Bukkit afectado. |
| `getChange()` | `StateChange` | Instantánea inmutable `previous`, instantánea `current` y código `cause` (`StateChange.Cause`). |

### `DirtyShoePlayerReadyEvent`

Se dispara una vez que los datos de suciedad de un jugador terminan de cargarse y quedan listos para consultas y modificaciones.

| Método | Retorno | Descripción |
| --- | --- | --- |
| `getPlayer()` | `Player` | Jugador de Bukkit listo. |
| `getSnapshot()` | `PlayerSnapshot` | Instantánea autoritativa del estado inicial. |

### `DirtyShoePlayerUnloadEvent`

Se dispara después de que una sesión de jugador lista se descargue (por ejemplo, al desconectarse o al detener el plugin).

| Método | Retorno | Descripción |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | UUID del jugador descargado. |
| `getPlayer()` | `Player` | Instancia del jugador de Bukkit si aún puede resolverse, o `null` si ya está desconectado. |

## Ejemplo de integración de plugin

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
