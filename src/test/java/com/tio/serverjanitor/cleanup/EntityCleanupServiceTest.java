package com.tio.serverjanitor.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tio.serverjanitor.cleanup.EntityCleanupService.ChunkCapCandidate;
import com.tio.serverjanitor.cleanup.EntityCleanupService.EntityCleanupResult;
import com.tio.serverjanitor.cleanup.EntityCleanupService.EntityProfile;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.config.ResourceMatcher;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.lang.MessageService;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;

final class EntityCleanupServiceTest {

    @Test
    void inviolableRulesAlwaysProtectPlayersItemsBossesNamedTamedVehiclesAndNeverRemove() {
        ConfigSnapshot.EntityCleanupConfig defaults = ConfigSnapshot.DEFAULTS.entityCleanup();

        EntityProfile player = new EntityProfile(true, false, false, false, false, false, false,
                ResourceLocation.parse("minecraft:player"), tag -> false);
        EntityProfile item = new EntityProfile(false, true, false, false, false, false, false,
                ResourceLocation.parse("minecraft:item"), tag -> false);
        EntityProfile boss = profile(ResourceLocation.parse("minecraft:wither"), true, false, false, false, false);
        EntityProfile named = profile(ResourceLocation.parse("minecraft:zombie"), false, true, false, false, false);
        EntityProfile tamed = profile(ResourceLocation.parse("minecraft:wolf"), false, false, true, false, false);
        EntityProfile vehicle = profile(ResourceLocation.parse("minecraft:boat"), false, false, false, true, false);
        EntityProfile villager = profile(ResourceLocation.parse("minecraft:villager"), false, false, false, false, false);
        EntityProfile armorStand = profile(ResourceLocation.parse("minecraft:armor_stand"), false, false, false, false, false);
        EntityProfile itemFrame = profile(ResourceLocation.parse("minecraft:item_frame"), false, false, false, false, false);
        EntityProfile glowFrame = profile(ResourceLocation.parse("minecraft:glow_item_frame"), false, false, false, false, false);

        for (EntityProfile protectedProfile : List.of(
                player, item, boss, named, tamed, vehicle, villager, armorStand, itemFrame, glowFrame)) {
            assertTrue(EntityCleanupService.isInviolable(protectedProfile, defaults));
            assertFalse(EntityCleanupService.isEligibleForWhitelistedCleanup(protectedProfile, defaults));
            assertFalse(EntityCleanupService.isEligibleForStrategyBChunkCap(protectedProfile, defaults));
        }

        ConfigSnapshot.EntityCleanupConfig customNeverRemove = new ConfigSnapshot.EntityCleanupConfig(
                true,
                600,
                true,
                ResourceMatcher.compile(Registries.ENTITY_TYPE, List.of("custommod:*", "#c:protected_mobs")),
                ResourceMatcher.compile(Registries.ENTITY_TYPE, List.of("custommod:drone", "minecraft:zombie")));

        EntityProfile wildcardBlocked = new EntityProfile(
                false, false, false, false, false, false, false,
                ResourceLocation.parse("custommod:drone"), tag -> false);
        TagKey<EntityType<?>> protectedTag = TagKey.create(Registries.ENTITY_TYPE, ResourceLocation.parse("c:protected_mobs"));
        EntityProfile tagBlocked = new EntityProfile(
                false, false, false, false, false, false, false,
                ResourceLocation.parse("minecraft:zombie"), tag -> Set.of(protectedTag).contains(tag));

        assertTrue(EntityCleanupService.isInviolable(wildcardBlocked, customNeverRemove));
        assertFalse(EntityCleanupService.isEligibleForWhitelistedCleanup(wildcardBlocked, customNeverRemove));
        assertTrue(EntityCleanupService.isInviolable(tagBlocked, customNeverRemove));
        assertFalse(EntityCleanupService.isEligibleForWhitelistedCleanup(tagBlocked, customNeverRemove));
    }

    @Test
    void whitelistedCleanupCoversDefault17MobsAndRespectsPersistenceRequired() {
        ConfigSnapshot.EntityCleanupConfig defaults = ConfigSnapshot.DEFAULTS.entityCleanup();
        assertEquals(17, defaults.whitelistedEntities().canonicalRules().size());

        for (String mobId : ConfigSnapshot.DEFAULT_WHITELISTED_ENTITIES) {
            EntityProfile mob = profile(ResourceLocation.parse(mobId), false, false, false, false, false);
            assertTrue(
                    EntityCleanupService.isEligibleForWhitelistedCleanup(mob, defaults),
                    () -> "Expected whitelisted mob to be eligible: " + mobId);
        }

        // Excluded by default
        EntityProfile zombieVillager = profile(ResourceLocation.parse("minecraft:zombie_villager"), false, false, false, false, false);
        EntityProfile ghast = profile(ResourceLocation.parse("minecraft:ghast"), false, false, false, false, false);
        assertFalse(EntityCleanupService.isEligibleForWhitelistedCleanup(zombieVillager, defaults));
        assertFalse(EntityCleanupService.isEligibleForWhitelistedCleanup(ghast, defaults));

        // PersistenceRequired respected in whitelisted cleanup, bypassed in Strategy B chunk cap if non-inviolable
        EntityProfile persistentZombie = profile(ResourceLocation.parse("minecraft:zombie"), false, false, false, false, true);
        assertFalse(EntityCleanupService.isEligibleForWhitelistedCleanup(persistentZombie, defaults));
        assertTrue(EntityCleanupService.isEligibleForStrategyBChunkCap(persistentZombie, defaults));

        ConfigSnapshot.EntityCleanupConfig allowPersistent = new ConfigSnapshot.EntityCleanupConfig(
                true,
                600,
                false,
                defaults.neverRemoveEntities(),
                defaults.whitelistedEntities());
        assertTrue(EntityCleanupService.isEligibleForWhitelistedCleanup(persistentZombie, allowPersistent));
    }

    @Test
    void chunkCapTrimsExcessOldestEntitiesOnlyAboveTriggerAndPreservesInviolable() {
        // Exactly at trigger count (100) -> no trimming
        List<ChunkCapCandidate<String>> atCap = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            atCap.add(new ChunkCapCandidate<>("e_" + i, i, i, false));
        }
        assertTrue(EntityCleanupService.selectChunkCapRemovals(atCap, 100, 30).isEmpty());

        // 120 removable entities -> keeps 30 youngest (tickCount 0..29), removes 90 oldest (tickCount 119..30)
        List<ChunkCapCandidate<String>> overCap = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            overCap.add(new ChunkCapCandidate<>("e_" + i, i, i, false));
        }
        List<String> trimmed = EntityCleanupService.selectChunkCapRemovals(overCap, 100, 30);
        assertEquals(90, trimmed.size());
        assertEquals("e_119", trimmed.getFirst());
        assertEquals("e_30", trimmed.getLast());
        assertFalse(trimmed.contains("e_29"));
        assertFalse(trimmed.contains("e_0"));

        // Tie-breaker by entityId when tickCount is equal
        List<ChunkCapCandidate<String>> ties = List.of(
                new ChunkCapCandidate<>("id_30", 50, 30, false),
                new ChunkCapCandidate<>("id_10", 50, 10, false),
                new ChunkCapCandidate<>("id_20", 50, 20, false));
        List<String> tieTrimmed = EntityCleanupService.selectChunkCapRemovals(ties, 2, 1);
        assertEquals(List.of("id_10", "id_20"), tieTrimmed);

        // 40 inviolable + 80 removable = 120 -> removes all 80 removable, preserves all 40 inviolable
        List<ChunkCapCandidate<String>> mixed = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            mixed.add(new ChunkCapCandidate<>("named_" + i, 500 + i, i, true));
        }
        for (int i = 0; i < 80; i++) {
            mixed.add(new ChunkCapCandidate<>("mob_" + i, i, 100 + i, false));
        }
        List<String> mixedTrimmed = EntityCleanupService.selectChunkCapRemovals(mixed, 100, 30);
        assertEquals(80, mixedTrimmed.size());
        assertTrue(mixedTrimmed.stream().noneMatch(name -> name.startsWith("named_")));

        // 120 inviolable -> removes 0
        List<ChunkCapCandidate<String>> allInviolable = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            allInviolable.add(new ChunkCapCandidate<>("named_" + i, i, i, true));
        }
        assertTrue(EntityCleanupService.selectChunkCapRemovals(allInviolable, 100, 30).isEmpty());
    }

    @Test
    void manualChunkCleanupSkipsPlayersAndHonorsExplicitType() {
        ConfigSnapshot.EntityCleanupConfig defaults = ConfigSnapshot.DEFAULTS.entityCleanup();

        EntityProfile player = new EntityProfile(true, false, false, false, false, false, false,
                ResourceLocation.parse("minecraft:player"), tag -> false);
        EntityProfile villager = profile(ResourceLocation.parse("minecraft:villager"), false, false, false, false, false);
        EntityProfile namedZombie = profile(ResourceLocation.parse("minecraft:zombie"), false, true, false, false, false);
        EntityProfile plainSkeleton = profile(ResourceLocation.parse("minecraft:skeleton"), false, false, false, false, false);

        assertFalse(EntityCleanupService.isEligibleForManualChunkCleanup(player, null, defaults));
        assertFalse(EntityCleanupService.isEligibleForManualChunkCleanup(player, ResourceLocation.parse("minecraft:player"), defaults));

        // Null type -> honors inviolable rules
        assertFalse(EntityCleanupService.isEligibleForManualChunkCleanup(villager, null, defaults));
        assertFalse(EntityCleanupService.isEligibleForManualChunkCleanup(namedZombie, null, defaults));
        assertTrue(EntityCleanupService.isEligibleForManualChunkCleanup(plainSkeleton, null, defaults));

        // Explicit type -> targets only that exact type (excluding players)
        ResourceLocation zombieId = ResourceLocation.parse("minecraft:zombie");
        assertTrue(EntityCleanupService.isEligibleForManualChunkCleanup(namedZombie, zombieId, defaults));
        assertFalse(EntityCleanupService.isEligibleForManualChunkCleanup(plainSkeleton, zombieId, defaults));
        assertTrue(EntityCleanupService.isEligibleForManualChunkCleanup(villager, ResourceLocation.parse("minecraft:villager"), defaults));
    }

    @Test
    void periodicSchedulerCountsDownClampsSingleplayerPauseAndHandlesReloads(@TempDir Path tempDir) {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithEntityCleanup(true, 60));
        LangRepository repo = new LangRepository(tempDir.resolve("lang"));
        repo.reload("en_us");
        MessageService messages = new MessageService(repo, configRef::get);

        List<EntityCleanupResult> sweeps = new ArrayList<>();
        EntityCleanupService service = new EntityCleanupService(configRef::get, messages, sweeps::add);

        assertEquals(60, service.secondsUntilNextSweep());

        // Advance full 60s in 50ms ticks (1200 ticks)
        for (int i = 0; i < 1200; i++) {
            service.tick(null, 50L);
        }
        assertEquals(1, sweeps.size());
        assertEquals(60, service.secondsUntilNextSweep());

        // Simulate 10-minute Singleplayer pause -> clamped to 1,000ms (59s remaining)
        service.tick(null, 600_000L);
        assertEquals(59, service.secondsUntilNextSweep());
        assertEquals(1, sweeps.size());

        // Unrelated reload preserves countdown
        ConfigSnapshot langOnly = snapshotWithEntityCleanup(true, 60);
        configRef.set(langOnly);
        service.onConfigReloaded(langOnly);
        assertEquals(59, service.secondsUntilNextSweep());

        // Interval change resets schedule
        ConfigSnapshot newInterval = snapshotWithEntityCleanup(true, 120);
        configRef.set(newInterval);
        service.onConfigReloaded(newInterval);
        assertEquals(120, service.secondsUntilNextSweep());

        // Disabling suppresses sweeps and reports -1
        ConfigSnapshot disabled = snapshotWithEntityCleanup(false, 120);
        configRef.set(disabled);
        service.onConfigReloaded(disabled);
        assertFalse(service.isScheduledCleanupEnabled());
        assertEquals(-1, service.secondsUntilNextSweep());
        for (int i = 0; i < 200; i++) {
            service.tick(null, 1_000L);
        }
        assertEquals(1, sweeps.size());
    }

    private static EntityProfile profile(
            ResourceLocation typeId,
            boolean boss,
            boolean customNamed,
            boolean tamed,
            boolean playerVehicle,
            boolean persistenceRequired) {
        return new EntityProfile(
                false,
                false,
                boss,
                customNamed,
                tamed,
                playerVehicle,
                persistenceRequired,
                typeId,
                tag -> false);
    }

    private static ConfigSnapshot snapshotWithEntityCleanup(boolean enabled, int periodicIntervalSeconds) {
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
                enabled,
                periodicIntervalSeconds,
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
