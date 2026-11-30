package com.acme.scaffold.system.notification.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.exception.BusinessException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 短信渠道纯函数规则回归：号码归一校验、签名净化拼接、群发上限与草稿组装。 */
class SmsRulesTest {

    @Test
    void mobileNormalizationShouldTolerateCountryPrefixAndSeparators() {
        assertEquals("13812348000", SmsRules.normalizeMobile("+86 138-1234-8000"));
        assertEquals("13812348000", SmsRules.normalizeMobile("8613812348000"));
        assertEquals("13812348000", SmsRules.normalizeMobile(" 13812348000 "));
        assertNull(SmsRules.normalizeMobile("12345678901"), "第二位 2 不合法");
        assertNull(SmsRules.normalizeMobile("1381234000"), "10 位非法");
        assertFalse(SmsRules.isValidMobile(null));
        assertTrue(SmsRules.isValidMobile("+8613812348000"));
    }

    @Test
    void normalizeMobilesShouldDedupKeepOrderAndRejectInvalid() {
        assertEquals(List.of("13812348000", "13912349000"),
                SmsRules.normalizeMobiles(List.of("138-1234-8000", " ", "+8613912349000", "13812348000")));

        BusinessException empty = assertThrows(BusinessException.class,
                () -> SmsRules.normalizeMobiles(Arrays.asList(" ", null)));
        assertEquals("短信接收手机号不能为空", empty.getMessage());

        BusinessException invalid = assertThrows(BusinessException.class,
                () -> SmsRules.normalizeMobiles(List.of("13812348000", "12345")));
        assertEquals("手机号格式非法: 12345", invalid.getMessage());

        List<String> overLimit = new ArrayList<>();
        for (int i = 0; i < SmsRules.MAX_MOBILES + 1; i++) {
            overLimit.add("1381234%04d".formatted(i));
        }
        BusinessException limit = assertThrows(BusinessException.class,
                () -> SmsRules.normalizeMobiles(overLimit));
        assertTrue(limit.getMessage().contains("超过单次上限 " + SmsRules.MAX_MOBILES));
    }

    @Test
    void signatureShouldBeSanitizedBracketedAndCapped() {
        assertEquals("正文", SmsRules.appendSignature("正文", null));
        assertEquals("正文", SmsRules.appendSignature("正文", "  "));
        assertEquals("【Acme】正文", SmsRules.appendSignature("正文", "【Acme】"));
        assertEquals("【ACme】正文", SmsRules.appendSignature("正文", "A\r\nC\tme "), "控制符须剔除");
        String longSign = "S".repeat(64);
        String signed = SmsRules.appendSignature("正文", longSign);
        assertTrue(signed.startsWith("【"), "签名截断须保留完整括号形态");
        assertEquals(SmsRules.MAX_SIGNATURE_LEN, signed.indexOf('】') + 1);
    }

    @Test
    void validateAndNormalizeShouldGuardContentAndLength() {
        SmsRules.SmsDraft draft = SmsRules.validateAndNormalize(
                List.of("+86 138-1234-8000"), "验证码 123456", "Acme");
        assertEquals(List.of("13812348000"), draft.mobiles());
        assertEquals("【Acme】验证码 123456", draft.content());

        BusinessException blank = assertThrows(BusinessException.class,
                () -> SmsRules.validateAndNormalize(List.of("13812348000"), "  ", null));
        assertEquals("短信内容不能为空", blank.getMessage());

        String longContent = "x".repeat(SmsRules.MAX_CONTENT_LEN + 1);
        BusinessException over = assertThrows(BusinessException.class,
                () -> SmsRules.validateAndNormalize(List.of("13812348000"), longContent, null));
        assertTrue(over.getMessage().contains("短信内容超过长度上限 " + SmsRules.MAX_CONTENT_LEN));

        BusinessException overSigned = assertThrows(BusinessException.class,
                () -> SmsRules.validateAndNormalize(List.of("13812348000"), "x".repeat(495), "签名超长计费示例"));
        assertTrue(overSigned.getMessage().contains("短信内容（含签名）超过长度上限"));
    }
}
