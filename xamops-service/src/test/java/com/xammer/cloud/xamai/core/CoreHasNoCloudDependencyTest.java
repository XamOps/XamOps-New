package com.xammer.cloud.xamai.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * XamAI must stay plug and play across clouds. The core and the SPI may not import a cloud vendor
 * SDK or a concrete provider; only {@code providers.<cloud>} may. This fails the build if one slips in.
 */
class CoreHasNoCloudDependencyTest {

    private static final Path MAIN = Path.of("src/main/java/com/xammer/cloud/xamai");
    private static final List<String> FORBIDDEN_IMPORTS = List.of(
            "import com.azure.", "import software.amazon.", "import com.amazonaws.",
            "import com.google.cloud.", "import com.google.auth.",
            "import com.xammer.cloud.xamai.providers.");

    @Test
    void coreAndSpiImportNoCloudSdkAndNoConcreteProvider() throws IOException {
        List<String> violations = new java.util.ArrayList<>();
        for (String pkg : List.of("core", "spi")) {
            Path dir = MAIN.resolve(pkg);
            assertTrue(Files.isDirectory(dir), "run from the xamops-service directory: " + dir.toAbsolutePath());
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                    for (String line : Files.readAllLines(file)) {
                        for (String forbidden : FORBIDDEN_IMPORTS) {
                            if (line.startsWith(forbidden)) {
                                violations.add(file.getFileName() + ": " + line.trim());
                            }
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), violations);
    }
}
