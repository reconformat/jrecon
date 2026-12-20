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
package io.github.reconformat.recon;

import org.msgpack.value.IntegerValue;
import java.util.List;
import java.util.ArrayList;
import org.msgpack.value.ValueType;
import io.github.reconformat.recon.utils.Collections;
import java.util.LinkedHashMap;
import io.github.reconformat.recon.exceptions.FinalizedException;
import io.github.reconformat.recon.exceptions.ReadOnlyException;
import io.github.reconformat.recon.exceptions.ReconException;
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
    private Codec codec = Codec.NONE;
    /** The header's comp, as JSON, when it names a codec jrecon cannot decompress (7.5). */
    private String unknownCodec;
    private boolean headerRead = false;

    private int readFixedHeader() throws IOException {
        byte[] fixed = readFixedHeaderBytes();
        if (!getFileTypeString().equals(new String(Arrays.copyOf(fixed, 14)))) {
            throw new IOException("Incorrect file type");
        }
        long size = Integer.toUnsignedLong(ByteBuffer.wrap(Arrays.copyOfRange(fixed, 14, 18)).getInt());
        if (size > Integer.MAX_VALUE - 8) {
            throw new IOException("Header of " + size + " bytes is too large to read");
        }
        return (int) size;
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
                    visitComp(unpacker.unpackValue());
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
     * placeholder: missing data, CLARIFICATIONS 6.4) or is beyond what a
     * file can hold.
     */
    protected static long readOffset(MessageUnpacker unpacker) throws IOException {
        if (nextIs(unpacker, ValueType.INTEGER)) {
            IntegerValue value = unpacker.unpackValue().asIntegerValue();
            if (value.isInLongRange() && value.toLong() >= 0) {
                return value.toLong();
            }
            return -1;
        }
        unpacker.skipValue();
        return -1;
    }

    protected final Object readObject(MessageUnpacker unpacker) throws IOException {
        ImmutableValue value = unpacker.unpackValue();
        return valueToObject(value);
    }

    /**
     * A msgpack value as Java: nil as null, booleans, integers as
     * {@code Integer}, {@code Long} or {@code BigInteger} (the smallest that
     * holds the value), floats (32 or 64 bit) as {@code Double}, strings,
     * binary as {@code byte[]}, arrays (see {@link #arrayToObject}) and maps.
     * Extension values are returned as null.
     */
    protected final Object valueToObject(Value value) throws IOException {
        switch (value.getValueType()) {
            case NIL:
                return null;
            case ARRAY:
                return arrayToObject(value.asArrayValue());
            case BOOLEAN:
                return value.asBooleanValue().getBoolean();
            case FLOAT:
                return value.asFloatValue().toDouble();
            case INTEGER: {
                IntegerValue i = value.asIntegerValue();
                if (i.isInIntRange()) {
                    return i.toInt();
                }
                if (i.isInLongRange()) {
                    return i.toLong();
                }
                return i.toBigInteger();
            }
            case MAP:
                return mapToObject(value.asMapValue());
            case STRING:
                return value.asStringValue().asString();
            case BINARY:
                return value.asBinaryValue().asByteArray();
            default:
                return null;
        }
    }

    /**
     * An array as a Java array: {@code Boolean[]}, {@code Double[]},
     * {@code Integer[]}, {@code Long[]} or {@code String[]} when every
     * element is of that type (an {@code Integer} widened to {@code Long}
     * where needed), else {@code Object[]} of {@link #valueToObject} (mixed
     * types, nil, nested arrays and maps, binary).
     */
    protected final Object arrayToObject(ArrayValue array) throws IOException {
        int n = array.size();
        Object[] values = new Object[n];
        Class<?> common = null;
        boolean uniform = n > 0;
        for (int i = 0; i < n; i++) {
            Object v = valueToObject(array.get(i));
            values[i] = v;
            if (!uniform) {
                continue;
            }
            Class<?> k = v == null ? null : v.getClass();
            if (k == Integer.class && common == Long.class) {
                k = Long.class;
            } else if (k == Long.class && common == Integer.class) {
                common = Long.class;
            }
            if (k == null || !(k == Boolean.class || k == Double.class || k == Integer.class
                    || k == Long.class || k == String.class) || (common != null && common != k)) {
                uniform = false;
            } else {
                common = k;
            }
        }
        if (!uniform) {
            return values;
        }
        if (common == Long.class) {
            Long[] out = new Long[n];
            for (int i = 0; i < n; i++) {
                out[i] = ((Number) values[i]).longValue();
            }
            return out;
        }
        Object[] out = (Object[]) java.lang.reflect.Array.newInstance(common, n);
        System.arraycopy(values, 0, out, 0, n);
        return out;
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

    /**
     * CLARIFICATIONS 7.1 and 7.5: nil and false mean uncompressed, true bzip2,
     * "gzip" gzip; anything else is a codec that cannot be decompressed.
     */
    private void visitComp(Value value) {
        this.unknownCodec = null;
        if (value.isNilValue()) {
            this.codec = Codec.NONE;
        } else if (value.isBooleanValue()) {
            this.codec = value.asBooleanValue().getBoolean() ? Codec.BZIP2 : Codec.NONE;
        } else if (value.isStringValue() && "gzip".equals(value.asStringValue().toString())) {
            this.codec = Codec.GZIP;
        } else {
            this.codec = null;
            this.unknownCodec = value.toJson();
        }
    }

    /** Whether the data blocks are compressed, with any codec, known or not. */
    public boolean isCompressed() {
        readHeaderQuietly();
        return codec != Codec.NONE;
    }

    /**
     * How the data blocks are stored, or null if the header's {@code comp}
     * names a codec jrecon cannot decompress (its data cannot be read, its
     * header can).
     */
    public Codec getCodec() {
        readHeaderQuietly();
        return codec;
    }

    /**
     * The codec to decompress data blocks with.
     *
     * @throws ReconException if {@code comp} names a codec jrecon cannot
     * decompress (CLARIFICATIONS 7.4, 7.5)
     */
    protected Codec dataCodec() throws ReconException {
        readHeaderQuietly();
        if (codec == null) {
            throw new ReconException("The data is stored with codec " + unknownCodec
                    + ", which jrecon cannot decompress (comp in the header)");
        }
        return codec;
    }

    /** Whether {@code comp} is a string, which filters (7.7) require. */
    protected boolean isStringComp() {
        return codec == Codec.GZIP || (unknownCodec != null && unknownCodec.startsWith("\""));
    }

    private void readHeaderQuietly() {
        try {
            readHeader();
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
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
