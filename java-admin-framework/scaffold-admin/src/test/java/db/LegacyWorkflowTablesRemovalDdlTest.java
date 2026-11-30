package db;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/** 遗留工作流死表清理回归：DDL 不再声明、存量库清理脚本带存在性守卫且可重复执行。 */
class LegacyWorkflowTablesRemovalDdlTest {

    @Test
    void ddlShouldNoLongerDeclareLegacyTables() throws IOException {
        String ddl = resource("db/init/ddl.sql");
        assertFalse(ddl.contains("CREATE TABLE `wf_definition_ext`"),
                "新库 DDL 不得再声明遗留死表 wf_definition_ext");
        assertFalse(ddl.contains("CREATE TABLE `wf_node_config`"),
                "新库 DDL 不得再声明遗留死表 wf_node_config");
    }

    @Test
    void dropScriptShouldGuardBothLegacyTables() throws IOException {
        String script = resource("db/init/upgrade_drop_legacy_workflow_tables.sql");
        assertTrue(script.contains("table_name = 'wf_definition_ext'"),
                "清理脚本必须按表名精确检查 wf_definition_ext");
        assertTrue(script.contains("table_name = 'wf_node_config'"),
                "清理脚本必须按表名精确检查 wf_node_config");
        assertTrue(script.contains("DROP TABLE `wf_definition_ext`"));
        assertTrue(script.contains("DROP TABLE `wf_node_config`"));
        assertTrue(script.contains("PREPARE stmt FROM @ddl;"));
        assertTrue(script.contains("EXECUTE stmt;"));
        assertTrue(script.contains("DEALLOCATE PREPARE stmt;"));
        // 新库（脚本在空库执行）应双双跳过，而非报错
        assertTrue(script.contains("跳过清理"));
    }

    @Test
    void successorTableShouldRemainIntact() throws IOException {
        // 取代死表的 wf_workflow_design 必须仍在新库 DDL 中声明（含唯一键 uk_tenant_key）
        String ddl = resource("db/init/ddl.sql");
        assertTrue(ddl.contains("CREATE TABLE `wf_workflow_design`"), "接代表必须保留");
        assertTrue(ddl.contains("uk_tenant_key"), "流程编码唯一键必须保留");
    }

    private static String resource(String path) throws IOException {
        try (InputStream in = LegacyWorkflowTablesRemovalDdlTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "未找到资源: " + path);
            return new String(in.readAllBytes(), UTF_8);
        }
    }
}
