# API serveur publique de DirtyShoe

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <b>Français</b> | <a href="ko_KR.md">한국어</a>
</p>

Version de l'API : `1` (`DirtyShoeApi.Const.API_VERSION`).

Ce document décrit l'API partagée à autorité serveur de DirtyShoe (`io.github.bingkkni.dirtyshoe.api.*`), disponible sur tous les serveurs moddés modernes (**Fabric**, **NeoForge** et **Forge**) ainsi que sur le plugin **Bukkit / Spigot / Paper**. Pour la récupération du service propre à Bukkit, le nettoyage automatique des plugins et les événements Bukkit natifs, consultez [bukkit-api/fr_FR.md](../bukkit-api/fr_FR.md).

## Contrats fondamentaux

- **Thread principal du serveur uniquement** : chaque méthode de `DirtyShoeApi`, `DirtyShoeApiProvider`, de ses registres et `Registration#close()` (lorsqu'actif) doit être appelée sur le thread principal du serveur. Tout appel depuis un autre thread lève `IllegalStateException`.
- **Cycle de vie basé sur le propriétaire** : chaque enregistrement prend un objet `owner` non nul comparé par identité de référence (`==`). Conservez toujours vos handles `Registration` ou appelez `api.unregisterOwner(owner)` lors de l'arrêt ou du rechargement. (Sur Bukkit / Paper, passer votre instance de `Plugin` active le nettoyage automatique lors de `PluginDisableEvent`.)
- **Handles idempotents** : `Registration` implémente `AutoCloseable`. Appeler `close()` plusieurs fois — ou sur un handle déjà remplacé/inactif — est une opération sans effet sans risque et ne supprime jamais un enregistrement plus récent.
- **Aucune négociation client requise** : `state(playerId)` et `actions()` fonctionnent pour tout joueur réel en ligne, chargé et accessible en écriture — y compris les clients vanilla sans mods.
- **Protection contre la réentrance** : appeler une méthode de mutation sur `SoilActions` depuis un hook pré-physique (`ModifierProvider`, `GroundRule`, `WaterRule` ou `WashHook`) retourne `ActionResult.Status.REENTRANT` sans modifier l'état.
- **Isolation des exceptions** : les exceptions non vérifiées levées par les callbacks ou écouteurs enregistrés sont interceptées et journalisées ; elles n'interrompent pas la simulation du joueur et n'affectent pas les autres intégrations.
- **Garde de profondeur d'événements** : les diffusions imbriquées d'événements postérieurs (`onStateChanged`, `onPlayerReady`, `onPlayerUnload`) sont plafonnées à une profondeur de `4`. Les événements de changement d'état sont mis en file d'attente et livrés dans l'ordre FIFO afin que les écouteurs n'observent jamais de révisions inversées.
- **Aucun surcoût au repos** : les instantanés de référence ne sont pas construits tant qu'au moins un écouteur de changement d'état n'est pas enregistré ; les règles d'eau ne sont pas interrogées par bloc tant qu'au moins une `WaterRule` n'est pas enregistrée.
- **État fermé** : une fois le serveur arrêté, `api.isOpen()` retourne `false`, les nouveaux enregistrements retournent un handle inactif (`isActive() == false`), les requêtes retournent `StateResult.Status.CLOSED` et les mutations retournent `ActionResult.Status.CLOSED`.

## Obtenir l'API

### Serveurs moddés (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `DirtyShoeApiProvider.get(MinecraftServer server)` retourne `null` lorsque `server` vaut `null`, que DirtyShoe n'est pas encore initialisé ou que le serveur est arrêté.
- Lève `IllegalStateException` si appelé en dehors de `server.isSameThread()`.

### Serveurs Bukkit / Spigot / Paper

Obtenez `DirtyShoeApi` via le `ServicesManager` de Bukkit. Voir [bukkit-api/fr_FR.md](../bukkit-api/fr_FR.md).

## Interface d'entrée : `DirtyShoeApi`

Paquet : `io.github.bingkkni.dirtyshoe.api`

| Méthode | Retour | Description |
| --- | --- | --- |
| `apiVersion()` | `int` | Retourne `DirtyShoeApi.Const.API_VERSION` (`1`). |
| `isOpen()` | `boolean` | Retourne `true` tant que l'instance serveur sous-jacente est active. |
| `state(UUID playerId)` | `StateResult` | Interroge l'instantané immuable faisant autorité pour un joueur en ligne. |
| `actions()` | `SoilActions` | Mutations actives de salissure, armure, taches colorées et climat manuel. |
| `modifiers()` | `ModifierRegistry` | Modificateurs sans état par tick et modificateurs de portée session. |
| `events()` | `DirtyShoeEvents` | Hooks avant lavage et écouteurs de cycle de vie/changement d'état. |
| `environment()` | `EnvironmentRegistry` | Surcharges statiques de facteur de sol, règles dynamiques de sol et règles de classification d'eau. |
| `unregisterOwner(Object owner)` | `int` | Supprime tous les enregistrements appartenant à `owner` (par `==`) et retourne leur nombre. |

## Requêtes d'état (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- Utilitaire : `isReady()` retourne `status == Status.READY && snapshot != null`.
- `StateResult.Status` :
  - `READY = 0` — L'instantané est valide et à jour.
  - `LOADING = 1` — La session du joueur est encore en cours de chargement asynchrone.
  - `OFFLINE = 2` — Le joueur est hors ligne ou n'est pas un joueur réel (ou `playerId == null`).
  - `FROZEN = 3` — La session a perdu son bail de stockage et est gelée.
  - `DEAD = 4` — Le joueur est mort et attend de réapparaître.
  - `CLOSED = 5` — L'instance API du serveur est fermée.

### `PlayerSnapshot`

| Champ | Type | Description |
| --- | --- | --- |
| `playerId` | `UUID` | UUID du joueur. |
| `revision` | `long` | Compteur monotone de révision de session. |
| `gameTick` | `long` | Compteur de ticks de simulation du serveur. |
| `dimensionKey` | `String` | ID sémantique de dimension (ex. `minecraft:overworld`). |
| `worldKey` | `String` | Identifiant du monde (identique à l'ID de dimension sur les serveurs moddés ; UUID du monde sur Bukkit). |
| `authenticated` | `boolean` | `true` si le client a terminé une négociation de protocole compatible. |
| `armorCheck` | `boolean` | Indicateur effectif de protection de l'armure contre la saleté pour ce joueur. |
| `hasBoots` / `hasLeggings` | `boolean` | Indique si des bottes / jambières sont équipées. |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | Indique si les couches d'armure équipées sont chargées et accessibles en écriture. |
| `inner` / `outer` | `LayerSnapshot` | Statistiques des couches interne et externe du skin. |
| `boots` / `leggings` | `LayerSnapshot` | Statistiques nullables des couches d'armure (`null` si absentes ou indisponibles). |
| `exposedCoverage` | `double` | Couverture des pixels de jambes actuellement exposés (`0.0`–`1.0`). |
| `exposedConcentration` | `double` | Concentration moyenne des pixels exposés sales (`0.0`–`1.0`). |
| `bodyCoverage` | `double` | Couverture globale des jambes (`0.0`–`1.0`). |
| `groundFactor` | `double` | Facteur de sol effectif de la dernière étape de simulation. |
| `currentMultiplier` | `double` | Multiplicateur combiné d'accumulation de poussière de la dernière étape. |
| `climate` | `ClimateSnapshot` | État climatique automatique, manuel, de portée et effectif actuel. |

### `LayerSnapshot`

`validPixels` (`int`), `dirtyPixels` (`int`), `coverage` (`double`), `concentration` (`double`), `totalDepth` (`double`), `looseDepth` (`double`), `averageTint` (`int`, RGB ou `-1` lorsqu'il est propre).

### `ClimateSnapshot`

`automaticWet` (`double`), `automaticDry` (`double`), `manualWetLevel` (`int`), `manualWetRemaining` (`double`), `manualDryLevel` (`int`), `manualDryRemaining` (`double`), `scopedWet` (`double`), `scopedDry` (`double`), `effectiveWet` (`double`), `effectiveDry` (`double`), `effectiveWetLevel` (`int`), `effectiveDryLevel` (`int`), `moist` (`boolean`).

## Actions (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- Utilitaire : `isSuccess()` retourne `status == Status.APPLIED || status == Status.UNCHANGED`.
- `ActionResult.Status` :
  - `APPLIED = 0` — La modification a pris effet.
  - `UNCHANGED = 1` — Appel valide, mais l'état correspondait déjà à la requête (idempotent).
  - `INVALID_ARGUMENT = 2` — Paramètre nul ou hors limites.
  - `NO_STAIN = 3` — La cible n'a aucune tache existante à ajuster (ex. `setConcentration` lorsque propre).
  - `LOADING = 4` — Les données du joueur sont encore en cours de chargement asynchrone.
  - `OFFLINE = 5` — Le joueur est hors ligne ou n'est pas un joueur réel.
  - `FROZEN = 6` — La session a perdu son bail de stockage et est gelée.
  - `DEAD = 7` — Le joueur est mort.
  - `ARMOR_UNAVAILABLE = 8` — La couche d'armure cible est en cours de chargement ou indisponible.
  - `REENTRANT = 9` — Appelé depuis l'intérieur d'un hook pré-physique.
  - `CLOSED = 10` — L'instance API du serveur est fermée.

### `SoilActions`

| Méthode | Description |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | Définit la couverture effective des couches (`ratio` dans `[0.0, 1.0]`). |
| `setConcentration(UUID playerId, double ratio)` | Ajuste la concentration moyenne des taches existantes (`ratio` dans `[0.0, 1.0]`). Retourne `NO_STAIN` si propre. |
| `clearSkin(UUID playerId)` | Efface les taches des couches interne/externe du skin et les budgets de poussière/taches en attente. |
| `clearArmor(UUID playerId)` | Efface la saleté sur les bottes et jambières actuellement portées. |
| `clearSlot(UUID playerId, int slotKind)` | Efface un emplacement d'armure (`SlotKind.BOOTS = 0`, `SlotKind.LEGGINGS = 1`). |
| `clearAll(UUID playerId)` | Efface le skin et l'armure portée disponible. |
| `applyStain(UUID playerId, StainSpec spec)` | Applique des taches colorées à autorité serveur pondérées par le contact jambe-sol. Isolé des taches de sang propres au client. |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Définit l'effet manuel d'humidité (`level` dans `0..255` ; `seconds == 0` l'efface). |
| `clearWetEffect(UUID playerId)` | Efface l'effet manuel d'humidité. |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Définit l'effet manuel de sécheresse (`level` dans `0..255` ; `seconds == 0` l'efface). |
| `clearDryEffect(UUID playerId)` | Efface l'effet manuel de sécheresse. |
| `setArmorOverride(UUID playerId, int override)` | Définit le mode de salissure d'armure par joueur : `ArmorOverride.FOLLOW = 0`, `ENABLE = 1`, `DISABLE = 2`. |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

Normalisation canonique appliquée par le constructeur du record :
- `rgb` est masqué avec `StainSpec.Const.RGB_MASK` (`0xffffff`).
- `hits` est borné à `[0, 4096]` (`StainSpec.Const.MAX_HITS`).
- `maxHeight` est borné à `[0.0, 12.0]` (`StainSpec.Const.MAX_HEIGHT` ; les valeurs non finies prennent `12.0` par défaut).
- `targetMask` utilise des indicateurs binaires de `StainSpec.TargetMask` :
  - `EXPOSED = 0` — Atterrit sur le pixel visible le plus externe (refuse avec `ARMOR_UNAVAILABLE` si `armorCheck` est activé et qu'un emplacement équipé est encore en cours de chargement/indisponible).
  - `SKIN = 1` — Couche de skin actuellement visible.
  - `BOOTS = 2` — Couche de bottes actuellement équipée.
  - `LEGGINGS = 4` — Couche de jambières actuellement équipée.
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`.
  - Les bits de masque inconnus retombent sur `EXPOSED`.
- `floating` : `true` dépose de la poussière volatile pouvant être secouée lors d'atterrissages secs ; `false` dépose une tache fermement fixée.

## Modificateurs (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — Enregistre un fournisseur sans état par tick. Réenregistrer le même couple `(owner, id)` remplace l'entrée précédente.
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — Attache un modificateur non persistant à la session active actuelle du joueur. S'invalide automatiquement à la déconnexion, la mort, le remplacement de session ou l'arrêt du serveur. Retourne un handle inactif si le joueur n'est pas actuellement prêt et accessible en écriture.

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`. Retourner `null` équivaut à l'absence de modification.

### `ModifierContext`

`playerId`, `dimensionKey`, `worldKey`, `x`, `y`, `z`, `onGround`, `sprinting`, `swimming`, `crouching`, `inWater`, `hasBoots`, `hasLeggings`, `baseGroundFactor`.

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt` : fini, borné à `[0.0, 100.0]` (non fini vaut `1.0` par défaut).
- `dirtyWaterStain` : fini, borné à `[0.0, 1000.0]` (non fini vaut `1.0` par défaut).
- `scopedWet` : fini, borné à `[0.0, 63.75]` (`255 * 0.25` ; non fini vaut `0.0` par défaut).
- `scopedDry` : fini, borné à `[0.0, 1.0]` (non fini vaut `0.0` par défaut).
- Sémantique de combinaison : `walkDirt` et `dirtyWaterStain` sont multipliés entre tous les fournisseurs actifs et modificateurs de portée (produit borné à la limite supérieure) ; `scopedWet` et `scopedDry` prennent le maximum.
- Fabriques utilitaires : `ModifierSet.dirtRate(multiplier)`, `ModifierSet.walkDirt(multiplier)`, `ModifierSet.wetBonus(wet)`, `ModifierSet.wetLevel(level)`, `ModifierSet.dryBonus(dry)`, `ModifierSet.dryLevel(level)` et `ModifierSet.Const.NONE`.

## Événements et hooks de lavage (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — Hook d'interception/mise à l'échelle avant lavage.
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — Se déclenche lors de changements substantiels de l'état faisant autorité ou des effets manuels (ignore les simples décréments de compte à rebours par tick).
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — Se déclenche une fois les données de salissure d'un joueur chargées.
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — Se déclenche après la suppression d'une session joueur prête.

### `WashHook`, `WashContext` et `WashDecision`

- `WashHook#decide(WashContext context)` n'est évalué que lorsque le joueur entre réellement en contact avec un milieu de lavage valide. Retourner `null` laisse le multiplicateur inchangé.
- Champs de `WashContext` : `playerId`, `dimensionKey`, `worldKey`, `medium`, `hasBoots`, `hasLeggings`, `armorCheck`, `swimming`, `baseFraction`.
  - Utilitaires : `isCleanWater()`, `hasLegArmor()`.
  - `WashContext.Medium` : `WATER_WALK = 1`, `WATER_SWIM = 2`, `CAULDRON = 3`, `LAVA = 4`, `FIRE = 5`, `SNOW = 6`, `POWDER_SNOW = 7`.
- `WashDecision(boolean cancelled, double multiplier)` :
  - Les multiplicateurs non finis ou `<= 0.0` sont normalisés en annulation (`cancelled = true, multiplier = 0.0`).
  - Les multiplicateurs positifs sont bornés à `WashDecision.Const.MAX_MULTIPLIER` (`1000.0`).
  - Constantes et fabrique : `WashDecision.Const.DEFAULT`, `WashDecision.Const.CANCEL`, `WashDecision.scale(multiplier)`.
  - Les hooks s'exécutent dans l'ordre d'enregistrement ; la première annulation court-circuite la chaîne et les multiplicateurs se multiplient (bornés à `1000.0`).

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause` :
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## Règles d'environnement (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — Enregistre une surcharge statique du multiplicateur par bloc (bornée à `[0.0, 100.0]`). Les entrées sont empilées par `blockId` ; réenregistrer avec le même couple `(owner, blockId)` remplace l'entrée de ce propriétaire. Invalide immédiatement le cache de blocs du serveur lors de l'enregistrement et du désenregistrement.
- `registerGroundRule(Object owner, String id, GroundRule rule)` — Enregistre une règle dynamique de sol évaluée **après** la consultation du cache statique sans le polluer. Les règles s'enchaînent séquentiellement avec `baseFactor` et `ModifierContext.baseGroundFactor()` mis à jour. Les valeurs de retour non finies conservent le facteur précédent ; les valeurs finies sont bornées à `[0.0, 100.0]`.
- `registerWaterRule(Object owner, String id, WaterRule rule)` — Enregistre une règle de classification d'eau par bloc. Évaluée dans l'ordre d'enregistrement ; la dernière décision différente de `DEFAULT` l'emporte. Retourner `null` conserve la décision précédente.

### `WaterContext` & `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`.
- `WaterDecision(int mode, int waterColor)` :
  - `WaterDecision.Mode` : `DEFAULT = 0`, `CLEAN = 1`, `DIRTY = 2`.
  - Utilitaires et valeurs par défaut : `WaterDecision.Const.DEFAULT`, `WaterDecision.clean()`, `WaterDecision.dirty(int rgb)`.
  - `rgb` est masqué avec `0xffffff`.

## Exemple minimal (serveur moddé)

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
