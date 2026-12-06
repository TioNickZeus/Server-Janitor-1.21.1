package com.tio.serverjanitor.runtime;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.util.TimeSource;

import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Instance-scoped NeoForge event adapter creating, ticking, and tearing down
 * {@link ServerJanitorRuntime} per {@link MinecraftServer} lifecycle.
 */
public final class ServerLifecycleHandler {
    private final Supplier<ConfigSnapshot> configSupplier;
    private final TimeSource timeSource;
    private final Supplier<Path> langDirectorySupplier;
    private final AtomicReference<ServerJanitorRuntime> activeRuntime = new AtomicReference<>();

    public ServerLifecycleHandler(
            Supplier<ConfigSnapshot> configSupplier,
            TimeSource timeSource,
            Supplier<Path> langDirectorySupplier) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.timeSource = Objects.requireNonNull(timeSource, "timeSource");
        this.langDirectorySupplier = Objects.requireNonNull(langDirectorySupplier, "langDirectorySupplier");
    }

    public void onServerAboutToStart(ServerAboutToStartEvent event) {
        MinecraftServer server = event.getServer();
        LangRepository langRepository = new LangRepository(langDirectorySupplier.get());
        ServerJanitorRuntime runtime = new ServerJanitorRuntime(
                server,
                configSupplier,
                timeSource,
                langRepository);
        ServerJanitorRuntime previous = activeRuntime.getAndSet(runtime);
        if (previous != null) {
            previous.close();
        }
        ServerJanitor.LOGGER.info(
                "[ServerJanitor] Initialized server runtime (language='{}').",
                langRepository.activeLanguage());
    }

    public void onServerTick(ServerTickEvent.Post event) {
        ServerJanitorRuntime runtime = activeRuntime.get();
        if (runtime != null && runtime.server() == event.getServer()) {
            runtime.onServerTick();
        }
    }

    public void onServerStopping(ServerStoppingEvent event) {
        ServerJanitorRuntime runtime = activeRuntime.get();
        if (runtime != null && runtime.server() == event.getServer()) {
            runtime.safeExecution().run("server_stopping", runtime::onServerStopping);
        }
    }

    public void onServerStopped(ServerStoppedEvent event) {
        ServerJanitorRuntime runtime = activeRuntime.get();
        if (runtime != null
                && runtime.server() == event.getServer()
                && activeRuntime.compareAndSet(runtime, null)) {
            runtime.close();
            ServerJanitor.LOGGER.info("[ServerJanitor] Disposed server runtime.");
        }
    }

    public void onConfigReloaded(ConfigSnapshot snapshot) {
        ServerJanitorRuntime runtime = activeRuntime.get();
        if (runtime != null) {
            runtime.safeExecution().run("config_reload", () -> runtime.onConfigReloaded(snapshot));
        }
    }

    public Optional<ServerJanitorRuntime> runtime() {
        return Optional.ofNullable(activeRuntime.get());
    }
}
