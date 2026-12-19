/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited.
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

import com.github.harmanpa.jrecon.io.FileRandomAccessResource;
import com.github.harmanpa.jrecon.io.HttpRandomAccessResource;
import java.net.URI;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reads fullRobot.mld over HTTP from GitHub. Needs network access: exclude
 * with -DexcludedGroups=network.
 */
@Tag("network")
public class MeldRemoteReadTest {

    static final String URL =
            "https://raw.githubusercontent.com/reconformat/jrecon/master/src/test/resources/samples/fullRobot.mld";

    @Test
    public void readsASignalOverHttp() throws Exception {
        String signal = "axis1.gear.bearingFriction.flange_a.phi";
        MeldReader remote = new MeldReader(new HttpRandomAccessResource(new URI(URL)));
        MeldReader local = new MeldReader(new FileRandomAccessResource(MeldReadTest.FULL_ROBOT));
        ReconTable table = remote.findTableForSignal(signal);
        ReconTable localTable = local.findTableForSignal(signal);
        assertArrayEquals(localTable.getSignal("Time", Double.class), table.getSignal("Time", Double.class));
        assertArrayEquals(localTable.getSignal(signal, Double.class), table.getSignal(signal, Double.class));
        remote.close();
        local.close();
    }
}
