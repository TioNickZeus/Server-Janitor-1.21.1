package com.tio.serverjanitor.lang;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tio.serverjanitor.ServerJanitor;
import com.tio.serverjanitor.config.ConfigSnapshot;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Instance-scoped server-side localization repository backed by {@code config/serverjanitor/lang/*.json}
 * with bundled JAR fallback ({@code en_us.json} and {@code pt_br.json}).
 */
public final class LangRepository {
    public static final List<String> BUNDLED_LANGUAGES = List.of("en_us", "pt_br");
    private static final String CLASSPATH_LANG_PREFIX = "assets/" + ServerJanitor.MODID + "/lang/";

    private final Path langDirectory;
    private final ClassLoader resourceLoader;
    private volatile Map<String, String> entries = Map.of();
    private volatile String activeLanguage = ConfigSnapshot.DEFAULT_LANGUAGE;

    public LangRepository(Path langDirectory) {
        this(langDirectory, LangRepository.class.getClassLoader());
    }

    public LangRepository(Path langDirectory, ClassLoader resourceLoader) {
        this.langDirectory = Objects.requireNonNull(langDirectory, "langDirectory");
        this.resourceLoader = Objects.requireNonNull(resourceLoader, "resourceLoader");
    }

    public static LangRepository defaultConfigRepository() {
        Path defaultDir = FMLPaths.CONFIGDIR.get().resolve(ServerJanitor.MODID).resolve("lang");
        return new LangRepository(defaultDir);
    }

    /**
     * Ensures default language files exist in {@link #langDirectory}, then loads and merges
     * JAR defaults with any admin-customized file for {@code requestedLanguage}.
     *
     * @return the sanitized active language code
     */
    public synchronized String reload(String requestedLanguage) {
        String lang = ConfigSnapshot.sanitizeLanguage(requestedLanguage);
        ensureDefaultFilesExtracted();

        Map<String, String> merged = new LinkedHashMap<>();
        loadBundledInto(ConfigSnapshot.DEFAULT_LANGUAGE, merged);
        if (!ConfigSnapshot.DEFAULT_LANGUAGE.equals(lang) && BUNDLED_LANGUAGES.contains(lang)) {
            loadBundledInto(lang, merged);
        }

        Path externalFile = langDirectory.resolve(lang + ".json");
        if (Files.isRegularFile(externalFile)) {
            loadExternalInto(externalFile, merged);
        } else if (!BUNDLED_LANGUAGES.contains(lang)) {
            ServerJanitor.LOGGER.warn(
                    "[ServerJanitor] Configured language '{}' not found at {}; falling back to bundled '{}' defaults.",
                    lang,
                    externalFile,
                    ConfigSnapshot.DEFAULT_LANGUAGE);
        }

        this.entries = Map.copyOf(merged);
        this.activeLanguage = lang;
        return lang;
    }

    public String getRaw(String key) {
        if (key == null) {
            return "";
        }
        return entries.getOrDefault(key, key);
    }

    public boolean hasKey(String key) {
        return key != null && entries.containsKey(key);
    }

    public String activeLanguage() {
        return activeLanguage;
    }

    public Path langDirectory() {
        return langDirectory;
    }

    private void ensureDefaultFilesExtracted() {
        try {
            Files.createDirectories(langDirectory);
        } catch (IOException ex) {
            ServerJanitor.LOGGER.warn(
                    "[ServerJanitor] Could not create language directory '{}'; using bundled defaults.",
                    langDirectory,
                    ex);
            return;
        }

        for (String code : BUNDLED_LANGUAGES) {
            Path target = langDirectory.resolve(code + ".json");
            if (Files.exists(target)) {
                continue;
            }
            String resourcePath = CLASSPATH_LANG_PREFIX + code + ".json";
            try (InputStream stream = resourceLoader.getResourceAsStream(resourcePath)) {
                if (stream == null) {
                    ServerJanitor.LOGGER.warn("[ServerJanitor] Missing bundled language resource '{}'.", resourcePath);
                    continue;
                }
                Files.copy(stream, target);
            } catch (FileAlreadyExistsException ignored) {
                // Admin file already exists; never overwrite.
            } catch (IOException ex) {
                ServerJanitor.LOGGER.warn(
                        "[ServerJanitor] Failed to extract default language file '{}' to '{}'.",
                        resourcePath,
                        target,
                        ex);
            }
        }
    }

    private void loadBundledInto(String languageCode, Map<String, String> target) {
        String resourcePath = CLASSPATH_LANG_PREFIX + languageCode + ".json";
        try (InputStream stream = resourceLoader.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                ServerJanitor.LOGGER.warn("[ServerJanitor] Bundled language resource '{}' was not found.", resourcePath);
                return;
            }
            String rawJson = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            parseJsonEntries(rawJson, "classpath:" + resourcePath, target);
        } catch (Exception ex) {
            ServerJanitor.LOGGER.warn(
                    "[ServerJanitor] Failed reading bundled language resource '{}'.",
                    resourcePath,
                    ex);
        }
    }

    private void loadExternalInto(Path file, Map<String, String> target) {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            parseJsonElement(parsed, file.toString(), target);
        } catch (Exception ex) {
            ServerJanitor.LOGGER.warn(
                    "[ServerJanitor] Failed parsing external language file '{}'; keeping fallback translations.",
                    file,
                    ex);
        }
    }

    private static void parseJsonEntries(String rawJson, String sourceLabel, Map<String, String> target) {
        JsonElement parsed = JsonParser.parseString(rawJson);
        parseJsonElement(parsed, sourceLabel, target);
    }

    private static void parseJsonElement(JsonElement parsed, String sourceLabel, Map<String, String> target) {
        if (parsed == null || !parsed.isJsonObject()) {
            ServerJanitor.LOGGER.warn("[ServerJanitor] Language source '{}' must be a JSON object.", sourceLabel);
            return;
        }
        JsonObject obj = parsed.getAsJsonObject();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            JsonElement value = entry.getValue();
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                ServerJanitor.LOGGER.warn(
                        "[ServerJanitor] Ignoring non-string translation key '{}' in '{}'.",
                        entry.getKey(),
                        sourceLabel);
                continue;
            }
            String text = value.getAsString();
            if (text.isBlank()) {
                ServerJanitor.LOGGER.warn(
                        "[ServerJanitor] Ignoring blank translation value for key '{}' in '{}'.",
                        entry.getKey(),
                        sourceLabel);
                continue;
            }
            target.put(entry.getKey(), text);
        }
    }
}
