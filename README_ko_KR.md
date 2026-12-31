<p align="center"><img src="images/banner.png" alt="DirtyShoe" width="100%" /></p>

<h1 align="center">DirtyShoe</h1>

<p align="center">
  <a href="README.md">English</a> | <a href="README_zh_CN.md">简体中文</a> | <a href="README_zh_TW.md">繁體中文</a> | <a href="README_ru_RU.md">Русский</a> | <a href="README_ja_JP.md">日本語</a> | <a href="README_es_ES.md">Español</a> | <a href="README_pt_BR.md">Português (BR)</a> | <a href="README_de_DE.md">Deutsch</a> | <a href="README_fr_FR.md">Français</a> | <b>한국어</b>
</p>

**DirtyShoe**는 멀티플레이어에서 서버 권한 기반 동기화를 지원하는 선택형 **Bukkit / Spigot / Paper** 보조 플러그인을 함께 제공하는 가볍고 몰입감 있는 비주얼 모드입니다. Minecraft 세계를 걸어 다니고 탐험하면 캐릭터의 발, 다리, 다리 방어구에 먼지와 얼룩이 자연스럽게 묻어 실제 여행의 흔적을 느낄 수 있습니다. 얼룩은 물이나 눈 등으로 다시 씻어낼 수 있습니다.

## 주요 기능

- **자연스러운 발과 다리 오염** — 걷거나 달리면 발바닥부터 위쪽으로 스킨의 외부 및 내부 레이어에 먼지가 서서히 쌓여, 오랜 여정을 거친 듯한 모습으로 변합니다.
- **지형과 환경의 영향** — 거친 바닥, 자갈, 모래, 흙, 진흙 위에서는 발과 다리가 더 빨리 더러워지며, 유리, 얼음, 유광 블록 등 매끄러운 표면에서는 비교적 깨끗하게 유지됩니다. 비가 오거나 습한 환경에서는 먼지가 더 잘 달라붙고, 네더나 엔드 같은 건조한 차원에서는 오염 속도가 크게 느려집니다.
- **방어구 보호 및 오염 기억** — 방어구를 착용하면 스킨보다 부츠와 레깅스가 먼저 먼지를 막아 줍니다. 더러워진 방어구를 벗어 상자에 보관하더라도 오염 진행도가 그대로 유지되며, 다시 착용하면 이전 상태로 복원됩니다.
- **자연 세척과 동작 디테일** — 깨끗한 물(물이 든 가마솥 포함) 속을 걷거나 헤엄치거나, 눈과 가루눈을 지나거나, 용암·불·불이 붙은 모닥불에 닿으면 얼룩이 서서히 사라집니다. 건조한 상태에서 점프 후 착지하면 가벼운 먼지를 일부 털어낼 수 있습니다. 다만 늪과 맹그로브 늪의 탁한 물은 오히려 발을 더럽히므로 주의하세요!
- **젖음 / 건조 효과 및 물방울 입자** — 젖거나 건조한 환경에서는 현재 상태를 알리는 상태 효과 아이콘이 표시되며, 축축한 상태로 걸으면 발밑에 은은한 물방울 입자가 생성됩니다.
- **높은 자유도의 설정** — Mod Menu(Fabric) 또는 모드 설정 버튼(Forge / NeoForge)을 통해 DirtyShoe 설정 화면을 열고 블록, 차원, 비/환경 규칙, 오염수 생물 군계, 행동별 배율을 세부적으로 조정할 수 있습니다. 보조 플러그인의 `config.yml`에서도 동일한 규칙 전체를 설정할 수 있습니다.
- **다국어 지원 및 서버 제어** — 42개 언어가 기본 내장되어 있습니다. 멀티플레이어에서는 각 플레이어의 언어를 따르거나(`follow_client`) 서버 언어를 강제할 수 있으며(`server_only`), 필요에 따라 클라이언트 모드 설치를 필수로 지정할 수 있습니다(`requireClientMod`).
- **서버 권한 및 클라이언트 적응형 이중 모드** — 싱글플레이어, 모드가 없는 바닐라/플러그인 서버, 모드 서버, 모드+플러그인 하이브리드 서버를 모두 지원합니다. 모드를 설치하지 않은 바닐라 클라이언트도 모드 서버에 바로 접속할 수 있으며, DirtyShoe를 설치한 플레이어는 미설치 플레이어의 발과 다리에 묻은 먼지도 실시간으로 볼 수 있습니다.
- **보조 Bukkit / Spigot / Paper 플러그인** — `DirtyShoe-Bukkit`은 Spigot / Paper / Bukkit 호환 1.20+ 서버에 서버 권한 물리 연산, 동기화, 명령어 및 현지화 기능을 제공합니다. `file`, `SQLite`, `H2`, `MySQL`, `MariaDB`, `PostgreSQL`, `MongoDB` 저장소 백엔드를 지원하며, 원격 데이터베이스를 사용하면 BungeeCord 같은 프록시 네트워크 간 데이터를 공유할 수 있습니다. 선택형 `Redis` 알림을 연동하면 서버 간 리스 해제 속도도 높일 수 있습니다. 또한 `lang/<locale>.yml`로 메시지를 직접 재정의할 수 있습니다.
- **선택형 Extra Gore 호환** — Forge 1.20.1 클라이언트에 **Extra Gore 5.4**가 설치되어 있으면 바닥의 핏자국을 밟을 때 발, 다리, 방어구에 피가 묻으며 동일한 방법으로 씻어낼 수 있습니다.
- **공개 개발자 API** — 모드 서버와 Bukkit / Spigot / Paper 플러그인 모두 상태 스냅샷 조회, 색상 얼룩 적용, 동적 수정자 등록, 세척 이벤트 가로채기, 지면/물 규칙 재정의가 가능한 서버 권한 공개 API를 제공합니다. 자세한 내용은 아래 문서를 확인하세요.

## 지원 플레이 모드

- **싱글플레이어**: 스킨과 방어구의 오염 데이터가 싱글플레이어 월드 파일에 저장되며 재시작 후 복원됩니다.
- **DirtyShoe가 없는 바닐라 / 플러그인 서버 접속**: 클라이언트가 로컬에서 오염을 시뮬레이션하고 서버별로 진행도를 저장하며, 시각 효과는 본인에게만 보입니다.
- **모드 서버 / 호스트 월드 접속**: 물리 및 환경 계산을 서버가 권한을 가지고 관리하며 서버 월드 파일에 저장합니다. **모드를 설치하지 않은 순정 바닐라 클라이언트도 바로 접속할 수 있으며**(`/dirtyshoe` 명령어 사용 가능, 오염 진행도는 서버가 추적하여 모드 설치 플레이어에게 실시간으로 표시됨), DirtyShoe 설치 클라이언트는 서버 설정을 따르며 모든 플레이어와 시각 효과를 실시간으로 동기화합니다. ViaVersion / ViaBackwards / ViaFabricPlus / ViaForge를 통한 버전 간 동기화도 지원합니다.
- **Bukkit / Spigot / Paper 플러그인 배포**: `DirtyShoe-Bukkit`을 `plugins/` 폴더에 넣으면 플레이어에게 모드 설치를 요구하지 않고 서버에서 오염 데이터를 관리할 수 있으며, 모드를 설치한 클라이언트는 접속 시 자동으로 실시간 시각 동기화를 활성화합니다.

DirtyShoe는 Arclight / CatServer / Mohist / Magma / Youer / Cardboard / SpongeForge / SpongeNeo 등의 모드 + 플러그인 하이브리드 서버도 지원합니다. 오염 진행도 비동기화나 시작 시 충돌 같은 문제가 발생하면 issue를 등록해 주세요.

## 지원 버전

| Minecraft 버전 | 플랫폼 / 로더 |
| --- | --- |
| `26.1.x`, `26.2`, `26.3`, `26.4.x` | Fabric |
| `1.21.1`, `1.21.11` | Fabric, NeoForge |
| `1.20.1` | Forge |
| `1.20+` | Spigot / Paper / Bukkit 플러그인 (`DirtyShoe-Bukkit`) |

> Fabric 버전에는 **Fabric API**가 필요합니다.
> 구버전(`1.8.9`, `1.12.2`, `1.16.5`)은 `legacy` 브랜치에 보관되며, 치명적인 버그(기능 미작동, 타 모드와의 충돌 등)만 수정됩니다.

## 명령어

- `/dirtyshoe` / `/dirtyshoe help` — 명령어 도움말 표시
- `/dirtyshoe current` — 현재 배율, 방어구 오염 여부, 레이어별 범위/농도, 수동 젖음/건조 상태 확인
- `/dirtyshoe set armorcheck [targets] <enable|disable|default>` — 방어구 오염 누적 활성화, 비활성화 또는 기본값 복원(`default`는 서버 전용)
- `/dirtyshoe set coverage [targets] <0%~100%>` — 오염 범위 수동 조정
- `/dirtyshoe set concentration [targets] <0%~100%>` — 오염 농도 수동 조정
- `/dirtyshoe set effect [targets] <wet|dry> <초|infinity> [0~255] [hideParticles]` — 수동 젖음 / 건조 효과 적용(`clear` 또는 `0`으로 제거)
- `/dirtyshoe reload` — 서버 설정 및 메시지 다시 불러오기(서버 / 콘솔)
- `/dirtyshoe status` — 활성 세션 수 및 인증된 클라이언트 수 확인(Bukkit 콘솔 전용)

Forge 1.20.1에 **Extra Gore 5.4**가 설치되어 있고 현재 환경에서 허용된 경우, 로컬 핏자국 명령어 두 개도 함께 제공됩니다:

- `/dirtyshoe set bloodcoverage <0%~100%>` — 로컬 핏자국 범위 수동 조정
- `/dirtyshoe set bloodconcentration <0%~100%>` — 로컬 핏자국 농도 수동 조정

> `[targets]`(온라인 플레이어 이름 또는 `@a`, `@p`, `@r`, `@s` 같은 선택자)를 지정하려면 해당하는 `.others` 권한이나 콘솔/관리자 권한이 필요합니다.

### 권한

| 노드 | 기본값 | 설명 |
| --- | --- | --- |
| `dirtyshoe.*` | OP | 모든 DirtyShoe 권한 |
| `dirtyshoe.help` | 모두 | `/dirtyshoe` 도움말 보기 |
| `dirtyshoe.current` | 모두 | `/dirtyshoe current` 보기 |
| `dirtyshoe.armorcheck` | OP | 자신의 방어구 오염 설정 전환 |
| `dirtyshoe.set` | OP | 자신의 오염 범위 및 농도 설정 |
| `dirtyshoe.effect` | OP | 자신의 수동 젖음 / 건조 상태 설정 |
| `dirtyshoe.reload` | OP | `/dirtyshoe reload` 실행 |
| `dirtyshoe.armorcheck.others` | OP | 다른 플레이어의 방어구 오염 설정 변경 |
| `dirtyshoe.set.others` | OP | 다른 플레이어의 오염 범위 및 농도 변경 |
| `dirtyshoe.effect.others` | OP | 다른 플레이어의 수동 젖음 / 건조 상태 변경 |

## 개발자 API

- **코어 및 모드 서버 API**: [docs/public-api/ko_KR.md](docs/public-api/ko_KR.md) — `DirtyShoeApiProvider`, 스냅샷, `SoilActions`, 색상 `StainSpec`, `ModifierRegistry`, `DirtyShoeEvents`, `EnvironmentRegistry`.
- **Bukkit / Spigot / Paper 플러그인 API**: [docs/bukkit-api/ko_KR.md](docs/bukkit-api/ko_KR.md) — `ServicesManager` 조회, 플러그인 비활성화 시 자동 정리 및 네이티브 Bukkit 이벤트.

## 다운로드 및 설치

컴파일된 모드 JAR 및 플러그인 JAR는 [Releases](https://github.com/BingKKni/DirtyShoe/releases)에서 다운로드할 수 있습니다. 모드 JAR는 `mods` 폴더에, `DirtyShoe-Bukkit`은 서버의 `plugins` 폴더에 넣으면 바로 사용할 수 있습니다.
