<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <a href="README_zh_CN.md">简体中文</a> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <b>日本語</b> | <a href="README_es_ES.md">Español</a> | <a href="README_pt_BR.md">Português (BR)</a> | <a href="README_de_DE.md">Deutsch</a> | <a href="README_fr_FR.md">Français</a> | <a href="README_ko_KR.md">한국어</a>
</p>

**DirtyShoe** は、マルチプレイヤーでサーバー権威の同期を行うための任意導入 **Bukkit / Spigot / Paper** プラグインも備えた、軽量で没入感のあるビジュアル Mod です。Minecraft の世界を歩いて探索すると、キャラクターの足元・脚・脚部防具に自然と土ぼこりや汚れが付着し、旅の足跡をリアルに感じられます。汚れは水や雪などで洗い流すことができます。

## 特徴

- **自然な足元・脚の汚れ** — 歩いたり走ったりすると、足裏から上に向かってスキンの外層・内層に少しずつ土ぼこりが付着し、旅を重ねたような見た目になります。
- **地形や環境の影響** — 粗い地面、砂利、砂、土、泥の上では汚れやすく、ガラス、氷、彩釉ブロックなどの滑らかな表面は比較的きれいなまま保たれます。雨や湿気の多い環境では汚れが付きやすくなる一方、ネザーやジ・エンドのような乾燥したディメンションでは汚れの蓄積が大幅に遅くなります。
- **防具による保護と汚れの保持** — 防具を装備している場合、スキンより先にブーツやレギンスが汚れを受け止めます。汚れた防具を脱いでチェストにしまっても汚れの進行度は保持され、再び装備すると元の状態に戻ります。
- **自然な洗浄とアクションの細部** — きれいな水（水入りの大釜を含む）の中を歩いたり泳いだりするほか、雪や粉雪を通過したり、溶岩・火・火のついた焚き火に触れたりすると、少しずつ汚れが落ちます。乾いた状態でジャンプして着地すると、軽いほこりを払い落とせます。ただし、湿地やマングローブの沼地の濁った水は逆に足を汚すので注意してください。
- **湿潤 / 乾燥エフェクトと水しぶきパーティクル** — 湿潤・乾燥環境にいると現在の状態を示すステータス効果アイコンが表示され、湿った状態で歩くと足元に控えめな水しぶきパーティクルが発生します。
- **高いカスタマイズ性** — Mod Menu（Fabric）または Mod 設定ボタン（Forge / NeoForge）から DirtyShoe の設定画面を開き、ブロック、ディメンション、雨や環境のルール、汚水バイオーム、各種アクションの倍率を細かく調整できます。プラグインの `config.yml` でも同じルール一式を設定できます。
- **多言語対応とサーバー管理** — 42 言語を内蔵しています。マルチプレイヤーでは、各プレイヤーの言語に合わせる設定（`follow_client`）とサーバー言語を強制する設定（`server_only`）を選べるほか、必要に応じてクライアントへの Mod 導入を必須化（`requireClientMod`）できます。
- **サーバー権威とクライアント適応のデュアルモード** — シングルプレイヤー、Mod 未導入のバニラ / プラグインサーバー、Mod サーバー、Mod + プラグインのハイブリッドサーバーに対応しています。バニラクライアントのまま Mod サーバーに参加でき、DirtyShoe を導入しているプレイヤーからは未導入プレイヤーの足元の汚れもリアルタイムで見えます。
- **Bukkit / Spigot / Paper 用プラグイン同梱** — `DirtyShoe-Bukkit` を導入すると、Spigot / Paper / Bukkit 互換の 1.20+ サーバーでサーバー権威の物理演算、同期、コマンド、ローカライズが利用できます。`file`、`SQLite`、`H2`、`MySQL`、`MariaDB`、`PostgreSQL`、`MongoDB` の各ストレージバックエンドに対応し、リモートデータベースを使えば BungeeCord などのプロキシネットワーク間でデータを共有できます。オプションの `Redis` 通知を使えばクロスサーバーでのリース解除も高速化できます。メッセージは `lang/<locale>.yml` で上書きできます。
- **Extra Gore 連携（任意）** — Forge 1.20.1 のクライアントに **Extra Gore 5.4** が導入されている場合、地面の血痕を踏むと足・脚・防具に血が付着し、通常と同じ方法で洗い流せます。
- **公開開発者 API** — Mod サーバーと Bukkit / Spigot / Paper プラグインの両方がサーバー権威の公開 API を提供し、状態スナップショットの取得、カラー汚れの付与、動的モディファイアの登録、洗浄イベントのフック、地面・水ルールのオーバーライドが行えます。詳細は下記のドキュメントを参照してください。

## 対応プレイモード

- **シングルプレイヤー**：スキンと防具の汚れデータはワールドデータに保存され、再起動後も復元されます。
- **DirtyShoe 未導入のバニラ / プラグインサーバーへの参加**：クライアント側でローカルに汚れをシミュレートし、サーバーごとに進行度を保存します。見た目の変化は自分にのみ表示されます。
- **Mod サーバー / ホストワールドへの参加**：物理演算と環境判定はサーバー側で権威的に管理され、ワールドデータに保存されます。**Mod 未導入のバニラクライアントでもそのまま参加できます**（`/dirtyshoe` コマンドを使用でき、汚れの進行度はサーバーで追跡されて Mod 導入プレイヤーにリアルタイムで見えます）。DirtyShoe 導入クライアントはサーバーの設定に従い、全員とリアルタイムで見た目を同期します。ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge 経由のクロスバージョン同期にも対応しています。
- **Bukkit / Spigot / Paper プラグインの導入**：`DirtyShoe-Bukkit` を `plugins/` フォルダに配置すれば、プレイヤーに Mod 導入を求めずにサーバー側で汚れデータを管理できます。Mod 導入クライアントは参加時に自動でリアルタイム視覚同期を有効化します。

DirtyShoe は Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo などの Mod + プラグインのハイブリッドサーバーにも対応しています。汚れの同期ずれや起動時クラッシュなどの問題が見つかった場合は、issue で報告してください。

## 対応バージョン

| Minecraft バージョン | プラットフォーム / ローダー |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric、NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Spigot / Paper / Bukkit プラグイン（`DirtyShoe-Bukkit`） |

> Fabric 版には **Fabric API** が必要です。
> 旧バージョン（`1.8.9`、`1.12.2`、`1.16.5`）は `legacy` ブランチにアーカイブされており、重大なバグ（機能不全や他 Mod との競合によるクラッシュなど）の修正のみ行われます。

## コマンド

- `/dirtyshoe` / `/dirtyshoe help` — コマンドのヘルプを表示
- `/dirtyshoe current` — 現在の倍率、防具の汚れ設定、各レイヤーの範囲/濃度、手動の湿潤/乾燥状態を表示
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — 防具への汚れ付着を有効化・無効化・初期化（`default` はサーバー側のみ）
- `/dirtyshoe set coverage [targets] <0%~100%>` — 汚れの範囲を手動で調整
- `/dirtyshoe set concentration [targets] <0%~100%>` — 汚れの濃度を手動で調整
- `/dirtyshoe set effect [targets] <wet|dry> <秒数|infinity> [0~255] [hideParticles]` — 湿潤 / 乾燥エフェクトを手動で付与（`clear` または `0` で解除）
- `/dirtyshoe reload` — サーバー設定とメッセージを再読み込み（サーバー / コンソール）
- `/dirtyshoe status` — アクティブなセッション数と認証済みクライアント数を表示（Bukkit コンソール専用）

Forge 1.20.1 に **Extra Gore 5.4** が導入され、現在の環境で許可されている場合は、ローカル血痕用の 2 つのコマンドも利用できます：

- `/dirtyshoe set bloodcoverage <0%~100%>` — ローカル血痕の範囲を手動で調整
- `/dirtyshoe set bloodconcentration <0%~100%>` — ローカル血痕の濃度を手動で調整

> `[targets]`（オンラインのプレイヤー名、または `@a`、`@p`、`@r`、`@s` などのセレクタ）を指定するには、対応する `.others` 権限またはコンソール / 管理者権限が必要です。

### 権限ノード

| ノード | デフォルト | 説明 |
| --- | --- | --- |
| `dirtyshoe.*` | OP | DirtyShoe の全権限 |
| `dirtyshoe.help` | 全員 | `/dirtyshoe` のヘルプ表示 |
| `dirtyshoe.current` | 全員 | `/dirtyshoe current` の表示 |
| `dirtyshoe.armorcheck` | OP | 自分の防具汚れ設定の切り替え |
| `dirtyshoe.set` | OP | 自分の汚れ範囲と濃度の設定 |
| `dirtyshoe.effect` | OP | 自分の手動湿潤 / 乾燥状態の設定 |
| `dirtyshoe.reload` | OP | `/dirtyshoe reload` の実行 |
| `dirtyshoe.armorcheck.others` | OP | 他プレイヤーの防具汚れ設定を変更 |
| `dirtyshoe.set.others` | OP | 他プレイヤーの汚れ範囲と濃度を変更 |
| `dirtyshoe.effect.others` | OP | 他プレイヤーの手動湿潤 / 乾燥状態を変更 |

## 開発者 API

- **コア & Mod サーバー API**：[docs/public-api/ja_JP.md](docs/public-api/ja_JP.md) — `DirtyShoeApiProvider`、スナップショット、`SoilActions`、カラー汚れ `StainSpec`、`ModifierRegistry`、`DirtyShoeEvents`、`EnvironmentRegistry`。
- **Bukkit / Spigot / Paper プラグイン API**：[docs/bukkit-api/ja_JP.md](docs/bukkit-api/ja_JP.md) — `ServicesManager` からの取得、プラグイン無効化時の自動クリーンアップ、ネイティブ Bukkit イベント。

## ダウンロードとインストール

ビルド済みの Mod JAR およびプラグイン JAR は [Releases](https://github.com/BingKKni/DirtyShoe/releases) からダウンロードできます。Mod JAR は `mods` フォルダに、`DirtyShoe-Bukkit` はサーバーの `plugins` フォルダに配置すればすぐに遊べます。
