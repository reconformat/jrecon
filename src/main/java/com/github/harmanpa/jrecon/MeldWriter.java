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
import com.github.harmanpa.jrecon.utils.Collections;
import com.github.harmanpa.jrecon.exceptions.FinalizedException;
import com.github.harmanpa.jrecon.exceptions.ReconException;
import com.github.harmanpa.jrecon.exceptions.TransposedException;
import com.github.harmanpa.jrecon.utils.Compression;
import com.github.harmanpa.jrecon.utils.ExpandableByteBuffer;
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
    private final boolean comp;

    public MeldWriter(File file, boolean compressed) {
        super(file);
        this.comp = compressed;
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
        bufferPacker.packBoolean(comp);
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
                bufferPacker.packString(variable);
                bufferPacker.packMapHeader(transform.isEmpty() ? 2 : 3);
                bufferPacker.packString("i");
                lengthDifference += writeOffset(bufferPacker, ol, ol.getOffset());
                bufferPacker.packString("l");
                lengthDifference += writeOffset(bufferPacker, ol, ol.getLength());
                if (!transform.isEmpty()) {
                    bufferPacker.packString("t");
                    bufferPacker.packString(transform);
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

    public boolean isCompressed() {
        return comp;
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
        for (ReconObject object : getObjects().values()) {
            MeldObjectWriter objectWriter = (MeldObjectWriter) object;
            if (objectWriter.getOffsetLength().getOffset() != 0 && objectWriter.getOffsetLength().getLength() != 0) {
                try {
                    objectWriter.writeData();
                } catch (ReconException ex) {
                    throw new IOException(ex);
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
     * Placeholder for an offset or length not yet known: a 4-character
     * string packs to 5 bytes, the size of any integer below 2^32, and reads
     * as missing data rather than as an offset (CLARIFICATIONS 6.1, 6.4).
     */
    private static final String PLACEHOLDER = "\0\0\0\0";

    /**
     * Packs an offset or length (the placeholder while the block is unwritten)
     * and returns how many of its 5 reserved bytes it left unused.
     */
    private int writeOffset(MessageBufferPacker packer, OffsetLength ol, int value) throws IOException {
        long start = packer.getTotalWrittenBytes();
        if (ol.getOffset() == 0 && ol.getLength() == 0) {
            packer.packString(PLACEHOLDER);
        } else {
            packer.packInt(value);
        }
        return 5 - (int) (packer.getTotalWrittenBytes() - start);
    }

    private int offset() throws IOException {
        int offset = buffer.position();
        if (raf != null) {
            offset += (int) raf.getFilePointer();
        }
        return offset;
    }

    class MeldTableWriter extends ReconTableWriter {

        private final Map<String, OffsetLength> offsetLengths;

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
            checkFinalized();
            if (getAlias(signal) != null) {
                throw new ReconException(signal + " is an alias: write its signal, " + getAlias(signal).getOf());
            }
            checkSignalExistence(signal, true);
            if (offsetLengths.containsKey(signal) && offsetLengths.get(signal).getLength() == 0 && offsetLengths.get(signal).getOffset() == 0) {
                throw new FinalizedException("Signal already written");
            }
            try {
                int offset = offset();
                MessageBufferPacker packer = MessagePack.newDefaultBufferPacker();
                packer.packValue(objectToValue(data));
                byte[] bytes = packer.toByteArray();
                if (isCompressed()) {
                    bytes = Compression.compress(bytes);
                }
                offsetLengths.put(signal, new OffsetLength(offset, bytes.length));
                buffer.put(bytes);
                setDefinitionsDirty();
            } catch (IOException ex) {
                throw new ReconException("Could not write signal " + getName(), ex);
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
            if (ol != null && ol.getLength() == 0 && ol.getOffset() == 0) {
                throw new FinalizedException("Object already written");
            }
            try {
                int offset = offset();
                MessageBufferPacker packer = MessagePack.newDefaultBufferPacker();
                packer.packMapHeader(fieldData.size());
                for (Map.Entry<String, Object> entry : fieldData.entrySet()) {
                    packer.packString(entry.getKey());
                    packer.packValue(objectToValue(entry.getValue()));
                }
                byte[] bytes = packer.toByteArray();
                if (isCompressed()) {
                    bytes = Compression.compress(bytes);
                }
                ol = new OffsetLength(offset, bytes.length);
                buffer.put(bytes);
                setDefinitionsDirty();
            } catch (IOException ex) {
                throw new ReconException("Could not write object " + getName(), ex);
            }
        }

        protected OffsetLength getOffsetLength() {
            if (ol == null) {
                return new OffsetLength(0, 0);
            }
            return ol;
        }
    }
}
