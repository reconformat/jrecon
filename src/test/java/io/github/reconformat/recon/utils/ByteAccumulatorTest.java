/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon.utils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ByteAccumulatorTest {

    @Test
    void appendsBytesIntsAndZeros() {
        ByteAccumulator acc = new ByteAccumulator(0);
        acc.append(0x1FF);
        acc.append(new byte[] {1, 2, 3});
        acc.append(new byte[] {9, 4, 5, 9}, 1, 2);
        acc.appendInt(0x01020304);
        acc.appendInt(-2);
        acc.appendZeros(2);
        assertEquals(16, acc.size());
        assertArrayEquals(new byte[] {(byte) 0xFF, 1, 2, 3, 4, 5, 1, 2, 3, 4,
            (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFE, 0, 0}, acc.toByteArray());
    }

    @Test
    void growsPastItsCapacity() {
        ByteAccumulator acc = new ByteAccumulator(3);
        byte[] expected = new byte[100_003];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) (i * 31);
            acc.append(expected[i]);
        }
        byte[] big = new byte[5_000_000];
        big[big.length - 1] = 7;
        acc.append(big);
        assertEquals(expected.length + big.length, acc.size());
        byte[] all = acc.toByteArray();
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], all[i]);
        }
        assertEquals(7, all[all.length - 1]);
    }

    @Test
    void replacesInPlaceWithinWhatWasCollected() {
        ByteAccumulator acc = new ByteAccumulator(4);
        acc.append(new byte[] {0, 0, 0, 0, 0});
        acc.replace(1, new byte[] {8, 7, 6, 5}, 1, 3);
        assertArrayEquals(new byte[] {0, 7, 6, 5, 0}, acc.toByteArray());
        acc.replace(0, new byte[] {1, 2, 3, 4, 5}, 0, 5);
        assertEquals(5, acc.size());
        assertThrows(IndexOutOfBoundsException.class, () -> acc.replace(3, new byte[3], 0, 3));
        assertThrows(IndexOutOfBoundsException.class, () -> acc.replace(-1, new byte[1], 0, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> acc.replace(0, new byte[1], 0, 2));
    }

    @Test
    void refusesBadArguments() {
        ByteAccumulator acc = new ByteAccumulator(1);
        assertThrows(IllegalArgumentException.class, () -> new ByteAccumulator(-1));
        assertThrows(IllegalArgumentException.class, () -> acc.appendZeros(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> acc.append(new byte[2], 1, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> acc.append(new byte[2], -1, 1));
        assertEquals(0, acc.size());
    }

    @Test
    void writesToAChannelAndEmpties() throws IOException {
        ByteAccumulator acc = new ByteAccumulator(2);
        acc.append(new byte[] {1, 2, 3});
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // A channel that takes at most two bytes per call, so the write must loop
        WritableByteChannel trickle = new WritableByteChannel() {
            private final WritableByteChannel inner = Channels.newChannel(out);

            @Override
            public int write(java.nio.ByteBuffer src) throws IOException {
                java.nio.ByteBuffer part = src.duplicate();
                part.limit(Math.min(src.limit(), src.position() + 2));
                int n = inner.write(part);
                src.position(src.position() + n);
                return n;
            }

            @Override
            public boolean isOpen() {
                return true;
            }

            @Override
            public void close() {
            }
        };
        assertEquals(3, acc.writeTo(trickle));
        assertEquals(0, acc.size());
        acc.append(4);
        assertEquals(1, acc.writeTo(trickle));
        assertArrayEquals(new byte[] {1, 2, 3, 4}, out.toByteArray());
    }

    @Test
    void writesToARandomAccessFileAtItsPointer(@TempDir Path dir) throws IOException {
        File file = dir.resolve("out.bin").toFile();
        ByteAccumulator acc = new ByteAccumulator(0);
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            acc.append(new byte[] {1, 2, 3});
            assertEquals(3, acc.writeTo(raf));
            acc.append(new byte[] {4, 5});
            acc.writeTo(raf);
            assertEquals(0, acc.size());
        }
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5}, Files.readAllBytes(file.toPath()));
    }
}
