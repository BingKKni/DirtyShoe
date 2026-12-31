<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <a href="README_zh_CN.md">简体中文</a> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <a href="README_es_ES.md">Español</a> | <a href="README_pt_BR.md">Português (BR)</a> | <a href="README_de_DE.md">Deutsch</a> | <b>Français</b> | <a href="README_ko_KR.md">한국어</a>
</p>

**DirtyShoe** est un mod visuel léger et immersif accompagné d'un plugin optionnel **Bukkit / Spigot / Paper** assurant une synchronisation autoritative côté serveur en multijoueur. Au fil de vos explorations dans Minecraft, les pieds, les jambes et l'armure de jambes de votre personnage accumulent naturellement poussière et taches, offrant un véritable sentiment de voyage. Les salissures peuvent être nettoyées dans l'eau, la neige et par d'autres moyens.

## Fonctionnalités

- **Salissures naturelles des pieds et des jambes** — En marchant et en courant, la poussière s'accumule progressivement depuis la plante des pieds vers le haut, sur les couches externe et interne du skin, donnant à votre personnage un air de voyageur aguerri.
- **L'influence du terrain et de l'environnement** — Les sols rugueux, le gravier, le sable, la terre et la boue salissent vos pieds et vos jambes plus rapidement, tandis que le verre, la glace, les blocs émaillés et autres surfaces lisses restent relativement propres. La pluie et l'humidité font adhérer la poussière plus facilement, alors que les dimensions sèches comme le Nether et l'End ralentissent fortement l'accumulation.
- **Protection et mémoire de l'armure** — Lorsque vous portez une armure, les bottes et les jambières absorbent la saleté avant qu'elle n'atteigne votre skin. Même si une armure sale est retirée et rangée dans un coffre, son niveau de salissure est conservé et restauré dès que vous la rééquipez.
- **Nettoyage naturel et détails d'action** — Marcher ou nager dans l'eau claire (y compris les chaudrons remplis d'eau), traverser la neige ou la neige poudreuse, ou marcher dans la lave, le feu ou un feu de camp allumé retire progressivement les taches. Sauter et atterrir à sec secoue une partie de la poussière volatile. Méfiez-vous toutefois de l'eau trouble des marais et de la mangrove, qui salit vos pieds au lieu de les laver !
- **Effets Humide / Sec et particules d'éclaboussure** — Les environnements humides et secs affichent des icônes d'effet de statut pour indiquer votre état actuel, et marcher en étant humide génère de légères particules d'éclaboussure sous vos pieds.
- **Hautement configurable** — Ouvrez l'écran des paramètres de DirtyShoe via Mod Menu (Fabric) ou le bouton de configuration du mod (Forge / NeoForge) pour personnaliser les blocs, les dimensions, les règles de pluie et d'environnement, les biomes d'eau sale et les multiplicateurs d'action. Le fichier `config.yml` du plugin compagnon prend en charge le même ensemble complet de règles.
- **Multilingue et contrôle serveur** — Inclut 42 langues intégrées. En multijoueur, les serveurs peuvent suivre la langue de chaque joueur (`follow_client`) ou imposer la langue du serveur (`server_only`), et exiger si besoin que les clients installent le mod (`requireClientMod`).
- **Double mode serveur autoritatif et client adaptatif** — Fonctionne en solo, sur les serveurs vanilla ou à plugins sans mod, sur les serveurs moddés et sur les serveurs hybrides mods + plugins. Les clients vanilla non moddés peuvent rejoindre directement un serveur moddé, et les joueurs équipés de DirtyShoe voient en temps réel la saleté sur les pieds et les jambes des joueurs sans mod.
- **Plugin compagnon Bukkit / Spigot / Paper** — `DirtyShoe-Bukkit` apporte la physique autoritative côté serveur, la synchronisation, les commandes et la localisation aux serveurs compatibles Spigot / Paper / Bukkit 1.20+. Il prend en charge les stockages `file`, `SQLite`, `H2`, `MySQL`, `MariaDB`, `PostgreSQL` et `MongoDB` ; les bases de données distantes permettent de partager les données entre réseaux de proxys (comme BungeeCord), avec des notifications `Redis` optionnelles pour accélérer la libération des baux inter-serveurs. Les messages peuvent être personnalisés via `lang/<locale>.yml`.
- **Compatibilité optionnelle avec Extra Gore** — Sur Forge 1.20.1, lorsque **Extra Gore 5.4** est installé côté client, marcher sur des taches de sang au sol tache vos pieds, vos jambes et votre armure de sang, qui peut être lavé avec les mêmes méthodes.
- **API publique pour développeurs** — Les serveurs moddés comme le plugin Bukkit / Spigot / Paper proposent une API publique autoritative côté serveur permettant d'interroger les instantanés d'état, d'appliquer des taches colorées, d'enregistrer des modificateurs dynamiques, d'intercepter les événements de lavage et de surcharger les règles de sol ou d'eau. Consultez la documentation ci-dessous.

## Modes de jeu pris en charge

- **Solo** : les données de salissure du skin et de l'armure sont enregistrées dans les fichiers de votre monde solo et restaurées au redémarrage.
- **Rejoindre un serveur vanilla / à plugins sans DirtyShoe** : le client simule la salissure localement et sauvegarde la progression par serveur ; les effets visuels ne sont visibles que par vous.
- **Rejoindre un serveur moddé / monde hébergé** : les calculs physiques et environnementaux sont gérés de façon autoritative par le serveur et sauvegardés dans les fichiers du monde. **Les clients vanilla sans mod peuvent rejoindre directement** (ils peuvent utiliser les commandes `/dirtyshoe`, et leur progression de salissure est suivie par le serveur et visible en temps réel par les joueurs ayant le mod). Les clients avec DirtyShoe suivent la configuration du serveur et synchronisent le rendu avec tous en temps réel. La synchronisation inter-versions est assurée via ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge.
- **Déployer le plugin Bukkit / Spigot / Paper** : placez `DirtyShoe-Bukkit` dans `plugins/` pour gérer les données de salissure côté serveur sans imposer le mod aux joueurs ; les clients moddés activent automatiquement la synchronisation visuelle en direct dès leur connexion.

DirtyShoe est également compatible avec les serveurs hybrides mods + plugins tels que Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo. Si vous rencontrez un problème (désynchronisation de la saleté ou plantage au démarrage), ouvrez une issue.

## Versions prises en charge

| Version de Minecraft | Plateforme / Chargeur |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Plugin Spigot / Paper / Bukkit (`DirtyShoe-Bukkit`) |

> Les versions Fabric nécessitent **Fabric API**.
> Les anciennes versions (`1.8.9`, `1.12.2`, `1.16.5`) sont archivées sur la branche `legacy` et ne reçoivent que des correctifs critiques (fonctionnalité cassée ou plantage avec d'autres mods).

## Commandes

- `/dirtyshoe` / `/dirtyshoe help` — Afficher l'aide des commandes
- `/dirtyshoe current` — Afficher le multiplicateur actuel, l'option de salissure d'armure, la couverture/concentration par couche et le statut manuel Humide/Sec
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — Activer, désactiver ou réinitialiser la salissure sur l'armure (`default` côté serveur uniquement)
- `/dirtyshoe set coverage [targets] <0%~100%>` — Ajuster manuellement la couverture de salissure
- `/dirtyshoe set concentration [targets] <0%~100%>` — Ajuster manuellement la concentration de salissure
- `/dirtyshoe set effect [targets] <wet|dry> <secondes|infinity> [0~255] [hideParticles]` — Appliquer manuellement un effet Humide / Sec (utiliser `clear` ou `0` pour le retirer)
- `/dirtyshoe reload` — Recharger la configuration et les messages du serveur (serveur / console)
- `/dirtyshoe status` — Afficher le nombre de sessions actives et de clients authentifiés (console Bukkit uniquement)

Lorsque **Extra Gore 5.4** est installé sur Forge 1.20.1 et autorisé par l'environnement actuel, deux commandes locales de taches de sang sont également disponibles :

- `/dirtyshoe set bloodcoverage <0%~100%>` — Ajuster manuellement la couverture locale des taches de sang
- `/dirtyshoe set bloodconcentration <0%~100%>` — Ajuster manuellement la concentration locale des taches de sang

> Indiquer `[targets]` (nom d'un joueur en ligne ou sélecteur comme `@a`, `@p`, `@r`, `@s`) requiert la permission `.others` correspondante ou les privilèges console/administrateur.

### Permissions

| Nœud | Par défaut | Description |
| --- | --- | --- |
| `dirtyshoe.*` | OP | Toutes les permissions DirtyShoe |
| `dirtyshoe.help` | Tous | Afficher l'aide `/dirtyshoe` |
| `dirtyshoe.current` | Tous | Afficher `/dirtyshoe current` |
| `dirtyshoe.armorcheck` | OP | Activer/désactiver votre propre paramètre de salissure d'armure |
| `dirtyshoe.set` | OP | Définir votre propre couverture et concentration de salissure |
| `dirtyshoe.effect` | OP | Définir votre propre statut manuel Humide / Sec |
| `dirtyshoe.reload` | OP | Exécuter `/dirtyshoe reload` |
| `dirtyshoe.armorcheck.others` | OP | Modifier le paramètre de salissure d'armure d'autres joueurs |
| `dirtyshoe.set.others` | OP | Modifier la couverture et la concentration de salissure d'autres joueurs |
| `dirtyshoe.effect.others` | OP | Modifier le statut manuel Humide / Sec d'autres joueurs |

## API pour développeurs

- **API du cœur et du serveur moddé** : [docs/public-api/fr_FR.md](docs/public-api/fr_FR.md) — `DirtyShoeApiProvider`, instantanés, `SoilActions`, taches colorées `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents` et `EnvironmentRegistry`.
- **API du plugin Bukkit / Spigot / Paper** : [docs/bukkit-api/fr_FR.md](docs/bukkit-api/fr_FR.md) — récupération via `ServicesManager`, nettoyage automatique du propriétaire à la désactivation du plugin et événements Bukkit natifs.

## Téléchargement et installation

Téléchargez les fichiers JAR compilés du mod et du plugin depuis [Releases](https://github.com/BingKKni/DirtyShoe/releases). Placez les JAR du mod dans votre dossier `mods`, ou placez `DirtyShoe-Bukkit` dans le dossier `plugins` de votre serveur, et vous êtes prêt à jouer.
