package com.tio.serverjanitor.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.tio.serverjanitor.config.JanitorConfig.MutationResult;

import net.minecraft.resources.ResourceLocation;

final class JanitorConfigSpecTest {

    @Test
    void commonSpecIsLoadedAndProducesDefaultsSnapshot() {
        assertTrue(JanitorConfig.SPEC.isLoaded(), "Expected JanitorConfig.SPEC to be loaded in FML unitTest");
        assertEquals(ConfigSnapshot.DEFAULTS, JanitorConfig.snapshot());
    }

    @Test
    void specValidatesAndCorrectsInvalidInMemoryConfig() {
        CommentedConfig invalidConfig = CommentedConfig.inMemory();
        invalidConfig.set("general.language", "../bad");
        invalidConfig.set("item_cleanup.intervalSeconds", 5); // below [30, 86400]
        invalidConfig.set("villager_limit.enabled", "not_a_boolean");

        assertFalse(JanitorConfig.SPEC.isCorrect(invalidConfig));
        JanitorConfig.SPEC.correct(invalidConfig);
        assertTrue(JanitorConfig.SPEC.isCorrect(invalidConfig));

        assertEquals("en_us", invalidConfig.get("general.language"));
        assertEquals(30, invalidConfig.<Integer>get("item_cleanup.intervalSeconds"));
        assertEquals(false, invalidConfig.get("villager_limit.enabled"));
    }

    @Test
    void addAndRemoveProtectedItemUpdatesConfigAndSnapshotSafely() {
        List<String> originalRules = List.copyOf(JanitorConfig.getProtectedItemRules());
        try {
            assertEquals(MutationResult.INVALID_RULE, JanitorConfig.addProtectedItem("bad rule!"));

            assertEquals(MutationResult.ADDED, JanitorConfig.addProtectedItem("  MINECRAFT:NETHER_STAR "));
            assertEquals(MutationResult.ALREADY_PRESENT, JanitorConfig.addProtectedItem("minecraft:nether_star"));
            assertTrue(JanitorConfig.snapshot().itemProtection().protectedItems()
                    .matchesIdOnly(ResourceLocation.parse("minecraft:nether_star")));

            assertEquals(MutationResult.REMOVED, JanitorConfig.removeProtectedItem("minecraft:nether_star"));
            assertEquals(MutationResult.NOT_FOUND, JanitorConfig.removeProtectedItem("minecraft:nether_star"));
            assertFalse(JanitorConfig.snapshot().itemProtection().protectedItems()
                    .matchesIdOnly(ResourceLocation.parse("minecraft:nether_star")));
        } finally {
            JanitorConfig.INSTANCE.protectedItems.set(originalRules);
            JanitorConfig.SPEC.save();
            JanitorConfig.refreshSnapshot();
        }
    }
}
