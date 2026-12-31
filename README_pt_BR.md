<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <a href="README_zh_CN.md">简体中文</a> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <a href="README_es_ES.md">Español</a> | <b>Português (BR)</b> | <a href="README_de_DE.md">Deutsch</a> | <a href="README_fr_FR.md">Français</a> | <a href="README_ko_KR.md">한국어</a>
</p>

**DirtyShoe** é um mod visual leve e imersivo com um plugin complementar opcional para **Bukkit / Spigot / Paper** que oferece sincronização autoritativa pelo servidor no multijogador. Conforme você caminha e explora o Minecraft, os pés, as pernas e a armadura das pernas do seu personagem acumulam poeira e manchas naturalmente, passando uma sensação real de jornada. As manchas podem ser lavadas em água, neve e muito mais.

## Recursos

- **Sujeira natural nos pés e pernas** — Ao caminhar e correr, a poeira sobe gradualmente da sola dos pés pelas camadas externa e interna da skin, deixando o personagem com aparência de quem percorreu longos caminhos.
- **O terreno e o ambiente fazem diferença** — Chão áspero, cascalho, areia, terra e lama sujam os pés e as pernas mais rápido, enquanto vidro, gelo, blocos vitrificados e outras superfícies lisas permanecem relativamente limpos. Chuva e ambientes úmidos fazem a poeira grudar com mais facilidade, já dimensões secas como o Nether e o End reduzem bastante o acúmulo.
- **Proteção e memória da armadura** — Ao usar armadura, botas e calças retêm a sujeira primeiro antes que ela chegue à skin. Mesmo se você tirar a armadura suja e guardá-la em um baú, o progresso de sujeira é preservado e restaurado quando você a equipar novamente.
- **Limpeza natural e detalhes de ação** — Caminhar ou nadar em água limpa (incluindo caldeirões com água), andar pela neve ou neve fofa, ou pisar em lava, fogo ou fogueiras acesas remove as manchas gradualmente. Pular e aterrissar seco sacode um pouco da poeira solta. Cuidado com a água turva dos pântanos e manguezais, pois ela suja os pés em vez de limpar!
- **Efeitos de umidade / secura e partículas de respingo** — Ambientes úmidos e secos exibem ícones de efeito de estado indicando sua condição atual, e caminhar enquanto está úmido gera partículas discretas de respingo sob os pés.
- **Altamente configurável** — Abra a tela de configurações do DirtyShoe pelo Mod Menu (Fabric) ou pelo botão de configuração do mod (Forge / NeoForge) para personalizar blocos, dimensões, regras de chuva e ambiente, biomas de água suja e multiplicadores por ação. O `config.yml` do plugin complementar oferece o mesmo conjunto completo de regras.
- **Multilíngue e controle do servidor** — Inclui 42 idiomas integrados. No multijogador, o servidor pode seguir o idioma de cada jogador (`follow_client`) ou forçar o idioma do servidor (`server_only`), e pode exigir opcionalmente que os clientes instalem o mod (`requireClientMod`).
- **Modo duplo autoritativo no servidor e adaptativo no cliente** — Funciona no um jogador, em servidores vanilla ou com plugins sem o mod, em servidores com mods e em servidores híbridos de mods + plugins. Clientes vanilla sem o mod podem entrar diretamente em servidores com mods, e jogadores com DirtyShoe veem em tempo real a sujeira nos pés e pernas dos jogadores sem o mod.
- **Plugin complementar Bukkit / Spigot / Paper** — O `DirtyShoe-Bukkit` traz física autoritativa no servidor, sincronização, comandos e localização para servidores compatíveis com Spigot / Paper / Bukkit 1.20+. Suporta os backends de armazenamento `file`, `SQLite`, `H2`, `MySQL`, `MariaDB`, `PostgreSQL` e `MongoDB`; bancos de dados remotos permitem compartilhar dados entre redes proxy (como BungeeCord), com notificações opcionais de `Redis` para acelerar o desbloqueio de leases entre servidores. Também há suporte a substituições de mensagens via `lang/<locale>.yml`.
- **Compatibilidade opcional com Extra Gore** — No Forge 1.20.1, com o **Extra Gore 5.4** instalado no cliente, pisar em poças de sangue no chão mancha seus pés, pernas e armadura de sangue, que pode ser lavado da mesma forma.
- **API pública para desenvolvedores** — Tanto servidores com mods quanto o plugin Bukkit / Spigot / Paper oferecem uma API pública autoritativa do servidor para consultar snapshots de estado, aplicar manchas coloridas, registrar modificadores dinâmicos, interceptar eventos de limpeza e sobrescrever regras de solo ou água. Veja a documentação abaixo.

## Modos de jogo suportados

- **Um jogador**: os dados de sujeira da skin e da armadura são salvos nos arquivos do mundo local e restaurados ao reiniciar.
- **Entrar em um servidor vanilla / com plugins sem DirtyShoe**: o cliente simula a sujeira localmente e salva o progresso por servidor; o visual aparece apenas para você.
- **Entrar em um servidor com mods / mundo hospedado**: os cálculos físicos e ambientais são gerenciados de forma autoritativa pelo servidor e salvos nos arquivos do mundo. **Clientes vanilla sem o mod podem entrar diretamente** (podem usar comandos `/dirtyshoe`, e a sujeira é rastreada pelo servidor e vista em tempo real por quem tem o mod). Clientes com DirtyShoe seguem a configuração do servidor e sincronizam o visual com todos em tempo real. A sincronização entre versões é suportada via ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge.
- **Usar o plugin Bukkit / Spigot / Paper**: coloque o `DirtyShoe-Bukkit` na pasta `plugins/` para gerenciar os dados de sujeira no servidor sem exigir que os jogadores instalem o mod; clientes com o mod ativam automaticamente a sincronização visual ao vivo ao entrar.

O DirtyShoe também suporta servidores híbridos de mods + plugins como Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo. Se encontrar qualquer problema (como dessincronização da sujeira ou travamentos ao iniciar), abra uma issue.

## Versões suportadas

| Versão do Minecraft | Plataforma / Loader |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Plugin Spigot / Paper / Bukkit (`DirtyShoe-Bukkit`) |

> As versões Fabric exigem **Fabric API**.
> Versões legadas (`1.8.9`, `1.12.2`, `1.16.5`) estão arquivadas na branch `legacy` e recebem apenas correções críticas de bugs (como falhas graves de funcionamento ou crashes com outros mods).

## Comandos

- `/dirtyshoe` / `/dirtyshoe help` — Exibe a ajuda dos comandos
- `/dirtyshoe current` — Exibe o multiplicador atual, o estado da sujeira na armadura, cobertura/concentração por camada e o status manual de Úmido/Seco
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — Ativa, desativa ou restaura o padrão de sujeira na armadura (`default` apenas no servidor)
- `/dirtyshoe set coverage [targets] <0%~100%>` — Ajusta manualmente a cobertura da sujeira
- `/dirtyshoe set concentration [targets] <0%~100%>` — Ajusta manualmente a concentração da sujeira
- `/dirtyshoe set effect [targets] <wet|dry> <segundos|infinity> [0~255] [hideParticles]` — Aplica manualmente um efeito de Úmido / Seco (use `clear` ou `0` para remover)
- `/dirtyshoe reload` — Recarrega a configuração e as mensagens do servidor (servidor / console)
- `/dirtyshoe status` — Exibe a contagem de sessões ativas e clientes autenticados (somente console do Bukkit)

Quando o **Extra Gore 5.4** está instalado no Forge 1.20.1 e permitido pelo ambiente atual, dois comandos locais de manchas de sangue também ficam disponíveis:

- `/dirtyshoe set bloodcoverage <0%~100%>` — Ajusta manualmente a cobertura local de manchas de sangue
- `/dirtyshoe set bloodconcentration <0%~100%>` — Ajusta manualmente a concentração local de manchas de sangue

> Especificar `[targets]` (nome de jogador online ou seletor como `@a`, `@p`, `@r`, `@s`) exige a permissão `.others` correspondente ou privilégios de console/administrador.

### Permissões

| Permissão | Padrão | Descrição |
| --- | --- | --- |
| `dirtyshoe.*` | OP | Todas as permissões do DirtyShoe |
| `dirtyshoe.help` | Todos | Ver a ajuda de `/dirtyshoe` |
| `dirtyshoe.current` | Todos | Ver `/dirtyshoe current` |
| `dirtyshoe.armorcheck` | OP | Alternar sua própria configuração de sujeira na armadura |
| `dirtyshoe.set` | OP | Definir sua própria cobertura e concentração de sujeira |
| `dirtyshoe.effect` | OP | Definir seu próprio status manual de Úmido / Seco |
| `dirtyshoe.reload` | OP | Executar `/dirtyshoe reload` |
| `dirtyshoe.armorcheck.others` | OP | Alterar a configuração de sujeira na armadura de outros jogadores |
| `dirtyshoe.set.others` | OP | Alterar a cobertura e concentração de sujeira de outros jogadores |
| `dirtyshoe.effect.others` | OP | Alterar o status manual de Úmido / Seco de outros jogadores |

## API para desenvolvedores

- **API do núcleo e servidor com mods**: [docs/public-api/pt_BR.md](docs/public-api/pt_BR.md) — `DirtyShoeApiProvider`, snapshots, `SoilActions`, manchas coloridas `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents` e `EnvironmentRegistry`.
- **API do plugin Bukkit / Spigot / Paper**: [docs/bukkit-api/pt_BR.md](docs/bukkit-api/pt_BR.md) — consulta via `ServicesManager`, limpeza automática do proprietário ao desativar o plugin e eventos nativos do Bukkit.

## Download e instalação

Baixe os JARs compilados do mod e do plugin em [Releases](https://github.com/BingKKni/DirtyShoe/releases). Coloque os JARs do mod na pasta `mods`, ou coloque o `DirtyShoe-Bukkit` na pasta `plugins` do servidor, e pronto para jogar.
