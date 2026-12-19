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
package com.github.harmanpa.jrecon;

import com.github.harmanpa.jrecon.exceptions.ReconException;
import com.github.harmanpa.jrecon.io.RandomAccessResource;
import com.github.harmanpa.jrecon.utils.Transforms;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;
import org.msgpack.value.Value;

import static org.junit.jupiter.api.Assertions.*;

/**
 * J4: integer and array decoding, transforms, meld objects, precision,
 * offsets beyond 4 GiB and truncated walls.
 */
public class CorrectnessTest {

    static final BigInteger UINT64_MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

    @Test
    public void meldObjectsAreWritten(@TempDir Path dir) throws Exception {
        File f = dir.resolve("o.mld").toFile();
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("dims", new int[]{1, 2, 3});
        nested.put("names", List.of("a", "b"));
        nested.put("mixed", new Object[]{1, "two", null, 3.5, true});
        for (boolean compressed : new boolean[]{false, true}) {
            MeldWriter meld = new MeldWriter(f, compressed);
            ReconTable t = meld.addTable("T", new String[]{"x"});
            ReconObject o = meld.addObject("o");
            o.addField("n", 42);
            o.addField("big", 5_000_000_000L);
            o.addField("huge", UINT64_MAX);
            o.addField("flag", true);
            o.addField("none", null);
            o.addField("bytes", new byte[]{1, 2, 3});
            o.addField("nested", nested);
            meld.addObject("empty");
            meld.finalizeDefinitions();
            t.setSignal("x", 1.0, 2.0);
            assertThrows(ReconException.class, () -> t.setSignal("x", 3.0), "a column is written once");
            meld.flush();
            meld.close();

            MeldReader reader = new MeldReader(f);
            Map<String, Object> fields = reader.getObjects().get("o").getFields();
            assertEquals(42, fields.get("n"));
            assertEquals(5_000_000_000L, fields.get("big"));
            assertEquals(UINT64_MAX, fields.get("huge"));
            assertEquals(true, fields.get("flag"));
            assertTrue(fields.containsKey("none"));
            assertNull(fields.get("none"));
            assertArrayEquals(new byte[]{1, 2, 3}, (byte[]) fields.get("bytes"));
            Map<?, ?> n = (Map<?, ?>) fields.get("nested");
            assertArrayEquals(new Integer[]{1, 2, 3}, (Integer[]) n.get("dims"));
            assertArrayEquals(new String[]{"a", "b"}, (String[]) n.get("names"));
            assertArrayEquals(new Object[]{1, "two", null, 3.5, true}, (Object[]) n.get("mixed"));
            assertTrue(reader.getObjects().get("empty").getFields().isEmpty());
            assertArrayEquals(new Double[]{1.0, 2.0}, reader.getTables().get("T").getSignal("x", Double.class));
            reader.close();
        }
    }

    @Test
    public void integersOfEverySize(@TempDir Path dir) throws Exception {
        File f = dir.resolve("i.wll").toFile();
        WallWriter wall = new WallWriter(f);
        ReconTable t = wall.addTable("T", new String[]{"v"});
        wall.finalizeDefinitions();
        t.addRow(1);
        t.addRow(Integer.MAX_VALUE + 1L);
        t.addRow(Long.MIN_VALUE);
        t.addRow(UINT64_MAX);
        wall.flush();
        wall.close();
        WallReader reader = new WallReader(f);
        Object[] v = reader.getTables().get("T").getSignal("v");
        assertArrayEquals(new Object[]{1, Integer.MAX_VALUE + 1L, Long.MIN_VALUE, UINT64_MAX}, v);
        assertThrows(ReconException.class, () -> reader.getTables().get("T").getSignal("v", Integer.class),
                "values beyond int range are not truncated");
        assertArrayEquals(new Double[]{1.0, Integer.MAX_VALUE + 1.0, (double) Long.MIN_VALUE, UINT64_MAX.doubleValue()},
                reader.getTables().get("T").getSignal("v", Double.class));
        reader.close();
    }

    @Test
    public void transformsFollowTheSpec() throws Exception {
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY); // decimal comma: must not matter (8.1.2)
            assertArrayEquals(new Object[]{2.5, 3.0, true, "s", null},
                    Transforms.applyArray(new Object[]{3, 4.0, true, "s", null}, "aff(0.5,1)"),
                    "aff gives a float for an integer and leaves booleans and others unchanged");
        } finally {
            Locale.setDefault(before);
        }
        assertArrayEquals(new Object[]{-3, -4.0, false, "s", 2147483648L},
                Transforms.applyArray(new Object[]{3, 4.0, true, "s", Integer.MIN_VALUE}, "inv"));
        assertEquals(-1.5, Transforms.apply(1, " aff( -2 , .5 ) "), "spaces are ignored");
        assertEquals(250.0, Transforms.apply(2, "aff(1.25E2,0)"));
        for (String bad : new String[]{"aff(1,2", "aff(1;2)", "aff(1,inf)", "neg", "aff(1,0,0)", "aff(0,5,1)"}) {
            assertFalse(Transforms.isValid(bad), bad);
            assertEquals(7, Transforms.apply(7, bad), "an invalid transform leaves values unchanged (8.3)");
        }
        assertTrue(Transforms.isValid(""));
    }

    @Test
    public void affineAliasesReadAsFloats(@TempDir Path dir) throws Exception {
        File f = dir.resolve("a.mld").toFile();
        MeldWriter meld = new MeldWriter(f);
        ReconTable t = meld.addTable("T", new String[]{"n"});
        t.addAlias("half", "n", "aff(0.5,0)");
        assertThrows(ReconException.class, () -> t.addAlias("bad", "n", "aff(1,2"), "writers refuse invalid transforms");
        meld.finalizeDefinitions();
        t.setSignal("n", 1, 2, 3);
        meld.close();
        MeldReader reader = new MeldReader(f);
        ReconTable rt = reader.getTables().get("T");
        assertArrayEquals(new Object[]{0.5, 1.0, 1.5}, rt.getSignal("half"));
        assertArrayEquals(new Double[]{0.5, 1.0, 1.5}, rt.getSignal("half", Double.class));
        assertArrayEquals(new Double[]{1.0, 2.0, 3.0}, rt.getSignal("n", Double.class));
        assertThrows(ReconException.class, () -> rt.getSignal("half", Integer.class));
        reader.close();
    }

    @Test
    public void singlePrecision(@TempDir Path dir) throws Exception {
        for (boolean single : new boolean[]{false, true}) {
            File f = dir.resolve("p" + single + ".mld").toFile();
            MeldWriter meld = new MeldWriter(f, false, single, false);
            meld.addMeta("tol", 0.1);
            ReconTable t = meld.addTable("T", new String[]{"x"});
            meld.finalizeDefinitions();
            t.setSignal("x", 0.1, 2);
            meld.close();
            Map<Value, Value> toff = ConformanceTest.map(ConformanceTest.get(ConformanceTest.map(ConformanceTest.get(
                    ConformanceTest.map(ConformanceTest.get(ConformanceTest.header(f), "tabs")), "T")), "toff"));
            long i = ConformanceTest.get(ConformanceTest.map(ConformanceTest.get(toff, "x")), "i").asIntegerValue().toLong();
            byte[] bytes = Files.readAllBytes(f.toPath());
            assertEquals(single ? (byte) 0xca : (byte) 0xcb, bytes[(int) i + 1], "float 32 or 64");
            MeldReader reader = new MeldReader(f);
            Object[] x = reader.getTables().get("T").getSignal("x");
            assertEquals(single ? (double) 0.1f : 0.1, x[0]);
            assertEquals(2, x[1], "integers are not changed");
            assertEquals(0.1, reader.getFileMeta().get("tol"), "the header keeps full precision");
            reader.close();
        }
    }

    @Test
    public void largeMeldsReserveNineBytes(@TempDir Path dir) throws Exception {
        File f = dir.resolve("l.mld").toFile();
        MeldWriter meld = new MeldWriter(f, false, false, true);
        ReconTable t = meld.addTable("T", new String[]{"x", "y"});
        meld.finalizeDefinitions();
        meld.flush();
        Map<Value, Value> toff = ConformanceTest.map(ConformanceTest.get(ConformanceTest.map(ConformanceTest.get(
                ConformanceTest.map(ConformanceTest.get(ConformanceTest.header(f), "tabs")), "T")), "toff"));
        assertEquals(8, ConformanceTest.get(ConformanceTest.map(ConformanceTest.get(toff, "x")), "i").asStringValue().asString().length());
        t.setSignal("x", 1.0);
        meld.close();
        MeldReader reader = new MeldReader(f);
        assertArrayEquals(new Double[]{1.0}, reader.getTables().get("T").getSignal("x", Double.class));
        ReconException ex = assertThrows(ReconException.class, () -> reader.getTables().get("T").getSignal("y"));
        assertTrue(ex.getMessage().contains("Missing data"));
        reader.close();
    }

    /** A 5 GB meld held as two pieces: its header and one column at 5 000 000 000. */
    @Test
    public void readsOffsetsBeyond4GiB() throws Exception {
        long at = 5_000_000_000L;
        MessageBufferPacker column = MessagePack.newDefaultBufferPacker();
        column.packArrayHeader(2).packDouble(1.5).packDouble(2.5);
        byte[] data = column.toByteArray();
        MessageBufferPacker h = MessagePack.newDefaultBufferPacker();
        h.packMapHeader(3);
        h.packString("comp").packBoolean(false);
        h.packString("objs").packMapHeader(0);
        h.packString("tabs").packMapHeader(1).packString("T").packMapHeader(2);
        h.packString("vars").packArrayHeader(1).packString("x");
        h.packString("toff").packMapHeader(1).packString("x").packMapHeader(2);
        h.packString("i").packBigInteger(BigInteger.valueOf(at));
        h.packString("l").packInt(data.length);
        byte[] hb = h.toByteArray();
        byte[] head = ByteBuffer.allocate(18 + hb.length).put("recon:meld:v01".getBytes()).putInt(hb.length).put(hb).array();
        RandomAccessResource virtual = new RandomAccessResource() {
            @Override
            public boolean canWrite() {
                return false;
            }

            @Override
            public int read(long location, byte[] bytes) {
                byte[] piece = location >= at ? data : head;
                int from = (int) (location - (location >= at ? at : 0));
                int n = Math.max(0, Math.min(bytes.length, piece.length - from));
                System.arraycopy(piece, from, bytes, 0, n);
                return n;
            }

            @Override
            public void write(long location, byte[] bytes) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void close() {
            }
        };
        MeldReader reader = new MeldReader(virtual);
        assertArrayEquals(new Double[]{1.5, 2.5}, reader.getTables().get("T").getSignal("x", Double.class));
        reader.close();
    }

    @Test
    public void truncatedWalls(@TempDir Path dir) throws Exception {
        // broken_test.wll: the first entry's length is 0, which doesn't
        // decode, so no rows can be read (as pyrecon)
        WallReader broken = new WallReader(WallTest.class.getResourceAsStream("/samples/broken_test.wll"));
        assertEquals(0, broken.getTables().get("myTable").getSignal("variable0").length);
        assertTrue(broken.isTruncated());
        broken.close();

        File f = dir.resolve("t.wll").toFile();
        WallWriter wall = new WallWriter(f);
        ReconTable t = wall.addTable("T", new String[]{"x"});
        wall.finalizeDefinitions();
        for (int i = 0; i < 3; i++) {
            t.addRow((double) i);
        }
        wall.flush();
        wall.close();
        byte[] whole = Files.readAllBytes(f.toPath());
        WallReader complete = new WallReader(new ByteArrayInputStream(whole));
        assertArrayEquals(new Double[]{0.0, 1.0, 2.0}, complete.getTables().get("T").getSignal("x", Double.class));
        assertFalse(complete.isTruncated());
        complete.close();
        int entry = 4 + 1 + 2 + 1 + 9; // length, map(1), "T", array(1), float 64
        for (int cut : new int[]{1, 3, 5, entry - 1}) {
            WallReader reader = new WallReader(new ByteArrayInputStream(Arrays.copyOf(whole, whole.length - cut)));
            assertArrayEquals(new Double[]{0.0, 1.0}, reader.getTables().get("T").getSignal("x", Double.class), "cut " + cut);
            assertTrue(reader.isTruncated(), "cut " + cut);
            reader.close();
        }
    }
}
