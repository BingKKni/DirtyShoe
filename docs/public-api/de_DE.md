# Öffentliche Server-API von DirtyShoe

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <a href="pt_BR.md">Português (BR)</a> | <b>Deutsch</b> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

API-Version: `1` (`DirtyShoeApi.Const.API_VERSION`).

Dieses Dokument beschreibt die gemeinsame, server-autoritative DirtyShoe-API (`io.github.bingkkni.dirtyshoe.api.*`), die auf allen modernen Mod-Servern (**Fabric**, **NeoForge** und **Forge**) sowie im **Bukkit / Spigot / Paper**-Plugin verfügbar ist. Informationen zur Bukkit-spezifischen Dienstabfrage, zur automatischen Plugin-Bereinigung und zu nativen Bukkit-Events findest du unter [bukkit-api/de_DE.md](../bukkit-api/de_DE.md).

## Zentrale Verträge

- **Nur im Server-Hauptthread**: Jede Methode auf `DirtyShoeApi`, `DirtyShoeApiProvider`, deren Registries sowie `Registration#close()` (im aktiven Zustand) muss im Hauptthread des Servers aufgerufen werden. Ein Aufruf von einem anderen Thread wirft `IllegalStateException`.
- **Besitzerbasierter Lebenszyklus**: Jede Registrierung erwartet ein nicht-null `owner`-Objekt, das per Referenzidentität (`==`) abgeglichen wird. Bewahre deine `Registration`-Handles auf oder rufe beim Herunterfahren/Neuladen `api.unregisterOwner(owner)` auf. (Unter Bukkit / Paper aktiviert die Übergabe deiner `Plugin`-Instanz die automatische Bereinigung bei `PluginDisableEvent`.)
- **Idempotente Handles**: `Registration` implementiert `AutoCloseable`. Mehrfaches Aufrufen von `close()` — oder auf einem bereits ersetzten/inaktiven Handle — ist ein sicherer No-op und entfernt niemals eine neuere Registrierung.
- **Kein Client-Handshake erforderlich**: `state(playerId)` und `actions()` funktionieren für jeden geladenen, beschreibbaren, echten Online-Spieler — einschließlich Vanilla-Clients ohne Mods.
- **Wiedereintrittsschutz**: Der Aufruf einer verändernden Methode auf `SoilActions` innerhalb eines Hooks vor der Physikberechnung (`ModifierProvider`, `GroundRule`, `WaterRule` oder `WashHook`) gibt `ActionResult.Status.REENTRANT` zurück, ohne den Zustand zu ändern.
- **Ausnahmeisolation**: Ungeprüfte Ausnahmen, die von registrierten Callbacks oder Listenern geworfen werden, werden abgefangen und protokolliert; sie brechen weder die Simulation für den Spieler ab noch beeinträchtigen sie andere Integrationen.
- **Tiefenbegrenzung für Events**: Verschachtelte Post-Event-Zustellungen (`onStateChanged`, `onPlayerReady`, `onPlayerUnload`) sind auf eine Tiefe von `4` begrenzt. Zustandsänderungs-Events werden eingereiht und in FIFO-Reihenfolge zugestellt, sodass Listener niemals umgekehrte Revisionen beobachten.
- **Kein Mehraufwand im Leerlauf**: Snapshot-Basislinien werden erst erstellt, wenn mindestens ein Zustandsänderungs-Listener registriert ist; Wasserregeln werden nicht pro Block abgefragt, solange keine `WaterRule` registriert ist.
- **Geschlossener Zustand**: Nach dem Stoppen des Servers liefert `api.isOpen()` den Wert `false`, neue Registrierungen geben ein inaktives Handle (`isActive() == false`) zurück, Abfragen liefern `StateResult.Status.CLOSED` und Änderungen liefern `ActionResult.Status.CLOSED`.

## API beziehen

### Mod-Server (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `DirtyShoeApiProvider.get(MinecraftServer server)` gibt `null` zurück, wenn `server` `null` ist, DirtyShoe noch nicht initialisiert wurde oder der Server gestoppt ist.
- Wirft `IllegalStateException`, wenn die Methode außerhalb von `server.isSameThread()` aufgerufen wird.

### Bukkit / Spigot / Paper-Server

Beziehe `DirtyShoeApi` über Bukkits `ServicesManager`. Siehe [bukkit-api/de_DE.md](../bukkit-api/de_DE.md).

## Einstiegs-Interface: `DirtyShoeApi`

Paket: `io.github.bingkkni.dirtyshoe.api`

| Methode | Rückgabewert | Beschreibung |
| --- | --- | --- |
| `apiVersion()` | `int` | Gibt `DirtyShoeApi.Const.API_VERSION` (`1`) zurück. |
| `isOpen()` | `boolean` | Gibt `true` zurück, solange die zugrunde liegende Serverinstanz aktiv ist. |
| `state(UUID playerId)` | `StateResult` | Fragt den unveränderlichen, autoritativen Snapshot für einen Online-Spieler ab. |
| `actions()` | `SoilActions` | Aktive Schmutz-, Rüstungs-, Farbflecken- und manuelle Klimaänderungen. |
| `modifiers()` | `ModifierRegistry` | Zustandslose Modifikatoren pro Tick und sitzungsbezogene Modifikatoren. |
| `events()` | `DirtyShoeEvents` | Vor-Wasch-Hooks sowie Lebenszyklus-/Zustandsänderungs-Listener. |
| `environment()` | `EnvironmentRegistry` | Statische Bodenfaktor-Überschreibungen, dynamische Bodenregeln und Wasserklassifizierungsregeln. |
| `unregisterOwner(Object owner)` | `int` | Entfernt alle Registrierungen von `owner` (per `==`) und gibt die Anzahl der entfernten Einträge zurück. |

## Zustandsabfragen (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- Hilfsmethode: `isReady()` gibt `status == Status.READY && snapshot != null` zurück.
- `StateResult.Status`:
  - `READY = 0` — Snapshot ist gültig und aktuell.
  - `LOADING = 1` — Spielersitzung wird noch asynchron geladen.
  - `OFFLINE = 2` — Spieler ist offline oder kein echter Spieler (oder `playerId == null`).
  - `FROZEN = 3` — Sitzung hat ihren Speicher-Lease verloren und ist eingefroren.
  - `DEAD = 4` — Spieler ist tot und wartet auf Respawn.
  - `CLOSED = 5` — Server-API-Instanz ist geschlossen.

### `PlayerSnapshot`

| Feld | Typ | Beschreibung |
| --- | --- | --- |
| `playerId` | `UUID` | Spieler-UUID. |
| `revision` | `long` | Monoton steigender Revisionszähler der Sitzung. |
| `gameTick` | `long` | Tick-Zähler der Serversimulation. |
| `dimensionKey` | `String` | Semantische Dimensions-ID (z. B. `minecraft:overworld`). |
| `worldKey` | `String` | Weltkennung (entspricht auf Mod-Servern der Dimensions-ID, unter Bukkit der Welt-UUID). |
| `authenticated` | `boolean` | `true`, wenn der Client einen kompatiblen Protokoll-Handshake abgeschlossen hat. |
| `armorCheck` | `boolean` | Wirksames Rüstungsschutz-Flag gegen Schmutz für diesen Spieler. |
| `hasBoots` / `hasLeggings` | `boolean` | Ob Stiefel / Beinschützer angelegt sind. |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | Ob angelegte Rüstungsebenen geladen und beschreibbar sind. |
| `inner` / `outer` | `LayerSnapshot` | Statistiken der inneren und äußeren Skin-Ebene. |
| `boots` / `leggings` | `LayerSnapshot` | Nullable-Statistiken der Rüstungsebenen (`null`, wenn nicht vorhanden oder nicht verfügbar). |
| `exposedCoverage` | `double` | Bedeckung der aktuell freiliegenden Beinpixel (`0.0`–`1.0`). |
| `exposedConcentration` | `double` | Mittlere Konzentration verschmutzter freiliegender Pixel (`0.0`–`1.0`). |
| `bodyCoverage` | `double` | Gesamte Beinbedeckung (`0.0`–`1.0`). |
| `groundFactor` | `double` | Wirksamer Bodenfaktor des letzten Simulationsschritts. |
| `currentMultiplier` | `double` | Kombinierter Staubansammlungs-Multiplikator des letzten Schritts. |
| `climate` | `ClimateSnapshot` | Aktueller automatischer, manueller, bereichsbezogener und wirksamer Klimazustand. |

### `LayerSnapshot`

`validPixels` (`int`), `dirtyPixels` (`int`), `coverage` (`double`), `concentration` (`double`), `totalDepth` (`double`), `looseDepth` (`double`), `averageTint` (`int`, RGB oder `-1` im sauberen Zustand).

### `ClimateSnapshot`

`automaticWet` (`double`), `automaticDry` (`double`), `manualWetLevel` (`int`), `manualWetRemaining` (`double`), `manualDryLevel` (`int`), `manualDryRemaining` (`double`), `scopedWet` (`double`), `scopedDry` (`double`), `effectiveWet` (`double`), `effectiveDry` (`double`), `effectiveWetLevel` (`int`), `effectiveDryLevel` (`int`), `moist` (`boolean`).

## Aktionen (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- Hilfsmethode: `isSuccess()` gibt `status == Status.APPLIED || status == Status.UNCHANGED` zurück.
- `ActionResult.Status`:
  - `APPLIED = 0` — Änderung wurde wirksam.
  - `UNCHANGED = 1` — Gültiger Aufruf, aber der Zustand entsprach bereits der Anfrage (idempotent).
  - `INVALID_ARGUMENT = 2` — Null- oder außerhalb des Bereichs liegender Parameter.
  - `NO_STAIN = 3` — Ziel hat keinen vorhandenen Fleck zum Anpassen (z. B. `setConcentration` im sauberen Zustand).
  - `LOADING = 4` — Spielerdaten werden noch asynchron geladen.
  - `OFFLINE = 5` — Spieler ist offline oder kein echter Spieler.
  - `FROZEN = 6` — Sitzung hat ihren Speicher-Lease verloren und ist eingefroren.
  - `DEAD = 7` — Spieler ist tot.
  - `ARMOR_UNAVAILABLE = 8` — Ziel-Rüstungsebene wird geladen oder ist nicht verfügbar.
  - `REENTRANT = 9` — Aus einem Hook vor der Physikberechnung heraus aufgerufen.
  - `CLOSED = 10` — Server-API-Instanz ist geschlossen.

### `SoilActions`

| Methode | Beschreibung |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | Setzt die wirksame Ebenenbedeckung (`ratio` in `[0.0, 1.0]`). |
| `setConcentration(UUID playerId, double ratio)` | Passt die mittlere Konzentration bestehender Flecken an (`ratio` in `[0.0, 1.0]`). Gibt `NO_STAIN` zurück, wenn sauber. |
| `clearSkin(UUID playerId)` | Entfernt Flecken der inneren/äußeren Skin-Ebene sowie ausstehende Staub-/Fleckbudgets. |
| `clearArmor(UUID playerId)` | Entfernt Schmutz von den aktuell getragenen Stiefeln und Beinschützern. |
| `clearSlot(UUID playerId, int slotKind)` | Bereinigt einen Rüstungsslot (`SlotKind.BOOTS = 0`, `SlotKind.LEGGINGS = 1`). |
| `clearAll(UUID playerId)` | Bereinigt sowohl die Skin als auch verfügbare getragene Rüstung. |
| `applyStain(UUID playerId, StainSpec spec)` | Trägt server-autoritative Farbflecken gewichtet nach Bein-Boden-Kontakt auf. Isoliert von rein clientseitigen Blutflecken. |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Setzt den manuellen Nässe-Effekt (`level` in `0..255`; `seconds == 0` löscht ihn). |
| `clearWetEffect(UUID playerId)` | Entfernt den manuellen Nässe-Effekt. |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Setzt den manuellen Trockenheits-Effekt (`level` in `0..255`; `seconds == 0` löscht ihn). |
| `clearDryEffect(UUID playerId)` | Entfernt den manuellen Trockenheits-Effekt. |
| `setArmorOverride(UUID playerId, int override)` | Setzt den Rüstungsschmutz-Modus pro Spieler: `ArmorOverride.FOLLOW = 0`, `ENABLE = 1`, `DISABLE = 2`. |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

Kanonische Normalisierung durch den Record-Konstruktor:
- `rgb` wird mit `StainSpec.Const.RGB_MASK` (`0xffffff`) maskiert.
- `hits` wird auf `[0, 4096]` (`StainSpec.Const.MAX_HITS`) begrenzt.
- `maxHeight` wird auf `[0.0, 12.0]` (`StainSpec.Const.MAX_HEIGHT`) begrenzt; nicht-endliche Werte verwenden standardmäßig `12.0`.
- `targetMask` nutzt Bitflags aus `StainSpec.TargetMask`:
  - `EXPOSED = 0` — Trifft den äußersten sichtbaren Pixel (lehnt mit `ARMOR_UNAVAILABLE` ab, wenn `armorCheck` aktiviert ist und ein angelegter Slot noch geladen wird/nicht verfügbar ist).
  - `SKIN = 1` — Aktuell sichtbare Skin-Ebene.
  - `BOOTS = 2` — Aktuell angelegte Stiefel-Ebene.
  - `LEGGINGS = 4` — Aktuell angelegte Beinschützer-Ebene.
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`.
  - Unbekannte Maskenbits fallen auf `EXPOSED` zurück.
- `floating`: `true` lagert losen Staub ab, der bei trockenen Landungen abgeschüttelt werden kann; `false` lagert fest haftenden Schmutz ab.

## Modifikatoren (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — Registriert einen zustandslosen Anbieter pro Tick. Erneutes Registrieren desselben `(owner, id)` ersetzt den vorherigen Eintrag.
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — Hängt einen nicht-persistenten Modifikator an die aktuell aktive Sitzung des Spielers an. Wird bei Logout, Tod, Sitzungsersatz oder Serverstopp automatisch ungültig. Gibt ein inaktives Handle zurück, falls der Spieler gerade nicht bereit und beschreibbar ist.

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`. Rückgabe von `null` wird als keine Modifikation behandelt.

### `ModifierContext`

`playerId`, `dimensionKey`, `worldKey`, `x`, `y`, `z`, `onGround`, `sprinting`, `swimming`, `crouching`, `inWater`, `hasBoots`, `hasLeggings`, `baseGroundFactor`.

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`: endlich, begrenzt auf `[0.0, 100.0]` (nicht-endlich wird zu `1.0`).
- `dirtyWaterStain`: endlich, begrenzt auf `[0.0, 1000.0]` (nicht-endlich wird zu `1.0`).
- `scopedWet`: endlich, begrenzt auf `[0.0, 63.75]` (`255 * 0.25`; nicht-endlich wird zu `0.0`).
- `scopedDry`: endlich, begrenzt auf `[0.0, 1.0]` (nicht-endlich wird zu `0.0`).
- Kombinationssemantik: `walkDirt` und `dirtyWaterStain` werden über alle aktiven Anbieter und bereichsbezogenen Modifikatoren multipliziert (Produkt auf die Obergrenze begrenzt); `scopedWet` und `scopedDry` nehmen das Maximum.
- Factory-Hilfsmethoden: `ModifierSet.dirtRate(multiplier)`, `ModifierSet.walkDirt(multiplier)`, `ModifierSet.wetBonus(wet)`, `ModifierSet.wetLevel(level)`, `ModifierSet.dryBonus(dry)`, `ModifierSet.dryLevel(level)` und `ModifierSet.Const.NONE`.

## Events & Wasch-Hooks (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — Hook zum Abfangen/Skalieren vor dem Waschen.
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — Wird bei substanziellen Änderungen am autoritativen Zustand oder an manuellen Effekten ausgelöst (ignoriert reine Countdown-Tick-Abnahmen).
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — Wird ausgelöst, sobald die Schmutzdaten eines Spielers fertig geladen sind.
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — Wird ausgelöst, nachdem eine bereite Spielersitzung entfernt wurde.

### `WashHook`, `WashContext` und `WashDecision`

- `WashHook#decide(WashContext context)` wird nur ausgewertet, wenn der Spieler tatsächlich ein gültiges Waschmedium berührt. Rückgabe von `null` lässt den Multiplikator unverändert.
- Felder von `WashContext`: `playerId`, `dimensionKey`, `worldKey`, `medium`, `hasBoots`, `hasLeggings`, `armorCheck`, `swimming`, `baseFraction`.
  - Hilfsmethoden: `isCleanWater()`, `hasLegArmor()`.
  - `WashContext.Medium`: `WATER_WALK = 1`, `WATER_SWIM = 2`, `CAULDRON = 3`, `LAVA = 4`, `FIRE = 5`, `SNOW = 6`, `POWDER_SNOW = 7`.
- `WashDecision(boolean cancelled, double multiplier)`:
  - Nicht-endliche oder `<= 0.0` Multiplikatoren werden auf Abbruch normalisiert (`cancelled = true, multiplier = 0.0`).
  - Positive Multiplikatoren werden auf `WashDecision.Const.MAX_MULTIPLIER` (`1000.0`) begrenzt.
  - Konstanten & Factory: `WashDecision.Const.DEFAULT`, `WashDecision.Const.CANCEL`, `WashDecision.scale(multiplier)`.
  - Hooks laufen in Registrierungsreihenfolge; der erste Abbruch bricht vorzeitig ab, und Multiplikatoren werden multipliziert (begrenzt auf `1000.0`).

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`:
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## Umgebungsregeln (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — Registriert eine statische Multiplikator-Überschreibung pro Block (begrenzt auf `[0.0, 100.0]`). Einträge werden pro `blockId` gestapelt; erneutes Registrieren mit demselben `(owner, blockId)` ersetzt den Eintrag dieses Besitzers. Invalidiert beim Registrieren und Deregistrieren sofort den Server-Block-Cache.
- `registerGroundRule(Object owner, String id, GroundRule rule)` — Registriert eine dynamische Bodenregel, die **nach** der statischen Cache-Abfrage ausgewertet wird, ohne den Cache zu verschmutzen. Regeln werden sequenziell mit aktualisiertem `baseFactor` und `ModifierContext.baseGroundFactor()` verkettet. Nicht-endliche Rückgabewerte erhalten den vorherigen Faktor; endliche Werte werden auf `[0.0, 100.0]` begrenzt.
- `registerWaterRule(Object owner, String id, WaterRule rule)` — Registriert eine blockweise Wasserklassifizierungsregel. Wird in Registrierungsreihenfolge ausgewertet; die letzte Entscheidung ungleich `DEFAULT` gewinnt. Rückgabe von `null` behält die vorherige Entscheidung bei.

### `WaterContext` & `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`.
- `WaterDecision(int mode, int waterColor)`:
  - `WaterDecision.Mode`: `DEFAULT = 0`, `CLEAN = 1`, `DIRTY = 2`.
  - Hilfsmethoden & Standardwerte: `WaterDecision.Const.DEFAULT`, `WaterDecision.clean()`, `WaterDecision.dirty(int rgb)`.
  - `rgb` wird mit `0xffffff` maskiert.

## Minimalbeispiel (Mod-Server)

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
