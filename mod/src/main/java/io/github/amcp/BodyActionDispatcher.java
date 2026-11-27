package io.github.amcp;

import io.github.amcp.exec.MineActuator;
import io.github.amcp.mind.MindRuntime;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-character mind action dispatcher: builds & submits Mind intents, awaits
 * synchronous tool outcomes on the arbiter monitor, and renders look observations.
 */
final class BodyActionDispatcher {
    private final CharacterContext owner;
    private final ServerQueryBridge queryBridge;
    private final AutonomousCoordinator autonomous;
    private final Supplier<MindRuntime> mindSupplier;
    private final Function<Intent, IntentResult> submitter;

    BodyActionDispatcher(CharacterContext owner,
                         ServerQueryBridge queryBridge,
                         AutonomousCoordinator autonomous,
                         Supplier<MindRuntime> mindSupplier,
                         Function<Intent, IntentResult> submitter) {
        this.owner = owner;
        this.queryBridge = queryBridge;
        this.autonomous = autonomous;
        this.mindSupplier = mindSupplier;
        this.submitter = submitter;
    }

    String describeLookOutcome(long afterTick, IntentResult done) {
        if (done == null) return "还在看，稍等";
        if (done.status() != IntentResult.Status.SUCCEEDED) return done.summary();
        MindRuntime m = mindSupplier.get();
        if (m != null) {
            byte[] png = owner.vision().readFrameForCapture(afterTick);
            if (png != null) {
                String visual = m.describeVisionFrame(png, done.summary());
                if (visual != null && !visual.isBlank()) {
                    return "capture=tier1 真实视觉画面（已通过视觉模型直接查看当前游戏截屏）："
                            + visual + "\n" + done.summary();
                }
            }
        }
        return done.summary();
    }

    void cancelIntentIfActive(UUID intentId, String reason) {
        ServerPlayer bot = owner.body();
        PuppetDriver driver = owner.driver();
        if (intentId == null || driver == null || bot == null) return;
        var server = bot.getServer();
        if (server == null) return;
        queryBridge.await(server, "cancelTimeout:" + intentId, () -> {
            if (owner.arbiter().isActive(intentId)) {
                owner.arbiter().cancel(intentId, driver, reason == null ? "timeout" : reason);
            }
            return Boolean.TRUE;
        }, 2_000L, Boolean.FALSE);
    }

    IntentResult awaitIntent(UUID id, long timeoutMs) {
        if (id == null) return null;
        long deadline = System.currentTimeMillis() + timeoutMs;
        IntentArbiter arbiter = owner.arbiter();
        autonomous.onAwaitStart(id);
        boolean stoppedByUser = false;
        try {
            synchronized (arbiter) {
                while (arbiter.isActive(id)) {
                    MindRuntime m = mindSupplier.get();
                    if (m != null && m.isTurnCanceledOrStopped()) {
                        stoppedByUser = true;
                        break;
                    }
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) {
                        autonomous.onAwaitTimeout(id);
                        return null;
                    }
                    try {
                        arbiter.wait(Math.min(remaining, 250L));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
                if (!stoppedByUser) {
                    autonomous.onAwaitCompleted(id);
                    return arbiter.resultOf(id);
                }
            }
            MindRuntime m = mindSupplier.get();
            if (m != null && m.isExplicitStopRequested()) {
                cancelIntentIfActive(id, "mind.stop");
            } else {
                autonomous.markIntentDetachedByChat(id);
            }
            return null;
        } finally {
            autonomous.onAwaitEnd(id);
        }
    }

    IntentResult followPlayer(String name) {
        autonomous.clearResumable();
        ServerPlayer target = null;
        ServerPlayer current = owner.body();
        if (current != null && current.getServer() != null) {
            for (ServerPlayer player : current.getServer().getPlayerList().getPlayers()) {
                if (player == current) continue;
                if (name == null || name.isBlank()
                        || player.getName().getString().equalsIgnoreCase(name)) {
                    target = player;
                    break;
                }
            }
        }
        String resolved = target != null ? target.getName().getString() : (name == null ? "" : name);
        Intent intent = Intent.command(Intent.Kind.MOVE, "mind.follow", 60,
                Map.of("player", resolved), "within 4 blocks", Long.MAX_VALUE);
        if (target == null || !target.isAlive()) return IntentResult.failed(intent, "NO_TARGET");
        return submitter.apply(intent);
    }

    IntentResult goTo(int x, int y, int z) {
        autonomous.clearResumable();
        return submitter.apply(Intent.command(Intent.Kind.MOVE, "mind.goto", 80,
                Map.of("x", x, "y", y, "z", z, "radius", 2),
                "at " + x + " " + y + " " + z, Intent.deadlineFor(Intent.Kind.MOVE, owner.tick())));
    }

    IntentResult pickup(int radius) {
        autonomous.clearResumable();
        int r = Math.max(4, Math.min(radius <= 0 ? 16 : radius, 32));
        Intent intent = Intent.autonomous(Intent.Kind.MINE, "mind.pickup",
                Map.of("radius", r), "no dropped items within " + r + " blocks",
                Intent.deadlineFor(Intent.Kind.MINE, owner.tick()));
        return owner.driver() == null ? IntentResult.failed(intent, "NOT_READY") : submitter.apply(intent);
    }

    IntentResult collect(String item, int count) {
        String resolved = ItemResolver.resolve(item, owner.driver());
        if ("minecraft:grass_block".equals(resolved)) resolved = "minecraft:dirt";
        return submitWorkIntent(Intent.Kind.MINE, "mind.collect", resolved, count, Map.of());
    }

    IntentResult craft(String item, int count) {
        return submitWorkIntent(Intent.Kind.CRAFT, "mind.craft", ItemResolver.resolve(item, owner.driver()), count, Map.of());
    }

    IntentResult smelt(String item, int count, String material) {
        PuppetDriver driver = owner.driver();
        String resolved = ItemResolver.resolve(item, driver);
        Map<String, Object> extra = new HashMap<>();
        if (material != null && !material.isBlank()) extra.put("material", ItemResolver.resolve(material, driver));
        return submitWorkIntent(Intent.Kind.CRAFT, "mind.smelt", resolved, count, extra);
    }

    IntentResult stonecut(String item, int count, String inputItem) {
        PuppetDriver driver = owner.driver();
        String resolved = ItemResolver.resolve(item, driver);
        Map<String, Object> extra = new HashMap<>();
        if (inputItem != null && !inputItem.isBlank()) extra.put("material", ItemResolver.resolve(inputItem, driver));
        return submitWorkIntent(Intent.Kind.CRAFT, "mind.stonecut", resolved, count, extra);
    }

    IntentResult smith(String outputItem, String baseItem, String material, String template) {
        PuppetDriver driver = owner.driver();
        String resolved = ItemResolver.resolve(outputItem, driver);
        Map<String, Object> extra = new HashMap<>();
        if (baseItem != null && !baseItem.isBlank()) extra.put("base", ItemResolver.resolve(baseItem, driver));
        if (material != null && !material.isBlank()) extra.put("material", ItemResolver.resolve(material, driver));
        if (template != null && !template.isBlank()) extra.put("template", ItemResolver.resolve(template, driver));
        return submitWorkIntent(Intent.Kind.CRAFT, "mind.smith", resolved, 1, extra);
    }

    IntentResult equipItem(String item, String slot) {
        autonomous.clearResumable();
        String resolved = ItemResolver.resolve(item, owner.driver());
        Map<String, Object> args = new HashMap<>();
        args.put("op", "equip");
        args.put("item", resolved);
        if (slot != null && !slot.isBlank()) args.put("slot", slot.strip());
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.equip", 75, args,
                "equipped " + resolved, Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult dropItems(String item, int count) {
        autonomous.clearResumable();
        String resolved = ItemResolver.resolve(item, owner.driver());
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.drop", 75,
                Map.of("op", "drop", "item", resolved, "count", Math.max(0, count)),
                "dropped " + resolved, Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult placeBlockAt(String item, int x, int y, int z) {
        autonomous.clearResumable();
        String resolved = ItemResolver.resolve(item, owner.driver());
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.place", 75,
                Map.of("op", "place_block", "item", resolved, "x", x, "y", y, "z", z),
                "placed " + resolved + " at " + x + "," + y + "," + z,
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult useBlockAt(int x, int y, int z) {
        autonomous.clearResumable();
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.use", 75,
                Map.of("op", "use_block", "x", x, "y", y, "z", z),
                "used block at " + x + "," + y + "," + z,
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult mineBlock(int x, int y, int z) {
        autonomous.clearResumable();
        return submitter.apply(Intent.command(Intent.Kind.MINE, "mind.mine_block", 75,
                Map.of("op", "mine_block", "x", x, "y", y, "z", z),
                "mined block at " + x + "," + y + "," + z,
                Intent.deadlineFor(Intent.Kind.MINE, owner.tick())));
    }

    IntentResult mineVein(int x, int y, int z, int maxBlocks) {
        autonomous.clearResumable();
        int clamped = maxBlocks <= 0 ? 16 : Math.min(maxBlocks, 32);
        return submitter.apply(Intent.command(Intent.Kind.MINE, "mind.mine_vein", 75,
                Map.of("op", "mine_vein", "x", x, "y", y, "z", z, "maxBlocks", clamped),
                "mined vein from " + x + "," + y + "," + z + " (max=" + clamped + ")",
                Intent.deadlineFor(Intent.Kind.MINE, owner.tick())));
    }

    IntentResult digArea(int x1, int y1, int z1, int x2, int y2, int z2) {
        autonomous.clearResumable();
        Map<String, Object> args = new HashMap<>();
        args.put("op", "dig_area");
        args.put("x1", x1);
        args.put("y1", y1);
        args.put("z1", z1);
        args.put("x2", x2);
        args.put("y2", y2);
        args.put("z2", z2);
        return submitter.apply(Intent.command(Intent.Kind.MINE, "mind.dig_area", 75, args,
                "dug area (" + x1 + "," + y1 + "," + z1 + ")..(" + x2 + "," + y2 + "," + z2 + ")",
                Intent.deadlineFor(Intent.Kind.MINE, owner.tick())));
    }

    IntentResult eat(String item) {
        autonomous.clearResumable();
        Map<String, Object> args = new HashMap<>();
        args.put("op", "eat");
        if (item != null && !item.isBlank()) {
            args.put("item", ItemResolver.resolve(item, owner.driver()));
        }
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.eat", 80, args,
                "ate food", Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult sleepInBed(int x, int y, int z, boolean hasCoords) {
        autonomous.clearResumable();
        Map<String, Object> args = new HashMap<>();
        args.put("op", "sleep");
        if (hasCoords) {
            args.put("x", x);
            args.put("y", y);
            args.put("z", z);
        }
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.sleep", 75, args,
                "slept in bed", Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult attackEntity(String target, String weapon) {
        autonomous.clearResumable();
        Map<String, Object> args = new HashMap<>();
        args.put("op", "attack_entity");
        args.put("target", target == null ? "" : target.strip());
        if (weapon != null && !weapon.isBlank()) {
            args.put("weapon", ItemResolver.resolve(weapon, owner.driver()));
        }
        int killGoal = io.github.amcp.exec.InteractActuator.parseKillGoal(target);
        long durationTicks = Math.min(1400L, 500L + (killGoal - 1L) * 280L);
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.attack", 80, args,
                "attacked entity " + (target == null ? "" : target),
                owner.tick() + durationTicks));
    }

    IntentResult interactEntity(String target, String item) {
        autonomous.clearResumable();
        Map<String, Object> args = new HashMap<>();
        args.put("op", "interact_entity");
        args.put("target", target == null ? "" : target.strip());
        if (item != null && !item.isBlank()) {
            args.put("item", ItemResolver.resolve(item, owner.driver()));
        }
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.interact_entity", 75, args,
                "interacted with entity " + (target == null ? "" : target),
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult openMenu(int x, int y, int z) {
        autonomous.clearResumable();
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.open_menu", 75,
                Map.of("op", "open_menu", "x", x, "y", y, "z", z),
                "opened menu at " + x + "," + y + "," + z,
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult clickMenuSlot(int slot, int button, String clickType) {
        autonomous.clearResumable();
        Map<String, Object> args = new HashMap<>();
        args.put("op", "click_menu_slot");
        args.put("clickSlot", slot);
        args.put("button", button);
        if (clickType != null && !clickType.isBlank()) {
            args.put("clickType", clickType.strip());
        }
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.click_menu", 75, args,
                "clicked menu slot " + slot,
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult closeMenu() {
        autonomous.clearResumable();
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.close_menu", 75,
                Map.of("op", "close_menu"),
                "menu closed",
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult clickMenuButton(int buttonId) {
        autonomous.clearResumable();
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.click_menu_button", 75,
                Map.of("op", "click_menu_button", "button", buttonId),
                "clicked menu button " + buttonId,
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    IntentResult useItem(String item, String hand, String target, boolean sneak) {
        autonomous.clearResumable();
        Map<String, Object> args = new HashMap<>();
        args.put("op", "use_item");
        if (item != null && !item.isBlank()) {
            args.put("item", ItemResolver.resolve(item, owner.driver()));
        }
        if (hand != null && !hand.isBlank()) {
            args.put("hand", hand.strip());
        }
        args.put("sneak", sneak);
        String targetTrim = target == null ? "" : target.strip();
        if (!targetTrim.isEmpty()) {
            String[] parts = targetTrim.split("[,\\s]+");
            if (parts.length == 3) {
                try {
                    args.put("x", Integer.parseInt(parts[0]));
                    args.put("y", Integer.parseInt(parts[1]));
                    args.put("z", Integer.parseInt(parts[2]));
                } catch (NumberFormatException bad) {
                    Intent badIntent = Intent.command(Intent.Kind.INTERACT, "mind.use_item", 75, args,
                            "use item", Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick()));
                    return IntentResult.failed(badIntent, "INVALID_TARGET_COORDS:" + targetTrim);
                }
            } else {
                Intent badIntent = Intent.command(Intent.Kind.INTERACT, "mind.use_item", 75, args,
                        "use item", Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick()));
                return IntentResult.failed(badIntent, "INVALID_TARGET_COORDS:" + targetTrim);
            }
        }
        return submitter.apply(Intent.command(Intent.Kind.INTERACT, "mind.use_item", 75, args,
                "used item " + (item == null || item.isBlank() ? "held" : item),
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick())));
    }

    private IntentResult submitWorkIntent(Intent.Kind kind, String source, String resolved,
                                          int count, Map<String, Object> extraArgs) {
        autonomous.clearResumable();
        PuppetDriver driver = owner.driver();
        int want = Math.max(1, count);
        int have = driver == null ? -1 : driver.countItem(resolved);
        int target = MineActuator.targetCount(have, want);
        Map<String, Object> args = new HashMap<>(extraArgs);
        args.put("item", resolved);
        args.put("count", want);
        args.put("target", target);
        Intent intent = Intent.autonomous(kind, source, Collections.unmodifiableMap(args),
                "inventory " + resolved + " >= " + target, Intent.deadlineFor(kind, owner.tick()));
        return (driver == null || owner.controller() == null)
                ? IntentResult.failed(intent, "NOT_READY") : submitter.apply(intent);
    }
}
