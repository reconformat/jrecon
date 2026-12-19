/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package com.github.harmanpa.jrecon;

import com.github.harmanpa.jrecon.exceptions.ReconException;
import com.github.harmanpa.jrecon.io.ByteArrayRandomAccessResource;
import com.github.harmanpa.jrecon.io.ChannelRandomAccessResource;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** J5: primitive reads and writes, wall sources and the wall reader's index. */
public class ApiTest {

    @Test
    public void doublesFromAMeld(@TempDir Path dir) throws Exception {
        for (boolean single : new boolean[]{false, true}) {
            File f = dir.resolve("d" + single + ".mld").toFile();
            try (MeldWriter meld = new MeldWriter(f, false, single, false)) {
                ReconTable t = meld.addTable("T", new String[]{"x", "n", "gaps", "flag"});
                t.addAlias("neg", "x", "inv");
                t.addAlias("aff", "n", "aff(2,1)");
                meld.finalizeDefinitions();
                t.setDoubles("x", new double[]{0.5, 1.5});
                t.setSignal("n", 1, 5_000_000_000L);
                t.setSignal("gaps", 1.0, null);
                t.setSignal("flag", true, false);
            }
            try (MeldReader reader = new MeldReader(f.toPath())) {
                ReconTable t = reader.getTables().get("T");
                assertArrayEquals(new double[]{0.5, 1.5}, t.getDoubles("x"));
                assertArrayEquals(new double[]{-0.5, -1.5}, t.getDoubles("neg"));
                assertArrayEquals(new double[]{1, 5e9}, t.getDoubles("n"));
                assertArrayEquals(new double[]{3, 1e10 + 1}, t.getDoubles("aff"));
                assertArrayEquals(new double[]{1, Double.NaN}, t.getDoubles("gaps"));
                assertThrows(ReconException.class, () -> t.getDoubles("flag"), "booleans are not numbers");
                assertArrayEquals(new Double[]{0.5, 1.5}, t.getSignal("x", Double.class));
            }
        }
    }

    @Test
    public void doublesFromAWall(@TempDir Path dir) throws Exception {
        File f = dir.resolve("d.wll").toFile();
        try (WallWriter wall = new WallWriter(f)) {
            ReconTable t = wall.addTable("T", new String[]{"x", "n", "mixed"});
            t.addAlias("neg", "n", "inv");
            wall.finalizeDefinitions();
            t.addRow(0.5, 1, 1);
            t.addRow(1.5, 2, 2.5);
            t.addRow(2.5, 3, null);
            wall.flush();
        }
        try (WallReader reader = new WallReader(f)) {
            ReconTable t = reader.getTables().get("T");
            assertArrayEquals(new double[]{0.5, 1.5, 2.5}, t.getDoubles("x"));
            assertArrayEquals(new double[]{-1, -2, -3}, t.getDoubles("neg"));
            assertArrayEquals(new double[]{1, 2.5, Double.NaN}, t.getDoubles("mixed"));
            assertArrayEquals(new Object[]{1, 2.5, null}, t.getSignal("mixed"), "types are kept");
            assertArrayEquals(new Object[]{1, 2, 3}, t.getSignal("n"));
        }
    }

    /** Two tables in alternate entries, and an object whose fields come in three entries. */
    @Test
    public void interleavedTablesAndObjects(@TempDir Path dir) throws Exception {
        File f = dir.resolve("i.wll").toFile();
        try (WallWriter wall = new WallWriter(f)) {
            ReconTable a = wall.addTable("A", new String[]{"t", "a"});
            ReconTable b = wall.addTable("B", new String[]{"t", "b"});
            ReconObject o = wall.addObject("o");
            wall.finalizeDefinitions();
            for (int i = 0; i < 1000; i++) {
                a.addRow((double) i, i);
                if (i % 2 == 0) {
                    b.addRow((double) i, "s" + i);
                }
                if (i % 400 == 0) {
                    o.addField("last", i);
                    o.addField("f" + i, true);
                    wall.flush();
                }
            }
            wall.flush();
        }
        byte[] bytes = Files.readAllBytes(f.toPath());
        WallReader[] readers = {
            new WallReader(f),
            new WallReader(f.toPath()),
            new WallReader(f.toURI()),
            new WallReader(new ByteArrayInputStream(bytes)),
            new WallReader(new ByteArrayRandomAccessResource(bytes)),
            new WallReader(new ChannelRandomAccessResource(f.toPath()))};
        for (WallReader reader : readers) {
            try (reader) {
                ReconTable a = reader.getTables().get("A");
                ReconTable b = reader.getTables().get("B");
                assertEquals(1000, a.getDoubles("t").length);
                assertEquals(999, a.getSignal("a")[999]);
                assertEquals(500, b.getSignal("b").length);
                assertEquals("s998", b.getSignal("b")[499]);
                Map<String, Object> fields = reader.getObjects().get("o").getFields();
                assertEquals(800, fields.get("last"), "a later entry replaces a field");
                assertEquals(true, fields.get("f0"));
                assertEquals(true, fields.get("f800"));
                reader.release("A");
                assertEquals(999, a.getSignal("a")[999], "decoded again after release");
                assertFalse(reader.isTruncated());
            }
        }
    }

    @Test
    public void meldSources(@TempDir Path dir) throws Exception {
        File f = dir.resolve("m.mld").toFile();
        try (MeldWriter meld = new MeldWriter(f)) {
            ReconTable t = meld.addTable("T", new String[]{"x"});
            meld.finalizeDefinitions();
            t.setDoubles("x", new double[]{1, 2});
        }
        for (MeldReader reader : new MeldReader[]{new MeldReader(f), new MeldReader(f.toPath()), new MeldReader(f.toURI())}) {
            try (reader) {
                assertArrayEquals(new double[]{1, 2}, reader.getTables().get("T").getDoubles("x"));
            }
        }
    }
}
