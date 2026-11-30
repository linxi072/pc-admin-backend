package com.acme.scaffold.system.notifymgmt.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 通知模板规则回归：渠道归一、变量提取、安全渲染与业务校验错误聚合。 */
class NotificationTemplateRulesTest {

    // ------------------------------------------------------------------
    // 渠道归一
    // ------------------------------------------------------------------

    @Test
    void channelNormalizationShouldMatchEnumNames() {
        assertEquals("SMS", NotificationTemplateRules.normalizeChannel("sms"));
        assertEquals("IN_APP", NotificationTemplateRules.normalizeChannel(" In_App "));
        assertNull(NotificationTemplateRules.normalizeChannel("fax"));
        assertFalse(NotificationTemplateRules.isValidChannel(null));
        assertTrue(NotificationTemplateRules.isValidChannel("EMAIL"));
    }

    // ------------------------------------------------------------------
    // 变量提取与渲染
    // ------------------------------------------------------------------

    @Test
    void extractVariablesShouldKeepOrderDedupAndIgnoreMalformed() {
        assertEquals(List.of(), NotificationTemplateRules.extractVariables(null));
        assertEquals(List.of(), NotificationTemplateRules.extractVariables("无变量正文"));
        assertEquals(List.of("name", "code"),
                NotificationTemplateRules.extractVariables("您好 ${name}，单号 ${code}"));
        assertEquals(List.of("name"),
                NotificationTemplateRules.extractVariables("${name} 再次提及 ${ name }"),
                "变量名前后空白容忍且去重保序");
        assertEquals(List.of(),
                NotificationTemplateRules.extractVariables("${1abc} ${ 无名 } ${abc-def}"),
                "数字开头/含连字符/纯空白均非法，不提取");
    }

    @Test
    void renderShouldReplaceProvidedAndKeepMissingVerbatim() {
        Map<String, String> vars = new HashMap<>();
        vars.put("name", "张三");
        assertEquals("您好 张三，单号 ${code}",
                NotificationTemplateRules.render("您好 ${name}，单号 ${code}", vars),
                "未提供变量原样保留（预览安全）");
        assertEquals("原样", NotificationTemplateRules.render("原样", null));
        assertEquals("", NotificationTemplateRules.render(null, vars));
        assertEquals("原样", NotificationTemplateRules.render("原样", Map.of()));
    }

    @Test
    void renderShouldTreatDollarAndBackslashAsLiterals() {
        Map<String, String> vars = Map.of("value", "$1\\d+");
        assertEquals("结果为 $1\\d+ 元", NotificationTemplateRules.render("结果为 ${value} 元", vars),
                "替换值经 quoteReplacement，无正则注入");
    }

    // ------------------------------------------------------------------
    // 业务校验
    // ------------------------------------------------------------------

    @Test
    void validateShouldPassWellFormedTemplate() {
        assertEquals(List.of(), NotificationTemplateRules.validate(
                "ORDER_SHIPPED", "订单发货通知", "SMS", "您的订单 ${code} 已发货"));
    }

    @Test
    void validateShouldAggregateStructuralErrors() {
        List<String> errors = NotificationTemplateRules.validate("lower", " ", "fax", "  ");
        assertEquals(4, errors.size());
        assertEquals("模板编码须以大写字母开头，仅含大写字母/数字/下划线，长度 2-64", errors.get(0));
        assertEquals("模板名称必填且不超过 100 字符", errors.get(1));
        assertTrue(errors.get(2).startsWith("渠道不合法"), "错误文案列出全部合法渠道");
        assertEquals("模板内容必填", errors.get(3));

        // 编码边界：1 位过短、65 位过长、纯数字开头非法
        assertEquals(List.of("模板编码须以大写字母开头，仅含大写字母/数字/下划线，长度 2-64"),
                NotificationTemplateRules.validate("A", "名", "SMS", "内容"));
        assertEquals(List.of("模板编码须以大写字母开头，仅含大写字母/数字/下划线，长度 2-64"),
                NotificationTemplateRules.validate("A".repeat(65), "名", "SMS", "内容"));
        assertEquals(List.of("模板编码须以大写字母开头，仅含大写字母/数字/下划线，长度 2-64"),
                NotificationTemplateRules.validate("1ABC", "名", "SMS", "内容"));

        assertEquals(List.of("模板内容不超过 4000 字符"),
                NotificationTemplateRules.validate("CODE_OK", "名", "SMS", "x".repeat(4001)));
    }
}
