package com.tio.serverjanitor.cleanup;

import java.util.Arrays;
import java.util.Collection;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.lang.MessageService;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;

/**
 * Ephemeral 54-slot in-memory vault holding non-ignored items from the latest eligible cleanup sweep.
 *
 * <p>Scoped per {@link com.tio.serverjanitor.runtime.ServerJanitorRuntime}; never persisted to disk
 * and cleared when the server stops. OPs ({@code level >= 2}) inspect and recover items through
 * a standard vanilla 6-row {@link ChestMenu}.
 */
public final class CleanupTrashVault {
    public static final int SLOT_COUNT = 54;
    public static final int REQUIRED_PERMISSION_LEVEL = 2;
    public static final String TITLE_LANG_KEY = "serverjanitor.trash.title";
    private static final Component FALLBACK_TITLE = Component.literal("Server Janitor — Trash Vault");

    /**
     * Summary of a trash vault capture pass.
     */
    public record CaptureResult(
            int savedStacks,
            int savedItemCount,
            int ignoredStacks,
            int overflowStacks,
            int occupiedSlots) {
        public static final CaptureResult EMPTY = new CaptureResult(0, 0, 0, 0, 0);
    }

    private static final class VaultContainer extends SimpleContainer {
        private VaultContainer() {
            super(SLOT_COUNT);
        }

        @Override
        public boolean stillValid(Player player) {
            return player != null && player.hasPermissions(REQUIRED_PERMISSION_LEVEL);
        }
    }

    private final VaultContainer container = new VaultContainer();
    private CaptureResult lastCaptureResult = CaptureResult.EMPTY;

    /**
     * Atomically replaces the vault contents with non-ignored stacks from {@code removedStacks}.
     *
     * <p>Merges into matching partial stacks before allocating new slots, capping at {@value #SLOT_COUNT}
     * slots and discarding overflow cleanly without extra allocation.
     */
    public CaptureResult replaceContents(
            @Nullable Collection<ItemStack> removedStacks,
            @Nullable ConfigSnapshot.TrashVaultConfig config) {
        if (config == null || !config.enabled()) {
            clear();
            return CaptureResult.EMPTY;
        }

        ItemStack[] staging = new ItemStack[SLOT_COUNT];
        Arrays.fill(staging, ItemStack.EMPTY);

        int savedStacks = 0;
        int savedItemCount = 0;
        int ignoredStacks = 0;
        int overflowStacks = 0;
        int occupiedSlots = 0;

        if (removedStacks != null) {
            for (ItemStack raw : removedStacks) {
                if (raw == null || raw.isEmpty()) {
                    continue;
                }
                if (isTrashIgnored(raw, config)) {
                    ignoredStacks++;
                    continue;
                }

                int remaining = raw.getCount();
                int maxStack = Math.max(1, raw.getMaxStackSize());
                int inserted = 0;

                // Pass 1: merge into existing partial stacks with identical item and components.
                for (int i = 0; i < SLOT_COUNT && remaining > 0; i++) {
                    ItemStack existing = staging[i];
                    if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, raw)) {
                        int limit = Math.min(maxStack, existing.getMaxStackSize());
                        int space = limit - existing.getCount();
                        if (space > 0) {
                            int toMove = Math.min(remaining, space);
                            existing.grow(toMove);
                            remaining -= toMove;
                            inserted += toMove;
                        }
                    }
                }

                // Pass 2: place remainder into empty slots (splitting if count exceeds maxStack).
                for (int i = 0; i < SLOT_COUNT && remaining > 0; i++) {
                    if (staging[i].isEmpty()) {
                        int toPlace = Math.min(remaining, maxStack);
                        staging[i] = raw.copyWithCount(toPlace);
                        remaining -= toPlace;
                        inserted += toPlace;
                        occupiedSlots++;
                    }
                }

                if (inserted > 0) {
                    savedStacks++;
                    savedItemCount += inserted;
                }
                if (remaining > 0) {
                    overflowStacks++;
                }
            }
        }

        // Update slots in place so any open vanilla ChestMenu stays connected and synchronized.
        for (int i = 0; i < SLOT_COUNT; i++) {
            container.setItem(i, staging[i]);
        }
        container.setChanged();

        CaptureResult result = new CaptureResult(
                savedStacks,
                savedItemCount,
                ignoredStacks,
                overflowStacks,
                occupiedSlots);
        this.lastCaptureResult = result;
        return result;
    }

    public static boolean isTrashIgnored(
            @Nullable ItemStack stack,
            @Nullable ConfigSnapshot.TrashVaultConfig config) {
        if (stack == null || stack.isEmpty() || config == null) {
            return false;
        }
        return config.trashIgnoredItems().matches(stack.getItemHolder());
    }

    public MenuProvider createMenuProvider(@Nullable Component title) {
        Component resolvedTitle = title != null ? title : FALLBACK_TITLE;
        return new SimpleMenuProvider(
                (containerId, playerInventory, player) ->
                        ChestMenu.sixRows(containerId, playerInventory, container),
                resolvedTitle);
    }

    public boolean openFor(@Nullable ServerPlayer player, @Nullable Component title) {
        if (player == null || !player.hasPermissions(REQUIRED_PERMISSION_LEVEL)) {
            return false;
        }
        player.openMenu(createMenuProvider(title));
        return true;
    }

    public boolean openFor(@Nullable ServerPlayer player, @Nullable MessageService messageService) {
        Component title = messageService != null
                ? messageService.format(TITLE_LANG_KEY)
                : FALLBACK_TITLE;
        return openFor(player, title);
    }

    public void clear() {
        container.clearContent();
        container.setChanged();
        this.lastCaptureResult = CaptureResult.EMPTY;
    }

    public Container container() {
        return container;
    }

    public boolean isEmpty() {
        return container.isEmpty();
    }

    public int occupiedSlotCount() {
        int occupied = 0;
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (!container.getItem(i).isEmpty()) {
                occupied++;
            }
        }
        return occupied;
    }

    public CaptureResult lastCaptureResult() {
        return lastCaptureResult;
    }
}
