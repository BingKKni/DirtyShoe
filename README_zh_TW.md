<p align="center"><img src="images/banner_zh.png" alt="物理灰塵 · DirtyShoe" width="100%" /></p>

<h1 align="center">物理灰塵 · DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <a href="README_zh_CN.md">简体中文</a> | <b>繁體中文</b> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <a href="README_es_ES.md">Español</a> | <a href="README_pt_BR.md">Português (BR)</a> | <a href="README_de_DE.md">Deutsch</a> | <a href="README_fr_FR.md">Français</a> | <a href="README_ko_KR.md">한국어</a>
</p>

**物理灰塵（DirtyShoe）** 是一款輕量的沉浸式視覺模組，並提供選用的 **Bukkit / Spigot / Paper** 伺服器插件，用於多人伺服器的權威同步。當你在 Minecraft 世界中行走探索時，角色的雙腳、雙腿與腿部護甲會自然沾上灰塵與污漬，呈現真實的旅途感。污漬可以透過水、雪等方式重新洗淨。

## 模組特色

- **自然的腳部與腿部沾灰** — 在世界中行走與奔跑時，灰塵會從腳底開始慢慢向上沾染皮膚的外層與內層，讓角色看起來更有旅途感。
- **地形與環境影響** — 粗糙地面、礫石、沙子、泥土與泥濘方塊更容易讓角色的腿腳變髒，而玻璃、冰、帶釉方塊等光滑表面則相對乾淨。下雨與潮濕環境會讓灰塵更容易附著，而地獄、終界等乾燥維度則會顯著減緩沾染速度。
- **護甲保護與記憶** — 穿上護甲後，靴子與護腿會優先替皮膚擋住灰塵。即使將沾灰的護甲脫下放進儲物箱，髒污進度也會完整保留，重新取出穿戴後自動恢復。
- **自然清洗與動作細節** — 在清水中行走或游泳（包括裝水的鍋釜）、經過積雪或粉雪，或踏入熔岩、火焰及點燃的營火上，都能逐漸清除污漬。在乾燥狀態下跳躍與落地也能抖落部分浮塵。不過要小心沼澤與紅樹林沼澤的渾水，踩進去反而會弄髒雙腳！
- **潮濕 / 乾燥效果與水花粒子** — 處於潮濕或乾燥環境時會顯示對應的狀態效果圖示，提醒目前狀態；身體潮濕時行走，腳下還會產生細微的水花粒子。
- **高度可自訂設定** — 透過 Fabric 的 Mod Menu 或 Forge / NeoForge 的模組設定按鈕即可開啟 DirtyShoe 的設定畫面，自訂方塊、維度、降雨 / 環境規則、髒水生態域以及各項動作倍率。配套插件的 `config.yml` 也支援同一套完整規則。
- **多語言與伺服器控制** — 內建 42 種語言。在多人連線時，伺服器可設定跟隨每位玩家的語言（`follow_client`）或強制使用伺服器語言（`server_only`），並可按需開啟強制安裝用戶端模組（`requireClientMod`）。
- **伺服器權威與用戶端自適應雙模式** — 支援單人遊戲、未裝模組的原版 / 插件服、模組服，以及模組 + 插件混合服。未安裝 DirtyShoe 的純原版用戶端也能直接加入模組服，已安裝 DirtyShoe 的玩家可即時看見未安裝玩家腳部與腿部的灰塵。
- **配套 Bukkit / Spigot / Paper 插件** — `DirtyShoe-Bukkit` 為 Spigot / Paper / Bukkit 相容的 1.20+ 伺服器帶來伺服器權威物理模擬、同步、指令與本地化支援，內建 `file`、`SQLite`、`H2`、`MySQL`、`MariaDB`、`PostgreSQL` 與 `MongoDB` 儲存後端；使用遠端資料庫可在群組伺服器網路（例如 BungeeCord）之間共享資料，並可搭配選用的 `Redis` 通知來加速跨服租約解鎖。亦支援透過 `lang/<locale>.yml` 自訂訊息覆寫。
- **選用 Extra Gore 聯動相容** — 在 Forge 1.20.1 用戶端同時安裝 **Extra Gore 5.4** 時，踩到地面血漬會在腳部、腿部與護甲上沾染血跡，且可用相同方式清洗。
- **公開開發者 API** — 模組伺服器與 Bukkit / Spigot / Paper 插件皆提供伺服器權威的公開 API，可用於查詢狀態快照、施加彩色污漬、註冊動態修飾器、攔截清洗事件，以及覆寫地表或水體規則。詳見下方文件。

## 支援遊玩方式

- **單人遊戲**：皮膚與護甲的髒污資料會儲存在單人世界存檔中，重啟後自動恢復。
- **加入未裝 DirtyShoe 的原版 / 插件伺服器**：用戶端會在本地進行髒污模擬並依伺服器分別儲存進度，視覺效果僅自己可見。
- **加入已裝模組的伺服器 / 房主世界**：物理與環境計算統一由伺服器權威管理並儲存在伺服器世界存檔中。**未安裝本模組的純原版用戶端也能直接加入**（可使用 `/dirtyshoe` 指令，其髒污進度由伺服器追蹤，並即時顯示給同服已安裝模組的玩家）；已安裝 DirtyShoe 的用戶端會跟隨伺服器設定並與所有人即時同步視覺效果。支援透過 ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge 跨版本同步。
- **部署 Bukkit / Spigot / Paper 插件**：將 `DirtyShoe-Bukkit` 放入 `plugins/` 資料夾即可由伺服器端管理髒污資料，無需玩家安裝模組；已安裝模組的用戶端進服後會自動啟用即時視覺同步。

DirtyShoe 也支援 Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo 等模組 + 插件混合伺服器。若遇到任何問題（例如髒污進度不同步或啟動崩潰），歡迎提交 issue 回報。

## 支援版本

| Minecraft 版本 | 平台 / 載入器 |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric、NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Spigot / Paper / Bukkit 插件（`DirtyShoe-Bukkit`） |

> Fabric 版本需要安裝 **Fabric API**。
> 舊版本（`1.8.9`、`1.12.2`、`1.16.5`）已封存至 `legacy` 分支，僅接受嚴重 Bug 修復（例如功能失效或與其他模組衝突崩潰）。

## 指令

- `/dirtyshoe` / `/dirtyshoe help` — 顯示指令說明
- `/dirtyshoe current` — 查看目前綜合倍率、護甲沾灰開關、各圖層覆蓋率 / 濃度，以及手動潮濕 / 乾燥狀態
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — 開啟、關閉或重設護甲沾灰（`default` 僅限伺服器端使用）
- `/dirtyshoe set coverage [targets] <0%~100%>` — 手動調整污漬覆蓋率
- `/dirtyshoe set concentration [targets] <0%~100%>` — 手動調整污漬濃度
- `/dirtyshoe set effect [targets] <wet|dry> <秒數|infinity> [0~255] [hideParticles]` — 手動套用潮濕 / 乾燥效果（傳入 `clear` 或 `0` 清除）
- `/dirtyshoe reload` — 重新載入伺服器設定與訊息（伺服器 / 主控台）
- `/dirtyshoe status` — 查看目前工作階段與已認證用戶端數量（僅限 Bukkit 主控台）

在 Forge 1.20.1 安裝 **Extra Gore 5.4** 且目前環境允許時，也會額外提供兩條本地血漬指令：

- `/dirtyshoe set bloodcoverage <0%~100%>` — 手動調整本地血漬覆蓋率
- `/dirtyshoe set bloodconcentration <0%~100%>` — 手動調整本地血漬濃度

> 指定 `[targets]`（線上玩家名稱或選擇器，如 `@a`、`@p`、`@r`、`@s`）需要對應的 `.others` 權限或主控台 / 管理員權限。

### 權限節點

| 權限節點 | 預設 | 說明 |
| --- | --- | --- |
| `dirtyshoe.*` | OP | 全部 DirtyShoe 權限 |
| `dirtyshoe.help` | 所有人 | 查看 `/dirtyshoe` 說明 |
| `dirtyshoe.current` | 所有人 | 查看 `/dirtyshoe current` |
| `dirtyshoe.armorcheck` | OP | 切換自己的護甲沾灰設定 |
| `dirtyshoe.set` | OP | 設定自己的污漬覆蓋率與濃度 |
| `dirtyshoe.effect` | OP | 設定自己的手動潮濕 / 乾燥狀態 |
| `dirtyshoe.reload` | OP | 執行 `/dirtyshoe reload` |
| `dirtyshoe.armorcheck.others` | OP | 修改其他玩家的護甲沾灰設定 |
| `dirtyshoe.set.others` | OP | 修改其他玩家的污漬覆蓋率與濃度 |
| `dirtyshoe.effect.others` | OP | 修改其他玩家的手動潮濕 / 乾燥狀態 |

## 開發者 API

- **核心與模組伺服器 API**：[docs/public-api/zh_TW.md](docs/public-api/zh_TW.md) — `DirtyShoeApiProvider`、狀態快照、`SoilActions`、彩色 `StainSpec`、`ModifierRegistry`、`DirtyShoeEvents` 與 `EnvironmentRegistry`。
- **Bukkit / Spigot / Paper 插件 API**：[docs/bukkit-api/zh_TW.md](docs/bukkit-api/zh_TW.md) — `ServicesManager` 取得入口、插件停用時自動回收資源，以及原生 Bukkit 事件。

## 下載與安裝

請前往 [Releases](https://github.com/BingKKni/DirtyShoe/releases) 下載編譯完成的模組 JAR 與插件 JAR。將模組 JAR 放入 `mods` 資料夾，或將 `DirtyShoe-Bukkit` 放入伺服器的 `plugins` 資料夾即可開始遊玩。
