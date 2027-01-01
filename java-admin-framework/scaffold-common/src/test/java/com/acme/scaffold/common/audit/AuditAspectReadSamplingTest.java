package com.acme.scaffold.common.audit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 读审计采样判定边界回归（纯函数，不依赖 Spring 容器）。 */
class AuditAspectReadSamplingTest {

    @Test
    void rejectsNonPositiveAndNonFiniteRates() {
        assertFalse(AuditAspect.shouldSampleRead(0.0, 0.0));
        assertFalse(AuditAspect.shouldSampleRead(-0.1, 0.0));
        assertFalse(AuditAspect.shouldSampleRead(Double.NaN, 0.0));
        assertFalse(AuditAspect.shouldSampleRead(Double.POSITIVE_INFINITY, 0.0));
    }

    @Test
    void samplesByHalfOpenBoundary() {
        assertTrue(AuditAspect.shouldSampleRead(0.1, 0.0));
        assertTrue(AuditAspect.shouldSampleRead(0.1, 0.0999));
        assertFalse(AuditAspect.shouldSampleRead(0.1, 0.1));
        assertFalse(AuditAspect.shouldSampleRead(0.1, 0.9999));

        assertTrue(AuditAspect.shouldSampleRead(1.0, 0.9999));
        assertTrue(AuditAspect.shouldSampleRead(2.0, 0.9999), "超过 1 的配置应按全量采样处理");
    }
}
