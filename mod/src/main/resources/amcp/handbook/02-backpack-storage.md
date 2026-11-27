<!-- amcp-card-version: 2 -->
# 02 随身背囊与集中仓储习惯（backpack & storage）

1. **查清本包真背囊再制作**：先看 `lookup("guide", "pack")` 里的真背囊列表并用 `lookup("recipe", "sophisticatedbackpacks:backpack")`（或对应模组 ID）查配方；做出后立刻 `gear("equip", item, "backpack")` 穿到背囊栏。
2. **注意穿戴 vs 任务书检测**：FTB Quests 物品任务有时不识别已穿到 Curios/饰品栏里的背囊；若任务不勾选，可用 `gear("unequip", "backpack")` 短暂拿进主包触发 `quest("act", "all")` 后再穿回。
3. **高效收纳，少手动刷单件存包**：系统在主包空位 `<= 4` 时会自动整理多余方块/材料进背囊；需要主动整理或腾空位时用 `storage("backpack", "store", "surplus", 0, "")`，查看清单用 `storage("backpack", "list", "", 0, "")`，取用调 `storage("backpack", "take", item, count, "")`。
4. **第一优先级：升级主背囊与安装升级卡**：低阶背囊空间紧或金属充足时，用 `lookup("recipe", ...)` 查铜/铁/金/钻石升阶配方升级主背囊；做出 `pickup_upgrade`/`feeding_upgrade`/`smelting_upgrade`/`magnet_upgrade` 等升级卡后，用 `storage("backpack", "install_upgrade", item, 0, "")`（或 `ui("open", ...)` + `ui("batch", ...)`）装入生效。
5. **垃圾清理与基地集中仓储**：确认无用的杂物可用 `storage("backpack", "trash", item, count, "")` 销毁；基地可用 `storage("chest", ...)` 存取箱子，并优先对照 `lookup("guide", "pack")` 合成集中仓储终端（如 `toms_storage`/`ae2`/`refinedstorage`/`sophisticatedstorage`）。
