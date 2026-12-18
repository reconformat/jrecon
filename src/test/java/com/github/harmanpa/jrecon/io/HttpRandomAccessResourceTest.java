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
package com.github.harmanpa.jrecon.io;

import com.github.harmanpa.jrecon.MeldReader;
import com.github.harmanpa.jrecon.ReconTable;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HttpRandomAccessResource against an in-process server that can honour or
 * ignore Range.
 */
public class HttpRandomAccessResourceTest {

    private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d+)");

    private HttpServer server;
    private byte[] data;
    private boolean honourRange;
    private final List<String> ranges = new ArrayList<>();

    @BeforeEach
    void start() throws IOException {
        data = Files.readAllBytes(Path.of("src/test/resources/samples/fullRobot.mld"));
        honourRange = true;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/robot.mld", exchange -> {
            String range = exchange.getRequestHeaders().getFirst("Range");
            ranges.add(range);
            Matcher m = range == null ? null : RANGE.matcher(range);
            byte[] body = data;
            int status = 200;
            if (honourRange && m != null && m.matches()) {
                int start = Integer.parseInt(m.group(1));
                int end = Math.min(Integer.parseInt(m.group(2)), data.length - 1);
                body = Arrays.copyOfRange(data, start, end + 1);
                status = 206;
                exchange.getResponseHeaders().add("Content-Range",
                        "bytes " + start + "-" + end + "/" + data.length);
            }
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    @Test
    public void readsRanges() throws IOException {
        HttpRandomAccessResource resource = new HttpRandomAccessResource(uri("/robot.mld"));
        byte[] bytes = new byte[100];
        assertEquals(100, resource.read(1000, bytes));
        assertArrayEquals(Arrays.copyOfRange(data, 1000, 1100), bytes);
        assertEquals("bytes=1000-1099", ranges.get(0));
    }

    @Test
    public void handlesAServerThatIgnoresRange() throws IOException {
        honourRange = false;
        HttpRandomAccessResource resource = new HttpRandomAccessResource(uri("/robot.mld"));
        byte[] bytes = new byte[50];
        assertEquals(50, resource.read(2000, bytes));
        assertArrayEquals(Arrays.copyOfRange(data, 2000, 2050), bytes);
    }

    @Test
    public void readsAMeld() throws Exception {
        MeldReader remote = new MeldReader(new HttpRandomAccessResource(uri("/robot.mld")));
        MeldReader local = new MeldReader(Path.of("src/test/resources/samples/fullRobot.mld").toFile());
        ReconTable table = remote.getTables().get("T2");
        for (String signal : Arrays.copyOf(table.getSignals(), 10)) {
            assertArrayEquals(local.getTables().get("T2").getSignal(signal), table.getSignal(signal), signal);
        }
        remote.close();
        local.close();
    }

    @Test
    public void reportsHttpErrors() {
        HttpRandomAccessResource resource = new HttpRandomAccessResource(uri("/missing.mld"));
        IOException ex = assertThrows(IOException.class, () -> resource.read(0, new byte[10]));
        assertTrue(ex.getMessage().contains("404"), ex.getMessage());
    }
}
