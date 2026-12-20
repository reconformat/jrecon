/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited.
 * Copyright (c) 2026 CAE Tech Limited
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
package io.github.reconformat.recon;

import java.io.File;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Converts crecon's 100,000-row test.wll to a meld and compares the two.
 */
public class MeldTest {

    @Test
    public void wallToMeld(@TempDir Path dir) throws Exception {
        File meld = dir.resolve("test.mld").toFile();
        Meld.wallToMeld(WallTest.TEST_WALL, meld);
        MeldReader reader = new MeldReader(meld);
        WallReader wall = new WallReader(WallTest.TEST_WALL);
        ReconTable table = reader.getTables().get("myTable");
        ReconTable wallTable = wall.getTables().get("myTable");
        assertEquals(200, table.getVariables().length);
        for (String variable : table.getVariables()) {
            assertEquals(100000, table.getSignal(variable).length, variable);
        }
        for (String variable : wallTable.getVariables()) {
            assertArrayEquals(wallTable.getSignal(variable), table.getSignal(variable), variable);
        }
        assertEquals(-1.0, table.getSignal("99elbairav", Double.class)[0]);
        // Aliases share their signal's block, so the meld holds the wall's 100
        // columns, not 200 (it used to be about twice the wall's size)
        assertTrue(meld.length() < WallTest.TEST_WALL.length() * 1.1,
                meld.length() + " vs " + WallTest.TEST_WALL.length());
        reader.close();
        wall.close();
    }
}
