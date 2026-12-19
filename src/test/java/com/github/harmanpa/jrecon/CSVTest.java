/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package com.github.harmanpa.jrecon;

import com.github.harmanpa.jrecon.csv.Csv;
import com.github.harmanpa.jrecon.io.FileRandomAccessResource;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Converts the tab-separated Dymola export in the test resources to a meld.
 */
public class CSVTest {

    @Test
    public void csv2meld(@TempDir Path dir) throws Exception {
        java.io.File f = dir.resolve("clutches.mld").toFile();
        try (InputStream is = getClass().getClassLoader()
                .getResourceAsStream("Modelica.Mechanics.Rotational.Examples.CoupledClutches.txt")) {
            assertNotNull(is, "test resource missing");
            CSVParser parser = CSVFormat.TDF.builder()
                    .setHeader()
                    .setSkipHeaderRecord(true)
                    .setIgnoreSurroundingSpaces(true)
                    .setIgnoreEmptyLines(true)
                    .get()
                    .parse(new InputStreamReader(is, StandardCharsets.UTF_8));
            MeldWriter meld = new MeldWriter(f);
            Csv.csv2meld(parser, (String h) -> h.substring(0, h.lastIndexOf('[')).trim(),
                    Csv.defaultValueExtractor(), meld);
        }
        MeldReader reader = new MeldReader(new FileRandomAccessResource(f));
        ReconTable table = reader.getTables().get("csv");
        assertNotNull(table);
        String[] variables = table.getVariables();
        assertEquals("time", variables[0]);
        assertEquals("J1.flange_a.phi", variables[1]);
        for (String variable : variables) {
            assertEquals(499, table.getSignal(variable).length, variable);
        }
        assertEquals(0.0, table.getSignal("time", Double.class)[0]);
        reader.close();
    }
}
