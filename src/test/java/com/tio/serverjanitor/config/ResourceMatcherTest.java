package com.tio.serverjanitor.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

final class ResourceMatcherTest {

    @Test
    void matchesExactWildcardAndTagsIncludingCommonTags() {
        List<String> invalid = new ArrayList<>();
        ResourceMatcher<Item> matcher = ResourceMatcher.compile(
                Registries.ITEM,
                List.of(
                        "  MINECRAFT:NETHER_STAR ",
                        "SophisticatedBackpacks:*",
                        "#minecraft:shulker_boxes",
                        "#c:ores",
                        "minecraft:nether_star"),
                invalid::add);

        assertTrue(invalid.isEmpty());
        assertFalse(matcher.isEmpty());
        assertEquals(
                List.of("minecraft:nether_star", "sophisticatedbackpacks:*", "#minecraft:shulker_boxes", "#c:ores"),
                matcher.canonicalRules());

        assertTrue(matcher.matchesIdOnly(ResourceLocation.parse("minecraft:nether_star")));
        assertTrue(matcher.matchesIdOnly(ResourceLocation.parse("sophisticatedbackpacks:diamond_backpack")));
        assertFalse(matcher.matchesIdOnly(ResourceLocation.parse("minecraft:cobblestone")));

        TagKey<Item> shulkers = TagKey.create(Registries.ITEM, ResourceLocation.parse("minecraft:shulker_boxes"));
        TagKey<Item> commonOres = TagKey.create(Registries.ITEM, ResourceLocation.parse("c:ores"));
        TagKey<Item> unrelated = TagKey.create(Registries.ITEM, ResourceLocation.parse("minecraft:logs"));

        assertTrue(matcher.matches(ResourceLocation.parse("minecraft:purple_shulker_box"), tag -> Set.of(shulkers).contains(tag)));
        assertTrue(matcher.matches(ResourceLocation.parse("mekanism:osmium_ore"), tag -> Set.of(commonOres).contains(tag)));
        assertFalse(matcher.matches(ResourceLocation.parse("minecraft:oak_log"), tag -> Set.of(unrelated).contains(tag)));
    }

    @Test
    void rejectsInvalidRulesGracefullyWithoutThrowing() {
        List<String> invalid = new ArrayList<>();
        ResourceMatcher<Item> matcher = ResourceMatcher.compile(
                Registries.ITEM,
                List.of("", "  ", "#", "#minecraft:", "minecraft:", ":*", "BAD ID!", "minecraft:diamond"),
                invalid::add);

        assertEquals(7, invalid.size());
        assertEquals(List.of("minecraft:diamond"), matcher.canonicalRules());
        assertTrue(matcher.matchesIdOnly(ResourceLocation.parse("minecraft:diamond")));
    }

    @Test
    void canonicalizeAndValidateHelpersCoverEdgeCases() {
        assertEquals(Optional.of("minecraft:stone"), ResourceMatcher.canonicalizeRule(" stone "));
        assertEquals(Optional.of("mod_id:*"), ResourceMatcher.canonicalizeRule("MOD_ID:*"));
        assertEquals(Optional.of("#c:ingots"), ResourceMatcher.canonicalizeRule("#C:INGOTS"));

        assertFalse(ResourceMatcher.isValidRule(null));
        assertFalse(ResourceMatcher.isValidRule(""));
        assertFalse(ResourceMatcher.isValidRule("#"));
        assertFalse(ResourceMatcher.isValidRule(":*"));
        assertFalse(ResourceMatcher.isValidRule("minecraft:"));
        assertFalse(ResourceMatcher.isValidRule("invalid space:item"));
        assertTrue(ResourceMatcher.empty().isEmpty());
    }
}
