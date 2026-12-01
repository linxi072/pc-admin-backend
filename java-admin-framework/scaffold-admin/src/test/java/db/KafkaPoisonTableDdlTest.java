package db;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 毒消息（死信）持久化表结构回归：新库 DDL 与存量升级脚本同口径
 * （平台级运维留痕，无 tenant_id / deleted / version；poison_id 唯一定位补偿）；
 * SqlTables 的 TableRef 列集与 DDL 列集逐列一致。
 */
class KafkaPoisonTableDdlTest {

    private static final String TABLE = "sys_kafka_poison";
    private static final Pattern TABLE_BLOCK =
            Pattern.compile("CREATE TABLE `" + TABLE + "` \\((.*?)\\) ENGINE", Pattern.DOTALL);

    @Test
    void ddlShouldDeclareTableAndIndexes() throws IOException {
        String ddl = resource("db/init/ddl.sql");
        assertTrue(ddl.contains("CREATE TABLE `" + TABLE + "`"), "新库 DDL 必须包含毒消息表");
        assertTrue(ddl.contains("CREATE UNIQUE INDEX `uk_kafka_poison_poison_id` ON `" + TABLE + "` (`poison_id`)"),
                "补偿按 poison_id 定位，必须唯一索引兜底幂等");
        assertTrue(ddl.contains("CREATE INDEX `idx_kafka_poison_detected` ON `" + TABLE + "` (`detected_at`)"),
                "列表按判定时间倒序，必须有 detected_at 索引");
    }

    @Test
    void tableShouldNotCarryTenantOrSoftDeleteColumns() throws IOException {
        String block = tableBlock(resource("db/init/ddl.sql"));
        assertFalse(block.contains("`tenant_id`"), "平台级留痕（无 TenantContext 后台线程）不得携带 tenant_id");
        assertFalse(block.contains("`deleted`"), "补偿即物理删行，不得有 deleted 列");
        assertFalse(block.contains("`version`"), "记录不可变，无需乐观锁");
        assertTrue(block.contains("`poison_id`"), "毒消息 UUID 稳定标识独立成列");
        assertTrue(block.contains("`detected_at`"), "判定时间毫秒时间戳列");
    }

    @Test
    void tableRefColumnsShouldMatchDdlColumns() throws IOException {
        String block = tableBlock(resource("db/init/ddl.sql"));
        Set<String> ddlColumns = extractColumns(block);

        String sqlTables = Files.readString(Path.of("..", "scaffold-common", "src", "main", "java",
                "com", "acme", "scaffold", "mybatis", "dsl", "SqlTables.java"), UTF_8);
        Matcher m = Pattern.compile("new TableRef\\(\"" + TABLE + "\",([^)]*)\\)").matcher(sqlTables);
        assertTrue(m.find(), "SqlTables 必须声明 " + TABLE + " 的 TableRef 常量");
        Set<String> refColumns = new LinkedHashSet<>();
        for (String part : m.group(1).split(",")) {
            String col = part.replace("\"", "").trim();
            if (!col.isEmpty()) {
                refColumns.add(col);
            }
        }

        org.junit.jupiter.api.Assertions.assertEquals(refColumns, ddlColumns,
                "TableRef 列集必须与 DDL 列集逐列一致");
    }

    @Test
    void upgradeScriptShouldMirrorDdlAndCarryGuards() throws IOException {
        String ddlBlock = tableBlock(resource("db/init/ddl.sql"));
        String upgrade = resource("db/init/upgrade_kafka_poison_table.sql");

        assertTrue(upgrade.contains("存在性守卫"), "头部须说明守卫语义");
        assertTrue(upgrade.contains("SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.TABLES"),
                "建表必须经 information_schema 存在性守卫");
        assertTrue(upgrade.contains("PREPARE stmt FROM @ddl;") && upgrade.contains("EXECUTE stmt;")
                        && upgrade.contains("DEALLOCATE PREPARE stmt;"),
                "DDL 必须经 PREPARE/EXECUTE 执行并释放句柄");
        assertTrue(upgrade.contains("CREATE UNIQUE INDEX `uk_kafka_poison_poison_id`")
                        && upgrade.contains("CREATE INDEX `idx_kafka_poison_detected`"),
                "升级脚本必须补齐与 DDL 相同的两个索引");

        // 列集与 DDL 逐列一致（防「脚本改列、DDL 忘改」漂移）
        Matcher m = Pattern.compile("'CREATE TABLE `" + TABLE + "` \\((.*?)\\) ENGINE", Pattern.DOTALL)
                .matcher(upgrade);
        assertTrue(m.find(), "升级脚本守卫块内必须包含建表语句");
        org.junit.jupiter.api.Assertions.assertEquals(extractColumns(ddlBlock),
                extractColumns(m.group(1)), "升级脚本列集必须与 ddl.sql 逐列一致");
    }

    private static String tableBlock(String ddl) {
        Matcher m = TABLE_BLOCK.matcher(ddl);
        assertTrue(m.find(), "未找到 " + TABLE + " 建表块");
        return m.group(1);
    }

    private static Set<String> extractColumns(String block) {
        Set<String> cols = new LinkedHashSet<>();
        for (String line : block.split("\n")) {
            // 兼容升级脚本内的动态 SQL 拼接形态：行首 "|| '`" 前缀剥离后即为列定义
            String trimmed = line.trim().replaceFirst("^\\|\\| '", "");
            if (trimmed.startsWith("`")) {
                cols.add(trimmed.substring(1, trimmed.indexOf('`', 1)));
            }
        }
        assertFalse(cols.isEmpty(), "建表块必须能解析出列清单");
        return cols;
    }

    private static String resource(String path) throws IOException {
        InputStream in = KafkaPoisonTableDdlTest.class.getClassLoader().getResourceAsStream(path);
        assertNotNull(in, "测试资源不存在: " + path);
        return new String(in.readAllBytes(), UTF_8);
    }
}
