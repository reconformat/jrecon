/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon;

import io.github.reconformat.recon.exceptions.ReconException;
import io.github.reconformat.recon.utils.Compression;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessagePacker;
import org.msgpack.value.Value;

import static io.github.reconformat.recon.ConformanceTest.get;
import static io.github.reconformat.recon.ConformanceTest.header;
import static io.github.reconformat.recon.ConformanceTest.map;
import static org.junit.jupiter.api.Assertions.*;

/**
 * J8: meld codecs (gzip, bzip2, unknown ones refused) and the shuffle filter
 * (CLARIFICATIONS.md section 7).
 */
public class CodecTest {

    /** The toff entry of a variable of table T. */
    private static Map<Value, Value> toff(File f, String variable) throws IOException {
        return map(get(map(get(map(get(map(get(header(f), "tabs")), "T")), "toff")), variable));
    }

    private static String filter(File f, String variable) throws IOException {
        Value v = get(toff(f, variable), "f");
        return v == null ? null : v.asStringValue().asString();
    }

    /** The stored (compressed) block of a variable. */
    private static byte[] block(File f, String variable) throws IOException {
        Map<Value, Value> e = toff(f, variable);
        int i = get(e, "i").asIntegerValue().toInt();
        int l = get(e, "l").asIntegerValue().toInt();
        return Arrays.copyOfRange(Files.readAllBytes(f.toPath()), i, i + l);
    }

    private static double[] ramp(int n) {
        double[] v = new double[n];
        for (int k = 0; k < n; k++) {
            v[k] = k * 0.125 - 3;
        }
        if (n > 3) {
            v[1] = Double.NaN;
            v[2] = Double.NEGATIVE_INFINITY;
        }
        return v;
    }

    @Test
    public void gzipRoundTrip(@TempDir Path dir) throws Exception {
        File f = dir.resolve("g.mld").toFile();
        MeldWriter meld = new MeldWriter(f, Codec.GZIP);
        assertEquals(Codec.GZIP, meld.getCodec());
        assertTrue(meld.isCompressed());
        assertTrue(meld.isShuffle());
        ReconTable t = meld.addTable("T", "time", "n", "s", "mixed");
        t.addAlias("neg_time", "time", "inv");
        t.addAlias("n2", "n", "aff(2,1)");
        ReconObject o = meld.addObject("o");
        o.addField("k", "v");
        o.addField("list", new int[]{1, 2});
        meld.finalizeDefinitions();
        t.setSignal("time", 0.25, 0.5, 1.0);
        t.setSignal("n", 1, 2, 3);
        t.setSignal("s", "a", "b", "c");
        t.setSignal("mixed", 1.5, null, 2);
        meld.flush();
        meld.close();

        assertEquals("\"gzip\"", get(header(f), "comp").toJson());
        for (String v : new String[]{"time", "n", "s", "mixed"}) {
            byte[] b = block(f, v);
            assertEquals((byte) 0x1F, b[0], "a gzip member");
            assertEquals((byte) 0x8B, b[1], "a gzip member");
        }
        assertEquals("shuffle", filter(f, "time"));
        assertEquals("shuffle", filter(f, "neg_time"), "an alias carries its signal's filter");
        assertNull(filter(f, "n"), "integers are not shuffled");
        assertNull(filter(f, "n2"));
        assertNull(filter(f, "s"));
        assertNull(filter(f, "mixed"), "a column with nil and integers is not shuffled");

        try (MeldReader r = new MeldReader(f)) {
            assertEquals(Codec.GZIP, r.getCodec());
            assertTrue(r.isCompressed());
            ReconTable rt = r.getTables().get("T");
            assertArrayEquals(new double[]{0.25, 0.5, 1.0}, rt.getDoubles("time"));
            assertArrayEquals(new Double[]{-0.25, -0.5, -1.0}, rt.getSignal("neg_time", Double.class));
            assertArrayEquals(new Integer[]{1, 2, 3}, rt.getSignal("n", Integer.class));
            assertArrayEquals(new double[]{3, 5, 7}, rt.getDoubles("n2"));
            assertArrayEquals(new String[]{"a", "b", "c"}, rt.getSignal("s", String.class));
            assertArrayEquals(new Object[]{1.5, null, 2}, rt.getSignal("mixed"));
            Map<String, Object> fields = r.getObjects().get("o").getFields();
            assertEquals("v", fields.get("k"));
        }
    }

    @Test
    public void shuffleRoundTrip(@TempDir Path dir) throws Exception {
        // 0, 1, a fixarray, a 16-bit and a 32-bit array header
        for (int n : new int[]{0, 1, 15, 16, 1000, 70_000}) {
            for (boolean single : new boolean[]{false, true}) {
                File f = dir.resolve("s" + n + single + ".mld").toFile();
                double[] values = ramp(n);
                Double[] boxed = Arrays.stream(values).boxed().toArray(Double[]::new);
                MeldWriter meld = new MeldWriter(f, Codec.GZIP, single, false);
                ReconTable t = meld.addTable("T", "a", "b");
                t.addAlias("neg_a", "a", "inv");
                meld.finalizeDefinitions();
                t.setDoubles("a", values);
                t.setSignal("b", (Object[]) boxed);
                meld.flush();
                meld.close();

                for (String v : new String[]{"a", "b", "neg_a"}) {
                    assertEquals("shuffle", filter(f, v), v + " n=" + n);
                }
                // The stored block, decompressed, is the byte planes of the packed column
                byte[] planes = Compression.gunzip(block(f, "a"));
                MessageBufferPacker p = MessagePack.newDefaultBufferPacker();
                p.packArrayHeader(n);
                for (double v : values) {
                    if (single) {
                        p.packFloat((float) v);
                    } else {
                        p.packDouble(v);
                    }
                }
                byte[] packed = p.toByteArray();
                assertArrayEquals(Compression.shuffle(packed), planes);
                assertArrayEquals(packed, Compression.unshuffle(planes));
                if (n > 1) {
                    int head = packed.length - n * (single ? 5 : 9);
                    for (int k = 0; k < n; k++) {
                        assertEquals(single ? (byte) 0xCA : (byte) 0xCB, planes[head + k], "the first plane is the type bytes");
                    }
                }

                try (MeldReader r = new MeldReader(f)) {
                    ReconTable rt = r.getTables().get("T");
                    double[] expected = values.clone();
                    if (single) {
                        for (int k = 0; k < n; k++) {
                            expected[k] = (float) expected[k];
                        }
                    }
                    assertArrayEquals(expected, rt.getDoubles("a"));
                    assertArrayEquals(expected, rt.getDoubles("b"));
                    double[] neg = Arrays.stream(expected).map(x -> -x).toArray();
                    assertArrayEquals(neg, rt.getDoubles("neg_a"));
                    assertEquals(n, rt.getSignal("b").length);
                }
            }
        }
    }

    @Test
    public void shuffleCanBeTurnedOff(@TempDir Path dir) throws Exception {
        File f = dir.resolve("noshuffle.mld").toFile();
        MeldWriter meld = new MeldWriter(f, Codec.GZIP).setShuffle(false);
        assertFalse(meld.isShuffle());
        ReconTable t = meld.addTable("T", "a");
        t.addAlias("b", "a");
        meld.finalizeDefinitions();
        assertThrows(IllegalStateException.class, () -> meld.setShuffle(true));
        t.setDoubles("a", ramp(20));
        meld.flush();
        meld.close();
        assertNull(filter(f, "a"));
        assertNull(filter(f, "b"));
        try (MeldReader r = new MeldReader(f)) {
            assertArrayEquals(ramp(20), r.getTables().get("T").getDoubles("b"));
        }
    }

    @Test
    public void bzip2IsWrittenWhenAsked(@TempDir Path dir) throws Exception {
        File f = dir.resolve("bz.mld").toFile();
        MeldWriter meld = new MeldWriter(f, Codec.BZIP2, false, false);
        assertFalse(meld.isShuffle(), "never shuffled with bzip2");
        ReconTable t = meld.addTable("T", "a", "s");
        meld.addObject("o").addField("x", 1);
        meld.finalizeDefinitions();
        t.setDoubles("a", ramp(30));
        t.setSignal("s", "x", "y", "z");
        meld.flush();
        meld.close();
        assertEquals("true", get(header(f), "comp").toJson());
        assertNull(filter(f, "a"));
        assertEquals("BZh", new String(block(f, "a"), 0, 3, StandardCharsets.US_ASCII));
        try (MeldReader r = new MeldReader(f)) {
            assertEquals(Codec.BZIP2, r.getCodec());
            assertArrayEquals(ramp(30), r.getTables().get("T").getDoubles("a"));
            assertEquals(1, r.getObjects().get("o").getFields().get("x"));
        }
    }

    @Test
    public void oldConstructorsStillWork(@TempDir Path dir) throws Exception {
        File plain = dir.resolve("p.mld").toFile();
        File compressed = dir.resolve("c.mld").toFile();
        File single = dir.resolve("f.mld").toFile();
        MeldWriter[] writers = {new MeldWriter(plain), new MeldWriter(compressed, true),
            new MeldWriter(single, true, true, false)};
        assertEquals(Codec.NONE, writers[0].getCodec());
        assertEquals(Codec.NONE, new MeldWriter(dir.resolve("x.mld").toFile(), false).getCodec());
        assertEquals(Codec.GZIP, writers[1].getCodec(), "compressed now means gzip");
        for (MeldWriter w : writers) {
            ReconTable t = w.addTable("T", "a");
            w.finalizeDefinitions();
            t.setSignal("a", 1.0, 2.0);
            w.flush();
            w.close();
        }
        assertEquals("false", get(header(plain), "comp").toJson());
        assertNull(filter(plain, "a"));
        assertEquals("\"gzip\"", get(header(compressed), "comp").toJson());
        assertEquals("shuffle", filter(compressed, "a"));
        assertEquals("shuffle", filter(single, "a"));
        for (File f : new File[]{plain, compressed, single}) {
            try (MeldReader r = new MeldReader(f)) {
                assertArrayEquals(new double[]{1.0, 2.0}, r.getTables().get("T").getDoubles("a"));
            }
        }
    }

    /**
     * A meld of one table T with one variable x whose block is {@code block}:
     * {@code comp} and x's toff entry extras are written by the callbacks.
     */
    private static File handBuilt(Path dir, String name, Consumer<MessagePacker> comp,
            Consumer<MessagePacker> extra, int extras, byte[] block) throws IOException {
        int offset = 18;
        byte[] header;
        while (true) {
            MessageBufferPacker h = MessagePack.newDefaultBufferPacker();
            h.packMapHeader(3);
            h.packString("comp");
            comp.accept(h);
            h.packString("tabs").packMapHeader(1);
            h.packString("T").packMapHeader(2);
            h.packString("vars").packArrayHeader(1).packString("x");
            h.packString("toff").packMapHeader(1);
            h.packString("x").packMapHeader(2 + extras);
            h.packString("i").packInt(offset);
            h.packString("l").packInt(block.length);
            extra.accept(h);
            h.packString("objs").packMapHeader(0);
            header = h.toByteArray();
            if (offset == 18 + header.length) {
                break;
            }
            offset = 18 + header.length;
        }
        ByteBuffer bb = ByteBuffer.allocate(offset + block.length);
        bb.put("recon:meld:v01".getBytes(StandardCharsets.US_ASCII)).putInt(header.length).put(header).put(block);
        File f = dir.resolve(name).toFile();
        Files.write(f.toPath(), bb.array());
        return f;
    }

    private static Consumer<MessagePacker> packs(IoConsumer c) {
        return p -> {
            try {
                c.accept(p);
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        };
    }

    interface IoConsumer {
        void accept(MessagePacker p) throws IOException;
    }

    private static byte[] column(double... values) throws IOException {
        MessageBufferPacker p = MessagePack.newDefaultBufferPacker();
        p.packArrayHeader(values.length);
        for (double v : values) {
            p.packDouble(v);
        }
        return p.toByteArray();
    }

    @Test
    public void unknownCodecIsRefused(@TempDir Path dir) throws Exception {
        byte[] raw = column(1.0, 2.0);
        Consumer<MessagePacker> none = p -> { };
        File lzma = handBuilt(dir, "lzma.mld", packs(p -> p.packString("lzma")), none, 0, raw);
        File number = handBuilt(dir, "n.mld", packs(p -> p.packInt(3)), none, 0, raw);
        File bzip2Name = handBuilt(dir, "b.mld", packs(p -> p.packString("bzip2")), none, 0, raw);
        for (File f : new File[]{lzma, number, bzip2Name}) {
            try (MeldReader r = new MeldReader(f)) {
                assertNull(r.getCodec(), "an unknown codec");
                assertTrue(r.isCompressed());
                ReconTable t = r.getTables().get("T");
                assertArrayEquals(new String[]{"x"}, t.getVariables(), "the header can be read");
                ReconException ex = assertThrows(ReconException.class, () -> t.getDoubles("x"));
                assertTrue(ex.getMessage().contains("codec"), ex.getMessage());
                assertThrows(ReconException.class, () -> t.getSignal("x"));
            }
        }
        try (MeldReader r = new MeldReader(lzma)) {
            ReconException ex = assertThrows(ReconException.class, () -> r.getTables().get("T").getSignal("x"));
            assertTrue(ex.getMessage().contains("\"lzma\""), "the message names the codec: " + ex.getMessage());
        }
        // Known codecs, for comparison: nil and false are uncompressed
        File nil = handBuilt(dir, "nil.mld", packs(MessagePacker::packNil), none, 0, raw);
        try (MeldReader r = new MeldReader(nil)) {
            assertEquals(Codec.NONE, r.getCodec());
            assertArrayEquals(new double[]{1.0, 2.0}, r.getTables().get("T").getDoubles("x"));
        }
    }

    @Test
    public void unknownFilterIsRefused(@TempDir Path dir) throws Exception {
        byte[] raw = column(1.0, 2.0, 3.0);
        byte[] gz = Compression.gzip(raw);
        byte[] shuffled = Compression.gzip(Compression.shuffle(raw));
        File zfp = handBuilt(dir, "zfp.mld", packs(p -> p.packString("gzip")),
                packs(p -> p.packString("f").packString("zfp")), 1, gz);
        File number = handBuilt(dir, "num.mld", packs(p -> p.packString("gzip")),
                packs(p -> p.packString("f").packInt(1)), 1, gz);
        // A filter without a string comp
        File uncompressed = handBuilt(dir, "u.mld", packs(p -> p.packBoolean(false)),
                packs(p -> p.packString("f").packString("shuffle")), 1, Compression.shuffle(raw));
        File bzip2 = handBuilt(dir, "bz.mld", packs(p -> p.packBoolean(true)),
                packs(p -> p.packString("f").packString("shuffle")), 1, Compression.compress(Compression.shuffle(raw)));
        for (File f : new File[]{zfp, number, uncompressed, bzip2}) {
            try (MeldReader r = new MeldReader(f)) {
                ReconTable t = r.getTables().get("T");
                ReconException ex = assertThrows(ReconException.class, () -> t.getDoubles("x"), f.getName());
                assertTrue(ex.getMessage().contains("filter"), ex.getMessage());
                assertThrows(ReconException.class, () -> t.getSignal("x"));
            }
        }
        // shuffle, and nil (no filter), are read
        File ok = handBuilt(dir, "ok.mld", packs(p -> p.packString("gzip")),
                packs(p -> p.packString("f").packString("shuffle")), 1, shuffled);
        File nil = handBuilt(dir, "nil.mld", packs(p -> p.packString("gzip")),
                packs(p -> p.packString("f").packNil()), 1, gz);
        for (File f : new File[]{ok, nil}) {
            try (MeldReader r = new MeldReader(f)) {
                assertArrayEquals(new double[]{1.0, 2.0, 3.0}, r.getTables().get("T").getDoubles("x"));
            }
        }
        // A block marked shuffled that is not a column of floats
        File ints = handBuilt(dir, "ints.mld", packs(p -> p.packString("gzip")),
                packs(p -> p.packString("f").packString("shuffle")), 1, Compression.gzip(new byte[]{(byte) 0x92, 1, 2}));
        try (MeldReader r = new MeldReader(ints)) {
            assertThrows(ReconException.class, () -> r.getTables().get("T").getDoubles("x"));
        }
    }

    @Test
    public void shuffleRejectsWhatIsNotAColumnOfFloats() throws Exception {
        assertNull(Compression.shuffle(new byte[]{(byte) 0x92, 1, 2}), "integers");
        MessageBufferPacker p = MessagePack.newDefaultBufferPacker();
        p.packArrayHeader(2).packDouble(1).packFloat(2);
        assertNull(Compression.shuffle(p.toByteArray()), "mixed widths");
        assertNull(Compression.shuffle(new byte[]{(byte) 0x80}), "not an array");
        assertArrayEquals(new byte[]{(byte) 0x90}, Compression.shuffle(new byte[]{(byte) 0x90}));
        assertArrayEquals(new byte[]{(byte) 0x90}, Compression.unshuffle(new byte[]{(byte) 0x90}));
    }
}
