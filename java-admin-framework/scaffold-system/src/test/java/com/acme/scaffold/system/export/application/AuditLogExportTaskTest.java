package com.acme.scaffold.system.export.application;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 审计日志导出 success 筛选参数解析回归（离线纯函数）。 */
class AuditLogExportTaskTest {

    @Test
    void parseSuccessMatchesListFilterAndFailsOpenOnInvalidInput() {
        assertEquals(Boolean.TRUE, AuditLogExportTask.parseSuccess("true"));
        assertEquals(Boolean.TRUE, AuditLogExportTask.parseSuccess(" TRUE "));
        assertEquals(Boolean.FALSE, AuditLogExportTask.parseSuccess("false"));
        assertEquals(Boolean.FALSE, AuditLogExportTask.parseSuccess("False"));
        assertNull(AuditLogExportTask.parseSuccess(null));
        assertNull(AuditLogExportTask.parseSuccess(""));
        assertNull(AuditLogExportTask.parseSuccess("1"));
        assertNull(AuditLogExportTask.parseSuccess("yes"));
    }
}
