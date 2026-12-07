package com.tio.serverjanitor.monitor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.cleanup.ItemCleanupService;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;

/**
 * Periodically samples native server MSPT, counts loaded {@link ItemEntity} stacks, and aggregates
 * all loaded non-player entities by {@code (Dimension, ChunkPos)} and {@link EntityType} without
 * forcing chunk loads.
 */
public final class LagMonitorService {
    public static final int MIN_TOP_HOTSPOTS = 16;
    private static final ResourceLocation UNKNOWN_TYPE = ResourceLocation.withDefaultNamespace("unknown");

    /**
     * Lightweight entity sample used by pure JUnit tests and snapshot aggregation.
     */
    public record EntitySample(
            ResourceLocation dimensionId,
            int chunkX,
            int chunkZ,
            int blockX,
            int blockY,
            int blockZ,
            ResourceLocation entityTypeId,
            boolean itemEntity) {}

    /**
     * Per-chunk entity density summary with representative coordinates for the dominant type.
     */
    public record ChunkHotspot(
            ResourceLocation dimensionId,
            int chunkX,
            int chunkZ,
            int totalEntities,
            ResourceLocation topEntityTypeId,
            int topEntityCount,
            int sampleX,
            int sampleY,
            int sampleZ,
            Map<ResourceLocation, Integer> countsByType) {
        public ChunkHotspot {
            countsByType = countsByType == null ? Map.of() : Map.copyOf(countsByType);
        }
    }

    /**
     * Point-in-time server lag and chunk hotspot snapshot.
     */
    public record LagSnapshot(
            long capturedAtMillis,
            double mspt,
            int totalItemEntities,
            int totalNonPlayerEntities,
            List<ChunkHotspot> hotspots) {
        public static final LagSnapshot EMPTY = new LagSnapshot(0L, 0.0, 0, 0, List.of());

        public LagSnapshot {
            hotspots = hotspots == null ? List.of() : List.copyOf(hotspots);
        }

        public Optional<ChunkHotspot> topHotspot() {
            return hotspots.isEmpty() ? Optional.empty() : Optional.of(hotspots.getFirst());
        }

        public List<ChunkHotspot> hotspotsAtOrAbove(int threshold) {
            int safeThreshold = Math.max(1, threshold);
            return hotspots.stream()
                    .filter(hotspot -> hotspot.totalEntities() >= safeThreshold)
                    .toList();
        }
    }

    private record ChunkKey(ResourceLocation dimensionId, int chunkX, int chunkZ) {}

    private static final class ChunkAccumulator {
        private int totalEntities;
        private final Map<ResourceLocation, Integer> countsByType = new HashMap<>();
        private final Map<ResourceLocation, int[]> firstSamplePosByType = new HashMap<>();

        private void add(ResourceLocation typeId, int x, int y, int z) {
            totalEntities++;
            countsByType.merge(typeId, 1, Integer::sum);
            firstSamplePosByType.computeIfAbsent(typeId, ignored -> new int[] {x, y, z});
        }

        private ChunkHotspot toHotspot(ResourceLocation dimensionId, int chunkX, int chunkZ) {
            ResourceLocation topType = UNKNOWN_TYPE;
            int topCount = 0;
            for (Map.Entry<ResourceLocation, Integer> entry : countsByType.entrySet()) {
                int count = entry.getValue();
                ResourceLocation candidate = entry.getKey();
                if (count > topCount || (count == topCount && candidate.toString().compareTo(topType.toString()) < 0)) {
                    topCount = count;
                    topType = candidate;
                }
            }
            int[] samplePos = firstSamplePosByType.getOrDefault(topType, new int[] {chunkX * 16 + 8, 64, chunkZ * 16 + 8});
            return new ChunkHotspot(
                    dimensionId,
                    chunkX,
                    chunkZ,
                    totalEntities,
                    topType,
                    topCount,
                    samplePos[0],
                    samplePos[1],
                    samplePos[2],
                    countsByType);
        }
    }

    private final Supplier<ConfigSnapshot> configSupplier;
    @Nullable
    private final BiFunction<MinecraftServer, ConfigSnapshot, LagSnapshot> scannerOverride;

    private long monotonicMillis;
    private long accumulatedScanMillis;
    private int lastConfiguredScanIntervalSeconds;
    private LagSnapshot latestSnapshot = LagSnapshot.EMPTY;

    public LagMonitorService(Supplier<ConfigSnapshot> configSupplier) {
        this(configSupplier, null);
    }

    LagMonitorService(
            Supplier<ConfigSnapshot> configSupplier,
            @Nullable BiFunction<MinecraftServer, ConfigSnapshot, LagSnapshot> scannerOverride) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.scannerOverride = scannerOverride;
        this.lastConfiguredScanIntervalSeconds = currentConfig().lagAlerts().scanIntervalSeconds();
    }

    /**
     * Reads native average server tick time in milliseconds using {@link MinecraftServer#getAverageTickTimeNanos()}.
     */
    public static double readServerMspt(@Nullable MinecraftServer server) {
        if (server == null) {
            return 0.0;
        }
        return server.getAverageTickTimeNanos() / 1_000_000.0;
    }

    /**
     * Advances the monitor scan timer and performs a spaced hotspot scan when due.
     *
     * @return the newly captured {@link LagSnapshot} on scan ticks, or {@link Optional#empty()} otherwise
     */
    public Optional<LagSnapshot> tick(@Nullable MinecraftServer server, long deltaMillis) {
        ConfigSnapshot snapshot = currentConfig();
        boolean monitoringActive = snapshot.lagAlerts().enabled() || snapshot.emergency().enabled();
        int intervalSeconds = snapshot.lagAlerts().scanIntervalSeconds();

        if (!monitoringActive) {
            if (accumulatedScanMillis != 0L || lastConfiguredScanIntervalSeconds != intervalSeconds) {
                accumulatedScanMillis = 0L;
                lastConfiguredScanIntervalSeconds = intervalSeconds;
            }
            return Optional.empty();
        }

        if (lastConfiguredScanIntervalSeconds != intervalSeconds) {
            accumulatedScanMillis = 0L;
            lastConfiguredScanIntervalSeconds = intervalSeconds;
        }

        long safeDelta = TimeSource.clampDelta(deltaMillis, TimeSource.DEFAULT_MAX_TICK_DELTA_MS);
        monotonicMillis += safeDelta;
        accumulatedScanMillis += safeDelta;

        long intervalMillis = intervalSeconds * 1_000L;
        if (accumulatedScanMillis >= intervalMillis) {
            accumulatedScanMillis = 0L;
            LagSnapshot scanned = scanNow(server, snapshot);
            return Optional.of(scanned);
        }
        return Optional.empty();
    }

    public LagSnapshot scanNow(@Nullable MinecraftServer server) {
        return scanNow(server, currentConfig());
    }

    private LagSnapshot scanNow(@Nullable MinecraftServer server, ConfigSnapshot snapshot) {
        LagSnapshot result;
        if (scannerOverride != null) {
            LagSnapshot overridden = scannerOverride.apply(server, snapshot);
            result = overridden != null ? overridden : LagSnapshot.EMPTY;
        } else if (server == null) {
            result = new LagSnapshot(monotonicMillis, 0.0, 0, 0, List.of());
        } else {
            result = scanLiveServer(server, snapshot);
        }
        this.latestSnapshot = result;
        return result;
    }

    private LagSnapshot scanLiveServer(MinecraftServer server, ConfigSnapshot snapshot) {
        double mspt = readServerMspt(server);
        Map<ChunkKey, ChunkAccumulator> chunks = new HashMap<>();
        int totalItems = 0;
        int totalNonPlayers = 0;

        for (ServerLevel level : server.getAllLevels()) {
            ResourceLocation dimId = level.dimension().location();
            if (ItemCleanupService.isDimensionIgnored(dimId, snapshot.general())) {
                continue;
            }
            for (Entity entity : level.getAllEntities()) {
                if (!entity.isAlive() || entity.isRemoved() || entity instanceof Player) {
                    continue;
                }
                totalNonPlayers++;
                if (entity instanceof ItemEntity) {
                    totalItems++;
                }
                ChunkPos chunkPos = entity.chunkPosition();
                BlockPos blockPos = entity.blockPosition();
                ResourceLocation typeId = Objects.requireNonNullElse(EntityType.getKey(entity.getType()), UNKNOWN_TYPE);
                ChunkKey key = new ChunkKey(dimId, chunkPos.x, chunkPos.z);
                chunks.computeIfAbsent(key, ignored -> new ChunkAccumulator())
                        .add(typeId, blockPos.getX(), blockPos.getY(), blockPos.getZ());
            }
        }

        List<ChunkHotspot> hotspots = finalizeHotspots(chunks, snapshot.lagAlerts().chunkEntityAlertThreshold());
        return new LagSnapshot(monotonicMillis, mspt, totalItems, totalNonPlayers, hotspots);
    }

    public static LagSnapshot buildSnapshot(
            long capturedAtMillis,
            double mspt,
            @Nullable Iterable<EntitySample> samples,
            @Nullable ConfigSnapshot.GeneralConfig generalConfig,
            int alertThreshold) {
        if (samples == null) {
            return new LagSnapshot(capturedAtMillis, mspt, 0, 0, List.of());
        }
        Map<ChunkKey, ChunkAccumulator> chunks = new HashMap<>();
        int totalItems = 0;
        int totalNonPlayers = 0;

        for (EntitySample sample : samples) {
            if (sample == null || sample.dimensionId() == null) {
                continue;
            }
            if (ItemCleanupService.isDimensionIgnored(sample.dimensionId(), generalConfig)) {
                continue;
            }
            totalNonPlayers++;
            if (sample.itemEntity()) {
                totalItems++;
            }
            ResourceLocation typeId = Objects.requireNonNullElse(sample.entityTypeId(), UNKNOWN_TYPE);
            ChunkKey key = new ChunkKey(sample.dimensionId(), sample.chunkX(), sample.chunkZ());
            chunks.computeIfAbsent(key, ignored -> new ChunkAccumulator())
                    .add(typeId, sample.blockX(), sample.blockY(), sample.blockZ());
        }

        List<ChunkHotspot> hotspots = finalizeHotspots(chunks, alertThreshold);
        return new LagSnapshot(capturedAtMillis, mspt, totalItems, totalNonPlayers, hotspots);
    }

    private static List<ChunkHotspot> finalizeHotspots(
            Map<ChunkKey, ChunkAccumulator> chunks,
            int alertThreshold) {
        if (chunks.isEmpty()) {
            return List.of();
        }
        List<ChunkHotspot> all = new ArrayList<>(chunks.size());
        for (Map.Entry<ChunkKey, ChunkAccumulator> entry : chunks.entrySet()) {
            ChunkKey key = entry.getKey();
            all.add(entry.getValue().toHotspot(key.dimensionId(), key.chunkX(), key.chunkZ()));
        }
        all.sort(Comparator.comparingInt(ChunkHotspot::totalEntities).reversed()
                .thenComparing(Comparator.comparingInt(ChunkHotspot::topEntityCount).reversed())
                .thenComparing(hotspot -> hotspot.dimensionId().toString())
                .thenComparingInt(ChunkHotspot::chunkX)
                .thenComparingInt(ChunkHotspot::chunkZ));

        int safeThreshold = Math.max(1, alertThreshold);
        List<ChunkHotspot> retained = new ArrayList<>();
        for (ChunkHotspot hotspot : all) {
            if (hotspot.totalEntities() >= safeThreshold || retained.size() < MIN_TOP_HOTSPOTS) {
                retained.add(hotspot);
            } else {
                break;
            }
        }
        return List.copyOf(retained);
    }

    public LagSnapshot latestSnapshot() {
        return latestSnapshot;
    }

    public void onConfigReloaded(@Nullable ConfigSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        boolean monitoringActive = snapshot.lagAlerts().enabled() || snapshot.emergency().enabled();
        int intervalSeconds = snapshot.lagAlerts().scanIntervalSeconds();
        if (!monitoringActive || intervalSeconds != lastConfiguredScanIntervalSeconds) {
            accumulatedScanMillis = 0L;
            lastConfiguredScanIntervalSeconds = intervalSeconds;
        }
    }

    public void reset() {
        monotonicMillis = 0L;
        accumulatedScanMillis = 0L;
        lastConfiguredScanIntervalSeconds = currentConfig().lagAlerts().scanIntervalSeconds();
        latestSnapshot = LagSnapshot.EMPTY;
    }

    private ConfigSnapshot currentConfig() {
        ConfigSnapshot snapshot = configSupplier.get();
        return snapshot != null ? snapshot : ConfigSnapshot.DEFAULTS;
    }
}
