package com.tio.serverjanitor.command;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.jetbrains.annotations.Nullable;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.cleanup.CleanupTrashVault;
import com.tio.serverjanitor.cleanup.EntityCleanupService.EntityCleanupResult;
import com.tio.serverjanitor.cleanup.ItemCleanupService.CleanupResult;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.JanitorConfig;
import com.tio.serverjanitor.config.JanitorConfig.MutationResult;
import com.tio.serverjanitor.config.ResourceMatcher;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.monitor.EmergencyCoordinator;
import com.tio.serverjanitor.monitor.EmergencyCoordinator.EmergencyState;
import com.tio.serverjanitor.monitor.LagMonitorService;
import com.tio.serverjanitor.monitor.LagMonitorService.ChunkHotspot;
import com.tio.serverjanitor.monitor.LagMonitorService.LagSnapshot;
import com.tio.serverjanitor.runtime.ServerJanitorRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;

/**
 * Brigadier command tree for {@code /janitor}.
 *
 * <p>Public ({@code level >= 0}): {@code next}.
 * <p>Staff ({@code level >= 2}): {@code status}, {@code inspect}, {@code clean}, {@code trash},
 * {@code protect}, {@code tp}, {@code ack}, {@code reload}.
 */
public final class JanitorCommand {
    public static final int OP_PERMISSION_LEVEL = 2;
    public static final int INSPECT_TOP_HOTSPOTS = 5;

    private JanitorCommand() {}

    @FunctionalInterface
    private interface RuntimeCommandAction {
        int execute(CommandSourceStack source, ServerJanitorRuntime runtime);
    }

    public static void register(
            CommandDispatcher<CommandSourceStack> dispatcher,
            Supplier<Optional<ServerJanitorRuntime>> runtimeSupplier) {
        Objects.requireNonNull(dispatcher, "dispatcher");
        Objects.requireNonNull(runtimeSupplier, "runtimeSupplier");

        dispatcher.register(Commands.literal("janitor")
                .then(Commands.literal("next")
                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "next", JanitorCommand::executeNext)))
                .then(Commands.literal("status")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "status", JanitorCommand::executeStatus)))
                .then(Commands.literal("inspect")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "inspect", JanitorCommand::executeInspect)))
                .then(Commands.literal("clean")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .then(Commands.literal("items")
                                .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "clean_items",
                                        (source, runtime) -> executeCleanItemsAll(source, runtime)))
                                .then(Commands.literal("all")
                                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "clean_items_all",
                                                (source, runtime) -> executeCleanItemsAll(source, runtime))))
                                .then(Commands.literal("dominant")
                                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "clean_items_dominant",
                                                (source, runtime) -> executeCleanItemsDominant(source, runtime)))))
                        .then(Commands.literal("entities")
                                .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "clean_entities",
                                        JanitorCommand::executeCleanEntities)))
                        .then(Commands.literal("chunk")
                                .then(Commands.argument("dim", DimensionArgument.dimension())
                                        .then(Commands.argument("cx", IntegerArgumentType.integer())
                                                .then(Commands.argument("cz", IntegerArgumentType.integer())
                                                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "clean_chunk",
                                                                (source, runtime) -> executeCleanChunk(ctx, source, runtime, null)))
                                                        .then(Commands.argument("entity_type", ResourceLocationArgument.id())
                                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggestResource(
                                                                        BuiltInRegistries.ENTITY_TYPE.keySet(),
                                                                        builder))
                                                                .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "clean_chunk_type",
                                                                        (source, runtime) -> executeCleanChunk(
                                                                                ctx,
                                                                                source,
                                                                                runtime,
                                                                                ResourceLocationArgument.getId(ctx, "entity_type"))))))))))
                .then(Commands.literal("trash")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "trash", JanitorCommand::executeTrash)))
                .then(Commands.literal("protect")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .then(Commands.literal("add")
                                .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "protect_add_hand",
                                        JanitorCommand::executeProtectAddHeld))
                                .then(Commands.argument("entry", StringArgumentType.greedyString())
                                        .suggests(JanitorCommand::suggestProtectAddEntries)
                                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "protect_add",
                                                (source, runtime) -> executeProtectAddRule(
                                                        source,
                                                        runtime,
                                                        StringArgumentType.getString(ctx, "entry"))))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("entry", StringArgumentType.greedyString())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                JanitorConfig.getProtectedItemRules(),
                                                builder))
                                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "protect_remove",
                                                (source, runtime) -> executeProtectRemoveRule(
                                                        source,
                                                        runtime,
                                                        StringArgumentType.getString(ctx, "entry"))))))
                        .then(Commands.literal("list")
                                .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "protect_list",
                                        JanitorCommand::executeProtectList))))
                .then(Commands.literal("tp")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .then(Commands.argument("dim", DimensionArgument.dimension())
                                .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                                        .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                                .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "tp",
                                                                (source, runtime) -> executeTeleport(ctx, source, runtime))))))))
                .then(Commands.literal("ack")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "ack", JanitorCommand::executeAck)))
                .then(Commands.literal("reload")
                        .requires(source -> source.hasPermission(OP_PERMISSION_LEVEL))
                        .executes(ctx -> runWithRuntime(ctx.getSource(), runtimeSupplier, "reload", JanitorCommand::executeReload))));
    }

    private static int runWithRuntime(
            CommandSourceStack source,
            Supplier<Optional<ServerJanitorRuntime>> runtimeSupplier,
            String actionName,
            RuntimeCommandAction action) {
        ServerJanitorRuntime runtime = runtimeSupplier.get().orElse(null);
        if (runtime == null || runtime.isClosed()) {
            source.sendFailure(Component.literal("Server Janitor runtime is not active."));
            return 0;
        }
        return runtime.safeExecution().call(
                "command_" + actionName,
                () -> action.execute(source, runtime),
                0);
    }

    private static int executeNext(CommandSourceStack source, ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();

        int itemSeconds = runtime.itemCleanupService().secondsUntilNextSweep();
        if (itemSeconds >= 0) {
            sendSuccess(source, messages.formatPrefixed(
                    "serverjanitor.command.next.scheduled",
                    Map.of("seconds", itemSeconds)));
        } else {
            sendSuccess(source, messages.formatPrefixed("serverjanitor.command.next.disabled"));
        }

        int entitySeconds = runtime.entityCleanupService().secondsUntilNextSweep();
        if (entitySeconds >= 0) {
            sendSuccess(source, messages.formatPrefixed(
                    "serverjanitor.command.next.entities.scheduled",
                    Map.of("seconds", entitySeconds)));
        } else {
            sendSuccess(source, messages.formatPrefixed("serverjanitor.command.next.entities.disabled"));
        }
        return 1;
    }

    private static int executeStatus(CommandSourceStack source, ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();
        ConfigSnapshot config = runtime.config();
        MinecraftServer server = runtime.server();

        LagSnapshot lagSnapshot = runtime.lagMonitorService().latestSnapshot();
        if (lagSnapshot == LagSnapshot.EMPTY && server != null) {
            lagSnapshot = runtime.lagMonitorService().scanNow(server);
        }
        double mspt = server != null ? LagMonitorService.readServerMspt(server) : lagSnapshot.mspt();

        sendSuccess(source, messages.formatPrefixed("serverjanitor.command.status.header"));
        sendSuccess(source, messages.format(
                "serverjanitor.command.status.performance",
                Map.of(
                        "mspt", formatDouble(mspt),
                        "items", lagSnapshot.totalItemEntities(),
                        "entities", lagSnapshot.totalNonPlayerEntities())));

        EmergencyCoordinator coordinator = runtime.emergencyCoordinator();
        EmergencyState state = coordinator.state();
        Component emergencyDetail = switch (state) {
            case PENDING_FALLBACK, STAFF_ACKNOWLEDGED -> messages.format(
                    "serverjanitor.command.status.emergency.detail.fallback",
                    Map.of("seconds", coordinator.fallbackRemainingSeconds()));
            case COOLDOWN, ANTI_LOOP_BACKOFF -> messages.format(
                    "serverjanitor.command.status.emergency.detail.cooldown",
                    Map.of("seconds", coordinator.cooldownRemainingSeconds()));
            case NORMAL -> messages.format("serverjanitor.command.status.emergency.detail.none");
        };
        sendSuccess(source, messages.format(
                "serverjanitor.command.status.emergency",
                Map.of(
                        "state", state.name(),
                        "detail", emergencyDetail)));

        Component itemsNext = formatScheduleStatus(messages, runtime.itemCleanupService().secondsUntilNextSweep());
        Component entitiesNext = formatScheduleStatus(messages, runtime.entityCleanupService().secondsUntilNextSweep());
        sendSuccess(source, messages.format(
                "serverjanitor.command.status.cleanups",
                Map.of(
                        "items_next", itemsNext,
                        "entities_next", entitiesNext)));

        if (config.trashVault().enabled()) {
            sendSuccess(source, messages.format(
                    "serverjanitor.command.status.trash",
                    Map.of(
                            "used", runtime.trashVault().occupiedSlotCount(),
                            "capacity", CleanupTrashVault.SLOT_COUNT)));
        } else {
            sendSuccess(source, messages.format("serverjanitor.command.status.trash.disabled"));
        }

        ConfigSnapshot.VillagerLimitConfig villagerCfg = config.villagerLimit();
        if (villagerCfg.enabled()) {
            sendSuccess(source, messages.format(
                    "serverjanitor.command.status.villager_limit.enabled",
                    Map.of(
                            "mode", villagerCfg.mode().name(),
                            "max", villagerCfg.maxVillagers(),
                            "radius", villagerCfg.radiusBlocks())));
        } else {
            sendSuccess(source, messages.format("serverjanitor.command.status.villager_limit.disabled"));
        }
        return 1;
    }

    private static int executeInspect(CommandSourceStack source, ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();
        MinecraftServer server = runtime.server();
        LagSnapshot snapshot = server != null
                ? runtime.lagMonitorService().scanNow(server)
                : runtime.lagMonitorService().latestSnapshot();

        sendSuccess(source, messages.formatPrefixed(
                "serverjanitor.command.inspect.header",
                Map.of(
                        "mspt", formatDouble(snapshot.mspt()),
                        "items", snapshot.totalItemEntities(),
                        "entities", snapshot.totalNonPlayerEntities())));

        List<ChunkHotspot> hotspots = snapshot.hotspots();
        if (hotspots.isEmpty()) {
            sendSuccess(source, messages.formatPrefixed("serverjanitor.command.inspect.empty"));
            return 1;
        }

        int limit = Math.min(INSPECT_TOP_HOTSPOTS, hotspots.size());
        for (int i = 0; i < limit; i++) {
            ChunkHotspot hotspot = hotspots.get(i);
            sendSuccess(source, messages.format(
                    "serverjanitor.command.inspect.entry",
                    Map.ofEntries(
                            Map.entry("rank", i + 1),
                            Map.entry("dim", hotspot.dimensionId().toString()),
                            Map.entry("cx", hotspot.chunkX()),
                            Map.entry("cz", hotspot.chunkZ()),
                            Map.entry("count", hotspot.totalEntities()),
                            Map.entry("type", hotspot.topEntityTypeId().toString()),
                            Map.entry("type_count", hotspot.topEntityCount()),
                            Map.entry("teleport", runtime.staffAlertService().buildTeleportButton(hotspot)),
                            Map.entry("clean_chunk", runtime.staffAlertService().buildCleanChunkButton(hotspot)))));
        }
        return limit;
    }

    private static int executeCleanItemsAll(CommandSourceStack source, ServerJanitorRuntime runtime) {
        CleanupResult result = runtime.itemCleanupService().cleanAllItems(runtime.server(), false, true);
        sendSuccess(source, runtime.messageService().formatPrefixed(
                "serverjanitor.command.clean.items.all",
                Map.of(
                        "count", result.removedEntities(),
                        "saved", result.trashCapture().savedStacks(),
                        "protected", result.protectedEntities())));
        return result.removedEntities();
    }

    private static int executeCleanItemsDominant(CommandSourceStack source, ServerJanitorRuntime runtime) {
        boolean updateTrash = runtime.config().trashVault().captureEmergencySelective();
        CleanupResult result = runtime.itemCleanupService().cleanDominantItems(runtime.server(), false, updateTrash);
        if (result.removedEntities() > 0) {
            String dominantTypes = result.dominantItemsRemoved().stream()
                    .map(item -> BuiltInRegistries.ITEM.getKey(item).toString())
                    .sorted()
                    .collect(Collectors.joining(", "));
            sendSuccess(source, runtime.messageService().formatPrefixed(
                    "serverjanitor.command.clean.items.dominant",
                    Map.of(
                            "count", result.removedEntities(),
                            "types", dominantTypes,
                            "protected", result.protectedEntities())));
        } else {
            sendSuccess(source, runtime.messageService().formatPrefixed(
                    "serverjanitor.command.clean.items.dominant_none",
                    Map.of(
                            "scanned", result.scannedEntities(),
                            "protected", result.protectedEntities())));
        }
        return result.removedEntities();
    }

    private static int executeCleanEntities(CommandSourceStack source, ServerJanitorRuntime runtime) {
        EntityCleanupResult result = runtime.entityCleanupService().cleanWhitelistedEntities(runtime.server());
        sendSuccess(source, runtime.messageService().formatPrefixed(
                "serverjanitor.command.clean.entities",
                Map.of(
                        "count", result.removedEntities(),
                        "protected", result.protectedEntities(),
                        "chunks", result.affectedChunks())));
        return result.removedEntities();
    }

    private static int executeCleanChunk(
            CommandContext<CommandSourceStack> ctx,
            CommandSourceStack source,
            ServerJanitorRuntime runtime,
            @Nullable ResourceLocation entityTypeId) {
        MessageService messages = runtime.messageService();
        ResourceLocation dimId = ctx.getArgument("dim", ResourceLocation.class);
        int chunkX = IntegerArgumentType.getInteger(ctx, "cx");
        int chunkZ = IntegerArgumentType.getInteger(ctx, "cz");

        MinecraftServer server = runtime.server();
        if (server != null && resolveDimension(server, dimId) == null) {
            source.sendFailure(messages.formatPrefixed(
                    "serverjanitor.command.error.unknown_dimension",
                    Map.of("dim", dimId.toString())));
            return 0;
        }
        if (entityTypeId != null && !BuiltInRegistries.ENTITY_TYPE.containsKey(entityTypeId)) {
            source.sendFailure(messages.formatPrefixed(
                    "serverjanitor.command.clean.chunk.unknown_entity_type",
                    Map.of("type", entityTypeId.toString())));
            return 0;
        }

        EntityCleanupResult result = runtime.entityCleanupService().cleanChunk(
                server,
                dimId,
                chunkX,
                chunkZ,
                entityTypeId);
        sendSuccess(source, messages.formatPrefixed(
                "serverjanitor.command.clean.chunk.completed",
                Map.of(
                        "count", result.removedEntities(),
                        "protected", result.protectedEntities(),
                        "dim", dimId.toString(),
                        "cx", chunkX,
                        "cz", chunkZ,
                        "type", entityTypeId != null ? entityTypeId.toString() : "*")));
        return result.removedEntities();
    }

    private static int executeTrash(CommandSourceStack source, ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(messages.formatPrefixed("serverjanitor.command.error.player_only"));
            return 0;
        }
        if (!runtime.config().trashVault().enabled()) {
            source.sendFailure(messages.formatPrefixed("serverjanitor.command.trash.disabled"));
            return 0;
        }
        if (!runtime.trashVault().openFor(player, messages)) {
            source.sendFailure(messages.formatPrefixed("serverjanitor.error.no_permission"));
            return 0;
        }
        return 1;
    }

    private static int executeProtectAddHeld(CommandSourceStack source, ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(messages.formatPrefixed("serverjanitor.command.error.player_only"));
            return 0;
        }
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) {
            source.sendFailure(messages.formatPrefixed("serverjanitor.command.protect.add.empty_hand"));
            return 0;
        }
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(held.getItem());
        return executeProtectAddRule(source, runtime, itemId.toString());
    }

    private static int executeProtectAddRule(
            CommandSourceStack source,
            ServerJanitorRuntime runtime,
            String rawRule) {
        MessageService messages = runtime.messageService();
        String displayRule = ResourceMatcher.canonicalizeRule(rawRule).orElse(rawRule);
        MutationResult result = JanitorConfig.addProtectedItem(rawRule);
        return switch (result) {
            case ADDED -> {
                runtime.onConfigReloaded(JanitorConfig.snapshot());
                sendSuccess(source, messages.formatPrefixed(
                        "serverjanitor.command.protect.add.success",
                        Map.of("rule", displayRule)));
                yield 1;
            }
            case ALREADY_PRESENT -> {
                sendSuccess(source, messages.formatPrefixed(
                        "serverjanitor.command.protect.add.already_present",
                        Map.of("rule", displayRule)));
                yield 0;
            }
            case INVALID_RULE -> {
                source.sendFailure(messages.formatPrefixed(
                        "serverjanitor.command.protect.invalid_rule",
                        Map.of("rule", rawRule)));
                yield 0;
            }
            case CONFIG_NOT_LOADED -> {
                source.sendFailure(messages.formatPrefixed("serverjanitor.command.protect.config_not_loaded"));
                yield 0;
            }
            case REMOVED, NOT_FOUND -> 0;
        };
    }

    private static int executeProtectRemoveRule(
            CommandSourceStack source,
            ServerJanitorRuntime runtime,
            String rawRule) {
        MessageService messages = runtime.messageService();
        String displayRule = ResourceMatcher.canonicalizeRule(rawRule).orElse(rawRule);
        MutationResult result = JanitorConfig.removeProtectedItem(rawRule);
        return switch (result) {
            case REMOVED -> {
                runtime.onConfigReloaded(JanitorConfig.snapshot());
                sendSuccess(source, messages.formatPrefixed(
                        "serverjanitor.command.protect.remove.success",
                        Map.of("rule", displayRule)));
                yield 1;
            }
            case NOT_FOUND -> {
                source.sendFailure(messages.formatPrefixed(
                        "serverjanitor.command.protect.remove.not_found",
                        Map.of("rule", displayRule)));
                yield 0;
            }
            case INVALID_RULE -> {
                source.sendFailure(messages.formatPrefixed(
                        "serverjanitor.command.protect.invalid_rule",
                        Map.of("rule", rawRule)));
                yield 0;
            }
            case CONFIG_NOT_LOADED -> {
                source.sendFailure(messages.formatPrefixed("serverjanitor.command.protect.config_not_loaded"));
                yield 0;
            }
            case ADDED, ALREADY_PRESENT -> 0;
        };
    }

    private static int executeProtectList(CommandSourceStack source, ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();
        List<String> rules = JanitorConfig.getProtectedItemRules();
        if (rules.isEmpty()) {
            sendSuccess(source, messages.formatPrefixed("serverjanitor.command.protect.list.empty"));
            return 0;
        }
        sendSuccess(source, messages.formatPrefixed(
                "serverjanitor.command.protect.list",
                Map.of(
                        "count", rules.size(),
                        "rules", String.join(", ", rules))));
        return rules.size();
    }

    private static int executeTeleport(
            CommandContext<CommandSourceStack> ctx,
            CommandSourceStack source,
            ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(messages.formatPrefixed("serverjanitor.command.error.player_only"));
            return 0;
        }

        ResourceLocation dimId = ctx.getArgument("dim", ResourceLocation.class);
        ServerLevel targetLevel = resolveDimension(runtime.server(), dimId);
        if (targetLevel == null) {
            source.sendFailure(messages.formatPrefixed(
                    "serverjanitor.command.error.unknown_dimension",
                    Map.of("dim", dimId.toString())));
            return 0;
        }

        double x = DoubleArgumentType.getDouble(ctx, "x");
        double y = DoubleArgumentType.getDouble(ctx, "y");
        double z = DoubleArgumentType.getDouble(ctx, "z");
        double safeY = Mth.clamp(y, targetLevel.getMinBuildHeight(), targetLevel.getMaxBuildHeight() - 1.0);

        player.teleportTo(targetLevel, x, safeY, z, Set.of(), player.getYRot(), player.getXRot());
        boolean acked = runtime.emergencyCoordinator().acknowledge();

        ServerJanitor.LOGGER.info(
                "[ServerJanitor] Staff '{}' teleported to {} ({}, {}, {}) via /janitor tp (ack={}).",
                player.getGameProfile().getName(),
                dimId,
                formatDouble(x),
                formatDouble(safeY),
                formatDouble(z),
                acked);

        if (acked) {
            sendSuccess(source, messages.formatPrefixed(
                    "serverjanitor.command.tp.success_ack",
                    Map.of(
                            "dim", dimId.toString(),
                            "x", formatDouble(x),
                            "y", formatDouble(safeY),
                            "z", formatDouble(z),
                            "seconds", runtime.config().emergency().staffAckGraceSeconds())));
        } else {
            sendSuccess(source, messages.formatPrefixed(
                    "serverjanitor.command.tp.success",
                    Map.of(
                            "dim", dimId.toString(),
                            "x", formatDouble(x),
                            "y", formatDouble(safeY),
                            "z", formatDouble(z))));
        }
        return 1;
    }

    private static int executeAck(CommandSourceStack source, ServerJanitorRuntime runtime) {
        MessageService messages = runtime.messageService();
        if (runtime.emergencyCoordinator().acknowledge()) {
            sendSuccess(source, messages.formatPrefixed(
                    "serverjanitor.command.ack.success",
                    Map.of("seconds", runtime.config().emergency().staffAckGraceSeconds())));
            return 1;
        }
        sendSuccess(source, messages.formatPrefixed("serverjanitor.command.ack.none"));
        return 0;
    }

    private static int executeReload(CommandSourceStack source, ServerJanitorRuntime runtime) {
        JanitorConfig.refreshSnapshot();
        ConfigSnapshot snapshot = JanitorConfig.snapshot();
        runtime.onConfigReloaded(snapshot);
        String activeLanguage = runtime.reload();
        sendSuccess(source, runtime.messageService().formatPrefixed(
                "serverjanitor.command.reload.success",
                Map.of("language", activeLanguage)));
        return 1;
    }

    private static CompletableFuture<Suggestions> suggestProtectAddEntries(
            CommandContext<CommandSourceStack> ctx,
            SuggestionsBuilder builder) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        if (remaining.startsWith("#")) {
            return SharedSuggestionProvider.suggest(
                    BuiltInRegistries.ITEM.getTagNames().map(tag -> "#" + tag.location()),
                    builder);
        }
        return SharedSuggestionProvider.suggestResource(BuiltInRegistries.ITEM.keySet(), builder);
    }

    @Nullable
    private static ServerLevel resolveDimension(@Nullable MinecraftServer server, ResourceLocation dimId) {
        if (server == null) {
            return null;
        }
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, dimId));
    }

    private static Component formatScheduleStatus(MessageService messages, int seconds) {
        if (seconds >= 0) {
            return messages.format("serverjanitor.command.status.value.seconds", Map.of("seconds", seconds));
        }
        return messages.format("serverjanitor.command.status.value.disabled");
    }

    private static void sendSuccess(CommandSourceStack source, Component message) {
        source.sendSuccess(() -> message, false);
    }

    private static String formatDouble(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
