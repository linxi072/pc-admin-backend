package db;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/** 看板模板编码唯一索引结构回归：新库 DDL 与存量升级脚本必须同口径（租户维度 + 逻辑删除豁免）。 */
class DashboardTemplateCodeUniqueIndexDdlTest {

    private static final String GENERATED_COLUMN =
            "`template_code_active` VARCHAR(64) GENERATED ALWAYS AS"
                    + " (CASE WHEN `deleted` = 0 THEN `template_code` ELSE NULL END) STORED";
    private static final String UNIQUE_INDEX =
            "CREATE UNIQUE INDEX `uk_dashboard_template_code_active`"
                    + " ON `sys_dashboard_template` (`tenant_id`, `template_code_active`)";

    @Test
    void ddlShouldDeclareGeneratedColumnAndUniqueIndex() throws IOException {
        String ddl = resource("db/init/ddl.sql");
        assertTrue(ddl.contains(GENERATED_COLUMN), "逻辑删除行必须以 NULL 退出唯一键");
        assertTrue(ddl.contains(UNIQUE_INDEX), "新库 DDL 必须包含看板模板编码唯一索引（含租户维度）");
    }

    @Test
    void ddlShouldDropIndexCoveredByUniqueKey() throws IOException {
        String ddl = resource("db/init/ddl.sql");
        assertFalse(ddl.contains("CREATE INDEX `idx_dashboard_template_tenant_code`"),
                "被唯一索引左前缀覆盖的普通索引 (tenant_id, template_code) 必须从新库 DDL 移除");
    }

    @Test
    void upgradeScriptShouldAddColumnThenDedupThenCreateIndex() throws IOException {
        String upgrade = resource("db/init/upgrade_dashboard_template_code_unique_index.sql");
        int addAt = upgrade.indexOf("ADD COLUMN `template_code_active`");
        int deleteAt = upgrade.indexOf("DELETE r FROM `sys_dashboard_template`");
        int createAt = upgrade.indexOf("CREATE UNIQUE INDEX `uk_dashboard_template_code_active`");
        assertTrue(addAt >= 0 && deleteAt > addAt && createAt > deleteAt,
                "升级顺序必须是：加列 → 去重 → 建唯一索引");
        assertTrue(upgrade.contains("PARTITION BY tenant_id, template_code_active"),
                "去重必须按租户 + 编码分组（编码租户内唯一）");
        assertTrue(upgrade.contains("ORDER BY version DESC, id DESC"));
        assertTrue(upgrade.contains("WHERE template_code_active IS NOT NULL"));
        assertTrue(upgrade.contains("DROP INDEX `idx_dashboard_template_tenant_code`"),
                "存量库须一并移除被唯一索引覆盖的普通索引（带存在性守卫）");
    }

    private static String resource(String path) throws IOException {
        InputStream in = DashboardTemplateCodeUniqueIndexDdlTest.class.getClassLoader()
                .getResourceAsStream(path);
        assertNotNull(in, "测试资源不存在: " + path);
        return new String(in.readAllBytes(), UTF_8);
    }
}
