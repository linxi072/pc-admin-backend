package com.acme.scaffold.job.domain;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.exception.BusinessException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 定时任务参数校验回归：CRON/SIMPLE/ONE_TIME 三触发类型分支与参数 JSON 防御。 */
class JobValidatorTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private static void validCronTask(String cron, String paramsJson) {
        JobValidator.validate("每日报表", "reportJob", JobTriggerType.CRON,
                cron, null, null, null, paramsJson, NOW);
    }

    @Test
    void commonFieldsShouldBeGuardedFirst() {
        assertEquals("任务名称不能为空", assertThrows(BusinessException.class,
                () -> JobValidator.validate(" ", "k", JobTriggerType.CRON,
                        "0 0 * * *", null, null, null, null, NOW)).getMessage());
        assertEquals("任务名称长度不能超过 128 个字符", assertThrows(BusinessException.class,
                () -> JobValidator.validate("x".repeat(129), "k", JobTriggerType.CRON,
                        "0 0 * * *", null, null, null, null, NOW)).getMessage());
        assertEquals("处理器（taskKey）不能为空", assertThrows(BusinessException.class,
                () -> JobValidator.validate("任务", " ", JobTriggerType.CRON,
                        "0 0 * * *", null, null, null, null, NOW)).getMessage());
        assertEquals("触发类型不能为空", assertThrows(BusinessException.class,
                () -> JobValidator.validate("任务", "k", null,
                        "0 0 * * *", null, null, null, null, NOW)).getMessage());
    }

    @Test
    void cronBranchShouldReuseQuartzParser() {
        assertDoesNotThrow(() -> validCronTask("0 0 * * *", null), "业务侧 5 段分钟精度");
        assertEquals("请填写 cron 表达式", assertThrows(BusinessException.class,
                () -> validCronTask("  ", null)).getMessage());
        assertTrue(assertThrows(BusinessException.class,
                () -> validCronTask("not a cron", null)).getMessage()
                .startsWith("cron 表达式非法："), "复用调度引擎解析器，校验通过即可被调度");
    }

    @Test
    void parseCronShouldReturnQuartzExpression() {
        assertTrue(JobValidator.parseCron("0 0 * * *") instanceof org.quartz.CronExpression);
        assertTrue(assertThrows(BusinessException.class,
                () -> JobValidator.parseCron("bad cron")).getMessage()
                .startsWith("cron 表达式非法："));
    }

    @Test
    void simpleBranchShouldEnforcePositiveIntervalAndFloor() {
        assertDoesNotThrow(() -> JobValidator.validate("轮询", "pollJob", JobTriggerType.SIMPLE,
                null, 10, JobIntervalUnit.SECONDS, null, null, NOW), "恰为 5 秒下界之上");
        assertEquals("执行间隔必须为正整数", assertThrows(BusinessException.class,
                () -> JobValidator.validate("轮询", "pollJob", JobTriggerType.SIMPLE,
                        null, 0, JobIntervalUnit.SECONDS, null, null, NOW)).getMessage());
        assertEquals("执行间隔单位不能为空", assertThrows(BusinessException.class,
                () -> JobValidator.validate("轮询", "pollJob", JobTriggerType.SIMPLE,
                        null, 10, null, null, null, NOW)).getMessage());
        assertEquals("执行间隔不能小于 5 秒", assertThrows(BusinessException.class,
                () -> JobValidator.validate("轮询", "pollJob", JobTriggerType.SIMPLE,
                        null, 3, JobIntervalUnit.SECONDS, null, null, NOW)).getMessage());
    }

    @Test
    void oneTimeBranchShouldRequireFutureInstant() {
        assertDoesNotThrow(() -> JobValidator.validate("发布", "publishJob", JobTriggerType.ONE_TIME,
                null, null, null, NOW.plusSeconds(60), null, NOW));
        assertEquals("单次执行时间不能为空", assertThrows(BusinessException.class,
                () -> JobValidator.validate("发布", "publishJob", JobTriggerType.ONE_TIME,
                        null, null, null, null, null, NOW)).getMessage());
        assertEquals("单次执行时间必须晚于当前时间", assertThrows(BusinessException.class,
                () -> JobValidator.validate("发布", "publishJob", JobTriggerType.ONE_TIME,
                        null, null, null, NOW, null, NOW)).getMessage());
    }

    @Test
    void paramsShouldBeBoundedAndValidJson() {
        assertDoesNotThrow(() -> validCronTask("0 0 * * *", "{\"k\":1}"), "合法 JSON");
        assertDoesNotThrow(() -> validCronTask("0 0 * * *", null), "空白视为未配置");
        assertEquals("任务参数必须是合法的 JSON 字符串", assertThrows(BusinessException.class,
                () -> validCronTask("0 0 * * *", "{not-json")).getMessage());
        assertEquals("任务参数长度不能超过 2048 个字符", assertThrows(BusinessException.class,
                () -> validCronTask("0 0 * * *", "{\"k\":\"" + "x".repeat(2100) + "\"}")).getMessage());
    }
}
