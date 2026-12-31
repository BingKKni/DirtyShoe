# API Pública de Servidor do DirtyShoe

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <b>Português (BR)</b> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

Versão da API: `1` (`DirtyShoeApi.Const.API_VERSION`).

Este documento descreve a API compartilhada com autoridade do servidor do DirtyShoe (`io.github.bingkkni.dirtyshoe.api.*`), disponível em todos os servidores modernos com mods (**Fabric**, **NeoForge** e **Forge**) e no plugin de **Bukkit / Spigot / Paper**. Para busca de serviço específica do Bukkit, limpeza automática de plugin e eventos nativos do Bukkit, consulte [bukkit-api/pt_BR.md](../bukkit-api/pt_BR.md).

## Contratos Principais

- **Somente na thread principal do servidor**: todos os métodos de `DirtyShoeApi`, `DirtyShoeApiProvider`, seus registros e `Registration#close()` (quando ativo) devem ser chamados na thread principal do servidor. Chamar de outra thread lança `IllegalStateException`.
- **Ciclo de vida baseado em proprietário**: todo registro recebe um objeto `owner` não nulo comparado por identidade de referência (`==`). Guarde sempre seus identificadores `Registration` ou chame `api.unregisterOwner(owner)` durante o desligamento/recarregamento. (No Bukkit / Paper, passar a instância de `Plugin` habilita a limpeza automática em `PluginDisableEvent`.)
- **Identificadores idempotentes**: `Registration` implementa `AutoCloseable`. Chamar `close()` mais de uma vez — ou em um identificador já substituído/inativo — é uma operação nula segura e nunca remove um registro mais novo.
- **Não requer handshake do cliente**: `state(playerId)` e `actions()` funcionam para qualquer jogador real online que esteja carregado e gravável — incluindo clientes vanilla sem mods.
- **Proteção contra reentrância**: chamar qualquer método de alteração em `SoilActions` dentro de um hook pré-física (`ModifierProvider`, `GroundRule`, `WaterRule` ou `WashHook`) retorna `ActionResult.Status.REENTRANT` sem modificar o estado.
- **Isolamento de exceções**: exceções não verificadas lançadas por callbacks ou listeners registrados são capturadas e registradas em log; elas não abortam a simulação do jogador nem afetam outras integrações.
- **Proteção de profundidade de eventos**: disparos aninhados de eventos posteriores (`onStateChanged`, `onPlayerReady`, `onPlayerUnload`) são limitados à profundidade `4`. Eventos de mudança de estado são enfileirados e entregues em ordem FIFO para que os listeners nunca observem revisões invertidas.
- **Custo zero em repouso**: snapshots de linha de base não são construídos a menos que exista pelo menos um listener de mudança de estado registrado; regras de água não são consultadas por bloco a menos que exista pelo menos uma `WaterRule` registrada.
- **Estado fechado**: após o servidor parar, `api.isOpen()` retorna `false`, novos registros retornam um identificador inativo (`isActive() == false`), consultas retornam `StateResult.Status.CLOSED` e alterações retornam `ActionResult.Status.CLOSED`.

## Obtendo a API

### Servidores com Mods (Fabric / NeoForge / Forge)

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApiProvider;
import net.minecraft.server.MinecraftServer;

DirtyShoeApi api = DirtyShoeApiProvider.get(server);
if (api != null && api.isOpen() && api.apiVersion() == DirtyShoeApi.Const.API_VERSION) {
    // Ready to use on the server main thread
}
```

- `DirtyShoeApiProvider.get(MinecraftServer server)` retorna `null` quando `server` é `null`, o DirtyShoe ainda não foi inicializado ou o servidor foi encerrado.
- Lança `IllegalStateException` se chamado fora de `server.isSameThread()`.

### Servidores Bukkit / Spigot / Paper

Obtenha `DirtyShoeApi` por meio do `ServicesManager` do Bukkit. Consulte [bukkit-api/pt_BR.md](../bukkit-api/pt_BR.md).

## Interface de Entrada: `DirtyShoeApi`

Pacote: `io.github.bingkkni.dirtyshoe.api`

| Método | Retorno | Descrição |
| --- | --- | --- |
| `apiVersion()` | `int` | Retorna `DirtyShoeApi.Const.API_VERSION` (`1`). |
| `isOpen()` | `boolean` | Retorna `true` enquanto a instância do servidor subjacente estiver ativa. |
| `state(UUID playerId)` | `StateResult` | Consulta o snapshot imutável e autoritativo de um jogador online. |
| `actions()` | `SoilActions` | Alterações ativas de sujeira, armadura, manchas coloridas e clima manual. |
| `modifiers()` | `ModifierRegistry` | Modificadores sem estado por tick e modificadores com escopo de sessão. |
| `events()` | `DirtyShoeEvents` | Hooks de pré-lavagem e listeners de ciclo de vida/mudança de estado. |
| `environment()` | `EnvironmentRegistry` | Sobrescritas estáticas de fator de solo, regras dinâmicas de solo e regras de classificação de água. |
| `unregisterOwner(Object owner)` | `int` | Remove todos os registros pertencentes a `owner` (por `==`) e retorna quantos foram removidos. |

## Consultas de Estado (`io.github.bingkkni.dirtyshoe.api.state`)

### `StateResult(int status, PlayerSnapshot snapshot)`

- Auxiliar: `isReady()` retorna `status == Status.READY && snapshot != null`.
- `StateResult.Status`:
  - `READY = 0` — O snapshot é válido e atual.
  - `LOADING = 1` — A sessão do jogador ainda está carregando de forma assíncrona.
  - `OFFLINE = 2` — O jogador está offline ou não é um jogador real (ou `playerId == null`).
  - `FROZEN = 3` — A sessão perdeu sua concessão de armazenamento e está congelada.
  - `DEAD = 4` — O jogador está morto aguardando renascimento.
  - `CLOSED = 5` — A instância da API do servidor está fechada.

### `PlayerSnapshot`

| Campo | Tipo | Descrição |
| --- | --- | --- |
| `playerId` | `UUID` | UUID do jogador. |
| `revision` | `long` | Contador monotônico de revisão da sessão. |
| `gameTick` | `long` | Contador de ticks de simulação do servidor. |
| `dimensionKey` | `String` | ID semântico da dimensão (ex.: `minecraft:overworld`). |
| `worldKey` | `String` | Identificador do mundo (igual ao ID da dimensão em servidores com mods; UUID do mundo no Bukkit). |
| `authenticated` | `boolean` | `true` se o cliente concluiu um handshake de protocolo compatível. |
| `armorCheck` | `boolean` | Sinalizador efetivo de proteção da armadura contra sujeira para este jogador. |
| `hasBoots` / `hasLeggings` | `boolean` | Indica se botas / calças estão equipadas. |
| `bootsAvailable` / `leggingsAvailable` | `boolean` | Indica se as camadas de armadura equipadas estão carregadas e graváveis. |
| `inner` / `outer` | `LayerSnapshot` | Estatísticas das camadas interna e externa da skin. |
| `boots` / `leggings` | `LayerSnapshot` | Estatísticas anuláveis das camadas de armadura (`null` quando ausentes ou indisponíveis). |
| `exposedCoverage` | `double` | Cobertura dos pixels das pernas atualmente expostos (`0.0`–`1.0`). |
| `exposedConcentration` | `double` | Concentração média nos pixels expostos sujos (`0.0`–`1.0`). |
| `bodyCoverage` | `double` | Cobertura geral das pernas (`0.0`–`1.0`). |
| `groundFactor` | `double` | Fator de solo efetivo do último passo de simulação. |
| `currentMultiplier` | `double` | Multiplicador combinado de acúmulo de poeira do último passo. |
| `climate` | `ClimateSnapshot` | Estado climático atual automático, manual, com escopo e efetivo. |

### `LayerSnapshot`

`validPixels` (`int`), `dirtyPixels` (`int`), `coverage` (`double`), `concentration` (`double`), `totalDepth` (`double`), `looseDepth` (`double`), `averageTint` (`int`, RGB ou `-1` quando limpo).

### `ClimateSnapshot`

`automaticWet` (`double`), `automaticDry` (`double`), `manualWetLevel` (`int`), `manualWetRemaining` (`double`), `manualDryLevel` (`int`), `manualDryRemaining` (`double`), `scopedWet` (`double`), `scopedDry` (`double`), `effectiveWet` (`double`), `effectiveDry` (`double`), `effectiveWetLevel` (`int`), `effectiveDryLevel` (`int`), `moist` (`boolean`).

## Ações (`io.github.bingkkni.dirtyshoe.api.action`)

### `ActionResult(int status, boolean changed, long revision)`

- Auxiliar: `isSuccess()` retorna `status == Status.APPLIED || status == Status.UNCHANGED`.
- `ActionResult.Status`:
  - `APPLIED = 0` — A alteração entrou em vigor.
  - `UNCHANGED = 1` — Chamada válida, mas o estado já correspondia à solicitação (idempotente).
  - `INVALID_ARGUMENT = 2` — Parâmetro nulo ou fora do intervalo.
  - `NO_STAIN = 3` — O alvo não possui mancha existente para ajustar (ex.: `setConcentration` quando limpo).
  - `LOADING = 4` — Os dados do jogador ainda estão carregando de forma assíncrona.
  - `OFFLINE = 5` — O jogador está offline ou não é um jogador real.
  - `FROZEN = 6` — A sessão perdeu sua concessão de armazenamento e está congelada.
  - `DEAD = 7` — O jogador está morto.
  - `ARMOR_UNAVAILABLE = 8` — A camada de armadura alvo está carregando ou indisponível.
  - `REENTRANT = 9` — Chamado de dentro de um hook pré-física.
  - `CLOSED = 10` — A instância da API do servidor está fechada.

### `SoilActions`

| Método | Descrição |
| --- | --- |
| `setCoverage(UUID playerId, double ratio)` | Define a cobertura efetiva da camada (`ratio` em `[0.0, 1.0]`). |
| `setConcentration(UUID playerId, double ratio)` | Ajusta a concentração média das manchas existentes (`ratio` em `[0.0, 1.0]`). Retorna `NO_STAIN` se limpo. |
| `clearSkin(UUID playerId)` | Limpa manchas nas camadas interna/externa da skin e orçamentos pendentes de poeira/mancha. |
| `clearArmor(UUID playerId)` | Limpa sujeira nas botas e calças atualmente equipadas. |
| `clearSlot(UUID playerId, int slotKind)` | Limpa um espaço de armadura (`SlotKind.BOOTS = 0`, `SlotKind.LEGGINGS = 1`). |
| `clearAll(UUID playerId)` | Limpa tanto a skin quanto a armadura equipada disponível. |
| `applyStain(UUID playerId, StainSpec spec)` | Aplica manchas coloridas autoritativas do servidor ponderadas pelo contato das pernas com o solo. Isolado de manchas de sangue exclusivas do cliente. |
| `setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Define o efeito manual de umidade (`level` em `0..255`; `seconds == 0` limpa). |
| `clearWetEffect(UUID playerId)` | Limpa o efeito manual de umidade. |
| `setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles)` | Define o efeito manual de secura (`level` em `0..255`; `seconds == 0` limpa). |
| `clearDryEffect(UUID playerId)` | Limpa o efeito manual de secura. |
| `setArmorOverride(UUID playerId, int override)` | Define o modo de sujeira de armadura por jogador: `ArmorOverride.FOLLOW = 0`, `ENABLE = 1`, `DISABLE = 2`. |

### `StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask)`

Normalização canônica aplicada pelo construtor do record:
- `rgb` é mascarado com `StainSpec.Const.RGB_MASK` (`0xffffff`).
- `hits` é limitado a `[0, 4096]` (`StainSpec.Const.MAX_HITS`).
- `maxHeight` é limitado a `[0.0, 12.0]` (`StainSpec.Const.MAX_HEIGHT`; valores não finitos assumem `12.0`).
- `targetMask` usa flags de bit de `StainSpec.TargetMask`:
  - `EXPOSED = 0` — Aplica no pixel visível mais externo (recusa com `ARMOR_UNAVAILABLE` se `armorCheck` estiver ativado e qualquer espaço equipado ainda estiver carregando/indisponível).
  - `SKIN = 1` — Camada de skin atualmente visível.
  - `BOOTS = 2` — Camada de botas atualmente equipada.
  - `LEGGINGS = 4` — Camada de calças atualmente equipada.
  - `ALL_ACTIVE = SKIN | BOOTS | LEGGINGS`.
  - Bits desconhecidos da máscara recaem para `EXPOSED`.
- `floating`: `true` deposita poeira solta que pode ser sacudida em pousos secos; `false` deposita uma mancha firmemente fixada.

## Modificadores (`io.github.bingkkni.dirtyshoe.api.modifier`)

### `ModifierRegistry`

- `register(Object owner, String id, ModifierProvider provider)` — Registra um provedor sem estado por tick. Registrar novamente o mesmo `(owner, id)` substitui a entrada anterior.
- `attach(Object owner, UUID playerId, String id, ModifierSet modifiers)` — Anexa um modificador não persistente à sessão ativa atual do jogador. Invalida automaticamente ao desconectar, morrer, substituir a sessão ou encerrar o servidor. Retorna um identificador inativo se o jogador não estiver pronto e gravável no momento.

### `ModifierProvider`

`@FunctionalInterface` — `ModifierSet evaluate(ModifierContext context)`. Retornar `null` é tratado como nenhuma modificação.

### `ModifierContext`

`playerId`, `dimensionKey`, `worldKey`, `x`, `y`, `z`, `onGround`, `sprinting`, `swimming`, `crouching`, `inWater`, `hasBoots`, `hasLeggings`, `baseGroundFactor`.

### `ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry)`

- `walkDirt`: finito, limitado a `[0.0, 100.0]` (não finito assume `1.0`).
- `dirtyWaterStain`: finito, limitado a `[0.0, 1000.0]` (não finito assume `1.0`).
- `scopedWet`: finito, limitado a `[0.0, 63.75]` (`255 * 0.25`; não finito assume `0.0`).
- `scopedDry`: finito, limitado a `[0.0, 1.0]` (não finito assume `0.0`).
- Semântica de combinação: `walkDirt` e `dirtyWaterStain` se multiplicam entre todos os provedores ativos e modificadores com escopo (produto limitado ao limite superior); `scopedWet` e `scopedDry` usam o maior valor.
- Auxiliares de fábrica: `ModifierSet.dirtRate(multiplier)`, `ModifierSet.walkDirt(multiplier)`, `ModifierSet.wetBonus(wet)`, `ModifierSet.wetLevel(level)`, `ModifierSet.dryBonus(dry)`, `ModifierSet.dryLevel(level)` e `ModifierSet.Const.NONE`.

## Eventos e Hooks de Lavagem (`io.github.bingkkni.dirtyshoe.api.event`)

### `DirtyShoeEvents`

- `beforeWash(Object owner, WashHook hook)` — Hook de interceptação/escala antes da lavagem.
- `onStateChanged(Object owner, Consumer<StateChange> listener)` — Disparado em alterações substantivas de estado autoritativo ou efeitos manuais (ignora reduções puras de contagem regressiva por tick).
- `onPlayerReady(Object owner, Consumer<UUID> listener)` — Disparado assim que os dados de sujeira de um jogador terminam de carregar.
- `onPlayerUnload(Object owner, Consumer<UUID> listener)` — Disparado após a remoção de uma sessão pronta do jogador.

### `WashHook`, `WashContext` e `WashDecision`

- `WashHook#decide(WashContext context)` só é avaliado quando o jogador entra de fato em contato com um meio de lavagem válido. Retornar `null` mantém o multiplicador inalterado.
- Campos de `WashContext`: `playerId`, `dimensionKey`, `worldKey`, `medium`, `hasBoots`, `hasLeggings`, `armorCheck`, `swimming`, `baseFraction`.
  - Auxiliares: `isCleanWater()`, `hasLegArmor()`.
  - `WashContext.Medium`: `WATER_WALK = 1`, `WATER_SWIM = 2`, `CAULDRON = 3`, `LAVA = 4`, `FIRE = 5`, `SNOW = 6`, `POWDER_SNOW = 7`.
- `WashDecision(boolean cancelled, double multiplier)`:
  - Multiplicadores não finitos ou `<= 0.0` são normalizados como cancelamento (`cancelled = true, multiplier = 0.0`).
  - Multiplicadores positivos são limitados a `WashDecision.Const.MAX_MULTIPLIER` (`1000.0`).
  - Constantes e fábrica: `WashDecision.Const.DEFAULT`, `WashDecision.Const.CANCEL`, `WashDecision.scale(multiplier)`.
  - Os hooks executam na ordem de registro; o primeiro cancelamento interrompe a cadeia e os multiplicadores se multiplicam (limitados a `1000.0`).

### `StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause)`

`StateChange.Cause`:
- `PHYSICS = 1`
- `API = 2`
- `COMMAND = 3`
- `DEATH = 4`
- `RESPAWN = 5`
- `ARMOR = 6`
- `CONFIG = 7`

## Regras de Ambiente (`io.github.bingkkni.dirtyshoe.api.environment`)

### `EnvironmentRegistry`

- `registerGroundFactor(Object owner, String blockId, double factor)` — Registra uma sobrescrita estática do multiplicador por bloco (limitada a `[0.0, 100.0]`). As entradas são empilhadas por `blockId`; registrar novamente com o mesmo `(owner, blockId)` substitui a entrada desse proprietário. Invalida imediatamente o cache de blocos do servidor ao registrar e ao remover.
- `registerGroundRule(Object owner, String id, GroundRule rule)` — Registra uma regra dinâmica de solo avaliada **após** a consulta ao cache estático sem poluí-lo. As regras se encadeiam sequencialmente com `baseFactor` e `ModifierContext.baseGroundFactor()` atualizados. Valores de retorno não finitos preservam o fator anterior; valores finitos são limitados a `[0.0, 100.0]`.
- `registerWaterRule(Object owner, String id, WaterRule rule)` — Registra uma regra de classificação de água por bloco. Avaliada na ordem de registro; vence a última decisão diferente de `DEFAULT`. Retornar `null` mantém a decisão anterior.

### `WaterContext` e `WaterDecision`

- `WaterContext(String dimensionKey, String worldKey, int blockX, int blockY, int blockZ, boolean defaultDirty, int defaultWaterColor)`.
- `WaterDecision(int mode, int waterColor)`:
  - `WaterDecision.Mode`: `DEFAULT = 0`, `CLEAN = 1`, `DIRTY = 2`.
  - Auxiliares e padrões: `WaterDecision.Const.DEFAULT`, `WaterDecision.clean()`, `WaterDecision.dirty(int rgb)`.
  - `rgb` é mascarado com `0xffffff`.

## Exemplo Mínimo (Servidor com Mods)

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
