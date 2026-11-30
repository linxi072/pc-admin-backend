package com.acme.scaffold.common.messaging.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 消息信封规则回归：seq 补洞判定、幂等去重与水位单调推进（设计稿 §3.6/§4.6）。 */
class EnvelopeRulesTest {

    @Test
    void gapAfterShouldCountMissingMessages() {
        assertEquals(0, EnvelopeRules.gapAfter(0, 1), "首条消息连续无空洞");
        assertEquals(2, EnvelopeRules.gapAfter(0, 3), "首条即空洞须补 2 条");
        assertEquals(0, EnvelopeRules.gapAfter(5, 6), "连续不补洞");
        assertEquals(2, EnvelopeRules.gapAfter(5, 8), "中间缺失 2 条");
    }

    @Test
    void gapAfterShouldTreatDuplicatesAsNoGap() {
        assertEquals(0, EnvelopeRules.gapAfter(5, 5), "重复：幂等丢弃而非补洞");
        assertEquals(0, EnvelopeRules.gapAfter(5, 3), "滞后：不视为空洞");
    }

    @Test
    void isDuplicateShouldDetectRepeatedOrLaggedSeq() {
        assertTrue(EnvelopeRules.isDuplicate(5, 5));
        assertTrue(EnvelopeRules.isDuplicate(5, 3));
        assertFalse(EnvelopeRules.isDuplicate(5, 6));
    }

    @Test
    void advanceWatermarkShouldBeMonotonicNonDecreasing() {
        assertEquals(7, EnvelopeRules.advanceWatermark(5, 7));
        assertEquals(5, EnvelopeRules.advanceWatermark(5, 3), "滞后 seq 不得回退水位");
        assertEquals(5, EnvelopeRules.advanceWatermark(5, 5));
        assertEquals(0, EnvelopeRules.advanceWatermark(0, 0));
    }
}
