package com.tio.serverjanitor;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/**
 * Main mod entrypoint for Server Janitor.
 *
 * <p>Server Janitor is strictly 100% server-side and zero-mixin in v1.
 */
@Mod(ServerJanitor.MODID)
public final class ServerJanitor {
    public static final String MODID = "serverjanitor";
    public static final Logger LOGGER = LogUtils.getLogger();

    public ServerJanitor(IEventBus modEventBus, ModContainer modContainer) {
        LOGGER.info("Server Janitor initialized (100% server-side, zero-mixin mode).");
    }
}
