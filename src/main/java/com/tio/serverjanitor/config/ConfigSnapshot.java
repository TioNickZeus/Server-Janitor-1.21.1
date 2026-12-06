package com.tio.serverjanitor.config;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import com.tio.serverjanitor.ServerJanitor;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;

/**
 * Immutable, pre-compiled snapshot of {@link JanitorConfig}.
 *
 * <p>Tick loops and event handlers read only from this snapshot so they never perform
 * {@code ConfigValue#get()} calls or rule parsing during gameplay.
 */
public record ConfigSnapshot(
        GeneralConfig general,
        ItemCleanupConfig itemCleanup,
        ItemProtectionConfig itemProtection,
        TrashVaultConfig trashVault,
        EntityCleanupConfig entityCleanup,
        EmergencyConfig emergency,
        LagAlertsConfig lagAlerts,
        VillagerLimitConfig villagerLimit) {

    public static final Pattern LANGUAGE_PATTERN = Pattern.compile("^[a-z0-9_-]{2,32}$");
    public static final String DEFAULT_LANGUAGE = "en_us";

    public static final List<Integer> DEFAULT_WARNING_SECONDS = List.of(60, 30, 10, 5, 3, 2, 1);
    public static final List<String> DEFAULT_PROTECTED_ITEMS = List.of("#minecraft:shulker_boxes");

    public static final List<String> DEFAULT_TRASH_IGNORED_ITEMS = List.of(
            "minecraft:cobblestone",
            "minecraft:cobbled_deepslate",
            "minecraft:dirt",
            "minecraft:coarse_dirt",
            "minecraft:gravel",
            "minecraft:sand",
            "minecraft:red_sand",
            "minecraft:netherrack",
            "minecraft:andesite",
            "minecraft:diorite",
            "minecraft:granite",
            "minecraft:tuff",
            "minecraft:deepslate",
            "minecraft:stone",
            "minecraft:rotten_flesh",
            "minecraft:bone",
            "minecraft:string",
            "minecraft:arrow",
            "minecraft:wheat_seeds",
            "minecraft:kelp",
            "minecraft:bamboo");

    public static final List<String> DEFAULT_NEVER_REMOVE_ENTITIES = List.of(
            "minecraft:villager",
            "minecraft:armor_stand",
            "minecraft:item_frame",
            "minecraft:glow_item_frame");

    public static final List<String> DEFAULT_WHITELISTED_ENTITIES = List.of(
            "minecraft:zombie",
            "minecraft:husk",
            "minecraft:drowned",
            "minecraft:skeleton",
            "minecraft:stray",
            "minecraft:bogged",
            "minecraft:creeper",
            "minecraft:spider",
            "minecraft:cave_spider",
            "minecraft:enderman",
            "minecraft:witch",
            "minecraft:slime",
            "minecraft:phantom",
            "minecraft:silverfish",
            "minecraft:zombified_piglin",
            "minecraft:magma_cube",
            "minecraft:blaze");

    public static final ConfigSnapshot DEFAULTS = fromRaw(
            DEFAULT_LANGUAGE,
            List.of(),
            BroadcastChannel.CHAT,
            true,
            true,
            300,
            DEFAULT_WARNING_SECONDS,
            15,
            DEFAULT_PROTECTED_ITEMS,
            true,
            true,
            true,
            true,
            false,
            DEFAULT_TRASH_IGNORED_ITEMS,
            true,
            600,
            true,
            DEFAULT_NEVER_REMOVE_ENTITIES,
            DEFAULT_WHITELISTED_ENTITIES,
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

    public enum BroadcastChannel {
        CHAT,
        ACTION_BAR,
        BOTH
    }

    public enum VillagerLimitMode {
        RADIUS,
        CHUNK
    }

    public record GeneralConfig(
            String language,
            Set<ResourceLocation> ignoredDimensions,
            BroadcastChannel broadcastChannel,
            boolean playWarningSounds) {}

    public record ItemCleanupConfig(
            boolean enabled,
            int intervalSeconds,
            List<Integer> warningSeconds,
            int minItemAgeSeconds) {}

    public record ItemProtectionConfig(
            ResourceMatcher<Item> protectedItems,
            boolean protectRenamedItems,
            boolean protectEnchantedItems,
            boolean protectNonEmptyContainers) {}

    public record TrashVaultConfig(
            boolean enabled,
            boolean captureEmergencySelective,
            ResourceMatcher<Item> trashIgnoredItems) {}

    public record EntityCleanupConfig(
            boolean enabled,
            int periodicIntervalSeconds,
            boolean protectPersistenceRequired,
            ResourceMatcher<EntityType<?>> neverRemoveEntities,
            ResourceMatcher<EntityType<?>> whitelistedEntities) {}

    public record EmergencyConfig(
            boolean enabled,
            double msptThreshold,
            int sustainedSeconds,
            int itemEntityThreshold,
            int minItemsForMsptTrigger,
            int cooldownSeconds,
            int dominantMinEntities,
            int dominantMinSharePercent,
            int fallbackDelaySeconds,
            int staffAckGraceSeconds,
            boolean emergencyChunkCapEnabled,
            int chunkCapTriggerCount,
            int chunkCapKeepCount) {}

    public record LagAlertsConfig(
            boolean enabled,
            int scanIntervalSeconds,
            int chunkEntityAlertThreshold,
            int alertCooldownSeconds) {}

    public record VillagerLimitConfig(
            boolean enabled,
            VillagerLimitMode mode,
            int maxVillagers,
            int radiusBlocks,
            boolean allowNaturalWorldgen,
            boolean notifyNearbyPlayers) {}

    public static String sanitizeLanguage(String rawLanguage) {
        if (rawLanguage == null) {
            return DEFAULT_LANGUAGE;
        }
        String normalized = rawLanguage.trim().toLowerCase(Locale.ROOT);
        if (LANGUAGE_PATTERN.matcher(normalized).matches()) {
            return normalized;
        }
        return DEFAULT_LANGUAGE;
    }

    public static ConfigSnapshot fromConfig(JanitorConfig config) {
        if (config == null || !JanitorConfig.SPEC.isLoaded()) {
            return DEFAULTS;
        }
        return fromRaw(
                config.language.get(),
                castStringList(config.ignoredDimensions.get()),
                config.broadcastChannel.get(),
                config.playWarningSounds.get(),
                config.itemCleanupEnabled.get(),
                config.itemCleanupIntervalSeconds.get(),
                castIntList(config.itemCleanupWarningSeconds.get()),
                config.minItemAgeSeconds.get(),
                castStringList(config.protectedItems.get()),
                config.protectRenamedItems.get(),
                config.protectEnchantedItems.get(),
                config.protectNonEmptyContainers.get(),
                config.trashVaultEnabled.get(),
                config.captureEmergencySelective.get(),
                castStringList(config.trashIgnoredItems.get()),
                config.entityCleanupEnabled.get(),
                config.entityPeriodicIntervalSeconds.get(),
                config.protectPersistenceRequired.get(),
                castStringList(config.neverRemoveEntities.get()),
                castStringList(config.whitelistedEntities.get()),
                config.emergencyEnabled.get(),
                config.msptThreshold.get(),
                config.sustainedSeconds.get(),
                config.itemEntityThreshold.get(),
                config.minItemsForMsptTrigger.get(),
                config.emergencyCooldownSeconds.get(),
                config.dominantMinEntities.get(),
                config.dominantMinSharePercent.get(),
                config.fallbackDelaySeconds.get(),
                config.staffAckGraceSeconds.get(),
                config.emergencyChunkCapEnabled.get(),
                config.chunkCapTriggerCount.get(),
                config.chunkCapKeepCount.get(),
                config.lagAlertsEnabled.get(),
                config.scanIntervalSeconds.get(),
                config.chunkEntityAlertThreshold.get(),
                config.alertCooldownSeconds.get(),
                config.villagerLimitEnabled.get(),
                config.villagerLimitMode.get(),
                config.maxVillagers.get(),
                config.villagerRadiusBlocks.get(),
                config.allowNaturalWorldgen.get(),
                config.notifyNearbyPlayers.get());
    }

    public static ConfigSnapshot fromRaw(
            String language,
            Collection<String> ignoredDimensions,
            BroadcastChannel broadcastChannel,
            boolean playWarningSounds,
            boolean itemCleanupEnabled,
            int itemCleanupIntervalSeconds,
            Collection<? extends Integer> warningSeconds,
            int minItemAgeSeconds,
            Collection<String> protectedItems,
            boolean protectRenamedItems,
            boolean protectEnchantedItems,
            boolean protectNonEmptyContainers,
            boolean trashVaultEnabled,
            boolean captureEmergencySelective,
            Collection<String> trashIgnoredItems,
            boolean entityCleanupEnabled,
            int entityPeriodicIntervalSeconds,
            boolean protectPersistenceRequired,
            Collection<String> neverRemoveEntities,
            Collection<String> whitelistedEntities,
            boolean emergencyEnabled,
            double msptThreshold,
            int sustainedSeconds,
            int itemEntityThreshold,
            int minItemsForMsptTrigger,
            int emergencyCooldownSeconds,
            int dominantMinEntities,
            int dominantMinSharePercent,
            int fallbackDelaySeconds,
            int staffAckGraceSeconds,
            boolean emergencyChunkCapEnabled,
            int chunkCapTriggerCount,
            int chunkCapKeepCount,
            boolean lagAlertsEnabled,
            int scanIntervalSeconds,
            int chunkEntityAlertThreshold,
            int alertCooldownSeconds,
            boolean villagerLimitEnabled,
            VillagerLimitMode villagerLimitMode,
            int maxVillagers,
            int villagerRadiusBlocks,
            boolean allowNaturalWorldgen,
            boolean notifyNearbyPlayers) {

        int safeInterval = Math.max(30, itemCleanupIntervalSeconds);
        int safeTriggerCap = Math.max(1, chunkCapTriggerCount);
        int safeKeepCap = Math.max(1, Math.min(chunkCapKeepCount, safeTriggerCap));

        GeneralConfig general = new GeneralConfig(
                sanitizeLanguage(language),
                parseDimensionIds(ignoredDimensions),
                Objects.requireNonNullElse(broadcastChannel, BroadcastChannel.CHAT),
                playWarningSounds);

        ItemCleanupConfig itemCleanup = new ItemCleanupConfig(
                itemCleanupEnabled,
                safeInterval,
                compileWarningSeconds(warningSeconds, safeInterval),
                Math.max(0, minItemAgeSeconds));

        ItemProtectionConfig itemProtection = new ItemProtectionConfig(
                ResourceMatcher.compile(Registries.ITEM, protectedItems),
                protectRenamedItems,
                protectEnchantedItems,
                protectNonEmptyContainers);

        TrashVaultConfig trashVault = new TrashVaultConfig(
                trashVaultEnabled,
                captureEmergencySelective,
                ResourceMatcher.compile(Registries.ITEM, trashIgnoredItems));

        EntityCleanupConfig entityCleanup = new EntityCleanupConfig(
                entityCleanupEnabled,
                Math.max(60, entityPeriodicIntervalSeconds),
                protectPersistenceRequired,
                ResourceMatcher.compile(Registries.ENTITY_TYPE, neverRemoveEntities),
                ResourceMatcher.compile(Registries.ENTITY_TYPE, whitelistedEntities));

        EmergencyConfig emergency = new EmergencyConfig(
                emergencyEnabled,
                msptThreshold,
                Math.max(1, sustainedSeconds),
                Math.max(1, itemEntityThreshold),
                Math.max(1, minItemsForMsptTrigger),
                Math.max(1, emergencyCooldownSeconds),
                Math.max(1, dominantMinEntities),
                Math.max(1, Math.min(100, dominantMinSharePercent)),
                Math.max(1, fallbackDelaySeconds),
                Math.max(1, staffAckGraceSeconds),
                emergencyChunkCapEnabled,
                safeTriggerCap,
                safeKeepCap);

        LagAlertsConfig lagAlerts = new LagAlertsConfig(
                lagAlertsEnabled,
                Math.max(1, scanIntervalSeconds),
                Math.max(1, chunkEntityAlertThreshold),
                Math.max(1, alertCooldownSeconds));

        VillagerLimitConfig villagerLimit = new VillagerLimitConfig(
                villagerLimitEnabled,
                Objects.requireNonNullElse(villagerLimitMode, VillagerLimitMode.RADIUS),
                Math.max(1, maxVillagers),
                Math.max(1, villagerRadiusBlocks),
                allowNaturalWorldgen,
                notifyNearbyPlayers);

        return new ConfigSnapshot(
                general,
                itemCleanup,
                itemProtection,
                trashVault,
                entityCleanup,
                emergency,
                lagAlerts,
                villagerLimit);
    }

    private static Set<ResourceLocation> parseDimensionIds(Collection<String> rawDimensions) {
        if (rawDimensions == null || rawDimensions.isEmpty()) {
            return Set.of();
        }
        Set<ResourceLocation> parsedIds = new LinkedHashSet<>();
        for (String raw : rawDimensions) {
            String normalized = ResourceMatcher.normalizeRule(raw);
            if (normalized.isEmpty() || normalized.endsWith(":")) {
                ServerJanitor.LOGGER.warn("[ServerJanitor] Ignoring invalid dimension ID '{}'", raw);
                continue;
            }
            ResourceLocation id = ResourceLocation.tryParse(normalized);
            if (id == null || id.getPath().isEmpty()) {
                ServerJanitor.LOGGER.warn("[ServerJanitor] Ignoring invalid dimension ID '{}'", raw);
                continue;
            }
            parsedIds.add(id);
        }
        return Set.copyOf(parsedIds);
    }

    private static List<Integer> compileWarningSeconds(
            Collection<? extends Integer> rawWarnings,
            int intervalSeconds) {
        if (rawWarnings == null || rawWarnings.isEmpty()) {
            return List.of();
        }
        return rawWarnings.stream()
                .filter(Objects::nonNull)
                .map(Integer::intValue)
                .filter(seconds -> seconds > 0 && seconds < intervalSeconds)
                .distinct()
                .sorted(Comparator.reverseOrder())
                .toList();
    }

    private static List<String> castStringList(List<? extends String> raw) {
        return raw.stream().map(String.class::cast).toList();
    }

    private static List<Integer> castIntList(List<? extends Integer> raw) {
        return raw.stream().map(Integer.class::cast).toList();
    }
}
