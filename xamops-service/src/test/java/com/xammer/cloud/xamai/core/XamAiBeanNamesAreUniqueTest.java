package com.xammer.cloud.xamai.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Spring names a bean after its simple class name unless the annotation gives one. A XamAI class sharing a simple
 * name with any other class in xamops-service stops the app at startup (this took UAT down once:
 * SreInvestigationService). Every XamAI bean whose simple name is not unique must set an explicit name.
 */
class XamAiBeanNamesAreUniqueTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Pattern UNNAMED_BEAN = Pattern.compile(
            "(?m)^@(Service|Component|RestController|Controller|Repository|Configuration)\\s*$");

    @Test
    void xamaiBeansWithASharedSimpleNameSetAnExplicitName() throws IOException {
        List<Path> all;
        try (Stream<Path> s = Files.walk(MAIN)) {
            all = s.filter(p -> p.toString().endsWith(".java")).toList();
        }
        List<String> problems = new ArrayList<>();
        for (Path p : all) {
            if (!p.toString().contains("/xamai/")) continue;
            String src = Files.readString(p);
            Matcher m = UNNAMED_BEAN.matcher(src);
            if (!m.find()) continue;
            String name = p.getFileName().toString();
            long same = all.stream().filter(o -> o.getFileName().toString().equals(name)).count();
            if (same > 1) problems.add(name + " is an unnamed bean but " + same + " classes share its simple name");
        }
        assertEquals(List.of(), problems);
    }
}
