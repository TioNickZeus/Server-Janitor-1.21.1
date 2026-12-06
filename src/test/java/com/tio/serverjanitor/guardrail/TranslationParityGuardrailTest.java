package com.tio.serverjanitor.guardrail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Ensures en_us.json and pt_br.json remain in exact key, non-blank value,
 * and placeholder parity on every build.
 */
final class TranslationParityGuardrailTest {
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{[a-zA-Z0-9_]+}");

    @Test
    void enUsAndPtBrHaveExactKeyAndPlaceholderParity() throws IOException {
        Path projectRoot = resolveProjectRoot();
        Path langDir = projectRoot.resolve("src/main/resources/assets/serverjanitor/lang");
        Path enPath = langDir.resolve("en_us.json");
        Path ptPath = langDir.resolve("pt_br.json");

        Map<String, String> enEntries = loadEntries(enPath);
        Map<String, String> ptEntries = loadEntries(ptPath);

        assertFalse(enEntries.isEmpty(), "en_us.json must not be empty");
        assertEquals(enEntries.keySet(), ptEntries.keySet(), "en_us.json and pt_br.json keys must match exactly");

        for (String key : enEntries.keySet()) {
            Set<String> enPlaceholders = extractPlaceholders(enEntries.get(key));
            Set<String> ptPlaceholders = extractPlaceholders(ptEntries.get(key));
            assertEquals(
                    enPlaceholders,
                    ptPlaceholders,
                    () -> "Placeholder mismatch for translation key '" + key + "'");
        }
    }

    private static Map<String, String> loadEntries(Path path) throws IOException {
        assertTrue(Files.isRegularFile(path), () -> "Missing translation file: " + path);
        String content = Files.readString(path, StandardCharsets.UTF_8);
        JsonElement parsed = JsonParser.parseString(content);
        assertTrue(parsed.isJsonObject(), () -> "Translation file must be a JSON object: " + path);

        JsonObject obj = parsed.getAsJsonObject();
        Map<String, String> entries = new TreeMap<>();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            assertTrue(
                    entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isString(),
                    () -> "Value for key '" + entry.getKey() + "' must be a JSON string in " + path);
            String value = entry.getValue().getAsString();
            assertFalse(value.isBlank(), () -> "Blank translation value for key '" + entry.getKey() + "' in " + path);
            entries.put(entry.getKey(), value);
        }
        return entries;
    }

    private static Set<String> extractPlaceholders(String value) {
        Set<String> placeholders = new HashSet<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(value);
        while (matcher.find()) {
            placeholders.add(matcher.group());
        }
        return placeholders;
    }

    private static Path resolveProjectRoot() {
        String configured = System.getProperty("serverjanitor.projectDir");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        return Path.of("").toAbsolutePath().normalize();
    }
}
