package com.tio.serverjanitor.lang;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.config.ConfigSnapshot;
import com.tio.serverjanitor.config.ConfigSnapshot.BroadcastChannel;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

/**
 * Server-side message formatter and delivery helper.
 *
 * <p>Resolves templates from {@link LangRepository}, translates legacy {@code &} formatting codes into
 * vanilla styled {@link Component}s, substitutes {@code {placeholder}} tokens safely without regex
 * or formatting injection, and delivers messages to vanilla clients over standard mechanics.
 */
public final class MessageService {
    public static final String PREFIX_KEY = "serverjanitor.prefix";

    private final LangRepository langRepository;
    private final Supplier<ConfigSnapshot> configSupplier;

    public MessageService(LangRepository langRepository, Supplier<ConfigSnapshot> configSupplier) {
        this.langRepository = Objects.requireNonNull(langRepository, "langRepository");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
    }

    public MutableComponent format(String key) {
        return parseLegacyFormatting(langRepository.getRaw(key));
    }

    public MutableComponent format(String key, Map<String, ?> placeholders) {
        return formatTemplate(langRepository.getRaw(key), placeholders);
    }

    public MutableComponent formatPrefixed(String key) {
        return formatPrefixed(key, Map.of());
    }

    public MutableComponent formatPrefixed(String key, Map<String, ?> placeholders) {
        MutableComponent root = Component.empty();
        if (langRepository.hasKey(PREFIX_KEY)) {
            root.append(parseLegacyFormatting(langRepository.getRaw(PREFIX_KEY)));
        }
        root.append(format(key, placeholders));
        return root;
    }

    /**
     * Parses legacy {@code &} formatting codes ({@code 0-9}, {@code a-f}, {@code k-o}, {@code r})
     * into a vanilla {@link MutableComponent}. Unknown codes and trailing {@code &} remain literal.
     */
    public static MutableComponent parseLegacyFormatting(String raw) {
        return formatTemplate(raw, Map.of());
    }

    /**
     * Single-pass template parser supporting {@code &} legacy formatting codes and {@code {placeholder}} tokens.
     *
     * <p>String/primitive placeholder values are inserted literally using the active {@link Style} so
     * untrusted text (e.g., item names or player names) cannot inject {@code &} formatting codes or
     * recursively expand additional placeholders. {@link Component} values are appended as child components.
     */
    public static MutableComponent formatTemplate(String template, Map<String, ?> placeholders) {
        if (template == null || template.isEmpty()) {
            return Component.empty();
        }
        Map<String, ?> safePlaceholders = placeholders == null ? Map.of() : placeholders;

        MutableComponent root = Component.empty();
        StringBuilder buffer = new StringBuilder();
        Style currentStyle = Style.EMPTY;

        int i = 0;
        int len = template.length();
        while (i < len) {
            char ch = template.charAt(i);
            if (ch == '&' && i + 1 < len) {
                ChatFormatting formatting = ChatFormatting.getByCode(template.charAt(i + 1));
                if (formatting != null) {
                    flushText(root, buffer, currentStyle);
                    currentStyle = currentStyle.applyLegacyFormat(formatting);
                    i += 2;
                    continue;
                }
            } else if (ch == '{' && !safePlaceholders.isEmpty()) {
                int closeIndex = template.indexOf('}', i + 1);
                if (closeIndex > i + 1) {
                    String token = template.substring(i + 1, closeIndex);
                    if (safePlaceholders.containsKey(token)) {
                        Object value = safePlaceholders.get(token);
                        if (value instanceof Component componentValue) {
                            flushText(root, buffer, currentStyle);
                            root.append(componentValue);
                        } else if (value != null) {
                            buffer.append(value);
                        }
                        i = closeIndex + 1;
                        continue;
                    }
                }
            }
            buffer.append(ch);
            i++;
        }

        flushText(root, buffer, currentStyle);
        return root;
    }

    public MutableComponent clickableRunCommand(String rawLabel, String command, String rawHover) {
        Component hover = (rawHover == null || rawHover.isEmpty())
                ? null
                : parseLegacyFormatting(rawHover);
        return clickableRunCommand(parseLegacyFormatting(rawLabel), command, hover);
    }

    public MutableComponent clickableRunCommand(
            Component label,
            String command,
            @Nullable Component hover) {
        return clickable(label, ClickEvent.Action.RUN_COMMAND, command, hover);
    }

    public MutableComponent clickableSuggestCommand(String rawLabel, String command, String rawHover) {
        Component hover = (rawHover == null || rawHover.isEmpty())
                ? null
                : parseLegacyFormatting(rawHover);
        return clickableSuggestCommand(parseLegacyFormatting(rawLabel), command, hover);
    }

    public MutableComponent clickableSuggestCommand(
            Component label,
            String command,
            @Nullable Component hover) {
        return clickable(label, ClickEvent.Action.SUGGEST_COMMAND, command, hover);
    }

    private MutableComponent clickable(
            Component label,
            ClickEvent.Action action,
            String command,
            @Nullable Component hover) {
        MutableComponent baseLabel = Objects.requireNonNull(label, "label").copy();
        HoverEvent hoverEvent = hover == null
                ? null
                : new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover.copy());
        ClickEvent clickEvent = new ClickEvent(action, Objects.requireNonNull(command, "command"));
        return baseLabel.withStyle(style -> {
            Style updated = style.withClickEvent(clickEvent);
            return hoverEvent != null ? updated.withHoverEvent(hoverEvent) : updated;
        });
    }

    public void sendToPlayer(ServerPlayer player, Component message, BroadcastChannel channel) {
        if (player == null || message == null) {
            return;
        }
        BroadcastChannel resolved = channel == null ? BroadcastChannel.CHAT : channel;
        switch (resolved) {
            case CHAT -> player.sendSystemMessage(message, false);
            case ACTION_BAR -> player.displayClientMessage(message, true);
            case BOTH -> {
                player.sendSystemMessage(message, false);
                player.displayClientMessage(message, true);
            }
        }
    }

    public void sendActionBar(ServerPlayer player, Component message) {
        sendToPlayer(player, message, BroadcastChannel.ACTION_BAR);
    }

    public void broadcast(MinecraftServer server, Component message, boolean playWarningSound) {
        if (server == null || message == null) {
            return;
        }
        ConfigSnapshot.GeneralConfig general = configSupplier.get().general();
        BroadcastChannel channel = general.broadcastChannel();
        boolean sound = playWarningSound && general.playWarningSounds();

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            sendToPlayer(player, message, channel);
            if (sound) {
                player.playNotifySound(SoundEvents.NOTE_BLOCK_PLING.value(), SoundSource.MASTER, 0.5F, 1.2F);
            }
        }
    }

    public void sendToOps(MinecraftServer server, Component message, int minPermissionLevel, boolean playAlertSound) {
        if (message == null) {
            return;
        }
        ServerJanitor.LOGGER.info("[StaffAlert] {}", message.getString());
        if (server == null) {
            return;
        }
        boolean sound = playAlertSound && configSupplier.get().general().playWarningSounds();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.hasPermissions(minPermissionLevel)) {
                player.sendSystemMessage(message, false);
                if (sound) {
                    player.playNotifySound(SoundEvents.NOTE_BLOCK_PLING.value(), SoundSource.MASTER, 0.7F, 1.0F);
                }
            }
        }
    }

    private static void flushText(MutableComponent root, StringBuilder buffer, Style style) {
        if (buffer.isEmpty()) {
            return;
        }
        MutableComponent segment = Component.literal(buffer.toString());
        if (!style.isEmpty()) {
            segment.withStyle(style);
        }
        root.append(segment);
        buffer.setLength(0);
    }
}
