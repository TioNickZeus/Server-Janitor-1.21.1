package com.tio.serverjanitor.guardrail;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Automated architectural guardrail enforcing Server Janitor's 100% server-side
 * and zero-mixin invariants on every build.
 */
final class SideSafetyGuardrailTest {
    private static final Pattern COMMENT_PATTERN = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\r\\n]*");
    private static final List<String> FORBIDDEN_CLIENT_TOKENS = List.of(
            "net.minecraft.client.",
            "net.neoforged.neoforge.client.",
            "net.neoforged.api.distmarker.Dist",
            "Dist.CLIENT",
            "RegisterClientPayloadHandlersEvent",
            "package com.tio.serverjanitor.client");

    @Test
    void mainSourcesContainNoClientReferences() throws IOException {
        Path projectRoot = resolveProjectRoot();
        Path mainJavaRoot = projectRoot.resolve("src/main/java");
        assertTrue(Files.isDirectory(mainJavaRoot), "Expected src/main/java directory to exist");

        List<Path> javaFiles;
        try (Stream<Path> walk = Files.walk(mainJavaRoot)) {
            javaFiles = walk.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                    .toList();
        }
        assertFalse(javaFiles.isEmpty(), "Expected at least one Java source file under src/main/java");

        for (Path file : javaFiles) {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            String stripped = COMMENT_PATTERN.matcher(raw).replaceAll("");
            for (String token : FORBIDDEN_CLIENT_TOKENS) {
                assertFalse(
                        stripped.contains(token),
                        () -> "Forbidden client reference '" + token + "' found in " + projectRoot.relativize(file));
            }
        }
    }

    @Test
    void modsTomlDeclaresNoActiveMixinConfigsInV1() throws IOException {
        Path projectRoot = resolveProjectRoot();
        Path modsToml = projectRoot.resolve("src/main/templates/META-INF/neoforge.mods.toml");
        assertTrue(Files.isRegularFile(modsToml), "Expected neoforge.mods.toml template to exist");

        List<String> lines = Files.readAllLines(modsToml, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String trimmed = lines.get(i).trim();
            int lineNumber = i + 1;
            assertFalse(
                    trimmed.startsWith("[[mixins]]"),
                    () -> "Active [[mixins]] block found at line " + lineNumber
                            + " in neoforge.mods.toml (violates v1 zero-mixin invariant)");
        }
    }

    private static Path resolveProjectRoot() {
        String configured = System.getProperty("serverjanitor.projectDir");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        return Path.of("").toAbsolutePath().normalize();
    }
}
