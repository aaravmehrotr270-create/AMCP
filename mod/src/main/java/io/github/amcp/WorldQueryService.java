package io.github.amcp;

import io.github.amcp.snapshot.InventoryReport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Per-character server-thread read queries: resource/biome lookup, recipe inspection,
 * cooking classification, inventory count, and comprehensive self-status reports.
 */
public final class WorldQueryService {
    @FunctionalInterface
    public interface GoToLauncher {
        IntentResult goTo(int x, int y, int z);
    }

    @FunctionalInterface
    public interface IntentAwaiter {
        IntentResult await(UUID id, long timeoutMs);
    }

    private record BiomeOutcome(String description,
                                Optional<BiomeLocator.BiomeMatch> match,
                                BlockPos origin,
                                BlockPos stepTarget) {
    }

    private final CharacterContext owner;
    private final ServerQueryBridge queryBridge;
    private final Supplier<String> taskSummarySupplier;
    private final GoToLauncher goToLauncher;
    private final IntentAwaiter intentAwaiter;
    private final BiConsumer<UUID, String> intentCanceller;

    public WorldQueryService(CharacterContext owner,
                             ServerQueryBridge queryBridge,
                             Supplier<String> taskSummarySupplier,
                             GoToLauncher goToLauncher,
                             IntentAwaiter intentAwaiter,
                             BiConsumer<UUID, String> intentCanceller) {
        this.owner = owner;
        this.queryBridge = queryBridge;
        this.taskSummarySupplier = taskSummarySupplier;
        this.goToLauncher = goToLauncher;
        this.intentAwaiter = intentAwaiter;
        this.intentCanceller = intentCanceller;
    }

    public String locateBiome(String query) {
        BiomeOutcome outcome = runBiomeQuery(query);
        return outcome == null ? "查询群系超时" : outcome.description();
    }

    public String locateResource(String query) {
        ServerPlayer body = owner.body();
        if (body == null || !(body.level() instanceof ServerLevel)) {
            return "not ready";
        }
        String q = query == null ? "" : query;
        return queryBridge.await(body.getServer(), "locateResource:" + q, () -> {
            ServerPlayer current = owner.body();
            if (current == null || !(current.level() instanceof ServerLevel lvl)) {
                return "身体还没准备好";
            }
            String resolved = ItemResolver.resolve(q, owner.driver());
            return WorldResourceLocator.locate(current, lvl, owner.memory(), q, resolved);
        }, 6_000L, "全图资源检索超时: " + q);
    }

    public String goToBiome(String query, boolean ready) {
        if (!ready || owner.driver() == null) return "not ready";
        BiomeOutcome outcome = runBiomeQuery(query);
        if (outcome == null) return "查找群系超时";
        if (outcome.match().isEmpty()) {
            return "未找到匹配群系: " + (query == null ? "" : query) + "\n" + outcome.description();
        }
        BiomeLocator.BiomeMatch match = outcome.match().get();
        if (match.distanceBlocks() <= 12) {
            return "已在目标群系 " + match.zhName() + "(" + match.biomeId() + ") 内，坐标="
                    + outcome.origin().toShortString();
        }
        BlockPos step = outcome.stepTarget();
        IntentResult accepted = goToLauncher.goTo(step.getX(), step.getY(), step.getZ());
        if (!accepted.isAccepted()) {
            return "前往 " + match.zhName() + " 失败: " + accepted.summary();
        }
        IntentResult done = intentAwaiter.await(accepted.intentId(), 35_000L);
        String moveSummary;
        if (done == null) {
            intentCanceller.accept(accepted.intentId(), "goto_biome_timeout");
            moveSummary = "PARTIAL (已推进35秒并暂停，可再次调用 goToBiome 继续或原地采集)";
        } else {
            moveSummary = done.summary();
        }
        String afterStatus = "";
        ServerPlayer body = owner.body();
        if (body != null && body.getServer() != null) {
            afterStatus = queryBridge.await(body.getServer(), "goToBiomeStatus", () -> {
                ServerPlayer cur = owner.body();
                if (cur == null || !(cur.level() instanceof ServerLevel sl)) return "";
                BlockPos pos = cur.blockPosition();
                String curId = BiomeLocator.biomeIdOf(sl.getBiome(pos));
                int remDist = (int) Math.round(Math.hypot(
                        match.pos().getX() - pos.getX(), match.pos().getZ() - pos.getZ()));
                return "当前位置=(" + pos.toShortString() + ") 当前群系="
                        + BiomeLocator.zhNameFor(curId) + "(" + curId + ") 距目标群系剩余约" + remDist + "格";
            }, 2_000L, "");
        }
        return "向" + match.zhName() + "(" + match.biomeId() + ")前进一段完成: " + moveSummary
                + (afterStatus.isBlank() ? "" : "\n" + afterStatus);
    }

    private BiomeOutcome runBiomeQuery(String query) {
        ServerPlayer body = owner.body();
        if (body == null || !(body.level() instanceof ServerLevel) || body.getServer() == null) {
            return new BiomeOutcome("not ready", Optional.empty(), BlockPos.ZERO, BlockPos.ZERO);
        }
        String q = query == null ? "" : query;
        BiomeLocator.SearchSnapshot snap = queryBridge.await(body.getServer(), "captureBiomeSnap:" + q, () -> {
            ServerPlayer current = owner.body();
            if (current == null || !(current.level() instanceof ServerLevel sl)) return null;
            return BiomeLocator.captureSnapshot(sl, current.blockPosition());
        }, 2_000L, null);
        if (snap == null) {
            return null;
        }
        String cleaned = q.strip();
        String lower = cleaned.toLowerCase(Locale.ROOT);
        boolean listAll = cleaned.isEmpty() || lower.contains("附近") || lower.contains("周围")
                || lower.equals("nearby") || lower.equals("all") || lower.contains("群系");
        // Perform noise biome spiral off the server thread when called from mind/worker threads.
        long budgetMs = body.getServer().isSameThread() ? 100L : 1200L;
        Optional<BiomeLocator.BiomeMatch> match = cleaned.isEmpty()
                ? Optional.empty()
                : BiomeLocator.findClosest(snap, q, budgetMs);
        String desc = listAll
                ? BiomeLocator.describe(snap, q, budgetMs)
                : BiomeLocator.describeFromMatch(snap.currentBiomeId(), snap.origin(), q, match);
        BlockPos stepTarget = match.isPresent()
                ? queryBridge.await(body.getServer(), "biomeStepTarget", () -> {
                    ServerPlayer current = owner.body();
                    if (current == null || !(current.level() instanceof ServerLevel sl)) return snap.origin();
                    return computeBiomeStepTarget(sl, snap.origin(), match.get().pos());
                }, 1_000L, snap.origin())
                : snap.origin();
        return new BiomeOutcome(desc, match, snap.origin(), stepTarget);
    }

    static BlockPos computeBiomeStepTarget(ServerLevel level, BlockPos origin, BlockPos biomePos) {
        double dx = biomePos.getX() - origin.getX();
        double dz = biomePos.getZ() - origin.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= 1.0) return origin;
        double leg = Math.min(dist, 100.0);
        int stepX = origin.getX() + (int) Math.round(dx / dist * leg);
        int stepZ = origin.getZ() + (int) Math.round(dz / dist * leg);
        if (level.dimensionType().hasCeiling()) {
            // Ceiling dimensions (e.g. Nether) have bedrock at logicalHeight (y=128), so never use MOTION_BLOCKING_NO_LEAVES.
            int minY = level.getMinBuildHeight() + 4;
            int maxSafeY = Math.max(minY, level.dimensionType().logicalHeight() - 8);
            int baseY = Math.max(minY, Math.min(maxSafeY, origin.getY()));
            if (level.hasChunk(stepX >> 4, stepZ >> 4)) {
                for (int offset = 0; offset <= 16; offset++) {
                    int up = Math.min(maxSafeY, baseY + offset);
                    BlockPos upPos = new BlockPos(stepX, up, stepZ);
                    if (RetreatPlanner.safeStand(level, upPos)) {
                        return upPos;
                    }
                    if (offset > 0) {
                        int down = Math.max(minY, baseY - offset);
                        BlockPos downPos = new BlockPos(stepX, down, stepZ);
                        if (RetreatPlanner.safeStand(level, downPos)) {
                            return downPos;
                        }
                    }
                }
            }
            return new BlockPos(stepX, baseY, stepZ);
        }
        int stepY = level.hasChunk(stepX >> 4, stepZ >> 4)
                ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, stepX, stepZ)
                : origin.getY();
        return new BlockPos(stepX, stepY, stepZ);
    }

    public String inventoryCount(String query) {
        ServerPlayer body = owner.body();
        if (body == null) return "no body";
        String raw = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (raw.isEmpty()) return "no item given";
        String id = raw.contains(":") ? raw : "minecraft:" + raw;
        var key = ResourceLocation.tryParse(id);
        if (key == null) return "unknown item: " + query;
        var item = BuiltInRegistries.ITEM.getOptional(key).orElse(null);
        if (item == null) return "unknown item: " + query;
        int count = InventoryReport.count(body, item);
        return id + " count=" + count;
    }

    public boolean isCookingItem(String query) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return false;
        String resolvedId = ItemResolver.resolve(query, owner.driver());
        return queryBridge.await(body.getServer(), "isCooking:" + resolvedId, () -> {
            ServerPlayer current = owner.body();
            if (current == null || current.level() == null) return Boolean.FALSE;
            var key = ResourceLocation.tryParse(
                    resolvedId.contains(":") ? resolvedId : "minecraft:" + resolvedId);
            if (key == null) return Boolean.FALSE;
            var item = BuiltInRegistries.ITEM.getOptional(key).orElse(null);
            if (item == null) return Boolean.FALSE;
            var mgr = current.level().getRecipeManager();
            var access = current.level().registryAccess();
            boolean hasCooking = false;
            for (var h : mgr.getAllRecipesFor(RecipeType.SMELTING)) {
                if (h.value().getResultItem(access).getItem() == item) {
                    hasCooking = true;
                    break;
                }
            }
            if (!hasCooking) {
                for (var h : mgr.getAllRecipesFor(RecipeType.BLASTING)) {
                    if (h.value().getResultItem(access).getItem() == item) {
                        hasCooking = true;
                        break;
                    }
                }
            }
            if (!hasCooking) {
                for (var h : mgr.getAllRecipesFor(RecipeType.SMOKING)) {
                    if (h.value().getResultItem(access).getItem() == item) {
                        hasCooking = true;
                        break;
                    }
                }
            }
            if (!hasCooking) return Boolean.FALSE;
            for (var h : mgr.getAllRecipesFor(RecipeType.CRAFTING)) {
                if (h.value().getResultItem(access).getItem() == item) return Boolean.FALSE;
            }
            return Boolean.TRUE;
        }, 2_000L, Boolean.FALSE);
    }

    public String lookupRecipe(String query) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return "身体还没准备好";
        String resolvedId = ItemResolver.resolve(query, owner.driver());
        return queryBridge.await(body.getServer(), "lookupRecipe:" + resolvedId, () -> {
            ServerPlayer current = owner.body();
            if (current == null || current.level() == null) return "世界未就绪";
            String norm = resolvedId.contains(":") ? resolvedId : "minecraft:" + resolvedId;
            var key = ResourceLocation.tryParse(norm);
            Item target = key == null ? null : BuiltInRegistries.ITEM.getOptional(key).orElse(null);
            if (target == null || target == Items.AIR) {
                return "未识别物品: " + query;
            }
            RecipeManager mgr = current.level().getRecipeManager();
            RegistryAccess access = current.level().registryAccess();
            var idx = ModpackRegistryAdapter.outputIndexFor(mgr, access);
            StringBuilder sb = new StringBuilder(norm).append(" 配方:\n");
            int hits = 0;

            for (var h : idx.crafting().getOrDefault(target, List.of())) {
                var out = h.value().getResultItem(access);
                Map<String, IngredientSlotSummary> grouped = new LinkedHashMap<>();
                for (var ing : h.value().getIngredients()) {
                    if (ing == null || ing.isEmpty()) continue;
                    var stacks = ing.getItems();
                    if (stacks.length == 0) continue;
                    String primaryId = formatItemId(stacks[0].getItem());
                    String slotKey = stacks.length + ":" + primaryId;
                    grouped.computeIfAbsent(slotKey, k -> new IngredientSlotSummary(primaryId, stacks))
                            .count++;
                }
                if (grouped.isEmpty()) continue;
                sb.append("  [工作台/craft x").append(out.getCount()).append("] ");
                appendIngredientList(current, sb, grouped);
                sb.append('\n');
                if (++hits >= 3) break;
            }
            hits += appendCookingSummary(current, sb, idx.smelting().getOrDefault(target, List.of()), access, "熔炉/smelt");
            hits += appendCookingSummary(current, sb, idx.blasting().getOrDefault(target, List.of()), access, "高炉/smelt");
            hits += appendCookingSummary(current, sb, idx.smoking().getOrDefault(target, List.of()), access, "烟熏炉/smelt");

            for (var h : idx.stonecutting().getOrDefault(target, List.of())) {
                var out = h.value().getResultItem(access);
                if (h.value().getIngredients().isEmpty()) continue;
                var stacks = h.value().getIngredients().get(0).getItems();
                if (stacks.length > 0) {
                    var inItem = stacks[0].getItem();
                    String inId = formatItemId(inItem);
                    sb.append("  [切石机/stonecut x").append(out.getCount()).append("] ")
                            .append(inId).append(" x1 (背包已有")
                            .append(countIngredientStacks(current, stacks)).append(")\n");
                    hits++;
                    break;
                }
            }
            for (var h : idx.smithing().getOrDefault(target, List.of())) {
                var out = h.value().getResultItem(access);
                sb.append("  [锻造台/smith x").append(out.getCount()).append("] ");
                appendSmithingSummary(current, sb, h);
                sb.append('\n');
                hits++;
                break;
            }
            hits += ModpackRegistryAdapter.appendCustomRecipes(mgr, access, target, sb, 4);
            String uses = ModpackSalienceEngine.formatItemUses(current, mgr, access, target, 8);
            if (!uses.isEmpty()) {
                if (hits > 0) sb.append('\n');
                sb.append(uses);
                hits++;
            }
            return hits == 0 ? norm + " 没有合成/加工配方与下游用途" : sb.toString().stripTrailing();
        }, 5_000L, "查询配方超时: " + query);
    }

    public String inspectBlock(int x, int y, int z) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return "身体还没准备好";
        BlockPos pos = new BlockPos(x, y, z);
        if (body.getServer().isSameThread()) {
            return body.level() instanceof ServerLevel sl ? ModpackRegistryAdapter.inspectBlock(sl, pos) : "世界未就绪";
        }
        return queryBridge.await(body.getServer(), "inspectBlock:" + pos.toShortString(),
                () -> {
                    ServerPlayer current = owner.body();
                    if (current == null || !(current.level() instanceof ServerLevel sl)) return "世界未就绪";
                    return ModpackRegistryAdapter.inspectBlock(sl, pos);
                }, 2_000L, "检查方块超时: " + pos.toShortString());
    }

    public String inspectItem(String query) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return "身体还没准备好";
        String q = query == null ? "" : query;
        if (body.getServer().isSameThread()) {
            return ModpackRegistryAdapter.inspectItem(body, q);
        }
        return queryBridge.await(body.getServer(), "inspectItem:" + q,
                () -> {
                    ServerPlayer current = owner.body();
                    if (current == null) return "身体还没准备好";
                    return ModpackRegistryAdapter.inspectItem(current, q);
                }, 2_000L, "检查物品超时: " + q);
    }

    public String scanArea(int radius) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return "身体还没准备好";
        if (body.getServer().isSameThread()) {
            return TerrainSafetyProbe.scanLocalArea(body, radius);
        }
        return queryBridge.await(body.getServer(), "scanArea:" + radius,
                () -> TerrainSafetyProbe.scanLocalArea(owner.body(), radius),
                3_000L, "局域安全详查超时");
    }

    public String surveyArea(int radius) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return "身体还没准备好";
        if (body.getServer().isSameThread()) {
            return ModpackSalienceEngine.surveyArea(body, owner.memory(), radius);
        }
        return queryBridge.await(body.getServer(), "surveyArea:" + radius,
                () -> ModpackSalienceEngine.surveyArea(owner.body(), owner.memory(), radius),
                4_000L, "全量语义普查超时");
    }

    public String searchRegistry(String query, String kind, int limit) {
        return ModpackRegistryAdapter.searchRegistry(query, kind, limit);
    }

    private static int appendCookingSummary(
            ServerPlayer body,
            StringBuilder sb,
            java.util.List<net.minecraft.world.item.crafting.RecipeHolder<?>> recipes,
            RegistryAccess access,
            String label) {
        for (var h : recipes) {
            var out = h.value().getResultItem(access);
            if (h.value().getIngredients().isEmpty()) continue;
            var stacks = h.value().getIngredients().get(0).getItems();
            if (stacks.length > 0) {
                String inId = formatItemId(stacks[0].getItem());
                sb.append("  [").append(label).append(" x").append(out.getCount()).append("] ")
                        .append(inId);
                if (stacks.length > 1) {
                    sb.append("(等").append(stacks.length).append("种)");
                }
                sb.append(" x1 + 燃料 (背包已有")
                        .append(countIngredientStacks(body, stacks)).append(")\n");
                return 1;
            }
        }
        return 0;
    }

    private static void appendIngredientList(
            ServerPlayer body,
            StringBuilder sb,
            Map<String, IngredientSlotSummary> grouped) {
        boolean first = true;
        for (var slot : grouped.values()) {
            if (!first) sb.append(", ");
            first = false;
            int have = countIngredientStacks(body, slot.stacks);
            sb.append(slot.primaryId);
            if (slot.stacks.length > 1) {
                sb.append("(等").append(slot.stacks.length).append("种)");
            }
            sb.append(" x").append(slot.count).append("(有").append(have).append(')');
        }
    }

    private static void appendSmithingSummary(
            ServerPlayer body,
            StringBuilder sb,
            net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
        Object recipe = holder.value();
        java.util.List<String> parts = new java.util.ArrayList<>();
        try {
            for (var field : recipe.getClass().getDeclaredFields()) {
                if (field.getType() == net.minecraft.world.item.crafting.Ingredient.class) {
                    field.setAccessible(true);
                    if (field.get(recipe) instanceof net.minecraft.world.item.crafting.Ingredient ing && !ing.isEmpty()) {
                        ItemStack[] stacks = ing.getItems();
                        if (stacks.length > 0) {
                            String id = formatItemId(stacks[0].getItem());
                            int have = countIngredientStacks(body, stacks);
                            parts.add(id + "(有" + have + ")");
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] smithing recipe reflection skipped for {}: {}", holder.id(), error.toString());
        }
        if (parts.isEmpty()) {
            sb.append(holder.id());
        } else {
            sb.append(String.join(" + ", parts));
        }
    }

    private static int countIngredientStacks(ServerPlayer body, ItemStack[] stacks) {
        if (body == null || stacks == null) return 0;
        int total = 0;
        java.util.Set<Item> seen = new java.util.HashSet<>();
        for (ItemStack st : stacks) {
            if (st != null && !st.isEmpty() && seen.add(st.getItem())) {
                total += body.getInventory().countItem(st.getItem());
            }
        }
        return total;
    }

    private static String formatItemId(Item item) {
        if (item == null || item == Items.AIR) return "air";
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        return "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
    }

    private static final class IngredientSlotSummary {
        final String primaryId;
        final ItemStack[] stacks;
        int count;

        IngredientSlotSummary(String primaryId, ItemStack[] stacks) {
            this.primaryId = primaryId;
            this.stacks = stacks;
        }
    }

    public String selfStatusReport() {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return "身体还没准备好";
        if (body.getServer().isSameThread()) {
            return formatSelfStatus(body);
        }
        return queryBridge.await(body.getServer(), "selfStatus",
                () -> owner.body() == null ? "身体还没准备好" : formatSelfStatus(owner.body()),
                2_000L, "查询自身状态超时");
    }

    private String formatSelfStatus(ServerPlayer body) {
        StringBuilder sb = new StringBuilder();
        BlockPos bp = body.blockPosition();
        String dim = body.level().dimension().location().getPath();
        String biome = "";
        if (body.level() instanceof ServerLevel sl) {
            biome = sl.getBiome(bp).unwrapKey().map(k -> k.location().getPath()).orElse("");
        }
        sb.append("生命与饥饿: HP=").append(Math.round(body.getHealth() * 10.0f) / 10.0f)
                .append('/').append(Math.round(body.getMaxHealth() * 10.0f) / 10.0f)
                .append(" 饥饿=").append(body.getFoodData().getFoodLevel()).append("/20")
                .append(" 饱和度=").append(Math.round(body.getFoodData().getSaturationLevel() * 10.0f) / 10.0f)
                .append(" 安全状态=").append(owner.safety().state()).append('\n');
        sb.append("位置与群系: (").append(bp.getX()).append(',').append(bp.getY()).append(',').append(bp.getZ())
                .append(") 维度=").append(dim)
                .append(biome.isEmpty() ? "" : " 群系=" + biome);
        BlockPos respawn = body.getRespawnPosition();
        if (respawn != null) {
            sb.append(" 重生床=(").append(respawn.getX()).append(',').append(respawn.getY()).append(',').append(respawn.getZ()).append(')');
        }
        sb.append('\n');
        sb.append("装备盔甲: ")
                .append("头=").append(itemSlotLabel(body.getItemBySlot(EquipmentSlot.HEAD)))
                .append(", 胸=").append(itemSlotLabel(body.getItemBySlot(EquipmentSlot.CHEST)))
                .append(", 腿=").append(itemSlotLabel(body.getItemBySlot(EquipmentSlot.LEGS)))
                .append(", 脚=").append(itemSlotLabel(body.getItemBySlot(EquipmentSlot.FEET)))
                .append(" (护甲值=").append(body.getArmorValue()).append(")\n");
        sb.append("手持物品: 主手=").append(itemSlotLabel(body.getMainHandItem()))
                .append(", 副手=").append(itemSlotLabel(body.getOffhandItem())).append('\n');
        String modpackSystems = ModpackPlayerBridge.describePlayerSystems(body);
        if (modpackSystems != null && !modpackSystems.isBlank()) {
            sb.append(modpackSystems);
            if (!modpackSystems.endsWith("\n")) sb.append('\n');
        }
        String waypointSummary = ModpackWaypointBridge.summarizeWaypointsForStatus(body, owner.memory(), null);
        if (waypointSummary != null && !waypointSummary.isBlank()) {
            sb.append(waypointSummary).append('\n');
        }
        var invSummary = InventoryReport.summary(body, 24);
        sb.append("背包(空余主槽位=").append(InventoryPolicy.freeMainSlots(body)).append("/36): ")
                .append(invSummary.isEmpty() ? "空" : String.join(", ", invSummary)).append('\n');
        String invOpp = ModpackSalienceEngine.summarizeInventoryOpportunities(body);
        if (!invOpp.isBlank()) {
            sb.append("特殊/高价值随身物品: ").append(invOpp).append('\n');
        }
        String task = taskSummarySupplier.get();
        sb.append("当前任务: ").append(task.isBlank() ? "空闲" : task);
        return sb.toString();
    }

    public String questOverview(String preferredHostName, String query) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return "身体未就绪";
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "questOverview:" + query, () -> {
                String res = ModpackQuestBridge.questOverview(current, preferredHostName, query);
                autoMountQuestItemTargets(current, preferredHostName, query);
                return res;
            }, 3_000L, "查询任务书超时");
        }
        String res = ModpackQuestBridge.questOverview(current, preferredHostName, query);
        autoMountQuestItemTargets(current, preferredHostName, query);
        return res;
    }

    public String questInspect(String preferredHostName, String query) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return "身体未就绪";
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "questInspect:" + query, () -> {
                String res = ModpackQuestBridge.questInspect(current, preferredHostName, query);
                autoMountQuestItemTargets(current, preferredHostName, query);
                return res;
            }, 3_000L, "查询任务详情超时");
        }
        String res = ModpackQuestBridge.questInspect(current, preferredHostName, query);
        autoMountQuestItemTargets(current, preferredHostName, query);
        return res;
    }

    public String questAct(String preferredHostName, String query) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return "身体未就绪";
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "questAct:" + query, () -> {
                String res = ModpackQuestBridge.questAct(current, preferredHostName, query);
                autoMountQuestItemTargets(current, preferredHostName, query);
                return res;
            }, 4_000L, "执行任务书操作超时");
        }
        String res = ModpackQuestBridge.questAct(current, preferredHostName, query);
        autoMountQuestItemTargets(current, preferredHostName, query);
        return res;
    }

    private void autoMountQuestItemTargets(ServerPlayer current, String preferredHostName, String query) {
        if (current == null || owner.highlightEngine() == null) return;
        java.util.List<String> targets = ModpackQuestBridge.extractPendingItemTaskTargets(
                current, preferredHostName, query, 4);
        if (!targets.isEmpty()) {
            owner.highlightEngine().watchQuiet(current, targets, MaterialHighlightEngine.DEFAULT_RADIUS);
        }
    }

    public String questBriefing(String preferredHostName) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return "";
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "questBriefing",
                    () -> ModpackQuestBridge.briefAutonomyQuests(current, preferredHostName), 2_000L, "");
        }
        return ModpackQuestBridge.briefAutonomyQuests(current, preferredHostName);
    }

    public String modpackOverview(String query) {
        ServerPlayer current = owner.body();
        if (current != null && current.getServer() != null && !current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "modpackOverview:" + query,
                    () -> ModpackQuestBridge.modpackOverview(query), 3_000L, "查询整合包模组超时");
        }
        return ModpackQuestBridge.modpackOverview(query);
    }

    public String readHandbook(String topic) {
        return SurvivalHandbook.readHandbook(topic, owner.memory());
    }

    public String experienceHint(String questBriefing) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return "";
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "experienceHint",
                    () -> SurvivalHandbook.buildContextualExperienceHint(owner.body(), questBriefing, owner.memory()),
                    1_500L, "");
        }
        return SurvivalHandbook.buildContextualExperienceHint(current, questBriefing, owner.memory());
    }

    public String useBackpack(String action, String item, int count, java.util.Set<String> protectedBuildItems) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return "身体未就绪";
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "useBackpack:" + action,
                    () -> ModpackPlayerBridge.useBackpackOrAccessory(
                            current, owner.driver(), action, item, count, protectedBuildItems),
                    3_000L, "操作背囊/配饰超时");
        }
        return ModpackPlayerBridge.useBackpackOrAccessory(
                current, owner.driver(), action, item, count, protectedBuildItems);
    }

    public String manageWaypoints(String preferredHostName, String action, String name, int x, int y, int z) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return "身体未就绪";
        String act = action == null ? "list" : action.strip().toLowerCase(java.util.Locale.ROOT);
        if ("tp".equals(act) || "teleport".equals(act) || "传送".equals(act)) {
            if (!current.getServer().isSameThread()) {
                return queryBridge.await(current.getServer(), "waypoints:tp",
                        () -> ModpackWaypointBridge.teleportToWaypoint(
                                owner.body(), owner.driver(), owner.memory(), preferredHostName, name, x, y, z),
                        4_000L + 11_000L, "传送至地图标记超时");
            }
            return ModpackWaypointBridge.teleportToWaypoint(
                    current, owner.driver(), owner.memory(), preferredHostName, name, x, y, z);
        }
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "waypoints:" + action,
                    () -> ModpackWaypointBridge.manageWaypoints(
                            owner.body(), owner.memory(), preferredHostName, action, name, x, y, z),
                    3_000L, "操作地图标记超时");
        }
        return ModpackWaypointBridge.manageWaypoints(
                current, owner.memory(), preferredHostName, action, name, x, y, z);
    }

    public Optional<ModpackWaypointBridge.WaypointEntry> resolveWaypoint(String preferredHostName, String query) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return Optional.empty();
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "resolveWaypoint:" + query,
                    () -> ModpackWaypointBridge.resolveWaypoint(owner.body(), owner.memory(), preferredHostName, query),
                    2_000L, Optional.empty());
        }
        return ModpackWaypointBridge.resolveWaypoint(current, owner.memory(), preferredHostName, query);
    }

    public String claimGraveNear(int x, int y, int z) {
        ServerPlayer current = owner.body();
        if (current == null || current.getServer() == null) return null;
        BlockPos target = new BlockPos(x, y, z);
        if (!current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "claimGrave:" + target.toShortString(),
                    () -> {
                        ServerPlayer bot = owner.body();
                        if (bot == null || !(bot.level() instanceof ServerLevel sl)) return null;
                        String res = ModpackPlayerBridge.tryClaimGraveAt(bot, sl, target);
                        if (res != null && owner.memory() != null) {
                            owner.memory().forgetPlace("我的坟墓");
                        }
                        return res;
                    }, 3_000L, null);
        }
        if (!(current.level() instanceof ServerLevel sl)) return null;
        String res = ModpackPlayerBridge.tryClaimGraveAt(current, sl, target);
        if (res != null && owner.memory() != null) {
            owner.memory().forgetPlace("我的坟墓");
        }
        return res;
    }

    private static String itemSlotLabel(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "空";
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        return stack.getCount() > 1 ? id + "x" + stack.getCount() : id;
    }
}
