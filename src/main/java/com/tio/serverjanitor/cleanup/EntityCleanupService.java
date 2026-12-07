package com.tio.serverjanitor.cleanup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.common.Tags;

/**
 * Handles periodic and on-demand whitelisted entity cleanup, manual chunk cleanup, and
 * Strategy B per-chunk excess trimming while strictly enforcing the inviolable entity list.
 *
 * <p>Never forces chunk loads and always collects candidates before discarding entities.
 */
public final class EntityCleanupService {
    public static final String COMPLETED_LANG_KEY = "serverjanitor.cleanup.entities.completed";

    /**
     * Summary of an entity cleanup execution.
     */
    public record EntityCleanupResult(
            int scannedEntities,
            int removedEntities,
            int protectedEntities,
            int affectedChunks) {
        public static final EntityCleanupResult EMPTY = new EntityCleanupResult(0, 0, 0, 0);
    }

    /**
     * Lightweight classification view of an {@link Entity} for pure unit testing and filtering.
     */
    public record EntityProfile(
            boolean player,
            boolean itemEntity,
            boolean boss,
            boolean customNamed,
            boolean tamed,
            boolean playerVehicleOrPassenger,
            boolean persistenceRequired,
            @Nullable ResourceLocation typeId,
            @Nullable Predicate<TagKey<EntityType<?>>> tagPredicate) {

        public static EntityProfile fromEntity(Entity entity) {
            Objects.requireNonNull(entity, "entity");
            EntityType<?> type = entity.getType();
            boolean tamed = (entity instanceof TamableAnimal tamable && tamable.isTame())
                    || (entity instanceof AbstractHorse horse && horse.isTamed());
            boolean persistenceRequired = entity instanceof Mob mob && mob.isPersistenceRequired();
            return new EntityProfile(
                    entity instanceof Player,
                    entity instanceof ItemEntity,
                    type.is(Tags.EntityTypes.BOSSES),
                    entity.hasCustomName(),
                    tamed,
                    hasPlayerInVehicleTree(entity),
                    persistenceRequired,
                    EntityType.getKey(type),
                    type::is);
        }

        private static boolean hasPlayerInVehicleTree(Entity entity) {
            Entity root = entity.getRootVehicle();
            if (root instanceof Player) {
                return true;
            }
            for (Entity passenger : root.getIndirectPassengers()) {
                if (passenger instanceof Player) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Candidate entry evaluated during Strategy B per-chunk excess trimming.
     */
    public record ChunkCapCandidate<T>(
            T entity,
            int tickCount,
            int entityId,
            boolean inviolable) {}

    private record ChunkTypeKey(long chunkPosLong, EntityType<?> entityType) {}

    private final Supplier<ConfigSnapshot> configSupplier;
    private final MessageService messageService;
    @Nullable
    private final Consumer<EntityCleanupResult> sweepObserver;

    private long accumulatedMillis;
    private int lastConfiguredIntervalSeconds;

    public EntityCleanupService(
            Supplier<ConfigSnapshot> configSupplier,
            MessageService messageService) {
        this(configSupplier, messageService, null);
    }

    EntityCleanupService(
            Supplier<ConfigSnapshot> configSupplier,
            MessageService messageService,
            @Nullable Consumer<EntityCleanupResult> sweepObserver) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.messageService = Objects.requireNonNull(messageService, "messageService");
        this.sweepObserver = sweepObserver;
        this.lastConfiguredIntervalSeconds = currentConfig().entityCleanup().periodicIntervalSeconds();
    }

    /**
     * Advances the periodic whitelisted entity cleanup countdown using a clamped monotonic delta.
     */
    public void tick(@Nullable MinecraftServer server, long deltaMillis) {
        ConfigSnapshot snapshot = currentConfig();
        ConfigSnapshot.EntityCleanupConfig cfg = snapshot.entityCleanup();

        if (!cfg.enabled()) {
            if (accumulatedMillis != 0L || lastConfiguredIntervalSeconds != cfg.periodicIntervalSeconds()) {
                resetSchedule(cfg.periodicIntervalSeconds());
            }
            return;
        }

        if (lastConfiguredIntervalSeconds != cfg.periodicIntervalSeconds()) {
            resetSchedule(cfg.periodicIntervalSeconds());
        }

        long safeDelta = TimeSource.clampDelta(deltaMillis, TimeSource.DEFAULT_MAX_TICK_DELTA_MS);
        accumulatedMillis += safeDelta;

        long intervalMillis = cfg.periodicIntervalSeconds() * 1_000L;
        if (accumulatedMillis >= intervalMillis) {
            // Reset before sweeping so any unexpected error cannot cause a retry storm.
            resetSchedule(cfg.periodicIntervalSeconds());
            EntityCleanupResult result = cleanWhitelistedEntities(server, snapshot);
            if (result.removedEntities() > 0) {
                messageService.broadcast(
                        server,
                        messageService.formatPrefixed(
                                COMPLETED_LANG_KEY,
                                Map.of("count", result.removedEntities())),
                        false);
                ServerJanitor.LOGGER.info(
                        "[ServerJanitor] Periodic entity cleanup removed {} whitelisted entities across {} chunks ({} protected).",
                        result.removedEntities(),
                        result.affectedChunks(),
                        result.protectedEntities());
            } else {
                ServerJanitor.LOGGER.debug(
                        "[ServerJanitor] Periodic entity cleanup completed with 0 removable whitelisted entities.");
            }
            if (sweepObserver != null) {
                sweepObserver.accept(result);
            }
        }
    }

    public void onConfigReloaded(@Nullable ConfigSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        ConfigSnapshot.EntityCleanupConfig cfg = snapshot.entityCleanup();
        if (!cfg.enabled() || cfg.periodicIntervalSeconds() != lastConfiguredIntervalSeconds) {
            resetSchedule(cfg.periodicIntervalSeconds());
        }
    }

    public void resetSchedule() {
        resetSchedule(currentConfig().entityCleanup().periodicIntervalSeconds());
    }

    private void resetSchedule(int intervalSeconds) {
        this.accumulatedMillis = 0L;
        this.lastConfiguredIntervalSeconds = intervalSeconds;
    }

    public boolean isScheduledCleanupEnabled() {
        return currentConfig().entityCleanup().enabled();
    }

    /**
     * @return milliseconds remaining until the next periodic sweep, or {@code -1} if disabled
     */
    public long remainingMillisUntilNextSweep() {
        ConfigSnapshot.EntityCleanupConfig cfg = currentConfig().entityCleanup();
        if (!cfg.enabled()) {
            return -1L;
        }
        long intervalMillis = cfg.periodicIntervalSeconds() * 1_000L;
        return Math.max(0L, intervalMillis - accumulatedMillis);
    }

    /**
     * @return whole seconds (rounded up) until the next periodic sweep, or {@code -1} if disabled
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

    public EntityCleanupResult cleanWhitelistedEntities(@Nullable MinecraftServer server) {
        return cleanWhitelistedEntities(server, currentConfig());
    }

    private EntityCleanupResult cleanWhitelistedEntities(
            @Nullable MinecraftServer server,
            ConfigSnapshot snapshot) {
        if (server == null) {
            return EntityCleanupResult.EMPTY;
        }

        ConfigSnapshot.EntityCleanupConfig cfg = snapshot.entityCleanup();
        int scanned = 0;
        int removed = 0;
        int protectedCount = 0;
        int affectedChunks = 0;

        for (ServerLevel level : server.getAllLevels()) {
            if (ItemCleanupService.isDimensionIgnored(level.dimension().location(), snapshot.general())) {
                continue;
            }
            List<Entity> toRemove = new ArrayList<>();
            Set<Long> levelAffectedChunks = new HashSet<>();

            for (Entity entity : level.getAllEntities()) {
                if (!entity.isAlive() || entity.isRemoved()) {
                    continue;
                }
                EntityProfile profile = EntityProfile.fromEntity(entity);
                if (profile.player() || profile.itemEntity()) {
                    continue;
                }
                scanned++;
                if (isEligibleForWhitelistedCleanup(profile, cfg)) {
                    toRemove.add(entity);
                    levelAffectedChunks.add(entity.chunkPosition().toLong());
                } else if (isInviolable(profile, cfg)
                        || (cfg.protectPersistenceRequired() && profile.persistenceRequired())) {
                    protectedCount++;
                }
            }

            removed += discardCollected(toRemove);
            affectedChunks += levelAffectedChunks.size();
        }

        return new EntityCleanupResult(scanned, removed, protectedCount, affectedChunks);
    }

    /**
     * Strategy B per-chunk same-type entity cap. Trims excess entities beyond {@code chunkCapKeepCount}
     * only in chunks where a single {@link EntityType} exceeds {@code chunkCapTriggerCount}, while
     * strictly honoring the inviolable entity protection rules.
     */
    public EntityCleanupResult applyStrategyBChunkCap(@Nullable MinecraftServer server) {
        ConfigSnapshot snapshot = currentConfig();
        if (server == null) {
            return EntityCleanupResult.EMPTY;
        }

        ConfigSnapshot.EntityCleanupConfig entityCfg = snapshot.entityCleanup();
        int triggerCount = snapshot.emergency().chunkCapTriggerCount();
        int keepCount = snapshot.emergency().chunkCapKeepCount();

        int scanned = 0;
        int removed = 0;
        int protectedCount = 0;
        int affectedChunks = 0;

        for (ServerLevel level : server.getAllLevels()) {
            if (ItemCleanupService.isDimensionIgnored(level.dimension().location(), snapshot.general())) {
                continue;
            }

            Map<ChunkTypeKey, List<ChunkCapCandidate<Entity>>> groups = new HashMap<>();
            for (Entity entity : level.getAllEntities()) {
                if (!entity.isAlive() || entity.isRemoved()) {
                    continue;
                }
                EntityProfile profile = EntityProfile.fromEntity(entity);
                if (profile.player() || profile.itemEntity()) {
                    continue;
                }
                scanned++;
                boolean inviolable = !isEligibleForStrategyBChunkCap(profile, entityCfg);
                if (inviolable) {
                    protectedCount++;
                }
                ChunkTypeKey key = new ChunkTypeKey(entity.chunkPosition().toLong(), entity.getType());
                groups.computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(new ChunkCapCandidate<>(entity, entity.tickCount, entity.getId(), inviolable));
            }

            List<Entity> toRemove = new ArrayList<>();
            Set<Long> levelAffectedChunks = new HashSet<>();
            for (Map.Entry<ChunkTypeKey, List<ChunkCapCandidate<Entity>>> entry : groups.entrySet()) {
                List<ChunkCapCandidate<Entity>> candidates = entry.getValue();
                if (candidates.size() <= triggerCount) {
                    continue;
                }
                List<Entity> selected = selectChunkCapRemovals(candidates, triggerCount, keepCount);
                if (!selected.isEmpty()) {
                    toRemove.addAll(selected);
                    levelAffectedChunks.add(entry.getKey().chunkPosLong());
                }
            }

            removed += discardCollected(toRemove);
            affectedChunks += levelAffectedChunks.size();
        }

        return new EntityCleanupResult(scanned, removed, protectedCount, affectedChunks);
    }

    /**
     * Manual OP chunk cleanup for {@code /janitor clean chunk <dim> <cx> <cz> [entity_type]}.
     */
    public EntityCleanupResult cleanChunk(
            @Nullable MinecraftServer server,
            ResourceLocation dimensionId,
            int chunkX,
            int chunkZ,
            @Nullable ResourceLocation explicitEntityTypeId) {
        if (server == null || dimensionId == null) {
            return EntityCleanupResult.EMPTY;
        }

        ServerLevel targetLevel = null;
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().equals(dimensionId)) {
                targetLevel = level;
                break;
            }
        }
        if (targetLevel == null) {
            return EntityCleanupResult.EMPTY;
        }

        ConfigSnapshot.EntityCleanupConfig cfg = currentConfig().entityCleanup();
        List<Entity> toRemove = new ArrayList<>();
        int scanned = 0;
        int protectedCount = 0;

        for (Entity entity : targetLevel.getAllEntities()) {
            if (!entity.isAlive() || entity.isRemoved()) {
                continue;
            }
            if (entity.chunkPosition().x != chunkX || entity.chunkPosition().z != chunkZ) {
                continue;
            }
            EntityProfile profile = EntityProfile.fromEntity(entity);
            if (profile.player()) {
                continue;
            }
            scanned++;
            if (isEligibleForManualChunkCleanup(profile, explicitEntityTypeId, cfg)) {
                toRemove.add(entity);
            } else {
                protectedCount++;
            }
        }

        int removed = discardCollected(toRemove);
        ServerJanitor.LOGGER.info(
                "[ServerJanitor] Manual chunk cleanup in {} ({}, {}) type={} removed {} entities ({} protected).",
                dimensionId,
                chunkX,
                chunkZ,
                explicitEntityTypeId != null ? explicitEntityTypeId : "*",
                removed,
                protectedCount);
        return new EntityCleanupResult(scanned, removed, protectedCount, removed > 0 ? 1 : 0);
    }

    public static boolean isInviolable(
            @Nullable EntityProfile profile,
            @Nullable ConfigSnapshot.EntityCleanupConfig config) {
        if (profile == null) {
            return true;
        }
        if (profile.player()
                || profile.itemEntity()
                || profile.boss()
                || profile.customNamed()
                || profile.tamed()
                || profile.playerVehicleOrPassenger()) {
            return true;
        }
        if (config != null && config.neverRemoveEntities().matches(profile.typeId(), profile.tagPredicate())) {
            return true;
        }
        return false;
    }

    public static boolean isEligibleForWhitelistedCleanup(
            @Nullable EntityProfile profile,
            @Nullable ConfigSnapshot.EntityCleanupConfig config) {
        if (profile == null || config == null || isInviolable(profile, config)) {
            return false;
        }
        if (config.protectPersistenceRequired() && profile.persistenceRequired()) {
            return false;
        }
        return profile.typeId() != null
                && config.whitelistedEntities().matches(profile.typeId(), profile.tagPredicate());
    }

    public static boolean isEligibleForStrategyBChunkCap(
            @Nullable EntityProfile profile,
            @Nullable ConfigSnapshot.EntityCleanupConfig config) {
        return profile != null && !isInviolable(profile, config);
    }

    public static boolean isEligibleForManualChunkCleanup(
            @Nullable EntityProfile profile,
            @Nullable ResourceLocation explicitEntityTypeId,
            @Nullable ConfigSnapshot.EntityCleanupConfig config) {
        if (profile == null || profile.player()) {
            return false;
        }
        if (explicitEntityTypeId != null) {
            return explicitEntityTypeId.equals(profile.typeId());
        }
        return !isInviolable(profile, config);
    }

    /**
     * Selects oldest non-inviolable entities to trim from an over-cap chunk group.
     *
     * <p>Never trims when {@code candidates.size() <= triggerCount} and never removes inviolable
     * entries even if their count alone exceeds {@code keepCount}.
     */
    public static <T> List<T> selectChunkCapRemovals(
            @Nullable List<ChunkCapCandidate<T>> candidates,
            int triggerCount,
            int keepCount) {
        int safeTrigger = Math.max(1, triggerCount);
        if (candidates == null || candidates.size() <= safeTrigger) {
            return List.of();
        }
        int safeKeep = Math.max(0, Math.min(keepCount, safeTrigger));
        int excess = candidates.size() - safeKeep;
        if (excess <= 0) {
            return List.of();
        }

        return candidates.stream()
                .filter(candidate -> candidate != null && !candidate.inviolable())
                .sorted(Comparator.comparingInt(ChunkCapCandidate<T>::tickCount).reversed()
                        .thenComparingInt(ChunkCapCandidate<T>::entityId))
                .limit(excess)
                .map(ChunkCapCandidate::entity)
                .toList();
    }

    private static int discardCollected(List<Entity> entities) {
        int removed = 0;
        for (Entity entity : entities) {
            if (entity.isAlive() && !entity.isRemoved()) {
                entity.discard();
                removed++;
            }
        }
        return removed;
    }

    private ConfigSnapshot currentConfig() {
        ConfigSnapshot snapshot = configSupplier.get();
        return snapshot != null ? snapshot : ConfigSnapshot.DEFAULTS;
    }
}
