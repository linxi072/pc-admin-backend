package com.acme.scaffold.system.importer.application;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 导入数据行超宽列检测回归（离线纯函数）。 */
class ImportCenterServiceRowWidthTest {

    @Test
    void detectsExcessCellsAndAllowsEqualOrNarrowerRows() {
        List<String> headers = List.of("姓名", "部门", "手机号");
        String err = ImportCenterService.excessColumnsError(headers, List.of("张三", "销售部", "13800000000", "多余"));
        assertTrue(err != null && err.contains("多 1 列"), "多余单元格必须报错而非静默丢弃");
        assertNull(ImportCenterService.excessColumnsError(headers, List.of("张三", "销售部", "13800000000")));
        assertNull(ImportCenterService.excessColumnsError(headers, List.of("张三", "销售部")));
    }
}
