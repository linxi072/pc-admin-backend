package com.acme.scaffold.common.sensitive;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 脱敏器单测（V1.1.0 测试覆盖重建立项：scaffold-common 批次）。
 * 覆盖统一分派入口 mask 与各策略的典型/边界形态。
 */
class SensitiveMaskerTest {

    @Test
    void maskPhoneShouldKeepHead3AndTail4() {
        assertEquals("138****1234", SensitiveMasker.maskPhone("13812341234"));
    }

    @Test
    void maskPhoneShouldReturnOriginalForNonPhone() {
        assertEquals("not-a-phone", SensitiveMasker.maskPhone("not-a-phone"));
        assertNull(SensitiveMasker.maskPhone(null));
    }

    @Test
    void maskEmailShouldKeepHeadAndDomain() {
        assertEquals("z***@example.com", SensitiveMasker.maskEmail("zhangsan@example.com"));
        assertEquals("plain", SensitiveMasker.maskEmail("plain"));
    }

    @Test
    void maskIdCardShouldKeepLast4() {
        assertEquals("**************1234", SensitiveMasker.maskIdCard("110101199001011234"));
        assertEquals("**************X234", SensitiveMasker.maskIdCard("11010119900101X234"));
    }

    @Test
    void maskBankCardShouldKeepLast4WithEqualStars() {
        assertEquals("************1234", SensitiveMasker.maskBankCard("622260026561234".substring(0, 16 - 4) + "1234"));
    }

    @Test
    void maskNameShouldKeepFirstCharOnly() {
        assertEquals("张**", SensitiveMasker.maskName("张三丰"));
        assertEquals("张", SensitiveMasker.maskName("张"));
    }

    @Test
    void maskAddressShouldKeepPrefix6() {
        assertEquals("北京市海淀区****", SensitiveMasker.maskAddress("北京市海淀区中关村大街1号"));
        assertEquals("短地址", SensitiveMasker.maskAddress("短地址"));
    }

    @Test
    void maskIpShouldKeepTwoSegments() {
        assertEquals("192.168.*.*", SensitiveMasker.maskIp("192.168.1.10"));
        assertEquals("******", SensitiveMasker.maskIp("unknown"));
        assertEquals("******", SensitiveMasker.maskIp("2001:db8::1"));
    }

    @Test
    void dispatchShouldHonorType() {
        assertEquals("138****1234", SensitiveMasker.mask("13812341234", SensitiveType.MOBILE));
        assertEquals("raw", SensitiveMasker.mask("raw", SensitiveType.NONE));
        assertSame(null, SensitiveMasker.mask(null, SensitiveType.MOBILE));
        assertEquals("raw", SensitiveMasker.mask("raw", null));
    }

    @Test
    void maskSummaryShouldEraseCredentialValues() {
        String out = SensitiveMasker.maskSummary("{\"password\":\"P@ssw0rd1\",\"name\":\"tom\"}");
        org.junit.jupiter.api.Assertions.assertFalse(out.contains("P@ssw0rd1"));
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("******"));
    }

    @Test
    void maskSummaryShouldMaskPhoneAndEmailInFreeText() {
        String out = SensitiveMasker.maskSummary("联系 13912345678 或 tom@example.com");
        org.junit.jupiter.api.Assertions.assertFalse(out.contains("13912345678"));
        org.junit.jupiter.api.Assertions.assertFalse(out.contains("tom@example.com"));
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("139****5678"));
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("t***@example.com"));
    }

    @Test
    void maskSummaryShouldBeIdempotentAndSafeForBlank() {
        assertEquals("", SensitiveMasker.maskSummary(""));
        assertEquals("   ", SensitiveMasker.maskSummary("   "));
        assertNull(SensitiveMasker.maskSummary(null));
        String once = SensitiveMasker.maskSummary("hi 13812341234");
        assertEquals(once, SensitiveMasker.maskSummary(once));
    }

    @Test
    void maskSummaryShouldMaskFormStyleCredentialKeyValue() {
        String out = SensitiveMasker.maskSummary("username=tom&password=P@ssw0rd1&next=/home");
        org.junit.jupiter.api.Assertions.assertFalse(out.contains("P@ssw0rd1"));
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("******"));
        // 非凭证字段必须保留
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("username=tom"));
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("next=/home"));
    }

    @Test
    void maskSummaryShouldMaskBearerToken() {
        String out = SensitiveMasker.maskSummary("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig");
        org.junit.jupiter.api.Assertions.assertFalse(out.contains("eyJhbGciOiJIUzI1NiJ9"));
    }

    @Test
    void maskSummaryShouldMaskArrayAndObjectCredentialValues() {
        String arr = SensitiveMasker.maskSummary("{\"secret\":[1,2,3]}");
        org.junit.jupiter.api.Assertions.assertFalse(arr.contains("1,2,3"));
        String obj = SensitiveMasker.maskSummary("{\"token\":{\"a\":\"b\"}}");
        org.junit.jupiter.api.Assertions.assertFalse(obj.contains("\"b\""));
        String nested = SensitiveMasker.maskSummary(
                "{\"token\":{\"a\":[{\"b\":\"nested-secret\"}]},\"name\":\"tom\"}");
        org.junit.jupiter.api.Assertions.assertFalse(nested.contains("nested-secret"));
        org.junit.jupiter.api.Assertions.assertTrue(nested.contains("\"name\":\"tom\""));
        String bracketsInString = SensitiveMasker.maskSummary("{\"secret\":{\"x\":\"]}\\\"\"},\"ok\":1}");
        org.junit.jupiter.api.Assertions.assertTrue(bracketsInString.endsWith(",\"ok\":1}"));
    }

    @Test
    void maskSummaryShouldMaskBankCardAndIpv4() {
        String card = SensitiveMasker.maskSummary("卡号 6222020202021234");
        org.junit.jupiter.api.Assertions.assertFalse(card.contains("6222020202021234"));
        String ip = SensitiveMasker.maskSummary("来源 192.168.1.10");
        org.junit.jupiter.api.Assertions.assertFalse(ip.contains("192.168.1.10"));
        org.junit.jupiter.api.Assertions.assertTrue(ip.contains("192.168.*.*"));
    }

    @Test
    void maskSummaryShouldNotMaskSnowflakeIdAsBankCard() {
        String id = "1987654321234567890";
        String out = SensitiveMasker.maskSummary("{\"userId\":\"" + id + "\"}");
        org.junit.jupiter.api.Assertions.assertTrue(out.contains(id), "18 位雪花 ID 不应被误判为银行卡打码");
        String visa = SensitiveMasker.maskSummary("卡号 4111111111111111");
        org.junit.jupiter.api.Assertions.assertFalse(visa.contains("4111111111111111"));
        org.junit.jupiter.api.Assertions.assertTrue(visa.contains("1111"));
        String idCard = SensitiveMasker.maskSummary("证件 110101199001011234");
        org.junit.jupiter.api.Assertions.assertFalse(idCard.contains("110101199001011234"));
        org.junit.jupiter.api.Assertions.assertTrue(idCard.contains("**************1234"));
    }

    @Test
    void maskSummaryShouldNotTruncateScientificNotation() {
        // 原实现会把 1e5 的前缀 1 替换掉，残留 e5 破坏文本
        String out = SensitiveMasker.maskSummary("{\"count\":1e5}");
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("e5"));
    }

    @Test
    void maskSummaryShouldHandleNestedCredentialKeysWithoutIndexOutOfBounds() {
        String nestedString = SensitiveMasker.maskSummary("{\"password\":\"{\\\"token\\\":\\\"abc\\\"}\",\"name\":\"tom\"}");
        org.junit.jupiter.api.Assertions.assertFalse(nestedString.contains("abc"));
        org.junit.jupiter.api.Assertions.assertTrue(nestedString.contains("\"name\":\"tom\""));

        String nestedObject = SensitiveMasker.maskSummary("{\"token\":{\"password\":\"secret\"},\"name\":\"tom\"}");
        org.junit.jupiter.api.Assertions.assertFalse(nestedObject.contains("secret"));
        org.junit.jupiter.api.Assertions.assertTrue(nestedObject.contains("\"name\":\"tom\""));

        String nestedForm = SensitiveMasker.maskSummary("password=token=abc&name=tom");
        org.junit.jupiter.api.Assertions.assertFalse(nestedForm.contains("abc"));
        org.junit.jupiter.api.Assertions.assertTrue(nestedForm.contains("name=tom"));
    }
}
