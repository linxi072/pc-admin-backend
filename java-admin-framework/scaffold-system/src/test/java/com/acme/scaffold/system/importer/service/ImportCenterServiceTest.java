package com.acme.scaffold.system.importer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.export.XlsxDataExporter;
import com.acme.scaffold.common.export.XlsxSheet;
import com.acme.scaffold.common.importer.ImportOutcome;
import com.acme.scaffold.common.importer.ImportResult;
import com.acme.scaffold.common.importer.ImportRow;
import com.acme.scaffold.common.importer.ImportTask;
import com.acme.scaffold.common.importer.MultiSegmentImportTask;
import com.acme.scaffold.common.importer.SegmentSpec;
import com.acme.scaffold.system.importer.config.ImportProperties;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 导入中心运行时回归（E18 目标线预研）：模板查找、上传守卫（格式/空文件/表头/行数）、
 * 逐行独立语义（校验失败不落库、落库异常转行错误不中断）、dryRun 只校验不落库、
 * 全空行跳过不计入统计、失败明细上限与真实失败计数分离、BusinessException 原文透传、
 * 多段模板仅 XLSX、工作表名忽略大小写匹配与逐段统计、缺失工作表整体拒绝。
 *
 * <p>CSV 用真实字节走 {@code CsvDataReader} 解析；多段用例以 {@code XlsxDataExporter}
 * 构造真实工作簿再经 {@code XlsxDataReader.readWorkbook} 读回，验证「导出 → 编辑 → 回导」闭环。</p>
 */
class ImportCenterServiceTest {

    private DemoTask demoTask;
    private DemoMultiTask multiTask;
    private ImportProperties properties;
    private ImportCenterService service;

    @BeforeEach
    void setUp() {
        demoTask = new DemoTask();
        multiTask = new DemoMultiTask();
        properties = new ImportProperties();
        service = new ImportCenterService(List.of(demoTask, multiTask), properties);
    }

    private static byte[] csv(String... lines) {
        return String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
    }

    // ================================================================ 模板查找

    @Test
    void taskList_exposed_and_unknownCode_throws404() {
        assertThat(service.tasks()).containsExactly(demoTask, multiTask);

        assertThatThrownBy(() -> service.task("nope"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未知的导入模板: nope")
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode())
                        .isEqualTo(CommonErrorCode.NOT_FOUND));
    }

    // ================================================================ 上传守卫

    @Test
    void unsupportedExtension_rejected() {
        assertThatThrownBy(() -> service.importData("demo", "data.txt", csv("编码,名称"), false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅支持 CSV / XLSX").hasMessageContaining("data.txt");
    }

    @Test
    void emptyContent_rejected() {
        assertThatThrownBy(() -> service.importData("demo", "data.csv", new byte[0], false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("上传文件内容为空");
    }

    @Test
    void headerMismatch_byCount_and_byName_rejected() {
        assertThatThrownBy(() -> service.importData("demo", "data.csv", csv("编码"), false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("表头列数不匹配").hasMessageContaining("模板需 2 列");

        assertThatThrownBy(() -> service.importData("demo", "data.csv", csv("编码,名称X"), false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("第 2 列表头不匹配").hasMessageContaining("模板为「名称」");
    }

    @Test
    void rowLimitExceeded_rejectedWithRealCounts() {
        properties.setMaxRows(2);

        assertThatThrownBy(() -> service.importData("demo", "data.csv",
                csv("编码,名称", "D1,N1", "D2,N2", "D3,N3"), false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("导入行数(3)超出上限(2)");
        assertThat(demoTask.imported).isEmpty();
    }

    // ================================================================ 逐行独立语义

    @Test
    void mixedRows_validatedOnlyForValid_andFailedRowValuesPreserved() {
        ImportOutcome outcome = service.importDetailed("demo", "data.csv",
                csv("编码,名称",
                        "D1,名称一",
                        ",缺失编码",
                        "d3,",
                        "D4,崩溃"),
                false);

        ImportResult result = outcome.result();
        assertThat(result.dryRun()).isFalse();
        assertThat(result.totalRows()).isEqualTo(4);
        assertThat(result.successCount()).isEqualTo(1);
        assertThat(result.failureCount()).isEqualTo(3);
        assertThat(result.allSucceeded()).isFalse();
        // 落库调用仅发生在校验通过的行（校验失败行不得触达 importRow）
        assertThat(demoTask.imported).containsExactly("D1");
        // 单字段校验错误
        assertThat(result.errors().get(0).rowNo()).isEqualTo(2);
        assertThat(result.errors().get(0).message()).isEqualTo("编码不能为空");
        // 多字段校验错误以「；」连接
        assertThat(result.errors().get(1).rowNo()).isEqualTo(3);
        assertThat(result.errors().get(1).message()).isEqualTo("编码必须大写；名称不能为空");
        // RuntimeException 转为「导入失败：」前缀行错误，不中断其余行
        assertThat(result.errors().get(2).rowNo()).isEqualTo(4);
        assertThat(result.errors().get(2).message()).isEqualTo("导入失败：名称已存在");
        // 失败报告行保留原始单元格值与来源段名
        assertThat(outcome.failedRows()).hasSize(3);
        assertThat(outcome.failedRows().get(0).segment()).isEqualTo("演示数据");
        assertThat(outcome.failedRows().get(0).values()).containsEntry("编码", "").containsEntry("名称", "缺失编码");
        // 单段导入段结果为一项，以展示名命名
        assertThat(result.segments()).hasSize(1);
        assertThat(result.segments().get(0).name()).isEqualTo("演示数据");
        assertThat(result.segments().get(0).totalRows()).isEqualTo(4);
    }

    @Test
    void businessExceptionFromImportRow_passesThroughWithoutPrefix() {
        ImportOutcome outcome = service.importDetailed("demo", "data.csv",
                csv("编码,名称", "D1,业务冲突"), false);
        ImportResult result = outcome.result();

        assertThat(result.failureCount()).isEqualTo(1);
        assertThat(demoTask.imported).isEmpty();
        assertThat(result.errors().get(0).message()).isEqualTo("编码已存在");
        assertThat(outcome.failedRows().get(0).values()).containsEntry("编码", "D1");
    }

    @Test
    void dryRun_validatesOnly_withoutImport() {
        ImportResult result = service.importData("demo", "data.csv",
                csv("编码,名称", "D1,名称一", ",缺失编码"), true);

        assertThat(result.dryRun()).isTrue();
        assertThat(result.totalRows()).isEqualTo(2);
        assertThat(result.successCount()).isEqualTo(1);
        assertThat(result.failureCount()).isEqualTo(1);
        assertThat(demoTask.imported).isEmpty();
    }

    @Test
    void blankRows_skipped_andNotCounted() {
        ImportResult result = service.importData("demo", "data.csv",
                csv("编码,名称", "", "D1,N1", "  ,  "), false);

        assertThat(result.totalRows()).isEqualTo(1);
        assertThat(result.successCount()).isEqualTo(1);
        assertThat(demoTask.imported).containsExactly("D1");
    }

    @Test
    void errorDetailCapped_whileFailureCountStaysReal() {
        properties.setMaxErrors(1);

        ImportOutcome outcome = service.importDetailed("demo", "data.csv",
                csv("编码,名称", ",坏行一", ",坏行二"), false);

        assertThat(outcome.result().failureCount()).isEqualTo(2);
        assertThat(outcome.result().errors()).hasSize(1);
        assertThat(outcome.failedRows()).hasSize(1);
        assertThat(outcome.result().errors().get(0).rowNo()).isEqualTo(1);
    }

    @Test
    void allSucceeded_reportsZeroFailure_withSingleSegmentAggregate() {
        ImportResult result = service.importData("demo", "data.csv",
                csv("编码,名称", "D1,N1", "D2,N2"), false);

        assertThat(result.allSucceeded()).isTrue();
        assertThat(result.errors()).isEmpty();
        assertThat(result.segments().get(0).successCount()).isEqualTo(2);
        assertThat(demoTask.imported).containsExactly("D1", "D2");
    }

    // ================================================================ 多段模板

    @Test
    void multiSegment_csvRejected() {
        assertThatThrownBy(() -> service.importData("demo-multi", "book.csv",
                csv("编码,名称"), false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("多段导入模板仅支持 XLSX");
    }

    @Test
    void multiSegment_xlsx_sheetNamesMatchCaseInsensitive_withPerSegmentStats() {
        byte[] workbook = XlsxDataExporter.exportWorkbook(List.of(
                new XlsxSheet("TYPES", List.of("编码", "名称"),
                        List.of(List.of("T1", "类型一"), List.of("", "坏行"))),
                new XlsxSheet("items", List.of("类型", "标签"),
                        List.of(List.of("T1", "标签一")))));

        ImportOutcome outcome = service.importDetailed("demo-multi", "book.xlsx", workbook, false);
        ImportResult result = outcome.result();

        assertThat(result.allSucceeded()).isFalse();
        assertThat(result.totalRows()).isEqualTo(3);
        assertThat(result.successCount()).isEqualTo(2);
        assertThat(result.failureCount()).isEqualTo(1);
        assertThat(multiTask.typeSpec.importedTypes).containsExactly("T1");
        assertThat(multiTask.itemSpec.importedItems).containsExactly("T1/标签一");
        // 段结果与模板段定义同序，逐段独立统计
        assertThat(result.segments()).hasSize(2);
        assertThat(result.segments().get(0).name()).isEqualTo("Types");
        assertThat(result.segments().get(0).totalRows()).isEqualTo(2);
        assertThat(result.segments().get(0).failureCount()).isEqualTo(1);
        assertThat(result.segments().get(1).name()).isEqualTo("Items");
        assertThat(result.segments().get(1).failureCount()).isEqualTo(0);
        // 失败报告行来源段名为段定义名（非上传文件里的大小写变体）
        assertThat(outcome.failedRows().get(0).segment()).isEqualTo("Types");
        assertThat(outcome.failedRows().get(0).message()).isEqualTo("类型编码不能为空");
    }

    @Test
    void multiSegment_missingSheet_rejectedWithoutPartialImport() {
        byte[] workbook = XlsxDataExporter.exportWorkbook(List.of(
                new XlsxSheet("TYPES", List.of("编码", "名称"), List.of(List.of("T1", "类型一")))));

        assertThatThrownBy(() -> service.importData("demo-multi", "book.xlsx", workbook, false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("缺少工作表「Items」");
        assertThat(multiTask.typeSpec.importedTypes).isEmpty();
        assertThat(multiTask.itemSpec.importedItems).isEmpty();
    }

    @Test
    void multiSegment_headerMismatchInLaterSegment_rejectedWithoutPartialImport() {
        byte[] workbook = XlsxDataExporter.exportWorkbook(List.of(
                new XlsxSheet("Types", List.of("编码", "名称"), List.of(List.of("T1", "类型一"))),
                new XlsxSheet("Items", List.of("类型X", "标签"), List.of(List.of("T1", "标签一")))));

        assertThatThrownBy(() -> service.importData("demo-multi", "book.xlsx", workbook, false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("工作表「Items」第 1 列表头不匹配");
        // 预检先于落库：后续段表头不符时，前段不得产生「半截导入」
        assertThat(multiTask.typeSpec.importedTypes).isEmpty();
        assertThat(multiTask.itemSpec.importedItems).isEmpty();
    }

    // ================================================================ 测试桩

    /** 单段演示模板：编码/名称均必填；名称=「崩溃」时落库抛 RuntimeException，=「业务冲突」时抛 BusinessException。 */
    private static final class DemoTask implements ImportTask {

        final List<String> imported = new ArrayList<>();

        @Override
        public String code() {
            return "demo";
        }

        @Override
        public String displayName() {
            return "演示数据";
        }

        @Override
        public List<String> headers() {
            return List.of("编码", "名称");
        }

        @Override
        public List<String> validate(ImportRow row) {
            List<String> errors = new ArrayList<>();
            if (row.isBlank("编码")) {
                errors.add("编码不能为空");
            } else if (!row.value("编码").equals(row.value("编码").toUpperCase())) {
                errors.add("编码必须大写");
            }
            if (row.isBlank("名称")) {
                errors.add("名称不能为空");
            }
            return errors;
        }

        @Override
        public void importRow(ImportRow row) {
            switch (row.value("名称")) {
                case "崩溃" -> throw new IllegalStateException("名称已存在");
                case "业务冲突" -> throw BusinessException.conflict("编码已存在");
                default -> imported.add(row.value("编码"));
            }
        }
    }

    /** 多段演示模板：段 Types（类型表）+ 段 Items（标签表），工作表名忽略大小写匹配。 */
    private static final class DemoMultiTask implements MultiSegmentImportTask {

        final TypeSpec typeSpec = new TypeSpec();
        final ItemSpec itemSpec = new ItemSpec();

        @Override
        public String code() {
            return "demo-multi";
        }

        @Override
        public String displayName() {
            return "多段演示";
        }

        @Override
        public List<SegmentSpec> segments() {
            return List.of(typeSpec, itemSpec);
        }

        private static final class TypeSpec implements SegmentSpec {

            final List<String> importedTypes = new ArrayList<>();

            @Override
            public String name() {
                return "Types";
            }

            @Override
            public List<String> headers() {
                return List.of("编码", "名称");
            }

            @Override
            public List<String> validate(ImportRow row) {
                return row.isBlank("编码") ? List.of("类型编码不能为空") : List.of();
            }

            @Override
            public void importRow(ImportRow row) {
                importedTypes.add(row.value("编码"));
            }
        }

        private static final class ItemSpec implements SegmentSpec {

            final List<String> importedItems = new ArrayList<>();

            @Override
            public String name() {
                return "Items";
            }

            @Override
            public List<String> headers() {
                return List.of("类型", "标签");
            }

            @Override
            public List<String> validate(ImportRow row) {
                return List.of();
            }

            @Override
            public void importRow(ImportRow row) {
                importedItems.add(row.value("类型") + "/" + row.value("标签"));
            }
        }
    }
}
