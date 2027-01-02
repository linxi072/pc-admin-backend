package com.acme.scaffold.job.service;

import com.acme.scaffold.common.event.EventPublishers;
import com.acme.scaffold.common.text.TextUtils;
import com.acme.scaffold.job.domain.JobExecutionContext;
import com.acme.scaffold.job.domain.JobHandler;
import com.acme.scaffold.job.domain.JobNextFire;
import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.domain.JobTriggerType;
import com.acme.scaffold.job.entity.SysJobDO;
import com.acme.scaffold.job.entity.SysJobLogDO;
import com.acme.scaffold.job.port.JobInvoker;
import com.acme.scaffold.job.service.JobDagService;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 任务执行器：调度器到点触发后由 Quartz Job 回调本类的 {@link #run(Long)}。
 *
 * <p>执行流程：加载任务定义 → 解析处理器 → 执行 → 回写统计（{@code last_fire_time / next_fire_time /
 * total_runs / success_runs / failure_runs / last_status / last_error / last_duration_ms}）→ 写入执行日志。
 *
 * <p>事务边界：<b>不</b>将整个执行包在事务内。处理器可能包含较慢的外部调用，长事务会占用连接并放大锁范围；
 * 执行结果回写（计数自增 + 任务状态 + 执行日志）在同一短事务内原子提交，随后按提交后回调驱动下游 DAG，
 * 避免计数已增而日志丢失、或 DAG 与落库结果口径不一致。
 *
 * <p>一次性任务（ONE_TIME）执行完成后置为 {@link JobStatus#COMPLETED} 并清空下次执行时间。
 */
@Slf4j
@Component
public class JobExecutor implements JobInvoker {
    private static final SqlTables.TableRef SYS_JOB = SqlTables.SYS_JOB;
    private static final SqlTables.TableRef SYS_JOB_LOG = SqlTables.SYS_JOB_LOG;

    private static final int MAX_ERROR_LEN = 900;
    private static final int MAX_LOG_ERROR_LEN = 900;
    /** 下游 DAG 驱动的有限重试次数（应对瞬时 DB/调度注册故障，避免一次性上游成功后下游永久 WAITING）。 */
    private static final int DAG_TRIGGER_ATTEMPTS = 3;

    private final DSLContext dsl;
    private final JobHandlerRegistry handlerRegistry;
    private final JobDagService jobDagService;
    private final TransactionTemplate resultTx;

    public JobExecutor(DSLContext dsl, JobHandlerRegistry handlerRegistry, JobDagService jobDagService,
                       PlatformTransactionManager transactionManager) {
        this.dsl = dsl;
        this.handlerRegistry = handlerRegistry;
        this.jobDagService = jobDagService;
        this.resultTx = new TransactionTemplate(transactionManager);
    }

    /** 供调度器回调的入口（由 SystemJob 经 Spring 注入本 Bean 后调用）。 */
    public void run(Long jobId) {
        if (jobId == null) {
            log.warn("定时任务触发但 jobId 为空，忽略");
            return;
        }
        SysJobDO job = SqlWriters.fetchById(dsl, SYS_JOB, SysJobDO.class, jobId);
        if (job == null) {
            log.warn("定时任务触发但任务不存在或已删除：jobId={}", jobId);
            return;
        }
        // 复核调度状态：「暂停」前已入队的下一次触发仍会到达，若不校验就会出现「暂停后仍跑一次」。
        // 允许 RUNNING（常规调度）与 WAITING（依赖编排由上游成功事件即时触发的下游）两种执行态。
        String status = job.getStatus();
        if (!JobStatus.RUNNING.name().equals(status) && !JobStatus.WAITING.name().equals(status)) {
            log.info("定时任务已非运行中/等待依赖，跳过本次触发：jobId={}, status={}", jobId, status);
            return;
        }

        LocalDateTime fireTime = LocalDateTime.now();
        Instant fireInstant = Instant.now();
        long start = System.currentTimeMillis();

        boolean success = true;
        String error = null;
        Optional<JobHandler> handler = handlerRegistry.find(job.getTaskKey());
        if (handler.isEmpty()) {
            success = false;
            error = "未找到任务处理器: " + job.getTaskKey();
            log.warn("定时任务 {} 执行失败：{}", jobId, error);
        } else {
            JobExecutionContext ctx = new JobExecutionContext(
                    job.getId(), job.getJobName(), job.getTaskKey(), job.getJobParams());
            try {
                handler.get().execute(ctx);
            } catch (Exception e) {
                success = false;
                error = TextUtils.truncate(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(),
                        MAX_ERROR_LEN);
                log.error("定时任务执行失败 jobId={} jobName={}", jobId, job.getJobName(), e);
            }
        }

        long cost = System.currentTimeMillis() - start;
        LocalDateTime finishedTime = LocalDateTime.now();
        recordResult(job, fireTime, finishedTime, cost, success, error, fireInstant);
    }

    private void recordResult(SysJobDO job, LocalDateTime fireTime, LocalDateTime finishedTime,
                              long cost, boolean success, String error, Instant fireInstant) {
        JobTriggerType type = JobService.triggerTypeOrNull(job.getTriggerType());
        ZoneId zone = ZoneId.systemDefault();
        // 一次性任务仅在「执行成功」时进入 COMPLETED 终态：
        // 失败时若也置 COMPLETED，JobDagService.isReady() 会把该上游判定为「已满足」，
        // 从而错误放行下游任务，且前端显示「已完成」掩盖真实失败。
        boolean oneTime = type == JobTriggerType.ONE_TIME;
        boolean completed = oneTime && success;

        Map<String, Object> patch = new HashMap<>();
        patch.put("last_fire_time", fireTime);
        patch.put("last_status", success ? "SUCCESS" : "FAILED");
        patch.put("last_duration_ms", cost);
        if (!success && error != null) {
            patch.put("last_error", error);
        }

        Set<String> nullColumns = new HashSet<>();
        // 执行成功时清空历史错误信息，避免陈旧错误误导排查
        if (success) {
            nullColumns.add("last_error");
        }
        if (oneTime) {
            // 一次性触发器触发后即由 Quartz 自动销毁；无论成功(COMPLETED)还是失败(PAUSED)
            // 均须清空过期 scheduler_ref，避免后续取消/重启任务时误引用已失效触发器
            nullColumns.add("scheduler_ref");
        }

        Instant next = completed ? null : JobNextFire.compute(type, job.getCronExpression(),
                job.getIntervalValue(), JobService.intervalUnitOrNull(job.getIntervalUnit()),
                toInstant(job.getOneTimeAt(), zone), fireInstant, fireInstant, zone);
        if (next != null) {
            patch.put("next_fire_time", LocalDateTime.ofInstant(next, zone));
        } else {
            nullColumns.add("next_fire_time");
        }
        if (completed) {
            patch.put("status", JobStatus.COMPLETED.name());
        } else if (oneTime) {
            // 一次性任务执行失败：保持 PAUSED 终态，允许管理员重试（保持 RUNNING 会让
            // 「已调度但无后续触发」的任务看起来仍在运行）
            patch.put("status", JobStatus.PAUSED.name());
        }
        for (String column : nullColumns) {
            patch.put(column, null);
        }

        // 计数自增 + 状态刷新 + 执行日志在同一短事务内原子提交，任一失败整体回滚
        resultTx.executeWithoutResult(status -> {
            // 统计计数用数据库侧自增（total_runs = total_runs + 1 等），避免并发执行时
            // 基于同一旧快照覆盖写导致少计；其余仅按窄列更新，不覆盖未涉及的 job_group / tenant_id / version。
            incrementRunCounters(job.getId(), success);
            SqlWriters.updateColumns(dsl, SYS_JOB, job.getId(), patch);

            SysJobLogDO logRow = new SysJobLogDO();
            logRow.setJobId(job.getId());
            logRow.setJobName(job.getJobName());
            logRow.setTaskKey(job.getTaskKey());
            logRow.setTriggerType(job.getTriggerType());
            logRow.setFireTime(fireTime);
            logRow.setFinishedTime(finishedTime);
            logRow.setDurationMs(cost);
            logRow.setStatus(success ? "SUCCESS" : "FAILED");
            logRow.setErrorMessage(error == null ? null : TextUtils.truncate(error, MAX_LOG_ERROR_LEN));
            logRow.setTraceId(MDC.get("traceId"));
            SqlWriters.insert(dsl, SYS_JOB_LOG, logRow);

            // 下游依赖须在本次结果提交后驱动，保证 DAG 与落库/日志口径一致
            if (success) {
                Long jobId = job.getId();
                EventPublishers.runAfterCommit(() -> triggerDependentsWithRetry(jobId));
            }
        });
    }

    /** 下游 DAG 驱动有限重试：瞬时故障下尽量自愈，连续失败则留可操作日志供人工触发下游。 */
    private void triggerDependentsWithRetry(Long jobId) {
        for (int attempt = 1; attempt <= DAG_TRIGGER_ATTEMPTS; attempt++) {
            try {
                jobDagService.onJobSuccess(jobId);
                return;
            } catch (Exception e) {
                if (attempt == DAG_TRIGGER_ATTEMPTS) {
                    log.error("任务成功后驱动下游依赖连续 {} 次失败 jobId={}，请手动触发下游",
                            attempt, jobId, e);
                    return;
                }
                log.warn("任务成功后驱动下游依赖第 {} 次失败 jobId={}", attempt, jobId, e);
                try {
                    Thread.sleep(50L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    log.error("下游依赖驱动重试被中断 jobId={}", jobId, ie);
                    return;
                }
            }
        }
    }

    /**
     * 原子递增执行统计计数（total / success / failure）。
     *
     * <p>并发执行同一任务时，读-改-写会互相覆盖导致计数少计，故改用数据库侧自增表达式。</p>
     */
    private void incrementRunCounters(Long jobId, boolean success) {
        dsl.update(SYS_JOB.table())
                .set(SYS_JOB.field("total_runs", Long.class), SYS_JOB.field("total_runs", Long.class).plus(1))
                .set(SYS_JOB.field("success_runs", Long.class),
                        SYS_JOB.field("success_runs", Long.class).plus(success ? 1 : 0))
                .set(SYS_JOB.field("failure_runs", Long.class),
                        SYS_JOB.field("failure_runs", Long.class).plus(success ? 0 : 1))
                .where(SqlWriters.withTenant(SYS_JOB,
                        SYS_JOB.field("id", Long.class).eq(jobId)))
                .execute();
    }

    private static Instant toInstant(LocalDateTime value, ZoneId zone) {
        return value == null ? null : value.atZone(zone).toInstant();
    }
}
