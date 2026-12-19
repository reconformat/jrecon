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

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Reads a resource over HTTP with Range requests, through the JDK's
 * {@link HttpClient}. One client is shared by every instance unless one is
 * given; redirects are followed.
 *
 * @author pete
 */
public class HttpRandomAccessResource implements RandomAccessResource {

    private static final long serialVersionUID = 1L;

    private static final class Shared {
        static final HttpClient CLIENT = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    private final URI uri;
    private final transient HttpClient client;

    public HttpRandomAccessResource(URI uri) {
        this(uri, null);
    }

    /**
     * @param uri the resource
     * @param client the client to use (for proxies, authentication or
     * timeouts), or null for a shared default client
     */
    public HttpRandomAccessResource(URI uri, HttpClient client) {
        this.uri = uri;
        this.client = client;
    }

    private HttpClient client() {
        return client != null ? client : Shared.CLIENT;
    }

    @Override
    public boolean canWrite() {
        return false;
    }

    @Override
    public int read(long location, byte[] bytes) throws IOException {
        if (bytes.length == 0) {
            return 0;
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
                .header("Range", "bytes=" + location + "-" + (location + bytes.length - 1))
                .GET()
                .build();
        HttpResponse<InputStream> response;
        try {
            response = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted reading " + uri, ex);
        }
        try (InputStream body = response.body()) {
            switch (response.statusCode()) {
                case 206:
                    return body.readNBytes(bytes, 0, bytes.length);
                case 200:
                    // The server ignored Range and sent the whole resource
                    body.skipNBytes(location);
                    return body.readNBytes(bytes, 0, bytes.length);
                default:
                    throw new IOException("HTTP " + response.statusCode() + " reading " + uri);
            }
        }
    }

    @Override
    public void write(long location, byte[] bytes) throws IOException {
        throw new UnsupportedOperationException("Write not supported");
    }

    @Override
    public void close() throws IOException {
    }

}
