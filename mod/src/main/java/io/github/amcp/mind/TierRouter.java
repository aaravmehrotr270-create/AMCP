package io.github.amcp.mind;

import java.util.List;
import java.util.Locale;

/**
 * Deterministic FAST/DEEP routing (vx1 §10.2). No model call decides the tier:
 * a short social chat with no action vocabulary and no tool call in the previous
 * turn goes FAST; everything else stays DEEP.
 */
public final class TierRouter {
    public enum Tier { FAST, DEEP }

    public static final int FAST_MAX_CHARS = 60;

    /** Action vocabulary lifted from the tool surface, plus common Chinese verbs. */
    private static final List<String> ACTION_WORDS = List.of(
            "stop", "follow", "goto", "go", "collect", "pickup", "pick", "build",
            "mine", "mineblock", "dig", "digarea", "chop", "list", "resume", "status", "say", "bindbed", "look",
            "craft", "smelt", "stonecut", "smith", "equip", "drop", "place", "use", "recipe",
            "highlight", "watch", "unwatch", "radar", "inspect", "search", "registry", "modpack",
            "quest", "quests", "chapter", "reward", "claim", "backpack", "accessory", "accessories", "curio", "waystone",
            "menu", "click", "slot", "eat", "food", "sleep", "bed", "attack", "kill", "fight",
            "interact", "trade", "breed", "feed", "shear", "entity",
            "停下", "停止", "住手", "过来", "跟着", "跟上", "挖", "挖掉", "挖掘", "挖坑", "平地", "砍", "去",
            "来", "拿", "捡", "收集", "盖", "建", "造", "给", "放", "打开", "点击", "关闭", "界面", "菜单", "槽位",
            "高亮", "标记", "追踪", "radar", "雷达", "检查", "查", "检索", "注册表", "模组", "整合包",
            "任务", "任务书", "章节", "奖励", "领奖", "背囊", "背包", "配饰", "饰品", "石碑", "墓碑",
            "找到", "吃", "食物", "饥饿", "睡", "睡觉", "入睡", "打", "攻击", "杀", "击败", "击杀",
            "交互", "交易", "繁殖", "喂", "剪", "跟", "绑定", "床", "重生", "记住", "记得", "家", "箱",
            "继续", "接着", "棚", "房", "投影", "刷新", "重检", "返工", "反工", "看看", "看下", "看一下",
            "烧", "炼", "熔炉", "切石", "锻造", "合成", "做", "穿", "戴", "装备", "扔", "丢", "配方");

    private TierRouter() {
    }

    public static Tier route(String text, boolean previousTurnHadToolCall) {
        if (text == null || text.isBlank()) return Tier.DEEP;
        if (previousTurnHadToolCall) return Tier.DEEP;
        if (text.strip().length() > FAST_MAX_CHARS) return Tier.DEEP;
        return hasActionWord(text) ? Tier.DEEP : Tier.FAST;
    }

    public static boolean hasActionWord(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        for (String token : normalized.split("[^a-z0-9]+")) {
            if (ACTION_WORDS.contains(token)) return true;
        }
        for (String word : ACTION_WORDS) {
            if (word.charAt(0) > 127 && normalized.contains(word)) return true;
        }
        return false;
    }
}
