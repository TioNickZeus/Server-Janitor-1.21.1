package com.tio.serverjanitor.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.tio.serverjanitor.cleanup.CleanupTrashVault;
import com.tio.serverjanitor.cleanup.EntityCleanupService.EntityCleanupResult;
import com.tio.serverjanitor.cleanup.ItemCleanupService.CleanupResult;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.monitor.EmergencyCoordinator.EmergencyActions;
import com.tio.serverjanitor.monitor.EmergencyCoordinator.EmergencyState;
import com.tio.serverjanitor.monitor.EmergencyCoordinator.FallbackResult;
import com.tio.serverjanitor.monitor.LagMonitorService.LagSnapshot;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Items;

final class EmergencyCoordinatorTest {

    private static final class RecordingActions implements EmergencyActions {
        double currentMspt = 20.0;
        LagSnapshot nextScan = LagSnapshot.EMPTY;
        CleanupResult dominantResult = CleanupResult.EMPTY;
        CleanupResult fallbackItemsResult = CleanupResult.EMPTY;
        EntityCleanupResult whitelistedResult = EntityCleanupResult.EMPTY;
        EntityCleanupResult chunkCapResult = EntityCleanupResult.EMPTY;

        final List<String> calls = new ArrayList<>();
        int lastEscalationFallbackSeconds;
        int lastBackoffSeconds;

        @Override
        public double readCurrentMspt(MinecraftServer server) {
            return currentMspt;
        }

        @Override
        public LagSnapshot scanNow(MinecraftServer server) {
            calls.add("scanNow");
            return nextScan;
        }

        @Override
        public CleanupResult cleanDominantItems(MinecraftServer server) {
            calls.add("cleanDominantItems");
            return dominantResult;
        }

        @Override
        public CleanupResult cleanAllFallbackItems(MinecraftServer server) {
            calls.add("cleanAllFallbackItems");
            return fallbackItemsResult;
        }

        @Override
        public EntityCleanupResult cleanWhitelistedEntities(MinecraftServer server) {
            calls.add("cleanWhitelistedEntities");
            return whitelistedResult;
        }

        @Override
        public EntityCleanupResult applyChunkCap(MinecraftServer server) {
            calls.add("applyChunkCap");
            return chunkCapResult;
        }

        @Override
        public void alertSelectiveCleanup(MinecraftServer server, CleanupResult result) {
            calls.add("alertSelectiveCleanup");
        }

        @Override
        public void alertEscalation(
                MinecraftServer server,
                double mspt,
                int itemCount,
                int fallbackSeconds,
                LagMonitorService.ChunkHotspot hotspot) {
            calls.add("alertEscalation");
            lastEscalationFallbackSeconds = fallbackSeconds;
        }

        @Override
        public void alertFallbackExecuted(MinecraftServer server, FallbackResult result) {
            calls.add("alertFallbackExecuted");
        }

        @Override
        public void alertAntiLoopBackoff(
                MinecraftServer server,
                double mspt,
                int totalRemoved,
                int backoffSeconds) {
            calls.add("alertAntiLoopBackoff");
            lastBackoffSeconds = backoffSeconds;
        }
    }

    @Test
    void sustainedMsptResetsOnDipAndClampsSingleplayerPauseDelta() {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithEmergency(true, true));
        RecordingActions actions = new RecordingActions();
        EmergencyCoordinator coordinator = new EmergencyCoordinator(configRef::get, actions);

        // 5 seconds of high MSPT (< 6s sustainedSeconds)
        actions.currentMspt = 55.0;
        for (int i = 0; i < 5; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.NORMAL, coordinator.state());
        assertEquals(5_000L, coordinator.sustainedHighMsptMillis());

        // Single dip below threshold resets sustained window
        actions.currentMspt = 40.0;
        coordinator.tick(null, 1_000L, null);
        assertEquals(0L, coordinator.sustainedHighMsptMillis());

        // 10-minute Singleplayer pause clamped to 1,000ms -> does NOT jump to 6,000ms
        actions.currentMspt = 60.0;
        coordinator.tick(null, 600_000L, null);
        assertEquals(EmergencyState.NORMAL, coordinator.state());
        assertEquals(1_000L, coordinator.sustainedHighMsptMillis());
        assertTrue(actions.calls.isEmpty());
    }

    @Test
    void triggersSelectiveDominantItemCleanupOnItemOverloadOrSustainedMspt() {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithEmergency(true, true));
        RecordingActions actions = new RecordingActions();
        EmergencyCoordinator coordinator = new EmergencyCoordinator(configRef::get, actions);

        actions.dominantResult = new CleanupResult(
                520,
                400,
                0,
                0,
                0,
                CleanupTrashVault.CaptureResult.EMPTY,
                Set.of(Items.COBBLESTONE));

        // Scenario 1: > 500 items even with normal 20ms MSPT
        LagSnapshot itemOverloadScan = new LagSnapshot(5_000L, 20.0, 520, 520, List.of());
        coordinator.tick(null, 50L, itemOverloadScan);
        assertEquals(EmergencyState.COOLDOWN, coordinator.state());
        assertEquals(45, coordinator.cooldownRemainingSeconds());
        assertEquals(List.of("cleanDominantItems", "alertSelectiveCleanup"), actions.calls);

        // Drain 45s cooldown back to NORMAL
        for (int i = 0; i < 45; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.NORMAL, coordinator.state());

        // Scenario 2: sustained 6s MSPT with >= 100 items
        actions.calls.clear();
        actions.currentMspt = 58.0;
        actions.nextScan = new LagSnapshot(60_000L, 58.0, 120, 180, List.of());
        for (int i = 0; i < 6; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.COOLDOWN, coordinator.state());
        assertEquals(List.of("scanNow", "cleanDominantItems", "alertSelectiveCleanup"), actions.calls);
    }

    @Test
    void diverseItemOverloadWithoutDominantTypeEscalatesAndRunsStrategyBAfter60s() {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithEmergency(true, true));
        RecordingActions actions = new RecordingActions();
        EmergencyCoordinator coordinator = new EmergencyCoordinator(configRef::get, actions);

        // No dominant item exists (empty removal)
        actions.dominantResult = new CleanupResult(
                600, 0, 0, 0, 0, CleanupTrashVault.CaptureResult.EMPTY, Set.of());
        actions.fallbackItemsResult = new CleanupResult(
                600, 600, 0, 0, 0,
                new CleanupTrashVault.CaptureResult(54, 600, 0, 546, 54),
                Set.of());
        actions.whitelistedResult = new EntityCleanupResult(20, 12, 0, 2);
        actions.chunkCapResult = new EntityCleanupResult(150, 90, 0, 1);

        LagSnapshot diverseOverload = new LagSnapshot(5_000L, 55.0, 600, 620, List.of());
        actions.currentMspt = 55.0;
        actions.nextScan = diverseOverload;
        coordinator.tick(null, 1_000L, diverseOverload);

        assertEquals(EmergencyState.PENDING_FALLBACK, coordinator.state());
        assertEquals(60, coordinator.fallbackRemainingSeconds());
        assertEquals(60, actions.lastEscalationFallbackSeconds);
        assertEquals(List.of("cleanDominantItems", "alertEscalation"), actions.calls);

        // 59 seconds later: still pending
        for (int i = 0; i < 59; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.PENDING_FALLBACK, coordinator.state());
        assertEquals(1, coordinator.fallbackRemainingSeconds());

        // 60th second: runs Strategy B in order (items -> whitelisted entities -> chunk cap), recovers MSPT -> COOLDOWN
        actions.calls.clear();
        actions.currentMspt = 22.0; // after cleanup, MSPT drops when postMspt is read? Set 55 before, or test recovery check:
        // Keep finalScan critical so Strategy B runs, and verify order + vault capture
        actions.currentMspt = 55.0;
        coordinator.tick(null, 1_000L, null);
        assertEquals(
                List.of("scanNow", "cleanAllFallbackItems", "cleanWhitelistedEntities", "applyChunkCap", "alertFallbackExecuted"),
                actions.calls);
        assertEquals(EmergencyState.COOLDOWN, coordinator.state());
        assertEquals(702, coordinator.lastFallbackResult().totalRemoved());
        assertEquals(54, coordinator.lastFallbackResult().itemCleanup().trashCapture().savedStacks());
    }

    @Test
    void sustainedMsptBelowMinItemsSkipsSelectiveCleanupAndHonorsStaffAckAndRecovery() {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithEmergency(true, false));
        RecordingActions actions = new RecordingActions();
        EmergencyCoordinator coordinator = new EmergencyCoordinator(configRef::get, actions);

        assertFalse(coordinator.acknowledge());

        actions.currentMspt = 65.0;
        actions.nextScan = new LagSnapshot(10_000L, 65.0, 20, 250, List.of()); // 20 < 100 minItemsForMsptTrigger
        for (int i = 0; i < 6; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.PENDING_FALLBACK, coordinator.state());
        assertFalse(actions.calls.contains("cleanDominantItems"));
        assertTrue(actions.calls.contains("alertEscalation"));

        // OP clicks [Teleport] or runs /janitor ack -> extends grace to 120s
        assertTrue(coordinator.acknowledge());
        assertEquals(EmergencyState.STAFF_ACKNOWLEDGED, coordinator.state());
        assertEquals(120, coordinator.fallbackRemainingSeconds());

        // Advance 60s -> still protected by 120s grace window
        for (int i = 0; i < 60; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.STAFF_ACKNOWLEDGED, coordinator.state());
        assertEquals(60, coordinator.fallbackRemainingSeconds());

        // Server recovers before grace ends -> cancels back to NORMAL without running Strategy B
        actions.currentMspt = 18.0;
        LagSnapshot recoveredScan = new LagSnapshot(75_000L, 18.0, 15, 40, List.of());
        coordinator.tick(null, 1_000L, recoveredScan);
        assertEquals(EmergencyState.NORMAL, coordinator.state());
        assertFalse(actions.calls.contains("cleanAllFallbackItems"));

        // Re-escalate and let grace expire with chunkCap disabled -> skips applyChunkCap
        actions.calls.clear();
        actions.currentMspt = 70.0;
        actions.nextScan = new LagSnapshot(90_000L, 70.0, 10, 200, List.of());
        actions.whitelistedResult = new EntityCleanupResult(20, 10, 0, 1);
        for (int i = 0; i < 6; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertTrue(coordinator.acknowledge());
        for (int i = 0; i < 120; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertFalse(actions.calls.contains("applyChunkCap"));
        assertTrue(actions.calls.contains("cleanWhitelistedEntities"));
        assertEquals(EmergencyState.COOLDOWN, coordinator.state());
    }

    @Test
    void antiLoopBackoffScalesExponentiallyAndResetsOnRecovery() {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithEmergency(true, true));
        RecordingActions actions = new RecordingActions();
        EmergencyCoordinator coordinator = new EmergencyCoordinator(configRef::get, actions);

        actions.currentMspt = 80.0;
        actions.nextScan = new LagSnapshot(1_000L, 80.0, 0, 10, List.of());
        actions.fallbackItemsResult = CleanupResult.EMPTY;
        actions.whitelistedResult = EntityCleanupResult.EMPTY;
        actions.chunkCapResult = EntityCleanupResult.EMPTY;

        // Cycle 1: 6s sustained -> 60s fallback removes 0 -> ANTI_LOOP_BACKOFF 90s (45 * 2)
        for (int i = 0; i < 6; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        for (int i = 0; i < 60; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.ANTI_LOOP_BACKOFF, coordinator.state());
        assertEquals(1, coordinator.antiLoopStreak());
        assertEquals(90, coordinator.cooldownRemainingSeconds());
        assertEquals(90, actions.lastBackoffSeconds);

        // Drain 90s backoff -> NORMAL
        for (int i = 0; i < 90; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.NORMAL, coordinator.state());

        // Cycle 2: 6s sustained -> 60s fallback removes 0 -> ANTI_LOOP_BACKOFF 180s (45 * 4)
        for (int i = 0; i < 6; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        for (int i = 0; i < 60; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertEquals(EmergencyState.ANTI_LOOP_BACKOFF, coordinator.state());
        assertEquals(2, coordinator.antiLoopStreak());
        assertEquals(180, coordinator.cooldownRemainingSeconds());
        assertEquals(180, actions.lastBackoffSeconds);

        // Cap check at high streak
        assertEquals(360, EmergencyCoordinator.computeBackoffSeconds(45, 3));
        assertEquals(1800, EmergencyCoordinator.computeBackoffSeconds(60, 10));

        // Drain backoff, then drop MSPT below threshold -> antiLoopStreak resets to 0
        for (int i = 0; i < 180; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        actions.currentMspt = 20.0;
        coordinator.tick(null, 1_000L, null);
        assertEquals(0, coordinator.antiLoopStreak());

        // Disabling via reload resets active escalation cleanly
        actions.currentMspt = 80.0;
        for (int i = 0; i < 6; i++) {
            coordinator.tick(null, 1_000L, null);
        }
        assertTrue(coordinator.isEscalationActive());
        ConfigSnapshot disabled = snapshotWithEmergency(false, true);
        configRef.set(disabled);
        coordinator.onConfigReloaded(disabled);
        assertEquals(EmergencyState.NORMAL, coordinator.state());
        assertFalse(coordinator.isEscalationActive());
    }

    private static ConfigSnapshot snapshotWithEmergency(boolean emergencyEnabled, boolean chunkCapEnabled) {
        return ConfigSnapshot.fromRaw(
                "en_us",
                List.of(),
                BroadcastChannel.CHAT,
                true,
                true,
                300,
                ConfigSnapshot.DEFAULT_WARNING_SECONDS,
                15,
                ConfigSnapshot.DEFAULT_PROTECTED_ITEMS,
                true,
                true,
                true,
                true,
                false,
                ConfigSnapshot.DEFAULT_TRASH_IGNORED_ITEMS,
                true,
                600,
                true,
                ConfigSnapshot.DEFAULT_NEVER_REMOVE_ENTITIES,
                ConfigSnapshot.DEFAULT_WHITELISTED_ENTITIES,
                emergencyEnabled,
                50.0,
                6,
                500,
                100,
                45,
                50,
                20,
                60,
                120,
                chunkCapEnabled,
                100,
                30,
                true,
                5,
                80,
                60,
                false,
                VillagerLimitMode.RADIUS,
                20,
                32,
                true,
                true);
    }
}
