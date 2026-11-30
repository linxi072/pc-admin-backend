package com.acme.scaffold.common.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** 导入字段校验构件回归：错误收集式范式（一次收集全部字段错误，而非抛首个异常）。 */
class ImportValidatorsTest {

    @Test
    void collectShouldGatherAllErrorsAndIgnorePasses() {
        assertEquals(List.of("e1", "e2"), ImportValidators.collect(null, "", "  ", "e1", "e2"),
                "null/空白视为通过被过滤");
        assertEquals(List.of(), ImportValidators.collect());
        assertEquals(List.of(), ImportValidators.collect((String[]) null));
        assertThrows(UnsupportedOperationException.class,
                () -> ImportValidators.collect("e1").add("x"), "返回不可变列表");
    }

    @Test
    void requiredShouldRejectBlankOrNull() {
        assertEquals("「字典类型」不能为空", ImportValidators.required(" ", "字典类型"));
        assertEquals("「字典类型」不能为空", ImportValidators.required(null, "字典类型"));
        assertNull(ImportValidators.required("ACME", "字典类型"));
    }

    @Test
    void maxLengthShouldCountCharsAndTolerateNull() {
        assertNull(ImportValidators.maxLength(null, "备注", 10));
        assertNull(ImportValidators.maxLength("正好十个字符!", "备注", 10));
        assertEquals("「备注」长度不能超过 10 个字符（当前 12 个）",
                ImportValidators.maxLength("x".repeat(12), "备注", 10), "错误信息附当前长度");
    }

    @Test
    void integerRangeShouldCoverOptionalParseAndBoundaries() {
        assertNull(ImportValidators.integerRange(" 42 ", "排序", 1, 100, true), "trim 后解析");
        assertNull(ImportValidators.integerRange("1", "排序", 1, 100, false));
        assertNull(ImportValidators.integerRange("100", "排序", 1, 100, false), "闭区间上界");
        assertNull(ImportValidators.integerRange(null, "排序", 1, 100, true), "可空字段空白通过");
        assertEquals("「排序」不能为空", ImportValidators.integerRange(null, "排序", 1, 100, false));
        assertEquals("「排序」必须为整数", ImportValidators.integerRange("abc", "排序", 1, 100, true));
        assertEquals("「排序」必须在 1 ~ 100 之间", ImportValidators.integerRange("101", "排序", 1, 100, true));
    }

    @Test
    void oneOfShouldMatchCaseInsensitivelyAndListAllowed() {
        assertNull(ImportValidators.oneOf(" ENABLED ", "状态", true, "ENABLED", "DISABLED"));
        assertNull(ImportValidators.oneOf("enabled", "状态", false, "ENABLED", "DISABLED"));
        assertNull(ImportValidators.oneOf(null, "状态", true, "ENABLED"));
        assertEquals("「状态」不能为空", ImportValidators.oneOf(null, "状态", false, "ENABLED"));
        assertEquals("「状态」取值必须为 ENABLED / DISABLED",
                ImportValidators.oneOf("FROZEN", "状态", true, "ENABLED", "DISABLED"));
    }

    @Test
    void matchesShouldRequireFullMatchAndAppendHint() {
        Pattern code = Pattern.compile("[A-Z][A-Z0-9_]{2,}");
        assertNull(ImportValidators.matches("ABC_1", "编码", code, false, null));
        assertNull(ImportValidators.matches(" ABC_1 ", "编码", code, true, null), "trim 后整体匹配");
        assertNull(ImportValidators.matches(null, "编码", code, true, "大写字母开头"));
        assertEquals("「编码」不能为空", ImportValidators.matches(null, "编码", code, false, null));
        assertEquals("「编码」格式不合法（大写字母开头）",
                ImportValidators.matches("abc", "编码", code, false, "大写字母开头"));
        assertEquals("「编码」格式不合法",
                ImportValidators.matches("abc", "编码", code, false, "  "), "空白 hint 不拼接");
    }
}
