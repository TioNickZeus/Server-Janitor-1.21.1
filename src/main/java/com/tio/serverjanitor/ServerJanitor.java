package com.tio.serverjanitor;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.tio.serverjanitor.command.JanitorCommand;
import com.tio.serverjanitor.config.JanitorConfig;
import com.tio.serverjanitor.runtime.ServerLifecycleHandler;
import com.tio.serverjanitor.util.TimeSource;
import com.tio.serverjanitor.villager.VillagerLimitEventHandler;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Main mod entrypoint for Server Janitor.
 *
 * <p>Server Janitor is strictly 100% server-side and zero-mixin in v1.
 */
@Mod(ServerJanitor.MODID)
public final class ServerJanitor {
    public static final String MODID = "serverjanitor";
    public static final Logger LOGGER = LogUtils.getLogger();

    private final ServerLifecycleHandler lifecycleHandler;
    private final VillagerLimitEventHandler villagerLimitEventHandler;

    public ServerJanitor(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, JanitorConfig.SPEC);

        this.lifecycleHandler = new ServerLifecycleHandler(
                JanitorConfig::snapshot,
                TimeSource.SYSTEM,
                () -> FMLPaths.CONFIGDIR.get().resolve(MODID).resolve("lang"));
        this.villagerLimitEventHandler = new VillagerLimitEventHandler(lifecycleHandler::runtime);

        modEventBus.addListener(ModConfigEvent.Loading.class, JanitorConfig::onConfigLoad);
        modEventBus.addListener(ModConfigEvent.Reloading.class, event -> {
            JanitorConfig.onConfigReload(event);
            lifecycleHandler.onConfigReloaded(JanitorConfig.snapshot());
        });
        modEventBus.addListener(ModConfigEvent.Unloading.class, JanitorConfig::onConfigUnload);

        NeoForge.EVENT_BUS.addListener(lifecycleHandler::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(lifecycleHandler::onServerTick);
        NeoForge.EVENT_BUS.addListener(lifecycleHandler::onServerStopping);
        NeoForge.EVENT_BUS.addListener(lifecycleHandler::onServerStopped);

        NeoForge.EVENT_BUS.addListener(villagerLimitEventHandler::onBabyEntitySpawn);
        NeoForge.EVENT_BUS.addListener(villagerLimitEventHandler::onLivingConversionPre);
        NeoForge.EVENT_BUS.addListener(villagerLimitEventHandler::onFinalizeSpawn);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, villagerLimitEventHandler::onEntityTravelToDimension);
        NeoForge.EVENT_BUS.addListener(villagerLimitEventHandler::onEntityJoinLevel);
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                JanitorCommand.register(event.getDispatcher(), lifecycleHandler::runtime));

        LOGGER.info("Server Janitor initialized (100% server-side, zero-mixin mode).");
    }

    public ServerLifecycleHandler lifecycleHandler() {
        return lifecycleHandler;
    }

    public VillagerLimitEventHandler villagerLimitEventHandler() {
        return villagerLimitEventHandler;
    }
}
