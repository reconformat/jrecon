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

import io.github.reconformat.recon.io.FileRandomAccessResource;
import java.io.File;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reads fullRobot.mld, written by the Python 2 pyrecon.
 */
public class MeldReadTest {

    static final File FULL_ROBOT = new File("src/test/resources/fixtures/legacy-pyrecon-py2-meld/fullRobot.mld");

    @Test
    public void readsEveryVariable() throws Exception {
        MeldReader reader = new MeldReader(new FileRandomAccessResource(FULL_ROBOT));
        assertEquals(2, reader.getTables().size());
        int variables = 0;
        for (ReconTable table : reader.getTables().values()) {
            int length = table.getSignal(table.getSignals()[0]).length;
            for (String signal : table.getSignals()) {
                assertEquals(length, table.getSignal(signal).length, signal);
                variables++;
            }
        }
        assertEquals(5901, variables);
        assertTrue(reader.getObjects().isEmpty());
        reader.close();
    }
}
