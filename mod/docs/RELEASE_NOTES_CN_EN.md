# AMCP (NeoForge 1.21.1) `v0.1.0-beta.2` — 发布说明 / Release Notes

> **不只是站在原地陪聊的 NPC —— 她是一位真正以玩家身份进服、会自己琢磨过日子、也能像真实玩家一样陪你推大型整合包的 AI 同伴。**
> **Not a static chatbot NPC — an autonomous server-side companion player who lives, mines, explores, fights, and plays big modpacks alongside you.**

---

## 中文发布说明（GitHub Release / Modrinth / CurseForge / MC百科）

### 核心特色与优势

1. **自主「活人感」与长期记忆**
   - **聊干分离的双通道异步大脑（V5 18 个正交工具）**：`CHAT`（快速聊）与 `WORKER`（长程行动）解耦运行，能一边下矿/造房一边和你自然对话。
   - **持久化 SQLite + FTS5 记忆 & `ai_notes`**：记住玩家、基地/箱子坐标与跨会话经验笔记，重启服务器不失忆；按说话玩家隔离 90 秒多轮对话连续性。

2. **像真实玩家一样玩大型整合包**
   - 开服动态索引全服 **10 万+ 配方**，并在纯服务端无报错直读 **40+ 本 Modonomicon / Patchouli / GuideME** 指导书；
   - Capability-First `ModpackSpi` 原生适配 **FTB Quests / 精妙背包（Sophisticated Backpacks）/ Curios / Waystones / JourneyMap**，在 **ATM10（400+ 模组）** 与 **Create 机械动力** 服实测通过，纯净原版服也能优雅降级。

3. **20 Hz 流畅运动与自动反射神经**
   - **20 Hz 陆地走跑跳 + 3D 潜泳穿洞**：平滑转头与寻路，`r83` 新增洞穴浅水温和落底/深水垂直阻尼稳挖、8 tick 挖掘防抖宽限、以及空桶 `SOURCE_ONLY` 多点水面射线校准；另有下界 `y < 120` 天顶高度护栏。
   - **毫秒级急停与生存反射**：公屏喊 `stop` / `停下` / `停止` / `住手` 瞬间中断动作；内置溺水/岩浆/坠落/低血量自救、深坑多半径撤退、远程枪/弓/弩/法杖优先拉扯、以及连续 4 击零伤自动 `TARGET_IMMUNE` 脱离。

4. **零踩坑 Jar-in-Jar 部署 & 多人安全门禁**
   - **客户端 0 必装模组**（`displayTest = "IGNORE_ALL_VERSION"`），普通玩家原版客户端或整合包客户端直接进服就能聊；客户端模组仅用于可选 OP 右键配置界面、皮肤同步与 Tier-1 视觉帧。
   - 管理命令 `/amcp` 与 `/playerengine relog|tpto` 默认要求 OP 2 级权限（`/amcp character list` 对全服开放），Tier-1 视觉帧校验发送者 UUID。

### 安装方式（服务端只需 1 个 AMCP 包 + 3 个公开前置）

- **主文件**：上传下载的 `amcp-0.1.0-beta.2-neoforge-1.21.1.jar` 到服务端 `mods/`；
- **公开前置**（Minecraft `1.21.1` + NeoForge `>= 21.1`）：
  1. **SiliconeDolls**（`>= 1.0.0`）
  2. **RollingGate**（`>= 1.1.0+build.51`）
  3. **Architectury**（`>= 13.0.8`）
- **无需另下 PlayerEngine**：修改版 `PlayerEngine (AMCP fork)` 已通过 NeoForge **Jar-in-Jar** 自动内嵌在主包内部，**切勿**再放入原版 PlayerEngine。
- 首次启动后填写自动生成的 `config/amcp/mind.properties`（任意 OpenAI 兼容模型接口 / API Key），或通过 OP 右键配置界面直接填写接口并点击模型框自动搜出全部可用模型点选切换。

### v0.1.0-beta.2 更新内容（对比 beta.1）
- **全面英文自动适配**：所有非中文 Minecraft 客户端语言设置下，配置弹窗/皮肤选择界面的全部文案、服务端提示、以及 `"我的脑子丢掉啦~"`（`My brain went missing~`）、`"正在发呆中~"`（`Daydreaming~`）与反射/聊天提示一律自动切换为地道英文；
- **主流可搜索模型下拉选择器**：配置界面鼠标左键点击模型输入框（或右侧 `▼` 按钮），自动向当前接口拉取并列出全部可用 `/models` 模型，支持实时打字筛选、滚轮翻页与点击一键切换。

### 测试与已知边界

- 自动化门禁（`build=2026-11-27.r83`）：`:verifyBannedPatterns` 通过、`JUnit` **`95/95`** 通过、NeoForge `GameTest` **`266/266`** 全通过；
- 多环境验收：纯净原版 `1.21.1`、Create `6.0.10` + 精妙背包、云端 ATM10（400+ Mod）及模拟多人并发（3 玩家 + 2 AI）均已通过；
- 本版本标为 **`v0.1.0-beta.1`（公开测试版）**，欢迎在 GitHub Issues 反馈各种极限地形或冷门模组交互体验。

---

## English Release Notes (GitHub / Modrinth / CurseForge)

### Highlights

- **Autonomous Living-Player Presence & Persistent Memory**:
  - Dual-lane async LLM brain (**V5 18 Orthogonal Tools**): `CHAT` replies stay fast even while `WORKER` mines, explores, crafts, or builds in the background.
  - Persistent SQLite + FTS5 memory, cross-session `ai_notes`, and 90-second per-speaker conversation isolation.
- **Plays Modpacks Like a Real Player (ATM10 400+ Mods Tested)**:
  - Live `100k+` recipe indexing and pure server-side **Modonomicon / Patchouli / GuideME** guidebook reading (zero `ClientLevel` / `I18n` crashes).
  - Capability-First `ModpackSpi` supports **FTB Quests**, **Sophisticated Backpacks**, **Curios**, **Waystones**, and **JourneyMap**, with graceful fallback on pure vanilla servers.
- **Smooth 20 Hz Locomotion & Automatic Reflexes**:
  - Dedicated pre-tick `SmoothLocomotionController` and `WaterLocomotionController` (3D sprint swimming, 1-block dive tunnels, `r83` cave-water mining stabilization with shallow-floor settling & 8-tick LOS grace, and `SOURCE_ONLY` fluid-bucket aim verification).
  - Word-boundary instant stop (`stop` / `停下` / `停止` / `住手`), hazard reflexes (lava, drowning, fall clutch, pit-escape retreat), ranged-first combat (guns/bows/crossbows/staves switching to melee up close), and 4-hit `TARGET_IMMUNE` disengage.
- **Zero-Trap Install & Multiplayer Safety**:
  - **0 Required Client Mods** (`IGNORE_ALL_VERSION`); optional client mod adds OP config UI, skin sync, and Tier-1 vision.
  - Server requires only `amcp-0.1.0-beta.2-neoforge-1.21.1.jar` + **3 public dependencies**: `SiliconeDolls >= 1.0.0`, `RollingGate >= 1.1.0+build.51`, and `Architectury >= 13.0.8`. Modified `PlayerEngine (AMCP fork)` (LGPL-3.0) is bundled via NeoForge **Jar-in-Jar** inside `META-INF/jarjar/`. Do **not** install upstream PlayerEngine separately.
  - Admin `/amcp` commands and `/playerengine relog|tpto` require OP level 2; Tier-1 vision validates the target player UUID.

### What's New in v0.1.0-beta.2
- **Automatic English Localization**: Any non-Chinese Minecraft client language now uses English across all client config/skin UI screens, server config feedback, and companion chat fallbacks (including `"Daydreaming~"` and `"My brain went missing~"`).
- **Searchable Model Picker Dropdown**: Left-clicking the Model field (or the `▼` button) in the config UI queries the configured `/models` endpoint, lists all available models with live search filtering, mouse-wheel scrolling, and click-to-switch.

### Verification & License

- Automated gate (`build=2026-11-27.r83`): `:verifyBannedPatterns` PASS, **`95/95`** JUnit PASS, **`266/266`** NeoForge GameTests PASS across Pure Vanilla 1.21.1, Create 6.0.10 pack, ATM10 400+ mods, and simulated multiplayer.
- License: **GPL-3.0-or-later** (`PlayerEngine (AMCP fork)` & `Architectury` under **LGPL-3.0**). Source & Issues: https://github.com/aaravmehrotr270-create/AMCP (author: `jiuqio`).
