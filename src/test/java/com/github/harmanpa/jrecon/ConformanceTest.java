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
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.Value;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The header rules of recon-spec CLARIFICATIONS.md, checked on the raw
 * msgpack jrecon writes, and the tolerant reading it requires.
 */
public class ConformanceTest {

    /** The variable header of a wall or meld as a msgpack map. */
    static Map<Value, Value> header(File f) throws IOException {
        byte[] bytes = Files.readAllBytes(f.toPath());
        int size = ByteBuffer.wrap(bytes, 14, 4).getInt();
        try (MessageUnpacker u = MessagePack.newDefaultUnpacker(Arrays.copyOfRange(bytes, 18, 18 + size))) {
            return u.unpackValue().asMapValue().map();
        }
    }

    static Value get(Map<Value, Value> map, String key) {
        return map.get(org.msgpack.value.ValueFactory.newString(key));
    }

    static Map<Value, Value> map(Value v) {
        return v.asMapValue().map();
    }

    private File writeMeld(Path dir, boolean compressed, boolean writeAll) throws Exception {
        File f = dir.resolve(compressed ? "c.mld" : "u.mld").toFile();
        MeldWriter meld = new MeldWriter(f, compressed);
        ReconTable t = meld.addTable("T", new String[]{"time", "x"});
        t.addAlias("neg_x", "x", "inv");
        t.addAlias("same_x", "x");
        t.addSignalMeta("x", "units", "m");
        t.addSignalMeta("neg_x", "units", "m");
        meld.addObject("o");
        meld.finalizeDefinitions();
        t.setSignal("time", 0.0, 1.0);
        if (writeAll) {
            t.setSignal("x", 2.0, 3.0);
        }
        meld.flush();
        meld.close();
        return f;
    }

    @Test
    public void meldHeader(@TempDir Path dir) throws Exception {
        for (boolean compressed : new boolean[]{false, true}) {
            Map<Value, Value> h = header(writeMeld(dir, compressed, true));
            assertEquals(compressed ? "\"gzip\"" : "false", get(h, "comp").toJson(), "comp is written (gzip when compressed)");
            assertNull(get(h, "fmeta"), "empty fmeta is omitted");
            Map<Value, Value> t = map(get(map(get(h, "tabs")), "T"));
            assertNull(get(t, "tmeta"), "empty tmeta is omitted");
            assertEquals("[\"time\",\"x\",\"neg_x\",\"same_x\"]", get(t, "vars").toJson());
            Map<Value, Value> toff = map(get(t, "toff"));
            Map<Value, Value> x = map(get(toff, "x"));
            Map<Value, Value> negX = map(get(toff, "neg_x"));
            Map<Value, Value> sameX = map(get(toff, "same_x"));
            assertNull(get(x, "t"), "an empty transform is omitted");
            assertNull(get(sameX, "t"), "an empty transform is omitted");
            assertEquals("inv", get(negX, "t").asStringValue().asString());
            assertEquals(get(x, "i"), get(negX, "i"), "an alias shares its signal's block");
            assertEquals(get(x, "l"), get(negX, "l"));
            assertEquals(get(x, "i"), get(sameX, "i"));
            // 7.7: gzip shuffles columns of floats, and aliases carry their signal's filter
            for (Map<Value, Value> v : List.of(x, negX, sameX)) {
                assertEquals(compressed ? "\"shuffle\"" : null, v.containsKey(org.msgpack.value.ValueFactory.newString("f"))
                        ? get(v, "f").toJson() : null);
            }
            Map<Value, Value> vmeta = map(get(t, "vmeta"));
            assertEquals(2, vmeta.size(), "only variables with metadata, aliases included");
            assertNull(get(map(get(map(get(h, "objs")), "o")), "ometa"), "empty ometa is omitted");

            MeldReader reader = new MeldReader(dir.resolve(compressed ? "c.mld" : "u.mld").toFile());
            ReconTable rt = reader.getTables().get("T");
            assertArrayEquals(new Double[]{-2.0, -3.0}, rt.getSignal("neg_x", Double.class));
            assertArrayEquals(new Double[]{2.0, 3.0}, rt.getSignal("same_x", Double.class));
            assertEquals("m", rt.getSignalMeta("neg_x").get("units"));
            reader.close();
        }
    }

    @Test
    public void unwrittenDataIsAPlaceholderAndReadsAsMissing(@TempDir Path dir) throws Exception {
        File f = writeMeld(dir, false, false);
        Map<Value, Value> toff = map(get(map(get(map(get(header(f), "tabs")), "T")), "toff"));
        assertTrue(get(map(get(toff, "x")), "i").isStringValue(), "unwritten offsets are placeholders (6.4)");
        assertTrue(get(map(get(toff, "time")), "i").isIntegerValue());
        MeldReader reader = new MeldReader(f);
        ReconTable t = reader.getTables().get("T");
        assertArrayEquals(new Double[]{0.0, 1.0}, t.getSignal("time", Double.class));
        ReconException ex = assertThrows(ReconException.class, () -> t.getSignal("x"));
        assertTrue(ex.getMessage().contains("Missing data"), ex.getMessage());
        assertTrue(reader.getObjects().get("o").getFields().isEmpty(), "an object is written at the first flush");
        reader.close();
    }

    @Test
    public void aliasesHaveNoDataOfTheirOwn(@TempDir Path dir) throws Exception {
        MeldWriter meld = new MeldWriter(dir.resolve("a.mld").toFile());
        ReconTable t = meld.addTable("T", new String[]{"x"});
        t.addAlias("y", "x", "inv");
        meld.finalizeDefinitions();
        assertThrows(ReconException.class, () -> t.setSignal("y", 1.0));
        assertThrows(ReconException.class, () -> t.addAlias("x", "x"));
    }

    @Test
    public void wallHeader(@TempDir Path dir) throws Exception {
        File f = dir.resolve("w.wll").toFile();
        WallWriter wall = new WallWriter(f);
        ReconTable t = wall.addTable("T", new String[]{"time", "x"});
        t.addAlias("neg_x", "x", "inv");
        t.addSignalMeta("neg_x", "units", "m");
        ReconTable plain = wall.addTable("P", new String[]{"a"});
        wall.addObject("o");
        wall.finalizeDefinitions();
        t.addRow(0.0, 2.0);
        plain.addRow(1.0);
        wall.flush();
        wall.close();

        Map<Value, Value> h = header(f);
        assertNull(get(h, "fmeta"));
        Map<Value, Value> tabs = map(get(h, "tabs"));
        Map<Value, Value> tt = map(get(tabs, "T"));
        assertEquals("{\"units\":\"m\"}", get(map(get(tt, "vmeta")), "neg_x").toJson(), "alias metadata is kept");
        Map<Value, Value> pt = map(get(tabs, "P"));
        assertNull(get(pt, "als"), "no aliases: als omitted");
        assertNull(get(pt, "vmeta"), "no metadata: vmeta omitted");
        assertNull(get(pt, "tmeta"));

        WallReader reader = new WallReader(f);
        assertEquals("m", reader.getTables().get("T").getSignalMeta("neg_x").get("units"));
        assertArrayEquals(new Double[]{-2.0}, reader.getTables().get("T").getSignal("neg_x", Double.class));
        reader.close();
    }

    /** nil for every optional map and transform, plus keys this version doesn't know. */
    @Test
    public void readsNilAndUnknownKeys(@TempDir Path dir) throws Exception {
        byte[] data;
        {
            org.msgpack.core.MessageBufferPacker p = MessagePack.newDefaultBufferPacker();
            p.packArrayHeader(2).packDouble(1.0).packDouble(2.0);
            data = p.toByteArray();
        }
        // The data starts at 200, after zero padding (CLARIFICATIONS 6.3)
        byte[] header = tolerantHeader(200, data.length);
        assertTrue(18 + header.length < 200);
        File f = dir.resolve("tolerant.mld").toFile();
        ByteBuffer bb = ByteBuffer.allocate(200 + data.length);
        bb.put("recon:meld:v01".getBytes()).putInt(header.length).put(header);
        bb.position(200);
        bb.put(data);
        Files.write(f.toPath(), bb.array());

        MeldReader reader = new MeldReader(f);
        assertTrue(reader.getFileMeta().isEmpty());
        assertTrue(reader.getObjects().isEmpty());
        ReconTable t = reader.getTables().get("T");
        assertTrue(t.getTableMeta().isEmpty());
        assertArrayEquals(new Double[]{1.0, 2.0}, t.getSignal("x", Double.class));
        reader.close();
    }

    private static byte[] tolerantHeader(int offset, int length) throws IOException {
        org.msgpack.core.MessageBufferPacker h = MessagePack.newDefaultBufferPacker();
        h.packMapHeader(5);
        h.packString("fmeta").packNil();
        h.packString("future").packArrayHeader(1).packInt(7);
        h.packString("tabs").packMapHeader(1);
        h.packString("T").packMapHeader(5);
        h.packString("tmeta").packNil();
        h.packString("vars").packArrayHeader(1).packString("x");
        h.packString("vmeta").packNil();
        h.packString("extra").packBoolean(true);
        h.packString("toff").packMapHeader(1);
        h.packString("x").packMapHeader(4);
        h.packString("i").packInt(offset);
        h.packString("l").packInt(length);
        h.packString("t").packNil();
        h.packString("unknown").packString("?");
        h.packString("objs").packNil();
        h.packString("comp").packNil();
        return h.toByteArray();
    }
}
