package com.tio.serverjanitor.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tio.serverjanitor.cleanup.CleanupTrashVault.CaptureResult;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ResourceMatcher;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.lang.MessageService;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

final class CleanupTrashVaultTest {

    @Test
    void mergesIdenticalStacksAndPreservesDistinctComponents() {
        CleanupTrashVault vault = new CleanupTrashVault();
        ConfigSnapshot.TrashVaultConfig config = ConfigSnapshot.DEFAULTS.trashVault();

        ItemStack firstDiamonds = new ItemStack(Items.DIAMOND, 40);
        ItemStack secondDiamonds = new ItemStack(Items.DIAMOND, 30);
        ItemStack renamedDiamond = new ItemStack(Items.DIAMOND, 5);
        renamedDiamond.set(DataComponents.CUSTOM_NAME, Component.literal("Lucky Diamond"));

        CaptureResult result = vault.replaceContents(
                List.of(firstDiamonds, secondDiamonds, renamedDiamond),
                config);

        assertEquals(3, result.savedStacks());
        assertEquals(75, result.savedItemCount());
        assertEquals(0, result.ignoredStacks());
        assertEquals(0, result.overflowStacks());
        assertEquals(3, result.occupiedSlots());
        assertEquals(3, vault.occupiedSlotCount());

        // Caller stacks were not mutated
        assertEquals(40, firstDiamonds.getCount());
        assertEquals(30, secondDiamonds.getCount());
        assertEquals(5, renamedDiamond.getCount());

        // 40 + 30 merged into 64 + 6, while renamed stack remains separate
        assertEquals(Items.DIAMOND, vault.container().getItem(0).getItem());
        assertEquals(64, vault.container().getItem(0).getCount());
        assertEquals(6, vault.container().getItem(1).getCount());
        assertEquals(5, vault.container().getItem(2).getCount());
        assertTrue(vault.container().getItem(2).has(DataComponents.CUSTOM_NAME));
    }

    @Test
    void filtersTrashIgnoredItemsAndCountsIgnoredStacks() {
        CleanupTrashVault vault = new CleanupTrashVault();
        ConfigSnapshot.TrashVaultConfig config = ConfigSnapshot.DEFAULTS.trashVault();

        CaptureResult result = vault.replaceContents(
                List.of(
                        new ItemStack(Items.COBBLESTONE, 64),
                        new ItemStack(Items.DIRT, 32),
                        new ItemStack(Items.ROTTEN_FLESH, 16),
                        new ItemStack(Items.DIAMOND, 3)),
                config);

        assertEquals(1, result.savedStacks());
        assertEquals(3, result.savedItemCount());
        assertEquals(3, result.ignoredStacks());
        assertEquals(0, result.overflowStacks());
        assertEquals(1, vault.occupiedSlotCount());
        assertEquals(Items.DIAMOND, vault.container().getItem(0).getItem());
        assertEquals(3, vault.container().getItem(0).getCount());
    }

    @Test
    void replacesPreviousBufferAtomicallyOnSubsequentSweep() {
        CleanupTrashVault vault = new CleanupTrashVault();
        ConfigSnapshot.TrashVaultConfig config = ConfigSnapshot.DEFAULTS.trashVault();

        vault.replaceContents(List.of(new ItemStack(Items.GOLD_INGOT, 12)), config);
        assertEquals(1, vault.occupiedSlotCount());

        CaptureResult secondSweep = vault.replaceContents(
                List.of(new ItemStack(Items.EMERALD, 4)),
                config);
        assertEquals(1, secondSweep.savedStacks());
        assertEquals(1, vault.occupiedSlotCount());
        assertEquals(Items.EMERALD, vault.container().getItem(0).getItem());
        assertEquals(4, vault.container().getItem(0).getCount());

        CaptureResult emptySweep = vault.replaceContents(List.of(), config);
        assertEquals(CaptureResult.EMPTY, emptySweep);
        assertTrue(vault.isEmpty());
        assertEquals(0, vault.occupiedSlotCount());
    }

    @Test
    void dropsOverflowCleanlyBeyond54Slots() {
        CleanupTrashVault vault = new CleanupTrashVault();
        ConfigSnapshot.TrashVaultConfig config = new ConfigSnapshot.TrashVaultConfig(
                true,
                false,
                ResourceMatcher.empty());

        List<ItemStack> unstackables = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            unstackables.add(new ItemStack(Items.IRON_SWORD, 1));
        }

        CaptureResult result = vault.replaceContents(unstackables, config);
        assertEquals(54, result.savedStacks());
        assertEquals(54, result.savedItemCount());
        assertEquals(6, result.overflowStacks());
        assertEquals(54, result.occupiedSlots());
        assertEquals(54, vault.occupiedSlotCount());

        // Partial merge into the last slot + overflow reporting
        List<ItemStack> partialPlusOverflow = new ArrayList<>();
        for (int i = 0; i < 53; i++) {
            partialPlusOverflow.add(new ItemStack(Items.IRON_SWORD, 1));
        }
        partialPlusOverflow.add(new ItemStack(Items.APPLE, 60));
        partialPlusOverflow.add(new ItemStack(Items.APPLE, 10));

        CaptureResult mergedOverflow = vault.replaceContents(partialPlusOverflow, config);
        assertEquals(55, mergedOverflow.savedStacks());
        assertEquals(53 + 64, mergedOverflow.savedItemCount());
        assertEquals(1, mergedOverflow.overflowStacks());
        assertEquals(54, mergedOverflow.occupiedSlots());
        assertEquals(64, vault.container().getItem(53).getCount());
    }

    @Test
    void disabledTrashVaultClearsAndCapturesNothing() {
        CleanupTrashVault vault = new CleanupTrashVault();
        vault.replaceContents(
                List.of(new ItemStack(Items.DIAMOND, 8)),
                ConfigSnapshot.DEFAULTS.trashVault());
        assertFalse(vault.isEmpty());

        ConfigSnapshot.TrashVaultConfig disabled = new ConfigSnapshot.TrashVaultConfig(
                false,
                false,
                ResourceMatcher.empty());
        CaptureResult result = vault.replaceContents(
                List.of(new ItemStack(Items.EMERALD, 16)),
                disabled);

        assertEquals(CaptureResult.EMPTY, result);
        assertEquals(CaptureResult.EMPTY, vault.lastCaptureResult());
        assertTrue(vault.isEmpty());
    }

    @Test
    void createsSixRowVanillaChestMenuProviderAndHandlesNullPlayerSafely(@TempDir Path tempDir) {
        CleanupTrashVault vault = new CleanupTrashVault();
        vault.replaceContents(
                List.of(new ItemStack(Items.DIAMOND, 2)),
                ConfigSnapshot.DEFAULTS.trashVault());

        LangRepository repo = new LangRepository(tempDir);
        repo.reload("en_us");
        MessageService messageService = new MessageService(repo, () -> ConfigSnapshot.DEFAULTS);

        MenuProvider provider = vault.createMenuProvider(messageService.format(CleanupTrashVault.TITLE_LANG_KEY));
        assertNotNull(provider);
        assertEquals("Server Janitor — Trash Vault", provider.getDisplayName().getString());

        assertFalse(vault.openFor(null, messageService));
        assertFalse(vault.openFor(null, Component.literal("Custom Title")));

        vault.clear();
        assertTrue(vault.isEmpty());
        assertEquals(CaptureResult.EMPTY, vault.lastCaptureResult());
        assertFalse(CleanupTrashVault.isTrashIgnored(null, ConfigSnapshot.DEFAULTS.trashVault()));
        assertFalse(CleanupTrashVault.isTrashIgnored(ItemStack.EMPTY, ConfigSnapshot.DEFAULTS.trashVault()));

        // Verify direct ResourceMatcher compilation compatibility with Registries.ITEM
        ConfigSnapshot.TrashVaultConfig customIgnored = new ConfigSnapshot.TrashVaultConfig(
                true,
                false,
                ResourceMatcher.compile(Registries.ITEM, List.of("minecraft:diamond")));
        assertTrue(CleanupTrashVault.isTrashIgnored(new ItemStack(Items.DIAMOND, 1), customIgnored));
    }
}
