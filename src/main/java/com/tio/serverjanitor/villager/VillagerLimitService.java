package com.tio.serverjanitor.villager;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Prevent-only villager density limiter supporting {@code RADIUS} and {@code CHUNK} modes.
 *
 * <p>Opt-in ({@code enabled = false} by default). Never removes already-existing villagers; blocks
 * excess breeding, zombie villager curing, and new non-disk spawns while honoring natural worldgen
 * and cross-dimension portal travel exemptions.
 */
public final class VillagerLimitService {
    public static final String BLOCKED_ACTIONBAR_KEY = "serverjanitor.villager_limit.blocked";
    public static final int CONVERSION_RETRY_DELAY_TICKS = 200;
    public static final long NOTIFY_COOLDOWN_MILLIS = 5_000L;
    public static final long TRAVEL_EXEMPTION_TTL_MILLIS = 10_000L;
    public static final int MIN_NOTIFY_RADIUS_BLOCKS = 16;
    public static final int CHUNK_MODE_NOTIFY_RADIUS_BLOCKS = 32;

    /**
     * Lightweight spatial coordinate representation for pure JUnit 5 density calculations.
     */
    public record VillagerPosition(double x, double y, double z, int chunkX, int chunkZ) {
        public static VillagerPosition fromVec3(Vec3 pos) {
            Objects.requireNonNull(pos, "pos");
            ChunkPos chunkPos = new ChunkPos(BlockPos.containing(pos));
            return new VillagerPosition(pos.x, pos.y, pos.z, chunkPos.x, chunkPos.z);
        }
    }

    /**
     * Decision returned for {@code FinalizeSpawnEvent} evaluation.
     */
    public enum FinalizeSpawnDecision {
        ALLOW,
        BLOCK,
        DEFER_TO_JOIN
    }

    private final Supplier<ConfigSnapshot> configSupplier;
    private final MessageService messageService;
    @Nullable
    private final Consumer<Component> notifyObserver;

    private long monotonicMillis;
    private final Map<UUID, Long> playerNotifyCooldownUntilMillis = new HashMap<>();
    private final Map<UUID, Long> travelingVillagerExpiryMillis = new HashMap<>();

    public VillagerLimitService(
            Supplier<ConfigSnapshot> configSupplier,
            MessageService messageService) {
        this(configSupplier, messageService, null);
    }

    VillagerLimitService(
            Supplier<ConfigSnapshot> configSupplier,
            MessageService messageService,
            @Nullable Consumer<Component> notifyObserver) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.messageService = Objects.requireNonNull(messageService, "messageService");
        this.notifyObserver = notifyObserver;
    }

    /**
     * Advances the instance monotonic clock and prunes expired cooldown/exemption entries.
     */
    public void advanceClock(long deltaMillis) {
        monotonicMillis += TimeSource.clampDelta(deltaMillis, TimeSource.DEFAULT_MAX_TICK_DELTA_MS);
        pruneExpired();
    }

    public void onConfigReloaded(@Nullable ConfigSnapshot snapshot) {
        if (snapshot != null && !snapshot.villagerLimit().enabled()) {
            playerNotifyCooldownUntilMillis.clear();
            travelingVillagerExpiryMillis.clear();
        }
    }

    public void reset() {
        monotonicMillis = 0L;
        playerNotifyCooldownUntilMillis.clear();
        travelingVillagerExpiryMillis.clear();
    }

    public void markTravelingAcrossDimensions(@Nullable UUID villagerUuid) {
        if (villagerUuid == null) {
            return;
        }
        pruneExpired();
        travelingVillagerExpiryMillis.put(villagerUuid, monotonicMillis + TRAVEL_EXEMPTION_TTL_MILLIS);
    }

    public boolean consumeTravelingExemption(@Nullable UUID villagerUuid) {
        if (villagerUuid == null) {
            return false;
        }
        pruneExpired();
        Long expiry = travelingVillagerExpiryMillis.remove(villagerUuid);
        return expiry != null && expiry > monotonicMillis;
    }

    public static boolean isNaturalWorldgenSpawn(@Nullable MobSpawnType spawnType) {
        return spawnType == MobSpawnType.CHUNK_GENERATION || spawnType == MobSpawnType.STRUCTURE;
    }

    public static boolean isLimitReached(
            int existingCount,
            @Nullable ConfigSnapshot.VillagerLimitConfig cfg) {
        return cfg != null && cfg.enabled() && existingCount >= cfg.maxVillagers();
    }

    public static int countMatchingVillagers(
            VillagerPosition target,
            @Nullable Iterable<VillagerPosition> candidates,
            @Nullable ConfigSnapshot.VillagerLimitConfig cfg) {
        if (target == null || candidates == null || cfg == null) {
            return 0;
        }
        int count = 0;
        if (cfg.mode() == VillagerLimitMode.CHUNK) {
            for (VillagerPosition candidate : candidates) {
                if (candidate != null
                        && candidate.chunkX() == target.chunkX()
                        && candidate.chunkZ() == target.chunkZ()) {
                    count++;
                }
            }
            return count;
        }

        double radius = cfg.radiusBlocks();
        double radiusSqr = radius * radius;
        for (VillagerPosition candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            double dx = candidate.x() - target.x();
            double dy = candidate.y() - target.y();
            double dz = candidate.z() - target.z();
            if ((dx * dx) + (dy * dy) + (dz * dz) <= radiusSqr) {
                count++;
            }
        }
        return count;
    }

    /**
     * Evaluates whether a villager {@code FinalizeSpawnEvent} should be allowed, blocked immediately,
     * or deferred to {@code EntityJoinLevelEvent}.
     *
     * <p>Vanilla {@code Villager#getBreedOffspring} invokes {@code finalizeSpawn(..., BREEDING)}
     * while the baby is still at {@code (0, 0, 0)} before {@code moveTo(parent)} runs, so breeding
     * spawns must be evaluated at join time once positioned.
     */
    public static FinalizeSpawnDecision evaluateFinalizeSpawnDecision(
            @Nullable MobSpawnType spawnType,
            int existingCount,
            @Nullable ConfigSnapshot.VillagerLimitConfig cfg) {
        if (cfg == null || !cfg.enabled()) {
            return FinalizeSpawnDecision.ALLOW;
        }
        if (cfg.allowNaturalWorldgen() && isNaturalWorldgenSpawn(spawnType)) {
            return FinalizeSpawnDecision.ALLOW;
        }
        if (spawnType == MobSpawnType.BREEDING) {
            return FinalizeSpawnDecision.DEFER_TO_JOIN;
        }
        return isLimitReached(existingCount, cfg)
                ? FinalizeSpawnDecision.BLOCK
                : FinalizeSpawnDecision.ALLOW;
    }

    public static boolean shouldBlockJoin(
            boolean loadedFromDisk,
            boolean travelingAcrossDimensions,
            @Nullable MobSpawnType spawnType,
            int existingCount,
            @Nullable ConfigSnapshot.VillagerLimitConfig cfg) {
        if (loadedFromDisk || travelingAcrossDimensions) {
            return false;
        }
        if (cfg == null || !cfg.enabled()) {
            return false;
        }
        if (cfg.allowNaturalWorldgen() && isNaturalWorldgenSpawn(spawnType)) {
            return false;
        }
        return isLimitReached(existingCount, cfg);
    }

    public int countExistingVillagers(
            @Nullable ServerLevel level,
            @Nullable Vec3 pos,
            @Nullable Entity excluded,
            @Nullable ConfigSnapshot.VillagerLimitConfig cfg) {
        if (level == null || pos == null || cfg == null) {
            return 0;
        }
        if (cfg.mode() == VillagerLimitMode.CHUNK) {
            ChunkPos chunkPos = new ChunkPos(BlockPos.containing(pos));
            AABB box = new AABB(
                    chunkPos.getMinBlockX(),
                    level.getMinBuildHeight(),
                    chunkPos.getMinBlockZ(),
                    chunkPos.getMinBlockX() + 16.0,
                    level.getMaxBuildHeight(),
                    chunkPos.getMinBlockZ() + 16.0);
            return level.getEntitiesOfClass(
                    Villager.class,
                    box,
                    villager -> villager != excluded
                            && villager.isAlive()
                            && !villager.isRemoved()
                            && villager.chunkPosition().equals(chunkPos))
                    .size();
        }

        double radius = cfg.radiusBlocks();
        double radiusSqr = radius * radius;
        AABB box = AABB.ofSize(pos, radius * 2.0, radius * 2.0, radius * 2.0);
        return level.getEntitiesOfClass(
                Villager.class,
                box,
                villager -> villager != excluded
                        && villager.isAlive()
                        && !villager.isRemoved()
                        && villager.position().distanceToSqr(pos) <= radiusSqr)
                .size();
    }

    public boolean shouldBlockBabySpawn(
            @Nullable ServerLevel level,
            @Nullable Vec3 pos,
            @Nullable Entity excludedChild) {
        ConfigSnapshot.VillagerLimitConfig cfg = currentConfig().villagerLimit();
        if (!cfg.enabled() || level == null || pos == null) {
            return false;
        }
        int existing = countExistingVillagers(level, pos, excludedChild, cfg);
        if (!isLimitReached(existing, cfg)) {
            return false;
        }
        notifyNearbyPlayers(level, pos, existing, cfg);
        return true;
    }

    public boolean shouldBlockConversion(@Nullable ServerLevel level, @Nullable Vec3 pos) {
        ConfigSnapshot.VillagerLimitConfig cfg = currentConfig().villagerLimit();
        if (!cfg.enabled() || level == null || pos == null) {
            return false;
        }
        int existing = countExistingVillagers(level, pos, null, cfg);
        if (!isLimitReached(existing, cfg)) {
            return false;
        }
        notifyNearbyPlayers(level, pos, existing, cfg);
        return true;
    }

    public boolean shouldBlockFinalizeSpawn(
            @Nullable ServerLevelAccessor levelAccessor,
            @Nullable Vec3 pos,
            @Nullable MobSpawnType spawnType,
            @Nullable Entity candidate) {
        ConfigSnapshot.VillagerLimitConfig cfg = currentConfig().villagerLimit();
        if (!cfg.enabled() || pos == null) {
            return false;
        }
        if (cfg.allowNaturalWorldgen() && isNaturalWorldgenSpawn(spawnType)) {
            return false;
        }
        if (spawnType == MobSpawnType.BREEDING) {
            return false;
        }
        if (!(levelAccessor instanceof ServerLevel level)) {
            return false;
        }
        int existing = countExistingVillagers(level, pos, candidate, cfg);
        FinalizeSpawnDecision decision = evaluateFinalizeSpawnDecision(spawnType, existing, cfg);
        if (decision != FinalizeSpawnDecision.BLOCK) {
            return false;
        }
        notifyNearbyPlayers(level, pos, existing, cfg);
        return true;
    }

    public boolean shouldBlockEntityJoin(
            @Nullable ServerLevel level,
            @Nullable Villager villager,
            boolean loadedFromDisk) {
        if (villager == null) {
            return false;
        }
        boolean traveling = consumeTravelingExemption(villager.getUUID());
        if (loadedFromDisk || traveling || level == null) {
            return false;
        }
        ConfigSnapshot.VillagerLimitConfig cfg = currentConfig().villagerLimit();
        if (!cfg.enabled()) {
            return false;
        }
        MobSpawnType spawnType = villager.getSpawnType();
        if (cfg.allowNaturalWorldgen() && isNaturalWorldgenSpawn(spawnType)) {
            return false;
        }
        Vec3 pos = villager.position();
        int existing = countExistingVillagers(level, pos, villager, cfg);
        if (!shouldBlockJoin(false, false, spawnType, existing, cfg)) {
            return false;
        }
        notifyNearbyPlayers(level, pos, existing, cfg);
        return true;
    }

    public MutableComponent buildBlockedActionBar(int currentCount, int maxVillagers) {
        return messageService.formatPrefixed(
                BLOCKED_ACTIONBAR_KEY,
                Map.of(
                        "count", currentCount,
                        "max", maxVillagers));
    }

    boolean tryConsumePlayerNotificationCooldown(@Nullable UUID playerId) {
        if (playerId == null) {
            return false;
        }
        pruneExpired();
        Long cooldownUntil = playerNotifyCooldownUntilMillis.get(playerId);
        if (cooldownUntil != null && monotonicMillis < cooldownUntil) {
            return false;
        }
        playerNotifyCooldownUntilMillis.put(playerId, monotonicMillis + NOTIFY_COOLDOWN_MILLIS);
        return true;
    }

    private void notifyNearbyPlayers(
            ServerLevel level,
            Vec3 pos,
            int currentCount,
            ConfigSnapshot.VillagerLimitConfig cfg) {
        if (!cfg.notifyNearbyPlayers()) {
            return;
        }
        int notifyRadius = Math.max(
                MIN_NOTIFY_RADIUS_BLOCKS,
                cfg.mode() == VillagerLimitMode.RADIUS ? cfg.radiusBlocks() : CHUNK_MODE_NOTIFY_RADIUS_BLOCKS);
        double notifyRadiusSqr = (double) notifyRadius * (double) notifyRadius;
        MutableComponent notice = buildBlockedActionBar(currentCount, cfg.maxVillagers());

        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(pos) <= notifyRadiusSqr
                    && tryConsumePlayerNotificationCooldown(player.getUUID())) {
                messageService.sendActionBar(player, notice);
                if (notifyObserver != null) {
                    notifyObserver.accept(notice);
                }
            }
        }
    }

    private void pruneExpired() {
        playerNotifyCooldownUntilMillis.entrySet().removeIf(entry -> monotonicMillis >= entry.getValue());
        travelingVillagerExpiryMillis.entrySet().removeIf(entry -> monotonicMillis >= entry.getValue());
    }

    private ConfigSnapshot currentConfig() {
        ConfigSnapshot snapshot = configSupplier.get();
        return snapshot != null ? snapshot : ConfigSnapshot.DEFAULTS;
    }
}
