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

import org.msgpack.core.MessageFormat;
import com.github.harmanpa.jrecon.io.HttpRandomAccessResource;
import com.github.harmanpa.jrecon.io.ChannelRandomAccessResource;
import java.nio.file.Path;
import java.net.URI;
import org.msgpack.core.MessagePackException;
import com.github.harmanpa.jrecon.utils.Collections;
import com.github.harmanpa.jrecon.exceptions.ReconException;
import com.github.harmanpa.jrecon.io.RandomAccessResource;
import com.github.harmanpa.jrecon.utils.Compression;
import com.github.harmanpa.jrecon.utils.Transforms;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;

/**
 *
 * @author pete
 */
public class MeldReader extends ReconReader {

    private final RandomAccessResource resource;

    public MeldReader(File file) throws IOException {
        this(file.toPath());
    }

    /** Opens a file read-only. */
    public MeldReader(Path path) throws IOException {
        this(new ChannelRandomAccessResource(path));
    }

    /**
     * A meld at a URL ({@code http(s)}: one Range request per column, plus
     * one or two for the header) or a {@code file:} URI.
     */
    public MeldReader(URI uri) throws IOException {
        this(HttpRandomAccessResource.isHttp(uri) ? new HttpRandomAccessResource(uri) : new ChannelRandomAccessResource(Path.of(uri)));
    }
    
    public MeldReader(RandomAccessResource resource) {
        this.resource = resource;
    }

    public RandomAccessResource getResource() {
        return resource;
    }

    @Override
    protected final String getFileTypeString() {
        return "recon:meld:v01";
    }

    @Override
    protected final byte[] readFixedHeaderBytes() throws IOException {
        byte[] fixed = new byte[18];
        if (18 != this.resource.read(0L, fixed)) {
            throw new IOException("Could not read fixed header");
        }
        return fixed;
    }

    @Override
    protected final byte[] readVariableHeaderBytes(int size) throws IOException {
        byte[] variableHeaderBytes = new byte[size];
        if (size != this.resource.read(18L, variableHeaderBytes)) {
            throw new IOException("Could not read variable header");
        }
        return variableHeaderBytes;
    }

    @Override
    protected final ReconTable visitTable(String name, MessageUnpacker unpacker) throws IOException {
        Map<String, Object> tableMeta = new HashMap<>();
        Map<String, Map<String, Object>> signalMeta = new HashMap<>();
        List<String> signals = new ArrayList<>();
        Map<String, OffsetLength> offsets = new HashMap<>();
        Map<String, String> transforms = new HashMap<>();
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
                case "vars":
                    signals.addAll(readStringArray(unpacker));
                    break;
                case "toff": {
                    int nVariables = readMapHeader(unpacker);
                    for (int j = 0; j < nVariables; j++) {
                        String variable = readKey(unpacker);
                        if (variable == null) {
                            continue;
                        }
                        long index = -1;
                        long length = -1;
                        String transform = "";
                        int nData = readMapHeader(unpacker);
                        for (int k = 0; k < nData; k++) {
                            String variableData = readKey(unpacker);
                            if (variableData == null) {
                                continue;
                            }
                            switch (variableData) {
                                case "i":
                                    index = readOffset(unpacker);
                                    break;
                                case "l":
                                    length = readOffset(unpacker);
                                    break;
                                case "t":
                                    transform = readOptionalString(unpacker);
                                    break;
                                default:
                                    unpacker.skipValue();
                                    break;
                            }
                        }
                        offsets.put(variable, new OffsetLength(index, length));
                        transforms.put(variable, transform);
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
        return new MeldTableReader(name, signals.toArray(new String[0]), offsets, transforms, tableMeta, signalMeta);
    }

    @Override
    protected final ReconObject visitObject(String name, MessageUnpacker unpacker) throws IOException {
        Map<String, Object> objectMeta = null;
        long index = -1;
        long length = -1;
        int mapLength = readMapHeader(unpacker);
        for (int i = 0; i < mapLength; i++) {
            String entryName = readKey(unpacker);
            if (entryName == null) {
                continue;
            }
            switch (entryName) {
                case "ometa":
                    objectMeta = visitMetaMap(unpacker);
                    break;
                case "i":
                    index = readOffset(unpacker);
                    break;
                case "l":
                    length = readOffset(unpacker);
                    break;
                default:
                    unpacker.skipValue();
                    break;
            }
        }
        OffsetLength offsetLength = new OffsetLength(index, length);
        return new MeldObjectReader(name, objectMeta == null ? new HashMap<>() : objectMeta, offsetLength);
    }

    /** Reads (and decompresses) the block at an offset. */
    private byte[] readBlock(OffsetLength offsetLength, String what) throws ReconException, IOException {
        if (offsetLength.getOffset() <= 0 || offsetLength.getLength() <= 0) {
            // A placeholder: the data was never written (6.4)
            throw new ReconException("Missing data: the " + what + " was never written");
        }
        if (offsetLength.getLength() > Integer.MAX_VALUE - 8) {
            throw new ReconException("The " + what + " is " + offsetLength.getLength()
                    + " bytes: blocks of 2 GiB or more cannot be read");
        }
        byte[] bytes = new byte[(int) offsetLength.getLength()];
        if (bytes.length != resource.read(offsetLength.getOffset(), bytes)) {
            throw new ReconException("The " + what + " runs past the end of the file");
        }
        return isCompressed() ? Compression.decompress(bytes) : bytes;
    }

    /** A column as doubles, untransformed, decoded without boxing. */
    protected double[] readDoubles(OffsetLength offsetLength, String signal) throws ReconException {
        try {
            byte[] bytes = readBlock(offsetLength, "signal " + signal);
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(bytes)) {
                int n = unpacker.unpackArrayHeader();
                double[] out = new double[n];
                for (int i = 0; i < n; i++) {
                    MessageFormat format = unpacker.getNextFormat();
                    switch (format.getValueType()) {
                        case FLOAT:
                            out[i] = unpacker.unpackDouble();
                            break;
                        case INTEGER:
                            out[i] = format == MessageFormat.UINT64
                                    ? unpacker.unpackBigInteger().doubleValue() : unpacker.unpackLong();
                            break;
                        case NIL:
                            unpacker.unpackNil();
                            out[i] = Double.NaN;
                            break;
                        default:
                            throw new ReconException(signal + " holds a " + format.getValueType().name().toLowerCase()
                                    + " value, which is not a number");
                    }
                }
                return out;
            }
        } catch (IOException | MessagePackException ex) {
            throw new ReconException("Failed to read signal " + signal, ex);
        }
    }

    /** A column's stored values, untransformed. */
    protected Object[] readSignal(OffsetLength offsetLength, String signal) throws ReconException {
        try {
            byte[] bytes = readBlock(offsetLength, "signal " + signal);
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(bytes)) {
                int arrayLength = unpacker.unpackArrayHeader();
                Object[] out = new Object[arrayLength];
                for (int i = 0; i < arrayLength; i++) {
                    out[i] = readObject(unpacker);
                }
                return out;
            }
        } catch (IOException | MessagePackException ex) {
            throw new ReconException("Failed to read signal " + signal, ex);
        }
    }

    protected Map<String, Object> readObject(OffsetLength offsetLength, String name) throws ReconException {
        try {
            byte[] bytes = readBlock(offsetLength, "object " + name);
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(bytes)) {
                return visitMetaMap(unpacker);
            }
        } catch (IOException | MessagePackException ex) {
            throw new ReconException("Failed to read object " + name, ex);
        }
    }

    @Override
    public void close() throws IOException {
        resource.close();
    }

    class MeldTableReader extends ReconTableReader {

        private final Map<String, OffsetLength> offsets;
        private final Map<String, String> transforms;

        MeldTableReader(String name, String[] signals, Map<String, OffsetLength> offsets, Map<String, String> transforms, Map<String, Object> meta, Map<String, Map<String, Object>> signalMeta) {
            super(name, signals, meta, signalMeta);
            this.offsets = offsets;
            this.transforms = transforms;
        }

        @Override
        public Alias[] getAliases() {
            return new Alias[0];
        }

        @Override
        public String[] getVariables() {
            return getSignals();
        }

        @Override
        public Object[] getSignal(String signal) throws ReconException {
            return getSignal(signal, Object.class);
        }

        /**
         * A variable's values, transformed if it is an alias, as {@code c}
         * (numbers are converted where that loses nothing).
         */
        @Override
        public <T> T[] getSignal(String signal, Class<T> c) throws ReconException {
            OffsetLength ol = offsets.get(signal);
            if (ol == null) {
                throw new ReconException("Signal " + signal + " not found");
            }
            return Transforms.applyArray(c, readSignal(ol, signal), transforms.getOrDefault(signal, ""));
        }

        @Override
        public double[] getDoubles(String signal) throws ReconException {
            OffsetLength ol = offsets.get(signal);
            if (ol == null) {
                throw new ReconException("Signal " + signal + " not found");
            }
            return Transforms.applyDoubles(readDoubles(ol, signal), transforms.getOrDefault(signal, ""));
        }
    }

    class MeldObjectReader extends ReconObjectReader {

        private final OffsetLength ol;

        public MeldObjectReader(String name, Map<String, Object> meta, OffsetLength ol) {
            super(name, meta);
            this.ol = ol;
        }

        @Override
        public Map<String, Object> getFields() throws ReconException {
            return readObject(ol, getName());
        }
    }
}
