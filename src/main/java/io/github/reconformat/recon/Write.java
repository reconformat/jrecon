/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon;

import io.github.reconformat.recon.exceptions.ReconException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.Value;

/**
 * Writes a recon-spec read/write matrix scenario (recon-spec matrix/README.md)
 * with jrecon's writers, so the matrix can check that every reader reads what
 * jrecon writes:
 *
 * <pre>
 * java -cp CLASSPATH io.github.reconformat.recon.Write SCENARIO OUT
 * </pre>
 *
 * SCENARIO is msgpack; OUT is written as a wall if it ends in {@code .wll},
 * otherwise as a meld. Exits 3 if the scenario needs something jrecon's
 * writers cannot do (float 32 in a wall, or float 32 for only some floats of a
 * meld), 1 on failure, 2 for bad usage.
 */
public final class Write {

    /** Exit status for a scenario jrecon cannot write. */
    public static final int UNSUPPORTED = 3;

    private Write() {
    }

    /** Thrown for a scenario jrecon's writers cannot write. */
    public static final class UnsupportedException extends Exception {

        private static final long serialVersionUID = 1L;

        UnsupportedException(String message) {
            super(message);
        }
    }

    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("usage: java io.github.reconformat.recon.Write SCENARIO OUT");
            System.exit(2);
        }
        try {
            Map<String, Object> scenario = read(Path.of(args[0]));
            write(scenario, new File(args[1]));
        } catch (UnsupportedException e) {
            System.err.println("not supported: " + e.getMessage());
            System.exit(UNSUPPORTED);
        } catch (IOException | ReconException | RuntimeException e) {
            System.err.println("error: " + e);
            System.exit(1);
        }
    }

    /** Reads a scenario: maps as maps, arrays as lists, integers as Long or BigInteger. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> read(Path path) throws IOException {
        try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(Files.readAllBytes(path))) {
            return (Map<String, Object>) toJava(unpacker.unpackValue());
        }
    }

    private static Object toJava(Value v) {
        switch (v.getValueType()) {
            case NIL:
                return null;
            case BOOLEAN:
                return v.asBooleanValue().getBoolean();
            case INTEGER:
                return v.asIntegerValue().isInLongRange() ? (Object) v.asIntegerValue().toLong()
                        : v.asIntegerValue().toBigInteger();
            case FLOAT:
                return v.asFloatValue().toDouble();
            case STRING:
                return v.asStringValue().asString();
            case BINARY:
                return v.asBinaryValue().asByteArray();
            case ARRAY:
                List<Object> list = new ArrayList<>();
                for (Value x : v.asArrayValue()) {
                    list.add(toJava(x));
                }
                return list;
            case MAP:
                Map<String, Object> map = new LinkedHashMap<>();
                for (Map.Entry<Value, Value> e : v.asMapValue().entrySet()) {
                    map.put(e.getKey().asStringValue().asString(), toJava(e.getValue()));
                }
                return map;
            default:
                throw new IllegalArgumentException("Unsupported value in a scenario: " + v);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> list(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? new ArrayList<>() : (List<T>) v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? new LinkedHashMap<>() : (Map<String, Object>) v;
    }

    private static boolean hasFloat(Object v) {
        if (v instanceof Double) {
            return true;
        }
        if (v instanceof Map) {
            return ((Map<?, ?>) v).values().stream().anyMatch(Write::hasFloat);
        }
        if (v instanceof List) {
            return ((List<?>) v).stream().anyMatch(Write::hasFloat);
        }
        return false;
    }

    /** Whether to narrow the meld's floats: jrecon narrows all of a meld's columns or none. */
    private static boolean single(Map<String, Object> s, boolean wall) throws UnsupportedException {
        boolean f32 = false;
        boolean f64 = false;
        for (Map<String, Object> t : Write.<Map<String, Object>>list(s, "tables")) {
            for (Map<String, Object> v : Write.<Map<String, Object>>list(t, "signals")) {
                f32 |= "float32".equals(v.get("type"));
                f64 |= "float64".equals(v.get("type"));
            }
        }
        if (!f32) {
            return false;
        }
        if (wall) {
            throw new UnsupportedException("jrecon writes float 32 only in melds");
        }
        if (f64) {
            throw new UnsupportedException("jrecon writes float 32 only for every float column of a meld");
        }
        return true;
    }

    private static Object typed(Object value, Object type) {
        if (("float64".equals(type) || "float32".equals(type)) && value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        return value;
    }

    /** Writes scenario S to OUT. */
    static void write(Map<String, Object> s, File out) throws IOException, ReconException, UnsupportedException {
        boolean wall = out.getName().endsWith(".wll");
        boolean single = single(s, wall);
        ReconWriter writer = wall ? new WallWriter(out) : new MeldWriter(out, false, single, false);
        List<Map<String, Object>> tables = list(s, "tables");
        List<Map<String, Object>> objects = list(s, "objects");
        for (Map.Entry<String, Object> e : map(s, "metadata").entrySet()) {
            writer.addMeta(e.getKey(), e.getValue());
        }
        List<ReconTable> tws = new ArrayList<>();
        for (Map<String, Object> t : tables) {
            ReconTable tw = writer.addTable((String) t.get("name"));
            for (Map.Entry<String, Object> e : map(t, "metadata").entrySet()) {
                tw.addMeta(e.getKey(), e.getValue());
            }
            for (Map<String, Object> v : Write.<Map<String, Object>>list(t, "signals")) {
                tw.addSignal((String) v.get("name"));
            }
            for (Map<String, Object> a : Write.<Map<String, Object>>list(t, "aliases")) {
                Object transform = a.get("transform");
                tw.addAlias((String) a.get("name"), (String) a.get("of"), transform == null ? "" : (String) transform);
            }
            for (Map<String, Object> v : Write.<Map<String, Object>>list(t, "signals")) {
                for (Map.Entry<String, Object> e : map(v, "metadata").entrySet()) {
                    tw.addSignalMeta((String) v.get("name"), e.getKey(), e.getValue());
                }
            }
            for (Map<String, Object> a : Write.<Map<String, Object>>list(t, "aliases")) {
                for (Map.Entry<String, Object> e : map(a, "metadata").entrySet()) {
                    tw.addSignalMeta((String) a.get("name"), e.getKey(), e.getValue());
                }
            }
            tws.add(tw);
        }
        List<ReconObject> ows = new ArrayList<>();
        for (Map<String, Object> o : objects) {
            ReconObject ow = writer.addObject((String) o.get("name"));
            for (Map.Entry<String, Object> e : map(o, "metadata").entrySet()) {
                ow.addMeta(e.getKey(), e.getValue());
            }
            if (!wall) {
                // A meld object's fields are set before the definitions are finalized
                for (Map<String, Object> entry : Write.<Map<String, Object>>list(o, "fields")) {
                    for (Map.Entry<String, Object> e : entry.entrySet()) {
                        ow.addField(e.getKey(), e.getValue());
                    }
                }
            }
            ows.add(ow);
        }
        writer.finalizeDefinitions();
        for (int k = 0; k < tables.size(); k++) {
            Map<String, Object> t = tables.get(k);
            List<Map<String, Object>> signals = list(t, "signals");
            List<List<Object>> rows = list(t, "rows");
            if (wall) {
                for (List<Object> row : rows) {
                    Object[] values = new Object[row.size()];
                    for (int j = 0; j < values.length; j++) {
                        values[j] = typed(row.get(j), signals.get(j).get("type"));
                    }
                    tws.get(k).addRow(values);
                }
            } else {
                for (int j = 0; j < signals.size(); j++) {
                    Object[] column = new Object[rows.size()];
                    for (int r = 0; r < column.length; r++) {
                        column[r] = typed(rows.get(r).get(j), signals.get(j).get("type"));
                    }
                    tws.get(k).setSignal((String) signals.get(j).get("name"), column);
                }
            }
        }
        if (wall) {
            for (int k = 0; k < objects.size(); k++) {
                for (Map<String, Object> entry : Write.<Map<String, Object>>list(objects.get(k), "fields")) {
                    for (Map.Entry<String, Object> e : entry.entrySet()) {
                        ows.get(k).addField(e.getKey(), e.getValue());
                    }
                }
            }
        }
        writer.close();
    }
}
