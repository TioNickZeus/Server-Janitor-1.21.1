package com.tio.serverjanitor.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.monitor.LagMonitorService.ChunkHotspot;
import com.tio.serverjanitor.monitor.LagMonitorService.EntitySample;
import com.tio.serverjanitor.monitor.LagMonitorService.LagSnapshot;

import net.minecraft.resources.ResourceLocation;

final class LagMonitorServiceTest {

    @Test
    void buildSnapshotCountsItemsSkipsIgnoredDimensionsAndRanksHotspots() {
        ResourceLocation overworld = ResourceLocation.parse("minecraft:overworld");
        ResourceLocation nether = ResourceLocation.parse("minecraft:the_nether");
        ResourceLocation ignoredEnd = ResourceLocation.parse("minecraft:the_end");

        ResourceLocation zombie = ResourceLocation.parse("minecraft:zombie");
        ResourceLocation skeleton = ResourceLocation.parse("minecraft:skeleton");
        ResourceLocation item = ResourceLocation.parse("minecraft:item");

        List<EntitySample> samples = new ArrayList<>();
        // Overworld chunk (2, -3): 40 zombies + 5 skeletons = 45 total
        for (int i = 0; i < 40; i++) {
            samples.add(new EntitySample(overworld, 2, -3, 35 + i, 70, -40, zombie, false));
        }
        for (int i = 0; i < 5; i++) {
            samples.add(new EntitySample(overworld, 2, -3, 33, 65, -42, skeleton, false));
        }
        // Nether chunk (0, 0): 90 items = 90 total (highest hotspot)
        for (int i = 0; i < 90; i++) {
            samples.add(new EntitySample(nether, 0, 0, 12, 80, 7, item, true));
        }
        // Ignored End chunk: 200 zombies -> must be excluded completely
        for (int i = 0; i < 200; i++) {
            samples.add(new EntitySample(ignoredEnd, 1, 1, 20, 64, 20, zombie, false));
        }

        ConfigSnapshot.GeneralConfig general = new ConfigSnapshot.GeneralConfig(
                "en_us",
                java.util.Set.of(ignoredEnd),
                BroadcastChannel.CHAT,
                true);

        LagSnapshot snapshot = LagMonitorService.buildSnapshot(12_000L, 54.2, samples, general, 80);

        assertEquals(12_000L, snapshot.capturedAtMillis());
        assertEquals(54.2, snapshot.mspt());
        assertEquals(90, snapshot.totalItemEntities());
        assertEquals(135, snapshot.totalNonPlayerEntities());
        assertEquals(2, snapshot.hotspots().size());

        ChunkHotspot top = snapshot.topHotspot().orElseThrow();
        assertEquals(nether, top.dimensionId());
        assertEquals(0, top.chunkX());
        assertEquals(0, top.chunkZ());
        assertEquals(90, top.totalEntities());
        assertEquals(item, top.topEntityTypeId());
        assertEquals(90, top.topEntityCount());
        assertEquals(12, top.sampleX());
        assertEquals(80, top.sampleY());
        assertEquals(7, top.sampleZ());

        ChunkHotspot second = snapshot.hotspots().get(1);
        assertEquals(overworld, second.dimensionId());
        assertEquals(45, second.totalEntities());
        assertEquals(zombie, second.topEntityTypeId());
        assertEquals(40, second.topEntityCount());
        // Representative coordinates come from first sample of topEntityTypeId (zombie, not skeleton)
        assertEquals(35, second.sampleX());
        assertEquals(70, second.sampleY());
        assertEquals(-40, second.sampleZ());

        List<ChunkHotspot> aboveThreshold = snapshot.hotspotsAtOrAbove(80);
        assertEquals(1, aboveThreshold.size());
        assertEquals(nether, aboveThreshold.getFirst().dimensionId());
    }

    @Test
    void buildSnapshotRetainsAllHotspotsAboveThresholdEvenWhenMoreThan16Exist() {
        ResourceLocation overworld = ResourceLocation.parse("minecraft:overworld");
        ResourceLocation zombie = ResourceLocation.parse("minecraft:zombie");
        List<EntitySample> samples = new ArrayList<>();

        for (int chunk = 0; chunk < 20; chunk++) {
            for (int e = 0; e < 85; e++) {
                samples.add(new EntitySample(overworld, chunk, 0, chunk * 16, 64, 0, zombie, false));
            }
        }

        LagSnapshot snapshot = LagMonitorService.buildSnapshot(1_000L, 25.0, samples, ConfigSnapshot.DEFAULTS.general(), 80);
        assertEquals(20, snapshot.hotspots().size());
        assertEquals(20, snapshot.hotspotsAtOrAbove(80).size());
    }

    @Test
    void spacedScanIntervalClampsPauseDeltasAndRespectsModuleToggles() {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithMonitor(true, true, 5));
        AtomicInteger scanCount = new AtomicInteger();

        LagMonitorService service = new LagMonitorService(
                configRef::get,
                (server, cfg) -> {
                    int n = scanCount.incrementAndGet();
                    return new LagSnapshot(n * 5_000L, 20.0, n, n * 2, List.of());
                });

        // 4 seconds -> no scan yet
        for (int i = 0; i < 4; i++) {
            assertTrue(service.tick(null, 1_000L).isEmpty());
        }
        assertEquals(0, scanCount.get());

        // 5th second -> triggers scan
        Optional<LagSnapshot> first = service.tick(null, 1_000L);
        assertTrue(first.isPresent());
        assertEquals(1, scanCount.get());
        assertEquals(first.get(), service.latestSnapshot());

        // Singleplayer 10-minute pause -> clamped to 1,000ms (needs 4 more seconds, does not jump)
        assertTrue(service.tick(null, 600_000L).isEmpty());
        assertEquals(1, scanCount.get());

        // Disabling lagAlerts while emergency remains enabled still runs scans
        ConfigSnapshot emergencyOnly = snapshotWithMonitor(true, false, 5);
        configRef.set(emergencyOnly);
        service.onConfigReloaded(emergencyOnly);
        for (int i = 0; i < 4; i++) {
            service.tick(null, 1_000L);
        }
        assertEquals(2, scanCount.get());

        // Disabling both lagAlerts and emergency stops scanning completely
        ConfigSnapshot bothDisabled = snapshotWithMonitor(false, false, 5);
        configRef.set(bothDisabled);
        service.onConfigReloaded(bothDisabled);
        for (int i = 0; i < 20; i++) {
            assertTrue(service.tick(null, 1_000L).isEmpty());
        }
        assertEquals(2, scanCount.get());

        service.reset();
        assertEquals(LagSnapshot.EMPTY, service.latestSnapshot());
    }

    private static ConfigSnapshot snapshotWithMonitor(
            boolean emergencyEnabled,
            boolean lagAlertsEnabled,
            int scanIntervalSeconds) {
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
                true,
                100,
                30,
                lagAlertsEnabled,
                scanIntervalSeconds,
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
