package com.tio.serverjanitor.lang;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LangRepositoryTest {

    @Test
    void extractsBundledLangsWhenMissingAndNeverOverwritesAdminEdits(@TempDir Path tempDir) throws IOException {
        LangRepository repo = new LangRepository(tempDir);
        String active = repo.reload("en_us");

        assertEquals("en_us", active);
        Path enFile = tempDir.resolve("en_us.json");
        Path ptFile = tempDir.resolve("pt_br.json");
        assertTrue(Files.isRegularFile(enFile));
        assertTrue(Files.isRegularFile(ptFile));

        // Admin customizes en_us.json with only one overridden key (partial override)
        String customJson = """
                {
                  "serverjanitor.command.next.disabled": "&bCustom disabled message"
                }
                """;
        Files.writeString(enFile, customJson, StandardCharsets.UTF_8);

        repo.reload("en_us");

        // Admin edit was NOT overwritten and takes precedence
        assertEquals(customJson, Files.readString(enFile, StandardCharsets.UTF_8));
        assertEquals("&bCustom disabled message", repo.getRaw("serverjanitor.command.next.disabled"));
        // Missing keys in custom file still fall back gracefully to bundled en_us.json
        assertTrue(repo.hasKey("serverjanitor.prefix"));
        assertTrue(repo.getRaw("serverjanitor.prefix").contains("ServerJanitor"));
    }

    @Test
    void mergesBundledPtBrAndFallsBackGracefullyOnMalformedExternalJson(@TempDir Path tempDir) throws IOException {
        LangRepository repo = new LangRepository(tempDir);
        repo.reload("pt_br");

        assertEquals("pt_br", repo.activeLanguage());
        assertTrue(repo.getRaw("serverjanitor.error.no_permission").contains("permissão"));

        // Corrupt external pt_br.json -> must not crash and must preserve bundled pt_br + en_us fallback
        Files.writeString(tempDir.resolve("pt_br.json"), "{ invalid json", StandardCharsets.UTF_8);
        repo.reload("pt_br");

        assertTrue(repo.getRaw("serverjanitor.error.no_permission").contains("permissão"));
        assertEquals("missing.key", repo.getRaw("missing.key"));
        assertFalse(repo.hasKey("missing.key"));
    }

    @Test
    void sanitizesPathTraversalLanguageCode(@TempDir Path tempDir) {
        LangRepository repo = new LangRepository(tempDir);
        String active = repo.reload("../../etc/passwd");

        assertEquals("en_us", active);
        assertEquals("en_us", repo.activeLanguage());
    }
}
