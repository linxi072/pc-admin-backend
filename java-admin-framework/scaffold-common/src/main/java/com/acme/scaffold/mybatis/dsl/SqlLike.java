package com.acme.scaffold.mybatis.dsl;

/**
 * 模糊查询模式构造：把用户输入中的 {@code \ / % / _} 转义为字面量，
 * 仅保留首尾通配，避免搜索词被当作 SQL LIKE 通配符放大扫描范围或误匹配。
 *
 * <p>与 {@link Field#like(Object, char)} 搭配使用，转义符固定为反斜杠；
 * MySQL 的 {@code LIKE ... ESCAPE '\'} 按反斜杠解释后续字符。</p>
 */
public final class SqlLike {

    public static final char ESCAPE = '\\';

    private SqlLike() {
    }

    /** 转义原始关键词中的 LIKE 元字符（不含首尾 %）。 */
    public static String escape(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** 构造「包含关键词」的 LIKE 模式（首尾 %，中间字面量转义）。 */
    public static String contains(String raw) {
        return "%" + escape(raw) + "%";
    }
}
