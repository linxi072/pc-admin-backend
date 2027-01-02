package com.acme.scaffold.system.export.application;

import com.acme.scaffold.system.export.config.ExportProperties;
import com.acme.scaffold.system.form.application.FormSubmissionService;
import com.acme.scaffold.system.form.dto.FormSubmissionAdminQuery;
import com.acme.scaffold.system.form.dto.FormSubmissionManageView;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 表单提交导出将配置行数上限前移到取数阶段的回归。 */
class FormSubmissionExportTaskTest {

    @Test
    void taskPassesConfiguredMaxRowsToBoundedQuery() {
        ExportProperties props = new ExportProperties();
        props.setMaxRows(250);
        FakeSubmissionService service = new FakeSubmissionService();
        FormSubmissionExportTask task = new FormSubmissionExportTask(service, props);

        List<List<String>> rows = task.rows(Map.of("formCode", "contact-feedback"));

        assertEquals(250, service.lastMaxRows, "导出模板须把配置上限传入取数方法，避免全表物化");
        assertEquals(250, rows.size());
        assertEquals("contact-feedback", service.lastQuery.formCode());
    }

    private static final class FakeSubmissionService extends FormSubmissionService {

        private int lastMaxRows;
        private FormSubmissionAdminQuery lastQuery;

        FakeSubmissionService() {
            super(null, null);
        }

        @Override
        public List<FormSubmissionManageView> exportList(FormSubmissionAdminQuery q, int maxRows) {
            lastQuery = q;
            lastMaxRows = maxRows;
            return java.util.stream.IntStream.range(0, maxRows)
                    .mapToObj(i -> new FormSubmissionManageView((long) i + 1, q.formCode(), "反馈",
                            "user", "{}", null))
                    .toList();
        }
    }
}
