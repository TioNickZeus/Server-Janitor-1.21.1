package com.tio.serverjanitor.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tio.serverjanitor.cleanup.ItemCleanupService.CleanupResult;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.config.ResourceMatcher;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.lang.MessageService;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;

final class ItemCleanupServiceTest {

    @Test
    void protectsImmortalItemsWithNegativeAgeEvenWhenMinAgeIsZero() {
        ConfigSnapshot.ItemCleanupConfig zeroMinAge = new ConfigSnapshot.ItemCleanupConfig(
                true,
                300,
                List.of(10, 5),
                0);
        ConfigSnapshot.ItemProtectionConfig noProtection = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                false,
                false,
                false);

        ItemStack cobblestone = new ItemStack(Items.COBBLESTONE, 1);
        assertFalse(ItemCleanupService.isEligibleForRemoval(
                cobblestone, Short.MIN_VALUE, false, zeroMinAge, noProtection));
        assertFalse(ItemCleanupService.isEligibleForRemoval(
                cobblestone, -1, false, zeroMinAge, noProtection));
        assertTrue(ItemCleanupService.isEligibleForRemoval(
                cobblestone, 0, true, zeroMinAge, noProtection));
    }

    @Test
    void respectsMinItemAgeWhenEnforcedAndBypassesWhenNotEnforced() {
        ConfigSnapshot.ItemCleanupConfig cleanupConfig = ConfigSnapshot.DEFAULTS.itemCleanup(); // minAge = 15s (300 ticks)
        ConfigSnapshot.ItemProtectionConfig noProtection = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                false,
                false,
                false);

        ItemStack dirt = new ItemStack(Items.DIRT, 1);
        assertFalse(ItemCleanupService.isEligibleForRemoval(dirt, 299, true, cleanupConfig, noProtection));
        assertTrue(ItemCleanupService.isEligibleForRemoval(dirt, 300, true, cleanupConfig, noProtection));
        assertTrue(ItemCleanupService.isEligibleForRemoval(dirt, 20, false, cleanupConfig, noProtection));
        assertFalse(ItemCleanupService.isEligibleForRemoval(ItemStack.EMPTY, 500, false, cleanupConfig, noProtection));
    }

    @Test
    void protectsConfiguredExactAndWildcardItems() {
        ConfigSnapshot.ItemProtectionConfig exactRule = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.compile(Registries.ITEM, List.of("minecraft:nether_star")),
                false,
                false,
                false);
        assertTrue(ItemCleanupService.isProtected(new ItemStack(Items.NETHER_STAR, 1), exactRule));
        assertFalse(ItemCleanupService.isProtected(new ItemStack(Items.COBBLESTONE, 1), exactRule));

        ConfigSnapshot.ItemProtectionConfig wildcardRule = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.compile(Registries.ITEM, List.of("minecraft:*")),
                false,
                false,
                false);
        assertTrue(ItemCleanupService.isProtected(new ItemStack(Items.COBBLESTONE, 1), wildcardRule));
    }

    @Test
    void protectsRenamedItemsOnlyWhenEnabled() {
        ItemStack renamed = new ItemStack(Items.IRON_INGOT, 1);
        renamed.set(DataComponents.CUSTOM_NAME, Component.literal("Named Ingot"));

        ConfigSnapshot.ItemProtectionConfig protectRenamed = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                true,
                false,
                false);
        ConfigSnapshot.ItemProtectionConfig allowRenamed = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                false,
                false,
                false);

        assertTrue(ItemCleanupService.isProtected(renamed, protectRenamed));
        assertFalse(ItemCleanupService.isProtected(renamed, allowRenamed));
    }

    @Test
    void protectsEnchantedAndStoredEnchantedItemsOnlyWhenEnabled() {
        Enchantment dummyEnchantment = Enchantment.enchantment(
                Enchantment.definition(
                        HolderSet.empty(),
                        1,
                        1,
                        Enchantment.constantCost(1),
                        Enchantment.constantCost(1),
                        1,
                        EquipmentSlotGroup.MAINHAND))
                .build(ResourceLocation.parse("serverjanitor:test_enchant"));
        Holder<Enchantment> enchantmentHolder = Holder.direct(dummyEnchantment);
        ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        mutable.set(enchantmentHolder, 1);
        ItemEnchantments enchantments = mutable.toImmutable();

        ItemStack enchantedSword = new ItemStack(Items.DIAMOND_SWORD, 1);
        enchantedSword.set(DataComponents.ENCHANTMENTS, enchantments);

        ItemStack enchantedBook = new ItemStack(Items.ENCHANTED_BOOK, 1);
        enchantedBook.set(DataComponents.STORED_ENCHANTMENTS, enchantments);

        ConfigSnapshot.ItemProtectionConfig protectEnchanted = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                false,
                true,
                false);
        ConfigSnapshot.ItemProtectionConfig allowEnchanted = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                false,
                false,
                false);

        assertTrue(ItemCleanupService.isProtected(enchantedSword, protectEnchanted));
        assertTrue(ItemCleanupService.isProtected(enchantedBook, protectEnchanted));
        assertFalse(ItemCleanupService.isProtected(enchantedSword, allowEnchanted));
        assertFalse(ItemCleanupService.isProtected(enchantedBook, allowEnchanted));
    }

    @Test
    void protectsNonEmptyContainersAndBundlesOnlyWhenEnabled() {
        ItemStack filledShulker = new ItemStack(Items.SHULKER_BOX, 1);
        filledShulker.set(
                DataComponents.CONTAINER,
                ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIAMOND, 3))));

        ItemStack emptyShulker = new ItemStack(Items.SHULKER_BOX, 1);
        emptyShulker.set(DataComponents.CONTAINER, ItemContainerContents.EMPTY);

        ItemStack filledBundle = new ItemStack(Items.BUNDLE, 1);
        filledBundle.set(
                DataComponents.BUNDLE_CONTENTS,
                new BundleContents(List.of(new ItemStack(Items.GOLD_INGOT, 4))));

        ItemStack emptyBundle = new ItemStack(Items.BUNDLE, 1);
        emptyBundle.set(DataComponents.BUNDLE_CONTENTS, BundleContents.EMPTY);

        ConfigSnapshot.ItemProtectionConfig protectContainers = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                false,
                false,
                true);
        ConfigSnapshot.ItemProtectionConfig allowContainers = new ConfigSnapshot.ItemProtectionConfig(
                ResourceMatcher.empty(),
                false,
                false,
                false);

        assertTrue(ItemCleanupService.isProtected(filledShulker, protectContainers));
        assertTrue(ItemCleanupService.isProtected(filledBundle, protectContainers));
        assertFalse(ItemCleanupService.isProtected(emptyShulker, protectContainers));
        assertFalse(ItemCleanupService.isProtected(emptyBundle, protectContainers));

        assertFalse(ItemCleanupService.isProtected(filledShulker, allowContainers));
        assertFalse(ItemCleanupService.isProtected(filledBundle, allowContainers));
    }

    @Test
    void checksIgnoredDimensionsAccurately() {
        ConfigSnapshot.GeneralConfig general = new ConfigSnapshot.GeneralConfig(
                "en_us",
                Set.of(ResourceLocation.parse("minecraft:the_end")),
                BroadcastChannel.CHAT,
                true);

        assertTrue(ItemCleanupService.isDimensionIgnored(ResourceLocation.parse("minecraft:the_end"), general));
        assertFalse(ItemCleanupService.isDimensionIgnored(ResourceLocation.parse("minecraft:overworld"), general));
        assertFalse(ItemCleanupService.isDimensionIgnored(null, general));
    }

    @Test
    void findsDominantKeysByCountOrShareAndReturnsEmptyWhenNoDominantExists() {
        // Count-driven dominance (cobblestone = 55 >= 50, even though 55 / 295 = 18.6% < 20%)
        Set<Item> countDominant = ItemCleanupService.findDominantKeys(
                Map.ofEntries(
                        Map.entry(Items.COBBLESTONE, 55),
                        Map.entry(Items.DIRT, 20),
                        Map.entry(Items.SAND, 20),
                        Map.entry(Items.GRAVEL, 20),
                        Map.entry(Items.STONE, 20),
                        Map.entry(Items.OAK_LOG, 20),
                        Map.entry(Items.BIRCH_LOG, 20),
                        Map.entry(Items.SPRUCE_LOG, 20),
                        Map.entry(Items.ANDESITE, 20),
                        Map.entry(Items.DIORITE, 20),
                        Map.entry(Items.GRANITE, 20),
                        Map.entry(Items.TUFF, 20),
                        Map.entry(Items.DEEPSLATE, 20)),
                50,
                20);
        assertEquals(Set.of(Items.COBBLESTONE), countDominant);

        // Share-driven dominance (40 / 100 = 40% >= 20%, even though 40 < 50)
        Set<Item> shareDominant = ItemCleanupService.findDominantKeys(
                Map.of(
                        Items.ROTTEN_FLESH, 40,
                        Items.BONE, 15,
                        Items.STRING, 15,
                        Items.ARROW, 15,
                        Items.SPIDER_EYE, 15),
                50,
                20);
        assertEquals(Set.of(Items.ROTTEN_FLESH), shareDominant);

        // No dominant item (many spread-out types) -> empty set, never wipe blindly
        Map<String, Integer> diverseStorageExplosion = new java.util.HashMap<>();
        for (int i = 0; i < 600; i++) {
            diverseStorageExplosion.put("item_" + i, 1);
        }
        assertTrue(ItemCleanupService.findDominantKeys(diverseStorageExplosion, 50, 20).isEmpty());
        assertTrue(ItemCleanupService.findDominantKeys(Map.of(), 50, 20).isEmpty());
    }

    @Test
    void firesWarningsInOrderTriggersSweepAndClampsSingleplayerPauseDelta(@TempDir Path tempDir) {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(
                snapshotWithCleanup(true, 30, List.of(10, 5, 3, 2, 1), "en_us"));
        LangRepository repo = new LangRepository(tempDir.resolve("lang1"));
        repo.reload("en_us");
        MessageService messages = new MessageService(repo, configRef::get);
        CleanupTrashVault vault = new CleanupTrashVault();

        List<Integer> warnings = new ArrayList<>();
        List<CleanupResult> sweeps = new ArrayList<>();
        ItemCleanupService service = new ItemCleanupService(
                configRef::get,
                vault,
                messages,
                warnings::add,
                sweeps::add);

        assertEquals(30, service.secondsUntilNextSweep());

        // Advance in 50 ms ticks across full 30-second interval (600 ticks)
        for (int i = 0; i < 600; i++) {
            service.tick(null, 50L);
        }

        assertEquals(List.of(10, 5, 3, 2, 1), warnings);
        assertEquals(1, sweeps.size());
        assertEquals(30, service.secondsUntilNextSweep());

        // Advance 19 seconds -> 11 seconds remaining (no warning fired yet)
        warnings.clear();
        sweeps.clear();
        for (int i = 0; i < 380; i++) {
            service.tick(null, 50L);
        }
        assertEquals(11, service.secondsUntilNextSweep());
        assertTrue(warnings.isEmpty());

        // Simulate 10-minute Singleplayer pause -> clamped to 1,000 ms (10s remaining, fires ONLY '10')
        service.tick(null, 600_000L);
        assertEquals(List.of(10), warnings);
        assertEquals(10, service.secondsUntilNextSweep());
        assertTrue(sweeps.isEmpty());
    }

    @Test
    void handlesConfigReloadDisableAndIntervalChangesSafely(@TempDir Path tempDir) {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(
                snapshotWithCleanup(true, 60, List.of(10, 5), "en_us"));
        LangRepository repo = new LangRepository(tempDir.resolve("lang2"));
        repo.reload("en_us");
        MessageService messages = new MessageService(repo, configRef::get);
        CleanupTrashVault vault = new CleanupTrashVault();

        List<Integer> warnings = new ArrayList<>();
        List<CleanupResult> sweeps = new ArrayList<>();
        ItemCleanupService service = new ItemCleanupService(
                configRef::get,
                vault,
                messages,
                warnings::add,
                sweeps::add);

        // Advance 20 seconds -> 40s remaining
        for (int i = 0; i < 20; i++) {
            service.tick(null, 1_000L);
        }
        assertEquals(40, service.secondsUntilNextSweep());

        // Unrelated reload (language change only) preserves countdown progress
        ConfigSnapshot langReload = snapshotWithCleanup(true, 60, List.of(10, 5), "pt_br");
        configRef.set(langReload);
        service.onConfigReloaded(langReload);
        assertEquals(40, service.secondsUntilNextSweep());

        // Interval change resets countdown
        ConfigSnapshot shorterInterval = snapshotWithCleanup(true, 45, List.of(10, 5), "pt_br");
        configRef.set(shorterInterval);
        service.onConfigReloaded(shorterInterval);
        assertEquals(45, service.secondsUntilNextSweep());

        // Disabling resets schedule and suppresses warnings/sweeps
        ConfigSnapshot disabled = snapshotWithCleanup(false, 45, List.of(10, 5), "pt_br");
        configRef.set(disabled);
        service.onConfigReloaded(disabled);
        assertFalse(service.isScheduledCleanupEnabled());
        assertEquals(-1, service.secondsUntilNextSweep());
        assertEquals(-1L, service.remainingMillisUntilNextSweep());

        for (int i = 0; i < 100; i++) {
            service.tick(null, 1_000L);
        }
        assertTrue(warnings.isEmpty());
        assertTrue(sweeps.isEmpty());
    }

    private static ConfigSnapshot snapshotWithCleanup(
            boolean enabled,
            int intervalSeconds,
            List<Integer> warningSeconds,
            String language) {
        return ConfigSnapshot.fromRaw(
                language,
                List.of(),
                BroadcastChannel.CHAT,
                true,
                enabled,
                intervalSeconds,
                warningSeconds,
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
