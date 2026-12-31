# API pública de servidor de DirtyShoe

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <b>Español</b> | <a href="pt_BR.md">Português (BR)</a> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

Versión de la API: `1` (`DirtyShoeApi.Const.API_VERSION`).

Este documento describe la API compartida de autoridad del servidor de DirtyShoe (`io.github.bingkkni.dirtyshoe.api.*`) disponible en todos los servidores modernos con mods (**Fabric**, **NeoForge** y **Forge**) y en el plugin de **Bukkit / Spigot / Paper**. Para obtener el servicio en Bukkit, la limpieza automática del plugin y los eventos nativos de Bukkit, consulta [bukkit-api/es_ES.md](../bukkit-api/es_ES.md).

## Contratos principales

- **Solo en el hilo principal del servidor**: todos los métodos de `DirtyShoeApi`, `DirtyShoeApiProvider`, sus registros y `Registration#close()` (cuando esté activo) deben invocarse en el hilo principal del servidor. Llamar desde otro hilo lanza `IllegalStateException`.
- **Ciclo de vida basado en propietario**: cada registro recibe un objeto `owner` no nulo que se compara por identidad de referencia (`==`). Conserva siempre tus identificadores `Registration` o llama a `api.unregisterOwner(owner)` al apagar o recargar. (En Bukkit / Paper, pasar la instancia de `Plugin` habilita la limpieza automática en `PluginDisableEvent`.)
- **Identificadores idempotentes**: `Registration` implementa `AutoCloseable`. Llamar a `close()` más de una vez —o sobre un identificador ya reemplazado/inactivo— es una operación nula segura y nunca elimina un registro más reciente.
- **No requiere protocolo de enlace con el cliente**: `state(playerId)` y `actions()` funcionan para cualquier jugador real en línea que esté cargado y sea escribible, incluidos clientes vanilla sin mods.
- **Protección contra reentrada**: invocar cualquier método mutador de `SoilActions` desde un hook previo a la física (`ModifierProvider`, `GroundRule`, `WaterRule` o `WashHook`) devuelve `ActionResult.Status.REENTRANT` sin modificar el estado.
- **Aislamiento de excepciones**: las excepciones no verificadas lanzadas por callbacks o listeners registrados se capturan y registran en el log; no abortan la simulación del jugador ni afectan a otras integraciones.
- **Límite de profundidad de eventos**: los envíos anidados de eventos posteriores (`onStateChanged`, `onPlayerReady`, `onPlayerUnload`) están limitados a una profundidad de `4`. Los eventos de cambio de estado se encolan y entregan en orden FIFO para que los listeners nunca observen revisiones invertidas.
- **Sobrecarga nula en reposo**: no se construyen instantáneas base a menos que haya al menos un listener de cambio de estado registrado; las reglas de agua no se consultan por bloque a menos que haya al menos una `WaterRule` registrada.
- **Estado cerrado**: tras detenerse el servidor, `api.isOpen()` devuelve `false`, los nuevos registros devuelven un identificador inactivo (`isActive() == false`), las consultas devuelven `StateResult.Status.CLOSED` y las mutaciones devuelven `ActionResult.Status.CLOSED`.

## Obtención de la API

### Servidores con mods (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `DirtyShoeApiProvider.get(MinecraftServer server)` devuelve `null` cuando `server` es `null`, DirtyShoe aún no se ha inicializado o el servidor se ha detenido.
- Lanza `IllegalStateException` si se invoca fuera de `server.isSameThread()`.

### Servidores Bukkit / Spigot / Paper

Obtén `DirtyShoeApi` desde el `ServicesManager` de Bukkit. Consulta [bukkit-api/es_ES.md](../bukkit-api/es_ES.md).

## Interfaz de entrada: `DirtyShoeApi`

Paquete: `io.github.bingkkni.dirtyshoe.api`

| Método | Retorno | Descripción |
| --- | --- | --- |
| `apiVersion()` | `int` | Devuelve `DirtyShoeApi.Const.API_VERSION` (`1`). |
| `isOpen()` | `boolean` | Devuelve `true` mientras la instancia de servidor subyacente esté activa. |
| `state(UUID playerId)` | `StateResult` | Consulta la instantánea inmutable autoritativa de un jugador en línea. |
| `actions()` | `SoilActions` | Mutaciones activas de suciedad, armadura, manchas de color y clima manual. |
| `modifiers()` | `ModifierRegistry` | Modificadores sin estado por tick y modificadores de ámbito de sesión. |
| `events()` | `DirtyShoeEvents` | Hooks previos al lavado y listeners de ciclo de vida y cambio de estado. |
| `environment()` | `EnvironmentRegistry` | Sobrescrituras estáticas de factor de suelo, reglas dinámicas de suelo y reglas de clasificación de agua. |
| `unregisterOwner(Object owner)` | `int` | Elimina todos los registros pertenecientes a `owner` (por `==`) y devuelve cuántos se eliminaron. |

## Consultas de estado (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- Ayudante: `isReady()` devuelve `status == Status.READY && snapshot != null`.
- `StateResult.Status`:
  - `READY = 0` — La instantánea es válida y actual.
  - `LOADING = 1` — La sesión del jugador sigue cargándose de forma asíncrona.
  - `OFFLINE = 2` — El jugador está desconectado o no es un jugador real (o `playerId == null`).
  - `FROZEN = 3` — La sesión perdió su concesión de almacenamiento y está congelada.
  - `DEAD = 4` — El jugador está muerto esperando reaparecer.
  - `CLOSED = 5` — La instancia de la API del servidor está cerrada.

### `PlayerSnapshot`

| Campo | Tipo | Descripción |
| --- | --- | --- |
| `playerId` | `UUID` | UUID del jugador. |
| `revision` | `long` | Contador monótono de revisiones de la sesión. |
| `gameTick` | `long` | Contador de ticks de simulación del servidor. |
| `dimensionKey` | `String` | ID semántico de la dimensión (p. ej., `minecraft:overworld`). |
| `worldKey` | `String` | Identificador del mundo (coincide con el ID de dimensión en servidores con mods; UUID del mundo en Bukkit). |
| `authenticated` | `boolean` | `true` si el cliente completó un protocolo de enlace compatible. |
| `armorCheck` | `boolean` | Indicador efectivo de protección de armadura contra suciedad para este jugador. |
| `hasBoots` / `hasLeggings` | `boolean` | Indica si lleva botas / grebas equipadas. |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | Indica si las capas de armadura equipadas están cargadas y son escribibles. |
| `inner` / `outer` | `LayerSnapshot` | Estadísticas de las capas interna y externa de la skin. |
| `boots` / `leggings` | `LayerSnapshot` | Estadísticas opcionales de las capas de armadura (`null` si faltan o no están disponibles). |
| `exposedCoverage` | `double` | Cobertura de los píxeles de las piernas actualmente expuestos (`0.0`–`1.0`). |
| `exposedConcentration` | `double` | Concentración media en los píxeles expuestos sucios (`0.0`–`1.0`). |
| `bodyCoverage` | `double` | Cobertura total de las piernas (`0.0`–`1.0`). |
| `groundFactor` | `double` | Factor de suelo efectivo del último paso de simulación. |
| `currentMultiplier` | `double` | Multiplicador combinado de acumulación de polvo del último paso. |
| `climate` | `ClimateSnapshot` | Estado climático automático, manual, de ámbito y efectivo actual. |

### `LayerSnapshot`

`validPixels` (`int`), `dirtyPixels` (`int`), `coverage` (`double`), `concentration` (`double`), `totalDepth` (`double`), `looseDepth` (`double`), `averageTint` (`int`, RGB o `-1` cuando está limpio).

### `ClimateSnapshot`

`automaticWet` (`double`), `automaticDry` (`double`), `manualWetLevel` (`int`), `manualWetRemaining` (`double`), `manualDryLevel` (`int`), `manualDryRemaining` (`double`), `scopedWet` (`double`), `scopedDry` (`double`), `effectiveWet` (`double`), `effectiveDry` (`double`), `effectiveWetLevel` (`int`), `effectiveDryLevel` (`int`), `moist` (`boolean`).

## Acciones (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- Ayudante: `isSuccess()` devuelve `status == Status.APPLIED || status == Status.UNCHANGED`.
- `ActionResult.Status`:
  - `APPLIED = 0` — El cambio surtió efecto.
  - `UNCHANGED = 1` — Llamada válida, pero el estado ya coincidía con la solicitud (idempotente).
  - `INVALID_ARGUMENT = 2` — Parámetro nulo o fuera de rango.
  - `NO_STAIN = 3` — El objetivo no tiene manchas existentes que ajustar (p. ej., `setConcentration` cuando está limpio).
  - `LOADING = 4` — Los datos del jugador siguen cargándose de forma asíncrona.
  - `OFFLINE = 5` — El jugador está desconectado o no es un jugador real.
  - `FROZEN = 6` — La sesión perdió su concesión de almacenamiento y está congelada.
  - `DEAD = 7` — El jugador está muerto.
  - `ARMOR_UNAVAILABLE = 8` — La capa de armadura objetivo está cargándose o no está disponible.
  - `REENTRANT = 9` — Invocado desde dentro de un hook previo a la física.
  - `CLOSED = 10` — La instancia de la API del servidor está cerrada.

### `SoilActions`

| Método | Descripción |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | Establece la cobertura efectiva de capa (`ratio` en `[0.0, 1.0]`). |
| `setConcentration(UUID playerId, double ratio)` | Ajusta la concentración media de las manchas existentes (`ratio` en `[0.0, 1.0]`). Devuelve `NO_STAIN` si está limpio. |
| `clearSkin(UUID playerId)` | Limpia las manchas de las capas interna/externa de la skin y los presupuestos pendientes de polvo/manchas. |
| `clearArmor(UUID playerId)` | Limpia la suciedad de las botas y grebas equipadas actualmente. |
| `clearSlot(UUID playerId, int slotKind)` | Limpia una ranura de armadura (`SlotKind.BOOTS = 0`, `SlotKind.LEGGINGS = 1`). |
| `clearAll(UUID playerId)` | Limpia tanto la skin como la armadura equipada disponible. |
| `applyStain(UUID playerId, StainSpec spec)` | Aplica manchas de color autoritativas del servidor ponderadas por el contacto de las piernas con el suelo. Aislado de las manchas de sangre exclusivas del cliente. |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Establece el efecto manual de humedad (`level` en `0..255`; `seconds == 0` lo limpia). |
| `clearWetEffect(UUID playerId)` | Elimina el efecto manual de humedad. |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Establece el efecto manual de sequedad (`level` en `0..255`; `seconds == 0` lo limpia). |
| `clearDryEffect(UUID playerId)` | Elimina el efecto manual de sequedad. |
| `setArmorOverride(UUID playerId, int override)` | Establece el modo de suciedad de armadura por jugador: `ArmorOverride.FOLLOW = 0`, `ENABLE = 1`, `DISABLE = 2`. |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

Normalización canónica aplicada por el constructor del record:
- `rgb` se enmascara con `StainSpec.Const.RGB_MASK` (`0xffffff`).
- `hits` se acota a `[0, 4096]` (`StainSpec.Const.MAX_HITS`).
- `maxHeight` se acota a `[0.0, 12.0]` (`StainSpec.Const.MAX_HEIGHT`; los valores no finitos toman `12.0` por defecto).
- `targetMask` usa indicadores de bits de `StainSpec.TargetMask`:
  - `EXPOSED = 0` — Se aplica sobre el píxel visible más externo (se rechaza con `ARMOR_UNAVAILABLE` si `armorCheck` está activado y alguna ranura equipada sigue cargando o no está disponible).
  - `SKIN = 1` — Capa de skin actualmente visible.
  - `BOOTS = 2` — Capa de botas equipada actualmente.
  - `LEGGINGS = 4` — Capa de grebas equipada actualmente.
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`.
  - Los bits desconocidos de la máscara vuelven a `EXPOSED`.
- `floating`: `true` deposita polvo suelto que puede sacudirse al aterrizar en seco; `false` deposita una mancha firmemente adherida.

## Modificadores (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — Registra un proveedor sin estado por tick. Volver a registrar el mismo `(owner, id)` reemplaza la entrada anterior.
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — Adjunta un modificador no persistente a la sesión activa actual del jugador. Se invalida automáticamente al desconectarse, morir, reemplazarse la sesión o detenerse el servidor. Devuelve un identificador inactivo si el jugador no está listo y escribible.

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`. Devolver `null` se trata como ausencia de modificación.

### `ModifierContext`

`playerId`, `dimensionKey`, `worldKey`, `x`, `y`, `z`, `onGround`, `sprinting`, `swimming`, `crouching`, `inWater`, `hasBoots`, `hasLeggings`, `baseGroundFactor`.

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`: finito, acotado a `[0.0, 100.0]` (no finito equivale por defecto a `1.0`).
- `dirtyWaterStain`: finito, acotado a `[0.0, 1000.0]` (no finito equivale por defecto a `1.0`).
- `scopedWet`: finito, acotado a `[0.0, 63.75]` (`255 * 0.25`; no finito equivale por defecto a `0.0`).
- `scopedDry`: finito, acotado a `[0.0, 1.0]` (no finito equivale por defecto a `0.0`).
- Semántica de combinación: `walkDirt` y `dirtyWaterStain` se multiplican entre todos los proveedores activos y modificadores de ámbito (producto acotado al límite superior); `scopedWet` y `scopedDry` toman el máximo.
- Métodos fábrica: `ModifierSet.dirtRate(multiplier)`, `ModifierSet.walkDirt(multiplier)`, `ModifierSet.wetBonus(wet)`, `ModifierSet.wetLevel(level)`, `ModifierSet.dryBonus(dry)`, `ModifierSet.dryLevel(level)` y `ModifierSet.Const.NONE`.

## Eventos y hooks de lavado (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — Hook previo al lavado para interceptar o escalar el efecto.
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — Se dispara ante cambios sustanciales en el estado autoritativo o en los efectos manuales (ignora la simple reducción del temporizador por ticks).
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — Se dispara una vez terminada la carga de los datos de suciedad de un jugador.
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — Se dispara tras eliminarse la sesión de un jugador listo.

### `WashHook`, `WashContext` y `WashDecision`

- `WashHook#decide(WashContext context)` solo se evalúa cuando el jugador entra realmente en contacto con un medio de lavado válido. Devolver `null` deja el multiplicador sin cambios.
- Campos de `WashContext`: `playerId`, `dimensionKey`, `worldKey`, `medium`, `hasBoots`, `hasLeggings`, `armorCheck`, `swimming`, `baseFraction`.
  - Ayudantes: `isCleanWater()`, `hasLegArmor()`.
  - `WashContext.Medium`: `WATER_WALK = 1`, `WATER_SWIM = 2`, `CAULDRON = 3`, `LAVA = 4`, `FIRE = 5`, `SNOW = 6`, `POWDER_SNOW = 7`.
- `WashDecision(boolean cancelled, double multiplier)`:
  - Los multiplicadores no finitos o `<= 0.0` se normalizan como cancelación (`cancelled = true, multiplier = 0.0`).
  - Los multiplicadores positivos se acotan a `WashDecision.Const.MAX_MULTIPLIER` (`1000.0`).
  - Constantes y fábrica: `WashDecision.Const.DEFAULT`, `WashDecision.Const.CANCEL`, `WashDecision.scale(multiplier)`.
  - Los hooks se ejecutan en orden de registro; la primera cancelación corta la ejecución y los multiplicadores se multiplican (acotados a `1000.0`).

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`:
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## Reglas de entorno (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — Registra una sobrescritura estática del multiplicador por bloque (acotada a `[0.0, 100.0]`). Las entradas se apilan por `blockId`; volver a registrar con el mismo `(owner, blockId)` reemplaza la entrada de ese propietario. Invalida inmediatamente la caché de bloques del servidor al registrar y al anular el registro.
- `registerGroundRule(Object owner, String id, GroundRule rule)` — Registra una regla dinámica de suelo evaluada **después** de la consulta a la caché estática sin contaminarla. Las reglas se encadenan secuencialmente actualizando `baseFactor` y `ModifierContext.baseGroundFactor()`. Los valores de retorno no finitos conservan el factor previo; los finitos se acotan a `[0.0, 100.0]`.
- `registerWaterRule(Object owner, String id, WaterRule rule)` — Registra una regla de clasificación de agua por bloque. Se evalúa en orden de registro; prevalece la última decisión distinta de `DEFAULT`. Devolver `null` conserva la decisión anterior.

### `WaterContext` y `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`.
- `WaterDecision(int mode, int waterColor)`:
  - `WaterDecision.Mode`: `DEFAULT = 0`, `CLEAN = 1`, `DIRTY = 2`.
  - Ayudantes y valores por defecto: `WaterDecision.Const.DEFAULT`, `WaterDecision.clean()`, `WaterDecision.dirty(int rgb)`.
  - `rgb` se enmascara con `0xffffff`.

## Ejemplo mínimo (servidor con mods)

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
