package com.tio.serverjanitor.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;

import net.minecraft.resources.ResourceLocation;

final class ConfigSnapshotTest {

    @Test
    void defaultsMatchImplementationPlanSpec() {
        ConfigSnapshot defaults = ConfigSnapshot.DEFAULTS;

        assertEquals("en_us", defaults.general().language());
        assertTrue(defaults.general().ignoredDimensions().isEmpty());
        assertEquals(BroadcastChannel.CHAT, defaults.general().broadcastChannel());
        assertTrue(defaults.general().playWarningSounds());

        assertTrue(defaults.itemCleanup().enabled());
        assertEquals(300, defaults.itemCleanup().intervalSeconds());
        assertEquals(List.of(60, 30, 10, 5, 3, 2, 1), defaults.itemCleanup().warningSeconds());
        assertEquals(15, defaults.itemCleanup().minItemAgeSeconds());

        assertEquals(List.of("#minecraft:shulker_boxes"), defaults.itemProtection().protectedItems().canonicalRules());
        assertTrue(defaults.itemProtection().protectRenamedItems());
        assertTrue(defaults.itemProtection().protectEnchantedItems());
        assertTrue(defaults.itemProtection().protectNonEmptyContainers());

        assertTrue(defaults.trashVault().enabled());
        assertFalse(defaults.trashVault().captureEmergencySelective());
        assertEquals(21, defaults.trashVault().trashIgnoredItems().canonicalRules().size());

        assertTrue(defaults.entityCleanup().enabled());
        assertEquals(600, defaults.entityCleanup().periodicIntervalSeconds());
        assertTrue(defaults.entityCleanup().protectPersistenceRequired());
        assertEquals(4, defaults.entityCleanup().neverRemoveEntities().canonicalRules().size());
        assertEquals(17, defaults.entityCleanup().whitelistedEntities().canonicalRules().size());
        assertFalse(defaults.entityCleanup().whitelistedEntities().matchesIdOnly(ResourceLocation.parse("minecraft:zombie_villager")));
        assertFalse(defaults.entityCleanup().whitelistedEntities().matchesIdOnly(ResourceLocation.parse("minecraft:ghast")));

        assertTrue(defaults.emergency().enabled());
        assertEquals(50.0, defaults.emergency().msptThreshold());
        assertEquals(6, defaults.emergency().sustainedSeconds());
        assertEquals(500, defaults.emergency().itemEntityThreshold());
        assertEquals(100, defaults.emergency().minItemsForMsptTrigger());
        assertEquals(45, defaults.emergency().cooldownSeconds());
        assertEquals(50, defaults.emergency().dominantMinEntities());
        assertEquals(20, defaults.emergency().dominantMinSharePercent());
        assertEquals(60, defaults.emergency().fallbackDelaySeconds());
        assertEquals(120, defaults.emergency().staffAckGraceSeconds());
        assertTrue(defaults.emergency().emergencyChunkCapEnabled());
        assertEquals(100, defaults.emergency().chunkCapTriggerCount());
        assertEquals(30, defaults.emergency().chunkCapKeepCount());

        assertTrue(defaults.lagAlerts().enabled());
        assertEquals(5, defaults.lagAlerts().scanIntervalSeconds());
        assertEquals(80, defaults.lagAlerts().chunkEntityAlertThreshold());
        assertEquals(60, defaults.lagAlerts().alertCooldownSeconds());

        assertFalse(defaults.villagerLimit().enabled());
        assertEquals(VillagerLimitMode.RADIUS, defaults.villagerLimit().mode());
        assertEquals(20, defaults.villagerLimit().maxVillagers());
        assertEquals(32, defaults.villagerLimit().radiusBlocks());
        assertTrue(defaults.villagerLimit().allowNaturalWorldgen());
        assertTrue(defaults.villagerLimit().notifyNearbyPlayers());
    }

    @Test
    void sanitizeLanguageBlocksPathTraversalAndInvalidTokens() {
        assertEquals("pt_br", ConfigSnapshot.sanitizeLanguage(" PT_BR "));
        assertEquals("es-mx", ConfigSnapshot.sanitizeLanguage("es-mx"));
        assertEquals("en_us", ConfigSnapshot.sanitizeLanguage(null));
        assertEquals("en_us", ConfigSnapshot.sanitizeLanguage("a"));
        assertEquals("en_us", ConfigSnapshot.sanitizeLanguage("../secrets"));
        assertEquals("en_us", ConfigSnapshot.sanitizeLanguage("en_us.json"));
        assertEquals("en_us", ConfigSnapshot.sanitizeLanguage("en us"));
    }

    @Test
    void fromRawSortsWarningsFiltersOutOfRangeAndClampsChunkCapKeepCount() {
        ConfigSnapshot compiled = ConfigSnapshot.fromRaw(
                "PT_BR",
                List.of("minecraft:the_end", "bad dimension", "minecraft:"),
                BroadcastChannel.BOTH,
                false,
                true,
                120,
                List.of(5, 120, 300, -1, 0, 30, 30, 10),
                20,
                List.of("minecraft:nether_star"),
                false,
                true,
                false,
                true,
                true,
                List.of("minecraft:dirt"),
                true,
                900,
                false,
                List.of("minecraft:villager"),
                List.of("minecraft:zombie"),
                true,
                60.0,
                8,
                600,
                150,
                30,
                40,
                25,
                90,
                180,
                true,
                40,
                250, // keep > trigger -> must clamp to 40
                true,
                10,
                120,
                90,
                true,
                VillagerLimitMode.CHUNK,
                12,
                24,
                false,
                false);

        assertEquals("pt_br", compiled.general().language());
        assertEquals(Set.of(ResourceLocation.parse("minecraft:the_end")), compiled.general().ignoredDimensions());
        assertEquals(List.of(30, 10, 5), compiled.itemCleanup().warningSeconds());
        assertEquals(40, compiled.emergency().chunkCapTriggerCount());
        assertEquals(40, compiled.emergency().chunkCapKeepCount());
    }
}
