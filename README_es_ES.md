<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <a href="README_zh_CN.md">简体中文</a> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <b>Español</b> | <a href="README_pt_BR.md">Português (BR)</a> | <a href="README_de_DE.md">Deutsch</a> | <a href="README_fr_FR.md">Français</a> | <a href="README_ko_KR.md">한국어</a>
</p>

**DirtyShoe** es un mod visual ligero e inmersivo con un plugin complementario opcional para **Bukkit / Spigot / Paper** que ofrece sincronización autoritativa por servidor en multijugador. Mientras caminas y exploras Minecraft, los pies, las piernas y la armadura de las piernas de tu personaje acumulan polvo y manchas de forma natural, transmitiendo una sensación real de viaje. Las manchas se pueden lavar en agua, nieve y otros elementos.

## Características

- **Suciedad natural en pies y piernas** — Al caminar y correr, el polvo se acumula gradualmente desde la planta de los pies hacia arriba tanto en la capa externa como en la interna de la skin, dando a tu personaje un aspecto curtido por el camino.
- **El terreno y el entorno importan** — El suelo rugoso, la grava, la arena, la tierra y el barro ensucian los pies y las piernas más rápido, mientras que el cristal, el hielo, los bloques esmaltados y otras superficies lisas se mantienen relativamente limpios. La lluvia y la humedad hacen que el polvo se adhiera con más facilidad, mientras que las dimensiones secas como el Nether y el End ralentizan mucho la acumulación.
- **Protección y memoria de la armadura** — Cuando llevas armadura, las botas y las grebas absorben primero la suciedad antes de que llegue a tu skin. Aunque te quites la armadura sucia y la guardes en un cofre, su progreso de suciedad se conserva y se restaura al volver a equiparla.
- **Limpieza natural y detalles de acción** — Caminar o nadar en agua limpia (incluidos calderos con agua), moverte sobre nieve o nieve polvo, o entrar en lava, fuego u hogueras encendidas elimina las manchas poco a poco. Saltar y aterrizar en seco sacude parte del polvo suelto. ¡Ten cuidado con el agua turbia de los pantanos y manglares, porque te mancha los pies en lugar de limpiarlos!
- **Efectos de humedad / sequedad y partículas de salpicadura** — Los entornos húmedos y secos muestran iconos de efecto de estado para indicar tu condición actual, y caminar estando húmedo genera sutiles partículas de salpicadura bajo los pies.
- **Altamente configurable** — Abre la pantalla de ajustes de DirtyShoe mediante Mod Menu (Fabric) o el botón de configuración del mod (Forge / NeoForge) para personalizar bloques, dimensiones, reglas de lluvia y entorno, biomas de agua sucia y multiplicadores por acción. El archivo `config.yml` del plugin complementario admite el mismo conjunto completo de reglas.
- **Multilenguaje y control del servidor** — Incluye 42 idiomas integrados. En multijugador, el servidor puede seguir el idioma de cada jugador (`follow_client`) o forzar el idioma del servidor (`server_only`), y opcionalmente exigir que los clientes tengan el mod instalado (`requireClientMod`).
- **Modo dual autoritativo en servidor y adaptativo en cliente** — Funciona en un jugador, servidores vanilla o con plugins sin mod, servidores con mods y servidores híbridos de mods + plugins. Los clientes vanilla sin mod pueden unirse directamente a servidores con mods, y quienes tengan DirtyShoe instalado verán en tiempo real la suciedad en los pies y piernas de los jugadores sin mod.
- **Plugin complementario Bukkit / Spigot / Paper** — `DirtyShoe-Bukkit` lleva la física autoritativa del servidor, sincronización, comandos y localización a servidores compatibles con Spigot / Paper / Bukkit 1.20+. Admite almacenamiento con `file`, `SQLite`, `H2`, `MySQL`, `MariaDB`, `PostgreSQL` y `MongoDB`; las bases de datos remotas permiten compartir datos entre redes de proxies (como BungeeCord), con notificaciones opcionales de `Redis` para acelerar el desbloqueo de concesiones entre servidores. También permite personalizar mensajes mediante `lang/<locale>.yml`.
- **Compatibilidad opcional con Extra Gore** — En Forge 1.20.1, si **Extra Gore 5.4** está instalado en el cliente, pisar manchas de sangre en el suelo mancha tus pies, piernas y armadura con sangre, que se puede lavar con los mismos métodos.
- **API pública para desarrolladores** — Tanto los servidores con mods como el plugin de Bukkit / Spigot / Paper ofrecen una API pública autoritativa del servidor para consultar instantáneas de estado, aplicar manchas de color, registrar modificadores dinámicos, interceptar eventos de lavado y sobrescribir reglas del terreno o del agua. Consulta la documentación más abajo.

## Modos de juego compatibles

- **Un jugador**: los datos de suciedad de la skin y la armadura se guardan en los archivos de tu mundo local y se restauran al reiniciar.
- **Unirse a un servidor vanilla / con plugins sin DirtyShoe**: el cliente simula la suciedad de forma local y guarda el progreso por servidor; el efecto visual solo es visible para ti.
- **Unirse a un servidor con mods / mundo anfitrión**: los cálculos físicos y ambientales los gestiona el servidor de forma autoritativa y se guardan en los archivos del mundo. **Los clientes vanilla sin mod pueden entrar directamente** (pueden usar los comandos `/dirtyshoe`, y su suciedad se rastrea en el servidor y se muestra en tiempo real a los jugadores con el mod instalado). Los clientes con DirtyShoe siguen la configuración del servidor y sincronizan la apariencia con todos en tiempo real. La sincronización entre versiones es compatible mediante ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge.
- **Desplegar el plugin Bukkit / Spigot / Paper**: coloca `DirtyShoe-Bukkit` en la carpeta `plugins/` para gestionar la suciedad en el servidor sin exigir el mod a los jugadores; los clientes con mod activan automáticamente la sincronización visual en vivo al conectarse.

DirtyShoe también es compatible con servidores híbridos de mods + plugins como Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo. Si encuentras algún problema (como desincronización de la suciedad o cierres al iniciar), abre un issue.

## Versiones compatibles

| Versión de Minecraft | Plataforma / Cargador |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Plugin Spigot / Paper / Bukkit (`DirtyShoe-Bukkit`) |

> Las versiones de Fabric requieren **Fabric API**.
> Las versiones heredadas (`1.8.9`, `1.12.2`, `1.16.5`) están archivadas en la rama `legacy` y solo reciben correcciones de errores críticos (por ejemplo, funciones rotas o cierres con otros mods).

## Comandos

- `/dirtyshoe` / `/dirtyshoe help` — Mostrar ayuda de comandos
- `/dirtyshoe current` — Ver el multiplicador actual, el estado de suciedad en armadura, cobertura/concentración por capa y el estado manual de humedad/sequedad
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — Activar, desactivar o restablecer la acumulación de suciedad en la armadura (`default` solo en el servidor)
- `/dirtyshoe set coverage [targets] <0%~100%>` — Ajustar manualmente la cobertura de suciedad
- `/dirtyshoe set concentration [targets] <0%~100%>` — Ajustar manualmente la concentración de suciedad
- `/dirtyshoe set effect [targets] <wet|dry> <segundos|infinity> [0~255] [hideParticles]` — Aplicar manualmente un efecto de humedad / sequedad (usa `clear` o `0` para quitarlo)
- `/dirtyshoe reload` — Recargar la configuración y los mensajes del servidor (servidor / consola)
- `/dirtyshoe status` — Ver el número de sesiones activas y clientes autenticados (solo consola de Bukkit)

Cuando **Extra Gore 5.4** está instalado en Forge 1.20.1 y el entorno actual lo permite, también están disponibles dos comandos locales de manchas de sangre:

- `/dirtyshoe set bloodcoverage <0%~100%>` — Ajustar manualmente la cobertura local de manchas de sangre
- `/dirtyshoe set bloodconcentration <0%~100%>` — Ajustar manualmente la concentración local de manchas de sangre

> Especificar `[targets]` (nombre de jugador en línea o selector como `@a`, `@p`, `@r`, `@s`) requiere el permiso `.others` correspondiente o privilegios de consola/administrador.

### Permisos

| Nodo | Por defecto | Descripción |
| --- | --- | --- |
| `dirtyshoe.*` | OP | Todos los permisos de DirtyShoe |
| `dirtyshoe.help` | Todos | Ver la ayuda de `/dirtyshoe` |
| `dirtyshoe.current` | Todos | Ver `/dirtyshoe current` |
| `dirtyshoe.armorcheck` | OP | Cambiar tu propia opción de suciedad en armadura |
| `dirtyshoe.set` | OP | Ajustar tu propia cobertura y concentración de suciedad |
| `dirtyshoe.effect` | OP | Ajustar tu propio estado manual de humedad / sequedad |
| `dirtyshoe.reload` | OP | Ejecutar `/dirtyshoe reload` |
| `dirtyshoe.armorcheck.others` | OP | Cambiar la opción de suciedad en armadura de otros jugadores |
| `dirtyshoe.set.others` | OP | Cambiar la cobertura y concentración de suciedad de otros jugadores |
| `dirtyshoe.effect.others` | OP | Cambiar el estado manual de humedad / sequedad de otros jugadores |

## API para desarrolladores

- **API del núcleo y servidor con mods**: [docs/public-api/es_ES.md](docs/public-api/es_ES.md) — `DirtyShoeApiProvider`, instantáneas, `SoilActions`, manchas de color `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents` y `EnvironmentRegistry`.
- **API del plugin Bukkit / Spigot / Paper**: [docs/bukkit-api/es_ES.md](docs/bukkit-api/es_ES.md) — búsqueda mediante `ServicesManager`, limpieza automática del propietario al desactivar el plugin y eventos nativos de Bukkit.

## Descarga e instalación

Descarga los archivos JAR compilados del mod y del plugin en [Releases](https://github.com/BingKKni/DirtyShoe/releases). Coloca los JAR del mod en tu carpeta `mods`, o coloca `DirtyShoe-Bukkit` en la carpeta `plugins` de tu servidor, y ya estarás listo para jugar.
