/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited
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
package io.github.reconformat.recon.io;

import java.io.IOException;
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

    /** Bytes asked for by the first read near the start: usually the whole meld header. */
    static final int PREFETCH = 64 * 1024;

    /** The file's first bytes, from the first read. */
    private transient volatile byte[] head;
    /** The whole file, if the server ignored Range and sent it all. */
    private transient volatile byte[] whole;
    private transient volatile long size = -1;

    /** True for {@code http} and {@code https} URIs. */
    public static boolean isHttp(URI uri) {
        String scheme = uri.getScheme();
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    /**
     * Reads with a Range request. The first read that starts in the first
     * 64 KiB fetches at least those 64 KiB and keeps them, so a meld's fixed
     * header and its header usually cost one request. A server that ignores
     * Range and answers 200 with the whole file is answered from that body
     * from then on.
     */
    @Override
    public int read(long location, byte[] bytes) throws IOException {
        if (bytes.length == 0) {
            return 0;
        }
        byte[] all = whole;
        if (all != null) {
            return copy(all, 0, location, bytes);
        }
        byte[] first = head;
        if (first != null && (location + bytes.length <= first.length || first.length == size)) {
            return copy(first, 0, location, bytes);
        }
        if (first == null && location < PREFETCH) {
            long end = Math.max(PREFETCH, location + bytes.length) - 1;
            byte[] body = fetch(0, end);
            if (whole == null) {
                head = body;
            }
            return copy(body, 0, location, bytes);
        }
        byte[] body = fetch(location, location + bytes.length - 1);
        return whole != null ? copy(whole, 0, location, bytes) : copy(body, location, location, bytes);
    }

    @Override
    public long size() {
        return size;
    }

    private static int copy(byte[] source, long sourceStart, long location, byte[] bytes) {
        long from = location - sourceStart;
        if (from < 0 || from >= source.length) {
            return 0;
        }
        int n = (int) Math.min(bytes.length, source.length - from);
        System.arraycopy(source, (int) from, bytes, 0, n);
        return n;
    }

    /** Fetches bytes {@code [from, to]}; a 200 stores the whole body in {@link #whole}. */
    private byte[] fetch(long from, long to) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .header("Range", "bytes=" + from + "-" + to)
                .GET()
                .build();
        HttpResponse<byte[]> response;
        try {
            response = client().send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted reading " + uri, ex);
        }
        switch (response.statusCode()) {
            case 206: {
                response.headers().firstValue("Content-Range").ifPresent(range -> {
                    int slash = range.lastIndexOf('/');
                    if (slash >= 0 && !range.endsWith("*")) {
                        try {
                            size = Long.parseLong(range.substring(slash + 1).trim());
                        } catch (NumberFormatException ex) {
                            // size stays unknown
                        }
                    }
                });
                return response.body();
            }
            case 200:
                // The server ignored Range and sent the whole resource
                whole = response.body();
                size = whole.length;
                return whole;
            case 416:
                // Range not satisfiable: reading at or past the end
                return new byte[0];
            default:
                throw new IOException("HTTP " + response.statusCode() + " reading " + uri);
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
