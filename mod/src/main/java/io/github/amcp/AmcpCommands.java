package io.github.amcp;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.github.amcp.memory.MemoryService;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Brigadier {@code /amcp} command registration and debug/character management handlers.
 */
final class AmcpCommands {
    private AmcpCommands() {
    }

    static boolean isValidCharacterName(String name) {
        return MultiplayerGuardSupport.isValidCharacterName(name);
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("amcp")
                .then(Commands.literal("debug")
                        .requires(src -> src.hasPermission(2))
                        .executes(context -> {
                            context.getSource().sendSuccess(() -> Component.literal(debugReport()), false);
                            return 1;
                        })
                        .then(Commands.literal("todos")
                                .executes(context -> {
                                    context.getSource().sendSuccess(() -> Component.literal(debugTodos(null)), false);
                                    return 1;
                                })
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests((context, builder) -> suggestCharacters(builder))
                                        .executes(context -> {
                                            String name = StringArgumentType.getString(context, "name");
                                            context.getSource().sendSuccess(() -> Component.literal(debugTodos(name)), false);
                                            return 1;
                                        }))))
                .then(Commands.literal("build")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("status")
                                .executes(context -> {
                                    context.getSource().sendSuccess(
                                            () -> Component.literal(CharacterLifecycleManager.primaryBuildStatus()), false);
                                    return 1;
                                })
                                .then(Commands.literal("dump").executes(context -> {
                                    String result = dumpBuildStatus(context.getSource().getServer());
                                    context.getSource().sendSuccess(() -> Component.literal(result), false);
                                    return result.startsWith("wrote") ? 1 : 0;
                                })))
                        .then(Commands.literal("resume").executes(context -> {
                            CharacterRuntime rt = AMCP.REGISTRY.primary();
                            String ack = rt == null ? "no resumable build plan" : rt.resumeBuild();
                            context.getSource().sendSuccess(() -> Component.literal(ack), false);
                            return 1;
                        }))
                        .then(Commands.literal("refresh").executes(context -> {
                            CharacterRuntime rt = AMCP.REGISTRY.primary();
                            String ack = rt == null ? "no active or resumable projection" : rt.refreshBuildProjection();
                            context.getSource().sendSuccess(() -> Component.literal(ack), false);
                            return 1;
                        }))
                        .then(Commands.literal("start")
                                .then(Commands.argument("query", StringArgumentType.string())
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .executes(context -> {
                                                                    String query = StringArgumentType.getString(context, "query");
                                                                    int x = IntegerArgumentType.getInteger(context, "x");
                                                                    int y = IntegerArgumentType.getInteger(context, "y");
                                                                    int z = IntegerArgumentType.getInteger(context, "z");
                                                                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                                                                    String ack = rt == null ? "build rejected: not ready" : rt.requestBuild(query, x, y, z);
                                                                    context.getSource().sendSuccess(() -> Component.literal(ack), false);
                                                                    return 1;
                                                                })))))))
                .then(Commands.literal("character")
                        .then(Commands.literal("spawn")
                                .requires(src -> src.hasPermission(2))
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(context -> {
                                            String name = StringArgumentType.getString(context, "name").strip();
                                            if (!isValidCharacterName(name)) {
                                                context.getSource().sendFailure(
                                                        Component.literal("name must be 1-16 chars [A-Za-z0-9_]: " + name));
                                                return 0;
                                            }
                                            var server = context.getSource().getServer();
                                            if (server.getPlayerList().getPlayerByName(name) != null) {
                                                context.getSource().sendFailure(
                                                        Component.literal("already online: " + name));
                                                return 0;
                                            }
                                            ServerLevel level = context.getSource().getEntity() instanceof ServerPlayer host
                                                    ? host.serverLevel() : server.overworld();
                                            var spawnPos = context.getSource().getEntity() instanceof ServerPlayer host
                                                    ? host.position() : level.getSharedSpawnPos().getCenter();
                                            CharacterStore.upsert(name, spawnPos.x, spawnPos.y, spawnPos.z);
                                            boolean accepted = BodyAdapter.spawn(server, name, level,
                                                    spawnPos, player -> {
                                                        player.setHealth(20.0f);
                                                        CharacterLifecycleManager.bindCharacter(player, name);
                                                        AMCP.LOG.info("[AMCP] 额外角色已生成: {} @ {}",
                                                                name, player.blockPosition());
                                                        SkinSync.broadcast(name);
                                                    });
                                            context.getSource().sendSuccess(() -> Component.literal(
                                                    accepted ? "spawning " + name : "spawn rejected: " + name), false);
                                            return accepted ? 1 : 0;
                                        })))
                        .then(Commands.literal("despawn")
                                .requires(src -> src.hasPermission(2))
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests((context, builder) -> suggestCharacters(builder))
                                        .executes(context -> {
                                            String name = StringArgumentType.getString(context, "name");
                                            var server = context.getSource().getServer();
                                            var player = server.getPlayerList().getPlayerByName(name);
                                            if (player == null && !CharacterStore.contains(name)) {
                                                context.getSource().sendFailure(Component.literal("not found: " + name));
                                                return 0;
                                            }
                                            if (player != null) {
                                                AMCP.REGISTRY.remove(player.getUUID());
                                                BodyAdapter.despawn(server, player);
                                            }
                                            CharacterStore.remove(name);
                                            context.getSource().sendSuccess(() -> Component.literal("despawned " + name), false);
                                            return 1;
                                        })))
                        .then(Commands.literal("delete")
                                .requires(src -> src.hasPermission(2))
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests((context, builder) -> suggestCharacters(builder))
                                        .executes(context -> deleteCharacterCommand(
                                                context.getSource(), StringArgumentType.getString(context, "name")))))
                        .then(Commands.literal("remove")
                                .requires(src -> src.hasPermission(2))
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests((context, builder) -> suggestCharacters(builder))
                                        .executes(context -> deleteCharacterCommand(
                                                context.getSource(), StringArgumentType.getString(context, "name")))))
                        .then(Commands.literal("list").executes(context -> {
                            context.getSource().sendSuccess(() -> Component.literal(
                                    "characters: " + String.join(", ", AMCP.REGISTRY.all().stream()
                                            .map(CharacterRuntime::name).toList())), false);
                            return 1;
                        })))
                .then(Commands.literal("chat")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                .executes(context -> {
                                    AmcpChat.record("console", StringArgumentType.getString(context, "text"));
                                    return 1;
                                }))));
    }

    private static String debugTodos(String characterName) {
        CharacterRuntime rt = (characterName == null || characterName.isBlank())
                ? AMCP.REGISTRY.primary() : AMCP.REGISTRY.byName(characterName);
        if (rt == null) return "no character bound";
        return "todos[" + rt.name() + "]:\n" + rt.todoList();
    }

    private static String dumpBuildStatus(MinecraftServer server) {
        CharacterRuntime primary = AMCP.REGISTRY.primary();
        var report = primary == null ? null : primary.buildStatusReport();
        var session = primary == null ? null : primary.activeBuild();
        if (report == null || session == null) return "no active build to dump";
        var plan = session.plan();
        Path file = server.getServerDirectory().resolve("amcp").resolve("build-status.json");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, report.toJson(plan.schematicId(), plan.schematicId(),
                            plan.origin().getX(), plan.origin().getY(), plan.origin().getZ(),
                            plan.schematic().heightY()),
                    StandardCharsets.UTF_8);
            return "wrote " + file;
        } catch (IOException error) {
            AMCP.LOG.warn("[AMCP] could not dump build status: {}", error.toString());
            return "dump failed: " + error.getMessage();
        }
    }

    private static String debugReport() {
        var out = new StringBuilder("[AMCP]\n");
        out.append("build-tag=").append(AMCP.BUILD_TAG).append('\n');
        CharacterRuntime primary = AMCP.REGISTRY.primary();
        if (primary == null) {
            out.append("intent=none\n");
        } else {
            out.append("intent=").append(primary.status()).append('\n');
            var active = primary.arbiter().active();
            if (active != null) out.append("postcondition=").append(active.postcondition()).append('\n');
            out.append("safety=").append(primary.safety().state())
                    .append(" reason=").append(primary.safety().reason()).append('\n');
            out.append("journal cursor=").append(primary.journalCursor())
                    .append(" last=").append(primary.journal().lastSeq()).append('\n');
            out.append("build=").append(primary.buildStatus()).append('\n');
            out.append("projection=").append(primary.buildActuator().projectionState()).append('\n');
            out.append("mind=").append(primary.mind() == null
                    ? "not-ready backend=none" : primary.mind().status()).append('\n');
            out.append("embodiment=").append(primary.embodiment().debugState(primary.bot())).append('\n');
            out.append("vision=").append(primary.vision().debugState(AMCP.REGISTRY.tick())).append('\n');
        }
        out.append("tps=").append(String.format(Locale.ROOT, "%.2f", CharacterLifecycleManager.tps()))
                .append(" windowTicks=").append(CharacterLifecycleManager.tpsWindowTicks()).append('\n');
        out.append("lastSay=").append(AmcpChat.lastSaid()).append('\n');
        out.append("control=").append(ControlBridge.debugState()).append('\n');
        for (var entry : CharacterStore.entries()) {
            byte[] bytes = entry.skin() == null ? null : SkinPool.readLocalPng(entry.skin());
            out.append("skin[").append(entry.name()).append("]=").append(entry.skin())
                    .append(" found=").append(SkinPool.get(entry.skin()) != null)
                    .append(" bytes=").append(bytes == null ? 0 : bytes.length)
                    .append('\n');
        }
        var snapshot = primary == null ? null : primary.snapshot();
        if (snapshot == null) {
            out.append("snapshot=none\n");
        } else {
            out.append("snapshot seq=").append(snapshot.seq())
                    .append(" tick=").append(snapshot.tick())
                    .append(" age=").append(Math.max(0, AMCP.REGISTRY.tick() - snapshot.tick()))
                    .append('\n');
            out.append("events(last20)=\n");
            for (var event : primary.journal().recent(20)) {
                out.append("  #").append(event.seq())
                        .append(' ').append(event.kind())
                        .append(" sal=").append(event.salience())
                        .append(' ').append(event.detail()).append('\n');
            }
        }
        return out.toString();
    }

    private static CompletableFuture<Suggestions> suggestCharacters(SuggestionsBuilder builder) {
        var names = new LinkedHashSet<String>();
        for (CharacterRuntime rt : AMCP.REGISTRY.all()) names.add(rt.name());
        for (CharacterStore.Entry entry : CharacterStore.entries()) names.add(entry.name());
        return SharedSuggestionProvider.suggest(names, builder);
    }

    static int deleteCharacterCommand(CommandSourceStack source, String rawName) {
        String name = rawName == null ? "" : rawName.strip();
        if (name.isEmpty()) {
            source.sendFailure(Component.literal("character name required"));
            return 0;
        }
        if (ServerHooks.BOT_NAME.equalsIgnoreCase(name)) {
            source.sendFailure(Component.literal(
                    "默认角色 " + ServerHooks.BOT_NAME + " 不能永久删除；如需暂时移出请用 /amcp character despawn " + ServerHooks.BOT_NAME));
            return 0;
        }
        var server = source.getServer();
        var player = server.getPlayerList().getPlayerByName(name);
        String canonical = player != null ? player.getName().getString() : name;
        boolean existed = player != null || CharacterStore.contains(name) || AMCP.REGISTRY.byName(name) != null;
        if (player != null) {
            AMCP.REGISTRY.remove(player.getUUID());
            BodyAdapter.despawn(server, player);
        } else {
            var rt = AMCP.REGISTRY.byName(name);
            if (rt != null && rt.bot() != null) AMCP.REGISTRY.remove(rt.bot().getUUID());
        }
        CharacterLifecycleManager.clearDeathRecord(canonical);
        CharacterStore.remove(canonical);
        MemoryService.closeFor(canonical);
        String storageKey = CharacterRuntime.safeStorageKey(canonical);
        Path worldRoot = server.getWorldPath(LevelResource.ROOT);
        Path memDir = worldRoot.resolve("amcp").resolve("memory");
        boolean deletedFiles = false;
        try {
            deletedFiles |= Files.deleteIfExists(memDir.resolve(storageKey + ".db"));
            Files.deleteIfExists(memDir.resolve(storageKey + ".db-wal"));
            Files.deleteIfExists(memDir.resolve(storageKey + ".db-shm"));
            Path charCfg = server.getServerDirectory()
                    .resolve("config").resolve("amcp").resolve("characters").resolve(storageKey);
            if (Files.exists(charCfg)) {
                try (var walk = Files.walk(charCfg)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException error) {
                            AMCP.LOG.warn("[AMCP] failed removing {}: {}", p, error.toString());
                        }
                    });
                }
                deletedFiles = true;
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] cleanup for deleted character {} hit {}", canonical, error.toString());
        }
        if (!existed && !deletedFiles) {
            source.sendFailure(Component.literal("character not found: " + canonical));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("deleted character " + canonical), false);
        return 1;
    }
}
