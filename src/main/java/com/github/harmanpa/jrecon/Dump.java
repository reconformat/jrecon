/*
 * The MIT License
 *
 * Copyright 2026 CyDesign Limited.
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
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Array;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/**
 * Prints a wall or meld file as the canonical JSON of the recon-spec
 * conformance fixtures (recon-spec fixtures/README.md), so that jrecon can be
 * checked with recon-spec's {@code tools/check.py}:
 *
 * <pre>
 * java -cp CLASSPATH com.github.harmanpa.jrecon.Dump FILE
 * </pre>
 *
 * Exits 1, with the reason on stderr, if the file cannot be read. A truncated
 * wall (CLARIFICATIONS.md section 9) is dumped up to its last complete entry,
 * with a warning on stderr.
 */
public final class Dump {

    static final byte[] WALL_ID = "recon:wall:v01".getBytes(StandardCharsets.US_ASCII);
    static final byte[] MELD_ID = "recon:meld:v01".getBytes(StandardCharsets.US_ASCII);

    private Dump() {
    }

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("usage: java com.github.harmanpa.jrecon.Dump FILE");
            System.exit(2);
        }
        try (ReconReader reader = open(Path.of(args[0]))) {
            Writer out = new OutputStreamWriter(System.out, StandardCharsets.UTF_8);
            dump(reader, out);
            out.flush();
            if (reader instanceof WallReader && ((WallReader) reader).isTruncated()) {
                System.err.println("warning: file is truncated after its last complete entry");
            }
        } catch (IOException | ReconException | RuntimeException e) {
            System.err.println("error: " + e);
            System.exit(1);
        }
    }

    /**
     * Opens a wall or meld, whichever the file's identifier says it is.
     */
    public static ReconReader open(Path file) throws IOException, ReconException {
        byte[] id = new byte[14];
        try (InputStream in = Files.newInputStream(file)) {
            if (in.readNBytes(id, 0, id.length) == id.length) {
                if (Arrays.equals(id, WALL_ID)) {
                    return new WallReader(file);
                }
                if (Arrays.equals(id, MELD_ID)) {
                    return new MeldReader(file);
                }
            }
        }
        throw new ReconException("Not a recon v01 file: " + file);
    }

    /**
     * Writes the file's canonical JSON. Keys are sorted, as in the reference
     * reader's output.
     */
    public static void dump(ReconReader reader, Appendable out) throws IOException, ReconException {
        Map<String, Object> root = new TreeMap<>();
        root.put("format", reader instanceof WallReader ? "wall" : "meld");
        root.put("metadata", reader.getFileMeta());
        Map<String, Object> tables = new TreeMap<>();
        for (ReconTable table : reader.getTables().values()) {
            Map<String, Object> variables = new TreeMap<>();
            for (String variable : table.getVariables()) {
                Map<String, Object> v = new TreeMap<>();
                v.put("metadata", table.getSignalMeta(variable));
                v.put("values", table.getSignal(variable));
                variables.put(variable, v);
            }
            Map<String, Object> t = new TreeMap<>();
            t.put("metadata", table.getTableMeta());
            t.put("variables", variables);
            tables.put(table.getName(), t);
            if (reader instanceof WallReader) {
                ((WallReader) reader).release(table.getName());
            }
        }
        root.put("tables", tables);
        Map<String, Object> objects = new TreeMap<>();
        for (ReconObject object : reader.getObjects().values()) {
            Map<String, Object> o = new TreeMap<>();
            o.put("metadata", object.getObjectMeta());
            o.put("fields", object.getFields());
            objects.put(object.getName(), o);
        }
        root.put("objects", objects);
        write(root, out, 0);
        out.append('\n');
    }

    private static void write(Object value, Appendable out, int indent) throws IOException {
        if (value == null) {
            out.append("null");
        } else if (value instanceof Boolean || value instanceof Integer || value instanceof Long
                || value instanceof Short || value instanceof Byte || value instanceof BigInteger) {
            out.append(value.toString());
        } else if (value instanceof Float || value instanceof Double) {
            // Float 32 is written as the double it widens to (fixtures/README.md)
            double d = ((Number) value).doubleValue();
            out.append(Double.isNaN(d) ? "NaN" : Double.isInfinite(d) ? (d > 0 ? "Infinity" : "-Infinity")
                    : Double.toString(d));
        } else if (value instanceof Number) {
            out.append(value.toString());
        } else if (value instanceof CharSequence || value instanceof Character) {
            string(value.toString(), out);
        } else if (value instanceof Map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                sorted.put(String.valueOf(e.getKey()), e.getValue());
            }
            if (sorted.isEmpty()) {
                out.append("{}");
                return;
            }
            out.append("{\n");
            int i = 0;
            for (Map.Entry<String, Object> e : sorted.entrySet()) {
                indent(out, indent + 1);
                string(e.getKey(), out);
                out.append(": ");
                write(e.getValue(), out, indent + 1);
                out.append(++i < sorted.size() ? ",\n" : "\n");
            }
            indent(out, indent);
            out.append('}');
        } else if (value instanceof byte[]) {
            // msgpack binary has no JSON form: written as its unsigned bytes
            byte[] bytes = (byte[]) value;
            Integer[] ints = new Integer[bytes.length];
            for (int i = 0; i < bytes.length; i++) {
                ints[i] = bytes[i] & 0xff;
            }
            write(ints, out, indent);
        } else if (value.getClass().isArray() || value instanceof Collection) {
            Object[] items = value instanceof Collection ? ((Collection<?>) value).toArray() : box(value);
            if (items.length == 0) {
                out.append("[]");
                return;
            }
            out.append("[\n");
            for (int i = 0; i < items.length; i++) {
                indent(out, indent + 1);
                write(items[i], out, indent + 1);
                out.append(i + 1 < items.length ? ",\n" : "\n");
            }
            indent(out, indent);
            out.append(']');
        } else {
            string(value.toString(), out);
        }
    }

    private static Object[] box(Object array) {
        if (array instanceof Object[]) {
            return (Object[]) array;
        }
        Object[] out = new Object[Array.getLength(array)];
        for (int i = 0; i < out.length; i++) {
            out[i] = Array.get(array, i);
        }
        return out;
    }

    private static void indent(Appendable out, int n) throws IOException {
        for (int i = 0; i < n; i++) {
            out.append(' ');
        }
    }

    private static void string(String s, Appendable out) throws IOException {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
    }
}
