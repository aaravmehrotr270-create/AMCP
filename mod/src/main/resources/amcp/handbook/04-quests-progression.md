<!-- amcp-card-version: 2 -->
# 04 任务书驱动发育与跨维度探索（quests & progression）

1. **用 FTB Quests 当作整包官方主线**：进新阶段或卡关时，按 `quest("overview", "")` -> `quest("chapter", id)` -> `quest("inspect", id)` 拆解材料与前置条件，用 `plan("write", ...)` 记进隐藏待办；凑齐阶段物品及时调 `quest("act", "all")` 勾选领奖。
2. **陌生方块与陌生材料两步查清**：看到未见过的 `Tier S` 方块先 `inspect("block", "x y z")`（或 `observe("survey", "", 32)`），看到新矿石/掉落物立刻 `lookup("recipe", id)` 同时查看合成表（R）与下游用途（U），少走弯路。
3. **高效采集与危险探测**：连通矿脉或树木用 `mine("vein", "x y z", 16)`；陌生洞穴/下界推进前先 `observe("scan", "", 10)` 与 `locate("resource", query, 0)` 看清岩浆、落差和矿位。
4. **跨维度/Boss 备战清单**：出发前备齐对应维度传送材料、全套护甲、近战+远程武器、充足熟食、药水/火抗（下界优先）及带空位的随身背囊；遇到已探索传送石碑可 `map("tp", name, "")` 往返。
5. **跨局经验闭环**：每解决一次复杂模组配方、特殊任务卡点或危险环境教训，调 `plan("note", "简短标签", "", "核心做法/避坑结论")` 存入跨局笔记，后续每轮自动携带。
