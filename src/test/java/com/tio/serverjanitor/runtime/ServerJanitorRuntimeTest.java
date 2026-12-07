package com.tio.serverjanitor.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.monitor.EmergencyCoordinator.EmergencyState;
import com.tio.serverjanitor.monitor.LagMonitorService.LagSnapshot;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

final class ServerJanitorRuntimeTest {

    @Test
    void ticksWithClampedDeltaReloadsLanguageAndClosesCleanly(@TempDir Path tempDir) {
        AtomicLong clock = new AtomicLong(10_000L);
        AtomicReference<ConfigSnapshot> snapshotRef = new AtomicReference<>(ConfigSnapshot.DEFAULTS);
        LangRepository repo = new LangRepository(tempDir.resolve("world1"));

        ServerJanitorRuntime runtime = new ServerJanitorRuntime(null, snapshotRef::get, clock::get, repo);
        assertEquals("en_us", runtime.langRepository().activeLanguage());
        assertFalse(runtime.isClosed());

        // Normal 50 ms tick
        clock.addAndGet(50L);
        runtime.onServerTick();
        assertEquals(1L, runtime.tickCount());
        assertEquals(50L, runtime.elapsedMonotonicMillis());

        // Simulated 10-minute Singleplayer pause -> clamped to DEFAULT_MAX_TICK_DELTA_MS (1,000 ms)
        clock.addAndGet(600_000L);
        runtime.onServerTick();
        assertEquals(2L, runtime.tickCount());
        assertEquals(50L + TimeSource.DEFAULT_MAX_TICK_DELTA_MS, runtime.elapsedMonotonicMillis());

        // Config reload switching language to pt_br
        ConfigSnapshot ptSnapshot = snapshotWithLanguage("pt_br");
        snapshotRef.set(ptSnapshot);
        runtime.onConfigReloaded(ptSnapshot);
        assertEquals("pt_br", runtime.langRepository().activeLanguage());
        assertTrue(runtime.messageService().format("serverjanitor.error.no_permission").getString().contains("permissão"));

        // Trash vault and item cleanup service are wired per runtime
        runtime.trashVault().replaceContents(
                List.of(new ItemStack(Items.DIAMOND, 4)),
                runtime.config().trashVault());
        assertFalse(runtime.trashVault().isEmpty());
        assertTrue(runtime.itemCleanupService().isScheduledCleanupEnabled());
        assertTrue(runtime.itemCleanupService().secondsUntilNextSweep() < 300);
        assertTrue(runtime.entityCleanupService().isScheduledCleanupEnabled());
        assertTrue(runtime.entityCleanupService().secondsUntilNextSweep() < 600);
        assertEquals(EmergencyState.NORMAL, runtime.emergencyCoordinator().state());

        UUID travelingVillager = UUID.randomUUID();
        runtime.villagerLimitService().markTravelingAcrossDimensions(travelingVillager);

        // Advance 4 more seconds so the 5-second LagMonitorService scan interval completes
        for (int i = 0; i < 4; i++) {
            clock.addAndGet(1_000L);
            runtime.onServerTick();
        }
        assertEquals(5_050L, runtime.lagMonitorService().latestSnapshot().capturedAtMillis());
        assertTrue(runtime.villagerLimitService().consumeTravelingExemption(travelingVillager));
        runtime.villagerLimitService().markTravelingAcrossDimensions(travelingVillager);

        // Close prevents further ticking, clears ephemeral trash vault, and leaves fresh runtime isolated
        runtime.close();
        assertTrue(runtime.isClosed());
        assertTrue(runtime.trashVault().isEmpty());
        assertFalse(runtime.villagerLimitService().consumeTravelingExemption(travelingVillager));
        assertEquals(LagSnapshot.EMPTY, runtime.lagMonitorService().latestSnapshot());
        assertEquals(600, runtime.entityCleanupService().secondsUntilNextSweep());
        assertEquals(EmergencyState.NORMAL, runtime.emergencyCoordinator().state());
        clock.addAndGet(50L);
        runtime.onServerTick();
        assertEquals(6L, runtime.tickCount());

        ServerJanitorRuntime secondWorldRuntime = new ServerJanitorRuntime(
                null,
                () -> ConfigSnapshot.DEFAULTS,
                clock::get,
                new LangRepository(tempDir.resolve("world2")));
        assertEquals(0L, secondWorldRuntime.tickCount());
        assertEquals(0L, secondWorldRuntime.elapsedMonotonicMillis());
        assertEquals("en_us", secondWorldRuntime.langRepository().activeLanguage());
        assertTrue(secondWorldRuntime.trashVault().isEmpty());
        assertEquals(300, secondWorldRuntime.itemCleanupService().secondsUntilNextSweep());
        assertEquals(600, secondWorldRuntime.entityCleanupService().secondsUntilNextSweep());
        assertEquals(LagSnapshot.EMPTY, secondWorldRuntime.lagMonitorService().latestSnapshot());
        secondWorldRuntime.close();
    }

    private static ConfigSnapshot snapshotWithLanguage(String language) {
        return ConfigSnapshot.fromRaw(
                language,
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
                true,
                50.0,
                6,
                500,
                100,
                45,
                50,
                20,
                60,
                120,
                true,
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
