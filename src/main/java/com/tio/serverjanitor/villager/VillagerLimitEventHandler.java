package com.tio.serverjanitor.villager;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.runtime.ServerJanitorRuntime;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent;
import net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent;
import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
import net.neoforged.neoforge.event.entity.living.LivingConversionEvent;

/**
 * Instance-scoped NeoForge event adapter forwarding villager breeding, conversion, spawn, and
 * portal-travel events to {@link VillagerLimitService} under {@code SafeExecution}.
 */
public final class VillagerLimitEventHandler {
    private final Supplier<Optional<ServerJanitorRuntime>> runtimeSupplier;

    public VillagerLimitEventHandler(Supplier<Optional<ServerJanitorRuntime>> runtimeSupplier) {
        this.runtimeSupplier = Objects.requireNonNull(runtimeSupplier, "runtimeSupplier");
    }

    public void onBabyEntitySpawn(BabyEntitySpawnEvent event) {
        if (!(event.getChild() instanceof Villager)
                && !(event.getParentA() instanceof Villager)
                && !(event.getParentB() instanceof Villager)) {
            return;
        }
        if (!(event.getParentA().level() instanceof ServerLevel level)) {
            return;
        }
        ServerJanitorRuntime runtime = resolveEnabledRuntime(level.getServer());
        if (runtime == null) {
            return;
        }
        runtime.safeExecution().run("villager_baby_spawn", () -> {
            if (runtime.villagerLimitService().shouldBlockBabySpawn(
                    level,
                    event.getParentA().position(),
                    event.getChild())) {
                event.setCanceled(true);
            }
        });
    }

    public void onLivingConversionPre(LivingConversionEvent.Pre event) {
        if (event.getOutcome() != EntityType.VILLAGER) {
            return;
        }
        if (!(event.getEntity().level() instanceof ServerLevel level)) {
            return;
        }
        ServerJanitorRuntime runtime = resolveEnabledRuntime(level.getServer());
        if (runtime == null) {
            return;
        }
        runtime.safeExecution().run("villager_conversion_pre", () -> {
            if (runtime.villagerLimitService().shouldBlockConversion(level, event.getEntity().position())) {
                event.setCanceled(true);
                event.setConversionTimer(VillagerLimitService.CONVERSION_RETRY_DELAY_TICKS);
            }
        });
    }

    public void onFinalizeSpawn(FinalizeSpawnEvent event) {
        if (event.isSpawnCancelled() || !(event.getEntity() instanceof Villager villager)) {
            return;
        }
        ServerJanitorRuntime runtime = resolveEnabledRuntime(event.getLevel().getServer());
        if (runtime == null) {
            return;
        }
        runtime.safeExecution().run("villager_finalize_spawn", () -> {
            Vec3 spawnPos = new Vec3(event.getX(), event.getY(), event.getZ());
            if (runtime.villagerLimitService().shouldBlockFinalizeSpawn(
                    event.getLevel(),
                    spawnPos,
                    event.getSpawnType(),
                    villager)) {
                event.setSpawnCancelled(true);
            }
        });
    }

    public void onEntityTravelToDimension(EntityTravelToDimensionEvent event) {
        if (event.isCanceled() || !(event.getEntity() instanceof Villager villager)) {
            return;
        }
        if (!(villager.level() instanceof ServerLevel level)) {
            return;
        }
        ServerJanitorRuntime runtime = resolveEnabledRuntime(level.getServer());
        if (runtime == null) {
            return;
        }
        runtime.safeExecution().run("villager_dimension_travel", () ->
                runtime.villagerLimitService().markTravelingAcrossDimensions(villager.getUUID()));
    }

    public void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.loadedFromDisk() || !(event.getEntity() instanceof Villager villager)) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        ServerJanitorRuntime runtime = resolveEnabledRuntime(level.getServer());
        if (runtime == null) {
            return;
        }
        runtime.safeExecution().run("villager_join_level", () -> {
            if (runtime.villagerLimitService().shouldBlockEntityJoin(level, villager, event.loadedFromDisk())) {
                event.setCanceled(true);
            }
        });
    }

    @Nullable
    private ServerJanitorRuntime resolveEnabledRuntime(@Nullable MinecraftServer server) {
        if (server == null) {
            return null;
        }
        ServerJanitorRuntime runtime = runtimeSupplier.get().orElse(null);
        if (runtime == null || runtime.isClosed() || runtime.server() != server) {
            return null;
        }
        return runtime.config().villagerLimit().enabled() ? runtime : null;
    }
}
