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
package io.github.reconformat.recon.csv;

import io.github.reconformat.recon.MeldWriter;
import io.github.reconformat.recon.ReconTable;
import io.github.reconformat.recon.WallWriter;
import io.github.reconformat.recon.exceptions.ReconException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * CSV to wall and meld conversion. Needs Apache Commons CSV, an optional
 * dependency of jrecon: add {@code org.apache.commons:commons-csv} to use
 * this class. The rest of jrecon does not need it.
 *
 * <p>The first CSV record names the columns (parse with a header, e.g.
 * {@code CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true)}).
 * Each becomes a signal of a table named {@code csv}.
 */
public final class Csv {

    private Csv() {
    }

    public static void csv2wall(CSVParser reader, Function<String, String> headerExtractor,
            Function<String, Object> valueExtractor, WallWriter writer) throws ReconException, IOException {
        List<String> headers = reader.getHeaderNames();
        ReconTable table = writer.addTable("csv", headers.stream().map(headerExtractor).toArray(String[]::new));
        writer.finalizeDefinitions();
        writer.flush();
        for (CSVRecord row : reader) {
            table.addRow(row.stream().map(valueExtractor).toArray());
            writer.flush();
        }
        writer.close();
    }

    public static void csv2meld(CSVParser reader, Function<String, String> headerExtractor,
            Function<String, Object> valueExtractor, MeldWriter writer) throws IOException, ReconException {
        List<String> headers = reader.getHeaderNames();
        ReconTable table = writer.addTable("csv", headers.stream().map(headerExtractor).toArray(String[]::new));
        writer.finalizeDefinitions();
        writer.flush();
        List<CSVRecord> rows = reader.getRecords();
        for (String column : headers) {
            List<Object> values = new ArrayList<>(rows.size());
            for (CSVRecord row : rows) {
                values.add(valueExtractor.apply(row.get(column)));
            }
            table.setSignal(headerExtractor.apply(column), values.toArray());
            writer.flush();
        }
        writer.close();
    }

    /** Column headings unchanged. */
    public static Function<String, String> defaultHeaderExtractor() {
        return Function.identity();
    }

    /** Every cell parsed as a double. */
    public static Function<String, Object> defaultValueExtractor() {
        return Double::valueOf;
    }
}
