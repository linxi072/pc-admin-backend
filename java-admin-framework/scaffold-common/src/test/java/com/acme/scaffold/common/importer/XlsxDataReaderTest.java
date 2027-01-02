package com.acme.scaffold.common.importer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** XLSX 导入 ZIP 炸弹防护与内联富文本拼接回归。 */
class XlsxDataReaderTest {

    private static final String SHEET_HEADER =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>";

    @Test
    void concatenatesMultipleInlineRichTextRuns() {
        String sheet = SHEET_HEADER
                + "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>head</t></is></c></row>"
                + "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is>"
                + "<r><t>foo</t></r><r><t>bar</t></r><r><t>baz</t></r>"
                + "</is></c></row></sheetData></worksheet>";
        byte[] xlsx = zipOf("xl/worksheets/sheet1.xml", sheet.getBytes(StandardCharsets.UTF_8));

        XlsxDataReader.TabularData data = XlsxDataReader.read(xlsx);
        assertEquals("head", data.headers().get(0));
        assertEquals("foobarbaz", data.rows().get(0).get(0));
    }

    @Test
    void rejectsZipBombBeyondUncompressedLimit() {
        // 33 MiB 重复字节压缩后仅 ~33 KiB，旧实现 readAllBytes 会直接分配数十 MiB
        byte[] bomb = new byte[33 * 1024 * 1024];
        java.util.Arrays.fill(bomb, (byte) 'A');
        byte[] xlsx = zipOf("xl/worksheets/sheet1.xml", bomb);
        assertTrue(xlsx.length < 512 * 1024, "压缩输入应远小于解压体积");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> XlsxDataReader.read(xlsx));
        assertTrue(ex.getMessage().contains("安全上限"));
    }

    @Test
    void rejectsOverflowingColumnReferences() {
        assertEquals(0, XlsxDataReader.columnIndex("A1", 0));
        assertEquals(1, XlsxDataReader.columnIndex("B3", 0));
        assertEquals(XlsxDataReader.MAX_COLUMN_INDEX, XlsxDataReader.columnIndex("XFD1", 0));
        assertEquals(3, XlsxDataReader.columnIndex(null, 3));
        assertEquals(XlsxDataReader.MAX_COLUMN_INDEX, XlsxDataReader.columnIndex(null, Integer.MAX_VALUE));

        assertThrows(IllegalArgumentException.class,
                () -> XlsxDataReader.columnIndex("XFE1", 0), "超出 Excel 上限的列号必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> XlsxDataReader.columnIndex("Z".repeat(7), 0), "int 溢出为负的引用必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> XlsxDataReader.columnIndex("Z".repeat(29), 0), "int 溢出为 21 亿的引用必须拒绝");
    }

    @Test
    void rejectsOverflowingCellReferenceInSheetXml() {
        String sheet = SHEET_HEADER
                + "<row r=\"1\"><c r=\"" + "Z".repeat(29) + "\"><v>1</v></c></row></sheetData></worksheet>";
        byte[] xlsx = zipOf("xl/worksheets/sheet1.xml", sheet.getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> XlsxDataReader.read(xlsx));
    }

    private static byte[] zipOf(String name, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            zos.putNextEntry(new ZipEntry(name));
            zos.write(content);
            zos.closeEntry();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }
}
