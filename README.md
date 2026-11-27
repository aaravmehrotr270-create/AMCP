# AMCP — Autonomous Minecraft Companion Player

> **不只是站在原地陪聊的 NPC —— 她是一位真正以玩家身份进服、会自己琢磨过日子、也能像真实玩家一样陪你推大型整合包的 AI 同伴。**
> **Not a static chatbot NPC — an autonomous server-side companion who actually plays Minecraft and big modpacks alongside you like a real teammate.**

`Minecraft 1.21.1` · `NeoForge >= 21.1` · **Client: `0` Mods Required** · `v0.1.0-beta.1` · `GPL-3.0-or-later` · Author: `jiuqio`

---

## 为什么她玩起来像个「活人」？（中文介绍）

### 核心亮点

1. **自主「活人感」与持久化长期记忆**
   - **聊干分离的双通道异步大脑（V5 18 个正交工具）**：独创低延迟 `CHAT` 通道与长程行动 `WORKER` 通道解耦运行——她可以一边下矿、造房、翻箱子，一边和你在公屏自然搭话，不会说完一句话卡住手头动作，也不会干起活来就变成锯嘴葫芦。
   - **真正记得你与过往经历**：基于 SQLite + FTS5 持久化对话与世界记忆，外加跨会话可演进经验笔记 `ai_notes`——记得谁是同伴、基地与箱子坐标、自己踩过的坑，重启服务器也不失忆。
   - **多玩家同服不串线**：按说话玩家隔离 90 秒多轮对话连续性，支持私名呼叫与群组呼应。

2. **像真实玩家一样玩大型整合包（ATM10 400+ Mod 实测）**
   - **不写死原版表，直接读懂整个整合包**：开服异步索引全服 10 万+ 动态配方，并用服务端纯文本桥直读 40+ 本 **Modonomicon / Patchouli / GuideME** 整合包指导书（Dedicated Server 零 `ClientLevel` / `I18n` 崩溃）。
   - **Capability-First 通用 SPI（`ModpackSpi`）**：原生兼容 **FTB Quests**（进度引导）、**Sophisticated Backpacks / 便携背包**（自动存余料而不误动熔炉/远程武器）、**Curios / Accessories**（饰品槽）、**Waystones / JourneyMap / FTB Chunks**（地标路径点）与机械/魔法模组容器；在零模组的纯净原版 1.21.1 服也能优雅降级运行。

3. **20 Hz 丝滑运动 + 洞穴复杂地形稳态**
   - **陆地与 3D 水中分轨预刻控制**：地面跑跳平滑预瞄转头不鬼畜（`SmoothLocomotionController`），水中支持 3D 潜泳、穿 1 格水下通道、浅水落底稳挖与深水垂直阻尼（`r83` 洞穴水池不乱跳不断挖，空桶自动校准 `SOURCE_ONLY` 水面射线）。
   - **下界与复杂地形护栏**：自动约束下界天顶高度（`y < 120` 避开基岩顶），支持坑洞多半径脱困、自动插火把与临时垫脚清理。

4. **毫秒级「自动反射神经」与自我保全**
   - **最高优先级口令急停**：无论在挖矿、跑图、造房还是翻箱子，公屏喊一声 `stop` / `停下` / `停止` / `住手`（严格词边界）立刻刹车让出控制权。
   - **生存反射护盾（`SafetyGovernor`）**：遇岩浆/火焰、窒息/溺水、高空坠落（落地水/潜行护边）与低血量自动介入自救与撤离，危机解除后自动衔接挂起的任务继续干活。
   - **远程优先战斗 & 免疫怪识别**：背包有枪械/弓/弩/法杖与弹药时远程优先拉扯、贴脸平滑切近战；连续 4 次零伤害自动触发 `TARGET_IMMUNE` 撤退，自动避开无敌怨灵（如 `evilcraft:vengeance_spirit`）避免傻砍空气。

5. **零踩坑部署 & 多人服安全**
   - **客户端 0 必装模组（`IGNORE_ALL_VERSION`）**：朋友直接用原版客户端或现有整合包客户端连进服务器就能聊、就能玩；客户端仅作可选增强（OP 右键配置界面、皮肤同步、Tier-1 视觉截帧）。
   - **服务端仅需 3 个公开前置 + 内嵌引擎**：修改版 `PlayerEngine (AMCP fork)`（LGPL-3.0）已通过 NeoForge **Jar-in-Jar** 自动打包在单文件内，开服零手动拼装。
   - **OP 2 级安全门禁**：`/amcp` 管理命令与 `/playerengine relog|tpto` 默认需要 OP 2 级权限；Tier-1 视觉帧校验发送者 UUID，防止多人服恶意伪造视角。

### 零踩坑三步开服

1. **准备服务端前置**（Minecraft `1.21.1` + NeoForge `>= 21.1`）：将 `amcp-0.1.0-beta.1-neoforge-1.21.1.jar` 与下面 **3 个现成公开模组** 放入服务端 `mods/`（**不要**额外安装原版 PlayerEngine）：
   - **SiliconeDolls**（`>= 1.0.0`）
   - **RollingGate**（`>= 1.1.0+build.51`）
   - **Architectury**（`>= 13.0.8`）
2. **启动服务器一次**：自动在 `config/amcp/mind.properties` 生成带注释的模型配置模板（不覆盖已有文件）。
3. **填入大模型凭据**：编辑 `config/amcp/mind.properties`（或配置环境变量 `AMCP_MODEL_*`），支持任意 OpenAI 兼容接口（DeepSeek / OpenAI / 本地 Ollama 等），保存后最多 60 秒热重连生效，公屏直接说话即可互动（如 `XiaoJing 你好`）。

### 指令与权限

| 指令 | 最低 OP 权限 | 说明 |
| :--- | :--- | :--- |
| `/amcp character list` | `0`（所有玩家） | 查看当前在线的 AI 同伴列表 |
| `/amcp debug [todos [name]]` | `2`（OP） | 查看运行时状态、脑通道延迟、TPS 与事件日志 |
| `/amcp build <status\|resume\|refresh\|start>` | `2`（OP） | 查看或控制建筑会话 |
| `/amcp character <spawn\|despawn\|delete\|remove> <name>` | `2`（OP） | 管理同伴实体（名称校验 `[A-Za-z0-9_]{1,16}`） |
| `/amcp chat <text>` | `2`（OP / 控制台） | 从控制台向公屏聊天流注入对话 |
| `/playerengine <relog\|tpto\|...>` | `2`（OP） | 引擎级管理命令 |

---

## English Overview

> **Not a static chatbot NPC — an autonomous server-side companion player who lives, mines, explores, fights, and actually plays big modpacks alongside you.**

### Why AMCP Feels Alive

- **Autonomous Living-Player Presence & Persistent Memory**:
  - **Dual-Lane Async LLM Mind (V5 18 Orthogonal Tools)**: Separates instant `CHAT` conversation from multi-step `WORKER` task execution — companions keep chatting naturally while mining, crafting, or building.
  - **SQLite + FTS5 Memory & `ai_notes`**: Remembers players, base landmarks, container inventories, and self-learned survival/modpack notes across server restarts, with 90-second per-speaker conversation isolation.
- **Plays Modpacks Like a Real Player (Verified on ATM10 400+ Mods)**:
  - Indexes `100k+` dynamic recipes at runtime and reads `40+` **Modonomicon / Patchouli / GuideME** guidebooks on pure dedicated servers (zero `ClientLevel` / `I18n` server crashes).
  - **Capability-First `ModpackSpi`**: Integrates **FTB Quests**, **Sophisticated Backpacks**, **Curios / Accessories**, **Waystones / JourneyMap / FTB Chunks**, and modded block entities while degrading cleanly on pure vanilla 1.21.1 servers.
- **Smooth 20 Hz Land/Water Locomotion**:
  - Dedicated pre-tick `SmoothLocomotionController` and `WaterLocomotionController` (3D sprint swimming, 1-block dive tunnels, stabilized shallow/deep cave-water block breaking, Nether ceiling `y < 120` guards, and source-aware fluid bucket scooping).
- **Automatic Reflexes & Survival Instincts**:
  - Instant word-boundary reflex interrupt (`stop` / `停下` / `停止` / `住手`).
  - Automatic hazard reflexes (`SafetyGovernor`) for lava, drowning, fall clutch, low HP pit-escape retreat, ranged-first combat (guns/bows/crossbows/staves switching to melee up close), and 4-hit `TARGET_IMMUNE` disengage.
- **Zero-Trap Deployment & Multiplayer Safety**:
  - **0 Required Client Mods** (`displayTest = "IGNORE_ALL_VERSION"`). Vanilla/unmodded clients join and interact directly (client install is optional for the OP right-click config UI, skin sync, and Tier-1 vision capture).
  - Server needs only `amcp-0.1.0-beta.1-neoforge-1.21.1.jar` + **3 public external mods** (`SiliconeDolls >= 1.0.0`, `RollingGate >= 1.1.0+build.51`, `Architectury >= 13.0.8`). Modified `PlayerEngine (AMCP fork)` (LGPL-3.0) is embedded via NeoForge **Jar-in-Jar** inside `META-INF/jarjar/` — do **not** install upstream PlayerEngine separately.

### Build from Source & Verification

Requires **JDK 21** (`mod` links `../playerengine-fork` via Gradle composite build):

```bash
cd mod
./gradlew :verifyBannedPatterns :test :runGameTestServer :shadowJar
```

- Verified gate baseline (`2026-11-27.r83`): `:verifyBannedPatterns` PASS, **`95/95`** JUnit tests PASS, **`266/266`** NeoForge GameTests PASS, and validated across Pure Vanilla 1.21.1, Create 6.0.10 + SophisticatedBackpacks, ATM10 (400+ mods dedicated server), and simulated 3-player + 2-bot multiplayer.

### License & Attributions

- AMCP is licensed under **GNU GPL-3.0-or-later** ([LICENSE](LICENSE)).
- Bundles modified **PlayerEngine (AMCP fork)** under **GNU LGPL-3.0** and lists third-party library attributions in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
- Author: **jiuqio** · Repository: https://github.com/aaravmehrotr270-create/AMCP
