package db;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/** 菜单编码唯一索引结构回归：新库 DDL 与存量升级脚本必须同口径（平台表全局唯一 + 逻辑删除豁免）。 */
class MenuCodeUniqueIndexDdlTest {

    private static final String GENERATED_COLUMN =
            "`menu_code_active` VARCHAR(64) GENERATED ALWAYS AS"
                    + " (CASE WHEN `deleted` = 0 THEN `menu_code` ELSE NULL END) STORED";
    private static final String UNIQUE_INDEX =
            "CREATE UNIQUE INDEX `uk_menu_code_active` ON `sys_menu` (`menu_code_active`)";

    @Test
    void ddlShouldDeclareGeneratedColumnAndUniqueIndex() throws IOException {
        String ddl = resource("db/init/ddl.sql");
        assertTrue(ddl.contains(GENERATED_COLUMN), "逻辑删除行必须以 NULL 退出唯一键");
        assertTrue(ddl.contains(UNIQUE_INDEX), "新库 DDL 必须包含菜单编码全局唯一索引");
    }

    @Test
    void uniqueKeyShouldBeGlobal() throws IOException {
        String ddl = resource("db/init/ddl.sql");
        assertTrue(ddl.contains("sys_menu 为平台表"),
                "sys_menu 为平台表（租户豁免隔离），唯一键必须为全局单列口径并有注释说明");
        assertTrue(!ddl.contains("CREATE UNIQUE INDEX `uk_menu_tenant_code_active`"),
                "不得误用租户维度唯一键（与全局口径漂移）");
    }

    @Test
    void upgradeScriptShouldAddColumnThenDedupThenCreateIndex() throws IOException {
        String upgrade = resource("db/init/upgrade_menu_code_unique_index.sql");
        int addAt = upgrade.indexOf("ADD COLUMN `menu_code_active`");
        int deleteAt = upgrade.indexOf("DELETE r FROM `sys_menu`");
        int createAt = upgrade.indexOf("CREATE UNIQUE INDEX `uk_menu_code_active`");
        assertTrue(addAt >= 0 && deleteAt > addAt && createAt > deleteAt,
                "升级顺序必须是：加列 → 去重 → 建唯一索引");
        assertTrue(upgrade.contains("PARTITION BY menu_code_active"),
                "去重按编码全局分组（平台表口径）");
        assertTrue(upgrade.contains("ORDER BY id DESC"),
                "sys_menu 无 version 列，去重保留最新 id");
        assertTrue(upgrade.contains("WHERE menu_code_active IS NOT NULL"));
        assertTrue(upgrade.contains("sys_role_menu"),
                "须提示被去重菜单的角色绑定（sys_role_menu 按 id 绑定）先归并");
    }

    private static String resource(String path) throws IOException {
        InputStream in = MenuCodeUniqueIndexDdlTest.class.getClassLoader().getResourceAsStream(path);
        assertNotNull(in, "测试资源不存在: " + path);
        return new String(in.readAllBytes(), UTF_8);
    }
}
