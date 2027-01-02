package com.acme.scaffold.job.service;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.job.domain.JobDagRules;
import com.acme.scaffold.job.domain.JobIntervalUnit;
import com.acme.scaffold.job.domain.JobNextFire;
import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.domain.JobTriggerType;
import com.acme.scaffold.job.entity.SysJobDO;
import com.acme.scaffold.job.port.JobDagPort;
import com.acme.scaffold.job.port.JobSchedulerPort;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * 任务依赖编排（DAG）编排服务：基于 {@code sys_job.depends_on} 表达的有向无环依赖，
 * 在「上游任务成功执行」事件驱动下，自动触发就绪（依赖全部满足）的下游任务。
 *
 * <p><b>语义</b>：任务 A 依赖 B 表示「B 至少成功执行一次后，才触发 A」。依赖不满足时 A 处于
 * {@link JobStatus#WAITING} 且不被自身调度；上游成功事件到达后由 {@link #onJobSuccess} 即时触发就绪的下游。
 *
 * <p><b>设计边界</b>：
 * <ul>
 *   <li>不持有调度细节——依赖图由 {@link JobDagPort} 提供；</li>
 *   <li>即时触发复用 {@link JobSchedulerPort}（按上游任务自身的触发类型注册：CRON/SIMPLE 注册周期，
 *       ONE_TIME 注册一次性），触发后由 {@link JobExecutor} 照常执行并回写状态；</li>
 *   <li>仅对 {@code WAITING} 态的下游触发，已运行/暂停的下游不会被重复调度，保证幂等；</li>
 *   <li>依赖「至少成功一次」以 {@code success_runs > 0} 或终态 {@code COMPLETED} 判定，
 *       因此依赖周期任务时「其首次成功」即可驱动下游，无需等待其结束。</li>
 * </ul>
 */
@Slf4j
@Service
public class JobDagService {

    private static final ZoneId ZONE = ZoneId.systemDefault();

    private final JobDagPort dagPort;
    private final JobSchedulerPort schedulerPort;

    /**
     * 构造器注入。
     *
     * <p><b>循环依赖打破点</b>：本服务与 {@code QuartzSchedulerPort} 存在构造期环
     * （{@code QuartzSchedulerPort → JobExecutor(JobInvoker) → JobDagService → JobSchedulerPort(=QuartzSchedulerPort)}）。
     * {@code schedulerPort} 仅在运行期（{@link #onJobSuccess}/{@link #triggerDownstream} → {@code triggerReady}）调用，
     * 构造期内不触碰，故对其标注 {@link Lazy} 注入代理即可安全解环，无需启用
     * {@code spring.main.allow-circular-references}。
     */
    public JobDagService(JobDagPort dagPort, @Lazy JobSchedulerPort schedulerPort) {
        this.dagPort = dagPort;
        this.schedulerPort = schedulerPort;
    }

    /**
     * 某任务成功执行后，驱动其就绪的依赖方（下游）即时触发。
     * 幂等：仅对 {@code WAITING} 且依赖全部满足者触发；无下游或下游未就绪则空操作。
     */
    public void onJobSuccess(Long jobId) {
        List<SysJobDO> dependents = dagPort.findDependents(jobId);
        for (SysJobDO dep : dependents) {
            if (!JobStatus.WAITING.name().equals(dep.getStatus()) || !isReady(dep)) {
                continue;
            }
            try {
                triggerReady(dep);
            } catch (RuntimeException ex) {
                // 单个下游调度失败不得中断其余就绪下游；失败行已由 triggerReady 条件回滚为 WAITING
                log.error("驱动就绪下游任务失败 upstreamId={} downstreamId={}", jobId, dep.getId(), ex);
            }
        }
    }

    /**
     * 周期兜底：扫描 WAITING 且前置依赖已全部满足的任务并即时触发，
     * 补齐「一次性上游成功但 afterCommit 事件丢失 / 连续重试仍失败」导致的下游永久挂起。
     * 返回本轮实际触发的下游数量；单条异常隔离，不影响其余任务。
     */
    public int reconcileReadyWaiting() {
        List<SysJobDO> waiting = dagPort.findWaiting();
        int triggered = 0;
        for (SysJobDO job : waiting) {
            if (!JobStatus.WAITING.name().equals(job.getStatus()) || !isReady(job)) {
                continue;
            }
            try {
                if (triggerReady(job)) {
                    triggered++;
                }
            } catch (RuntimeException ex) {
                log.warn("周期兜底驱动就绪下游任务失败 jobId={}", job.getId(), ex);
            }
        }
        return triggered;
    }

    /** 手动触发某任务的所有就绪下游（Admin 主动操作）。返回实际触发的下游数量。 */
    public int triggerDownstream(Long id) {
        List<SysJobDO> dependents = dagPort.findDependents(id);
        int count = 0;
        for (SysJobDO dep : dependents) {
            if (JobStatus.WAITING.name().equals(dep.getStatus()) && isReady(dep)) {
                if (triggerReady(dep)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** 某任务的下游依赖 ID 列表（用于详情/列表展示）。 */
    public List<Long> dependentsOf(Long id) {
        return dagPort.dependentIds(id);
    }

    /** 批量返回「任务ID → 下游依赖ID列表」。 */
    public Map<Long, List<Long>> dependentsMap(Set<Long> ids) {
        return dagPort.dependentsMap(ids);
    }

    /** 删除守卫：若存在其他任务依赖本任务，拒绝删除（避免悬空依赖）。 */
    public void assertNoDependents(Long id) {
        List<Long> dependents = dagPort.dependentIds(id);
        if (!dependents.isEmpty()) {
            throw BusinessException.badRequest("该任务被其他任务依赖，无法删除，请先解除依赖: " + dependents);
        }
    }

    /** 将任务置为 {@link JobStatus#WAITING}（精确写，不触碰其他列）。 */
    public void setWaiting(Long id) {
        dagPort.setStatus(id, JobStatus.WAITING.name());
    }

    /**
     * 判断任务是否可启动：无依赖 → 永远可启动；有依赖 → 要求每个依赖均已至少成功执行一次
     * （{@link JobStatus#COMPLETED} 或 {@code success_runs > 0}）。
     */
    public boolean isReady(Long id) {
        return dagPort.findById(id).map(this::isReady).orElse(false);
    }

    private boolean isReady(SysJobDO job) {
        List<Long> deps = JobDagRules.parseDependsOn(job.getDependsOn());
        if (deps.isEmpty()) {
            return true;
        }
        for (Long dep : deps) {
            Optional<SysJobDO> d = dagPort.findById(dep);
            if (d.isEmpty()) {
                continue; // 上游已删除 → 视为已满足（避免悬空边永久阻塞）
            }
            SysJobDO depJob = d.get();
            boolean satisfied = JobStatus.COMPLETED.name().equals(depJob.getStatus())
                    || (depJob.getSuccessRuns() != null && depJob.getSuccessRuns() > 0);
            if (!satisfied) {
                return false;
            }
        }
        return true;
    }

    /** 编辑依赖时的校验：存在性 + 环检测（自依赖由 {@link JobDagRules} 内部拦截）。 */
    public void validateDependencyEdit(Long selfId, List<Long> newDeps) {
        Set<Long> allIds = dagPort.allIds();
        JobDagRules.validateDependencies(selfId, newDeps, allIds);
        if (newDeps == null || newDeps.isEmpty()) {
            return;
        }
        Function<Long, List<Long>> depsOf = candidate -> {
            // 新建任务时 selfId 为 null；用 Objects.equals 避免 candidate 为 null 时 NPE
            if (java.util.Objects.equals(candidate, selfId)) {
                return JobDagRules.dedupe(newDeps);
            }
            return dagPort.findById(candidate)
                    .map(j -> JobDagRules.parseDependsOn(j.getDependsOn()))
                    .orElse(List.of());
        };
        if (JobDagRules.hasCycle(selfId, depsOf)) {
            throw BusinessException.badRequest("依赖配置存在环，无法保存");
        }
    }

    /** 将 WAITING 任务翻为 RUNNING 并按其触发类型注册调度（即时触发）。 */
    private boolean triggerReady(SysJobDO job) {
        if (!JobStatus.WAITING.name().equals(job.getStatus()) || !schedulerPort.available()) {
            return false;
        }
        JobTriggerType type = JobService.triggerTypeOrNull(job.getTriggerType());
        if (type == null) {
            return false;
        }
        Instant now = Instant.now();
        Instant nextFire;
        switch (type) {
            case CRON -> nextFire = JobNextFire.compute(type, job.getCronExpression(), null, null,
                    null, null, now, ZONE);
            case SIMPLE -> {
                JobIntervalUnit unit = JobService.intervalUnitOrNull(job.getIntervalUnit());
                if (unit == null || job.getIntervalValue() == null || job.getIntervalValue() <= 0) {
                    return false;
                }
                nextFire = JobNextFire.compute(type, null, job.getIntervalValue(), unit,
                        null, toInstant(job.getLastFireTime()), now, ZONE);
            }
            case ONE_TIME -> nextFire = now.plusSeconds(2);
            default -> {
                return false;
            }
        }
        // 先以 WAITING→RUNNING 原子 CAS 抢占触发权，再注册调度：并发上游仅胜出者注册，
        // 避免重复注册孤儿 Quartz 触发器或覆盖管理员刚设置的 PAUSED 状态
        String pendingRef = "dag-pending-" + UUID.randomUUID();
        if (!dagPort.claimRunning(job.getId(), pendingRef, LocalDateTime.ofInstant(nextFire, ZONE))) {
            return false;
        }
        String ref;
        try {
            ref = switch (type) {
                case CRON -> schedulerPort.scheduleCron(job.getId(), job.getCronExpression());
                case SIMPLE -> schedulerPort.scheduleInterval(job.getId(),
                        JobService.intervalUnitOrNull(job.getIntervalUnit())
                                .toDuration(job.getIntervalValue()));
                case ONE_TIME -> schedulerPort.scheduleOneTime(job.getId(), nextFire);
                default -> throw new IllegalStateException("unsupported trigger type: " + type);
            };
        } catch (RuntimeException ex) {
            boolean rolledBack = dagPort.rollbackToWaiting(job.getId(), pendingRef);
            log.warn("依赖触发下游任务调度注册失败，条件回滚={} id={} type={}",
                    rolledBack, job.getId(), type, ex);
            throw ex;
        }
        try {
            dagPort.setRunning(job.getId(), ref, LocalDateTime.ofInstant(nextFire, ZONE));
        } catch (RuntimeException ex) {
            // 撤销刚注册的调度并条件恢复 WAITING，避免留下脱离 DAG 依赖约束、反复触发的孤儿触发器
            try {
                cancelRegisteredRef(type, ref);
                dagPort.rollbackToWaiting(job.getId(), pendingRef);
            } catch (RuntimeException cleanup) {
                ex.addSuppressed(cleanup);
            }
            log.warn("依赖触发下游任务状态落库失败，已回滚调度注册 id={} type={} ref={}",
                    job.getId(), type, ref, ex);
            throw ex;
        }
        log.info("依赖满足，即时触发下游任务 id={} name={} type={} nextFire={}",
                job.getId(), job.getJobName(), type, nextFire);
        return true;
    }

    /** 与 {@link JobService#start} 同口径的调度注册补偿。 */
    private void cancelRegisteredRef(JobTriggerType type, String ref) {
        if (ref == null || ref.isBlank()) {
            return;
        }
        if (type == JobTriggerType.ONE_TIME) {
            schedulerPort.cancelOneTime(ref);
        } else {
            schedulerPort.cancelRecurring(ref);
        }
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZONE).toInstant();
    }
}
