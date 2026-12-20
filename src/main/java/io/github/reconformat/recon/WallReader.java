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

import io.github.reconformat.recon.exceptions.ReconException;
import io.github.reconformat.recon.io.ByteArrayRandomAccessResource;
import io.github.reconformat.recon.io.ChannelRandomAccessResource;
import io.github.reconformat.recon.io.HttpRandomAccessResource;
import io.github.reconformat.recon.io.RandomAccessResource;
import io.github.reconformat.recon.utils.Collections;
import io.github.reconformat.recon.utils.Transforms;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.msgpack.core.MessageFormat;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.ValueType;

/**
 * Reads a wall.
 *
 * <p>
 * The entries are not kept in memory. On the first request for data the
 * reader scans the file once and indexes where each table's and object's
 * entries are. The first request for one of a table's variables then decodes
 * all of that table's columns in one pass, held as {@code double[]} or
 * {@code long[]} where the values allow, else as objects; {@link #release}
 * frees them again. A wall that ends in an incomplete or undecodable entry is
 * read up to the last complete one, with a warning, and
 * {@link #isTruncated()} is true (recon-spec CLARIFICATIONS 9).
 *
 * @author pete
 */
public class WallReader extends ReconReader {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = Logger.getLogger(WallReader.class.getName());
    /** Bytes read at a time when scanning the entries. */
    static final int WINDOW = 1 << 20;

    private final RandomAccessResource resource;
    private long dataStart;
    private boolean truncated;
    private transient Map<String, Entries> index;
    private final transient Map<String, Column[]> columns = new HashMap<>();

    public WallReader(File file) throws IOException {
        this(file.toPath());
    }

    public WallReader(Path path) throws IOException {
        this(new ChannelRandomAccessResource(path));
    }

    /**
     * A wall at a URL ({@code http(s)}: read with Range requests, a window at
     * a time) or a {@code file:} URI.
     */
    public WallReader(URI uri) throws IOException {
        this(HttpRandomAccessResource.isHttp(uri) ? new HttpRandomAccessResource(uri) : new ChannelRandomAccessResource(Path.of(uri)));
    }

    /** Reads the stream to its end, keeps the bytes and closes it. */
    public WallReader(InputStream stream) throws IOException {
        this(new ByteArrayRandomAccessResource(readAll(stream)));
    }

    public WallReader(RandomAccessResource resource) {
        this.resource = resource;
    }

    private static byte[] readAll(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            return in.readAllBytes();
        }
    }

    @Override
    protected final String getFileTypeString() {
        return "recon:wall:v01";
    }

    @Override
    protected final byte[] readFixedHeaderBytes() throws IOException {
        byte[] fixed = new byte[18];
        if (18 != resource.read(0L, fixed)) {
            throw new IOException("Could not read fixed header");
        }
        return fixed;
    }

    @Override
    protected final byte[] readVariableHeaderBytes(int size) throws IOException {
        byte[] variableHeaderBytes = new byte[size];
        if (size != resource.read(18L, variableHeaderBytes)) {
            throw new IOException("Could not read variable header");
        }
        dataStart = 18L + size;
        return variableHeaderBytes;
    }

    @Override
    protected final ReconTable visitTable(String name, MessageUnpacker unpacker) throws IOException {
        Map<String, Object> tableMeta = new HashMap<>();
        Map<String, Map<String, Object>> signalMeta = new HashMap<>();
        List<String> signals = new ArrayList<>();
        List<Alias> aliases = new ArrayList<>();
        int mapLength = readMapHeader(unpacker);
        for (int i = 0; i < mapLength; i++) {
            String entryName = readKey(unpacker);
            if (entryName == null) {
                continue;
            }
            switch (entryName) {
                case "tmeta":
                    tableMeta.putAll(visitMetaMap(unpacker));
                    break;
                case "sigs":
                    signals.addAll(readStringArray(unpacker));
                    break;
                case "als": {
                    int nAliases = readMapHeader(unpacker);
                    for (int j = 0; j < nAliases; j++) {
                        String alias = readKey(unpacker);
                        if (alias == null) {
                            continue;
                        }
                        String of = "";
                        String transform = "";
                        int nData = readMapHeader(unpacker);
                        for (int k = 0; k < nData; k++) {
                            String aliasData = readKey(unpacker);
                            if ("s".equals(aliasData)) {
                                of = readOptionalString(unpacker);
                            } else if ("t".equals(aliasData)) {
                                transform = readOptionalString(unpacker);
                            } else if (aliasData != null) {
                                unpacker.skipValue();
                            }
                        }
                        aliases.add(new Alias(alias, of, transform));
                    }
                    break;
                }
                case "vmeta": {
                    int nSignals = readMapHeader(unpacker);
                    for (int j = 0; j < nSignals; j++) {
                        String signal = readKey(unpacker);
                        if (signal != null) {
                            signalMeta.put(signal, visitMetaMap(unpacker));
                        }
                    }
                    break;
                }
                default:
                    unpacker.skipValue(); // unknown keys are ignored
                    break;
            }
        }
        return new WallTableReader(name, signals.toArray(new String[0]), aliases.toArray(new Alias[0]), tableMeta, signalMeta);
    }

    @Override
    protected final ReconObject visitObject(String name, MessageUnpacker unpacker) throws IOException {
        Map<String, Object> objectMeta = visitMetaMap(unpacker);
        return new WallObjectReader(name, objectMeta);
    }

    /**
     * Reads every entry. A wall still being written, or whose writer was
     * interrupted, can end in an incomplete entry: reading stops after the
     * last complete one, with a warning, and {@link #isTruncated()} is true
     * (CLARIFICATIONS 9). An entry that is complete but not valid msgpack is
     * treated the same way.
     */
    /** Where one table's or object's entries are: the offset and length of each entry's msgpack. */
    private static final class Entries {

        private long[] offsets = new long[16];
        private int[] lengths = new int[16];
        private int count;

        void add(long offset, int length) {
            if (count == offsets.length) {
                offsets = Arrays.copyOf(offsets, count * 2);
                lengths = Arrays.copyOf(lengths, count * 2);
            }
            offsets[count] = offset;
            lengths[count] = length;
            count++;
        }
    }

    /** A buffer over the resource, for reading entries in file order. */
    private final class Window {

        private byte[] buf = new byte[WINDOW];
        private long start;
        private int length;

        /**
         * Makes bytes {@code [position, position + n)} available contiguously
         * in {@link #buf}.
         *
         * @return their offset in buf, or -1 if the file ends first
         */
        int fill(long position, int n) throws IOException {
            if (position >= start && position + n <= start + length) {
                return (int) (position - start);
            }
            if (n > buf.length) {
                buf = new byte[n];
            }
            start = position;
            length = Math.max(0, resource.read(position, buf));
            return length >= n ? 0 : -1;
        }

        /** Bytes the file holds from the window's start (after a failed fill). */
        int available() {
            return length;
        }
    }

    /** Scans the entries once, building the index. */
    private synchronized Map<String, Entries> index() throws IOException {
        if (index == null) {
            readHeader();
            Map<String, Entries> built = new HashMap<>();
            Window window = new Window();
            long position = dataStart;
            int count = 0;
            while (true) {
                int at = window.fill(position, 4);
                if (at < 0) {
                    if (window.available() > 0) {
                        truncated("an incomplete entry length", count);
                    }
                    break;
                }
                long size = Integer.toUnsignedLong(ByteBuffer.wrap(window.buf, at, 4).getInt());
                if (size > Integer.MAX_VALUE - 8) {
                    truncated("an entry length of " + size + " bytes", count);
                    break;
                }
                at = window.fill(position + 4, (int) size);
                if (at < 0) {
                    truncated("an entry of " + size + " bytes with " + window.available() + " left", count);
                    break;
                }
                String key;
                // Check the whole entry decodes, so that no partial row is returned (9.3)
                try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(window.buf, at, (int) size)) {
                    if (unpacker.unpackMapHeader() != 1) {
                        throw new IOException("not a one-key map");
                    }
                    key = unpacker.unpackString();
                    unpacker.skipValue();
                } catch (IOException | RuntimeException ex) { // MessagePackException is a RuntimeException
                    truncated("an entry that is not valid msgpack (" + ex.getMessage() + ")", count);
                    break;
                }
                built.computeIfAbsent(key, k -> new Entries()).add(position + 4, (int) size);
                position += 4 + size;
                count++;
            }
            index = built;
        }
        return index;
    }

    private void truncated(String what, int entries) {
        truncated = true;
        LOG.log(Level.WARNING, "Wall ends in {0} after {1} complete entries: reading stops there", new Object[]{what, entries});
    }

    /**
     * True if the wall ended in an incomplete or undecodable entry, which was
     * ignored (known once data has been read).
     */
    public boolean isTruncated() {
        return truncated;
    }

    /** Decodes all of a table's columns in one pass (once; see {@link #release}). */
    private synchronized Column[] columns(String table, int width) throws IOException {
        Column[] cols = columns.get(table);
        if (cols != null) {
            return cols;
        }
        Entries entries = index().get(table);
        int rows = entries == null ? 0 : entries.count;
        cols = new Column[width];
        for (int i = 0; i < width; i++) {
            cols[i] = new Column(rows);
        }
        Window window = new Window();
        for (int r = 0; r < rows; r++) {
            int at = window.fill(entries.offsets[r], entries.lengths[r]);
            if (at < 0) {
                throw new IOException("The wall changed while being read");
            }
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(window.buf, at, entries.lengths[r])) {
                unpacker.unpackMapHeader();
                unpacker.skipValue();
                int n = nextIs(unpacker, ValueType.ARRAY) ? unpacker.unpackArrayHeader() : 0;
                for (int i = 0; i < n; i++) {
                    if (i < width) {
                        cols[i].add(unpacker, this);
                    } else {
                        unpacker.skipValue();
                    }
                }
                for (int i = n; i < width; i++) {
                    cols[i].addObject(null); // a short row: missing values are nil
                }
            }
        }
        columns.put(table, cols);
        return cols;
    }

    /** Frees the decoded columns of a table; they are decoded again if needed. */
    public synchronized void release(String table) {
        columns.remove(table);
    }

    /** Frees the decoded columns of every table. */
    public synchronized void release() {
        columns.clear();
    }

    @Override
    public void close() throws IOException {
        release();
        resource.close();
    }

    /**
     * One column, stored as doubles or longs while every value is a float or
     * an integer that fits a long, else as objects.
     */
    static final class Column {

        private static final int EMPTY = 0;
        private static final int DOUBLE = 1;
        private static final int LONG = 2;
        private static final int OBJECT = 3;
        private int mode = EMPTY;
        private int size;
        private final int capacity;
        private double[] doubles;
        private long[] longs;
        private Object[] objects;

        Column(int capacity) {
            this.capacity = capacity;
        }

        void add(MessageUnpacker unpacker, ReconReader reader) throws IOException {
            MessageFormat format = unpacker.getNextFormat();
            switch (format.getValueType()) {
                case FLOAT:
                    addDouble(unpacker.unpackDouble());
                    return;
                case INTEGER:
                    if (format != MessageFormat.UINT64) {
                        addLong(unpacker.unpackLong());
                        return;
                    }
                    break;
                default:
                    break;
            }
            addObject(reader.readObject(unpacker));
        }

        private void addDouble(double value) {
            if (mode == EMPTY) {
                mode = DOUBLE;
                doubles = new double[capacity];
            }
            if (mode == DOUBLE) {
                doubles[size++] = value;
            } else {
                addObject(value);
            }
        }

        private void addLong(long value) {
            if (mode == EMPTY) {
                mode = LONG;
                longs = new long[capacity];
            }
            if (mode == LONG) {
                longs[size++] = value;
            } else {
                addObject(box(value));
            }
        }

        void addObject(Object value) {
            if (mode != OBJECT) {
                Object[] boxed = new Object[capacity];
                for (int i = 0; i < size; i++) {
                    boxed[i] = get(i);
                }
                objects = boxed;
                doubles = null;
                longs = null;
                mode = OBJECT;
            }
            objects[size++] = value;
        }

        /** As {@link ReconReader#valueToObject}: Integer where it fits. */
        private static Object box(long value) {
            return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? (Object) (int) value : (Object) value;
        }

        Object get(int i) {
            switch (mode) {
                case DOUBLE:
                    return doubles[i];
                case LONG:
                    return box(longs[i]);
                case OBJECT:
                    return objects[i];
                default:
                    return null;
            }
        }

        Object[] toObjects() {
            if (mode == OBJECT) {
                return Arrays.copyOf(objects, size);
            }
            Object[] out = new Object[size];
            for (int i = 0; i < size; i++) {
                out[i] = get(i);
            }
            return out;
        }

        double[] toDoubles(String name) throws ReconException {
            switch (mode) {
                case DOUBLE:
                    return Arrays.copyOf(doubles, size);
                case LONG: {
                    double[] out = new double[size];
                    for (int i = 0; i < size; i++) {
                        out[i] = longs[i];
                    }
                    return out;
                }
                case OBJECT:
                    return Collections.toDoubles(Arrays.copyOf(objects, size), name);
                default:
                    return new double[size];
            }
        }
    }

    class WallTableReader extends ReconTableReader {

        private final Alias[] aliases;

        WallTableReader(String name, String[] signals, Alias[] aliases, Map<String, Object> meta, Map<String, Map<String, Object>> signalMeta) {
            super(name, signals, meta, signalMeta);
            this.aliases = aliases;
        }

        @Override
        public final Alias[] getAliases() {
            return aliases;
        }

        @Override
        public final String[] getVariables() {
            List<String> vars = new ArrayList<>(Arrays.asList(getSignals()));
            for (Alias alias : aliases) {
                vars.add(alias.getAlias());
            }
            return vars.toArray(new String[0]);
        }

        private Column column(String signal) throws ReconException {
            int index = getSignalIndex(signal);
            if (index < 0) {
                throw new ReconException("No variable " + signal + " in table " + getName());
            }
            try {
                return columns(getName(), getSignals().length)[index];
            } catch (IOException ex) {
                throw new ReconException("Failed to read signal " + signal, ex);
            }
        }

        @Override
        public Object[] getSignal(String signal) throws ReconException {
            return getSignal(signal, Object.class);
        }

        /**
         * A variable's values, transformed if it is an alias (by its own
         * transform), as {@code c}.
         */
        @Override
        public <T> T[] getSignal(String signal, Class<T> c) throws ReconException {
            return Transforms.applyArray(c, column(signal).toObjects(), getSignalTransform(signal));
        }

        @Override
        public double[] getDoubles(String signal) throws ReconException {
            return Transforms.applyDoubles(column(signal).toDoubles(signal), getSignalTransform(signal));
        }

        protected int getSignalIndex(String signal) {
            for (int i = 0; i < getSignals().length; i++) {
                if (signal.equals(getSignals()[i])) {
                    return i;
                }
            }
            for (Alias alias : getAliases()) {
                if (signal.equals(alias.getAlias())) {
                    return getSignalIndex(alias.getOf());
                }
            }
            return -1;
        }

        private String getSignalTransform(String signal) {
            for (Alias alias : getAliases()) {
                if (signal.equals(alias.getAlias())) {
                    return alias.getTransform();
                }
            }
            return "";
        }
    }

    class WallObjectReader extends ReconObjectReader {

        public WallObjectReader(String name, Map<String, Object> meta) {
            super(name, meta);
        }

        /** The fields of every entry for this object, a later value replacing an earlier one. */
        @Override
        public Map<String, Object> getFields() throws ReconException {
            Map<String, Object> out = new LinkedHashMap<>();
            try {
                Entries entries = index().get(getName());
                if (entries == null) {
                    return out;
                }
                for (int r = 0; r < entries.count; r++) {
                    byte[] bytes = new byte[entries.lengths[r]];
                    if (bytes.length != resource.read(entries.offsets[r], bytes)) {
                        throw new ReconException("The wall changed while being read");
                    }
                    try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(bytes)) {
                        unpacker.unpackMapHeader();
                        unpacker.skipValue();
                        out.putAll(visitMetaMap(unpacker));
                    }
                }
                return out;
            } catch (IOException ex) {
                throw new ReconException("Failed to read object fields " + getName(), ex);
            }
        }
    }
}
