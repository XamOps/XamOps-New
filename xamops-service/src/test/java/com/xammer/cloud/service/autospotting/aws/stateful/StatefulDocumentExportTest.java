package com.xammer.cloud.service.autospotting.aws.stateful;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** Writes the rendered document to target/ so the template patch script and the contract test share one source. */
class StatefulDocumentExportTest {
    @Test
    void exportsTheRenderedDocument() throws Exception {
        Path out = Path.of("target", "stateful-document.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, StatefulDocument.json(), StandardCharsets.UTF_8);
        assertThat(Files.size(out)).isGreaterThan(0);
    }
}
