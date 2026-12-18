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

import java.io.File;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

public class WallTest {

    /** Written by crecon: one table, 100 signals and 100 aliases, 100,000 rows. */
    static final File TEST_WALL = new File("src/test/resources/samples/test.wll");

    @Test
    public void readsCreconWall() throws Exception {
        WallReader reader = new WallReader(TEST_WALL);
        assertEquals(java.util.Set.of("object1"), reader.getObjects().keySet());
        ReconTable table = reader.getTables().get("myTable");
        assertEquals(100, table.getSignals().length);
        assertEquals(100, table.getAliases().length);
        for (String variable : table.getVariables()) {
            assertEquals(100000, table.getSignal(variable).length, variable);
        }
        reader.close();
    }

    /**
     * 99elbairav is aff(-1,99) of variable99 (100.0 in every row), so it reads
     * as -1.0, as pyrecon and jrecon's MeldReader give. WallReader looks the
     * transform up under the base signal's name, finds none, and returns
     * 100.0. Fixing it alone would make Meld.wallToMeld transform twice, so it
     * is fixed with the wall2meld rework (J3).
     */
    @Test
    @Disabled("J3: WallReader ignores alias transforms")
    public void appliesAliasTransforms() throws Exception {
        WallReader reader = new WallReader(TEST_WALL);
        ReconTable table = reader.getTables().get("myTable");
        assertEquals(100.0, table.getSignal("variable99", Double.class)[0]);
        assertEquals(-1.0, table.getSignal("99elbairav", Double.class)[0]);
        assertEquals(-1.0, table.getSignal("0elbairav", Double.class)[0]);
        reader.close();
    }

    @Test
    public void writesAndReadsTablesAndObjects(@TempDir Path dir) throws Exception {
        File f = dir.resolve("test.wll").toFile();
        WallWriter wall = new WallWriter(f);
        ReconTable t = wall.addTable("T1", new String[]{"time", "x", "y"});
        t.addAlias("a", "x");
        t.addAlias("b", "y");
        ReconObject obj1 = wall.addObject("obj1");
        ReconObject obj2 = wall.addObject("obj2");
        // Once the wall is finalized its structure is fixed, but rows and
        // fields can still be added.
        wall.finalizeDefinitions();
        t.addRow(0.0, 1.0, 2.0);
        wall.flush(); // data can be written out at any time
        t.addRow(1.0, 0.0, 3.0);
        wall.flush();
        t.addRow(2.0, 1.0, 3.0);
        wall.flush();
        obj1.addField("name", "Mike");
        obj2.addField("name", "Pete");
        wall.flush();
        obj1.addField("nationality", "American");
        obj2.addField("nationality", "UKLander");
        wall.flush();
        // A wall is a journal: a later value of a field replaces the earlier one
        obj2.addField("nationality", "GreatBritisher");
        wall.flush();
        wall.close();

        WallReader reader = new WallReader(f);
        Map<String, Object> pete = reader.getObjects().get("obj2").getFields();
        assertEquals("Pete", pete.get("name"));
        assertEquals("GreatBritisher", pete.get("nationality"));
        assertEquals("American", reader.getObjects().get("obj1").getFields().get("nationality"));
        ReconTable table = reader.getTables().get("T1");
        assertArrayEquals(new Double[]{0.0, 1.0, 2.0}, table.getSignal("time", Double.class));
        assertArrayEquals(new Double[]{1.0, 0.0, 1.0}, table.getSignal("x", Double.class));
        assertArrayEquals(table.getSignal("x"), table.getSignal("a"));
        assertArrayEquals(table.getSignal("y"), table.getSignal("b"));
        reader.close();
    }
}
