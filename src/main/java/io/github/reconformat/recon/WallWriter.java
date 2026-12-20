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

import java.util.ArrayList;
import io.github.reconformat.recon.exceptions.ReconException;
import io.github.reconformat.recon.exceptions.TransposedException;
import io.github.reconformat.recon.exceptions.WriteOnlyException;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * This class is responsible for writing wall files.
 *
 * @author pete
 */
public class WallWriter extends ReconWriter {

    /**
     * This is a unique ID that every wall file starts with so it can be
     * identified/verified.
     */
    private static final String WALL_ID = "recon:wall:v01";

    public WallWriter(File file) {
        super(file);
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
        if (!defined) {
            bufferPacker.packMapHeader(2 + nonEmpty(getFileMeta()));
            packOptionalMeta(bufferPacker, "fmeta", getFileMeta());
            // Write table definitions
            bufferPacker.packString("tabs");
            bufferPacker.packMapHeader(getTables().size());
            for (ReconTable table : getTables().values()) {
                List<String> withMeta = variablesWithMeta(table);
                Alias[] aliases = table.getAliases();
                bufferPacker.packString(table.getName());
                bufferPacker.packMapHeader(1 + nonEmpty(table.getTableMeta())
                        + (aliases.length > 0 ? 1 : 0) + (withMeta.isEmpty() ? 0 : 1));
                packOptionalMeta(bufferPacker, "tmeta", table.getTableMeta());
                bufferPacker.packString("sigs");
                bufferPacker.packArrayHeader(table.getSignals().length);
                for (String signal : table.getSignals()) {
                    bufferPacker.packString(signal);
                }
                if (aliases.length > 0) {
                    bufferPacker.packString("als");
                    bufferPacker.packMapHeader(aliases.length);
                    for (Alias alias : aliases) {
                        bufferPacker.packString(alias.getAlias());
                        bufferPacker.packMapHeader(alias.getTransform().isEmpty() ? 1 : 2);
                        bufferPacker.packString("s");
                        bufferPacker.packString(alias.getOf());
                        if (!alias.getTransform().isEmpty()) {
                            bufferPacker.packString("t");
                            bufferPacker.packString(alias.getTransform());
                        }
                    }
                }
                if (!withMeta.isEmpty()) {
                    // Signals and aliases alike
                    bufferPacker.packString("vmeta");
                    bufferPacker.packMapHeader(withMeta.size());
                    for (String v : withMeta) {
                        bufferPacker.packString(v);
                        packMeta(bufferPacker, table.getSignalMeta(v));
                    }
                }
            }
            // Write object definitions (each object maps to its metadata)
            bufferPacker.packString("objs");
            bufferPacker.packMapHeader(getObjects().size());
            for (ReconObject object : getObjects().values()) {
                bufferPacker.packString(object.getName());
                packMeta(bufferPacker, object.getObjectMeta());
            }
            byte[] bytes = bufferPacker.toByteArray();
            int variableHeaderSize = bytes.length;
            // Buffer fixed header
            buffer.append(WALL_ID.getBytes());
            buffer.appendInt(variableHeaderSize);
            // Buffer variable header
            buffer.append(bytes);
            bufferPacker.clear();
            defined = true;
        }
    }

    @Override
    protected ReconTable createTable(String name, Iterable<String> signals) {
        return new WallTableWriter(name, signals);
    }

    @Override
    protected ReconObject createObject(String name) {
        return new WallObjectWriter(name);
    }

    class WallTableWriter extends ReconTableWriter {

        public WallTableWriter(String name, Iterable<String> signals) {
            super(name, signals);
        }

        @Override
        public void addRow(Object... data) throws ReconException {
            checkFinalized();
            if (data.length != getSignals().length) {
                throw new ReconException("Number of data elements must match number of signals");
            }
            try {
                bufferPacker.packMapHeader(1);
                bufferPacker.packString(getName());
                bufferPacker.packValue(objectToValue(data));
                byte[] bytes = bufferPacker.toByteArray();
                buffer.appendInt(bytes.length);
                buffer.append(bytes);
                bufferPacker.clear();
            } catch (IOException ex) {
                throw new ReconException("Error writing new row", ex);
            }
        }

        @Override
        public void setSignal(String signal, Object... data) throws ReconException {
            throw new TransposedException();
        }
    }

    /**
     * This class is used to write object fields back to a wall.
     */
    class WallObjectWriter extends ReconObjectWriter {

        public WallObjectWriter(String name) {
            super(name);
        }

        @Override
        public final void addField(String name, Object value) throws ReconException {
            checkFinalized();
            try {
                bufferPacker.packMapHeader(1);
                bufferPacker.packString(getName());
                bufferPacker.packMapHeader(1);
                bufferPacker.packString(name);
                bufferPacker.packValue(objectToValue(value));
                byte[] bytes = bufferPacker.toByteArray();
                buffer.appendInt(bytes.length);
                buffer.append(bytes);
                bufferPacker.clear();
            } catch (IOException ex) {
                throw new ReconException("Error writing new field", ex);
            }
        }

        @Override
        public final Map<String, Object> getFields() throws ReconException {
            throw new WriteOnlyException();
        }
    }
}
