package com.tio.serverjanitor.monitor;

import java.util.Objects;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.cleanup.EntityCleanupService;
import com.tio.serverjanitor.cleanup.ItemCleanupService;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.server.MinecraftServer;

/**
 * Coordinates emergency lag response:
 * <ol>
 *     <li>Detects sustained critical MSPT or ground {@code ItemEntity} overload.</li>
 *     <li>Attempts selective dominant item cleanup first so normal varied drops are preserved.</li>
 *     <li>Escalates to OP ({@code level >= 2}) alerts with a 60s fallback window and {@code staffAck} extension.</li>
 *     <li>Executes Strategy B fallback (items to Trash Vault -> whitelisted entities -> chunk cap) and
 *         applies exponential anti-loop backoff if critical lag persists with negligible removals.</li>
 * </ol>
 */
public final class EmergencyCoordinator {
    public static final int NEGLIGIBLE_REMOVAL_THRESHOLD = 5;
    public static final int MAX_ANTI_LOOP_BACKOFF_SECONDS = 1800;

    public enum EmergencyState {
        NORMAL,
        PENDING_FALLBACK,
        STAFF_ACKNOWLEDGED,
        COOLDOWN,
        ANTI_LOOP_BACKOFF
    }

    private enum EscalationReason {
        NONE,
        SUSTAINED_MSPT,
        ITEM_OVERLOAD
    }

    /**
     * Summary of a Strategy B fallback pass.
     */
    public record FallbackResult(
            ItemCleanupService.CleanupResult itemCleanup,
            EntityCleanupService.EntityCleanupResult whitelistedCleanup,
            EntityCleanupService.EntityCleanupResult chunkCapCleanup) {
        public static final FallbackResult EMPTY = new FallbackResult(
                ItemCleanupService.CleanupResult.EMPTY,
                EntityCleanupService.EntityCleanupResult.EMPTY,
                EntityCleanupService.EntityCleanupResult.EMPTY);

        public int totalRemoved() {
            return itemCleanup.removedEntities()
                    + whitelistedCleanup.removedEntities()
                    + chunkCapCleanup.removedEntities();
        }
    }

    /**
     * Action boundary allowing deterministic JUnit 5 state-machine testing without a live server.
     */
    public interface EmergencyActions {
        double readCurrentMspt(@Nullable MinecraftServer server);

        LagMonitorService.LagSnapshot scanNow(@Nullable MinecraftServer server);

        ItemCleanupService.CleanupResult cleanDominantItems(@Nullable MinecraftServer server);

        ItemCleanupService.CleanupResult cleanAllFallbackItems(@Nullable MinecraftServer server);

        EntityCleanupService.EntityCleanupResult cleanWhitelistedEntities(@Nullable MinecraftServer server);

        EntityCleanupService.EntityCleanupResult applyChunkCap(@Nullable MinecraftServer server);

        void alertSelectiveCleanup(@Nullable MinecraftServer server, ItemCleanupService.CleanupResult result);

        void alertEscalation(
                @Nullable MinecraftServer server,
                double mspt,
                int itemCount,
                int fallbackSeconds,
                @Nullable LagMonitorService.ChunkHotspot hotspot);

        void alertFallbackExecuted(@Nullable MinecraftServer server, FallbackResult result);

        void alertAntiLoopBackoff(
                @Nullable MinecraftServer server,
                double mspt,
                int totalRemoved,
                int backoffSeconds);
    }

    private static final class DefaultEmergencyActions implements EmergencyActions {
        private final ItemCleanupService itemCleanupService;
        private final EntityCleanupService entityCleanupService;
        private final LagMonitorService lagMonitorService;
        private final StaffAlertService staffAlertService;

        private DefaultEmergencyActions(
                ItemCleanupService itemCleanupService,
                EntityCleanupService entityCleanupService,
                LagMonitorService lagMonitorService,
                StaffAlertService staffAlertService) {
            this.itemCleanupService = Objects.requireNonNull(itemCleanupService, "itemCleanupService");
            this.entityCleanupService = Objects.requireNonNull(entityCleanupService, "entityCleanupService");
            this.lagMonitorService = Objects.requireNonNull(lagMonitorService, "lagMonitorService");
            this.staffAlertService = Objects.requireNonNull(staffAlertService, "staffAlertService");
        }

        @Override
        public double readCurrentMspt(@Nullable MinecraftServer server) {
            return LagMonitorService.readServerMspt(server);
        }

        @Override
        public LagMonitorService.LagSnapshot scanNow(@Nullable MinecraftServer server) {
            return lagMonitorService.scanNow(server);
        }

        @Override
        public ItemCleanupService.CleanupResult cleanDominantItems(@Nullable MinecraftServer server) {
            return itemCleanupService.cleanEmergencyDominantItems(server);
        }

        @Override
        public ItemCleanupService.CleanupResult cleanAllFallbackItems(@Nullable MinecraftServer server) {
            return itemCleanupService.cleanAllItems(server, false, true);
        }

        @Override
        public EntityCleanupService.EntityCleanupResult cleanWhitelistedEntities(@Nullable MinecraftServer server) {
            return entityCleanupService.cleanWhitelistedEntities(server);
        }

        @Override
        public EntityCleanupService.EntityCleanupResult applyChunkCap(@Nullable MinecraftServer server) {
            return entityCleanupService.applyStrategyBChunkCap(server);
        }

        @Override
        public void alertSelectiveCleanup(@Nullable MinecraftServer server, ItemCleanupService.CleanupResult result) {
            staffAlertService.alertSelectiveCleanup(server, result);
        }

        @Override
        public void alertEscalation(
                @Nullable MinecraftServer server,
                double mspt,
                int itemCount,
                int fallbackSeconds,
                @Nullable LagMonitorService.ChunkHotspot hotspot) {
            staffAlertService.alertEmergencyEscalation(server, mspt, itemCount, fallbackSeconds, hotspot);
        }

        @Override
        public void alertFallbackExecuted(@Nullable MinecraftServer server, FallbackResult result) {
            staffAlertService.alertFallbackExecuted(server, result);
        }

        @Override
        public void alertAntiLoopBackoff(
                @Nullable MinecraftServer server,
                double mspt,
                int totalRemoved,
                int backoffSeconds) {
            staffAlertService.alertAntiLoopBackoff(server, mspt, totalRemoved, backoffSeconds);
        }
    }

    private final Supplier<ConfigSnapshot> configSupplier;
    private final EmergencyActions actions;

    private EmergencyState state = EmergencyState.NORMAL;
    private EscalationReason escalationReason = EscalationReason.NONE;
    private long sustainedHighMsptMillis;
    private long fallbackRemainingMillis;
    private long cooldownRemainingMillis;
    private int antiLoopStreak;
    private int lastKnownItemCount;
    private FallbackResult lastFallbackResult = FallbackResult.EMPTY;

    public EmergencyCoordinator(
            Supplier<ConfigSnapshot> configSupplier,
            ItemCleanupService itemCleanupService,
            EntityCleanupService entityCleanupService,
            LagMonitorService lagMonitorService,
            StaffAlertService staffAlertService) {
        this(
                configSupplier,
                new DefaultEmergencyActions(
                        itemCleanupService,
                        entityCleanupService,
                        lagMonitorService,
                        staffAlertService));
    }

    public EmergencyCoordinator(
            Supplier<ConfigSnapshot> configSupplier,
            EmergencyActions actions) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.actions = Objects.requireNonNull(actions, "actions");
    }

    /**
     * Advances the emergency state machine using a clamped monotonic delta and optional fresh scan.
     */
    public void tick(
            @Nullable MinecraftServer server,
            long deltaMillis,
            @Nullable LagMonitorService.LagSnapshot freshScan) {
        ConfigSnapshot.EmergencyConfig cfg = currentConfig().emergency();
        if (!cfg.enabled()) {
            if (hasActiveState()) {
                reset();
            }
            return;
        }

        long safeDelta = TimeSource.clampDelta(deltaMillis, TimeSource.DEFAULT_MAX_TICK_DELTA_MS);
        double currentMspt = actions.readCurrentMspt(server);
        if (freshScan != null) {
            lastKnownItemCount = freshScan.totalItemEntities();
        }

        switch (state) {
            case COOLDOWN, ANTI_LOOP_BACKOFF -> tickCooldown(safeDelta);
            case PENDING_FALLBACK, STAFF_ACKNOWLEDGED -> tickEscalation(server, safeDelta, currentMspt, freshScan, cfg);
            case NORMAL -> tickNormal(server, safeDelta, currentMspt, freshScan, cfg);
        }
    }

    private void tickCooldown(long safeDelta) {
        cooldownRemainingMillis = Math.max(0L, cooldownRemainingMillis - safeDelta);
        if (cooldownRemainingMillis == 0L) {
            state = EmergencyState.NORMAL;
            sustainedHighMsptMillis = 0L;
            escalationReason = EscalationReason.NONE;
        }
    }

    private void tickEscalation(
            @Nullable MinecraftServer server,
            long safeDelta,
            double currentMspt,
            @Nullable LagMonitorService.LagSnapshot freshScan,
            ConfigSnapshot.EmergencyConfig cfg) {
        if (freshScan != null
                && freshScan.mspt() < cfg.msptThreshold()
                && freshScan.totalItemEntities() <= cfg.itemEntityThreshold()) {
            cancelEscalationOnRecovery();
            return;
        }

        fallbackRemainingMillis = Math.max(0L, fallbackRemainingMillis - safeDelta);
        if (fallbackRemainingMillis > 0L) {
            return;
        }

        LagMonitorService.LagSnapshot finalScan = freshScan != null ? freshScan : actions.scanNow(server);
        double effectiveMspt = Math.max(currentMspt, finalScan.mspt());
        lastKnownItemCount = finalScan.totalItemEntities();
        if (effectiveMspt < cfg.msptThreshold()
                && finalScan.totalItemEntities() <= cfg.itemEntityThreshold()) {
            cancelEscalationOnRecovery();
            return;
        }

        executeStrategyBFallback(server, cfg);
    }

    private void executeStrategyBFallback(
            @Nullable MinecraftServer server,
            ConfigSnapshot.EmergencyConfig cfg) {
        ItemCleanupService.CleanupResult itemResult = actions.cleanAllFallbackItems(server);
        EntityCleanupService.EntityCleanupResult entityResult = actions.cleanWhitelistedEntities(server);
        EntityCleanupService.EntityCleanupResult capResult = cfg.emergencyChunkCapEnabled()
                ? actions.applyChunkCap(server)
                : EntityCleanupService.EntityCleanupResult.EMPTY;

        FallbackResult fallbackResult = new FallbackResult(itemResult, entityResult, capResult);
        this.lastFallbackResult = fallbackResult;
        actions.alertFallbackExecuted(server, fallbackResult);

        double postMspt = actions.readCurrentMspt(server);
        boolean negligible = fallbackResult.totalRemoved() < NEGLIGIBLE_REMOVAL_THRESHOLD;
        boolean unresolvedCondition = postMspt >= cfg.msptThreshold()
                || escalationReason == EscalationReason.ITEM_OVERLOAD;

        if (negligible && unresolvedCondition) {
            antiLoopStreak = Math.min(antiLoopStreak + 1, 6);
            int backoffSeconds = computeBackoffSeconds(cfg.cooldownSeconds(), antiLoopStreak);
            state = EmergencyState.ANTI_LOOP_BACKOFF;
            cooldownRemainingMillis = backoffSeconds * 1_000L;
            actions.alertAntiLoopBackoff(server, postMspt, fallbackResult.totalRemoved(), backoffSeconds);
        } else {
            antiLoopStreak = 0;
            state = EmergencyState.COOLDOWN;
            cooldownRemainingMillis = cfg.cooldownSeconds() * 1_000L;
        }
        sustainedHighMsptMillis = 0L;
        escalationReason = EscalationReason.NONE;
    }

    private void tickNormal(
            @Nullable MinecraftServer server,
            long safeDelta,
            double currentMspt,
            @Nullable LagMonitorService.LagSnapshot freshScan,
            ConfigSnapshot.EmergencyConfig cfg) {
        if (currentMspt >= cfg.msptThreshold()) {
            sustainedHighMsptMillis += safeDelta;
        } else {
            sustainedHighMsptMillis = 0L;
            if (lastKnownItemCount <= cfg.itemEntityThreshold()) {
                antiLoopStreak = 0;
            }
        }

        boolean msptSustained = sustainedHighMsptMillis >= cfg.sustainedSeconds() * 1_000L;
        boolean itemOverload = freshScan != null && freshScan.totalItemEntities() > cfg.itemEntityThreshold();
        if (!msptSustained && !itemOverload) {
            return;
        }

        LagMonitorService.LagSnapshot scan = freshScan != null ? freshScan : actions.scanNow(server);
        lastKnownItemCount = scan.totalItemEntities();

        boolean trySelective = scan.totalItemEntities() > cfg.itemEntityThreshold()
                || (msptSustained && scan.totalItemEntities() >= cfg.minItemsForMsptTrigger());
        if (trySelective) {
            ItemCleanupService.CleanupResult selective = actions.cleanDominantItems(server);
            if (selective.removedEntities() > 0) {
                actions.alertSelectiveCleanup(server, selective);
                state = EmergencyState.COOLDOWN;
                cooldownRemainingMillis = cfg.cooldownSeconds() * 1_000L;
                sustainedHighMsptMillis = 0L;
                antiLoopStreak = 0;
                return;
            }
        }

        state = EmergencyState.PENDING_FALLBACK;
        escalationReason = msptSustained ? EscalationReason.SUSTAINED_MSPT : EscalationReason.ITEM_OVERLOAD;
        fallbackRemainingMillis = cfg.fallbackDelaySeconds() * 1_000L;
        sustainedHighMsptMillis = 0L;
        actions.alertEscalation(
                server,
                Math.max(currentMspt, scan.mspt()),
                scan.totalItemEntities(),
                cfg.fallbackDelaySeconds(),
                scan.topHotspot().orElse(null));
    }

    private void cancelEscalationOnRecovery() {
        state = EmergencyState.NORMAL;
        fallbackRemainingMillis = 0L;
        sustainedHighMsptMillis = 0L;
        escalationReason = EscalationReason.NONE;
        antiLoopStreak = 0;
    }

    /**
     * Grants {@code staffAckGraceSeconds} extension when an OP clicks {@code [Teleport]} or runs {@code /janitor ack}.
     *
     * @return {@code true} if an active escalation was acknowledged
     */
    public boolean acknowledge() {
        if (state == EmergencyState.PENDING_FALLBACK || state == EmergencyState.STAFF_ACKNOWLEDGED) {
            state = EmergencyState.STAFF_ACKNOWLEDGED;
            fallbackRemainingMillis = currentConfig().emergency().staffAckGraceSeconds() * 1_000L;
            return true;
        }
        return false;
    }

    public static int computeBackoffSeconds(int baseCooldownSeconds, int streak) {
        long safeBase = Math.max(1, baseCooldownSeconds);
        long shift = Math.max(1, Math.min(streak, 5));
        return (int) Math.min(MAX_ANTI_LOOP_BACKOFF_SECONDS, safeBase * (1L << shift));
    }

    public void onConfigReloaded(@Nullable ConfigSnapshot snapshot) {
        if (snapshot != null && !snapshot.emergency().enabled()) {
            reset();
        }
    }

    public void reset() {
        state = EmergencyState.NORMAL;
        escalationReason = EscalationReason.NONE;
        sustainedHighMsptMillis = 0L;
        fallbackRemainingMillis = 0L;
        cooldownRemainingMillis = 0L;
        antiLoopStreak = 0;
        lastKnownItemCount = 0;
        lastFallbackResult = FallbackResult.EMPTY;
    }

    private boolean hasActiveState() {
        return state != EmergencyState.NORMAL
                || escalationReason != EscalationReason.NONE
                || sustainedHighMsptMillis != 0L
                || fallbackRemainingMillis != 0L
                || cooldownRemainingMillis != 0L
                || antiLoopStreak != 0
                || lastKnownItemCount != 0;
    }

    public EmergencyState state() {
        return state;
    }

    public long sustainedHighMsptMillis() {
        return sustainedHighMsptMillis;
    }

    public int fallbackRemainingSeconds() {
        return toCeilSeconds(fallbackRemainingMillis);
    }

    public int cooldownRemainingSeconds() {
        return toCeilSeconds(cooldownRemainingMillis);
    }

    public int antiLoopStreak() {
        return antiLoopStreak;
    }

    public boolean isEscalationActive() {
        return state == EmergencyState.PENDING_FALLBACK || state == EmergencyState.STAFF_ACKNOWLEDGED;
    }

    public FallbackResult lastFallbackResult() {
        return lastFallbackResult;
    }

    private static int toCeilSeconds(long millis) {
        if (millis <= 0L) {
            return 0;
        }
        return (int) ((millis + 999L) / 1_000L);
    }

    private ConfigSnapshot currentConfig() {
        ConfigSnapshot snapshot = configSupplier.get();
        return snapshot != null ? snapshot : ConfigSnapshot.DEFAULTS;
    }
}
