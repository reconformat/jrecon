/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon;

import io.github.reconformat.recon.exceptions.ReconException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the recon-spec conformance fixtures (copied into
 * src/test/resources/fixtures; see the README there): each file is dumped with
 * {@link Dump} and compared with its expected canonical JSON as recon-spec's
 * tools/check.py does, and walls report truncation as the fixture says.
 */
public class FixturesTest {

    static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> fixtures() throws Exception {
        Map<String, Object> index = (Map<String, Object>) Json.parse(read(FIXTURES.resolve("index.json")));
        List<DynamicTest> tests = new ArrayList<>();
        for (Object o : (List<Object>) index.get("fixtures")) {
            Map<String, Object> f = (Map<String, Object>) o;
            tests.add(DynamicTest.dynamicTest((String) f.get("name"), () -> check(f)));
        }
        assertFalse(tests.isEmpty());
        return tests.stream();
    }

    @SuppressWarnings("unchecked")
    private static void check(Map<String, Object> f) throws Exception {
        Path file = FIXTURES.resolve((String) f.get("file"));
        if (Boolean.TRUE.equals(f.get("error"))) {
            assertThrows(Exception.class, () -> {
                try (ReconReader reader = Dump.open(file)) {
                    Dump.dump(reader, new StringBuilder());
                }
            });
            if (Boolean.TRUE.equals(f.get("data_only"))) {
                checkDataOnly(file);
            }
            return;
        }
        StringBuilder out = new StringBuilder();
        boolean truncated;
        try (ReconReader reader = Dump.open(file)) {
            Dump.dump(reader, out);
            truncated = reader instanceof WallReader && ((WallReader) reader).isTruncated();
        } catch (Exception e) {
            if (Boolean.TRUE.equals(f.get("corrupt"))) {
                return;                // 9.2: reporting the file as corrupt is allowed
            }
            throw e;
        }
        Map<String, Object> actual = (Map<String, Object>) Json.parse(out.toString());
        List<String> problems;
        if (f.containsKey("expected")) {
            problems = Json.compare(Json.parse(read(FIXTURES.resolve((String) f.get("expected")))), actual, "$");
        } else {
            problems = Json.compareChecks(
                    (Map<String, Object>) Json.parse(read(FIXTURES.resolve((String) f.get("checks")))), actual);
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
        if (f.containsKey("truncated")) {
            assertEquals(f.get("truncated"), truncated, "truncated");
        }
    }

    /** data_only: the header opens, every variable's and object's data is refused. */
    private static void checkDataOnly(Path file) throws Exception {
        try (ReconReader reader = Dump.open(file)) {
            assertNotNull(reader.getFileMeta());
            int refused = 0;
            for (ReconTable table : reader.getTables().values()) {
                assertNotNull(table.getTableMeta());
                for (String v : table.getVariables()) {
                    assertNotNull(table.getSignalMeta(v));
                    assertThrows(ReconException.class, () -> table.getSignal(v));
                    assertThrows(ReconException.class, () -> table.getDoubles(v));
                    refused++;
                }
            }
            for (ReconObject object : reader.getObjects().values()) {
                assertNotNull(object.getObjectMeta());
                assertThrows(ReconException.class, object::getFields);
                refused++;
            }
            assertTrue(refused > 0, "the fixture has data to refuse");
        }
    }

    private static String read(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
