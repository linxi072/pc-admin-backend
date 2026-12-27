package com.acme.scaffold.common.export;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** XLSX 写出器 XML 合法性回归。 */
class XlsxDataExporterTest {

    @Test
    void sheetXmlKeepsEmojiAndReplacesIllegalXmlCharacters() throws IOException {
        String text = "emoji 😀 & <ok>\u0001";
        XlsxSheet sheet = new XlsxSheet("测试", List.of("内容"), List.of(List.of(text)));
        String sheetXml = zipEntry(XlsxDataExporter.exportWorkbook(List.of(sheet)), "xl/worksheets/sheet1.xml");

        assertTrue(sheetXml.contains("emoji 😀 &amp; &lt;ok&gt;"));
        assertFalse(sheetXml.contains("\u0001"));
        assertTrue(sheetXml.contains("\uFFFD"));
    }

    private static String zipEntry(byte[] xlsx, String name) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (name.equals(entry.getName())) {
                    String value = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                    assertNotNull(value);
                    return value;
                }
            }
        }
        throw new AssertionError("缺少 ZIP 条目: " + name);
    }
}
