# DirtyShoe Bukkit / Spigot / Paper Plugin-API

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <b>Deutsch</b> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API-Version: `1` (`DirtyShoeApi.Const.API_VERSION`).

Das Plugin `DirtyShoe-Bukkit` stellt den vollständigen gemeinsamen `DirtyShoeApi`-Dienst über den `ServicesManager` von Bukkit sowie vier native Bukkit-Events in `io.github.bingkkni.dirtyshoe.bukkit.event` bereit.

Die vollständige Referenz zu `DirtyShoeApi`, `SoilActions`, `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`, Snapshots und Statuscodes findest du unter [public-api/de_DE.md](../public-api/de_DE.md).

## Einrichtung der Abhängigkeit

Deklariere `DirtyShoe` in der `plugin.yml` deines Plugins als Abhängigkeit (oder optionale Abhängigkeit):

```yaml
softdepend: [DirtyShoe]
```

## Zugriff auf `DirtyShoeApi`

`DirtyShoePlugin` registriert `DirtyShoeApi.class` in `onEnable()` mit `ServicePriority.Normal` und hebt die Registrierung in `onDisable()` automatisch wieder auf.

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### Automatische Bereinigung über den Eigentümer

Übergib bei der Registrierung von Modifikatoren, Hooks, Listenern oder Umgebungsregeln immer deine `Plugin`-Instanz als `owner`-Parameter. `DirtyShoePlugin` lauscht auf `PluginDisableEvent` mit `EventPriority.MONITOR` und ruft automatisch `api.unregisterOwner(event.getPlugin())` auf.

### Threading & Weltschlüssel

- **Nur Hauptthread**: Alle `DirtyShoeApi`-Aufrufe und Event-Callbacks laufen im Bukkit-Hauptthread (`Bukkit.isPrimaryThread()`). API-Aufrufe von anderen Threads werfen eine `IllegalStateException`.
- **`dimensionKey` vs. `worldKey`**:
  - `dimensionKey` ist ein stabiler semantischer Schlüssel, abgeleitet aus `World#getKey()` (mit Fallback auf `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end` basierend auf `World.Environment`).
  - `worldKey` ist `world.getUID().toString()` und unterscheidet eindeutig mehrere Welten mit derselben Umgebung (z. B. `world` und `world_event`).

## Native Bukkit-Events

Paket: `io.github.bingkkni.dirtyshoe.bukkit.event`

Alle Events werden im Bukkit-Hauptthread ausgelöst und nur dann erstellt und versendet, wenn mindestens ein Listener registriert ist.

### `DirtyShoeWashEvent` (abbrechbar)

Wird unmittelbar vor der Reinigung eines Spielers durch ein gültiges Waschmedium ausgelöst (nach allen über `DirtyShoeEvents#beforeWash` registrierten `WashHook`-Implementierungen).

| Methode | Rückgabe | Beschreibung |
| --- | --- | --- |
| `getPlayer()` | `Player` | Spieler, der das Waschmedium berührt. |
| `getContext()` | `WashContext` | Schreibgeschützter Kontext mit Medium, Rüstung und Basisanteil (siehe [public-api/de_DE.md](../public-api/de_DE.md)). |
| `getMultiplier()` | `double` | Multiplikator für die Waschgeschwindigkeit (Standard `1.0`). |
| `setMultiplier(double)` | `void` | Passt die Waschgeschwindigkeit an. Nicht-endliche Werte oder Werte `<= 0.0` gelten als Abbruch des Waschvorgangs. Begrenzt auf maximal `1000.0`. |
| `isCancelled()` | `boolean` | Gibt an, ob dieser Waschschritt abgebrochen wurde. |
| `setCancelled(boolean)` | `void` | Bricht diesen Waschschritt ab oder stellt ihn wieder her. |

### `DirtyShoeStateChangeEvent`

Wird ausgelöst, wenn sich der maßgebliche Schmutz- oder Klimazustand eines Spielers substanziell ändert (reines Herunterzählen von Timern löst das Event nicht aus).

| Methode | Rückgabe | Beschreibung |
| --- | --- | --- |
| `getPlayer()` | `Player` | Betroffener Bukkit-Spieler. |
| `getChange()` | `StateChange` | Unveränderlicher `previous`-Snapshot, `current`-Snapshot und `cause`-Code (`StateChange.Cause`). |

### `DirtyShoePlayerReadyEvent`

Wird ausgelöst, sobald die Schmutzdaten eines Spielers fertig geladen sind und für Abfragen sowie Änderungen bereitstehen.

| Methode | Rückgabe | Beschreibung |
| --- | --- | --- |
| `getPlayer()` | `Player` | Bereiter Bukkit-Spieler. |
| `getSnapshot()` | `PlayerSnapshot` | Maßgeblicher initialer Zustands-Snapshot. |

### `DirtyShoePlayerUnloadEvent`

Wird ausgelöst, nachdem eine bereite Spielersitzung entladen wurde (z. B. beim Verlassen des Servers oder beim Deaktivieren des Plugins).

| Methode | Rückgabe | Beschreibung |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | UUID des entladenen Spielers. |
| `getPlayer()` | `Player` | Bukkit-Spielerinstanz, falls noch auflösbar, oder `null`, wenn der Spieler bereits offline ist. |

## Beispiel zur Plugin-Integration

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
