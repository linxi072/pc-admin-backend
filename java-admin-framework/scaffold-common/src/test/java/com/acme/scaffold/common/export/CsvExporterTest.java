package com.acme.scaffold.common.export;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** CsvExporter 公式注入防护（CWE-1236）与 RFC4180 转义回归。 */
class CsvExporterTest {

    @Test
    void neutralizesFormulaPrefixesAndKeepsPlainNumbers() throws Exception {
        String csv = render(List.of(List.of(
                "=cmd|'/C calc'!A1", "+SUM(1,2)", "-@evil", "@HYPERLINK",
                " \t=1+1", "-5", "+3.14", "-.", "+.", "normal")));
        assertTrue(csv.startsWith("\uFEFF"), "应带 UTF-8 BOM");
        assertTrue(csv.contains("'=cmd|'/C calc'!A1"));
        assertTrue(csv.contains("'+SUM(1,2)"));
        assertTrue(csv.contains("'-@evil"));
        assertTrue(csv.contains("'@HYPERLINK"));
        assertTrue(csv.contains("' \t=1+1"), "前导空白后的公式前缀也应中和");
        assertTrue(csv.contains("' \t=1+1,-5,+3.14,'-.,'+.,normal\r\n"),
                "合法数值保持原样，无数字的 -./+. 必须中和");
    }

    @Test
    void quotesFieldsWithCommaQuoteAndNewline() throws Exception {
        String csv = render(List.of(List.of("a,b", "c\"d", "e\nf")));
        assertTrue(csv.contains("\"a,b\",\"c\"\"d\",\"e\nf\""));
    }

    private static String render(List<List<String>> rows) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CsvExporter.write(out,
                List.of("h1", "h2", "h3", "h4", "h5", "h6", "h7", "h8", "h9", "h10"), rows);
        return out.toString(StandardCharsets.UTF_8);
    }
}
