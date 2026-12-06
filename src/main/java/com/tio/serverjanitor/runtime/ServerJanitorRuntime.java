package com.tio.serverjanitor.runtime;

import java.util.Objects;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.util.SafeExecution;
import com.tio.serverjanitor.util.TimeSource;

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
        this.lastTickMillis = this.timeSource.millis();
        this.langRepository.reload(config().general().language());
    }

    /**
     * Advances monotonic runtime timers on each server post-tick.
     */
    public void onServerTick() {
        if (closed) {
            return;
        }
        safeExecution.run("server_tick", () -> {
            long now = timeSource.millis();
            long delta = TimeSource.clampTickDelta(lastTickMillis, now);
            lastTickMillis = now;
            elapsedMonotonicMillis += delta;
            tickCount++;
        });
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
