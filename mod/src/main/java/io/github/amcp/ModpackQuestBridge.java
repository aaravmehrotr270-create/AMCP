package io.github.amcp;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Soft reflection bridge to FTB Quests ({@code dev.ftb.mods.ftbquests}) and installed NeoForge
 * modpack metadata ({@link ModList}). Allows AI companions to read the modpack quest book,
 * inspect tutorial chapters, tick checkmarks, submit non-consuming item tasks (syncing with the
 * host player's quest book), claim quest rewards, and survey installed content mods.
 */
public final class ModpackQuestBridge {

    private static final Pattern FORMAT_CODE_PATTERN = Pattern.compile("(?i)[&§][0-9a-fk-or]");
    private static final Map<UUID, Long> LAST_PASSIVE_SYNC_TICKS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, String> TASK_PRIMARY_ITEM_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long PASSIVE_SYNC_INTERVAL_TICKS = 200L;

    private static final Set<String> INFRA_MOD_PREFIXES = Set.of(
            "minecraft", "neoforge", "amcp", "playerengine", "architectury", "cloth_config",
            "ftblibrary", "ftbultimine", "jei", "rei", "emi", "jade", "appleskin", "spark",
            "ferritecore", "modernfix", "immediatelyfast", "entityculling", "c2me", "noisium",
            "lithium", "radium", "canary", "badoptimizations", "clumps", "fastipping",
            "kotlinforforge", "fzzy_config", "yet_another_config_lib", "forgeconfigapiport",
            "puzzleslib", "balm", "moonlight", "placebo", "apothic_attributes", "curios",
            "geckolib", "azurelib", "smartbrainlib", "caelus", "citadel", "blueprint",
            "structure_gel", "terrablender", "cristellib", "resourcefullib",
            "athena", "cupboard", "collective", "supermartijn642", "oowo", "owo"
    );

    private static volatile boolean initialized;
    private static volatile boolean ftbQuestsAvailable;

    private static Field serverQuestFileInstanceField;
    private static Method getOrCreateTeamDataMethod;
    private static Method withPlayerContextMethod;
    private static Method getAllChaptersMethod;
    private static Method markDirtyMethod;

    private static Method getCodeStringMethod;
    private static Method getCodeStringForFilenameMethod;
    private static Method getRawTitleMethod;
    private static Method getTitleMethod;
    private static Method getAltTitleMethod;
    private static Method getTranslationManagerMethod;
    private static Method getLocaleMethod;
    private static Method getFallbackLocaleMethod;
    private static Method tmGetStringTranslationMethod;
    private static Method tmGetStringListTranslationMethod;
    private static Object tkTitle;
    private static Object tkQuestSubtitle;
    private static Object tkQuestDesc;
    private static Object tkChapterSubtitle;

    private static Class<?> chapterClassRef;
    private static Method chapterGetQuestsMethod;
    private static Method chapterGetFilenameMethod;
    private static Method chapterGetPathMethod;

    private static Method questGetTasksMethod;
    private static Method questGetRewardsMethod;
    private static Method questGetRawSubtitleMethod;
    private static Method questGetRawDescriptionMethod;
    private static Method questGetChapterMethod;
    private static Method questStreamDependenciesMethod;

    private static Method teamGetNameMethod;
    private static Method teamIsCompletedMethod;
    private static Method teamCanStartTasksMethod;
    private static Method teamAreDependenciesCompleteMethod;
    private static Method teamGetRelativeProgressMethod;
    private static Method teamGetProgressMethod;
    private static Method teamHasUnclaimedRewardsMethod;
    private static Method teamIsRewardClaimedMethod;
    private static Method teamClaimRewardMethod;

    private static Class<?> checkmarkTaskClass;
    private static Class<?> itemTaskClass;
    private static Method taskGetMaxProgressMethod;
    private static Method taskConsumesResourcesMethod;
    private static Method taskSubmitTaskMethod;
    private static Method taskSubmitTaskWithStackMethod;
    private static Method playerInventorySummaryBuildMethod;
    private static Method itemTaskIsOnlyFromCraftingMethod;
    private static Method itemTaskGetItemStackMethod;
    private static Method itemTaskTestMethod;
    private static Method smartFilterGetStringMethod;

    private static Class<?> itemRewardClass;
    private static Method itemRewardGetItemMethod;
    private static Method itemRewardGetCountMethod;

    private static volatile boolean ftbTeamsAvailable;
    private static Method ftbTeamsApiMethod;
    private static Method ftbTeamsIsManagerLoadedMethod;
    private static Method ftbTeamsGetManagerMethod;
    private static Method teamMgrArePlayersInSameTeamMethod;
    private static Method teamMgrGetTeamForPlayerMethod;
    private static Class<?> playerTeamClass;
    private static Class<?> partyTeamClass;
    private static Method playerTeamCreatePartyMethod;
    private static Method partyTeamJoinMethod;
    private static Method partyTeamLeaveMethod;

    private ModpackQuestBridge() {}

    private static Method findMethodOrNull(Class<?> owner, String name, Class<?>... params) {
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException missing) {
            return null;
        }
    }

    private static synchronized void ensureInitialized() {
        if (initialized) return;
        initialized = true;
        try {
            Class<?> sqfClass = Class.forName("dev.ftb.mods.ftbquests.quest.ServerQuestFile");
            Class<?> qobClass = Class.forName("dev.ftb.mods.ftbquests.quest.QuestObjectBase");
            Class<?> qoClass = Class.forName("dev.ftb.mods.ftbquests.quest.QuestObject");
            Class<?> chapterClass = Class.forName("dev.ftb.mods.ftbquests.quest.Chapter");
            Class<?> questClass = Class.forName("dev.ftb.mods.ftbquests.quest.Quest");
            Class<?> teamDataClass = Class.forName("dev.ftb.mods.ftbquests.quest.TeamData");
            Class<?> taskClass = Class.forName("dev.ftb.mods.ftbquests.quest.task.Task");
            Class<?> rewardClass = Class.forName("dev.ftb.mods.ftbquests.quest.reward.Reward");
            checkmarkTaskClass = Class.forName("dev.ftb.mods.ftbquests.quest.task.CheckmarkTask");
            itemTaskClass = Class.forName("dev.ftb.mods.ftbquests.quest.task.ItemTask");
            itemRewardClass = Class.forName("dev.ftb.mods.ftbquests.quest.reward.ItemReward");

            serverQuestFileInstanceField = sqfClass.getField("INSTANCE");
            getOrCreateTeamDataMethod = sqfClass.getMethod("getOrCreateTeamData", Entity.class);
            withPlayerContextMethod = sqfClass.getMethod("withPlayerContext", ServerPlayer.class, Runnable.class);
            getAllChaptersMethod = sqfClass.getMethod("getAllChapters");
            markDirtyMethod = sqfClass.getMethod("markDirty");

            getTranslationManagerMethod = findMethodOrNull(sqfClass, "getTranslationManager");
            getLocaleMethod = findMethodOrNull(sqfClass, "getLocale");
            getFallbackLocaleMethod = findMethodOrNull(sqfClass, "getFallbackLocale");

            getCodeStringMethod = qobClass.getMethod("getCodeString");
            getCodeStringForFilenameMethod = findMethodOrNull(qobClass, "getCodeStringForFilename");
            getRawTitleMethod = qobClass.getMethod("getRawTitle");
            getTitleMethod = findMethodOrNull(qobClass, "getTitle");
            getAltTitleMethod = findMethodOrNull(qobClass, "getAltTitle");

            try {
                Class<?> tmClass = Class.forName("dev.ftb.mods.ftbquests.quest.translation.TranslationManager");
                Class<?> tkClass = Class.forName("dev.ftb.mods.ftbquests.quest.translation.TranslationKey");
                tmGetStringTranslationMethod = findMethodOrNull(
                        tmClass, "getStringTranslation", qobClass, String.class, tkClass);
                tmGetStringListTranslationMethod = findMethodOrNull(
                        tmClass, "getStringListTranslation", qobClass, String.class, tkClass);
                tkTitle = tkClass.getField("TITLE").get(null);
                tkQuestSubtitle = tkClass.getField("QUEST_SUBTITLE").get(null);
                tkQuestDesc = tkClass.getField("QUEST_DESC").get(null);
                tkChapterSubtitle = tkClass.getField("CHAPTER_SUBTITLE").get(null);
            } catch (Throwable transErr) {
                AMCP.LOG.warn("[AMCP] FTB Quests TranslationManager optional bind skipped: {}", transErr.toString());
            }

            chapterClassRef = chapterClass;
            chapterGetQuestsMethod = chapterClass.getMethod("getQuests");
            chapterGetFilenameMethod = findMethodOrNull(chapterClass, "getFilename");
            chapterGetPathMethod = findMethodOrNull(chapterClass, "getPath");

            questGetTasksMethod = questClass.getMethod("getTasks");
            questGetRewardsMethod = questClass.getMethod("getRewards");
            questGetRawSubtitleMethod = findMethodOrNull(questClass, "getRawSubtitle");
            questGetRawDescriptionMethod = findMethodOrNull(questClass, "getRawDescription");
            questGetChapterMethod = questClass.getMethod("getChapter");
            questStreamDependenciesMethod = questClass.getMethod("streamDependencies");

            teamGetNameMethod = teamDataClass.getMethod("getName");
            teamIsCompletedMethod = teamDataClass.getMethod("isCompleted", qoClass);
            teamCanStartTasksMethod = teamDataClass.getMethod("canStartTasks", questClass);
            teamAreDependenciesCompleteMethod = teamDataClass.getMethod("areDependenciesComplete", questClass);
            teamGetRelativeProgressMethod = teamDataClass.getMethod("getRelativeProgress", qoClass);
            teamGetProgressMethod = teamDataClass.getMethod("getProgress", taskClass);
            teamHasUnclaimedRewardsMethod = teamDataClass.getMethod("hasUnclaimedRewards", UUID.class, qoClass);
            teamIsRewardClaimedMethod = teamDataClass.getMethod("isRewardClaimed", UUID.class, rewardClass);
            teamClaimRewardMethod = teamDataClass.getMethod("claimReward", ServerPlayer.class, rewardClass, boolean.class);

            taskGetMaxProgressMethod = taskClass.getMethod("getMaxProgress");
            taskConsumesResourcesMethod = taskClass.getMethod("consumesResources");
            taskSubmitTaskMethod = taskClass.getMethod("submitTask", teamDataClass, ServerPlayer.class);
            taskSubmitTaskWithStackMethod = findMethodOrNull(
                    itemTaskClass, "submitTask", teamDataClass, ServerPlayer.class, ItemStack.class);
            if (taskSubmitTaskWithStackMethod == null) {
                taskSubmitTaskWithStackMethod = findMethodOrNull(
                        taskClass, "submitTask", teamDataClass, ServerPlayer.class, ItemStack.class);
            }
            itemTaskIsOnlyFromCraftingMethod = findMethodOrNull(itemTaskClass, "isOnlyFromCrafting");
            itemTaskGetItemStackMethod = itemTaskClass.getMethod("getItemStack");
            itemTaskTestMethod = itemTaskClass.getMethod("test", ItemStack.class);
            try {
                Class<?> sfClass = Class.forName("dev.ftb.mods.ftbfiltersystem.registry.item.SmartFilterItem");
                smartFilterGetStringMethod = findMethodOrNull(sfClass, "getFilterString", ItemStack.class);
            } catch (Throwable filterInitErr) {
                AMCP.LOG.debug("[AMCP] SmartFilterItem optional bind skipped: {}", filterInitErr.toString());
                smartFilterGetStringMethod = null;
            }
            try {
                Class<?> summaryClass = Class.forName("dev.ftb.mods.ftbquests.util.PlayerInventorySummary");
                playerInventorySummaryBuildMethod = findMethodOrNull(summaryClass, "build", ServerPlayer.class);
            } catch (Throwable summaryErr) {
                AMCP.LOG.warn("[AMCP] FTB Quests PlayerInventorySummary optional bind skipped: {}", summaryErr.toString());
            }

            itemRewardGetItemMethod = findMethodOrNull(itemRewardClass, "getItem");
            itemRewardGetCountMethod = findMethodOrNull(itemRewardClass, "getCount");

            ftbQuestsAvailable = true;
            AMCP.LOG.info("[AMCP] FTB Quests server bridge initialized (translationManager={})",
                    tmGetStringTranslationMethod != null);
        } catch (ClassNotFoundException e) {
            ftbQuestsAvailable = false;
        } catch (Throwable t) {
            ftbQuestsAvailable = false;
            AMCP.LOG.warn("[AMCP] FTB Quests reflection init failed: {}", t.toString());
        }

        try {
            Class<?> apiHolderClass = Class.forName("dev.ftb.mods.ftbteams.api.FTBTeamsAPI");
            Class<?> apiClass = Class.forName("dev.ftb.mods.ftbteams.api.FTBTeamsAPI$API");
            Class<?> teamMgrClass = Class.forName("dev.ftb.mods.ftbteams.api.TeamManager");
            playerTeamClass = Class.forName("dev.ftb.mods.ftbteams.data.PlayerTeam");
            partyTeamClass = Class.forName("dev.ftb.mods.ftbteams.data.PartyTeam");

            ftbTeamsApiMethod = apiHolderClass.getMethod("api");
            ftbTeamsIsManagerLoadedMethod = apiClass.getMethod("isManagerLoaded");
            ftbTeamsGetManagerMethod = apiClass.getMethod("getManager");
            teamMgrArePlayersInSameTeamMethod = teamMgrClass.getMethod("arePlayersInSameTeam", UUID.class, UUID.class);
            teamMgrGetTeamForPlayerMethod = teamMgrClass.getMethod("getTeamForPlayer", ServerPlayer.class);
            playerTeamCreatePartyMethod = playerTeamClass.getMethod(
                    "createParty", UUID.class, ServerPlayer.class, String.class, String.class, int.class, Set.class);
            partyTeamJoinMethod = partyTeamClass.getMethod(
                    "join", ServerPlayer.class, com.mojang.authlib.GameProfile.class);
            partyTeamLeaveMethod = partyTeamClass.getMethod("leave", UUID.class);
            ftbTeamsAvailable = true;
        } catch (ClassNotFoundException e) {
            ftbTeamsAvailable = false;
        } catch (Throwable t) {
            ftbTeamsAvailable = false;
            AMCP.LOG.warn("[AMCP] FTB Teams reflection init failed: {}", t.toString());
        }
    }

    /**
     * Automatically ensures all active AMCP companions are members of the online host player's
     * FTB Teams PartyTeam so quest book progress, team markers, and claimed chunk permissions are shared natively.
     */
    public static void ensureAllBotsInHostTeam(net.minecraft.server.MinecraftServer server) {
        if (server == null) return;
        ensureInitialized();
        if (!ftbTeamsAvailable) return;
        for (CharacterRuntime runtime : AMCP.REGISTRY.all()) {
            ServerPlayer bot = runtime.bot();
            if (bot != null && bot.isAlive()) {
                ensureBotInHostTeam(bot, null);
            }
        }
    }

    public static void ensureBotInHostTeam(ServerPlayer bot, String preferredHostName) {
        ensureInitialized();
        if (!ftbTeamsAvailable || bot == null || bot.getServer() == null) return;
        ServerPlayer host = resolveHostPlayer(bot, preferredHostName);
        if (host == null || host == bot) return;
        try {
            Object api = ftbTeamsApiMethod.invoke(null);
            if (api == null || !Boolean.TRUE.equals(ftbTeamsIsManagerLoadedMethod.invoke(api))) return;
            Object manager = ftbTeamsGetManagerMethod.invoke(api);
            if (manager == null) return;
            if (Boolean.TRUE.equals(teamMgrArePlayersInSameTeamMethod.invoke(manager, host.getUUID(), bot.getUUID()))) {
                return;
            }
            java.util.Optional<?> hostTeamOpt = (java.util.Optional<?>) teamMgrGetTeamForPlayerMethod.invoke(manager, host);
            java.util.Optional<?> botTeamOpt = (java.util.Optional<?>) teamMgrGetTeamForPlayerMethod.invoke(manager, bot);
            if (hostTeamOpt == null || hostTeamOpt.isEmpty() || botTeamOpt == null || botTeamOpt.isEmpty()) return;

            Object hostTeam = hostTeamOpt.get();
            Object botTeam = botTeamOpt.get();

            if (partyTeamClass.isInstance(botTeam) && !botTeam.equals(hostTeam)) {
                partyTeamLeaveMethod.invoke(botTeam, bot.getUUID());
            }
            if (playerTeamClass.isInstance(hostTeam)) {
                String partyName = host.getGameProfile().getName() + "的小队";
                hostTeam = playerTeamCreatePartyMethod.invoke(
                        hostTeam, host.getUUID(), host, partyName, "AMCP Companion Party", Integer.valueOf(0x55AAFF), Set.of());
            }
            if (partyTeamClass.isInstance(hostTeam)) {
                partyTeamJoinMethod.invoke(hostTeam, bot, bot.getGameProfile());
                AMCP.LOG.info("[AMCP] 已将 {} 自动拉入房主 {} 的 FTB Teams 队伍",
                        bot.getGameProfile().getName(), host.getGameProfile().getName());
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] ensureBotInHostTeam failed: {}", t.toString());
        }
    }

    private record TeamContext(Object questFile, Object primaryTeam, Object botTeam, ServerPlayer hostPlayer) {
        List<Object> distinctTeams() {
            if (primaryTeam == null && botTeam == null) return List.of();
            if (primaryTeam == null) return List.of(botTeam);
            if (botTeam == null || primaryTeam == botTeam || primaryTeam.equals(botTeam)) return List.of(primaryTeam);
            return List.of(primaryTeam, botTeam);
        }
    }

    private static TeamContext resolveTeamContext(ServerPlayer bot, String preferredHostName) {
        ensureInitialized();
        ensureBotInHostTeam(bot, preferredHostName);
        if (!ftbQuestsAvailable || bot == null || bot.getServer() == null) return null;
        try {
            Object questFile = serverQuestFileInstanceField.get(null);
            if (questFile == null) return null;
            Object botTeam = getOrCreateTeamDataMethod.invoke(questFile, bot);
            ServerPlayer host = resolveHostPlayer(bot, preferredHostName);
            Object hostTeam = host != null ? getOrCreateTeamDataMethod.invoke(questFile, host) : null;
            Object primary = hostTeam != null ? hostTeam : botTeam;
            return new TeamContext(questFile, primary, botTeam, host);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] FTB Quests resolveTeamContext failed: {}", t.toString());
            return null;
        }
    }

    private static ServerPlayer resolveHostPlayer(ServerPlayer bot, String preferredHostName) {
        if (bot == null || bot.getServer() == null) return null;
        List<ServerPlayer> players = bot.getServer().getPlayerList().getPlayers();
        if (preferredHostName != null && !preferredHostName.isBlank()) {
            String target = preferredHostName.strip();
            for (ServerPlayer candidate : players) {
                if (candidate != bot && !BodyAdapter.isAmcpBody(candidate)
                        && candidate.getGameProfile().getName().equalsIgnoreCase(target)) {
                    return candidate;
                }
            }
        }
        for (ServerPlayer candidate : players) {
            if (candidate != bot && !BodyAdapter.isAmcpBody(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    public static boolean hasFtbQuestsSupport() {
        ensureInitialized();
        return ftbQuestsAvailable;
    }

    private static boolean isExplicitAdvancementQuery(String raw) {
        if (raw == null || raw.isBlank()) return false;
        String q = raw.strip().toLowerCase(Locale.ROOT);
        return q.contains("advancement") || q.contains("成就") || q.equals("进度");
    }

    /**
     * Overview of FTB Quests chapters, unclaimed reward quests, and currently unlocked/startable quests.
     */
    public static String questOverview(ServerPlayer bot, String preferredHostName, String chapterOrQuery) {
        ModpackSpiBootstrap.ensureInitialized();
        if (!ftbQuestsAvailable || isExplicitAdvancementQuery(chapterOrQuery)) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.overview(bot, preferredHostName, chapterOrQuery))
                    .orElse("当前环境未加载任务或进度系统。");
        }
        TeamContext ctx = resolveTeamContext(bot, preferredHostName);
        if (ctx == null || ctx.primaryTeam() == null) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.overview(bot, preferredHostName, chapterOrQuery))
                    .orElse("当前环境未加载 FTB Quests 任务书数据（可改用 lookup(\"modpack\", \"\") 查看已安装模组）。");
        }
        try {
            passiveSyncNonConsumingTasks(ctx, bot);
            Collection<?> chapters = (Collection<?>) getAllChaptersMethod.invoke(ctx.questFile());
            if (chapters == null || chapters.isEmpty()) {
                return "FTB Quests 任务书为空（无章节）。";
            }
            String q = chapterOrQuery == null ? "" : chapterOrQuery.strip().toLowerCase(Locale.ROOT);
            StringBuilder sb = new StringBuilder();
            String teamName = cleanText(teamGetNameMethod.invoke(ctx.primaryTeam()));
            sb.append("【整合包任务书总览】当前队伍=").append(teamName);
            if (ctx.hostPlayer() != null && ctx.primaryTeam() != ctx.botTeam()) {
                sb.append("（已自动与玩家 ").append(ctx.hostPlayer().getGameProfile().getName()).append(" 的任务书同步进度）");
            }
            sb.append("\n章节进度:\n");

            List<Object> startableMatches = new ArrayList<>();
            List<Object> unclaimedQuests = new ArrayList<>();
            int totalQuestsAll = 0;
            int completedQuestsAll = 0;

            List<Object> sortedChapters = new ArrayList<>(chapters);
            sortedChapters.sort(Comparator.comparingInt(ModpackQuestBridge::chapterPriorityScore));

            for (Object chapter : sortedChapters) {
                Collection<?> quests = (Collection<?>) chapterGetQuestsMethod.invoke(chapter);
                if (quests == null || quests.isEmpty()) continue;
                String chapCode = codeOf(chapter);
                String chapFile = extractChapterFilename(chapter);
                String chapTitle = resolveTitle(ctx.questFile(), chapter);
                int chapTotal = quests.size();
                int chapDone = 0;
                int chapStartable = 0;

                boolean chapterMatched = q.isEmpty()
                        || chapTitle.toLowerCase(Locale.ROOT).contains(q)
                        || chapFile.toLowerCase(Locale.ROOT).contains(q)
                        || chapCode.toLowerCase(Locale.ROOT).equals(q);

                for (Object quest : quests) {
                    totalQuestsAll++;
                    boolean done = isCompleted(ctx.primaryTeam(), quest);
                    if (done) {
                        chapDone++;
                        completedQuestsAll++;
                    }
                    if (hasUnclaimedRewards(ctx, bot, quest)) {
                        unclaimedQuests.add(quest);
                    }
                    boolean startable = !done && canStartTasks(ctx.primaryTeam(), quest);
                    if (startable) {
                        chapStartable++;
                    }
                    if (!q.isEmpty()) {
                        if (chapterMatched || matchesQuestQuery(ctx.questFile(), quest, q)) {
                            if (startable || !done) startableMatches.add(quest);
                        }
                    } else if (startable) {
                        startableMatches.add(quest);
                    }
                }
                sb.append("  - [").append(chapFile).append("] ").append(chapTitle)
                        .append(": ").append(chapDone).append("/").append(chapTotal)
                        .append(" 完成, ").append(chapStartable).append(" 个可做\n");
            }

            sb.append("总进度: ").append(completedQuestsAll).append("/").append(totalQuestsAll).append(" 任务已完成。\n");

            if (!unclaimedQuests.isEmpty()) {
                sb.append("可领奖任务 (").append(unclaimedQuests.size()).append(" 个，可调 quest(\"act\", \"claim\") 一键领取):\n");
                int shown = 0;
                for (Object uq : unclaimedQuests) {
                    if (shown++ >= 6) break;
                    sb.append("  * #").append(codeOf(uq)).append(" ").append(resolveTitle(ctx.questFile(), uq))
                            .append(" -> 奖励: ").append(summarizeRewards(ctx, bot, uq)).append("\n");
                }
            }

            startableMatches.sort(Comparator.comparingInt(qObj -> questPriorityScore(ctx.primaryTeam(), bot, qObj)));
            sb.append(q.isEmpty() ? "当前推荐可做的任务 (前 10 项):\n" : "匹配 \"" + chapterOrQuery + "\" 的未完成任务:\n");
            if (startableMatches.isEmpty()) {
                sb.append("  (无匹配未完成任务，可换章节关键词或调 quest(\"overview\", \"\") 查看全局)");
            } else {
                int limit = Math.min(10, startableMatches.size());
                for (int i = 0; i < limit; i++) {
                    Object quest = startableMatches.get(i);
                    sb.append("  ").append(i + 1).append(". ")
                            .append(formatQuestCompactLine(ctx, bot, quest)).append("\n");
                }
                sb.append("提示: 调 quest(\"inspect\", \"#任务ID或关键词\") 查看任务详细说明；调 quest(\"act\", \"all\") 可自动勾选阅读任务、提交已持有物品进度并领取奖励。");
            }
            return sb.toString().strip();
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] questOverview failed: {}", t.toString());
            return "读取 FTB Quests 任务书失败: " + t.getMessage();
        }
    }

    /**
     * Detailed inspection of a single FTB Quest (or top 3 matching quests) including tutorial text,
     * dependencies, tasks, and rewards.
     */
    public static String questInspect(ServerPlayer bot, String preferredHostName, String questIdOrQuery) {
        ModpackSpiBootstrap.ensureInitialized();
        if (!ftbQuestsAvailable || isExplicitAdvancementQuery(questIdOrQuery)) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.inspect(bot, preferredHostName, questIdOrQuery))
                    .orElse("当前环境未加载 FTB Quests 任务书数据。");
        }
        TeamContext ctx = resolveTeamContext(bot, preferredHostName);
        if (ctx == null || ctx.primaryTeam() == null) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.inspect(bot, preferredHostName, questIdOrQuery))
                    .orElse("当前环境未加载 FTB Quests 任务书数据。");
        }
        String rawQuery = questIdOrQuery == null ? "" : questIdOrQuery.strip();
        if (rawQuery.isEmpty()) {
            return questOverview(bot, preferredHostName, "");
        }
        try {
            passiveSyncNonConsumingTasks(ctx, bot);
            List<Object> matches = findMatchingQuests(ctx.questFile(), rawQuery);
            if (matches.isEmpty()) {
                return "未在任务书中匹配的 \"" + rawQuery + "\" 任务。请先调 quest(\"overview\", \"\") 查看章节名或任务 #ID。";
            }
            matches.sort(Comparator.comparingInt(qObj -> questPriorityScore(ctx.primaryTeam(), bot, qObj)));
            StringBuilder sb = new StringBuilder();
            int limit = Math.min(3, matches.size());
            for (int i = 0; i < limit; i++) {
                if (i > 0) sb.append("\n---\n");
                sb.append(formatQuestDetailed(ctx, bot, matches.get(i)));
            }
            if (matches.size() > limit) {
                sb.append("\n(还有 ").append(matches.size() - limit).append(" 个匹配任务，请用更精确的 #ID 查询)");
            }
            return sb.toString().strip();
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] questInspect failed: {}", t.toString());
            return "查询任务详情失败: " + t.getMessage();
        }
    }

    /**
     * Ticks CheckmarkTasks, submits non-consuming ItemTasks from bot inventory to both host & bot
     * TeamData, and claims unclaimed rewards on completed quests into bot inventory.
     */
    public static String questAct(ServerPlayer bot, String preferredHostName, String questIdOrQuery) {
        ModpackSpiBootstrap.ensureInitialized();
        if (!ftbQuestsAvailable || isExplicitAdvancementQuery(questIdOrQuery)) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.act(bot, preferredHostName, questIdOrQuery))
                    .orElse("当前环境未加载 FTB Quests 任务书数据。");
        }
        TeamContext ctx = resolveTeamContext(bot, preferredHostName);
        if (ctx == null || ctx.primaryTeam() == null) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.act(bot, preferredHostName, questIdOrQuery))
                    .orElse("当前环境未加载 FTB Quests 任务书数据。");
        }
        try {
            String q = questIdOrQuery == null ? "all" : questIdOrQuery.strip();
            boolean actAll = q.isEmpty() || "all".equalsIgnoreCase(q)
                    || "claim".equalsIgnoreCase(q) || "sync".equalsIgnoreCase(q)
                    || "checkmark".equalsIgnoreCase(q);
            List<Object> targets = actAll ? collectAllQuests(ctx.questFile()) : findMatchingQuests(ctx.questFile(), q);
            if (targets.isEmpty()) {
                return "未找到匹配 \"" + q + "\" 的任务，无法执行任务提交/领奖。";
            }

            List<String> tickedCheckmarks = new ArrayList<>();
            List<String> submittedItems = new ArrayList<>();
            List<String> claimedRewards = new ArrayList<>();
            AtomicInteger changedCount = new AtomicInteger();

            Runnable action = () -> {
                refreshFtbInventorySummary(bot);
                for (Object quest : targets) {
                    try {
                        String qTag = "#" + codeOf(quest) + " " + resolveTitle(ctx.questFile(), quest);
                        boolean startable = canStartTasks(ctx.primaryTeam(), quest)
                                || (ctx.botTeam() != null && canStartTasks(ctx.botTeam(), quest));
                        if (startable) {
                            Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
                            if (tasks != null) {
                                for (Object task : tasks) {
                                    boolean isCheckmark = checkmarkTaskClass.isInstance(task);
                                    boolean isItemTask = itemTaskClass.isInstance(task);
                                    boolean consumes = Boolean.TRUE.equals(taskConsumesResourcesMethod.invoke(task));
                                    if (!isCheckmark && !(isItemTask && !consumes)) continue;
                                    if (isItemTask && countMatchingInventoryItems(bot, task) <= 0) continue;

                                    boolean progressedAny = false;
                                    for (Object team : ctx.distinctTeams()) {
                                        long before = ((Number) teamGetProgressMethod.invoke(team, task)).longValue();
                                        long max = ((Number) taskGetMaxProgressMethod.invoke(task)).longValue();
                                        if (before < max) {
                                            submitItemOrCheckmarkTask(task, team, bot);
                                            long after = ((Number) teamGetProgressMethod.invoke(team, task)).longValue();
                                            if (after > before) {
                                                progressedAny = true;
                                                changedCount.incrementAndGet();
                                            }
                                        }
                                    }
                                    if (progressedAny) {
                                        if (isCheckmark) {
                                            tickedCheckmarks.add(qTag + " (" + resolveTitle(ctx.questFile(), task) + ")");
                                        } else {
                                            submittedItems.add(qTag + " (" + describeTaskShort(ctx.questFile(), ctx.primaryTeam(), bot, task) + ")");
                                        }
                                    }
                                }
                            }
                        }

                        // Claim unclaimed rewards on completed quests
                        for (Object team : ctx.distinctTeams()) {
                            if (!isCompleted(team, quest)) continue;
                            Collection<?> rewards = (Collection<?>) questGetRewardsMethod.invoke(quest);
                            if (rewards == null) continue;
                            for (Object reward : rewards) {
                                boolean claimedForBot = Boolean.TRUE.equals(
                                        teamIsRewardClaimedMethod.invoke(team, bot.getUUID(), reward));
                                if (!claimedForBot) {
                                    teamClaimRewardMethod.invoke(team, bot, reward, Boolean.TRUE);
                                    boolean nowClaimed = Boolean.TRUE.equals(
                                            teamIsRewardClaimedMethod.invoke(team, bot.getUUID(), reward));
                                    if (nowClaimed) {
                                        claimedRewards.add(qTag + " -> " + describeRewardShort(ctx.questFile(), reward));
                                        changedCount.incrementAndGet();
                                    }
                                }
                            }
                        }
                    } catch (Throwable inner) {
                        AMCP.LOG.warn("[AMCP] questAct single quest step error: {}", inner.toString());
                    }
                }
            };

            withPlayerContextMethod.invoke(ctx.questFile(), bot, action);
            if (changedCount.get() > 0) {
                markDirtyMethod.invoke(ctx.questFile());
            }

            if (tickedCheckmarks.isEmpty() && submittedItems.isEmpty() && claimedRewards.isEmpty()) {
                if (!actAll && targets.size() == 1) {
                    Object single = targets.get(0);
                    return "任务 #" + codeOf(single) + " " + resolveTitle(ctx.questFile(), single)
                            + " 当前没有可直接勾选的确认项、已满足的持有物品或待领奖励。当前详情:\n"
                            + formatQuestCompactLine(ctx, bot, single);
                }
                return "当前没有可自动勾选的确认任务、已满足的物品任务或待领奖励。请先按任务要求收集/合成对应物品后再调用。";
            }

            StringBuilder sb = new StringBuilder("【任务书交互完成】");
            if (!tickedCheckmarks.isEmpty()) {
                sb.append("\n- 已勾选确认任务 (").append(tickedCheckmarks.size()).append("): ")
                        .append(String.join("; ", tickedCheckmarks.subList(0, Math.min(6, tickedCheckmarks.size()))));
            }
            if (!submittedItems.isEmpty()) {
                sb.append("\n- 已同步物品任务进度 (").append(submittedItems.size()).append("): ")
                        .append(String.join("; ", submittedItems.subList(0, Math.min(6, submittedItems.size()))));
            }
            if (!claimedRewards.isEmpty()) {
                sb.append("\n- 已领取任务奖励进背包 (").append(claimedRewards.size()).append("): ")
                        .append(String.join("; ", claimedRewards.subList(0, Math.min(6, claimedRewards.size()))));
            }
            return sb.toString();
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] questAct failed: {}", t.toString());
            return "执行任务书操作失败: " + t.getMessage();
        }
    }

    /**
     * Concise 3~5 line quest book briefing injected into DEEP turn prompts so the AI always knows
     * its modpack quest book status and recommended next goals during autonomous play.
     */
    public static String briefAutonomyQuests(ServerPlayer bot, String preferredHostName) {
        ModpackSpiBootstrap.ensureInitialized();
        if (!ftbQuestsAvailable) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.briefing(bot, preferredHostName))
                    .orElse("");
        }
        TeamContext ctx = resolveTeamContext(bot, preferredHostName);
        if (ctx == null || ctx.primaryTeam() == null) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.progressionProviders().stream()
                    .filter(p -> !"ftbquests:quests".equals(p.id()))
                    .findFirst()
                    .map(p -> p.briefing(bot, preferredHostName))
                    .orElse("");
        }
        try {
            passiveSyncNonConsumingTasks(ctx, bot);
            Collection<?> chapters = (Collection<?>) getAllChaptersMethod.invoke(ctx.questFile());
            if (chapters == null || chapters.isEmpty()) return "";

            int total = 0;
            int done = 0;
            int readyCheckmarks = 0;
            int unclaimed = 0;
            List<Object> startable = new ArrayList<>();

            for (Object chapter : chapters) {
                Collection<?> quests = (Collection<?>) chapterGetQuestsMethod.invoke(chapter);
                if (quests == null) continue;
                for (Object quest : quests) {
                    total++;
                    boolean completed = isCompleted(ctx.primaryTeam(), quest);
                    if (completed) {
                        done++;
                    }
                    if (hasUnclaimedRewards(ctx, bot, quest)) {
                        unclaimed++;
                    }
                    if (!completed && canStartTasks(ctx.primaryTeam(), quest)) {
                        startable.add(quest);
                        if (hasUntickedCheckmark(ctx.primaryTeam(), quest)) {
                            readyCheckmarks++;
                        }
                    }
                }
            }

            startable.sort(Comparator.comparingInt(qObj -> questPriorityScore(ctx.primaryTeam(), bot, qObj)));
            StringBuilder sb = new StringBuilder();
            sb.append("FTB Quests 进度: ").append(done).append("/").append(total).append(" 已完成");
            if (readyCheckmarks > 0 || unclaimed > 0) {
                sb.append(" | 可立即处理: ");
                if (readyCheckmarks > 0) sb.append(readyCheckmarks).append(" 个阅读勾选任务 ");
                if (unclaimed > 0) sb.append(unclaimed).append(" 个待领奖励 ");
                sb.append("(调 quest(\"act\", \"all\") 即可完成/领奖)");
            }
            sb.append("\n推荐可推进任务:");
            int shown = 0;
            for (Object quest : startable) {
                if (shown >= 4) break;
                sb.append("\n- ").append(formatQuestCompactLine(ctx, bot, quest));
                shown++;
            }
            return sb.toString().strip();
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] briefAutonomyQuests failed: {}", t.toString());
            return "";
        }
    }

    /**
     * Compact comma-separated list of FTB Quests chapter titles (empty when FTB Quests
     * is absent or has not loaded a quest file yet).
     */
    public static String chapterNamesSummary() {
        ensureInitialized();
        if (!ftbQuestsAvailable || serverQuestFileInstanceField == null || getAllChaptersMethod == null) {
            return "";
        }
        try {
            Object questFile = serverQuestFileInstanceField.get(null);
            if (questFile == null) {
                return "";
            }
            Collection<?> chapters = (Collection<?>) getAllChaptersMethod.invoke(questFile);
            if (chapters == null || chapters.isEmpty()) {
                return "";
            }
            List<String> titles = new ArrayList<>();
            for (Object chapter : chapters) {
                String title = cleanText(resolveTitle(questFile, chapter));
                if (!title.isBlank() && !titles.contains(title)) {
                    titles.add(title);
                }
                if (titles.size() >= 12) {
                    break;
                }
            }
            return String.join(", ", titles);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] chapterNamesSummary failed: {}", t.toString());
            return "";
        }
    }

    /**
     * Summarizes installed content mods by survival category, or inspects a specific mod's metadata
     * and key registered items/blocks.
     */
    public static String modpackOverview(String categoryOrQuery) {
        ModpackSpiBootstrap.ensureInitialized();
        String q = categoryOrQuery == null ? "" : categoryOrQuery.strip().toLowerCase(Locale.ROOT);
        if ("spi".equals(q) || "capabilities".equals(q) || "能力".equals(q)) {
            return io.github.amcp.spi.ModpackCapabilityRegistry.describeActiveProviders();
        }
        ModList modList = ModList.get();
        if (modList == null) {
            return "当前环境无法读取 NeoForge ModList。\n"
                    + io.github.amcp.spi.ModpackCapabilityRegistry.compactCapabilityLine();
        }
        List<IModInfo> mods = modList.getMods();
        if (q.isEmpty() || "all".equals(q) || "summary".equals(q) || "overview".equals(q)) {
            Map<String, List<String>> buckets = new LinkedHashMap<>();
            buckets.put("任务、组队与引导", new ArrayList<>());
            buckets.put("背包、配饰与墓碑存储", new ArrayList<>());
            buckets.put("传送石碑与地图探索", new ArrayList<>());
            buckets.put("新维度与大型Boss冒险", new ArrayList<>());
            buckets.put("生态群系、生物与农夫乐事", new ArrayList<>());
            buckets.put("建筑装饰与特殊工作台", new ArrayList<>());
            buckets.put("其它玩法扩展", new ArrayList<>());

            int contentCount = 0;
            for (IModInfo info : mods) {
                String modId = info.getModId();
                if (isInfraOrLibraryMod(modId)) continue;
                contentCount++;
                String label = info.getDisplayName() + " (" + modId + ")";
                String cat = classifyModCategory(modId, info.getDisplayName());
                List<String> list = buckets.get(cat);
                if (list != null && list.size() < 12) {
                    list.add(label);
                }
            }

            StringBuilder sb = new StringBuilder();
            sb.append("【整合包模组总览】共安装 ").append(mods.size())
                    .append(" 个模组（其中玩法内容模组约 ").append(contentCount).append(" 个）：\n");
            for (Map.Entry<String, List<String>> entry : buckets.entrySet()) {
                if (entry.getValue().isEmpty()) continue;
                sb.append("- ").append(entry.getKey()).append(": ")
                        .append(String.join(", ", entry.getValue())).append("\n");
            }
            sb.append(io.github.amcp.spi.ModpackCapabilityRegistry.compactCapabilityLine()).append("\n");
            sb.append("提示: 调 lookup(\"modpack\", \"spi\") 查看能力栈；lookup(\"modpack\", \"模组ID\") 查看具体物品与方块 ID。");
            return sb.toString().strip();
        }

        // Specific mod or keyword query
        List<IModInfo> matchedMods = new ArrayList<>();
        for (IModInfo info : mods) {
            String modId = info.getModId().toLowerCase(Locale.ROOT);
            String disp = info.getDisplayName().toLowerCase(Locale.ROOT);
            String desc = info.getDescription() == null ? "" : info.getDescription().toLowerCase(Locale.ROOT);
            if (modId.contains(q) || disp.contains(q) || desc.contains(q)) {
                matchedMods.add(info);
            }
        }

        List<String> matchingItems = new ArrayList<>();
        for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
            if (id.getNamespace().toLowerCase(Locale.ROOT).contains(q)
                    || id.getPath().toLowerCase(Locale.ROOT).contains(q)) {
                Item item = BuiltInRegistries.ITEM.get(id);
                String name = new ItemStack(item).getHoverName().getString();
                matchingItems.add(id + " (" + cleanText(name) + ")");
                if (matchingItems.size() >= 25) break;
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("【模组检索: ").append(categoryOrQuery).append("】\n");
        if (!matchedMods.isEmpty()) {
            sb.append("匹配模组 (").append(matchedMods.size()).append("):\n");
            int limit = Math.min(5, matchedMods.size());
            for (int i = 0; i < limit; i++) {
                IModInfo info = matchedMods.get(i);
                String desc = cleanText(info.getDescription()).replace('\n', ' ');
                if (desc.length() > 120) desc = desc.substring(0, 120) + "...";
                sb.append("  * ").append(info.getDisplayName()).append(" [").append(info.getModId())
                        .append(" v").append(info.getVersion()).append("]");
                if (!desc.isBlank()) sb.append(" - ").append(desc);
                sb.append("\n");
            }
        }
        if (!matchingItems.isEmpty()) {
            sb.append("关联物品/方块 ID (前 ").append(matchingItems.size()).append(" 项):\n  ")
                    .append(String.join(", ", matchingItems));
        } else if (matchedMods.isEmpty()) {
            sb.append("未找到匹配的模组或注册表物品。");
        }
        return sb.toString().strip();
    }

    /** Rebuild FTB Quests' static PlayerInventorySummary for {@code bot} before non-consuming ItemTask checks. */
    private static void refreshFtbInventorySummary(ServerPlayer bot) {
        if (bot == null || playerInventorySummaryBuildMethod == null) return;
        try {
            playerInventorySummaryBuildMethod.invoke(null, bot);
        } catch (Throwable err) {
            AMCP.LOG.warn("[AMCP] PlayerInventorySummary.build failed: {}", err.toString());
        }
    }

    private static void submitItemOrCheckmarkTask(Object task, Object team, ServerPlayer bot) throws Exception {
        if (task == null || team == null || bot == null) return;
        boolean isItemTask = itemTaskClass != null && itemTaskClass.isInstance(task);
        if (isItemTask) {
            refreshFtbInventorySummary(bot);
            boolean onlyFromCrafting = itemTaskIsOnlyFromCraftingMethod != null
                    && Boolean.TRUE.equals(itemTaskIsOnlyFromCraftingMethod.invoke(task));
            if (onlyFromCrafting && taskSubmitTaskWithStackMethod != null) {
                var inv = bot.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    ItemStack st = inv.getItem(i);
                    if (st.isEmpty()) continue;
                    if (Boolean.TRUE.equals(itemTaskTestMethod.invoke(task, st))) {
                        taskSubmitTaskWithStackMethod.invoke(task, team, bot, st.copy());
                    }
                }
                return;
            }
        }
        taskSubmitTaskMethod.invoke(task, team, bot);
    }

    /** Throttled periodic sync so non-consuming held quest items refresh without manual questAct. */
    public static void tickPassiveSync(ServerPlayer bot, String preferredHostName) {
        if (bot == null || bot.level() == null) return;
        ensureInitialized();
        if (!ftbQuestsAvailable) return;
        long nowTick = bot.level().getGameTime();
        Long last = LAST_PASSIVE_SYNC_TICKS.get(bot.getUUID());
        if (last != null && nowTick - last < PASSIVE_SYNC_INTERVAL_TICKS) return;
        LAST_PASSIVE_SYNC_TICKS.put(bot.getUUID(), nowTick);
        TeamContext ctx = resolveTeamContext(bot, preferredHostName);
        if (ctx != null && ctx.primaryTeam() != null) {
            passiveSyncNonConsumingTasks(ctx, bot);
        }
    }

    private static void passiveSyncNonConsumingTasks(TeamContext ctx, ServerPlayer bot) {
        if (ctx == null || bot == null) return;
        try {
            Runnable syncJob = () -> {
                refreshFtbInventorySummary(bot);
                try {
                    for (Object quest : collectAllQuests(ctx.questFile())) {
                        if (!canStartTasks(ctx.primaryTeam(), quest)
                                && (ctx.botTeam() == null || !canStartTasks(ctx.botTeam(), quest))) {
                            continue;
                        }
                        Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
                        if (tasks == null) continue;
                        for (Object task : tasks) {
                            if (!itemTaskClass.isInstance(task)) continue;
                            boolean consumes = Boolean.TRUE.equals(taskConsumesResourcesMethod.invoke(task));
                            if (consumes) continue;
                            if (countMatchingInventoryItems(bot, task) <= 0) continue;
                            for (Object team : ctx.distinctTeams()) {
                                long before = ((Number) teamGetProgressMethod.invoke(team, task)).longValue();
                                long max = ((Number) taskGetMaxProgressMethod.invoke(task)).longValue();
                                if (before < max) {
                                    submitItemOrCheckmarkTask(task, team, bot);
                                }
                            }
                        }
                    }
                } catch (Throwable inner) {
                    AMCP.LOG.warn("[AMCP] passiveSyncNonConsumingTasks step failed: {}", inner.toString());
                }
            };
            withPlayerContextMethod.invoke(ctx.questFile(), bot, syncJob);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] passiveSyncNonConsumingTasks failed: {}", t.toString());
        }
    }

    private static List<Object> collectAllQuests(Object questFile) throws Exception {
        List<Object> all = new ArrayList<>();
        Collection<?> chapters = (Collection<?>) getAllChaptersMethod.invoke(questFile);
        if (chapters == null) return all;
        for (Object chapter : chapters) {
            Collection<?> quests = (Collection<?>) chapterGetQuestsMethod.invoke(chapter);
            if (quests != null) all.addAll(quests);
        }
        return all;
    }

    private static List<Object> findMatchingQuests(Object questFile, String rawQuery) throws Exception {
        String q = rawQuery.strip();
        if (q.startsWith("#")) q = q.substring(1).strip();
        String lower = q.toLowerCase(Locale.ROOT);
        List<Object> exactIdMatches = new ArrayList<>();
        List<Object> textMatches = new ArrayList<>();
        for (Object quest : collectAllQuests(questFile)) {
            String code = codeOf(quest);
            if (code.equalsIgnoreCase(lower)) {
                exactIdMatches.add(quest);
            } else if (matchesQuestQuery(questFile, quest, lower)) {
                textMatches.add(quest);
            }
        }
        return !exactIdMatches.isEmpty() ? exactIdMatches : textMatches;
    }

    private static boolean matchesQuestQuery(Object questFile, Object quest, String lowerQuery) {
        try {
            if (codeOf(quest).toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
            if (resolveTitle(questFile, quest).toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
            String sub = resolveSubtitle(questFile, quest);
            if (sub.toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
            Object chap = questGetChapterMethod.invoke(quest);
            if (chap != null) {
                if (resolveTitle(questFile, chap).toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
                String fn = extractChapterFilename(chap);
                if (fn.toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
            }
            Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
            if (tasks != null) {
                for (Object task : tasks) {
                    if (resolveTitle(questFile, task).toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
                    if (itemTaskClass.isInstance(task)) {
                        String itemId = primaryItemIdOfTask(task);
                        if (itemId.toLowerCase(Locale.ROOT).contains(lowerQuery)) return true;
                    }
                }
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] matchesQuestQuery error: {}", t.toString());
        }
        return false;
    }

    private static String formatQuestCompactLine(TeamContext ctx, ServerPlayer bot, Object quest) {
        try {
            Object chap = questGetChapterMethod.invoke(quest);
            String chapTitle = chap != null ? resolveTitle(ctx.questFile(), chap) : "";
            String title = resolveTitle(ctx.questFile(), quest);
            String sub = resolveSubtitle(ctx.questFile(), quest);
            Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
            List<String> taskParts = new ArrayList<>();
            if (tasks != null) {
                for (Object task : tasks) {
                    taskParts.add(describeTaskShort(ctx.questFile(), ctx.primaryTeam(), bot, task));
                }
            }
            StringBuilder line = new StringBuilder();
            line.append("#").append(codeOf(quest)).append(" 【").append(title).append("】");
            if (!chapTitle.isBlank()) line.append(" (章节:").append(chapTitle).append(")");
            if (!sub.isBlank() && !sub.equalsIgnoreCase(title)) {
                line.append(" - ").append(sub.length() > 55 ? sub.substring(0, 55) + "..." : sub);
            }
            if (!taskParts.isEmpty()) {
                line.append(" | 目标: ").append(String.join(", ", taskParts));
            }
            if (hasUnclaimedRewards(ctx, bot, quest)) {
                line.append(" [有未领奖励]");
            }
            return line.toString();
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] formatQuestCompactLine error: {}", t.toString());
            return "#" + codeOf(quest);
        }
    }

    private static String formatQuestDetailed(TeamContext ctx, ServerPlayer bot, Object quest) {
        try {
            Object chap = questGetChapterMethod.invoke(quest);
            String chapTitle = chap != null ? resolveTitle(ctx.questFile(), chap) : "未知章节";
            boolean done = isCompleted(ctx.primaryTeam(), quest);
            boolean startable = !done && canStartTasks(ctx.primaryTeam(), quest);
            boolean depsOk = areDependenciesComplete(ctx.primaryTeam(), quest);

            StringBuilder sb = new StringBuilder();
            sb.append("任务 #").append(codeOf(quest)).append(" 【").append(resolveTitle(ctx.questFile(), quest)).append("】\n");
            sb.append("所属章节: ").append(chapTitle)
                    .append(" | 状态: ").append(done ? "已完成" : startable ? "已解锁可做" : depsOk ? "等待前置" : "未解锁(需先完成前置)").append("\n");

            String sub = resolveSubtitle(ctx.questFile(), quest);
            if (!sub.isBlank()) {
                sb.append("副标题: ").append(sub).append("\n");
            }

            List<String> descLines = resolveDescription(ctx.questFile(), quest);
            if (!descLines.isEmpty()) {
                sb.append("任务说明: ").append(String.join(" / ", descLines)).append("\n");
            }

            Object depStreamObj = questStreamDependenciesMethod.invoke(quest);
            if (depStreamObj instanceof Stream<?> depStream) {
                List<String> depNames = new ArrayList<>();
                depStream.forEach(dep -> {
                    boolean depDone = isCompleted(ctx.primaryTeam(), dep);
                    depNames.add("#" + codeOf(dep) + " " + resolveTitle(ctx.questFile(), dep) + (depDone ? "(已完成)" : "(未完成)"));
                });
                if (!depNames.isEmpty()) {
                    sb.append("前置依赖: ").append(String.join(", ", depNames)).append("\n");
                }
            }

            Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
            if (tasks != null && !tasks.isEmpty()) {
                sb.append("任务要求:\n");
                for (Object task : tasks) {
                    sb.append("  - ").append(describeTaskShort(ctx.questFile(), ctx.primaryTeam(), bot, task)).append("\n");
                }
            }

            String rewardsSummary = summarizeRewards(ctx, bot, quest);
            if (!rewardsSummary.isBlank()) {
                sb.append("任务奖励: ").append(rewardsSummary);
            }
            return sb.toString().strip();
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] formatQuestDetailed error: {}", t.toString());
            return "#" + codeOf(quest);
        }
    }

    private static String describeTaskShort(Object questFile, Object teamData, ServerPlayer bot, Object task) {
        try {
            long progress = ((Number) teamGetProgressMethod.invoke(teamData, task)).longValue();
            long max = ((Number) taskGetMaxProgressMethod.invoke(task)).longValue();
            if (checkmarkTaskClass.isInstance(task)) {
                return "[勾选阅读] " + resolveTitle(questFile, task) + " (" + progress + "/" + max + ", 可调 questAct 勾选)";
            }
            if (itemTaskClass.isInstance(task)) {
                String itemId = primaryItemIdOfTask(task);
                int held = countMatchingInventoryItems(bot, task);
                boolean consumes = Boolean.TRUE.equals(taskConsumesResourcesMethod.invoke(task));
                return "[物品" + (consumes ? "-消耗" : "-持有即可") + "] " + itemId
                        + " (" + resolveTitle(questFile, task) + ") 进度=" + progress + "/" + max
                        + " (当前背包持有=" + held + ")";
            }
            return "[" + task.getClass().getSimpleName().replace("Task", "") + "] "
                    + resolveTitle(questFile, task) + " (" + progress + "/" + max + ")";
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] describeTaskShort error: {}", t.toString());
            return "task";
        }
    }

    private static String summarizeRewards(TeamContext ctx, ServerPlayer bot, Object quest) {
        try {
            Collection<?> rewards = (Collection<?>) questGetRewardsMethod.invoke(quest);
            if (rewards == null || rewards.isEmpty()) return "无";
            List<String> parts = new ArrayList<>();
            for (Object reward : rewards) {
                boolean claimed = Boolean.TRUE.equals(
                        teamIsRewardClaimedMethod.invoke(ctx.primaryTeam(), bot.getUUID(), reward));
                parts.add(describeRewardShort(ctx.questFile(), reward) + (claimed ? "(已领)" : "(未领)"));
            }
            return String.join(", ", parts);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] summarizeRewards error: {}", t.toString());
            return "";
        }
    }

    private static String describeRewardShort(Object questFile, Object reward) {
        try {
            if (itemRewardClass.isInstance(reward) && itemRewardGetItemMethod != null) {
                ItemStack stack = (ItemStack) itemRewardGetItemMethod.invoke(reward);
                int count = itemRewardGetCountMethod != null
                        ? ((Number) itemRewardGetCountMethod.invoke(reward)).intValue()
                        : 1;
                if (stack != null && !stack.isEmpty()) {
                    ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                    return id + " x" + Math.max(count, stack.getCount());
                }
            }
            return resolveTitle(questFile, reward);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] describeRewardShort error: {}", t.toString());
            return "reward";
        }
    }

    private static List<String> expandItemTag(String rawTag) {
        if (rawTag == null || rawTag.isBlank()) return List.of();
        ResourceLocation tagLoc = ResourceLocation.tryParse(rawTag.strip());
        if (tagLoc == null) return List.of();
        var tagKey = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, tagLoc);
        var optTag = BuiltInRegistries.ITEM.getTag(tagKey);
        if (optTag.isEmpty()) return List.of();
        List<String> ids = new ArrayList<>();
        for (var holder : optTag.get()) {
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(holder.value());
            if (itemId == null) continue;
            String id = itemId.toString();
            if (!QuestReflectionSupport.isFilterPlaceholderId(id)) {
                ids.add(id);
                if (ids.size() >= 6) break;
            }
        }
        return ids;
    }

    private static String primaryItemIdOfTask(Object itemTask) {
        if (itemTask == null) return "unknown_item";
        String taskCode = codeOf(itemTask);
        boolean cacheable = !taskCode.isEmpty() && !"unknown".equals(taskCode);
        if (cacheable) {
            String cached = TASK_PRIMARY_ITEM_CACHE.get(taskCode);
            if (cached != null) return cached;
        }
        String resolved = "unknown_item";
        try {
            ItemStack direct = (ItemStack) itemTaskGetItemStackMethod.invoke(itemTask);
            String directId = (direct != null && !direct.isEmpty())
                    ? BuiltInRegistries.ITEM.getKey(direct.getItem()).toString()
                    : "";
            if (!directId.isEmpty() && !QuestReflectionSupport.isFilterPlaceholderId(directId)) {
                resolved = directId;
            } else if (direct != null && !direct.isEmpty()) {
                String rawFilter = "";
                if (smartFilterGetStringMethod != null) {
                    try {
                        Object fObj = smartFilterGetStringMethod.invoke(null, direct);
                        if (fObj != null) rawFilter = fObj.toString();
                    } catch (Throwable filterReadErr) {
                        AMCP.LOG.debug("[AMCP] SmartFilterItem.getFilterString fallback: {}", filterReadErr.toString());
                    }
                }
                if (rawFilter == null || rawFilter.isBlank()) {
                    var custom = direct.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
                    if (custom != null) {
                        rawFilter = custom.copyTag().getString("filter");
                    }
                }
                if (rawFilter != null && !rawFilter.isBlank()) {
                    List<String> targets = QuestReflectionSupport.extractFilterTargets(
                            rawFilter, ModpackQuestBridge::expandItemTag, 4);
                    if (!targets.isEmpty()) {
                        resolved = String.join("/", targets);
                    }
                }
                if ("unknown_item".equals(resolved)) {
                    String hover = QuestReflectionSupport.cleanPlainText(direct.getHoverName().getString());
                    if (!hover.isEmpty() && !QuestReflectionSupport.isFilterPlaceholderId(hover)) {
                        resolved = hover;
                    } else if (!directId.isEmpty()) {
                        resolved = directId;
                    }
                }
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] primaryItemIdOfTask error: {}", t.toString());
        }
        if (cacheable) {
            TASK_PRIMARY_ITEM_CACHE.putIfAbsent(taskCode, resolved);
        }
        return resolved;
    }

    private static int countMatchingInventoryItems(ServerPlayer bot, Object itemTask) {
        if (bot == null || !itemTaskClass.isInstance(itemTask)) return 0;
        int total = 0;
        try {
            var inv = bot.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty()) continue;
                if (Boolean.TRUE.equals(itemTaskTestMethod.invoke(itemTask, stack))) {
                    total += stack.getCount();
                }
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] countMatchingInventoryItems error: {}", t.toString());
        }
        return total;
    }

    private static int chapterPriorityScore(Object chapter) {
        try {
            String fn = extractChapterFilename(chapter).toLowerCase(Locale.ROOT);
            if (fn.contains("welcome") || fn.contains("intro") || fn.contains("start")) return 0;
            if (fn.contains("overworld")) return 1;
            if (fn.contains("storage")) return 2;
            if (fn.contains("villager") || fn.contains("fishing") || fn.contains("decoration")) return 3;
            if (fn.contains("nether") || fn.contains("aether") || fn.contains("twilight")) return 4;
            return 5;
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] chapterPriorityScore error: {}", t.toString());
            return 5;
        }
    }

    private static int questPriorityScore(Object teamData, ServerPlayer bot, Object quest) {
        try {
            if (isCompleted(teamData, quest)) return 100;
            if (!canStartTasks(teamData, quest)) return 80;
            int chapScore = chapterPriorityScore(questGetChapterMethod.invoke(quest)) * 10;
            if (hasUntickedCheckmark(teamData, quest)) return chapScore - 5;
            Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
            if (tasks != null) {
                for (Object task : tasks) {
                    if (itemTaskClass.isInstance(task)) {
                        if (countMatchingInventoryItems(bot, task) > 0) return chapScore - 3;
                        String id = primaryItemIdOfTask(task);
                        if (id.startsWith("minecraft:") || id.startsWith("backpacked:") || id.startsWith("waystones:")) {
                            return chapScore;
                        }
                    }
                }
            }
            return chapScore + 5;
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] questPriorityScore error: {}", t.toString());
            return 50;
        }
    }

    private static boolean hasUntickedCheckmark(Object teamData, Object quest) {
        try {
            Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
            if (tasks == null) return false;
            for (Object task : tasks) {
                if (checkmarkTaskClass.isInstance(task)) {
                    long p = ((Number) teamGetProgressMethod.invoke(teamData, task)).longValue();
                    if (p <= 0) return true;
                }
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] hasUntickedCheckmark error: {}", t.toString());
        }
        return false;
    }

    private static boolean isCompleted(Object teamData, Object questObj) {
        try {
            return Boolean.TRUE.equals(teamIsCompletedMethod.invoke(teamData, questObj));
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] isCompleted error: {}", t.toString());
            return false;
        }
    }

    private static boolean canStartTasks(Object teamData, Object quest) {
        try {
            return Boolean.TRUE.equals(teamCanStartTasksMethod.invoke(teamData, quest));
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] canStartTasks error: {}", t.toString());
            return false;
        }
    }

    private static boolean areDependenciesComplete(Object teamData, Object quest) {
        try {
            return Boolean.TRUE.equals(teamAreDependenciesCompleteMethod.invoke(teamData, quest));
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] areDependenciesComplete error: {}", t.toString());
            return false;
        }
    }

    private static boolean hasUnclaimedRewards(TeamContext ctx, ServerPlayer bot, Object questObj) {
        try {
            for (Object team : ctx.distinctTeams()) {
                if (Boolean.TRUE.equals(teamHasUnclaimedRewardsMethod.invoke(team, bot.getUUID(), questObj))) {
                    return true;
                }
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] hasUnclaimedRewards error: {}", t.toString());
        }
        return false;
    }

    private static String codeOf(Object questObj) {
        try {
            Object c = getCodeStringMethod.invoke(questObj);
            return c == null ? "unknown" : c.toString();
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] codeOf error: {}", t.toString());
            return "unknown";
        }
    }

    private static String resolveTitle(Object questFile, Object questObj) {
        if (questObj == null) return "";
        try {
            String raw = cleanText(getRawTitleMethod.invoke(questObj));
            if (!raw.isBlank() && !raw.startsWith("{")) return raw;

            String translated = resolveTranslatedString(questFile, questObj, tkTitle);
            if (!translated.isBlank()) return translated;

            if (getTitleMethod != null) {
                String t = cleanText(getTitleMethod.invoke(questObj));
                if (!t.isBlank() && !t.startsWith("{") && !t.contains(".title")) return t;
            }
            if (getAltTitleMethod != null) {
                String alt = cleanText(getAltTitleMethod.invoke(questObj));
                if (!alt.isBlank() && !alt.startsWith("{") && !alt.contains(".title")) return alt;
            }

            if (itemTaskClass != null && itemTaskClass.isInstance(questObj)) {
                return primaryItemIdOfTask(questObj);
            }
            if (chapterClassRef != null && chapterClassRef.isInstance(questObj)) {
                String fn = extractChapterFilename(questObj);
                if (!fn.isBlank()) return fn.replace('_', ' ');
            }
            return raw.isBlank() ? "#" + codeOf(questObj) : raw;
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] resolveTitle error: {}", t.toString());
            return "#" + codeOf(questObj);
        }
    }

    static String stripQuestExtension(String rawName) {
        return QuestReflectionSupport.stripQuestExtension(rawName);
    }

    static String extractChapterFilename(Object chapter) {
        return QuestReflectionSupport.extractChapterFilename(
                chapter,
                chapterGetFilenameMethod,
                chapterGetPathMethod,
                getCodeStringForFilenameMethod,
                getCodeStringMethod,
                msg -> AMCP.LOG.warn("[AMCP] chapter filename probe: {}", msg));
    }

    /**
     * Extracts up to {@code maxTargets} concrete unmet ItemTask item IDs from matching or startable
     * FTB Quests so {@link MaterialHighlightEngine} can automatically track quest material needs.
     */
    public static List<String> extractPendingItemTaskTargets(
            ServerPlayer bot, String preferredHostName, String query, int maxTargets) {
        if (bot == null || maxTargets <= 0) return List.of();
        TeamContext ctx = resolveTeamContext(bot, preferredHostName);
        if (ctx == null || ctx.primaryTeam() == null) return List.of();
        try {
            String q = query == null ? "" : query.strip();
            List<Object> candidates = q.isEmpty()
                    ? collectAllQuests(ctx.questFile())
                    : findMatchingQuests(ctx.questFile(), q);
            if (candidates.isEmpty()) return List.of();

            List<Object> filtered = new ArrayList<>();
            for (Object quest : candidates) {
                if (isCompleted(ctx.primaryTeam(), quest)) continue;
                if (q.isEmpty() && !canStartTasks(ctx.primaryTeam(), quest)) continue;
                filtered.add(quest);
            }
            filtered.sort(Comparator.comparingInt(qObj -> questPriorityScore(ctx.primaryTeam(), bot, qObj)));

            Set<String> targets = new LinkedHashSet<>();
            for (Object quest : filtered) {
                Collection<?> tasks = (Collection<?>) questGetTasksMethod.invoke(quest);
                if (tasks == null) continue;
                for (Object task : tasks) {
                    if (!itemTaskClass.isInstance(task)) continue;
                    long max = ((Number) taskGetMaxProgressMethod.invoke(task)).longValue();
                    long progress = ((Number) teamGetProgressMethod.invoke(ctx.primaryTeam(), task)).longValue();
                    int held = countMatchingInventoryItems(bot, task);
                    if (progress >= max || held >= max) continue;
                    String primary = primaryItemIdOfTask(task);
                    if (primary == null || primary.isBlank() || "unknown_item".equals(primary)) continue;
                    for (String part : primary.split("/")) {
                        String id = part.strip();
                        if (!id.isEmpty() && !"unknown_item".equals(id)
                                && ModpackRegistryAdapter.isRegisteredItem(id)) {
                            targets.add(id);
                            if (targets.size() >= maxTargets) {
                                return List.copyOf(targets);
                            }
                        }
                    }
                }
            }
            return List.copyOf(targets);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] extractPendingItemTaskTargets failed: {}", t.toString());
            return List.of();
        }
    }

    private static String resolveSubtitle(Object questFile, Object quest) {
        if (quest == null) return "";
        try {
            if (questGetRawSubtitleMethod != null) {
                String raw = cleanText(questGetRawSubtitleMethod.invoke(quest));
                if (!raw.isBlank() && !raw.startsWith("{")) return raw;
            }
            return resolveTranslatedString(questFile, quest, tkQuestSubtitle);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] resolveSubtitle error: {}", t.toString());
            return "";
        }
    }

    private static List<String> resolveDescription(Object questFile, Object quest) {
        List<String> out = new ArrayList<>();
        if (quest == null) return out;
        try {
            if (questGetRawDescriptionMethod != null) {
                Object rawDescObj = questGetRawDescriptionMethod.invoke(quest);
                if (rawDescObj instanceof Collection<?> descLines && !descLines.isEmpty()) {
                    for (Object lineObj : descLines) {
                        String line = cleanText(lineObj);
                        if (!line.isBlank() && !line.startsWith("{")) out.add(line);
                    }
                    if (!out.isEmpty()) return out;
                }
            }
            return resolveTranslatedStringList(questFile, quest, tkQuestDesc);
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] resolveDescription error: {}", t.toString());
            return out;
        }
    }

    private static String resolveTranslatedString(Object questFile, Object questObj, Object transKey) {
        if (questFile == null || questObj == null || transKey == null
                || getTranslationManagerMethod == null || tmGetStringTranslationMethod == null) {
            return "";
        }
        try {
            Object tm = getTranslationManagerMethod.invoke(questFile);
            if (tm == null) return "";
            for (String locale : candidateLocales(questFile)) {
                Object optObj = tmGetStringTranslationMethod.invoke(tm, questObj, locale, transKey);
                if (optObj instanceof java.util.Optional<?> opt && opt.isPresent()) {
                    String text = cleanText(opt.get());
                    if (!text.isBlank()) return text;
                }
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] resolveTranslatedString error: {}", t.toString());
        }
        return "";
    }

    private static List<String> resolveTranslatedStringList(Object questFile, Object questObj, Object transKey) {
        List<String> out = new ArrayList<>();
        if (questFile == null || questObj == null || transKey == null
                || getTranslationManagerMethod == null || tmGetStringListTranslationMethod == null) {
            return out;
        }
        try {
            Object tm = getTranslationManagerMethod.invoke(questFile);
            if (tm == null) return out;
            for (String locale : candidateLocales(questFile)) {
                Object optObj = tmGetStringListTranslationMethod.invoke(tm, questObj, locale, transKey);
                if (optObj instanceof java.util.Optional<?> opt && opt.isPresent()
                        && opt.get() instanceof Collection<?> lines) {
                    for (Object lineObj : lines) {
                        String line = cleanText(lineObj);
                        if (!line.isBlank()) out.add(line);
                    }
                    if (!out.isEmpty()) return out;
                }
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] resolveTranslatedStringList error: {}", t.toString());
        }
        return out;
    }

    private static Set<String> candidateLocales(Object questFile) {
        Set<String> locales = new LinkedHashSet<>();
        locales.add("zh_cn");
        try {
            if (getLocaleMethod != null && questFile != null) {
                String loc = cleanText(getLocaleMethod.invoke(questFile));
                if (!loc.isBlank()) locales.add(loc);
            }
            if (getFallbackLocaleMethod != null && questFile != null) {
                String fb = cleanText(getFallbackLocaleMethod.invoke(questFile));
                if (!fb.isBlank()) locales.add(fb);
            }
        } catch (Throwable t) {
            AMCP.LOG.warn("[AMCP] candidateLocales lookup error: {}", t.toString());
        }
        locales.add("en_us");
        return locales;
    }

    private static String cleanText(Object obj) {
        if (obj == null) return "";
        String raw;
        if (obj instanceof Component c) {
            raw = c.getString();
        } else {
            raw = obj.toString();
        }
        if (raw == null || raw.isEmpty()) return "";
        return FORMAT_CODE_PATTERN.matcher(raw).replaceAll("")
                .replaceAll("\\s+", " ")
                .strip();
    }

    private static boolean isInfraOrLibraryMod(String modId) {
        if (modId == null || modId.isBlank()) return true;
        String id = modId.toLowerCase(Locale.ROOT);
        for (String prefix : INFRA_MOD_PREFIXES) {
            if (id.equals(prefix.strip()) || id.startsWith(prefix.strip() + "_")) return true;
        }
        return id.endsWith("lib") || id.endsWith("api") || id.endsWith("core") || id.endsWith("config");
    }

    private static String classifyModCategory(String modId, String displayName) {
        String s = (modId + " " + displayName).toLowerCase(Locale.ROOT);
        if (s.contains("quest") || s.contains("team") || s.contains("patchouli") || s.contains("guide")) {
            return "任务、组队与引导";
        }
        if (s.contains("backpack") || s.contains("accessor") || s.contains("curio")
                || s.contains("chest") || s.contains("storage") || s.contains("yigd") || s.contains("grave")) {
            return "背包、配饰与墓碑存储";
        }
        if (s.contains("waystone") || s.contains("xaero") || s.contains("map")
                || s.contains("compass") || s.contains("telep")) {
            return "传送石碑与地图探索";
        }
        if (s.contains("aether") || s.contains("twilight") || s.contains("deeper")
                || s.contains("cataclysm") || s.contains("dragon") || s.contains("boss")
                || s.contains("dungeon") || s.contains("end") || s.contains("nether") || s.contains("aquamirae")) {
            return "新维度与大型Boss冒险";
        }
        if (s.contains("farmer") || s.contains("delight") || s.contains("biome")
                || s.contains("natural") || s.contains("mob") || s.contains("wildlife")
                || s.contains("critter") || s.contains("fish") || s.contains("ecolog")) {
            return "生态群系、生物与农夫乐事";
        }
        if (s.contains("workbench") || s.contains("craft") || s.contains("decor")
                || s.contains("macaw") || s.contains("chipped") || s.contains("handcrafted")
                || s.contains("supplementaries") || s.contains("furniture")) {
            return "建筑装饰与特殊工作台";
        }
        return "其它玩法扩展";
    }
}
