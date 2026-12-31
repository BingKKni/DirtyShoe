<p align="center"><img src="images/banner_zh.png" alt="物理灰尘 · DirtyShoe" width="100%" /></p>

<h1 align="center">物理灰尘 · DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <b>简体中文</b> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <a href="README_es_ES.md">Español</a> | <a href="README_pt_BR.md">Português (BR)</a> | <a href="README_de_DE.md">Deutsch</a> | <a href="README_fr_FR.md">Français</a> | <a href="README_ko_KR.md">한국어</a>
</p>

**物理灰尘（DirtyShoe）** 是一款轻量的沉浸式视觉 Mod，同时提供可选的 Bukkit / Spigot / Paper 服务端插件用于多人插件服权威同步。当你在 Minecraft 的世界里行走探索时，皮肤的腿脚与腿部护甲会自然沾上灰尘与污渍，呈现出真实的旅途感。污渍可以通过水、雪等方式重新洗净。

## 模组特色

- **自然的脚部与腿部沾灰** — 在世界中行走、奔跑时，灰尘会从脚底开始慢慢向上沾染皮肤外层与内层，让角色看起来更有旅途感。
- **地形与环境影响** — 粗糙地面、沙砾、沙子、泥土、泥泞方块更容易让你的角色腿脚变脏，而玻璃、冰、带釉方块等光滑表面方块则相对干净；待在下雨潮湿环境会更容易沾灰，而下界、末地等干燥维度会显著减缓灰尘沾染速度。
- **护甲保护与记忆** — 穿上护甲后，靴子和护腿会优先替皮肤挡住灰尘。即便沾灰护甲被脱下存进箱子，脏污进度也会完整保留，重新取出穿戴后自动恢复。
- **自然清洗与动作细节** — 在清水中行走或游泳（包括含水的炼药锅内）、经过积雪或细雪即可洗掉污渍；进入岩浆、火焰内或点燃的营火上，都可以烫掉污渍；在干燥状态下，跳跃落地也可以抖落一些浮尘。不过要小心沼泽与红树林沼泽的浑水，踩进去反而会染上污渍。
- **潮湿 / 干燥效果与水花粒子** — 处于潮湿或干燥环境时会显示对应药水效果图标提示当前状态，身体潮湿时行走会产生脚下水花粒子。
- **高度自由配置** — 通过 Fabric 的 Mod Menu 或 Forge / NeoForge 的模组配置入口即可打开 DirtyShoe 的设置界面，支持对方块、维度、环境、群系与各项动作倍率数值进行自定义；配套插件的 `config.yml` 也支持同一套规则。
- **多语言与联机控制** — 内置 42 种语言；在多人游戏下，服务器可设置 Mod 输出的文本跟随玩家语言（`follow_client`）或统一使用服务器语言（`server_only`），并可按需开启强制安装 Mod（`requireClientMod`）方便场景统一。
- **服务端权威与客户端自适应双模** — 支持单人游戏、纯插件服/原版服、模组服与插件模组混合服安装。未安装 DirtyShoe 的纯净原版客户端也可直接加入安装了 DirtyShoe 的模组服游玩，安装了 DirtyShoe 的玩家支持看到未安装玩家皮肤腿脚上的灰尘。
- **配套 Bukkit / Spigot / Paper 插件** — `DirtyShoe-Bukkit` 为 Spigot / Paper / Bukkit 兼容的 1.20+ 插件服务端提供完整的权威物理模拟、同步、指令与本地化支持，内置 `file`、`SQLite`、`H2`、`MySQL`、`MariaDB`、`PostgreSQL`、`MongoDB` 多种存储后端；使用远程数据库可在类似 BungeeCord 的群组服间共享数据，并可配合可选的 `Redis` 通知加速跨服租约解锁。同时支持通过 `lang/<locale>.yml` 自定义语言。
- **可选 Extra Gore 联动兼容** — 在 Forge 1.20.1 客户端同时安装 **Extra Gore 5.4** 时，踩到地面血渍会在脚部、腿部与护甲上自然沾染血迹，血迹同样可用相同方式清洗。
- **公开开发者 API** — 模组服务端与 Bukkit / Spigot / Paper 插件均提供服务端公开 API，支持查询状态快照、施加彩色污渍、注册动态物理修饰器、拦截清洗事件以及覆写地表/水体规则，详见下方文档。

## 支持游玩方式

- **单人**：皮肤与护甲的脏污数据将保存在单人世界存档中，重启后进度不会丢失。
- **加入未装 DirtyShoe（Mod / 插件）的纯插件服 / 原版服**：客户端将本地模拟相关灰尘沾染算法，视觉效果仅自己可见。
- **加入已装 Mod 的服务端 / 房主世界**：物理与环境计算统一由服务端权威托管并保存在服务器存档中。**未安装本 Mod 的纯净原版客户端也可直接进服游玩**（可直接调用服务端 `/dirtyshoe` 指令，其脏污进度由服务端计算并对同服安装了 Mod 的玩家实时可见）；安装了 DirtyShoe Mod 的客户端会使用服务器上的配置做到灰尘沾染实时与他人同步。DirtyShoe 支持通过 ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge 跨版本同步。
- **部署 Bukkit / Spigot / Paper 插件**：将 `DirtyShoe-Bukkit` 放入 `plugins` 文件夹即可由服务端统一托管数据，玩家无需安装 Mod 也能进服游玩，装端玩家进服后自动启用实时视觉同步。

此外，我们也适配了 Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo 等 Mod + 插件混合端。如果遇到任何问题（如灰尘进度不同步、启动失败等），请开 issue 反馈。

## 支持版本

| Minecraft 版本 | 平台 / 加载器 |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric、NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Spigot / Paper / Bukkit 插件（`DirtyShoe-Bukkit`） |

> Fabric 版本需搭配 **Fabric API** 使用。
> `1.8.9`、`1.12.2`、`1.16.5` 传统版本已归档至 `legacy` 分支，仅维护严重 Bug（如功能不生效或与其他 Mod 冲突崩溃）。

## 指令

- `/dirtyshoe` / `/dirtyshoe help` — 查看指令帮助
- `/dirtyshoe current` — 查看当前综合倍率、护甲沾染开关、各图层面积/浓度以及手动潮湿/干燥状态
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — 开启、关闭或恢复默认护甲沾灰（`default` 仅服务端可用）
- `/dirtyshoe set coverage [targets] <0%~100%>` — 手动调整污渍面积
- `/dirtyshoe set concentration [targets] <0%~100%>` — 手动调整污渍浓度
- `/dirtyshoe set effect [targets] <wet|dry> <秒数|infinity> [0~255] [hideParticles]` — 手动设置潮湿 / 干燥效果（传入 `clear` 或 `0` 清除）
- `/dirtyshoe reload` — 重新加载服务端配置与消息（服务端 / 控制台）
- `/dirtyshoe status` — 查看当前会话与已认证客户端数量（仅 Bukkit 控制台）

在 Forge 1.20.1 客户端安装 **Extra Gore 5.4** 且当前环境允许时，额外提供本地血渍指令：

- `/dirtyshoe set bloodcoverage <0%~100%>` — 手动调整本地血渍面积
- `/dirtyshoe set bloodconcentration <0%~100%>` — 手动调整本地血渍浓度

> 指定 `[targets]`（在线玩家名或 `@a`、`@p`、`@r`、`@s` 等选择器）需要对应的 `.others` 权限或控制台/管理员身份。

### 权限节点

| 权限节点 | 默认 | 说明 |
| --- | --- | --- |
| `dirtyshoe.*` | OP | 全部 DirtyShoe 权限 |
| `dirtyshoe.help` | 所有人 | 使用 `/dirtyshoe` 帮助 |
| `dirtyshoe.current` | 所有人 | 使用 `/dirtyshoe current` |
| `dirtyshoe.armorcheck` | OP | 切换自己的护甲沾灰开关 |
| `dirtyshoe.set` | OP | 设置自己的污渍面积与浓度 |
| `dirtyshoe.effect` | OP | 设置自己的手动潮湿/干燥效果 |
| `dirtyshoe.reload` | OP | 执行 `/dirtyshoe reload` |
| `dirtyshoe.armorcheck.others` | OP | 修改其他玩家的护甲沾灰开关 |
| `dirtyshoe.set.others` | OP | 修改其他玩家的污渍面积与浓度 |
| `dirtyshoe.effect.others` | OP | 修改其他玩家的手动潮湿/干燥效果 |

## 开发者 API

- **核心与模组服务端 API**：[docs/public-api/zh_CN.md](docs/public-api/zh_CN.md) — `DirtyShoeApiProvider`、状态快照、`SoilActions`、彩色 `StainSpec`、`ModifierRegistry`、`DirtyShoeEvents` 与 `EnvironmentRegistry`。
- **Bukkit / Spigot / Paper 插件 API**：[docs/bukkit-api/zh_CN.md](docs/bukkit-api/zh_CN.md) — `ServicesManager` 获取入口、插件卸载自动回收以及原生 Bukkit 事件。

## 下载及安装方式

您可访问 [Release](https://github.com/BingKKni/DirtyShoe/releases) 下载编译后的 Mod JAR 与插件 JAR。将 Mod JAR 放入 `mods` 文件夹，或将 `DirtyShoe-Bukkit` 放入服务端 `plugins` 文件夹即可开始使用。
