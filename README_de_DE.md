<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <a href="README_zh_CN.md">简体中文</a> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <a href="README_es_ES.md">Español</a> | <a href="README_pt_BR.md">Português (BR)</a> | <b>Deutsch</b> | <a href="README_fr_FR.md">Français</a> | <a href="README_ko_KR.md">한국어</a>
</p>

**DirtyShoe** ist eine schlanke, immersive Grafik-Mod mit einem optionalen Begleit-Plugin für **Bukkit / Spigot / Paper** zur serverautoritativen Mehrspieler-Synchronisation. Während du durch Minecraft läufst und die Welt erkundest, sammeln Füße, Beine und Beinrüstung deines Charakters auf natürliche Weise Staub und Flecken und verleihen ihm ein echtes Reisegefühl. Verschmutzungen lassen sich mit Wasser, Schnee und anderen Mitteln wieder abwaschen.

## Funktionen

- **Natürlicher Schmutz an Füßen und Beinen** — Beim Gehen und Laufen setzt sich Staub nach und nach von den Fußsohlen nach oben auf der äußeren und inneren Skin-Schicht ab und lässt deinen Charakter wie einen weitgereisten Abenteurer aussehen.
- **Untergrund und Umgebung zählen** — Rauer Boden, Kies, Sand, Erde und Schlamm verschmutzen Füße und Beine schneller, während Glas, Eis, glasierte Blöcke und andere glatte Oberflächen vergleichsweise sauber bleiben. Regen und Feuchtigkeit lassen Staub leichter haften, wohingegen trockene Dimensionen wie der Nether und das Ende die Ansammlung deutlich verlangsamen.
- **Rüstungsschutz und Speicherung** — Wenn du Rüstung trägst, fangen Stiefel und Beinschutz den Schmutz zuerst ab, bevor er deine Skin erreicht. Selbst wenn schmutzige Rüstung abgelegt und in einer Truhe verstaut wird, bleibt ihr Verschmutzungsgrad erhalten und wird beim erneuten Anlegen wiederhergestellt.
- **Natürliches Waschen und Bewegungsdetails** — Gehen oder Schwimmen in sauberem Wasser (einschließlich Wasserkesseln), Laufen durch Schnee oder Pulverschnee sowie Kontakt mit Lava, Feuer oder brennenden Lagerfeuern entfernen Flecken schrittweise. Springen und Landen im trockenen Zustand schüttelt losen Staub ab. Nimm dich jedoch vor trübem Wasser in Sümpfen und Mangrovensümpfen in Acht — das macht deine Füße stattdessen schmutzig!
- **Nass-/Trocken-Effekte und Spritzpartikel** — Nasse und trockene Umgebungen zeigen passende Statuseffekt-Symbole für deinen aktuellen Zustand an, und beim Gehen im feuchten Zustand entstehen dezente Spritzpartikel unter deinen Füßen.
- **Umfassend konfigurierbar** — Öffne den Einstellungsbildschirm von DirtyShoe über Mod Menu (Fabric) oder den Mod-Konfigurationsbutton (Forge / NeoForge), um Blöcke, Dimensionen, Regen-/Umgebungsregeln, Schmutzwasser-Biome und Aktionsmultiplikatoren anzupassen. Die `config.yml` des Begleit-Plugins unterstützt denselben vollständigen Regelsatz.
- **Mehrsprachigkeit und Serversteuerung** — Enthält 42 integrierte Sprachen. Im Mehrspieler-Modus können Server entweder der Sprache jedes Spielers folgen (`follow_client`) oder die Serversprache erzwingen (`server_only`) und optional verlangen, dass Clients die Mod installieren (`requireClientMod`).
- **Dualer Modus: Serverautoritativ & Client-adaptiv** — Funktioniert im Einzelspieler, auf ungemoddeten Vanilla-/Plugin-Servern, auf Mod-Servern sowie auf hybriden Mod+Plugin-Servern. Ungemoddete Vanilla-Clients können Mod-Servern direkt beitreten, und Spieler mit DirtyShoe sehen den Schmutz an Füßen und Beinen ungemoddeter Spieler in Echtzeit.
- **Begleit-Plugin für Bukkit / Spigot / Paper** — `DirtyShoe-Bukkit` bringt serverautoritative Physik, Synchronisation, Befehle und Lokalisierung auf Spigot-/Paper-/Bukkit-kompatible Server ab 1.20+. Unterstützt werden die Speicher-Backends `file`, `SQLite`, `H2`, `MySQL`, `MariaDB`, `PostgreSQL` und `MongoDB`; entfernte Datenbanken ermöglichen geteilte Daten über Proxy-Netzwerke (z. B. BungeeCord) mit optionalen `Redis`-Benachrichtigungen für schnelleres Freigeben serverübergreifender Leases. Eigene Nachrichtenüberschreibungen sind über `lang/<locale>.yml` möglich.
- **Optionale Extra-Gore-Kompatibilität** — Auf Forge 1.20.1 färbt das Betreten von Blutlachen am Boden bei clientseitig installiertem **Extra Gore 5.4** Füße, Beine und Rüstung mit Blut ein, das auf dieselbe Weise wieder abgewaschen werden kann.
- **Öffentliche Entwickler-API** — Sowohl Mod-Server als auch das Bukkit-/Spigot-/Paper-Plugin bieten eine serverautoritative öffentliche API zum Abfragen von Zustandsschnappschüssen, Auftragen farbiger Flecken, Registrieren dynamischer Modifikatoren, Abfangen von Wasch-Events sowie Überschreiben von Boden- oder Wasserregeln. Details findest du in der Dokumentation unten.

## Unterstützte Spielmodi

- **Einzelspieler**: Schmutzdaten von Skin und Rüstung werden in deinen lokalen Weltdateien gespeichert und beim Neustart wiederhergestellt.
- **Beitritt zu einem Vanilla-/Plugin-Server ohne DirtyShoe**: Der Client simuliert den Schmutz lokal und speichert den Fortschritt pro Server; die Effekte sind nur für dich selbst sichtbar.
- **Beitritt zu einem Mod-Server / Host-Welt**: Physik- und Umgebungsberechnungen werden autoritativ vom Server verwaltet und in den Weltdateien gespeichert. **Ungemoddete Vanilla-Clients können direkt beitreten** (sie können `/dirtyshoe`-Befehle nutzen, ihr Schmutzfortschritt wird serverseitig verfolgt und für Spieler mit Mod in Echtzeit sichtbar gemacht). Clients mit DirtyShoe übernehmen die Serverkonfiguration und synchronisieren die Optik in Echtzeit mit allen. Versionsübergreifende Synchronisation wird über ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge unterstützt.
- **Einsatz des Bukkit-/Spigot-/Paper-Plugins**: Lege `DirtyShoe-Bukkit` in den Ordner `plugins/`, um Schmutzdaten serverseitig zu verwalten, ohne dass Spieler die Mod installieren müssen; gemoddete Clients aktivieren die Live-Synchronisation beim Beitritt automatisch.

DirtyShoe unterstützt außerdem hybride Mod+Plugin-Server wie Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo. Sollten Probleme auftreten (etwa desynchronisierter Schmutzfortschritt oder Abstürze beim Start), öffne bitte ein Issue.

## Unterstützte Versionen

| Minecraft-Version | Plattform / Loader |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Spigot- / Paper- / Bukkit-Plugin (`DirtyShoe-Bukkit`) |

> Fabric-Versionen benötigen die **Fabric API**.
> Ältere Versionen (`1.8.9`, `1.12.2`, `1.16.5`) sind im `legacy`-Branch archiviert und erhalten nur noch kritische Fehlerbehebungen (z. B. defekte Kernfunktionen oder Abstürze mit anderen Mods).

## Befehle

- `/dirtyshoe` / `/dirtyshoe help` — Befehlshilfe anzeigen
- `/dirtyshoe current` — Aktuellen Multiplikator, Rüstungsschmutz-Status, Abdeckung/Konzentration pro Schicht sowie den manuellen Nass-/Trocken-Status anzeigen
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — Rüstungsschmutz aktivieren, deaktivieren oder zurücksetzen (`default` nur serverseitig)
- `/dirtyshoe set coverage [targets] <0%~100%>` — Schmutzabdeckung manuell anpassen
- `/dirtyshoe set concentration [targets] <0%~100%>` — Schmutzkonzentration manuell anpassen
- `/dirtyshoe set effect [targets] <wet|dry> <Sekunden|infinity> [0~255] [hideParticles]` — Manuell einen Nass-/Trocken-Effekt setzen (`clear` oder `0` zum Entfernen)
- `/dirtyshoe reload` — Serverkonfiguration und Nachrichten neu laden (Server / Konsole)
- `/dirtyshoe status` — Aktive Sitzungen und authentifizierte Clients anzeigen (nur Bukkit-Konsole)

Wenn **Extra Gore 5.4** auf Forge 1.20.1 installiert und in der aktuellen Umgebung erlaubt ist, stehen zusätzlich zwei lokale Blutflecken-Befehle bereit:

- `/dirtyshoe set bloodcoverage <0%~100%>` — Lokale Blutflecken-Abdeckung manuell anpassen
- `/dirtyshoe set bloodconcentration <0%~100%>` — Lokale Blutflecken-Konzentration manuell anpassen

> Für die Angabe von `[targets]` (Online-Spielername oder Selektor wie `@a`, `@p`, `@r`, `@s`) ist die entsprechende `.others`-Berechtigung oder Konsolen-/Admin-Rechte erforderlich.

### Berechtigungen

| Node | Standard | Beschreibung |
| --- | --- | --- |
| `dirtyshoe.*` | OP | Alle DirtyShoe-Berechtigungen |
| `dirtyshoe.help` | Alle | Hilfe von `/dirtyshoe` anzeigen |
| `dirtyshoe.current` | Alle | `/dirtyshoe current` anzeigen |
| `dirtyshoe.armorcheck` | OP | Eigene Rüstungsschmutz-Einstellung umschalten |
| `dirtyshoe.set` | OP | Eigene Schmutzabdeckung und -konzentration festlegen |
| `dirtyshoe.effect` | OP | Eigenen manuellen Nass-/Trocken-Status setzen |
| `dirtyshoe.reload` | OP | `/dirtyshoe reload` ausführen |
| `dirtyshoe.armorcheck.others` | OP | Rüstungsschmutz-Einstellung anderer Spieler ändern |
| `dirtyshoe.set.others` | OP | Schmutzabdeckung und -konzentration anderer Spieler ändern |
| `dirtyshoe.effect.others` | OP | Manuellen Nass-/Trocken-Status anderer Spieler ändern |

## Entwickler-API

- **Kern- & Mod-Server-API**: [docs/public-api/de_DE.md](docs/public-api/de_DE.md) — `DirtyShoeApiProvider`, Snapshots, `SoilActions`, farbige `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents` und `EnvironmentRegistry`.
- **Bukkit-/Spigot-/Paper-Plugin-API**: [docs/bukkit-api/de_DE.md](docs/bukkit-api/de_DE.md) — Abruf über `ServicesManager`, automatische Bereinigung beim Deaktivieren des Plugins und native Bukkit-Events.

## Download & Installation

Lade die kompilierten Mod-JARs und die Plugin-JAR unter [Releases](https://github.com/BingKKni/DirtyShoe/releases) herunter. Lege die Mod-JARs in deinen `mods`-Ordner oder `DirtyShoe-Bukkit` in den `plugins`-Ordner deines Servers, und schon kann es losgehen.
