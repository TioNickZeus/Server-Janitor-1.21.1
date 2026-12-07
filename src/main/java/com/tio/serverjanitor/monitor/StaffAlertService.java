package com.tio.serverjanitor.monitor;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.cleanup.ItemCleanupService;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Builds and dispatches OP ({@code level >= 2}) hotspot and emergency escalation alerts with
 * clickable {@code [Teleport]} ({@code RUN_COMMAND}) and {@code [Clean Chunk]} ({@code SUGGEST_COMMAND})
 * components and per-hotspot / global alert cooldowns.
 */
public final class StaffAlertService {
    public static final int REQUIRED_PERMISSION_LEVEL = 2;

    public static final String BUTTON_TELEPORT_KEY = "serverjanitor.alert.button.teleport";
    public static final String BUTTON_TELEPORT_HOVER_KEY = "serverjanitor.alert.button.teleport.hover";
    public static final String BUTTON_CLEAN_CHUNK_KEY = "serverjanitor.alert.button.clean_chunk";
    public static final String BUTTON_CLEAN_CHUNK_HOVER_KEY = "serverjanitor.alert.button.clean_chunk.hover";
    public static final String HOTSPOT_ALERT_KEY = "serverjanitor.alert.hotspot";
    public static final String SELECTIVE_COMPLETED_KEY = "serverjanitor.emergency.selective.completed";
    public static final String ESCALATION_HOTSPOT_KEY = "serverjanitor.emergency.escalation.hotspot";
    public static final String ESCALATION_GENERIC_KEY = "serverjanitor.emergency.escalation.generic";
    public static final String FALLBACK_COMPLETED_KEY = "serverjanitor.emergency.fallback.completed";
    public static final String ANTILOOP_WARNING_KEY = "serverjanitor.emergency.antiloop.warning";

    private record HotspotKey(ResourceLocation dimensionId, int chunkX, int chunkZ) {}

    private final Supplier<ConfigSnapshot> configSupplier;
    private final MessageService messageService;
    @Nullable
    private final Consumer<Component> opAlertSink;
    @Nullable
    private final Consumer<Component> broadcastSink;

    private long monotonicMillis;
    private long globalHotspotCooldownUntilMillis;
    private final Map<HotspotKey, Long> chunkCooldownUntilMillis = new HashMap<>();

    public StaffAlertService(
            Supplier<ConfigSnapshot> configSupplier,
            MessageService messageService) {
        this(configSupplier, messageService, null, null);
    }

    StaffAlertService(
            Supplier<ConfigSnapshot> configSupplier,
            MessageService messageService,
            @Nullable Consumer<Component> opAlertSink,
            @Nullable Consumer<Component> broadcastSink) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.messageService = Objects.requireNonNull(messageService, "messageService");
        this.opAlertSink = opAlertSink;
        this.broadcastSink = broadcastSink;
    }

    public void advanceClock(long deltaMillis) {
        monotonicMillis += TimeSource.clampDelta(deltaMillis, TimeSource.DEFAULT_MAX_TICK_DELTA_MS);
    }

    public void onConfigReloaded(@Nullable ConfigSnapshot snapshot) {
        if (snapshot != null && !snapshot.lagAlerts().enabled()) {
            clearCooldowns();
        }
    }

    public void reset() {
        monotonicMillis = 0L;
        clearCooldowns();
    }

    private void clearCooldowns() {
        globalHotspotCooldownUntilMillis = 0L;
        chunkCooldownUntilMillis.clear();
    }

    public static String formatTeleportCommand(LagMonitorService.ChunkHotspot hotspot) {
        Objects.requireNonNull(hotspot, "hotspot");
        return "/janitor tp "
                + hotspot.dimensionId()
                + " " + hotspot.sampleX()
                + " " + hotspot.sampleY()
                + " " + hotspot.sampleZ();
    }

    public static String formatCleanChunkCommand(LagMonitorService.ChunkHotspot hotspot) {
        Objects.requireNonNull(hotspot, "hotspot");
        return "/janitor clean chunk "
                + hotspot.dimensionId()
                + " " + hotspot.chunkX()
                + " " + hotspot.chunkZ()
                + " " + hotspot.topEntityTypeId();
    }

    public MutableComponent buildTeleportButton(LagMonitorService.ChunkHotspot hotspot) {
        Objects.requireNonNull(hotspot, "hotspot");
        MutableComponent label = messageService.format(BUTTON_TELEPORT_KEY);
        MutableComponent hover = messageService.format(
                BUTTON_TELEPORT_HOVER_KEY,
                Map.of(
                        "dim", hotspot.dimensionId().toString(),
                        "x", hotspot.sampleX(),
                        "y", hotspot.sampleY(),
                        "z", hotspot.sampleZ()));
        return messageService.clickableRunCommand(label, formatTeleportCommand(hotspot), hover);
    }

    public MutableComponent buildCleanChunkButton(LagMonitorService.ChunkHotspot hotspot) {
        Objects.requireNonNull(hotspot, "hotspot");
        MutableComponent label = messageService.format(BUTTON_CLEAN_CHUNK_KEY);
        MutableComponent hover = messageService.format(
                BUTTON_CLEAN_CHUNK_HOVER_KEY,
                Map.of(
                        "type", hotspot.topEntityTypeId().toString(),
                        "cx", hotspot.chunkX(),
                        "cz", hotspot.chunkZ()));
        return messageService.clickableSuggestCommand(label, formatCleanChunkCommand(hotspot), hover);
    }

    public MutableComponent buildHotspotAlert(LagMonitorService.ChunkHotspot hotspot) {
        Objects.requireNonNull(hotspot, "hotspot");
        return messageService.formatPrefixed(
                HOTSPOT_ALERT_KEY,
                Map.of(
                        "dim", hotspot.dimensionId().toString(),
                        "cx", hotspot.chunkX(),
                        "cz", hotspot.chunkZ(),
                        "count", hotspot.totalEntities(),
                        "type", hotspot.topEntityTypeId().toString(),
                        "type_count", hotspot.topEntityCount(),
                        "teleport", buildTeleportButton(hotspot),
                        "clean_chunk", buildCleanChunkButton(hotspot)));
    }

    public MutableComponent buildEmergencyEscalationAlert(
            double mspt,
            int itemCount,
            int fallbackSeconds,
            @Nullable LagMonitorService.ChunkHotspot hotspot) {
        String formattedMspt = formatMspt(mspt);
        if (hotspot == null) {
            return messageService.formatPrefixed(
                    ESCALATION_GENERIC_KEY,
                    Map.of(
                            "mspt", formattedMspt,
                            "items", itemCount,
                            "seconds", fallbackSeconds));
        }
        return messageService.formatPrefixed(
                ESCALATION_HOTSPOT_KEY,
                Map.ofEntries(
                        Map.entry("mspt", formattedMspt),
                        Map.entry("items", itemCount),
                        Map.entry("seconds", fallbackSeconds),
                        Map.entry("dim", hotspot.dimensionId().toString()),
                        Map.entry("cx", hotspot.chunkX()),
                        Map.entry("cz", hotspot.chunkZ()),
                        Map.entry("type", hotspot.topEntityTypeId().toString()),
                        Map.entry("type_count", hotspot.topEntityCount()),
                        Map.entry("teleport", buildTeleportButton(hotspot)),
                        Map.entry("clean_chunk", buildCleanChunkButton(hotspot))));
    }

    public MutableComponent buildSelectiveCleanupNotice(ItemCleanupService.CleanupResult result) {
        Objects.requireNonNull(result, "result");
        return messageService.formatPrefixed(
                SELECTIVE_COMPLETED_KEY,
                Map.of("count", result.removedEntities()));
    }

    public MutableComponent buildFallbackCompletedNotice(EmergencyCoordinator.FallbackResult result) {
        Objects.requireNonNull(result, "result");
        return messageService.formatPrefixed(
                FALLBACK_COMPLETED_KEY,
                Map.of(
                        "items", result.itemCleanup().removedEntities(),
                        "saved", result.itemCleanup().trashCapture().savedStacks(),
                        "entities", result.whitelistedCleanup().removedEntities(),
                        "trimmed", result.chunkCapCleanup().removedEntities()));
    }

    public MutableComponent buildAntiLoopWarning(double mspt, int totalRemoved, int backoffSeconds) {
        return messageService.formatPrefixed(
                ANTILOOP_WARNING_KEY,
                Map.of(
                        "mspt", formatMspt(mspt),
                        "removed", totalRemoved,
                        "seconds", backoffSeconds));
    }

    /**
     * Evaluates hotspot alert thresholds and notifies online OPs if cooldowns allow.
     *
     * @return {@code true} if a hotspot alert was dispatched
     */
    public boolean processHotspots(
            @Nullable MinecraftServer server,
            @Nullable LagMonitorService.LagSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        ConfigSnapshot.LagAlertsConfig cfg = currentConfig().lagAlerts();
        if (!cfg.enabled() || monotonicMillis < globalHotspotCooldownUntilMillis) {
            return false;
        }

        chunkCooldownUntilMillis.entrySet().removeIf(entry -> monotonicMillis >= entry.getValue());

        List<LagMonitorService.ChunkHotspot> candidates =
                snapshot.hotspotsAtOrAbove(cfg.chunkEntityAlertThreshold());
        for (LagMonitorService.ChunkHotspot hotspot : candidates) {
            HotspotKey key = new HotspotKey(hotspot.dimensionId(), hotspot.chunkX(), hotspot.chunkZ());
            long chunkCooldownUntil = chunkCooldownUntilMillis.getOrDefault(key, 0L);
            if (monotonicMillis < chunkCooldownUntil) {
                continue;
            }
            MutableComponent message = buildHotspotAlert(hotspot);
            deliverToOps(server, message, true);
            long cooldownUntil = monotonicMillis + cfg.alertCooldownSeconds() * 1_000L;
            chunkCooldownUntilMillis.put(key, cooldownUntil);
            globalHotspotCooldownUntilMillis = cooldownUntil;
            return true;
        }
        return false;
    }

    public void alertSelectiveCleanup(
            @Nullable MinecraftServer server,
            ItemCleanupService.CleanupResult result) {
        deliverToOps(server, buildSelectiveCleanupNotice(result), false);
    }

    public void alertEmergencyEscalation(
            @Nullable MinecraftServer server,
            double mspt,
            int itemCount,
            int fallbackSeconds,
            @Nullable LagMonitorService.ChunkHotspot hotspot) {
        deliverToOps(
                server,
                buildEmergencyEscalationAlert(mspt, itemCount, fallbackSeconds, hotspot),
                true);
    }

    public void alertFallbackExecuted(
            @Nullable MinecraftServer server,
            EmergencyCoordinator.FallbackResult result) {
        MutableComponent notice = buildFallbackCompletedNotice(result);
        deliverToOps(server, notice, false);
        if (result.totalRemoved() > 0) {
            deliverBroadcast(server, notice, false);
        }
    }

    public void alertAntiLoopBackoff(
            @Nullable MinecraftServer server,
            double mspt,
            int totalRemoved,
            int backoffSeconds) {
        ServerJanitor.LOGGER.warn(
                "[ServerJanitor] Critical MSPT ({}ms) persisted after emergency fallback removed only {} entities/items; entering {}s anti-loop backoff.",
                formatMspt(mspt),
                totalRemoved,
                backoffSeconds);
        deliverToOps(server, buildAntiLoopWarning(mspt, totalRemoved, backoffSeconds), true);
    }

    public static boolean hasOnlineOps(@Nullable MinecraftServer server) {
        if (server == null) {
            return false;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.hasPermissions(REQUIRED_PERMISSION_LEVEL)) {
                return true;
            }
        }
        return false;
    }

    private void deliverToOps(@Nullable MinecraftServer server, Component message, boolean playAlertSound) {
        messageService.sendToOps(server, message, REQUIRED_PERMISSION_LEVEL, playAlertSound);
        if (opAlertSink != null) {
            opAlertSink.accept(message);
        }
    }

    private void deliverBroadcast(@Nullable MinecraftServer server, Component message, boolean playWarningSound) {
        messageService.broadcast(server, message, playWarningSound);
        if (broadcastSink != null) {
            broadcastSink.accept(message);
        }
    }

    private static String formatMspt(double mspt) {
        return String.format(Locale.ROOT, "%.1f", mspt);
    }

    private ConfigSnapshot currentConfig() {
        ConfigSnapshot snapshot = configSupplier.get();
        return snapshot != null ? snapshot : ConfigSnapshot.DEFAULTS;
    }
}
