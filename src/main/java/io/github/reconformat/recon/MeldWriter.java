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

import java.util.List;
import io.github.reconformat.recon.utils.Collections;
import io.github.reconformat.recon.exceptions.FinalizedException;
import io.github.reconformat.recon.exceptions.ReconException;
import io.github.reconformat.recon.exceptions.TransposedException;
import io.github.reconformat.recon.utils.Compression;
import io.github.reconformat.recon.utils.ExpandableByteBuffer;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;

/**
 *
 * @author pete
 */
public class MeldWriter extends ReconWriter {

    private static final String MELD_ID = "recon:meld:v01";
    private boolean definitionsDirty = false;
    private int maximumHeaderSize;
    private RandomAccessFile raf;
    private final Codec codec;
    private boolean shuffle = true;
    private final boolean single;
    private final boolean large;

    /** Offsets and lengths below this fit the 5 bytes reserved for each without {@code large}. */
    static final long SMALL_LIMIT = 1L << 32;

    /** {@code "f": "shuffle"} packs to this many bytes, reserved in each toff entry when it may be written. */
    private static final int FILTER_BYTES = 10;

    /**
     * @param compressed compress every block after the header with gzip
     * ({@link Codec#GZIP}; jrecon 1.x used bzip2, still
     * available as {@link Codec#BZIP2})
     * @param single store floating-point data as float 32 (the header keeps
     * full precision); otherwise float 64
     * @param large reserve 9 bytes per offset in the header, for files of 4 GiB
     * or more; otherwise 5, and a block that would start or be 4 GiB or more is
     * refused before it is written (CLARIFICATIONS 6.1)
     */
    public MeldWriter(File file, boolean compressed, boolean single, boolean large) {
        this(file, compressed ? Codec.GZIP : Codec.NONE, single, large);
    }

    /**
     * @param codec how every block after the header is stored
     * (CLARIFICATIONS 7.1). With {@link Codec#GZIP}, columns of floats are
     * also shuffled (7.7) unless {@link #setShuffle} turns that off.
     * @param single store floating-point data as float 32; otherwise float 64
     * @param large reserve 9 bytes per offset in the header, for files of
     * 4 GiB or more
     */
    public MeldWriter(File file, Codec codec, boolean single, boolean large) {
        super(file);
        this.codec = java.util.Objects.requireNonNull(codec, "codec");
        this.single = single;
        this.large = large;
    }

    public MeldWriter(File file, Codec codec) {
        this(file, codec, false, false);
    }

    public MeldWriter(File file, boolean compressed) {
        this(file, compressed, false, false);
    }

    public MeldWriter(File file) {
        this(file, false);
    }

    @Override
    protected ReconTable createTable(String name, Iterable<String> signals) {
        return new MeldTableWriter(name, signals);
    }

    @Override
    protected ReconObject createObject(String name) {
        return new MeldObjectWriter(name);
    }

    /**
     * This method is called when all tables and objects have been defined. Once
     * called, it is not possible to add new tables or objects. Furthermore, it
     * is not possible to add rows or fields until the wall has been finalized.
     *
     * @throws java.io.IOException
     */
    @Override
    public final void finalizeDefinitions() throws IOException {
        if (defined && !definitionsDirty) {
            return;
        }
        int lengthDifference = 0;
        bufferPacker.packMapHeader(3 + nonEmpty(getFileMeta()));
        packOptionalMeta(bufferPacker, "fmeta", getFileMeta());
        // Absent comp means false, but readers that predate CLARIFICATIONS
        // (pyrecon 0.3) require it.
        bufferPacker.packString("comp");
        switch (codec) {
            case GZIP:
                bufferPacker.packString("gzip");
                break;
            case BZIP2:
                bufferPacker.packBoolean(true);
                break;
            default:
                bufferPacker.packBoolean(false);
                break;
        }
        // Write table definitions
        bufferPacker.packString("tabs");
        Collection<ReconTable> tables = getTables().values();
        bufferPacker.packMapHeader(tables.size());
        for (ReconTable table : tables) {
            MeldTableWriter tableWriter = (MeldTableWriter) table;
            String[] variables = table.getVariables();
            List<String> withMeta = variablesWithMeta(table);
            bufferPacker.packString(table.getName());
            bufferPacker.packMapHeader(2 + nonEmpty(table.getTableMeta()) + (withMeta.isEmpty() ? 0 : 1));
            packOptionalMeta(bufferPacker, "tmeta", table.getTableMeta());
            // Every variable, aliases included
            bufferPacker.packString("vars");
            bufferPacker.packArrayHeader(variables.length);
            for (String variable : variables) {
                bufferPacker.packString(variable);
            }
            bufferPacker.packString("toff");
            bufferPacker.packMapHeader(variables.length);
            for (String variable : variables) {
                // An alias shares its signal's block and adds a transform
                Alias alias = tableWriter.getAlias(variable);
                OffsetLength ol = tableWriter.getSignalOffsetLength(alias == null ? variable : alias.getOf());
                String transform = alias == null ? "" : alias.getTransform();
                // An alias carries its signal's filter, as it shares its block
                boolean shuffled = tableWriter.isShuffled(alias == null ? variable : alias.getOf());
                bufferPacker.packString(variable);
                bufferPacker.packMapHeader(2 + (transform.isEmpty() ? 0 : 1) + (shuffled ? 1 : 0));
                bufferPacker.packString("i");
                lengthDifference += writeOffset(bufferPacker, ol, ol.getOffset());
                bufferPacker.packString("l");
                lengthDifference += writeOffset(bufferPacker, ol, ol.getLength());
                if (!transform.isEmpty()) {
                    bufferPacker.packString("t");
                    bufferPacker.packString(transform);
                }
                if (shuffled) {
                    bufferPacker.packString("f");
                    bufferPacker.packString("shuffle");
                } else if (mayShuffle()) {
                    // Reserved for a column not yet written
                    lengthDifference += FILTER_BYTES;
                }
            }
            if (!withMeta.isEmpty()) {
                bufferPacker.packString("vmeta");
                bufferPacker.packMapHeader(withMeta.size());
                for (String v : withMeta) {
                    bufferPacker.packString(v);
                    packMeta(bufferPacker, table.getSignalMeta(v));
                }
            }
        }
        // Write object definitions
        bufferPacker.packString("objs");
        Collection<ReconObject> objects = getObjects().values();
        bufferPacker.packMapHeader(objects.size());
        for (ReconObject object : objects) {
            OffsetLength ol = ((MeldObjectWriter) object).getOffsetLength();
            bufferPacker.packString(object.getName());
            bufferPacker.packMapHeader(2 + nonEmpty(object.getObjectMeta()));
            packOptionalMeta(bufferPacker, "ometa", object.getObjectMeta());
            bufferPacker.packString("i");
            lengthDifference += writeOffset(bufferPacker, ol, ol.getOffset());
            bufferPacker.packString("l");
            lengthDifference += writeOffset(bufferPacker, ol, ol.getLength());
        }
        int variableHeaderSize = bufferPacker.toByteArray().length;
        if (defined) {
            if (maximumHeaderSize != MELD_ID.getBytes().length + 4 + variableHeaderSize + lengthDifference) {
                throw new IOException("Incorrectly sized header");
            }
            RandomAccessFile randomAccessFile = getRandomAccessFile();
            long pointer = randomAccessFile.getFilePointer();
            ByteBuffer bb = ByteBuffer.allocate(maximumHeaderSize);
            bb.put(MELD_ID.getBytes());
            bb.putInt(variableHeaderSize);
            bb.put(bufferPacker.toByteArray());
            for (int i = 0; i < lengthDifference; i++) {
                bb.put((byte) 0x00);
            }
            if (pointer >= maximumHeaderSize) {
                randomAccessFile.seek(0L);
                randomAccessFile.write(bb.array(), 0, maximumHeaderSize);
                randomAccessFile.seek(pointer);
            } else {
                buffer.put(0, bb.array(), 0, maximumHeaderSize);
            }
        } else {
            maximumHeaderSize = MELD_ID.getBytes().length + 4 + variableHeaderSize + lengthDifference;
            // Buffer fixed header
            buffer.put(MELD_ID.getBytes());
            buffer.putInteger(variableHeaderSize);
            // Buffer variable header
            buffer.put(bufferPacker.toByteArray());
            pad(buffer, lengthDifference);
            defined = true;
        }
        bufferPacker.clear();
    }

    private void setDefinitionsDirty() {
        definitionsDirty = true;
    }

    /** Whether blocks are compressed, with either codec. */
    public boolean isCompressed() {
        return codec != Codec.NONE;
    }

    public Codec getCodec() {
        return codec;
    }

    /** Whether columns of floats are shuffled (CLARIFICATIONS 7.7); only ever with gzip. */
    public boolean isShuffle() {
        return mayShuffle();
    }

    /**
     * Whether to shuffle columns whose values are all floats before
     * compressing them (CLARIFICATIONS 7.7): on by default, and only applied
     * with {@link Codec#GZIP} (bzip2 files are for readers that predate
     * filters). Set it before {@link #finalizeDefinitions()}.
     *
     * @return this writer
     * @throws IllegalStateException after {@link #finalizeDefinitions()}
     */
    public MeldWriter setShuffle(boolean shuffle) {
        if (defined) {
            throw new IllegalStateException("Set shuffle before finalizeDefinitions()");
        }
        this.shuffle = shuffle;
        return this;
    }

    private boolean mayShuffle() {
        return shuffle && codec == Codec.GZIP;
    }

    public boolean isSinglePrecision() {
        return single;
    }

    public boolean isLarge() {
        return large;
    }

    private void pad(ExpandableByteBuffer buffer, int n) {
        for (int i = 0; i < n; i++) {
            buffer.put((byte) 0x00);
        }
    }

    private RandomAccessFile getRandomAccessFile() throws IOException {
        if (raf == null) {
            raf = new RandomAccessFile(file, "rw");
        }
        return raf;
    }

    @Override
    public void flush() throws IOException {
        // An object's fields are all known at finalizeDefinitions: write each
        // object once, at the first flush after it
        if (defined) {
            for (ReconObject object : getObjects().values()) {
                MeldObjectWriter objectWriter = (MeldObjectWriter) object;
                if (!objectWriter.isWritten()) {
                    try {
                        objectWriter.writeData();
                    } catch (ReconException ex) {
                        throw new IOException(ex);
                    }
                }
            }
        }
        if (definitionsDirty) {
            finalizeDefinitions();
        }
        buffer.writeToRandomAccessFile(getRandomAccessFile());
    }

    @Override
    public void close() throws IOException {
        super.close();
        raf.close();
        raf = null;
    }

    /**
     * Placeholders for an offset or length not yet known. A 4-character
     * string packs to 5 bytes, the size of any integer below 2^32; an
     * 8-character one to 9, the size of any uint64. Either reads as missing
     * data rather than as an offset (CLARIFICATIONS 6.1, 6.4).
     */
    private static final String PLACEHOLDER = "\0\0\0\0";
    private static final String LARGE_PLACEHOLDER = "\0\0\0\0\0\0\0\0";

    /**
     * Packs an offset or length (the placeholder while the block is unwritten)
     * and returns how many of its reserved bytes it left unused.
     */
    private int writeOffset(MessageBufferPacker packer, OffsetLength ol, long value) throws IOException {
        long start = packer.getTotalWrittenBytes();
        if (ol.getOffset() == 0 && ol.getLength() == 0) {
            packer.packString(large ? LARGE_PLACEHOLDER : PLACEHOLDER);
        } else {
            packer.packLong(value);
        }
        return (large ? 9 : 5) - (int) (packer.getTotalWrittenBytes() - start);
    }

    private long offset() throws IOException {
        long offset = buffer.position();
        if (raf != null) {
            offset += raf.getFilePointer();
        }
        return offset;
    }

    /** Refuses a block whose offset or length wouldn't fit the header's reserved bytes. */
    private void checkSize(long offset, long length, String what) throws ReconException {
        if (!large && (offset >= SMALL_LIMIT || length >= SMALL_LIMIT)) {
            throw new ReconException("Writing " + what + " at " + offset + " (" + length
                    + " bytes) needs a meld of 4 GiB or more: create the MeldWriter with large = true");
        }
    }

    /** Packs a column, as float 32 if {@code single}. */
    private byte[] packColumn(Object[] data) throws IOException {
        MessageBufferPacker packer = MessagePack.newDefaultBufferPacker();
        packer.packArrayHeader(data.length);
        for (Object value : data) {
            if (value instanceof Double || value instanceof Float) {
                if (single) {
                    packer.packFloat(((Number) value).floatValue());
                } else {
                    packer.packDouble(((Number) value).doubleValue());
                }
            } else {
                packer.packValue(objectToValue(value));
            }
        }
        return packer.toByteArray();
    }

    class MeldTableWriter extends ReconTableWriter {

        private final Map<String, OffsetLength> offsetLengths;
        private final java.util.Set<String> shuffled = new java.util.HashSet<>();

        public MeldTableWriter(String name, Iterable<String> signals) {
            super(name, signals);
            this.offsetLengths = new HashMap<>();
        }

        @Override
        public final void addRow(Object... data) throws ReconException {
            throw new TransposedException();
        }

        @Override
        public void setSignal(String signal, Object... data) throws ReconException {
            checkWritable(signal);
            try {
                writeColumn(signal, packColumn(data), allFloats(data));
            } catch (IOException ex) {
                throw new ReconException("Could not write signal " + signal + " of table " + getName(), ex);
            }
        }

        /** Writes a column of doubles without boxing them. */
        @Override
        public void setDoubles(String signal, double[] values) throws ReconException {
            checkWritable(signal);
            try {
                MessageBufferPacker packer = MessagePack.newDefaultBufferPacker();
                packer.packArrayHeader(values.length);
                for (double v : values) {
                    if (single) {
                        packer.packFloat((float) v);
                    } else {
                        packer.packDouble(v);
                    }
                }
                writeColumn(signal, packer.toByteArray(), true);
            } catch (IOException ex) {
                throw new ReconException("Could not write signal " + signal + " of table " + getName(), ex);
            }
        }

        private void checkWritable(String signal) throws ReconException {
            checkFinalized();
            if (getAlias(signal) != null) {
                throw new ReconException(signal + " is an alias: write its signal, " + getAlias(signal).getOf());
            }
            checkSignalExistence(signal, true);
            if (offsetLengths.containsKey(signal)) {
                throw new FinalizedException("Signal " + signal + " already written");
            }
        }

        /** Whether every value packs as a float (Double or Float, never null). */
        private boolean allFloats(Object[] data) {
            for (Object value : data) {
                if (!(value instanceof Double || value instanceof Float)) {
                    return false;
                }
            }
            return true;
        }

        boolean isShuffled(String signal) {
            return shuffled.contains(signal);
        }

        /** Writes a packed column; {@code floats} if it holds only floats of one width. */
        private void writeColumn(String signal, byte[] packed, boolean floats) throws ReconException {
            try {
                long offset = offset();
                byte[] bytes = packed;
                boolean filtered = false;
                if (floats && mayShuffle()) {
                    byte[] planes = Compression.shuffle(bytes);
                    if (planes != null) {
                        bytes = planes;
                        filtered = true;
                    }
                }
                bytes = Compression.compress(bytes, codec);
                checkSize(offset, bytes.length, "signal " + signal);
                if (filtered) {
                    shuffled.add(signal);
                }
                offsetLengths.put(signal, new OffsetLength(offset, bytes.length));
                buffer.put(bytes);
                setDefinitionsDirty();
            } catch (IOException ex) {
                throw new ReconException("Could not write signal " + signal + " of table " + getName(), ex);
            }
        }

        protected OffsetLength getSignalOffsetLength(String signal) {
            if (offsetLengths.containsKey(signal)) {
                return offsetLengths.get(signal);
            }
            return new OffsetLength(0, 0);
        }

    }

    class MeldObjectWriter extends ReconObjectWriter {

        private final Map<String, Object> fieldData;
        private OffsetLength ol;

        public MeldObjectWriter(String name) {
            super(name);
            this.fieldData = new HashMap<>();
        }

        @Override
        public void addField(String name, Object value) throws ReconException {
            checkNotFinalized();
            fieldData.put(name, value);
        }

        @Override
        public Map<String, Object> getFields() throws ReconException {
            return Collections.copyOf(fieldData);
        }

        protected void writeData() throws ReconException {
            checkFinalized();
            if (isWritten()) {
                throw new FinalizedException("Object " + getName() + " already written");
            }
            try {
                long offset = offset();
                MessageBufferPacker packer = MessagePack.newDefaultBufferPacker();
                packer.packMapHeader(fieldData.size());
                for (Map.Entry<String, Object> entry : fieldData.entrySet()) {
                    packer.packString(entry.getKey());
                    packer.packValue(objectToValue(entry.getValue()));
                }
                byte[] bytes = Compression.compress(packer.toByteArray(), codec);
                checkSize(offset, bytes.length, "object " + getName());
                ol = new OffsetLength(offset, bytes.length);
                buffer.put(bytes);
                setDefinitionsDirty();
            } catch (IOException ex) {
                throw new ReconException("Could not write object " + getName(), ex);
            }
        }

        protected boolean isWritten() {
            return ol != null;
        }

        protected OffsetLength getOffsetLength() {
            if (ol == null) {
                return new OffsetLength(0, 0);
            }
            return ol;
        }
    }
}
