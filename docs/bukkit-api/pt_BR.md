# API de Plugin DirtyShoe para Bukkit / Spigot / Paper

<p align="center">
  <a href="en_US.md">English</a> | <a href="zh_CN.md">简体中文</a> | <a href="zh_TW.md">繁體中文</a> | <a href="ru_RU.md">Русский</a> | <a href="ja_JP.md">日本語</a> | <a href="es_ES.md">Español</a> | <b>Português (BR)</b> | <a href="de_DE.md">Deutsch</a> | <a href="fr_FR.md">Français</a> | <a href="ko_KR.md">한국어</a>
</p>

Versão da API: `1` (`DirtyShoeApi.Const.API_VERSION`).

O plugin `DirtyShoe-Bukkit` expõe o serviço compartilhado completo `DirtyShoeApi` por meio do `ServicesManager` do Bukkit, além de quatro eventos nativos do Bukkit em `io.github.bingkkni.dirtyshoe.bukkit.event`.

Para a referência completa de `DirtyShoeApi`, `SoilActions`, `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`, snapshots e códigos de status, consulte [public-api/pt_BR.md](../public-api/pt_BR.md).

## Configuração de Dependências

No `plugin.yml` do seu plugin, declare `DirtyShoe` como dependência (ou dependência opcional):

```yaml
softdepend: [DirtyShoe]
```

## Acessando `DirtyShoeApi`

`DirtyShoePlugin` registra `DirtyShoeApi.class` em `onEnable()` com `ServicePriority.Normal` e remove o registro automaticamente em `onDisable()`.

```java
import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

RegisteredServiceProvider<DirtyShoeApi> provider =
    Bukkit.getServicesManager().getRegistration(DirtyShoeApi.class);
DirtyShoeApi api = provider == null ? null : provider.getProvider();
```

### Limpeza Automática por Proprietário

Sempre passe a instância do seu `Plugin` como parâmetro `owner` ao registrar modificadores, hooks, listeners ou regras de ambiente. `DirtyShoePlugin` escuta `PluginDisableEvent` em `EventPriority.MONITOR` e chama automaticamente `api.unregisterOwner(event.getPlugin())`.

### Threads e Chaves de Mundo

- **Somente thread principal**: todas as chamadas de `DirtyShoeApi` e callbacks de eventos são executados na thread principal do Bukkit (`Bukkit.isPrimaryThread()`). Chamadas de API fora dessa thread lançam `IllegalStateException`.
- **`dimensionKey` vs `worldKey`**:
  - `dimensionKey` é uma chave semântica estável derivada de `World#getKey()` (ou recorrendo a `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end` com base em `World.Environment`).
  - `worldKey` é `world.getUID().toString()`, distinguindo de forma única múltiplos mundos que compartilham o mesmo ambiente (por exemplo, `world` e `world_event`).

## Eventos Nativos do Bukkit

Pacote: `io.github.bingkkni.dirtyshoe.bukkit.event`

Todos os eventos são disparados na thread principal do Bukkit e só são construídos/enviados quando há pelo menos um listener registrado.

### `DirtyShoeWashEvent` (Cancelável)

Disparado imediatamente antes de um jogador ser limpo por um meio de lavagem válido (após qualquer `WashHook` registrado via `DirtyShoeEvents#beforeWash`).

| Método | Retorno | Descrição |
| --- | --- | --- |
| `getPlayer()` | `Player` | Jogador em contato com o meio de lavagem. |
| `getContext()` | `WashContext` | Contexto somente leitura de meio, armadura e fração base (consulte [public-api/pt_BR.md](../public-api/pt_BR.md)). |
| `getMultiplier()` | `double` | Multiplicador de velocidade de lavagem (padrão `1.0`). |
| `setMultiplier(double)` | `void` | Ajusta a velocidade de lavagem. Valores não finitos ou `<= 0.0` são tratados como cancelamento da lavagem. Limitado ao máximo de `1000.0`. |
| `isCancelled()` | `boolean` | Indica se esta etapa de lavagem foi cancelada. |
| `setCancelled(boolean)` | `void` | Cancela ou restaura esta etapa de lavagem. |

### `DirtyShoeStateChangeEvent`

Disparado quando o estado autoritativo de sujeira ou clima de um jogador sofre uma mudança substancial (apenas a redução de ticks de contagem regressiva não o dispara).

| Método | Retorno | Descrição |
| --- | --- | --- |
| `getPlayer()` | `Player` | Jogador Bukkit afetado. |
| `getChange()` | `StateChange` | Snapshot imutável `previous`, snapshot `current` e código `cause` (`StateChange.Cause`). |

### `DirtyShoePlayerReadyEvent`

Disparado assim que os dados de sujeira de um jogador terminam de carregar e ficam prontos para consultas e alterações.

| Método | Retorno | Descrição |
| --- | --- | --- |
| `getPlayer()` | `Player` | Jogador Bukkit pronto. |
| `getSnapshot()` | `PlayerSnapshot` | Snapshot autoritativo do estado inicial. |

### `DirtyShoePlayerUnloadEvent`

Disparado após o descarregamento de uma sessão de jogador pronta (por exemplo, ao sair ou desligar o plugin).

| Método | Retorno | Descrição |
| --- | --- | --- |
| `getPlayerId()` | `UUID` | UUID do jogador descarregado. |
| `getPlayer()` | `Player` | Instância do jogador Bukkit se ainda puder ser resolvida, ou `null` quando já estiver offline. |

## Exemplo de Integração de Plugin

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
