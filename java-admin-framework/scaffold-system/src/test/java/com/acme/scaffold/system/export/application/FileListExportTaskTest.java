package com.acme.scaffold.system.export.application;

import com.acme.scaffold.system.export.config.ExportProperties;
import com.acme.scaffold.system.file.application.FileService;
import com.acme.scaffold.system.file.application.FileView;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 文件导出在取数阶段下推配置行数上限的回归。 */
class FileListExportTaskTest {

    @Test
    void taskPassesConfiguredMaxRowsToBoundedQuery() {
        ExportProperties props = new ExportProperties();
        props.setMaxRows(120);
        FakeFileService service = new FakeFileService();
        FileListExportTask task = new FileListExportTask(service, props);

        List<List<String>> rows = task.rows(Map.of("sourceModule", "cms", "originalName", " "));

        assertEquals(120, service.lastMaxRows);
        assertEquals(120, rows.size());
        assertEquals("cms", service.lastSourceModule);
        assertNull(service.lastUploaderName);
        assertNull(service.lastOriginalName);
    }

    private static final class FakeFileService extends FileService {

        private int lastMaxRows;
        private String lastSourceModule;
        private String lastUploaderName;
        private String lastOriginalName;

        FakeFileService() {
            super(null, null, null);
        }

        @Override
        public List<FileView> listAll(String sourceModule, String uploaderName,
                                      String originalName, int maxRows) {
            lastSourceModule = sourceModule;
            lastUploaderName = uploaderName;
            lastOriginalName = originalName;
            lastMaxRows = maxRows;
            return java.util.stream.IntStream.range(0, maxRows)
                    .mapToObj(i -> new FileView((long) i + 1, "f" + i + ".txt", 10L, "text/plain",
                            "cms", "biz-" + i, 1L, "admin", 0L,
                            java.time.LocalDateTime.now(), false))
                    .toList();
        }
    }
}
