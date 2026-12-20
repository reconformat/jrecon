/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon;

import java.io.File;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;

import static org.junit.jupiter.api.Assertions.*;

/** The read/write matrix's scenario writer, {@link Write}. */
public class WriteTest {

    private static Path scenario(Path dir, boolean float32) throws Exception {
        MessageBufferPacker p = MessagePack.newDefaultBufferPacker();
        p.packMapHeader(3);
        p.packString("metadata").packMapHeader(1).packString("title").packString("s");
        p.packString("tables").packArrayHeader(1).packMapHeader(4);
        p.packString("name").packString("T");
        p.packString("signals").packArrayHeader(float32 ? 1 : 3);
        p.packMapHeader(3).packString("name").packString("time").packString("type").packString(float32 ? "float32" : "float64")
                .packString("metadata").packMapHeader(1).packString("units").packString("s");
        if (!float32) {
            p.packMapHeader(2).packString("name").packString("n").packString("type").packString("int");
            p.packMapHeader(2).packString("name").packString("s").packString("type").packString("string");
        }
        p.packString("aliases").packArrayHeader(1).packMapHeader(3).packString("name").packString("m")
                .packString("of").packString("time").packString("transform").packString("inv");
        p.packString("rows").packArrayHeader(2);
        p.packArrayHeader(float32 ? 1 : 3).packDouble(0.0);
        if (!float32) {
            p.packInt(1).packString("a");
        }
        p.packArrayHeader(float32 ? 1 : 3).packDouble(0.5);
        if (!float32) {
            p.packBigInteger(BigInteger.ONE.shiftLeft(63).add(BigInteger.ONE)).packString("é");
        }
        p.packString("objects").packArrayHeader(1).packMapHeader(3);
        p.packString("name").packString("O");
        p.packString("metadata").packMapHeader(0);
        p.packString("fields").packArrayHeader(2);
        p.packMapHeader(1).packString("a").packInt(1);
        p.packMapHeader(2).packString("a").packInt(2).packString("b").packString("x");
        Path path = dir.resolve("s.msgpack");
        Files.write(path, p.toByteArray());
        return path;
    }

    private static String dump(File file) throws Exception {
        StringBuilder out = new StringBuilder();
        try (ReconReader reader = Dump.open(file.toPath())) {
            Dump.dump(reader, out);
        }
        return out.toString().replaceAll("\\s+", "");   // no string in these scenarios has spaces
    }

    @ParameterizedTest
    @ValueSource(strings = {"wll", "mld"})
    public void writesAScenario(String ext, @TempDir Path dir) throws Exception {
        File out = dir.resolve("s." + ext).toFile();
        Write.write(Write.read(scenario(dir, false)), out);
        String json = dump(out);
        assertTrue(json.contains("\"metadata\":{\"title\":\"s\"}"), json);
        assertTrue(json.contains("\"time\":{\"metadata\":{\"units\":\"s\"},\"values\":[0.0,0.5]}"), json);
        assertTrue(json.contains("\"values\":[1,9223372036854775809]"), json);
        assertTrue(json.contains("\"values\":[\"a\",\"é\"]"), json);
        assertTrue(json.contains("\"fields\":{\"a\":2,\"b\":\"x\"}"), json);
    }

    @Test
    public void refusesFloat32InAWall(@TempDir Path dir) throws Exception {
        Map<String, Object> s = Write.read(scenario(dir, true));
        assertThrows(Write.UnsupportedException.class, () -> Write.write(s, dir.resolve("s.wll").toFile()));
        File meld = dir.resolve("s.mld").toFile();
        Write.write(s, meld);
        String json = dump(meld);
        assertTrue(json.contains("\"values\":[0.0,0.5]"), json);
        assertTrue(json.contains("\"values\":[-0.0,-0.5]"), json);
    }
}
