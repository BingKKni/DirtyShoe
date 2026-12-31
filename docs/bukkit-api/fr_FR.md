# API de plugin DirtyShoe pour Bukkit / Spigot / Paper

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <b>Français</b> | <a href="ko_KR.md">한국어</a>
</p>

Version de l'API : `1` (`DirtyShoeApi.Const.API_VERSION`).

Le plugin `DirtyShoe-Bukkit` expose le service partagé complet `DirtyShoeApi` via le `ServicesManager` de Bukkit, ainsi que quatre événements Bukkit natifs dans `io.github.bingkkni.dirtyshoe.bukkit.event`.

Pour la référence complète de `DirtyShoeApi`, `SoilActions`, `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`, des instantanés et des codes de statut, consultez [public-api/fr_FR.md](../public-api/fr_FR.md).

## Configuration des dépendances

Dans le fichier `plugin.yml` de votre plugin, déclarez `DirtyShoe` comme dépendance (ou dépendance optionnelle) :

```yaml
softdepend: [DirtyShoe]
```

## Accès à `DirtyShoeApi`

`DirtyShoePlugin` enregistre `DirtyShoeApi.class` dans `onEnable()` avec la priorité `ServicePriority.Normal` et le désenregistre automatiquement dans `onDisable()`.

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### Nettoyage automatique par propriétaire

Passez toujours votre instance de `Plugin` comme paramètre `owner` lors de l'enregistrement de modificateurs, de hooks, d'écouteurs ou de règles d'environnement. `DirtyShoePlugin` écoute `PluginDisableEvent` avec la priorité `EventPriority.MONITOR` et appelle automatiquement `api.unregisterOwner(event.getPlugin())`.

### Threads et clés de monde

- **Thread principal uniquement** : tous les appels à `DirtyShoeApi` et les rappels d'événements s'exécutent sur le thread principal de Bukkit (`Bukkit.isPrimaryThread()`). Les appels à l'API hors de ce thread lèvent `IllegalStateException`.
- **`dimensionKey` vs `worldKey`** :
  - `dimensionKey` est une clé sémantique stable dérivée de `World#getKey()` (ou se repliant sur `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end` selon `World.Environment`).
  - `worldKey` vaut `world.getUID().toString()`, ce qui distingue de manière unique plusieurs mondes partageant le même environnement (par exemple, `world` et `world_event`).

## Événements Bukkit natifs

Paquet : `io.github.bingkkni.dirtyshoe.bukkit.event`

Tous les événements se déclenchent sur le thread principal de Bukkit et ne sont construits et distribués que si au moins un écouteur est enregistré.

### `DirtyShoeWashEvent` (annulable)

Déclenché juste avant qu'un joueur ne soit nettoyé par un milieu de lavage valide (après tout `WashHook` enregistré via `DirtyShoeEvents#beforeWash`).

| Méthode | Retour | Description |
| --- | --- | --- |
| `getPlayer()` | `Player` | Joueur en contact avec le milieu de lavage. |
| `getContext()` | `WashContext` | Contexte en lecture seule contenant le milieu, l'armure et la fraction de base (voir [public-api/fr_FR.md](../public-api/fr_FR.md)). |
| `getMultiplier()` | `double` | Multiplicateur de vitesse de lavage (`1.0` par défaut). |
| `setMultiplier(double)` | `void` | Ajuste la vitesse de lavage. Les valeurs non finies ou `<= 0.0` sont traitées comme une annulation du lavage. Plafonné à `1000.0`. |
| `isCancelled()` | `boolean` | Indique si cette étape de lavage est annulée. |
| `setCancelled(boolean)` | `void` | Annule ou rétablit cette étape de lavage. |

### `DirtyShoeStateChangeEvent`

Déclenché lorsque l'état autoritaire de saleté ou climatique d'un joueur change de façon substantielle (la simple décrémentation des ticks de compte à rebours ne le déclenche pas).

| Méthode | Retour | Description |
| --- | --- | --- |
| `getPlayer()` | `Player` | Joueur Bukkit concerné. |
| `getChange()` | `StateChange` | Instantané immuable `previous`, instantané `current` et code `cause` (`StateChange.Cause`). |

### `DirtyShoePlayerReadyEvent`

Déclenché dès que les données de saleté d'un joueur ont fini de charger et sont prêtes pour les requêtes et modifications.

| Méthode | Retour | Description |
| --- | --- | --- |
| `getPlayer()` | `Player` | Joueur Bukkit prêt. |
| `getSnapshot()` | `PlayerSnapshot` | Instantané autoritaire de l'état initial. |

### `DirtyShoePlayerUnloadEvent`

Déclenché après le déchargement d'une session joueur prête (par exemple, lors d'une déconnexion ou de l'arrêt du plugin).

| Méthode | Retour | Description |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | UUID du joueur déchargé. |
| `getPlayer()` | `Player` | Instance du joueur Bukkit si elle est encore résoluble, ou `null` lorsqu'il est déjà hors ligne. |

## Exemple d'intégration de plugin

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
