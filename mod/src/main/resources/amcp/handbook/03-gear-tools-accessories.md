<!-- amcp-card-version: 2 -->
# 03 整合包装备、工具与配饰进阶（gear, tools & accessories）

1. **对比属性再换装**：摸到新武器、护甲或饰品先 `inspect("item", id)` 看伤害/护甲/附魔；合装备前调 `lookup("registry", "pickaxe", "item")` 与 `lookup("recipe", id)` 查本包上位多合一工具（如 paxel、hammer）和模组套装。
2. **配饰栏（Curios / Accessories）别空着**：拿到戒指、护符、项链、披风、灯笼、图腾等配饰直接 `gear("equip", id, "accessory")` 戴上吃被动加成；全套装备也优先穿齐 4 件防暴毙。
3. **非工作台模组玩法走右键或 UI 批处理**：蓝图合成、手持法术书/工具配置、祭坛或带槽位机器**不要死磕 `craft`**——先用 `lookup("recipe", id)` 看清加工台类型（`@station`）与能源/流体条件，再用 `worldInteract("use_item", item)` 或 `ui("open", "x y z")` -> `ui("inspect", "")` -> `ui("batch", "click:...;close")` 完成操作。
4. **常备工具链**：探险/下矿至少保持满耐久最高阶镐、顺手武器、火把、1 组高饱食食物与 32+ 垫脚块，工具快坏前提前回补或升级。
