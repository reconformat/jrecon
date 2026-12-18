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

import java.util.List;
import java.util.ArrayList;
import org.msgpack.value.ValueType;
import com.github.harmanpa.jrecon.utils.Collections;
import java.util.LinkedHashMap;
import com.github.harmanpa.jrecon.exceptions.FinalizedException;
import com.github.harmanpa.jrecon.exceptions.ReadOnlyException;
import com.github.harmanpa.jrecon.exceptions.ReconException;
import java.io.IOException;
import java.io.Serializable;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.ArrayValue;
import org.msgpack.value.ImmutableValue;
import org.msgpack.value.MapValue;
import org.msgpack.value.Value;
import static org.msgpack.value.ValueType.ARRAY;
import static org.msgpack.value.ValueType.BOOLEAN;
import static org.msgpack.value.ValueType.FLOAT;
import static org.msgpack.value.ValueType.INTEGER;
import static org.msgpack.value.ValueType.MAP;

/**
 *
 * @author pete
 */
public abstract class ReconReader extends ReconFile implements Serializable {

    private Map<String, ReconTable> tables;
    private Map<String, ReconObject> objects;
    private Map<String, Object> meta;
    private boolean comp = false;
    private boolean headerRead = false;

    private int readFixedHeader() throws IOException {
        byte[] fixed = readFixedHeaderBytes();
        if (!getFileTypeString().equals(new String(Arrays.copyOf(fixed, 14)))) {
            throw new IOException("Incorrect file type");
        }
        return ByteBuffer.wrap(Arrays.copyOfRange(fixed, 14, 18)).getInt();
    }

    protected abstract String getFileTypeString();

    protected abstract byte[] readFixedHeaderBytes() throws IOException;

    protected abstract byte[] readVariableHeaderBytes(int size) throws IOException;

    protected final void readHeader() throws IOException {
        if (!headerRead) {
            int variableHeaderSize = readFixedHeader();
            byte[] variableHeaderBytes = readVariableHeaderBytes(variableHeaderSize);
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(variableHeaderBytes)) {
                visitHeader(unpacker);
            }
            headerRead = true;
        }
    }

    protected final void visitHeader(MessageUnpacker unpacker) throws IOException {
        int mapLength = unpacker.unpackMapHeader();
        for (int i = 0; i < mapLength; i++) {
            String name = readKey(unpacker);
            if (null != name) switch (name) {
                case "fmeta":
                    this.meta = visitMetaMap(unpacker);
                    break;
                case "tabs":
                    this.tables = visitTableMap(unpacker);
                    break;
                case "objs":
                    this.objects = visitObjectMap(unpacker);
                    break;
                case "comp":
                    // Only true means compressed; absent or nil means false
                    if (nextIs(unpacker, ValueType.BOOLEAN)) {
                        this.comp = unpacker.unpackBoolean();
                    } else {
                        unpacker.skipValue();
                    }
                    break;
                default:
                    unpacker.skipValue(); // unknown keys are ignored
                    break;
            }
        }
        if (this.meta == null) {
            this.meta = Collections.emptyMap();
        }
        if (this.tables == null) {
            this.tables = Collections.emptyMap();
        }
        if (this.objects == null) {
            this.objects = Collections.emptyMap();
        }
    }

    // ---- Tolerant header reading (CLARIFICATIONS 2): an absent key, nil and an
    // empty map mean the same, and unknown keys are ignored.

    protected static boolean nextIs(MessageUnpacker unpacker, ValueType type) throws IOException {
        return unpacker.hasNext() && unpacker.getNextFormat().getValueType() == type;
    }

    /** True (and the nil consumed) if the next value is nil. */
    protected static boolean skipNil(MessageUnpacker unpacker) throws IOException {
        if (nextIs(unpacker, ValueType.NIL)) {
            unpacker.unpackNil();
            return true;
        }
        return false;
    }

    /** A map key, or null (with the key and its value skipped) if it is not a string. */
    protected static String readKey(MessageUnpacker unpacker) throws IOException {
        if (nextIs(unpacker, ValueType.STRING)) {
            return unpacker.unpackString();
        }
        unpacker.skipValue();
        unpacker.skipValue();
        return null;
    }

    /** A string, or "" for nil or any other type. */
    protected static String readOptionalString(MessageUnpacker unpacker) throws IOException {
        if (nextIs(unpacker, ValueType.STRING)) {
            return unpacker.unpackString();
        }
        unpacker.skipValue();
        return "";
    }

    /** An array of strings; nil reads as empty. */
    protected static List<String> readStringArray(MessageUnpacker unpacker) throws IOException {
        List<String> out = new ArrayList<>();
        if (skipNil(unpacker)) {
            return out;
        }
        int n = unpacker.unpackArrayHeader();
        for (int i = 0; i < n; i++) {
            out.add(readOptionalString(unpacker));
        }
        return out;
    }

    /**
     * The header size of the next map, 0 for nil (or anything that is not a
     * map, which is skipped).
     */
    protected static int readMapHeader(MessageUnpacker unpacker) throws IOException {
        if (nextIs(unpacker, ValueType.MAP)) {
            return unpacker.unpackMapHeader();
        }
        unpacker.skipValue();
        return 0;
    }

    /**
     * An offset or length; -1 if it is not an integer (an unwritten
     * placeholder: missing data, CLARIFICATIONS 6.4).
     */
    protected static int readOffset(MessageUnpacker unpacker) throws IOException {
        if (nextIs(unpacker, ValueType.INTEGER)) {
            long value = unpacker.unpackLong();
            if (value < 0 || value > Integer.MAX_VALUE) {
                throw new IOException("Offsets of 2 GiB or more are not supported yet: " + value);
            }
            return (int) value;
        }
        unpacker.skipValue();
        return -1;
    }

    protected final Object readObject(MessageUnpacker unpacker) throws IOException {
        ImmutableValue value = unpacker.unpackValue();
        return valueToObject(value);
    }

    protected final Object valueToObject(Value value) throws IOException {
        switch (value.getValueType()) {
            case ARRAY:
                return arrayToObject(value.asArrayValue());
            case BOOLEAN:
                return value.asBooleanValue().getBoolean();
            case FLOAT:
                return value.asFloatValue().toDouble();
            case INTEGER:
                return value.asIntegerValue().asInt();
            case MAP:
                return mapToObject(value.asMapValue());
            case STRING:
                return value.asStringValue().asString();
            default:
                return null;
        }
    }

    protected final Object arrayToObject(ArrayValue array) throws IOException {
        if (array.size()==0) {
            return new Object[0];
        }
        switch (array.getValueType()) {
            case BOOLEAN:
                Boolean[] out = new Boolean[array.size()];
                for (int i = 0; i < array.size(); i++) {
                    out[i] = array.get(i).asBooleanValue().getBoolean();
                }
                return out;
            case FLOAT:
                Double[] out2 = new Double[array.size()];
                for (int i = 0; i < array.size(); i++) {
                    out2[i] = array.get(i).asFloatValue().toDouble();
                }
                return out2;
            case INTEGER:
                Integer[] out3 = new Integer[array.size()];
                for (int i = 0; i < array.size(); i++) {
                    out3[i] = array.get(i).asIntegerValue().asInt();
                }
                return out3;
            case ARRAY:
                Object[] out5 = new Object[array.size()];
                for (int i = 0; i < array.size(); i++) {
                    out5[i] = arrayToObject(array.get(i).asArrayValue());
                }
                return out5;
            case MAP:
                Object[] out6 = new Object[array.size()];
                for (int i = 0; i < array.size(); i++) {
                    out6[i] = mapToObject(array.get(i).asMapValue());
                }
                return out6;
            default:
                return new Object[0];
        }
    }

    protected final Object mapToObject(MapValue map) throws IOException {
        Value[] kv = map.getKeyValueArray();
        if ((kv.length % 2) != 0) {
            throw new IOException("Found map with odd number of keys+values");
        }
        LinkedHashMap<Object, Object> builder = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i = i + 2) {
            builder.put(valueToObject(kv[i]), valueToObject(kv[i + 1]));
        }
        return Collections.unmodifiable(builder);
    }

    protected final Map<String, Object> visitMetaMap(MessageUnpacker unpacker) throws IOException {
        int mapLength = readMapHeader(unpacker);
        LinkedHashMap<String, Object> builder = new LinkedHashMap<>();
        for (int i = 0; i < mapLength; i++) {
            String name = readKey(unpacker);
            if (name == null) {
                continue;
            }
            Object value = readObject(unpacker);
            builder.put(name, value);
        }
        return Collections.unmodifiable(builder);
    }

    protected final Map<String, ReconTable> visitTableMap(MessageUnpacker unpacker) throws IOException {
        int mapLength = readMapHeader(unpacker);
        LinkedHashMap<String, ReconTable> builder = new LinkedHashMap<>();
        for (int i = 0; i < mapLength; i++) {
            String name = readKey(unpacker);
            if (name == null) {
                continue;
            }
            ReconTable table = visitTable(name, unpacker);
            builder.put(name, table);
        }
        return Collections.unmodifiable(builder);
    }

    protected abstract ReconTable visitTable(String name, MessageUnpacker unpacker) throws IOException;

    protected final Map<String, ReconObject> visitObjectMap(MessageUnpacker unpacker) throws IOException {
        int mapLength = readMapHeader(unpacker);
        LinkedHashMap<String, ReconObject> builder = new LinkedHashMap<>();
        for (int i = 0; i < mapLength; i++) {
            String name = readKey(unpacker);
            if (name == null) {
                continue;
            }
            ReconObject object = visitObject(name, unpacker);
            builder.put(name, object);
        }
        return Collections.unmodifiable(builder);
    }

    protected abstract ReconObject visitObject(String name, MessageUnpacker unpacker) throws IOException;

    @Override
    public final ReconTable addTable(String name, String... signals) throws ReconException {
        throw new FinalizedException();
    }

    @Override
    public final ReconObject addObject(String name) throws ReconException {
        throw new FinalizedException();
    }

    @Override
    public final void addMeta(String name, Object value) throws ReconException {
        throw new FinalizedException();
    }

    @Override
    public final boolean isDefined() {
        return true;
    }

    public boolean isCompressed() {
        return comp;
    }

    @Override
    public final void finalizeDefinitions() throws IOException {
    }

    @Override
    public final Map<String, ReconObject> getObjects() throws ReconException {
        try {
            readHeader();
            return objects;
        } catch (IOException ex) {
            throw new ReconException("Could not read header", ex);
        }
    }

    @Override
    public final Map<String, ReconTable> getTables() throws ReconException {
        try {
            readHeader();
            return tables;
        } catch (IOException ex) {
            throw new ReconException("Could not read header", ex);
        }
    }

    @Override
    public final Map<String, Object> getFileMeta() throws ReconException {
        try {
            readHeader();
            return meta;
        } catch (IOException ex) {
            throw new ReconException("Could not read header", ex);
        }
    }

    @Override
    public final void flush() throws IOException {
    }

    abstract class ReconObjectReader implements ReconObject {

        private final String name;
        private final Map<String, Object> meta;

        public ReconObjectReader(String name, Map<String, Object> meta) {
            this.name = name;
            this.meta = meta;
        }

        @Override
        public final String getName() {
            return name;
        }

        @Override
        public final Map<String, Object> getObjectMeta() {
            return meta;
        }

        @Override
        public final void addField(String name, Object value) throws ReconException {
            throw new ReadOnlyException();
        }

        @Override
        public final void addMeta(String name, Object value) throws ReconException {
            throw new FinalizedException();
        }
    }

    abstract class ReconTableReader implements ReconTable {

        private final String name;
        private final String[] signals;
        private final Map<String, Object> meta;
        private final Map<String, Map<String, Object>> signalMeta;

        public ReconTableReader(String name, String[] signals, Map<String, Object> meta, Map<String, Map<String, Object>> signalMeta) {
            this.name = name;
            this.signals = signals;
            this.meta = meta;
            this.signalMeta = signalMeta;
        }

        @Override
        public final String getName() {
            return name;
        }

        @Override
        public final String[] getSignals() {
            return signals;
        }

        @Override
        public final Map<String, Object> getTableMeta() {
            return meta;
        }

        @Override
        public final Map<String, Object> getSignalMeta(String signal) {
            return signalMeta.containsKey(signal) ? signalMeta.get(signal) : new HashMap<>();
        }

        @Override
        public final void addRow(Object... data) throws ReconException {
            throw new ReadOnlyException();
        }

        @Override
        public void addSignal(String signal) throws ReconException {
            throw new ReadOnlyException();
        }

        @Override
        public final void addMeta(String name, Object data) throws ReconException {
            throw new FinalizedException();
        }

        @Override
        public final void addSignalMeta(String signal, String name, Object data) throws ReconException {
            throw new FinalizedException();
        }

        @Override
        public final void addAlias(String var, String alias, String transform) throws ReconException {
            throw new FinalizedException();
        }

        @Override
        public final void addAlias(String var, String alias) throws ReconException {
            throw new FinalizedException();
        }

        @Override
        public final void setSignal(String signal, Object... data) throws ReconException {
            throw new ReadOnlyException();
        }
    }
}
