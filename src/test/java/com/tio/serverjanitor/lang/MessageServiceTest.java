package com.tio.serverjanitor.lang;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.tio.serverjanitor.config.ConfigSnapshot;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextColor;

final class MessageServiceTest {

    @Test
    void parsesLegacyFormattingCodesAndPreservesUnknownLiterals() {
        MutableComponent parsed = MessageService.parseLegacyFormatting("&c&lAlert &aOK &rPlain &z &");

        assertEquals("Alert OK Plain &z &", parsed.getString());
        assertEquals(3, parsed.getSiblings().size());

        Component first = parsed.getSiblings().get(0);
        assertEquals("Alert ", first.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), first.getStyle().getColor());
        assertTrue(first.getStyle().isBold());

        Component second = parsed.getSiblings().get(1);
        assertEquals("OK ", second.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GREEN), second.getStyle().getColor());
        // Color codes reset bold in legacy formatting
        assertEquals(false, second.getStyle().isBold());

        Component third = parsed.getSiblings().get(2);
        assertEquals("Plain &z &", third.getString());
        assertNull(third.getStyle().getColor());
    }

    @Test
    void substitutesPlaceholdersSafelyWithoutRegexOrColorInjection() {
        // Untrusted item name with '$', '\', '&c', and '{other}' must render literally
        MutableComponent msg = MessageService.formatTemplate(
                "&ePicked up &f{item}&e x{count} {unknown}",
                Map.of(
                        "item", "&c$100 \\ {count}",
                        "count", 5));

        assertEquals("Picked up &c$100 \\ {count} x5 {unknown}", msg.getString());
    }

    @Test
    void buildsPrefixedMessagesAndClickableComponents(@TempDir Path tempDir) {
        LangRepository repo = new LangRepository(tempDir);
        repo.reload("en_us");
        MessageService service = new MessageService(repo, () -> ConfigSnapshot.DEFAULTS);

        MutableComponent prefixed = service.formatPrefixed(
                "serverjanitor.command.next.scheduled",
                Map.of("seconds", 42));
        assertTrue(prefixed.getString().startsWith("[ServerJanitor] "));
        assertTrue(prefixed.getString().contains("42s"));

        MutableComponent tpButton = service.clickableRunCommand(
                "&b[Teleport]",
                "/janitor tp minecraft:overworld 10 64 -20",
                "&7Click to teleport");
        assertEquals("[Teleport]", tpButton.getString());
        ClickEvent click = tpButton.getStyle().getClickEvent();
        assertNotNull(click);
        assertEquals(ClickEvent.Action.RUN_COMMAND, click.getAction());
        assertEquals("/janitor tp minecraft:overworld 10 64 -20", click.getValue());
        HoverEvent hover = tpButton.getStyle().getHoverEvent();
        assertNotNull(hover);
        Component hoverText = hover.getValue(HoverEvent.Action.SHOW_TEXT);
        assertNotNull(hoverText);
        assertEquals("Click to teleport", hoverText.getString());

        MutableComponent cleanButton = service.clickableSuggestCommand(
                "&e[Clean Chunk]",
                "/janitor clean chunk minecraft:overworld 1 -2 minecraft:zombie",
                "&7Pre-fill command");
        ClickEvent suggest = cleanButton.getStyle().getClickEvent();
        assertNotNull(suggest);
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, suggest.getAction());

        MutableComponent componentRun = service.clickableRunCommand(
                Component.literal("[Action]"),
                "/janitor ack",
                Component.literal("Acknowledge"));
        assertEquals("[Action]", componentRun.getString());
        assertEquals(ClickEvent.Action.RUN_COMMAND, componentRun.getStyle().getClickEvent().getAction());
        assertEquals("/janitor ack", componentRun.getStyle().getClickEvent().getValue());
        assertEquals("Acknowledge", componentRun.getStyle().getHoverEvent().getValue(HoverEvent.Action.SHOW_TEXT).getString());

        MutableComponent componentSuggest = service.clickableSuggestCommand(
                Component.literal("[Suggest]"),
                "/janitor clean items",
                null);
        assertEquals("[Suggest]", componentSuggest.getString());
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, componentSuggest.getStyle().getClickEvent().getAction());
        assertNull(componentSuggest.getStyle().getHoverEvent());
    }
}
