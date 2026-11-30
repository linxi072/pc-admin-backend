package com.acme.scaffold.system.smslog.domain.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 短信发送记录纯函数规则回归：号码掩码、正文摘要、筛选值归一（存/查口径同源）。 */
class SmsRecordRulesTest {

    @Test
    void maskMobileShouldMaskPhoneAndNormalizeNull() {
        assertEquals("138****8000", SmsRecordRules.maskMobile("13812348000"));
        assertEquals("138****8000", SmsRecordRules.maskMobile(" 13812348000 "), "trim 后脱敏");
        assertEquals("", SmsRecordRules.maskMobile(null));
    }

    @Test
    void maskMobilesShouldPreserveOrderAndJoinByComma() {
        assertEquals("138****8000,139****9000",
                SmsRecordRules.maskMobiles(List.of("13812348000", "13912349000")));
        assertEquals("", SmsRecordRules.maskMobiles(List.of()));
        assertEquals("", SmsRecordRules.maskMobiles(null));
    }

    @Test
    void summarizeContentShouldFoldControlCharsAndCapWithEllipsis() {
        assertEquals("a b c", SmsRecordRules.summarizeContent("  a\r\nb\t c  "));
        assertEquals("", SmsRecordRules.summarizeContent("   "));
        assertEquals("", SmsRecordRules.summarizeContent(null));
        String longText = "x".repeat(SmsRecordRules.MAX_SUMMARY_LEN + 10);
        String summarized = SmsRecordRules.summarizeContent(longText);
        assertEquals(SmsRecordRules.MAX_SUMMARY_LEN + 1, summarized.length());
        assertEquals("…", summarized.substring(summarized.length() - 1), "截断追加省略号");
    }

    @Test
    void normalizeStatusShouldAcceptTwoLifecycleCodesOnly() {
        assertEquals("SUCCESS", SmsRecordRules.normalizeStatus("success"));
        assertEquals("FAILED", SmsRecordRules.normalizeStatus(" Failed "));
        assertNull(SmsRecordRules.normalizeStatus("RETRYING"));
        assertNull(SmsRecordRules.normalizeStatus(" "));
        assertNull(SmsRecordRules.normalizeStatus(null));
    }

    @Test
    void normalizeProviderShouldMatchEnumNames() {
        assertEquals("LOG", SmsRecordRules.normalizeProvider("log"));
        assertEquals("HTTP", SmsRecordRules.normalizeProvider(" http "));
        assertNull(SmsRecordRules.normalizeProvider("aliyun"), "未知网关忽略筛选");
        assertNull(SmsRecordRules.normalizeProvider(null));
        assertNull(SmsRecordRules.normalizeProvider("  "));
    }

    @Test
    void truncateShouldDelegateToTextUtils() {
        assertEquals("abc", SmsRecordRules.truncate("abcdef", 3), "纯截断，无省略号");
        assertEquals("ab", SmsRecordRules.truncate("ab", 3), "不超长原样返回");
    }
}
