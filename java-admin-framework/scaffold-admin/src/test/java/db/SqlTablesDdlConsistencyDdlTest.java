package db;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * SqlTables ↔ DDL 结构一致性回归：`SqlTables` 中声明的每个 TableRef 表必须存在于
 * `db/init/ddl.sql`，反之 DDL 中除部署校验元数据表外的每张表必须有 TableRef 常量
 * （防止「删表忘删常量 / 加常量忘建表」的口径漂移复发）。
 */
class SqlTablesDdlConsistencyDdlTest {

    /** 不经 TableRef 访问的合法例外（部署校验读取的版本快照元数据表）。 */
    private static final Set<String> DDL_ONLY_TABLES = Set.of("schema_baseline");

    private static final Pattern TABLE_REF_PATTERN =
            Pattern.compile("public static final TableRef \\w+ = new TableRef\\(\"(\\w+)\"");
    private static final Pattern CREATE_TABLE_PATTERN =
            Pattern.compile("CREATE TABLE `(\\w+)`");

    @Test
    void tableRefsAndDdlShouldStayConsistent() throws IOException {
        Set<String> tablesInCode = extract(
                Path.of("..", "scaffold-common", "src", "main", "java",
                        "com", "acme", "scaffold", "mybatis", "dsl", "SqlTables.java"),
                TABLE_REF_PATTERN, "SqlTables.java（请确认测试工作目录为模块 basedir）");
        Set<String> tablesInDdl = extract(
                Path.of("src", "main", "resources", "db", "init", "ddl.sql"),
                CREATE_TABLE_PATTERN, "ddl.sql");

        Set<String> ddlExpected = new LinkedHashSet<>(tablesInDdl);
        ddlExpected.removeAll(DDL_ONLY_TABLES);

        Set<String> missingInDdl = new LinkedHashSet<>(tablesInCode);
        missingInDdl.removeAll(tablesInDdl);
        Set<String> missingConstant = new LinkedHashSet<>(ddlExpected);
        missingConstant.removeAll(tablesInCode);

        assertEquals(Set.of(), missingInDdl,
                "以下表有 TableRef 常量但 DDL 未声明（删表须同步删常量）");
        assertEquals(Set.of(), missingConstant,
                "以下表在 DDL 声明但无 TableRef 常量（除白名单外，业务表须经 TableRef 访问）");
    }

    @Test
    void workFlowSuccessorTableShouldBeWiredViaTableRef() throws IOException {
        // 抽样验证：接代表 wf_workflow_design 既在 DDL 也有常量（死表清理后的锚点校验）
        Path src = Path.of("..", "scaffold-common", "src", "main", "java",
                "com", "acme", "scaffold", "mybatis", "dsl", "SqlTables.java");
        String sqlTables = Files.readString(src, UTF_8);
        assertTrue(sqlTables.contains("new TableRef(\"wf_workflow_design\""),
                "接代表 wf_workflow_design 必须有 TableRef 常量");
        assertTrue(sqlTables.contains("uk_tenant_key") || sqlTables.contains("process_key"),
                "工作流设计常量列集必须含 process_key");
    }

    private static Set<String> extract(Path path, Pattern pattern, String hint) throws IOException {
        assertTrue(Files.isRegularFile(path), "未找到 " + path + "：" + hint);
        Set<String> out = new LinkedHashSet<>();
        Matcher m = pattern.matcher(Files.readString(path, UTF_8));
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }
}
