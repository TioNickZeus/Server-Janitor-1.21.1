package com.tio.serverjanitor.cleanup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * Handles scheduled, selective dominant, and full ground {@link ItemEntity} cleanups.
 *
 * <p>Never loads unloaded chunks, always skips {@code age < 0} immortal/display items, enforces
 * configured item protection rules, and routes eligible removed items to {@link CleanupTrashVault}.
 */
public final class ItemCleanupService {
    public static final String WARNING_LANG_KEY = "serverjanitor.cleanup.items.warning";
    public static final String COMPLETED_LANG_KEY = "serverjanitor.cleanup.items.completed";

    /**
     * Summary of an item cleanup execution.
     */
    public record CleanupResult(
            int scannedEntities,
            int removedEntities,
            int protectedEntities,
            int skippedYoungEntities,
            int skippedImmortalEntities,
            CleanupTrashVault.CaptureResult trashCapture,
            Set<Item> dominantItemsRemoved) {
        public static final CleanupResult EMPTY = new CleanupResult(
                0,
                0,
                0,
                0,
                0,
                CleanupTrashVault.CaptureResult.EMPTY,
                Set.of());
    }

    private enum Eligibility {
        EMPTY,
        IMMORTAL,
        TOO_YOUNG,
        PROTECTED,
        ELIGIBLE
    }

    private final Supplier<ConfigSnapshot> configSupplier;
    private final CleanupTrashVault trashVault;
    private final MessageService messageService;
    @Nullable
    private final IntConsumer warningObserver;
    @Nullable
    private final Consumer<CleanupResult> sweepObserver;

    private long accumulatedMillis;
    private int lastConfiguredIntervalSeconds;
    private final Set<Integer> firedWarnings = new HashSet<>();

    public ItemCleanupService(
            Supplier<ConfigSnapshot> configSupplier,
            CleanupTrashVault trashVault,
            MessageService messageService) {
        this(configSupplier, trashVault, messageService, null, null);
    }

    ItemCleanupService(
            Supplier<ConfigSnapshot> configSupplier,
            CleanupTrashVault trashVault,
            MessageService messageService,
            @Nullable IntConsumer warningObserver,
            @Nullable Consumer<CleanupResult> sweepObserver) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.trashVault = Objects.requireNonNull(trashVault, "trashVault");
        this.messageService = Objects.requireNonNull(messageService, "messageService");
        this.warningObserver = warningObserver;
        this.sweepObserver = sweepObserver;
        this.lastConfiguredIntervalSeconds = currentConfig().itemCleanup().intervalSeconds();
    }

    /**
     * Advances the scheduled item cleanup countdown using a clamped monotonic delta.
     */
    public void tick(@Nullable MinecraftServer server, long deltaMillis) {
        ConfigSnapshot snapshot = currentConfig();
        ConfigSnapshot.ItemCleanupConfig cfg = snapshot.itemCleanup();

        if (!cfg.enabled()) {
            if (accumulatedMillis != 0L
                    || !firedWarnings.isEmpty()
                    || lastConfiguredIntervalSeconds != cfg.intervalSeconds()) {
                resetSchedule(cfg.intervalSeconds());
            }
            return;
        }

        if (lastConfiguredIntervalSeconds != cfg.intervalSeconds()) {
            resetSchedule(cfg.intervalSeconds());
        }

        long safeDelta = TimeSource.clampDelta(deltaMillis, TimeSource.DEFAULT_MAX_TICK_DELTA_MS);
        accumulatedMillis += safeDelta;

        long intervalMillis = cfg.intervalSeconds() * 1_000L;
        if (accumulatedMillis >= intervalMillis) {
            // Reset before sweeping so any unexpected failure never causes a retry storm.
            resetSchedule(cfg.intervalSeconds());
            CleanupResult result = executeScheduledSweep(server, snapshot);
            if (sweepObserver != null) {
                sweepObserver.accept(result);
            }
            return;
        }

        long remainingMillis = intervalMillis - accumulatedMillis;
        int smallestCrossedWarning = -1;
        for (int warningSeconds : cfg.warningSeconds()) {
            if (!firedWarnings.contains(warningSeconds) && remainingMillis <= warningSeconds * 1_000L) {
                firedWarnings.add(warningSeconds);
                if (smallestCrossedWarning < 0 || warningSeconds < smallestCrossedWarning) {
                    smallestCrossedWarning = warningSeconds;
                }
            }
        }

        if (smallestCrossedWarning > 0) {
            messageService.broadcast(
                    server,
                    messageService.formatPrefixed(WARNING_LANG_KEY, Map.of("seconds", smallestCrossedWarning)),
                    true);
            if (warningObserver != null) {
                warningObserver.accept(smallestCrossedWarning);
            }
        }
    }

    /**
     * Synchronizes countdown state when configuration reloads; preserves elapsed progress unless
     * scheduled cleanup was disabled or {@code intervalSeconds} changed.
     */
    public void onConfigReloaded(@Nullable ConfigSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        ConfigSnapshot.ItemCleanupConfig cfg = snapshot.itemCleanup();
        if (!cfg.enabled() || cfg.intervalSeconds() != lastConfiguredIntervalSeconds) {
            resetSchedule(cfg.intervalSeconds());
        }
    }

    public void resetSchedule() {
        resetSchedule(currentConfig().itemCleanup().intervalSeconds());
    }

    private void resetSchedule(int intervalSeconds) {
        this.accumulatedMillis = 0L;
        this.firedWarnings.clear();
        this.lastConfiguredIntervalSeconds = intervalSeconds;
    }

    public boolean isScheduledCleanupEnabled() {
        return currentConfig().itemCleanup().enabled();
    }

    /**
     * @return milliseconds remaining until the next scheduled sweep, or {@code -1} if disabled
     */
    public long remainingMillisUntilNextSweep() {
        ConfigSnapshot.ItemCleanupConfig cfg = currentConfig().itemCleanup();
        if (!cfg.enabled()) {
            return -1L;
        }
        long intervalMillis = cfg.intervalSeconds() * 1_000L;
        return Math.max(0L, intervalMillis - accumulatedMillis);
    }

    /**
     * @return whole seconds (rounded up) until the next scheduled sweep, or {@code -1} if disabled
     */
    public int secondsUntilNextSweep() {
        long remaining = remainingMillisUntilNextSweep();
        if (remaining < 0L) {
            return -1;
        }
        if (remaining == 0L) {
            return 0;
        }
        return (int) ((remaining + 999L) / 1_000L);
    }

    private CleanupResult executeScheduledSweep(@Nullable MinecraftServer server, ConfigSnapshot snapshot) {
        CleanupResult result = cleanAllItems(server, true, true, snapshot);
        messageService.broadcast(
                server,
                messageService.formatPrefixed(
                        COMPLETED_LANG_KEY,
                        Map.of(
                                "count", result.removedEntities(),
                                "saved", result.trashCapture().savedStacks())),
                false);
        if (result.removedEntities() > 0) {
            ServerJanitor.LOGGER.info(
                    "[ServerJanitor] Scheduled item cleanup removed {} item stacks ({} saved to trash vault, {} protected).",
                    result.removedEntities(),
                    result.trashCapture().savedStacks(),
                    result.protectedEntities());
        } else {
            ServerJanitor.LOGGER.debug("[ServerJanitor] Scheduled item cleanup completed with 0 removable item stacks.");
        }
        return result;
    }

    public CleanupResult cleanAllItems(
            @Nullable MinecraftServer server,
            boolean enforceMinAge,
            boolean updateTrashVault) {
        return cleanAllItems(server, enforceMinAge, updateTrashVault, currentConfig());
    }

    private CleanupResult cleanAllItems(
            @Nullable MinecraftServer server,
            boolean enforceMinAge,
            boolean updateTrashVault,
            ConfigSnapshot snapshot) {
        if (server == null) {
            if (updateTrashVault) {
                trashVault.replaceContents(List.of(), snapshot.trashVault());
            }
            return CleanupResult.EMPTY;
        }

        long minAgeTicks = (long) snapshot.itemCleanup().minItemAgeSeconds() * 20L;
        boolean collectForVault = updateTrashVault && snapshot.trashVault().enabled();
        List<ItemStack> removedStacks = collectForVault ? new ArrayList<>() : List.of();

        int scanned = 0;
        int removed = 0;
        int protectedCount = 0;
        int skippedYoung = 0;
        int skippedImmortal = 0;

        for (ServerLevel level : server.getAllLevels()) {
            if (isDimensionIgnored(level.dimension().location(), snapshot.general())) {
                continue;
            }
            List<? extends ItemEntity> entities = level.getEntities(
                    EntityType.ITEM,
                    entity -> entity.isAlive() && !entity.isRemoved());
            for (ItemEntity entity : entities) {
                Eligibility eligibility = classifyEntity(
                        entity,
                        enforceMinAge,
                        minAgeTicks,
                        snapshot.itemProtection());
                switch (eligibility) {
                    case EMPTY -> {
                        // Nothing to count or clean.
                    }
                    case IMMORTAL -> {
                        scanned++;
                        skippedImmortal++;
                    }
                    case TOO_YOUNG -> {
                        scanned++;
                        skippedYoung++;
                    }
                    case PROTECTED -> {
                        scanned++;
                        protectedCount++;
                    }
                    case ELIGIBLE -> {
                        scanned++;
                        if (collectForVault) {
                            removedStacks.add(entity.getItem().copy());
                        }
                        entity.discard();
                        removed++;
                    }
                }
            }
        }

        CleanupTrashVault.CaptureResult capture = updateTrashVault
                ? trashVault.replaceContents(removedStacks, snapshot.trashVault())
                : CleanupTrashVault.CaptureResult.EMPTY;

        return new CleanupResult(
                scanned,
                removed,
                protectedCount,
                skippedYoung,
                skippedImmortal,
                capture,
                Set.of());
    }

    /**
     * Removes only dominant eligible ground {@link ItemEntity} types; never wipes blindly when
     * no item type meets dominance thresholds and leaves {@link CleanupTrashVault} untouched.
     */
    public CleanupResult cleanDominantItems(
            @Nullable MinecraftServer server,
            boolean enforceMinAge,
            boolean updateTrashVault) {
        ConfigSnapshot snapshot = currentConfig();
        if (server == null) {
            return CleanupResult.EMPTY;
        }

        long minAgeTicks = (long) snapshot.itemCleanup().minItemAgeSeconds() * 20L;
        List<ItemEntity> eligibleEntities = new ArrayList<>();
        Map<Item, Integer> countsByItem = new HashMap<>();

        int scanned = 0;
        int protectedCount = 0;
        int skippedYoung = 0;
        int skippedImmortal = 0;

        for (ServerLevel level : server.getAllLevels()) {
            if (isDimensionIgnored(level.dimension().location(), snapshot.general())) {
                continue;
            }
            List<? extends ItemEntity> entities = level.getEntities(
                    EntityType.ITEM,
                    entity -> entity.isAlive() && !entity.isRemoved());
            for (ItemEntity entity : entities) {
                Eligibility eligibility = classifyEntity(
                        entity,
                        enforceMinAge,
                        minAgeTicks,
                        snapshot.itemProtection());
                switch (eligibility) {
                    case EMPTY -> {
                        // Nothing to count or clean.
                    }
                    case IMMORTAL -> {
                        scanned++;
                        skippedImmortal++;
                    }
                    case TOO_YOUNG -> {
                        scanned++;
                        skippedYoung++;
                    }
                    case PROTECTED -> {
                        scanned++;
                        protectedCount++;
                    }
                    case ELIGIBLE -> {
                        scanned++;
                        eligibleEntities.add(entity);
                        countsByItem.merge(entity.getItem().getItem(), 1, Integer::sum);
                    }
                }
            }
        }

        Set<Item> dominant = findDominantKeys(
                countsByItem,
                snapshot.emergency().dominantMinEntities(),
                snapshot.emergency().dominantMinSharePercent());
        if (dominant.isEmpty()) {
            return new CleanupResult(
                    scanned,
                    0,
                    protectedCount,
                    skippedYoung,
                    skippedImmortal,
                    CleanupTrashVault.CaptureResult.EMPTY,
                    Set.of());
        }

        boolean collectForVault = updateTrashVault && snapshot.trashVault().enabled();
        List<ItemStack> removedStacks = collectForVault ? new ArrayList<>() : List.of();
        int removed = 0;

        for (ItemEntity entity : eligibleEntities) {
            if (!entity.isAlive() || entity.isRemoved()) {
                continue;
            }
            ItemStack stack = entity.getItem();
            if (!stack.isEmpty() && dominant.contains(stack.getItem())) {
                if (collectForVault) {
                    removedStacks.add(stack.copy());
                }
                entity.discard();
                removed++;
            }
        }

        CleanupTrashVault.CaptureResult capture = updateTrashVault
                ? trashVault.replaceContents(removedStacks, snapshot.trashVault())
                : CleanupTrashVault.CaptureResult.EMPTY;

        return new CleanupResult(
                scanned,
                removed,
                protectedCount,
                skippedYoung,
                skippedImmortal,
                capture,
                dominant);
    }

    public CleanupResult cleanEmergencyDominantItems(@Nullable MinecraftServer server) {
        ConfigSnapshot snapshot = currentConfig();
        return cleanDominantItems(
                server,
                false,
                snapshot.trashVault().captureEmergencySelective());
    }

    public static boolean isDimensionIgnored(
            @Nullable ResourceLocation dimensionId,
            @Nullable ConfigSnapshot.GeneralConfig generalConfig) {
        return dimensionId != null
                && generalConfig != null
                && generalConfig.ignoredDimensions().contains(dimensionId);
    }

    public static boolean isEligibleForRemoval(
            @Nullable ItemStack stack,
            int itemAgeTicks,
            boolean enforceMinAge,
            @Nullable ConfigSnapshot.ItemCleanupConfig cleanupConfig,
            @Nullable ConfigSnapshot.ItemProtectionConfig protectionConfig) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (itemAgeTicks < 0) {
            return false;
        }
        long minAgeTicks = cleanupConfig == null ? 0L : (long) cleanupConfig.minItemAgeSeconds() * 20L;
        if (enforceMinAge && itemAgeTicks < minAgeTicks) {
            return false;
        }
        return !isProtected(stack, protectionConfig);
    }

    public static boolean isProtected(
            @Nullable ItemStack stack,
            @Nullable ConfigSnapshot.ItemProtectionConfig config) {
        if (stack == null || stack.isEmpty() || config == null) {
            return false;
        }
        if (config.protectedItems().matches(stack.getItemHolder())) {
            return true;
        }
        if (config.protectRenamedItems() && stack.has(DataComponents.CUSTOM_NAME)) {
            return true;
        }
        if (config.protectEnchantedItems() && isEnchantedStack(stack)) {
            return true;
        }
        if (config.protectNonEmptyContainers() && hasNonEmptyContainerContents(stack)) {
            return true;
        }
        return false;
    }

    public static boolean isEnchantedStack(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (stack.isEnchanted()) {
            return true;
        }
        ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
        return stored != null && !stored.isEmpty();
    }

    public static boolean hasNonEmptyContainerContents(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null && container.nonEmptyItems().iterator().hasNext()) {
            return true;
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        return bundle != null && !bundle.isEmpty();
    }

    public static <K> Set<K> findDominantKeys(
            @Nullable Map<K, Integer> countsByKey,
            int dominantMinEntities,
            int dominantMinSharePercent) {
        if (countsByKey == null || countsByKey.isEmpty()) {
            return Set.of();
        }
        long total = 0L;
        for (Integer count : countsByKey.values()) {
            if (count != null && count > 0) {
                total += count;
            }
        }
        if (total <= 0L) {
            return Set.of();
        }

        Set<K> dominant = new LinkedHashSet<>();
        for (Map.Entry<K, Integer> entry : countsByKey.entrySet()) {
            Integer count = entry.getValue();
            if (count == null || count <= 0) {
                continue;
            }
            double sharePercent = (count * 100.0) / total;
            if (count >= dominantMinEntities || sharePercent >= dominantMinSharePercent) {
                dominant.add(entry.getKey());
            }
        }
        return Set.copyOf(dominant);
    }

    private static Eligibility classifyEntity(
            ItemEntity entity,
            boolean enforceMinAge,
            long minAgeTicks,
            ConfigSnapshot.ItemProtectionConfig protectionConfig) {
        ItemStack stack = entity.getItem();
        if (stack.isEmpty()) {
            return Eligibility.EMPTY;
        }
        int age = entity.getAge();
        if (age < 0) {
            return Eligibility.IMMORTAL;
        }
        if (enforceMinAge && age < minAgeTicks) {
            return Eligibility.TOO_YOUNG;
        }
        if (isProtected(stack, protectionConfig)) {
            return Eligibility.PROTECTED;
        }
        return Eligibility.ELIGIBLE;
    }

    private ConfigSnapshot currentConfig() {
        ConfigSnapshot snapshot = configSupplier.get();
        return snapshot != null ? snapshot : ConfigSnapshot.DEFAULTS;
    }
}
