package com.acme.scaffold.job.service;

import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.entity.SysJobDO;
import com.acme.scaffold.job.port.JobDagPort;
import com.acme.scaffold.job.port.JobSchedulerPort;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DAG 下游调度失败时仅做条件回滚、不覆盖管理员状态变更的回归。 */
class JobDagServiceRollbackTest {

    @Test
    void scheduleFailureUsesConditionalRollbackInsteadOfUnconditionalSetStatus() {
        FakeDagPort port = new FakeDagPort();
        JobDagService service = new JobDagService(port, new FailingScheduler());

        assertThrows(IllegalStateException.class, () -> service.triggerDownstream(1L));

        assertEquals(1, port.rollbackCalls, "失败路径须走带占位引用的条件回滚");
        assertEquals(0, port.setStatusCalls, "不得再无条件 setStatus 覆盖管理员操作");
        assertTrue(port.lastExpectedRef != null && port.lastExpectedRef.startsWith("dag-pending-"));
        assertEquals("PAUSED", port.currentStatus, "管理员暂停态不得被失败回滚复活为 WAITING");
    }

    private static final class FakeDagPort implements JobDagPort {

        private int rollbackCalls;
        private int setStatusCalls;
        private String lastExpectedRef;
        private String currentStatus = JobStatus.WAITING.name();

        @Override
        public Set<Long> allIds() {
            return Set.of(1L, 2L);
        }

        @Override
        public Optional<SysJobDO> findById(Long id) {
            return Optional.empty();
        }

        @Override
        public List<SysJobDO> findDependents(Long id) {
            SysJobDO job = new SysJobDO();
            job.setId(2L);
            job.setJobName("下游任务");
            job.setStatus(JobStatus.WAITING.name());
            job.setTriggerType("CRON");
            job.setCronExpression("0/5 * * * * ?");
            return List.of(job);
        }

        @Override
        public List<Long> dependentIds(Long id) {
            return List.of(2L);
        }

        @Override
        public Map<Long, List<Long>> dependentsMap(Set<Long> ids) {
            return Map.of(1L, List.of(2L));
        }

        @Override
        public boolean claimRunning(Long id, String schedulerRef, LocalDateTime nextFireTime) {
            // CAS 成功后管理员立即暂停该任务（状态与占位引用已改变）
            currentStatus = JobStatus.PAUSED.name();
            return true;
        }

        @Override
        public void setRunning(Long id, String schedulerRef, LocalDateTime nextFireTime) {
        }

        @Override
        public void setStatus(Long id, String status) {
            setStatusCalls++;
            currentStatus = status;
        }

        @Override
        public boolean rollbackToWaiting(Long id, String expectedSchedulerRef) {
            rollbackCalls++;
            lastExpectedRef = expectedSchedulerRef;
            // 占位引用已不再匹配：模拟被管理员接管，回滚不生效
            return false;
        }
    }

    private static final class FailingScheduler implements JobSchedulerPort {

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String scheduleCron(Long jobId, String cron) {
            throw new IllegalStateException("Quartz 注册失败");
        }

        @Override
        public String scheduleInterval(Long jobId, Duration interval) {
            throw new IllegalStateException("Quartz 注册失败");
        }

        @Override
        public String scheduleOneTime(Long jobId, Instant fireAt) {
            throw new IllegalStateException("Quartz 注册失败");
        }

        @Override
        public void cancelRecurring(String recurringRef) {
        }

        @Override
        public void cancelOneTime(String uuidRef) {
        }
    }
}
