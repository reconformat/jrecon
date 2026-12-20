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
package io.github.reconformat.recon.utils;

import io.github.reconformat.recon.Codec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;

/**
 * Meld block codecs (CLARIFICATIONS.md section 7): bzip2 via commons-compress,
 * gzip via java.util.zip, and the shuffle filter (7.7).
 *
 * @author pete
 */
public class Compression {

    /** bzip2-compresses a block. */
    public static byte[] compress(byte[] data) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        try (OutputStream os = new BZip2CompressorOutputStream(baos)) {
            os.write(data);
        }
        return baos.toByteArray();
    }

    /** Decompresses a bzip2 block. */
    public static byte[] decompress(byte[] data) throws IOException {
        try (InputStream is = new BZip2CompressorInputStream(new ByteArrayInputStream(data))) {
            return readAll(is);
        }
    }

    /** A block as one gzip member (RFC 1952). */
    public static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(128, data.length / 2));
        try (OutputStream os = new GZIPOutputStream(baos)) {
            os.write(data);
        }
        return baos.toByteArray();
    }

    /** Decompresses a gzip block. */
    public static byte[] gunzip(byte[] data) throws IOException {
        try (InputStream is = new GZIPInputStream(new ByteArrayInputStream(data))) {
            return readAll(is);
        }
    }

    /** A block stored with {@code codec}. */
    public static byte[] compress(byte[] data, Codec codec) throws IOException {
        switch (codec) {
            case GZIP:
                return gzip(data);
            case BZIP2:
                return compress(data);
            default:
                return data;
        }
    }

    /** A block stored with {@code codec}, decompressed. */
    public static byte[] decompress(byte[] data, Codec codec) throws IOException {
        switch (codec) {
            case GZIP:
                return gunzip(data);
            case BZIP2:
                return decompress(data);
            default:
                return data;
        }
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        is.transferTo(baos);
        return baos.toByteArray();
    }

    /** Bytes of a msgpack array header, or -1 if {@code b} does not start one. */
    private static int arrayHeaderSize(byte[] b) {
        if (b.length == 0) {
            return -1;
        }
        int first = b[0] & 0xFF;
        if (first >= 0x90 && first <= 0x9F) {
            return 1;
        }
        if (first == 0xDC && b.length >= 3) {
            return 3;
        }
        if (first == 0xDD && b.length >= 5) {
            return 5;
        }
        return -1;
    }

    private static long arrayLength(byte[] b, int head) {
        switch (head) {
            case 1:
                return b[0] & 0x0F;
            case 3:
                return ((b[1] & 0xFF) << 8) | (b[2] & 0xFF);
            default:
                return ((long) (b[1] & 0xFF) << 24) | ((b[2] & 0xFF) << 16) | ((b[3] & 0xFF) << 8) | (b[4] & 0xFF);
        }
    }

    /**
     * The shuffle filter (7.7): a packed column of n floats of one width
     * (every record {@code CB} and 8 bytes, or {@code CA} and 4) as its array
     * header, then its byte planes. Returns null if the block is not such a
     * column.
     */
    public static byte[] shuffle(byte[] packed) {
        int head = arrayHeaderSize(packed);
        if (head < 0) {
            return null;
        }
        long n = arrayLength(packed, head);
        if (n == 0) {
            return packed.length == head ? packed.clone() : null;
        }
        long body = packed.length - head;
        if (body % n != 0) {
            return null;
        }
        int size = (int) (body / n);
        byte tag = size == 9 ? (byte) 0xCB : size == 5 ? (byte) 0xCA : 0;
        if (tag == 0) {
            return null;
        }
        int count = (int) n;
        for (int k = 0; k < count; k++) {
            if (packed[head + k * size] != tag) {
                return null;
            }
        }
        byte[] out = new byte[packed.length];
        System.arraycopy(packed, 0, out, 0, head);
        for (int k = 0; k < count; k++) {
            int from = head + k * size;
            for (int p = 0; p < size; p++) {
                out[head + p * count + k] = packed[from + p];
            }
        }
        return out;
    }

    /**
     * Undoes {@link #shuffle}: the block's records put back together.
     *
     * @throws IOException if the block is not a shuffled column of floats of
     * one width
     */
    public static byte[] unshuffle(byte[] shuffled) throws IOException {
        int head = arrayHeaderSize(shuffled);
        if (head < 0) {
            throw new IOException("A shuffled block is not an array (CLARIFICATIONS 7.7)");
        }
        long n = arrayLength(shuffled, head);
        if (n == 0) {
            if (shuffled.length != head) {
                throw new IOException("A shuffled block of no values has data after its array header (CLARIFICATIONS 7.7)");
            }
            return shuffled.clone();
        }
        long body = shuffled.length - head;
        int size = body % n == 0 ? (int) (body / n) : -1;
        byte tag = size == 9 ? (byte) 0xCB : size == 5 ? (byte) 0xCA : 0;
        int count = (int) n;
        boolean ok = tag != 0;
        for (int k = 0; ok && k < count; k++) {
            ok = shuffled[head + k] == tag;
        }
        if (!ok) {
            throw new IOException("A shuffled block is not a column of floats of one width (CLARIFICATIONS 7.7)");
        }
        byte[] out = new byte[shuffled.length];
        System.arraycopy(shuffled, 0, out, 0, head);
        for (int p = 0; p < size; p++) {
            int plane = head + p * count;
            for (int k = 0; k < count; k++) {
                out[head + k * size + p] = shuffled[plane + k];
            }
        }
        return out;
    }
}
