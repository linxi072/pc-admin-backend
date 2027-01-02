package com.acme.scaffold.common.importer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * 零依赖 XLSX 读取器，与 {@code common.export.XlsxDataExporter} 严格对称。
 *
 * <p>XLSX 本质是 OOXML 规范定义的 ZIP 包（内含若干 XML）。本类仅用 JDK 内置
 * {@link ZipInputStream} + StAX（{@code javax.xml.stream}）解析，无需引入 POI，
 * 适合离线构建环境；与写出器构成「导出→编辑→导入」闭环。</p>
 *
 * <p>解析范围（覆盖后台导入场景）：
 * <ul>
 *   <li>取<b>第一个工作表</b>（优先 {@code xl/worksheets/sheet1.xml}，否则按名称序取首个 worksheet）；</li>
 *   <li>支持共享字符串表（{@code xl/sharedStrings.xml}，{@code t="s"}）与内联字符串
 *       （{@code t="inlineStr"}，即本框架 {@code XlsxDataExporter} 的写出形式）；
 *       其余类型（数值 / 布尔 / 公式结果）统一取其缓存值文本；</li>
 *   <li>依据单元格 {@code r} 属性（如 {@code B3}）定位列号，因此<b>空单元格不会导致列错位</b>
 *       ——这是比「按出现顺序排列」更可靠的做法（Excel 会跳过空单元格不写 {@code <c>}）；</li>
 *   <li>安全加固：禁用 DTD 与外部实体，防 XXE；解析失败统一抛
 *       {@link IllegalArgumentException}，由上层转为 400 业务错误。</li>
 * </ul>
 *
 * <p>实现上一次性读入 ZIP 各条目到内存（上限由上传文件大小约束），换取「与条目顺序无关」的稳健解析
 * ——若改为单遍流式读取，一旦 {@code sharedStrings.xml} 排在工作表之后，字符串索引将无法解析。</p>
 *
 * <p>本类是纯函数工具，不依赖 Spring 容器，便于离线单测。</p>
 */
public final class XlsxDataReader {

    private static final String SHEET1 = "xl/worksheets/sheet1.xml";
    private static final String SHEET_PREFIX = "xl/worksheets/";
    private static final String SHARED_STRINGS = "xl/sharedStrings.xml";

    /** ZIP 炸弹防护上限：压缩输入 ≤16 MiB，单条目解压 ≤32 MiB，累计解压 ≤64 MiB，条目数 ≤2000。 */
    private static final int MAX_COMPRESSED_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ENTRY_UNCOMPRESSED_BYTES = 32 * 1024 * 1024;
    private static final int MAX_TOTAL_UNCOMPRESSED_BYTES = 64 * 1024 * 1024;
    private static final int MAX_ZIP_ENTRIES = 2000;
    private static final int COPY_BUFFER_BYTES = 8192;

    /** Excel 单表最大列数（XFD = 16384 列，0 基最大列号 16383），防止恶意 r 属性导致 int 溢出与 OOM。 */
    public static final int MAX_COLUMN_INDEX = 16383;

    private XlsxDataReader() {
    }

    /**
     * 解析 XLSX 字节为首行表头 + 其余数据行。
     *
     * @param bytes {@code .xlsx} 文件字节
     * @return 表格化数据；输入为 {@code null} / 空时返回空表
     * @throws IllegalArgumentException 非合法 ZIP / XML 结构（非 OOXML 文件）
     */
    public static TabularData read(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return new TabularData(List.of(), List.of());
        }
        Map<String, byte[]> parts = unzip(bytes);
        String sheetName = firstSheetName(parts);
        if (sheetName == null) {
            throw new IllegalArgumentException("不是有效的 XLSX 文件：未找到工作表");
        }
        List<String> shared = parseSharedStrings(parts.get(SHARED_STRINGS));
        return toTabular(parseSheet(parts.get(sheetName), shared));
    }

    /**
     * 解析 XLSX 字节为多段结构（每张工作表一个 {@link Segment}），保留工作表名与顺序。
     *
     * <p>解析 {@code xl/workbook.xml} 的有序（工作表名 / r:id）序列，再经
     * {@code xl/_rels/workbook.xml.rels} 将 r:id 映射到工作表部件；因此工作表顺序严格遵循
     * 用户在 Excel 中看到的标签顺序，而非部件文件名序。空文件返回空列表。</p>
     *
     * @param bytes XLSX 文件字节
     * @return 按工作簿顺序的段列表
     * @throws IllegalArgumentException 非合法 ZIP / XML 结构（非 OOXML 文件）
     */
    public static List<Segment> readWorkbook(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return List.of();
        }
        Map<String, byte[]> parts = unzip(bytes);
        List<String[]> sheets = parseWorkbookSheets(parts.get("xl/workbook.xml"));
        Map<String, String> rels = parseWorkbookRels(parts.get("xl/_rels/workbook.xml.rels"));
        List<Segment> result = new ArrayList<>();
        if (sheets != null) {
            List<String> shared = parseSharedStrings(parts.get(SHARED_STRINGS));
            for (String[] s : sheets) {
                String target = rels.get(s[1]);
                if (target == null) {
                    continue;
                }
                String partName = target.startsWith("/") ? target.substring(1) : "xl/" + target;
                byte[] xml = parts.get(partName);
                if (xml == null) {
                    continue;
                }
                result.add(new Segment(s[0], toTabular(parseSheet(xml, shared))));
            }
            return List.copyOf(result);
        }
        // 回退：无 workbook.xml / rels 时（如手工构造的最简文件），按文件名顺序取工作表并命名为 SheetN
        String fallback = firstSheetName(parts);
        if (fallback == null) {
            throw new IllegalArgumentException("不是有效的 XLSX 文件：未找到工作表");
        }
        List<String> wsParts = parts.keySet().stream()
                .filter(n -> n.startsWith(SHEET_PREFIX) && n.endsWith(".xml") && !n.contains("_rels"))
                .sorted()
                .toList();
        for (int i = 0; i < wsParts.size(); i++) {
            result.add(new Segment("Sheet" + (i + 1),
                    toTabular(parseSheet(parts.get(wsParts.get(i)),
                            parseSharedStrings(parts.get(SHARED_STRINGS))))));
        }
        return List.copyOf(result);
    }

    /** 由「首行表头 + 其余行」的原始网格构建 {@link TabularData}（补齐至统一列宽）。 */
    private static TabularData toTabular(List<List<String>> rows) {
        if (rows.isEmpty()) {
            return new TabularData(List.of(), List.of());
        }
        int width = rows.stream().mapToInt(List::size).max().orElse(0);
        List<List<String>> padded = new ArrayList<>(rows.size());
        for (List<String> r : rows) {
            List<String> fixed = new ArrayList<>(width);
            for (int c = 0; c < width; c++) {
                fixed.add(c < r.size() ? r.get(c) : "");
            }
            padded.add(fixed);
        }
        return new TabularData(padded.get(0), padded.subList(1, padded.size()));
    }

    /** 解包全部非目录条目（名称 → 内容），对压缩比与累计解压体积设上限防 ZIP 炸弹。 */
    private static Map<String, byte[]> unzip(byte[] bytes) {
        if (bytes.length > MAX_COMPRESSED_BYTES) {
            throw new IllegalArgumentException("XLSX 文件超过大小上限（≤ 16 MiB）");
        }
        Map<String, byte[]> parts = new LinkedHashMap<>();
        int total = 0;
        int entries = 0;
        byte[] buf = new byte[COPY_BUFFER_BYTES];
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) {
                    continue;
                }
                if (++entries > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("XLSX 条目数超过安全上限（≤ " + MAX_ZIP_ENTRIES + "）");
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int entryBytes = 0;
                int read;
                while ((read = zis.read(buf)) != -1) {
                    entryBytes += read;
                    total += read;
                    if (entryBytes > MAX_ENTRY_UNCOMPRESSED_BYTES || total > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                        throw new IllegalArgumentException("XLSX 解压内容超过安全上限，请拆分文件后重试");
                    }
                    out.write(buf, 0, read);
                }
                parts.put(e.getName(), out.toByteArray());
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("不是有效的 XLSX 文件：ZIP 结构损坏", e);
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("不是有效的 XLSX 文件：内容为空");
        }
        return parts;
    }

    /** 解析 workbook.xml：按顺序返回 (工作表名, r:id) 对；无工作表或结构非法返回 {@code null}。 */
    private static List<String[]> parseWorkbookSheets(byte[] xml) {
        if (xml == null) {
            return null;
        }
        List<String[]> out = new ArrayList<>();
        XMLStreamReader r = newReader(xml);
        try {
            while (r.hasNext()) {
                int event = r.next();
                if (event == XMLStreamConstants.START_ELEMENT && "sheet".equals(r.getLocalName())) {
                    String name = attr(r, "name");
                    String rId = attrLocal(r, "id"); // r:id 的本地名是 id
                    if (name != null && rId != null) {
                        out.add(new String[]{name, rId});
                    }
                }
            }
        } catch (XMLStreamException e) {
            throw new IllegalArgumentException("XLSX 工作簿结构解析失败", e);
        } finally {
            close(r);
        }
        return out.isEmpty() ? null : out;
    }

    /** 解析 workbook.xml.rels：r:id → Target（相对于 xl/ 的相对路径或包内绝对路径）。 */
    private static Map<String, String> parseWorkbookRels(byte[] xml) {
        Map<String, String> out = new LinkedHashMap<>();
        if (xml == null) {
            return out;
        }
        XMLStreamReader r = newReader(xml);
        try {
            while (r.hasNext()) {
                int event = r.next();
                if (event == XMLStreamConstants.START_ELEMENT && "Relationship".equals(r.getLocalName())) {
                    String id = attr(r, "Id");
                    String target = attr(r, "Target");
                    if (id != null && target != null) {
                        out.put(id, target);
                    }
                }
            }
        } catch (XMLStreamException e) {
            throw new IllegalArgumentException("XLSX 关系表解析失败", e);
        } finally {
            close(r);
        }
        return out;
    }

    /** 取第一个工作表条目名；无工作表返回 {@code null}。 */
    private static String firstSheetName(Map<String, byte[]> parts) {
        if (parts.containsKey(SHEET1)) {
            return SHEET1;
        }
        return parts.keySet().stream()
                .filter(n -> n.startsWith(SHEET_PREFIX) && n.endsWith(".xml") && !n.contains("_rels"))
                .sorted()
                .findFirst()
                .orElse(null);
    }

    /**
     * 解析共享字符串表：每个 {@code <si>} 为一个条目，其内全部 {@code <t>} 文本按序拼接
     * （富文本会拆成多个 {@code <t>}，如 {@code <si><r><t>a</t></r><r><t>b</t></r></si>} → {@code ab}）。
     */
    private static List<String> parseSharedStrings(byte[] xml) {
        List<String> out = new ArrayList<>();
        if (xml == null) {
            return out;
        }
        XMLStreamReader r = newReader(xml);
        try {
            StringBuilder current = null;
            while (r.hasNext()) {
                int event = r.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    String name = r.getLocalName();
                    if ("si".equals(name)) {
                        current = new StringBuilder();
                    } else if ("t".equals(name) && current != null) {
                        current.append(r.getElementText());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT && "si".equals(r.getLocalName())) {
                    out.add(current == null ? "" : current.toString());
                    current = null;
                }
            }
        } catch (XMLStreamException e) {
            throw new IllegalArgumentException("XLSX 共享字符串表解析失败", e);
        } finally {
            close(r);
        }
        return out;
    }

    /**
     * 解析工作表：按 {@code <row>} → {@code <c>} 逐层读取，单元格值取自 {@code <v>}（数值 / 共享字符串索引）
     * 或 {@code <is><t>}（内联字符串）。
     */
    private static List<List<String>> parseSheet(byte[] xml, List<String> shared) {
        List<List<String>> rows = new ArrayList<>();
        XMLStreamReader r = newReader(xml);
        try {
            List<String> currentRow = null;
            String cellType = null;
            String cellValue = null;
            StringBuilder buffer = null;
            boolean inlineString = false;
            int seqCol = 0;
            int col = -1;
            while (r.hasNext()) {
                int event = r.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    switch (r.getLocalName()) {
                        case "row" -> {
                            currentRow = new ArrayList<>();
                            seqCol = 0;
                        }
                        case "c" -> {
                            cellType = attr(r, "t");
                            col = columnIndex(attr(r, "r"), seqCol);
                            seqCol = col + 1;
                            cellValue = null;
                            buffer = null;
                            inlineString = false;
                        }
                        case "is" -> {
                            // 内联字符串可能含多个富文本 run（<r><t>），全部 <t> 文本累积至此元素结束
                            buffer = new StringBuilder();
                            inlineString = true;
                        }
                        case "v", "t" -> {
                            if (buffer == null) {
                                buffer = new StringBuilder();
                            }
                        }
                        default -> {
                            // 其余元素（sheetData / r 等）无需处理，值文本由 v / t 承载
                        }
                    }
                } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA) {
                    if (buffer != null) {
                        buffer.append(r.getText());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    String name = r.getLocalName();
                    if ("v".equals(name) && buffer != null) {
                        cellValue = resolveValue("v", cellType, buffer.toString(), shared);
                        buffer = null;
                    } else if ("is".equals(name) && inlineString) {
                        cellValue = resolveValue("t", cellType, buffer == null ? "" : buffer.toString(), shared);
                        buffer = null;
                        inlineString = false;
                    } else if ("c".equals(name) && currentRow != null) {
                        putCell(currentRow, col, cellValue == null ? "" : cellValue);
                        buffer = null;
                        cellValue = null;
                    } else if ("row".equals(name) && currentRow != null) {
                        rows.add(currentRow);
                        currentRow = null;
                    }
                }
            }
        } catch (XMLStreamException e) {
            throw new IllegalArgumentException("XLSX 工作表解析失败", e);
        } finally {
            close(r);
        }
        return rows;
    }

    /**
     * 单元格值归一：
     * <ul>
     *   <li>{@code <t>}（内联字符串）→ 字面文本；</li>
     *   <li>{@code <v>} 且 {@code t="s"} → 共享字符串表下标；</li>
     *   <li>{@code <v>} 其余（数值 / 布尔 / 字符串 / 公式缓存值）→ 字面文本。</li>
     * </ul>
     */
    private static String resolveValue(String elementName, String cellType, String raw, List<String> shared) {
        if ("t".equals(elementName)) {
            return raw;
        }
        if ("s".equals(cellType)) {
            int index = parseIntOr(raw.strip(), -1);
            return (index >= 0 && index < shared.size()) ? shared.get(index) : raw;
        }
        return raw;
    }

    private static void putCell(List<String> row, int col, String value) {
        int target = Math.min(Math.max(col, 0), MAX_COLUMN_INDEX);
        while (row.size() <= target) {
            row.add("");
        }
        row.set(target, value == null ? "" : value);
    }

    /**
     * 由单元格引用（如 {@code B3} → 1）计算 0 基列号；无引用时回退为顺序列号。
     *
     * <p>以 {@code long} 累加并在超过 Excel 列上限（XFD）时立即拒绝：恶意超长字母前缀在
     * {@code int} 下会溢出为负或 21 亿级的列号，使 {@link #putCell} 循环填充造成 OOM 或静默串列。</p>
     */
    static int columnIndex(String ref, int fallback) {
        if (ref == null || ref.isEmpty()) {
            return Math.min(Math.max(fallback, 0), MAX_COLUMN_INDEX);
        }
        long col = 0L;
        boolean any = false;
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            int digit;
            if (c >= 'A' && c <= 'Z') {
                digit = c - 'A' + 1;
            } else if (c >= 'a' && c <= 'z') {
                digit = c - 'a' + 1;
            } else {
                break;
            }
            col = col * 26L + digit;
            if (col > MAX_COLUMN_INDEX + 1L) {
                throw new IllegalArgumentException("XLSX 单元格列号超出 Excel 上限：" + ref);
            }
            any = true;
        }
        return any ? (int) col - 1 : Math.min(Math.max(fallback, 0), MAX_COLUMN_INDEX);
    }

    private static String attr(XMLStreamReader r, String name) {
        for (int i = 0; i < r.getAttributeCount(); i++) {
            if (name.equals(r.getAttributeLocalName(i))) {
                return r.getAttributeValue(i);
            }
        }
        return null;
    }

    /** 按属性本地名取属性值（忽略命名空间前缀，用于 {@code r:id} 这类带前缀属性）。 */
    private static String attrLocal(XMLStreamReader r, String localName) {
        for (int i = 0; i < r.getAttributeCount(); i++) {
            if (localName.equals(r.getAttributeLocalName(i))) {
                return r.getAttributeValue(i);
            }
        }
        return null;
    }

    private static int parseIntOr(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** 创建安全加固的 StAX 读取器（禁用 DTD 与外部实体，防 XXE）。 */
    private static XMLStreamReader newReader(byte[] xml) {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        setPropertyQuietly(factory, XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        setPropertyQuietly(factory, XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        setPropertyQuietly(factory, XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        try {
            return factory.createXMLStreamReader(
                    new ByteArrayInputStream(xml), StandardCharsets.UTF_8.name());
        } catch (XMLStreamException e) {
            throw new IllegalArgumentException("XLSX XML 解析初始化失败", e);
        }
    }

    private static void setPropertyQuietly(XMLInputFactory factory, String name, Object value) {
        try {
            factory.setProperty(name, value);
        } catch (IllegalArgumentException e) {
            // 个别 StAX 实现不支持该属性：忽略，不影响正确性（仅安全加固等级略降）
        }
    }

    private static void close(XMLStreamReader r) {
        try {
            r.close();
        } catch (XMLStreamException e) {
            // 关闭失败无需上抛
        }
    }
}
