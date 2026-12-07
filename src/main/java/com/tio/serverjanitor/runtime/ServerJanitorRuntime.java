package com.tio.serverjanitor.runtime;

import java.util.Objects;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.cleanup.CleanupTrashVault;
import com.tio.serverjanitor.cleanup.EntityCleanupService;
import com.tio.serverjanitor.cleanup.ItemCleanupService;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.monitor.EmergencyCoordinator;
import com.tio.serverjanitor.monitor.LagMonitorService;
import com.tio.serverjanitor.monitor.StaffAlertService;
import com.tio.serverjanitor.util.SafeExecution;
import com.tio.serverjanitor.util.TimeSource;
import com.tio.serverjanitor.villager.VillagerLimitService;

import net.minecraft.server.MinecraftServer;

/**
 * Per-{@link MinecraftServer} service container holding all runtime state and services.
 *
 * <p>Scoped to a single server lifecycle so Singleplayer/LAN world switches and JUnit 5 tests
 * never leak state across runs.
 */
public final class ServerJanitorRuntime implements AutoCloseable {
    @Nullable
    private final MinecraftServer server;
    private final Supplier<ConfigSnapshot> configSupplier;
    private final TimeSource timeSource;
    private final SafeExecution safeExecution;
    private final LangRepository langRepository;
    private final MessageService messageService;
    private final CleanupTrashVault trashVault;
    private final ItemCleanupService itemCleanupService;
    private final EntityCleanupService entityCleanupService;
    private final LagMonitorService lagMonitorService;
    private final StaffAlertService staffAlertService;
    private final EmergencyCoordinator emergencyCoordinator;
    private final VillagerLimitService villagerLimitService;

    private long lastTickMillis;
    private long elapsedMonotonicMillis;
    private long tickCount;
    private volatile boolean closed;

    public ServerJanitorRuntime(
            @Nullable MinecraftServer server,
            Supplier<ConfigSnapshot> configSupplier,
            TimeSource timeSource,
            LangRepository langRepository) {
        this.server = server;
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.timeSource = Objects.requireNonNull(timeSource, "timeSource");
        this.langRepository = Objects.requireNonNull(langRepository, "langRepository");
        this.safeExecution = new SafeExecution(this.timeSource);
        this.messageService = new MessageService(this.langRepository, this.configSupplier);
        this.trashVault = new CleanupTrashVault();
        this.itemCleanupService = new ItemCleanupService(
                this.configSupplier,
                this.trashVault,
                this.messageService);
        this.entityCleanupService = new EntityCleanupService(
                this.configSupplier,
                this.messageService);
        this.lagMonitorService = new LagMonitorService(this.configSupplier);
        this.staffAlertService = new StaffAlertService(
                this.configSupplier,
                this.messageService);
        this.emergencyCoordinator = new EmergencyCoordinator(
                this.configSupplier,
                this.itemCleanupService,
                this.entityCleanupService,
                this.lagMonitorService,
                this.staffAlertService);
        this.villagerLimitService = new VillagerLimitService(
                this.configSupplier,
                this.messageService);
        this.lastTickMillis = this.timeSource.millis();
        this.langRepository.reload(config().general().language());
    }

    /**
     * Advances monotonic runtime timers and Phase 2+ schedulers on each server post-tick.
     */
    public void onServerTick() {
        if (closed) {
            return;
        }
        long delta = safeExecution.call("server_tick", () -> {
            long now = timeSource.millis();
            long clamped = TimeSource.clampTickDelta(lastTickMillis, now);
            lastTickMillis = now;
            elapsedMonotonicMillis += clamped;
            tickCount++;
            return clamped;
        }, 0L);

        safeExecution.run("item_cleanup_tick", () -> itemCleanupService.tick(server, delta));
        safeExecution.run("entity_cleanup_tick", () -> entityCleanupService.tick(server, delta));
        safeExecution.run("staff_alert_clock", () -> staffAlertService.advanceClock(delta));
        safeExecution.run("villager_limit_clock", () -> villagerLimitService.advanceClock(delta));

        LagMonitorService.LagSnapshot freshScan = safeExecution.call(
                "lag_monitor_tick",
                () -> lagMonitorService.tick(server, delta).orElse(null),
                null);
        if (freshScan != null) {
            safeExecution.run("staff_alert_tick", () -> staffAlertService.processHotspots(server, freshScan));
        }
        safeExecution.run("emergency_tick", () -> emergencyCoordinator.tick(server, delta, freshScan));
    }

    /**
     * Reloads server-side localization from disk/classpath using the active config language.
     *
     * @return sanitized active language code
     */
    public String reload() {
        String requested = config().general().language();
        return langRepository.reload(requested);
    }

    /**
     * Synchronizes runtime language state when {@link ConfigSnapshot} is reloaded.
     */
    public void onConfigReloaded(ConfigSnapshot snapshot) {
        if (closed || snapshot == null) {
            return;
        }
        String targetLanguage = snapshot.general().language();
        if (!targetLanguage.equals(langRepository.activeLanguage())) {
            langRepository.reload(targetLanguage);
        }
        itemCleanupService.onConfigReloaded(snapshot);
        entityCleanupService.onConfigReloaded(snapshot);
        lagMonitorService.onConfigReloaded(snapshot);
        staffAlertService.onConfigReloaded(snapshot);
        emergencyCoordinator.onConfigReloaded(snapshot);
        villagerLimitService.onConfigReloaded(snapshot);
        if (!snapshot.trashVault().enabled()) {
            trashVault.clear();
        }
    }

    public void onServerStopping() {
        ServerJanitor.LOGGER.debug(
                "[ServerJanitor] Server stopping after {} ticks ({} ms monotonic runtime).",
                tickCount,
                elapsedMonotonicMillis);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        trashVault.clear();
        itemCleanupService.resetSchedule();
        entityCleanupService.resetSchedule();
        lagMonitorService.reset();
        staffAlertService.reset();
        emergencyCoordinator.reset();
        villagerLimitService.reset();
        safeExecution.clearRateLimitState();
    }

    @Nullable
    public MinecraftServer server() {
        return server;
    }

    public ConfigSnapshot config() {
        ConfigSnapshot snapshot = configSupplier.get();
        return snapshot != null ? snapshot : ConfigSnapshot.DEFAULTS;
    }

    public Supplier<ConfigSnapshot> configSupplier() {
        return configSupplier;
    }

    public TimeSource timeSource() {
        return timeSource;
    }

    public SafeExecution safeExecution() {
        return safeExecution;
    }

    public LangRepository langRepository() {
        return langRepository;
    }

    public MessageService messageService() {
        return messageService;
    }

    public CleanupTrashVault trashVault() {
        return trashVault;
    }

    public ItemCleanupService itemCleanupService() {
        return itemCleanupService;
    }

    public EntityCleanupService entityCleanupService() {
        return entityCleanupService;
    }

    public LagMonitorService lagMonitorService() {
        return lagMonitorService;
    }

    public StaffAlertService staffAlertService() {
        return staffAlertService;
    }

    public EmergencyCoordinator emergencyCoordinator() {
        return emergencyCoordinator;
    }

    public VillagerLimitService villagerLimitService() {
        return villagerLimitService;
    }

    public long elapsedMonotonicMillis() {
        return elapsedMonotonicMillis;
    }

    public long tickCount() {
        return tickCount;
    }

    public boolean isClosed() {
        return closed;
    }
}
