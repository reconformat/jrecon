/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon.utils;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.util.Arrays;

/**
 * Bytes collected in memory before they are written out: an array that grows
 * by doubling, appended to at the end, with bytes already collected
 * replaceable in place. Integers are big-endian, as the recon formats store
 * them. Not thread-safe.
 */
public final class ByteAccumulator {

    private static final int MAX_ARRAY = Integer.MAX_VALUE - 8;

    private byte[] data;
    private int size;

    /**
     * @param initialCapacity bytes to allocate up front
     */
    public ByteAccumulator(int initialCapacity) {
        if (initialCapacity < 0) {
            throw new IllegalArgumentException("Negative capacity " + initialCapacity);
        }
        data = new byte[initialCapacity];
    }

    /** @return the number of bytes collected since the last write-out */
    public int size() {
        return size;
    }

    /** Appends one byte (the low 8 bits of {@code b}). */
    public void append(int b) {
        reserve(1);
        data[size++] = (byte) b;
    }

    /** Appends all of {@code bytes}. */
    public void append(byte[] bytes) {
        append(bytes, 0, bytes.length);
    }

    /** Appends {@code length} bytes of {@code bytes} from {@code offset}. */
    public void append(byte[] bytes, int offset, int length) {
        if (offset < 0 || length < 0 || offset > bytes.length - length) {
            throw new IndexOutOfBoundsException("offset " + offset + ", length " + length
                    + " outside an array of " + bytes.length);
        }
        reserve(length);
        System.arraycopy(bytes, offset, data, size, length);
        size += length;
    }

    /** Appends {@code count} zero bytes. */
    public void appendZeros(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Negative count " + count);
        }
        reserve(count);
        Arrays.fill(data, size, size + count, (byte) 0);
        size += count;
    }

    /** Appends a 32-bit integer, most significant byte first. */
    public void appendInt(int value) {
        reserve(4);
        data[size] = (byte) (value >>> 24);
        data[size + 1] = (byte) (value >>> 16);
        data[size + 2] = (byte) (value >>> 8);
        data[size + 3] = (byte) value;
        size += 4;
    }

    /**
     * Replaces bytes already collected, starting at {@code position}, with
     * {@code length} bytes of {@code bytes} from {@code offset}. The size does
     * not change: the range must lie within what has been collected.
     */
    public void replace(int position, byte[] bytes, int offset, int length) {
        if (offset < 0 || length < 0 || offset > bytes.length - length) {
            throw new IndexOutOfBoundsException("offset " + offset + ", length " + length
                    + " outside an array of " + bytes.length);
        }
        if (position < 0 || position > size - length) {
            throw new IndexOutOfBoundsException("position " + position + ", length " + length
                    + " outside the " + size + " bytes collected");
        }
        System.arraycopy(bytes, offset, data, position, length);
    }

    /**
     * Writes everything collected to {@code channel} and empties this
     * accumulator.
     *
     * @return the number of bytes written
     */
    public int writeTo(WritableByteChannel channel) throws IOException {
        ByteBuffer out = ByteBuffer.wrap(data, 0, size);
        while (out.hasRemaining()) {
            channel.write(out);
        }
        int written = size;
        size = 0;
        return written;
    }

    /**
     * Writes everything collected to {@code file} at its file pointer and
     * empties this accumulator.
     *
     * @return the number of bytes written
     */
    public int writeTo(RandomAccessFile file) throws IOException {
        file.write(data, 0, size);
        int written = size;
        size = 0;
        return written;
    }

    /** @return a copy of the bytes collected since the last write-out */
    public byte[] toByteArray() {
        return Arrays.copyOf(data, size);
    }

    private void reserve(int extra) {
        if (extra <= data.length - size) {
            return;
        }
        if (extra > MAX_ARRAY - size) {
            throw new OutOfMemoryError("Cannot collect more than " + MAX_ARRAY + " bytes");
        }
        int needed = size + extra;
        int grown = data.length > MAX_ARRAY / 2 ? MAX_ARRAY : Math.max(data.length * 2, 1024);
        data = Arrays.copyOf(data, Math.max(needed, grown));
    }
}
