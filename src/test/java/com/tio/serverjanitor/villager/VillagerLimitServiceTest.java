package com.tio.serverjanitor.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitConfig;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.util.TimeSource;
import com.tio.serverjanitor.villager.VillagerLimitService.FinalizeSpawnDecision;
import com.tio.serverjanitor.villager.VillagerLimitService.VillagerPosition;

import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.phys.Vec3;

final class VillagerLimitServiceTest {

    @Test
    void countsVillagersUsingStrictSphericalRadiusAndChunkModes() {
        VillagerLimitConfig radiusCfg = new VillagerLimitConfig(
                true, VillagerLimitMode.RADIUS, 20, 32, true, true);
        VillagerPosition center = new VillagerPosition(0.0, 64.0, 0.0, 0, 0);

        List<VillagerPosition> candidates = List.of(
                new VillagerPosition(10.0, 64.0, 0.0, 0, 0),    // inside radius 32, chunk (0, 0)
                new VillagerPosition(32.0, 64.0, 0.0, 2, 0),    // exact boundary radius 32, chunk (2, 0)
                new VillagerPosition(25.0, 89.0, 25.0, 1, 1),   // inside AABB box (<=32 per axis), outside sphere (sqrt(1875) > 32)
                new VillagerPosition(5.0, 120.0, 5.0, 0, 0),    // outside vertical sphere (dy=56), same chunk (0, 0)
                new VillagerPosition(-12.0, 64.0, -5.0, -1, -1) // inside sphere, different chunk (-1, -1)
        );

        assertEquals(3, VillagerLimitService.countMatchingVillagers(center, candidates, radiusCfg));

        VillagerLimitConfig chunkCfg = new VillagerLimitConfig(
                true, VillagerLimitMode.CHUNK, 20, 32, true, true);
        assertEquals(2, VillagerLimitService.countMatchingVillagers(center, candidates, chunkCfg));
        assertEquals(new VillagerPosition(16.5, 64.0, -1.0, 1, -1), VillagerPosition.fromVec3(new Vec3(16.5, 64.0, -1.0)));
    }

    @Test
    void finalizeSpawnDefersBreedingAndRespectsWorldgenAndDisabledConfig() {
        VillagerLimitConfig disabled = new VillagerLimitConfig(
                false, VillagerLimitMode.RADIUS, 20, 32, true, true);
        assertEquals(
                FinalizeSpawnDecision.ALLOW,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.SPAWN_EGG, 100, disabled));

        VillagerLimitConfig enabledAllowWorldgen = new VillagerLimitConfig(
                true, VillagerLimitMode.RADIUS, 20, 32, true, true);
        assertEquals(
                FinalizeSpawnDecision.ALLOW,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.CHUNK_GENERATION, 50, enabledAllowWorldgen));
        assertEquals(
                FinalizeSpawnDecision.ALLOW,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.STRUCTURE, 50, enabledAllowWorldgen));
        assertEquals(
                FinalizeSpawnDecision.DEFER_TO_JOIN,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.BREEDING, 50, enabledAllowWorldgen));
        assertEquals(
                FinalizeSpawnDecision.ALLOW,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.SPAWN_EGG, 19, enabledAllowWorldgen));
        assertEquals(
                FinalizeSpawnDecision.BLOCK,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.SPAWN_EGG, 20, enabledAllowWorldgen));
        assertEquals(
                FinalizeSpawnDecision.BLOCK,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.SPAWNER, 25, enabledAllowWorldgen));
        assertEquals(
                FinalizeSpawnDecision.BLOCK,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.COMMAND, 20, enabledAllowWorldgen));

        VillagerLimitConfig enabledStrictWorldgen = new VillagerLimitConfig(
                true, VillagerLimitMode.RADIUS, 20, 32, false, true);
        assertEquals(
                FinalizeSpawnDecision.BLOCK,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.CHUNK_GENERATION, 20, enabledStrictWorldgen));
        assertEquals(
                FinalizeSpawnDecision.BLOCK,
                VillagerLimitService.evaluateFinalizeSpawnDecision(MobSpawnType.STRUCTURE, 20, enabledStrictWorldgen));
    }

    @Test
    void joinCheckProtectsDiskLoadsWorldgenAndDimensionTravel() {
        VillagerLimitConfig cfg = new VillagerLimitConfig(
                true, VillagerLimitMode.CHUNK, 10, 32, true, true);

        // Existing saved villagers on disk are never blocked
        assertFalse(VillagerLimitService.shouldBlockJoin(true, false, MobSpawnType.BREEDING, 50, cfg));
        // Dimension-traveling villagers are never blocked
        assertFalse(VillagerLimitService.shouldBlockJoin(false, true, null, 50, cfg));
        // Natural worldgen is exempt when allowNaturalWorldgen=true
        assertFalse(VillagerLimitService.shouldBlockJoin(false, false, MobSpawnType.STRUCTURE, 50, cfg));
        // Breeding and non-worldgen spawns above limit are blocked
        assertTrue(VillagerLimitService.shouldBlockJoin(false, false, MobSpawnType.BREEDING, 10, cfg));
        assertTrue(VillagerLimitService.shouldBlockJoin(false, false, null, 10, cfg));
        assertFalse(VillagerLimitService.shouldBlockJoin(false, false, MobSpawnType.BREEDING, 9, cfg));
    }

    @Test
    void tracksTravelingExemptionsPlayerCooldownsAndActionBarLocalization(@TempDir Path tempDir) {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithVillagerLimit(true, 20, 32));
        LangRepository repo = new LangRepository(tempDir.resolve("lang"));
        repo.reload("en_us");
        MessageService messages = new MessageService(repo, configRef::get);
        VillagerLimitService service = new VillagerLimitService(configRef::get, messages);

        // Localized Action Bar message in both en_us and pt_br
        String enMsg = service.buildBlockedActionBar(20, 20).getString();
        assertTrue(enMsg.contains("20/20"));
        assertTrue(enMsg.contains("Villager limit"));
        repo.reload("pt_br");
        String ptMsg = service.buildBlockedActionBar(21, 20).getString();
        assertTrue(ptMsg.contains("21/20"));
        assertTrue(ptMsg.contains("Limite de aldeões"));

        // Dimension travel exemption is single-use and expires after TTL (with clamped tick deltas)
        UUID villagerId = UUID.randomUUID();
        service.markTravelingAcrossDimensions(villagerId);
        assertTrue(service.consumeTravelingExemption(villagerId));
        assertFalse(service.consumeTravelingExemption(villagerId));

        UUID expiringVillager = UUID.randomUUID();
        service.markTravelingAcrossDimensions(expiringVillager);
        // Single huge delta clamps to 1,000 ms (still inside 10,000 ms TTL)
        service.advanceClock(600_000L);
        for (int i = 0; i < 9; i++) {
            service.advanceClock(TimeSource.DEFAULT_MAX_TICK_DELTA_MS);
        }
        assertFalse(service.consumeTravelingExemption(expiringVillager));

        // Player Action Bar notification cooldown (5,000 ms)
        UUID playerId = UUID.randomUUID();
        assertTrue(service.tryConsumePlayerNotificationCooldown(playerId));
        assertFalse(service.tryConsumePlayerNotificationCooldown(playerId));
        for (int i = 0; i < 5; i++) {
            service.advanceClock(1_000L);
        }
        assertTrue(service.tryConsumePlayerNotificationCooldown(playerId));

        // Disabling via config reload clears state
        service.markTravelingAcrossDimensions(villagerId);
        service.onConfigReloaded(snapshotWithVillagerLimit(false, 20, 32));
        assertFalse(service.consumeTravelingExemption(villagerId));

        service.markTravelingAcrossDimensions(villagerId);
        service.reset();
        assertFalse(service.consumeTravelingExemption(villagerId));
    }

    private static ConfigSnapshot snapshotWithVillagerLimit(boolean enabled, int maxVillagers, int radiusBlocks) {
        return ConfigSnapshot.fromRaw(
                "en_us",
                new ArrayList<>(),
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
                enabled,
                VillagerLimitMode.RADIUS,
                maxVillagers,
                radiusBlocks,
                true,
                true);
    }
}
