package com.tio.serverjanitor.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.lang.MessageService;
import com.tio.serverjanitor.monitor.LagMonitorService.ChunkHotspot;
import com.tio.serverjanitor.monitor.LagMonitorService.LagSnapshot;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;

final class StaffAlertServiceTest {

    @Test
    void buildsHotspotAlertWithClickableTeleportAndCleanChunkInBothLanguages(@TempDir Path tempDir) {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithAlerts(true, 80, 60, "en_us"));
        LangRepository repo = new LangRepository(tempDir.resolve("lang"));
        repo.reload("en_us");
        MessageService messages = new MessageService(repo, configRef::get);
        StaffAlertService alerts = new StaffAlertService(configRef::get, messages);

        ChunkHotspot hotspot = new ChunkHotspot(
                ResourceLocation.parse("minecraft:overworld"),
                4,
                -7,
                125,
                ResourceLocation.parse("minecraft:zombie"),
                110,
                70,
                64,
                -105,
                Map.of(ResourceLocation.parse("minecraft:zombie"), 110));

        MutableComponent enAlert = alerts.buildHotspotAlert(hotspot);
        String enText = enAlert.getString();
        assertTrue(enText.contains("[ServerJanitor] "));
        assertTrue(enText.contains("minecraft:overworld"));
        assertTrue(enText.contains("125"));
        assertTrue(enText.contains("[Teleport]"));
        assertTrue(enText.contains("[Clean Chunk]"));

        List<ClickEvent> clicks = new ArrayList<>();
        List<HoverEvent> hovers = new ArrayList<>();
        collectEvents(enAlert, clicks, hovers);
        assertEquals(2, clicks.size());
        assertEquals(ClickEvent.Action.RUN_COMMAND, clicks.get(0).getAction());
        assertEquals("/janitor tp minecraft:overworld 70 64 -105", clicks.get(0).getValue());
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, clicks.get(1).getAction());
        assertEquals("/janitor clean chunk minecraft:overworld 4 -7 minecraft:zombie", clicks.get(1).getValue());
        assertEquals(2, hovers.size());

        // Switch to pt_br
        repo.reload("pt_br");
        MutableComponent ptAlert = alerts.buildHotspotAlert(hotspot);
        String ptText = ptAlert.getString();
        assertTrue(ptText.contains("[Teleportar]"));
        assertTrue(ptText.contains("[Limpar Chunk]"));
        assertTrue(ptText.contains("Foco de lag"));
    }

    @Test
    void enforcesHotspotCooldownAndAllowsEmergencyEscalationBypass(@TempDir Path tempDir) {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(snapshotWithAlerts(true, 80, 60, "en_us"));
        LangRepository repo = new LangRepository(tempDir.resolve("lang"));
        repo.reload("en_us");
        MessageService messages = new MessageService(repo, configRef::get);

        List<Component> opAlerts = new ArrayList<>();
        List<Component> broadcasts = new ArrayList<>();
        StaffAlertService alerts = new StaffAlertService(configRef::get, messages, opAlerts::add, broadcasts::add);

        ChunkHotspot hotspot1 = new ChunkHotspot(
                ResourceLocation.parse("minecraft:overworld"),
                1, 2, 95,
                ResourceLocation.parse("minecraft:zombie"), 90,
                20, 64, 36,
                Map.of(ResourceLocation.parse("minecraft:zombie"), 90));
        ChunkHotspot hotspot2 = new ChunkHotspot(
                ResourceLocation.parse("minecraft:the_nether"),
                -3, 5, 85,
                ResourceLocation.parse("minecraft:zombified_piglin"), 85,
                -40, 72, 82,
                Map.of(ResourceLocation.parse("minecraft:zombified_piglin"), 85));

        LagSnapshot snapshot = new LagSnapshot(5_000L, 28.0, 0, 180, List.of(hotspot1, hotspot2));

        assertTrue(alerts.processHotspots(null, snapshot));
        assertEquals(1, opAlerts.size());

        // Suppressed within 60s cooldown (including singleplayer pause delta clamping)
        alerts.advanceClock(600_000L); // clamped to 1,000ms
        assertFalse(alerts.processHotspots(null, snapshot));
        assertEquals(1, opAlerts.size());

        // Emergency escalation must bypass routine hotspot cooldown
        alerts.alertEmergencyEscalation(null, 62.5, 520, 60, hotspot1);
        assertEquals(2, opAlerts.size());
        assertTrue(opAlerts.get(1).getString().contains("62.5ms"));
        assertTrue(opAlerts.get(1).getString().contains("[Teleport]"));

        // Generic emergency escalation (no hotspot)
        alerts.alertEmergencyEscalation(null, 75.0, 40, 60, null);
        assertEquals(3, opAlerts.size());
        assertTrue(opAlerts.get(2).getString().contains("/janitor ack"));

        // Advance remaining 59s -> cooldown expires, second hotspot fires (first is also expired, picks top)
        for (int i = 0; i < 59; i++) {
            alerts.advanceClock(1_000L);
        }
        assertTrue(alerts.processHotspots(null, snapshot));
        assertEquals(4, opAlerts.size());

        // Disabled lagAlerts suppresses processHotspots
        ConfigSnapshot disabled = snapshotWithAlerts(false, 80, 60, "en_us");
        configRef.set(disabled);
        alerts.onConfigReloaded(disabled);
        assertFalse(alerts.processHotspots(null, snapshot));
        assertEquals(4, opAlerts.size());
    }

    private static void collectEvents(Component component, List<ClickEvent> clicks, List<HoverEvent> hovers) {
        ClickEvent click = component.getStyle().getClickEvent();
        if (click != null) {
            clicks.add(click);
        }
        HoverEvent hover = component.getStyle().getHoverEvent();
        if (hover != null) {
            assertNotNull(hover.getValue(HoverEvent.Action.SHOW_TEXT));
            hovers.add(hover);
        }
        for (Component sibling : component.getSiblings()) {
            collectEvents(sibling, clicks, hovers);
        }
    }

    private static ConfigSnapshot snapshotWithAlerts(
            boolean lagAlertsEnabled,
            int chunkEntityAlertThreshold,
            int alertCooldownSeconds,
            String language) {
        return ConfigSnapshot.fromRaw(
                language,
                List.of(),
                BroadcastChannel.CHAT,
                true,
                true,
                300,
                ConfigSnapshot.DEFAULT_WARNING_SECONDS,
                15,
                ConfigSnapshot.DEFAULT_PROTECTED_ITEMS,
                true,
                true,
                true,
                true,
                false,
                ConfigSnapshot.DEFAULT_TRASH_IGNORED_ITEMS,
                true,
                600,
                true,
                ConfigSnapshot.DEFAULT_NEVER_REMOVE_ENTITIES,
                ConfigSnapshot.DEFAULT_WHITELISTED_ENTITIES,
                true,
                50.0,
                6,
                500,
                100,
                45,
                50,
                20,
                60,
                120,
                true,
                100,
                30,
                lagAlertsEnabled,
                5,
                chunkEntityAlertThreshold,
                alertCooldownSeconds,
                false,
                VillagerLimitMode.RADIUS,
                20,
                32,
                true,
                true);
    }
}
