package com.acme.scaffold.codegen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.acme.scaffold.codegen.config.CodeGenProperties;
import com.acme.scaffold.codegen.domain.ColumnMetaView;
import com.acme.scaffold.codegen.domain.GenOption;
import com.acme.scaffold.codegen.domain.GeneratedFileView;
import com.acme.scaffold.codegen.domain.TableMetaView;
import com.acme.scaffold.common.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 代码生成服务回归：表不存在 404 / 无字段 400 守卫、预览文件清单（后端六层恒定、
 * 前端两文件由 withFrontend 控制、路径与包名正确、功能名/作者缺省回落）、
 * zip 打包 entry 与预览路径一一对应且内容一致、zip 文件名含裁剪后的表名。
 * 表结构服务经 mock，模板渲染走真实实现（纯字符串拼装）。
 */
class CodeGenServiceTest {

    private TableSchemaService tableSchemaService;
    private CodeGenProperties props;
    private CodeGenService service;

    @BeforeEach
    void setUp() {
        tableSchemaService = mock(TableSchemaService.class);
        props = new CodeGenProperties();
        service = new CodeGenService(tableSchemaService, props);
    }

    private static TableMetaView meta(String tableName, String className, String comment,
                                      List<ColumnMetaView> columns) {
        return new TableMetaView(tableName, className, comment, columns);
    }

    private static TableMetaView userMeta() {
        return meta("sys_user", "User", "用户表", List.of(
                new ColumnMetaView("id", "bigint", "Long", "id", "主键", true, false, true),
                new ColumnMetaView("user_name", "varchar", "String", "userName", "用户名", false, true, false)));
    }

    private static GenOption option(boolean withFrontend) {
        return new GenOption("sys_user", "user", null, null, null, withFrontend);
    }

    @Test
    void previewShouldRejectMissingTableAndEmptyColumns() {
        when(tableSchemaService.tableMeta("no_such")).thenReturn(null);
        assertEquals("表不存在: no_such", assertThrows(BusinessException.class,
                () -> service.preview(new GenOption("no_such", "user", null, null, null, false))).getMessage());

        when(tableSchemaService.tableMeta("empty_table")).thenReturn(
                meta("empty_table", "EmptyTable", "空表", List.of()));
        assertEquals("表无字段: empty_table", assertThrows(BusinessException.class,
                () -> service.preview(new GenOption("empty_table", "user", null, null, null, false))).getMessage());
    }

    @Test
    void previewShouldRenderSixBackendLayersPlusOptionalFrontend() {
        when(tableSchemaService.tableMeta("sys_user")).thenReturn(userMeta());

        List<GeneratedFileView> files = service.preview(option(false));
        assertEquals(6, files.size());
        assertEquals("UserDO", fileBaseName(files.get(0).path()));
        assertEquals("UserServiceImpl", fileBaseName(files.get(5).path()));

        List<GeneratedFileView> withFrontend = service.preview(option(true));
        assertEquals(8, withFrontend.size());
        assertTrue(withFrontend.get(6).path().endsWith("UserView.vue"));
        assertTrue(withFrontend.get(7).path().endsWith("api/user.js"));

        // 路径含模块名；内容含基包与类名；功能名缺省回落表注释、作者回落配置默认值
        assertTrue(files.get(0).path().contains("/user/"));
        String doContent = files.get(0).content();
        assertTrue(doContent.contains("com.acme.scaffold"));
        assertTrue(doContent.contains("class UserDO"));
        assertTrue(doContent.contains("用户表"));
        assertTrue(doContent.contains("scaffold"));
    }

    @Test
    void downloadZipShouldPackageAllEntriesWithPaths() throws Exception {
        when(tableSchemaService.tableMeta("sys_user")).thenReturn(userMeta());

        List<GeneratedFileView> files = service.preview(option(true));
        byte[] zip = service.downloadZip(option(true));

        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            int count = 0;
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                final int idx = count;
                assertEquals(files.get(idx).path(), entry.getName());
                String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                assertEquals(files.get(idx).content(), body);
                in.closeEntry();
                count++;
            }
            assertEquals(8, count);
        }
    }

    @Test
    void zipNameShouldIncludeTrimmedTableName() {
        when(tableSchemaService.tableMeta("sys_user")).thenReturn(userMeta());

        assertEquals("codegen-sys_user.zip",
                service.zipName(new GenOption("  sys_user  ", "user", null, null, null, false)));
    }

    private static String fileBaseName(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.substring(0, name.length() - ".java".length());
    }
}
