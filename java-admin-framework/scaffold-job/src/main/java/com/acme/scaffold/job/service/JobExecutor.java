package com.acme.scaffold.job.service;

import com.acme.scaffold.common.text.TextUtils;
import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.job.domain.JobExecutionContext;
import com.acme.scaffold.job.domain.JobHandler;
import com.acme.scaffold.job.domain.JobNextFire;
import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.domain.JobTriggerType;
import com.acme.scaffold.job.entity.SysJob;
import com.acme.scaffold.job.entity.SysJobLog;
import com.acme.scaffold.job.port.JobInvoker;
import com.acme.scaffold.job.service.JobDagService;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Field;
import com.acme.scaffold.mybatis.dsl.Record;
import com.acme.scaffold.mybatis.dsl.SqlStatement;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * 任务执行器：调度器到点触发后由 Quartz Job 回调本类的 {@link #run(Long)}。
 *
 * <p>执行流程：加载任务定义 → 解析处理器 → 执行 → 回写统计（{@code last_fire_time / next_fire_time /
 * total_runs / success_runs / failure_runs / last_status / last_error / last_duration_ms}）→ 写入执行日志。
 *
 * <p>事务边界：<b>不</b>将整个执行包在事务内。处理器可能包含较慢的外部调用，长事务会占用连接并放大锁范围；
 * 统计与日志的写入各自为独立短事务即可，失败不掩盖业务执行结果。
 *
 * <p>一次性任务（ONE_TIME）执行<b>成功</b>后置为 {@link JobStatus#COMPLETED} 并清空下次执行时间；
 * 执行失败时保持原状态（不终态化），允许重新触发，避免瞬时失败被永久标记为已完成。
 *
 * <p>统计回写采用「计数相对自增 + 版本 CAS」：{@code SET total_runs = total_runs + 1 ... WHERE
 * id = ? AND version = ?}，并发触发时不丢计数、终态字段不互相覆盖；冲突时重读最新行有限次重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobExecutor implements JobInvoker {
    private static final SqlTables.TableRef SYS_JOB = SqlTables.SYS_JOB;
    private static final SqlTables.TableRef SYS_JOB_LOG = SqlTables.SYS_JOB_LOG;

    private static final int MAX_ERROR_LEN = 900;
    private static final int MAX_LOG_ERROR_LEN = 900;

    /** 版本 CAS 冲突时的最大重读重试次数。 */
    private static final int MAX_CAS_ATTEMPTS = 5;

    private final DSLContext dsl;
    private final JobHandlerRegistry handlerRegistry;
    private final JobDagService jobDagService;

    /** 供调度器回调的入口（由 SystemJob 经 Spring 注入本 Bean 后调用）。 */
    public void run(Long jobId) {
        if (jobId == null) {
            log.warn("定时任务触发但 jobId 为空，忽略");
            return;
        }
        // Quartz 工作线程无租户作用域：任务加载须按主键跨租户（调度器为平台级执行器），
        // 否则 enforce 开启时会收紧到默认租户、其他租户任务静默不执行。
        TenantContext.runWith(new TenantContext.TenantScope(0L, true, true), () -> {
            SysJob job = SqlWriters.fetchById(dsl, SYS_JOB, SysJob.class, jobId);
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
            // 任务执行与统计回写按任务自身租户收紧（handler 数据访问、sys_job CAS 回写、
            // sys_job_log 落库均落在任务所属租户），结束后恢复调用前作用域。
            long tenantId = job.getTenantId() == null ? 0L : job.getTenantId();
            TenantContext.runWith(new TenantContext.TenantScope(tenantId, false), () ->
                    execute(job, jobId));
        });
    }

    private void execute(SysJob job, Long jobId) {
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

        // 依赖编排：成功执行后驱动就绪的下游任务（失败不影响本次结果）。onJobSuccess 内部已做幂等与异常隔离，
        // 此处再包一层 try/catch 确保 DAG 编排异常绝不回滚或掩盖本次任务执行结果。
        if (success) {
            try {
                jobDagService.onJobSuccess(jobId);
            } catch (Exception e) {
                log.error("任务成功后驱动下游依赖失败（不影响本次执行结果）jobId={}", jobId, e);
            }
        }
    }

    private void recordResult(SysJob job, LocalDateTime fireTime, LocalDateTime finishedTime,
                              long cost, boolean success, String error, Instant fireInstant) {
        JobTriggerType type = JobService.triggerTypeOrNull(job.getTriggerType());
        ZoneId zone = ZoneId.systemDefault();
        // 仅「一次性任务且本次执行成功」才终态化；ONE_TIME 失败时保持原状态（RUNNING），
        // next_fire_time 由 JobNextFire 对已过期的 oneTimeAt 自然清空——保留重新触发的机会。
        boolean completed = type == JobTriggerType.ONE_TIME && success;

        Instant next = completed ? null : JobNextFire.compute(type, job.getCronExpression(),
                job.getIntervalValue(), JobService.intervalUnitOrNull(job.getIntervalUnit()),
                toInstant(job.getOneTimeAt(), zone), fireInstant, fireInstant, zone);
        LocalDateTime nextFireTime = next == null ? null : LocalDateTime.ofInstant(next, zone);

        updateStatsCas(job, fireTime, cost, success, error, completed, nextFireTime);

        SysJobLog logRow = new SysJobLog();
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
    }

    /**
     * 版本 CAS + 计数相对自增的统计回写。
     *
     * <p>旧实现为「启动快照 + 读改写绝对值」的 UPDATE ... WHERE id = ?：同任务并发触发时
     * 计数会互相覆盖丢失、last_status / last_error 彼此覆盖（成功清空失败痕迹）。现改为
     * {@code SET total_runs = total_runs + 1 ... WHERE id = ? AND version = ?}：
     * 计数在数据库端相对自增、不受快照时点影响；last_status / last_error / next_fire_time /
     * status 等终态字段以版本号乐观锁串行化，冲突时重读最新行并有限次重试。</p>
     */
    private void updateStatsCas(SysJob job, LocalDateTime fireTime, long cost, boolean success,
                                String error, boolean completed, LocalDateTime nextFireTime) {
        for (int attempt = 1; attempt <= MAX_CAS_ATTEMPTS; attempt++) {
            SysJob current = attempt == 1 ? job
                    : SqlWriters.fetchById(dsl, SYS_JOB, SysJob.class, job.getId());
            if (current == null) {
                log.warn("任务统计回写中止：任务不存在或已删除 jobId={}", job.getId());
                return;
            }
            int updated = buildStatsUpdate(current, fireTime, cost, success, error,
                    completed, nextFireTime).execute();
            if (updated > 0) {
                return;
            }
            log.debug("任务统计回写版本冲突，重读重试 jobId={} attempt={}", job.getId(), attempt);
        }
        log.warn("任务统计回写版本 CAS 重试耗尽，本次统计可能未生效 jobId={}", job.getId());
    }

    /** 构造单次 CAS 统计回写语句（含 WHERE id + version 条件），由调用方执行。 */
    private SqlStatement<Record> buildStatsUpdate(SysJob current, LocalDateTime fireTime, long cost,
            boolean success, String error, boolean completed, LocalDateTime nextFireTime) {
        Field<Long> totalRuns = SYS_JOB.field("total_runs", Long.class);
        Field<Long> successRuns = SYS_JOB.field("success_runs", Long.class);
        Field<Long> failureRuns = SYS_JOB.field("failure_runs", Long.class);
        Field<String> lastError = SYS_JOB.field("last_error", String.class);
        SqlStatement<Record> stmt = dsl.update(SYS_JOB.table())
                .set(SYS_JOB.field("last_fire_time", LocalDateTime.class), fireTime)
                .set(SYS_JOB.field("last_status", String.class), success ? "SUCCESS" : "FAILED")
                .set(SYS_JOB.field("last_duration_ms", Long.class), cost)
                .set(totalRuns, totalRuns.plus(1))
                .set(SYS_JOB.field("version", Integer.class),
                        SYS_JOB.field("version", Integer.class).plus(1))
                .set(SYS_JOB.field("updated_at", Timestamp.class),
                        Timestamp.valueOf(LocalDateTime.now()));
        if (success) {
            stmt.set(successRuns, successRuns.plus(1));
            // 成功时清空历史错误信息，避免陈旧错误误导排查
            stmt.set(lastError, (String) null);
        } else {
            stmt.set(failureRuns, failureRuns.plus(1));
            if (error != null) {
                stmt.set(lastError, error);
            }
        }
        if (nextFireTime != null) {
            stmt.set(SYS_JOB.field("next_fire_time", LocalDateTime.class), nextFireTime);
        } else {
            stmt.set(SYS_JOB.field("next_fire_time", LocalDateTime.class), (LocalDateTime) null);
        }
        if (completed) {
            stmt.set(SYS_JOB.field("status", String.class), JobStatus.COMPLETED.name());
        }
        return stmt.where(SqlWriters.withTenant(SYS_JOB,
                        SYS_JOB.field("id", Long.class).eq(current.getId())
                                .and(SYS_JOB.field("version", Integer.class)
                                        .eq(current.getVersion() == null ? 0 : current.getVersion()))));
    }

    private static Instant toInstant(LocalDateTime value, ZoneId zone) {
        return value == null ? null : value.atZone(zone).toInstant();
    }
}
