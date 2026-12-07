package com.tio.serverjanitor.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;
import com.tio.serverjanitor.config.ConfigSnapshot.VillagerLimitMode;
import com.tio.serverjanitor.config.JanitorConfig;
import com.tio.serverjanitor.lang.LangRepository;
import com.tio.serverjanitor.monitor.EmergencyCoordinator;
import com.tio.serverjanitor.monitor.EmergencyCoordinator.EmergencyState;
import com.tio.serverjanitor.monitor.LagMonitorService.ChunkHotspot;
import com.tio.serverjanitor.monitor.StaffAlertService;
import com.tio.serverjanitor.runtime.ServerJanitorRuntime;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

final class JanitorCommandTest {

    private static final class CapturingCommandSource implements CommandSource {
        private final List<String> messages = new ArrayList<>();

        @Override
        public void sendSystemMessage(Component component) {
            messages.add(component.getString());
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }

        List<String> drain() {
            List<String> copy = List.copyOf(messages);
            messages.clear();
            return copy;
        }
    }

    @Test
    void enforcesPermissionsAndExecutesPublicAndStaffCommands(@TempDir Path tempDir) throws Exception {
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(defaultSnapshot("en_us", true, true));
        Path langDir = tempDir.resolve("lang");
        LangRepository langRepo = new LangRepository(langDir);

        try (ServerJanitorRuntime runtime = new ServerJanitorRuntime(null, configRef::get, clock::get, langRepo)) {
            CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
            JanitorCommand.register(dispatcher, () -> Optional.of(runtime));

            CapturingCommandSource playerSource = new CapturingCommandSource();
            CommandSourceStack nonOp = createSource(playerSource, 0);

            // Level 0 can run /janitor next
            int nextResult = dispatcher.execute("janitor next", nonOp);
            assertEquals(1, nextResult);
            List<String> nextMessages = playerSource.drain();
            assertEquals(2, nextMessages.size());
            assertTrue(nextMessages.get(0).contains("300s"));
            assertTrue(nextMessages.get(1).contains("600s"));

            // Level 0 is rejected from every OP subcommand
            for (String opCmd : List.of(
                    "janitor status",
                    "janitor inspect",
                    "janitor clean items",
                    "janitor clean items all",
                    "janitor clean items dominant",
                    "janitor clean entities",
                    "janitor clean chunk minecraft:overworld 0 0",
                    "janitor trash",
                    "janitor protect list",
                    "janitor protect add minecraft:diamond",
                    "janitor protect remove #minecraft:shulker_boxes",
                    "janitor tp minecraft:overworld 0 64 0",
                    "janitor ack",
                    "janitor reload")) {
                assertThrows(
                        CommandSyntaxException.class,
                        () -> dispatcher.execute(opCmd, nonOp),
                        () -> "Expected permission failure for non-OP running: " + opCmd);
            }

            // OP source (level >= 2)
            CapturingCommandSource opCapture = new CapturingCommandSource();
            CommandSourceStack op = createSource(opCapture, 2);

            assertEquals(1, dispatcher.execute("janitor status", op));
            List<String> statusLines = opCapture.drain();
            assertTrue(statusLines.stream().anyMatch(line -> line.contains("Server Janitor Status")));
            assertTrue(statusLines.stream().anyMatch(line -> line.contains("NORMAL")));
            assertTrue(statusLines.stream().anyMatch(line -> line.contains("Trash Vault")));
            assertTrue(statusLines.stream().anyMatch(line -> line.contains("Villager Limit")));

            assertEquals(1, dispatcher.execute("janitor inspect", op));
            List<String> inspectLines = opCapture.drain();
            assertTrue(inspectLines.stream().anyMatch(line -> line.contains("Lag Inspection")));
            assertTrue(inspectLines.stream().anyMatch(line -> line.contains("No loaded non-player entities")));

            // /janitor ack when idle vs active escalation
            assertEquals(0, dispatcher.execute("janitor ack", op));
            assertTrue(opCapture.drain().getFirst().contains("no active lag escalation"));

            // Force sustained MSPT escalation via null-server fallback state check using EmergencyCoordinator
            assertEquals(EmergencyState.NORMAL, runtime.emergencyCoordinator().state());

            // Manual clean commands execute cleanly against null server (no crashes)
            assertEquals(0, dispatcher.execute("janitor clean items", op));
            assertTrue(opCapture.drain().getFirst().contains("Removed 0 ground item stacks"));

            assertEquals(0, dispatcher.execute("janitor clean items all", op));
            assertTrue(opCapture.drain().getFirst().contains("Removed 0 ground item stacks"));

            assertEquals(0, dispatcher.execute("janitor clean items dominant", op));
            assertTrue(opCapture.drain().getFirst().contains("No dominant ground item types"));

            assertEquals(0, dispatcher.execute("janitor clean entities", op));
            assertTrue(opCapture.drain().getFirst().contains("Removed 0 whitelisted entities"));

            assertEquals(0, dispatcher.execute("janitor clean chunk minecraft:overworld 2 -3", op));
            assertTrue(opCapture.drain().getFirst().contains("Chunk cleanup in minecraft:overworld (2, -3) [*]"));

            assertEquals(0, dispatcher.execute("janitor clean chunk minecraft:overworld 2 -3 minecraft:zombie", op));
            assertTrue(opCapture.drain().getFirst().contains("[minecraft:zombie]"));

            assertEquals(0, dispatcher.execute("janitor clean chunk minecraft:overworld 2 -3 minecraft:nonexistent_mob", op));
            assertTrue(opCapture.drain().getFirst().contains("Unknown entity type"));

            // Player-only commands report clean localized errors when executed by console
            assertEquals(0, dispatcher.execute("janitor trash", op));
            assertTrue(opCapture.drain().getFirst().contains("only be executed by a player"));

            assertEquals(0, dispatcher.execute("janitor protect add", op));
            assertTrue(opCapture.drain().getFirst().contains("only be executed by a player"));

            assertEquals(0, dispatcher.execute("janitor tp minecraft:overworld 10 64 -20", op));
            assertTrue(opCapture.drain().getFirst().contains("only be executed by a player"));

            // /janitor reload re-reads edited external language JSON on disk
            Path enLangFile = langDir.resolve("en_us.json");
            String originalJson = Files.readString(enLangFile, StandardCharsets.UTF_8);
            String customized = originalJson.replace(
                    "Reloaded Server Janitor configuration and language files ({language}).",
                    "Custom reload banner ({language})!");
            Files.writeString(enLangFile, customized, StandardCharsets.UTF_8);

            assertEquals(1, dispatcher.execute("janitor reload", op));
            assertTrue(opCapture.drain().getFirst().contains("Custom reload banner (en_us)!"));
        }
    }

    @Test
    void protectSubcommandsMutateConfigSafelyAndProvideSuggestions(@TempDir Path tempDir) throws Exception {
        List<String> originalRules = List.copyOf(JanitorConfig.getProtectedItemRules());
        LangRepository langRepo = new LangRepository(tempDir.resolve("lang"));

        try (ServerJanitorRuntime runtime = new ServerJanitorRuntime(
                null,
                JanitorConfig::snapshot,
                () -> 1_000L,
                langRepo)) {
            CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
            JanitorCommand.register(dispatcher, () -> Optional.of(runtime));
            CapturingCommandSource capture = new CapturingCommandSource();
            CommandSourceStack op = createSource(capture, 2);

            assertEquals(1, dispatcher.execute("janitor protect list", op));
            assertTrue(capture.drain().getFirst().contains("#minecraft:shulker_boxes"));

            assertEquals(1, dispatcher.execute("janitor protect add minecraft:nether_star", op));
            assertTrue(capture.drain().getFirst().contains("Added minecraft:nether_star"));

            assertEquals(0, dispatcher.execute("janitor protect add minecraft:nether_star", op));
            assertTrue(capture.drain().getFirst().contains("already in protected items"));

            assertEquals(1, dispatcher.execute("janitor protect add modid:*", op));
            assertTrue(capture.drain().getFirst().contains("Added modid:*"));

            assertEquals(1, dispatcher.execute("janitor protect add #c:ores", op));
            assertTrue(capture.drain().getFirst().contains("Added #c:ores"));

            assertEquals(0, dispatcher.execute("janitor protect add invalid rule!", op));
            assertTrue(capture.drain().getFirst().contains("Invalid protection rule"));

            // Completion suggestions for /janitor protect remove
            ParseResults<CommandSourceStack> parse = dispatcher.parse("janitor protect remove ", op);
            Suggestions suggestions = dispatcher.getCompletionSuggestions(parse).get();
            List<String> suggestedTexts = suggestions.getList().stream().map(s -> s.getText()).toList();
            assertTrue(suggestedTexts.contains("minecraft:nether_star"));
            assertTrue(suggestedTexts.contains("modid:*"));
            assertTrue(suggestedTexts.contains("#c:ores"));

            assertEquals(1, dispatcher.execute("janitor protect remove minecraft:nether_star", op));
            assertTrue(capture.drain().getFirst().contains("Removed minecraft:nether_star"));
            assertEquals(1, dispatcher.execute("janitor protect remove modid:*", op));
            capture.drain();
            assertEquals(1, dispatcher.execute("janitor protect remove #c:ores", op));
            capture.drain();

            assertEquals(0, dispatcher.execute("janitor protect remove minecraft:nether_star", op));
            assertTrue(capture.drain().getFirst().contains("was not found"));
        } finally {
            for (String rule : List.copyOf(JanitorConfig.getProtectedItemRules())) {
                if (!originalRules.contains(rule)) {
                    JanitorConfig.removeProtectedItem(rule);
                }
            }
            for (String rule : originalRules) {
                JanitorConfig.addProtectedItem(rule);
            }
        }
    }

    @Test
    void alertButtonCommandsParseCleanlyAgainstCommandTree(@TempDir Path tempDir) {
        LangRepository langRepo = new LangRepository(tempDir.resolve("lang"));
        try (ServerJanitorRuntime runtime = new ServerJanitorRuntime(
                null,
                () -> ConfigSnapshot.DEFAULTS,
                () -> 1_000L,
                langRepo)) {
            CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
            JanitorCommand.register(dispatcher, () -> Optional.of(runtime));
            CommandSourceStack op = createSource(new CapturingCommandSource(), 2);

            ChunkHotspot hotspot = new ChunkHotspot(
                    ResourceLocation.parse("minecraft:overworld"),
                    4,
                    -7,
                    120,
                    ResourceLocation.parse("minecraft:zombie"),
                    100,
                    70,
                    64,
                    -105,
                    Map.of(ResourceLocation.parse("minecraft:zombie"), 100));

            String tpCmd = stripLeadingSlash(StaffAlertService.formatTeleportCommand(hotspot));
            String cleanChunkCmd = stripLeadingSlash(StaffAlertService.formatCleanChunkCommand(hotspot));

            ParseResults<CommandSourceStack> tpParsed = dispatcher.parse(tpCmd, op);
            assertTrue(tpParsed.getExceptions().isEmpty(), () -> "Failed parsing: " + tpCmd);
            assertFalse(tpParsed.getContext().getNodes().isEmpty());

            ParseResults<CommandSourceStack> cleanParsed = dispatcher.parse(cleanChunkCmd, op);
            assertTrue(cleanParsed.getExceptions().isEmpty(), () -> "Failed parsing: " + cleanChunkCmd);
            assertFalse(cleanParsed.getContext().getNodes().isEmpty());
        }
    }

    @Test
    void acknowledgeCommandReportsIdleStateWhenNoEscalationIsActive(@TempDir Path tempDir) throws CommandSyntaxException {
        AtomicReference<ConfigSnapshot> configRef = new AtomicReference<>(defaultSnapshot("en_us", true, true));
        LangRepository langRepo = new LangRepository(tempDir.resolve("lang"));
        try (ServerJanitorRuntime runtime = new ServerJanitorRuntime(null, configRef::get, () -> 1_000L, langRepo)) {
            CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
            JanitorCommand.register(dispatcher, () -> Optional.of(runtime));
            CapturingCommandSource capture = new CapturingCommandSource();
            CommandSourceStack op = createSource(capture, 2);

            EmergencyCoordinator coordinator = runtime.emergencyCoordinator();
            assertFalse(coordinator.acknowledge());
            assertEquals(0, dispatcher.execute("janitor ack", op));
            assertTrue(capture.drain().getFirst().contains("no active lag escalation"));
        }
    }

    private static CommandSourceStack createSource(CommandSource source, int permissionLevel) {
        return new CommandSourceStack(
                source,
                Vec3.ZERO,
                Vec2.ZERO,
                null,
                permissionLevel,
                "TestCaller",
                Component.literal("TestCaller"),
                null,
                null);
    }

    private static String stripLeadingSlash(String command) {
        return command.startsWith("/") ? command.substring(1) : command;
    }

    private static ConfigSnapshot defaultSnapshot(
            String language,
            boolean itemCleanupEnabled,
            boolean entityCleanupEnabled) {
        return ConfigSnapshot.fromRaw(
                language,
                List.of(),
                BroadcastChannel.CHAT,
                true,
                itemCleanupEnabled,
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
                entityCleanupEnabled,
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
                true,
                5,
                80,
                60,
                false,
                VillagerLimitMode.RADIUS,
                20,
                32,
                true,
                true);
    }
}
