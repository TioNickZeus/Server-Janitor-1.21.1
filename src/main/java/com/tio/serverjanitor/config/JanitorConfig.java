package com.tio.serverjanitor.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.apache.commons.lang3.tuple.Pair;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Common TOML configuration specification ({@code config/serverjanitor-common.toml})
 * and thread-safe {@link ConfigSnapshot} publisher.
 */
public final class JanitorConfig {
    public static final JanitorConfig INSTANCE;
    public static final ModConfigSpec SPEC;

    private static final Object MUTATION_LOCK = new Object();
    private static volatile ConfigSnapshot currentSnapshot = ConfigSnapshot.DEFAULTS;

    static {
        Pair<JanitorConfig, ModConfigSpec> pair =
                new ModConfigSpec.Builder().configure(JanitorConfig::new);
        INSTANCE = pair.getLeft();
        SPEC = pair.getRight();
    }

    // general
    final ModConfigSpec.ConfigValue<String> language;
    final ModConfigSpec.ConfigValue<List<? extends String>> ignoredDimensions;
    final ModConfigSpec.EnumValue<BroadcastChannel> broadcastChannel;
    final ModConfigSpec.BooleanValue playWarningSounds;

    // item_cleanup
    final ModConfigSpec.BooleanValue itemCleanupEnabled;
    final ModConfigSpec.IntValue itemCleanupIntervalSeconds;
    final ModConfigSpec.ConfigValue<List<? extends Integer>> itemCleanupWarningSeconds;
    final ModConfigSpec.IntValue minItemAgeSeconds;

    // item_protection
    final ModConfigSpec.ConfigValue<List<? extends String>> protectedItems;
    final ModConfigSpec.BooleanValue protectRenamedItems;
    final ModConfigSpec.BooleanValue protectEnchantedItems;
    final ModConfigSpec.BooleanValue protectNonEmptyContainers;

    // trash_vault
    final ModConfigSpec.BooleanValue trashVaultEnabled;
    final ModConfigSpec.BooleanValue captureEmergencySelective;
    final ModConfigSpec.ConfigValue<List<? extends String>> trashIgnoredItems;

    // entity_cleanup
    final ModConfigSpec.BooleanValue entityCleanupEnabled;
    final ModConfigSpec.IntValue entityPeriodicIntervalSeconds;
    final ModConfigSpec.BooleanValue protectPersistenceRequired;
    final ModConfigSpec.ConfigValue<List<? extends String>> neverRemoveEntities;
    final ModConfigSpec.ConfigValue<List<? extends String>> whitelistedEntities;

    // emergency
    final ModConfigSpec.BooleanValue emergencyEnabled;
    final ModConfigSpec.DoubleValue msptThreshold;
    final ModConfigSpec.IntValue sustainedSeconds;
    final ModConfigSpec.IntValue itemEntityThreshold;
    final ModConfigSpec.IntValue minItemsForMsptTrigger;
    final ModConfigSpec.IntValue emergencyCooldownSeconds;
    final ModConfigSpec.IntValue dominantMinEntities;
    final ModConfigSpec.IntValue dominantMinSharePercent;
    final ModConfigSpec.IntValue fallbackDelaySeconds;
    final ModConfigSpec.IntValue staffAckGraceSeconds;
    final ModConfigSpec.BooleanValue emergencyChunkCapEnabled;
    final ModConfigSpec.IntValue chunkCapTriggerCount;
    final ModConfigSpec.IntValue chunkCapKeepCount;

    // lag_alerts
    final ModConfigSpec.BooleanValue lagAlertsEnabled;
    final ModConfigSpec.IntValue scanIntervalSeconds;
    final ModConfigSpec.IntValue chunkEntityAlertThreshold;
    final ModConfigSpec.IntValue alertCooldownSeconds;

    // villager_limit
    final ModConfigSpec.BooleanValue villagerLimitEnabled;
    final ModConfigSpec.EnumValue<VillagerLimitMode> villagerLimitMode;
    final ModConfigSpec.IntValue maxVillagers;
    final ModConfigSpec.IntValue villagerRadiusBlocks;
    final ModConfigSpec.BooleanValue allowNaturalWorldgen;
    final ModConfigSpec.BooleanValue notifyNearbyPlayers;

    public enum MutationResult {
        ADDED,
        ALREADY_PRESENT,
        REMOVED,
        NOT_FOUND,
        INVALID_RULE,
        CONFIG_NOT_LOADED
    }

    private JanitorConfig(ModConfigSpec.Builder builder) {
        builder.push("general");
        language = builder
                .comment("Language file in config/serverjanitor/lang/<lang>.json (e.g. en_us, pt_br).")
                .define("language", ConfigSnapshot.DEFAULT_LANGUAGE, JanitorConfig::isValidLanguageEntry);
        ignoredDimensions = builder
                .comment("Dimension IDs skipped by item/entity cleanups and lag scans (e.g. minecraft:the_end).")
                .defineListAllowEmpty(
                        "ignoredDimensions",
                        List.of(),
                        () -> "minecraft:overworld",
                        JanitorConfig::isValidDimensionEntry);
        broadcastChannel = builder
                .comment("Channel used for player-facing scheduled cleanup announcements: CHAT, ACTION_BAR, or BOTH.")
                .defineEnum("broadcastChannel", BroadcastChannel.CHAT);
        playWarningSounds = builder
                .comment("Plays subtle vanilla notify sounds on scheduled warnings and staff alerts.")
                .define("playWarningSounds", true);
        builder.pop();

        builder.push("item_cleanup");
        itemCleanupEnabled = builder
                .comment("Enables scheduled ground item cleanup.")
                .define("enabled", true);
        itemCleanupIntervalSeconds = builder
                .comment("Seconds between scheduled ground item sweeps (monotonic real time).")
                .defineInRange("intervalSeconds", 300, 30, 86400);
        itemCleanupWarningSeconds = builder
                .comment("Countdown warning marks (in seconds before sweep).")
                .defineListAllowEmpty(
                        "warningSeconds",
                        ConfigSnapshot.DEFAULT_WARNING_SECONDS,
                        () -> 10,
                        JanitorConfig::isPositiveIntegerEntry);
        minItemAgeSeconds = builder
                .comment("Minimum age in seconds before a dropped ItemEntity is eligible for cleanup. Immortal items (age < 0) are always protected.")
                .defineInRange("minItemAgeSeconds", 15, 0, 3600);
        builder.pop();

        builder.push("item_protection");
        protectedItems = builder
                .comment("Item rules never removed by cleanup. Supports exact ID (minecraft:nether_star), wildcard (modid:*), or tag (#minecraft:shulker_boxes).")
                .defineListAllowEmpty(
                        "protectedItems",
                        ConfigSnapshot.DEFAULT_PROTECTED_ITEMS,
                        () -> "minecraft:nether_star",
                        JanitorConfig::isValidResourceRuleEntry);
        protectRenamedItems = builder
                .comment("Protects ground items with a custom anvil/renamed name (CUSTOM_NAME).")
                .define("protectRenamedItems", true);
        protectEnchantedItems = builder
                .comment("Protects enchanted ground items.")
                .define("protectEnchantedItems", true);
        protectNonEmptyContainers = builder
                .comment("Protects container items carrying non-empty contents (e.g. filled shulker boxes).")
                .define("protectNonEmptyContainers", true);
        builder.pop();

        builder.push("trash_vault");
        trashVaultEnabled = builder
                .comment("Captures non-ignored items from the latest scheduled/fallback cleanup into a 54-slot RAM vault viewable by OPs (/janitor trash).")
                .define("enabled", true);
        captureEmergencySelective = builder
                .comment("When false, dominant selective emergency sweeps skip the trash vault so farm clutter does not overwrite valuable drops.")
                .define("captureEmergencySelective", false);
        trashIgnoredItems = builder
                .comment("Common bulk items discarded directly instead of occupying trash vault slots.")
                .defineListAllowEmpty(
                        "trashIgnoredItems",
                        ConfigSnapshot.DEFAULT_TRASH_IGNORED_ITEMS,
                        () -> "minecraft:cobblestone",
                        JanitorConfig::isValidResourceRuleEntry);
        builder.pop();

        builder.push("entity_cleanup");
        entityCleanupEnabled = builder
                .comment("Enables scheduled and on-demand whitelisted entity cleanup.")
                .define("enabled", true);
        entityPeriodicIntervalSeconds = builder
                .comment("Seconds between periodic whitelisted entity sweeps.")
                .defineInRange("periodicIntervalSeconds", 600, 60, 86400);
        protectPersistenceRequired = builder
                .comment("Skips mobs with PersistenceRequired set during periodic/whitelisted cleanups.")
                .define("protectPersistenceRequired", true);
        neverRemoveEntities = builder
                .comment("Hard protection entity rules checked everywhere, including Strategy B chunk cap.")
                .defineListAllowEmpty(
                        "neverRemoveEntities",
                        ConfigSnapshot.DEFAULT_NEVER_REMOVE_ENTITIES,
                        () -> "minecraft:villager",
                        JanitorConfig::isValidResourceRuleEntry);
        whitelistedEntities = builder
                .comment("Explicit entity rules eligible for automatic/periodic cleanup (excludes zombie_villager and ghast by default).")
                .defineListAllowEmpty(
                        "whitelistedEntities",
                        ConfigSnapshot.DEFAULT_WHITELISTED_ENTITIES,
                        () -> "minecraft:zombie",
                        JanitorConfig::isValidResourceRuleEntry);
        builder.pop();

        builder.push("emergency");
        emergencyEnabled = builder
                .comment("Enables selective emergency cleanup, staff escalation alerts, and Strategy B fallback.")
                .define("enabled", true);
        msptThreshold = builder
                .comment("Native server MSPT threshold that triggers sustained emergency evaluation.")
                .defineInRange("msptThreshold", 50.0, 20.0, 500.0);
        sustainedSeconds = builder
                .comment("Consecutive seconds above msptThreshold before emergency escalation triggers.")
                .defineInRange("sustainedSeconds", 6, 2, 60);
        itemEntityThreshold = builder
                .comment("Loaded ground ItemEntity stack threshold triggering emergency item evaluation.")
                .defineInRange("itemEntityThreshold", 500, 50, 10000);
        minItemsForMsptTrigger = builder
                .comment("Minimum loaded ItemEntity stacks required for MSPT-driven selective item cleanup.")
                .defineInRange("minItemsForMsptTrigger", 100, 10, 5000);
        emergencyCooldownSeconds = builder
                .comment("Minimum cooldown seconds between emergency cleanups to prevent loops.")
                .defineInRange("cooldownSeconds", 45, 10, 600);
        dominantMinEntities = builder
                .comment("Minimum ItemEntity stacks of one Item type to qualify as dominant during selective cleanup.")
                .defineInRange("dominantMinEntities", 50, 5, 5000);
        dominantMinSharePercent = builder
                .comment("Minimum percentage share of eligible ground ItemEntity stacks to qualify as dominant.")
                .defineInRange("dominantMinSharePercent", 20, 5, 100);
        fallbackDelaySeconds = builder
                .comment("Escalation delay in seconds before Strategy B runs if no OP acknowledges.")
                .defineInRange("fallbackDelaySeconds", 60, 15, 600);
        staffAckGraceSeconds = builder
                .comment("Extended grace seconds granted when an OP clicks [Teleport] or runs /janitor ack.")
                .defineInRange("staffAckGraceSeconds", 120, 30, 1800);
        emergencyChunkCapEnabled = builder
                .comment("Enables Strategy B per-chunk same-type entity excess trimming during 60s fallback.")
                .define("emergencyChunkCapEnabled", true);
        chunkCapTriggerCount = builder
                .comment("Same-type entities in a single chunk required to trigger Strategy B excess trimming.")
                .defineInRange("chunkCapTriggerCount", 100, 20, 5000);
        chunkCapKeepCount = builder
                .comment("Entities preserved per chunk after Strategy B excess trimming (clamped <= chunkCapTriggerCount).")
                .defineInRange("chunkCapKeepCount", 30, 5, 1000);
        builder.pop();

        builder.push("lag_alerts");
        lagAlertsEnabled = builder
                .comment("Enables chunk hotspot scans and OP (level >= 2) staff alerts.")
                .define("enabled", true);
        scanIntervalSeconds = builder
                .comment("Interval in seconds between entity/item hotspot scans.")
                .defineInRange("scanIntervalSeconds", 5, 2, 60);
        chunkEntityAlertThreshold = builder
                .comment("Loaded non-player entities in a chunk required to trigger a hotspot alert.")
                .defineInRange("chunkEntityAlertThreshold", 80, 15, 2000);
        alertCooldownSeconds = builder
                .comment("Cooldown in seconds between repeated hotspot alerts.")
                .defineInRange("alertCooldownSeconds", 60, 10, 1800);
        builder.pop();

        builder.push("villager_limit");
        villagerLimitEnabled = builder
                .comment("Opt-in prevent-only villager density limiter (disabled by default to avoid overlap with ServerCore).")
                .define("enabled", false);
        villagerLimitMode = builder
                .comment("Counting mode: RADIUS (spherical radiusBlocks) or CHUNK.")
                .defineEnum("mode", VillagerLimitMode.RADIUS);
        maxVillagers = builder
                .comment("Maximum villagers allowed in the target radius or chunk before new spawns/breeding/curing are blocked.")
                .defineInRange("maxVillagers", 20, 1, 500);
        villagerRadiusBlocks = builder
                .comment("Spherical radius in blocks used when villager_limit.mode = RADIUS.")
                .defineInRange("radiusBlocks", 32, 4, 256);
        allowNaturalWorldgen = builder
                .comment("Allows natural village worldgen/structure spawns even if local density is high.")
                .define("allowNaturalWorldgen", true);
        notifyNearbyPlayers = builder
                .comment("Sends an Action Bar notice to nearby players when villager breeding/conversion/spawn is blocked.")
                .define("notifyNearbyPlayers", true);
        builder.pop();
    }

    public static ConfigSnapshot snapshot() {
        if (!SPEC.isLoaded()) {
            return ConfigSnapshot.DEFAULTS;
        }
        return currentSnapshot;
    }

    public static ConfigSnapshot refreshSnapshot() {
        if (!SPEC.isLoaded()) {
            currentSnapshot = ConfigSnapshot.DEFAULTS;
            return currentSnapshot;
        }
        ConfigSnapshot compiled = ConfigSnapshot.fromConfig(INSTANCE);
        currentSnapshot = compiled;
        return compiled;
    }

    public static void onConfigLoad(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == SPEC) {
            refreshSnapshot();
            ServerJanitor.LOGGER.debug("[ServerJanitor] Loaded configuration snapshot.");
        }
    }

    public static void onConfigReload(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == SPEC) {
            refreshSnapshot();
            ServerJanitor.LOGGER.info("[ServerJanitor] Reloaded configuration snapshot.");
        }
    }

    public static void onConfigUnload(ModConfigEvent.Unloading event) {
        if (event.getConfig().getSpec() == SPEC) {
            currentSnapshot = ConfigSnapshot.DEFAULTS;
            ServerJanitor.LOGGER.debug("[ServerJanitor] Unloaded configuration; reverted to DEFAULTS snapshot.");
        }
    }

    public static MutationResult addProtectedItem(String rawRule) {
        Optional<String> canonicalOpt = ResourceMatcher.canonicalizeRule(rawRule);
        if (canonicalOpt.isEmpty()) {
            return MutationResult.INVALID_RULE;
        }
        String canonical = canonicalOpt.get();
        synchronized (MUTATION_LOCK) {
            if (!SPEC.isLoaded()) {
                return MutationResult.CONFIG_NOT_LOADED;
            }
            List<String> updated = new ArrayList<>();
            boolean exists = false;
            for (String entry : INSTANCE.protectedItems.get()) {
                Optional<String> existingCanonical = ResourceMatcher.canonicalizeRule(entry);
                if (existingCanonical.isPresent()) {
                    if (existingCanonical.get().equals(canonical)) {
                        exists = true;
                    }
                    updated.add(existingCanonical.get());
                }
            }
            if (exists) {
                return MutationResult.ALREADY_PRESENT;
            }
            updated.add(canonical);
            INSTANCE.protectedItems.set(List.copyOf(updated));
            SPEC.save();
            refreshSnapshot();
            return MutationResult.ADDED;
        }
    }

    public static MutationResult removeProtectedItem(String rawRule) {
        Optional<String> canonicalOpt = ResourceMatcher.canonicalizeRule(rawRule);
        if (canonicalOpt.isEmpty()) {
            return MutationResult.INVALID_RULE;
        }
        String canonical = canonicalOpt.get();
        synchronized (MUTATION_LOCK) {
            if (!SPEC.isLoaded()) {
                return MutationResult.CONFIG_NOT_LOADED;
            }
            List<String> updated = new ArrayList<>();
            boolean removed = false;
            for (String entry : INSTANCE.protectedItems.get()) {
                Optional<String> existingCanonical = ResourceMatcher.canonicalizeRule(entry);
                if (existingCanonical.isPresent() && existingCanonical.get().equals(canonical)) {
                    removed = true;
                    continue;
                }
                existingCanonical.ifPresent(updated::add);
            }
            if (!removed) {
                return MutationResult.NOT_FOUND;
            }
            INSTANCE.protectedItems.set(List.copyOf(updated));
            SPEC.save();
            refreshSnapshot();
            return MutationResult.REMOVED;
        }
    }

    public static List<String> getProtectedItemRules() {
        return snapshot().itemProtection().protectedItems().canonicalRules();
    }

    private static boolean isValidLanguageEntry(Object value) {
        if (!(value instanceof String str)) {
            return false;
        }
        String normalized = ResourceMatcher.normalizeRule(str);
        return ConfigSnapshot.LANGUAGE_PATTERN.matcher(normalized).matches();
    }

    private static boolean isValidDimensionEntry(Object value) {
        if (!(value instanceof String str)) {
            return false;
        }
        String normalized = ResourceMatcher.normalizeRule(str);
        if (normalized.isEmpty() || normalized.endsWith(":")) {
            return false;
        }
        ResourceLocation parsed = ResourceLocation.tryParse(normalized);
        return parsed != null && !parsed.getPath().isEmpty();
    }

    private static boolean isPositiveIntegerEntry(Object value) {
        return value instanceof Integer i && i > 0;
    }

    private static boolean isValidResourceRuleEntry(Object value) {
        return value instanceof String str && ResourceMatcher.isValidRule(str);
    }
}
