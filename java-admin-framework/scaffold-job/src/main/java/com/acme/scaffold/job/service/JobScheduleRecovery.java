package com.acme.scaffold.job.service;

import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.job.domain.JobIntervalUnit;
import com.acme.scaffold.job.domain.JobNextFire;
import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.domain.JobTriggerType;
import com.acme.scaffold.job.entity.SysJob;
import com.acme.scaffold.job.port.JobSchedulerPort;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 用户任务调度恢复：应用启动时把 {@code sys_job} 中 RUNNING / WAITING 的任务重新注册进
 * Quartz。RAMJobStore 不持久化触发器，若不恢复，用户自建任务在重启后静默停摆——
 * 状态仍是 RUNNING，但永远不会再触发，UI 与数据库均无异常迹象，只能靠人工发现。
 *
 * <p>恢复语义（与 {@code JobService.start} / {@code JobDagService.triggerReady} 同口径）：
 * <ul>
 *   <li><b>CRON / SIMPLE</b>：重新注册周期调度并回写 {@code scheduler_ref} 与
 *       {@code next_fire_time}（注册入口本身幂等，先删旧引用再写入）；</li>
 *   <li><b>ONE_TIME 未到期</b>：按 {@code one_time_at} 重新注册一次性触发；</li>
 *   <li><b>ONE_TIME 已过期</b>：按 {@code last_status} 区分——非 FAILED 视为停机窗口内错过
 *       的触发，启动后立即补跑一次（at-least-once）；last_status=FAILED 则跳过（失败任务
 *       不自动重试，与 R49 终态语义一致，需人工重新触发）；</li>
 *   <li><b>WAITING</b>：依赖未满足则维持 WAITING（事件驱动、无自身触发器）；依赖已满足
 *       （停机期间上游成功、事件丢失）则按其触发类型恢复注册并翻回 RUNNING；</li>
 *   <li>处理器缺失 / 间隔配置不完整的任务跳过并 WARN（注册只会周期性失败刷日志，
 *       跳过后状态可见，由人工处理）。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobScheduleRecovery implements ApplicationRunner {

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final SqlTables.TableRef SYS_JOB = SqlTables.SYS_JOB;

    private final DSLContext dsl;
    private final JobSchedulerPort schedulerPort;
    private final JobDagService dagService;
    private final JobHandlerRegistry handlerRegistry;

    @Override
    public void run(ApplicationArguments args) {
        if (!schedulerPort.available()) {
            log.warn("Quartz Scheduler 不可用，跳过用户任务恢复注册（app.quartz.enabled=false？）");
            return;
        }
        // 调度恢复是平台级操作：启动线程无租户作用域，enforce 开启时若不旁路会被收紧到
        // 默认租户，其他租户任务将漏恢复（状态 RUNNING 却永远不再触发）。恢复动作均为
        // 按主键的注册/回写，无租户越权面。
        TenantContext.runWith(new TenantContext.TenantScope(0L, true, true), this::recoverAll);
    }

    private void recoverAll() {
        List<SysJob> jobs = SqlWriters.fetchList(dsl, SYS_JOB, SysJob.class, activeJobs());
        int registered = 0;
        int skipped = 0;
        for (SysJob job : jobs) {
            if (recover(job)) {
                registered++;
            } else {
                skipped++;
            }
        }
        log.info("用户任务调度恢复完成：共 {} 个运行中/等待依赖任务，重新注册 {} 个，跳过 {} 个",
                jobs.size(), registered, skipped);
    }

    private Condition activeJobs() {
        return SqlWriters.notDeleted(SYS_JOB)
                .and(SYS_JOB.field("status", String.class).in(
                        List.of(JobStatus.RUNNING.name(), JobStatus.WAITING.name())));
    }

    /** 恢复单个任务；返回是否完成注册。失败与跳过均不抛异常，避免个别坏数据阻断整体恢复。 */
    private boolean recover(SysJob job) {
        try {
            if (JobStatus.WAITING.name().equals(job.getStatus()) && !dagService.isReady(job.getId())) {
                log.debug("恢复跳过：任务依赖未满足，维持 WAITING id={} name={}",
                        job.getId(), job.getJobName());
                return false;
            }
            JobTriggerType type = JobService.triggerTypeOrNull(job.getTriggerType());
            if (type == null) {
                log.warn("恢复跳过：触发类型非法 taskId={} type={} id={}",
                        job.getTriggerType(), job.getTriggerType(), job.getId());
                return false;
            }
            if (!handlerRegistry.contains(job.getTaskKey())) {
                log.warn("恢复跳过：处理器未注册 taskKey={} id={} name={}",
                        job.getTaskKey(), job.getId(), job.getJobName());
                return false;
            }
            return register(job, type);
        } catch (Exception e) {
            log.error("恢复任务调度失败（跳过，不影响其他任务）id={} name={}",
                    job.getId(), job.getJobName(), e);
            return false;
        }
    }

    private boolean register(SysJob job, JobTriggerType type) {
        Instant now = Instant.now();
        String ref;
        Instant nextFire;
        boolean backToRunning = JobStatus.WAITING.name().equals(job.getStatus());
        switch (type) {
            case CRON -> {
                ref = schedulerPort.scheduleCron(job.getId(), job.getCronExpression());
                nextFire = JobNextFire.compute(type, job.getCronExpression(), null, null,
                        null, null, now, ZONE);
            }
            case SIMPLE -> {
                JobIntervalUnit unit = JobService.intervalUnitOrNull(job.getIntervalUnit());
                if (unit == null || job.getIntervalValue() == null || job.getIntervalValue() <= 0) {
                    log.warn("恢复跳过：间隔配置不完整 id={} name={} interval={}/{}",
                            job.getId(), job.getJobName(), job.getIntervalValue(), job.getIntervalUnit());
                    return false;
                }
                ref = schedulerPort.scheduleInterval(job.getId(), unit.toDuration(job.getIntervalValue()));
                nextFire = JobNextFire.compute(type, null, job.getIntervalValue(), unit,
                        null, toInstant(job.getLastFireTime()), now, ZONE);
            }
            case ONE_TIME -> {
                Instant fireAt = toInstant(job.getOneTimeAt());
                if (fireAt == null) {
                    log.warn("恢复跳过：一次性任务缺少执行时间 id={} name={}",
                            job.getId(), job.getJobName());
                    return false;
                }
                if (!fireAt.isAfter(now)) {
                    if ("FAILED".equals(job.getLastStatus())) {
                        log.warn("恢复跳过：一次性任务已过期且上次执行失败，不自动重试"
                                + "（需人工重新触发）id={} name={} oneTimeAt={}",
                                job.getId(), job.getJobName(), job.getOneTimeAt());
                        return false;
                    }
                    // 停机窗口内错过的触发：启动后立即补跑一次（at-least-once）
                    log.warn("一次性任务错过停机窗口内的触发，启动后立即补跑 id={} name={} oneTimeAt={}",
                            job.getId(), job.getJobName(), job.getOneTimeAt());
                    fireAt = now;
                }
                ref = schedulerPort.scheduleOneTime(job.getId(), fireAt);
                nextFire = fireAt;
            }
            default -> {
                log.warn("恢复跳过：不支持的触发类型 id={} name={} type={}",
                        job.getId(), job.getJobName(), type);
                return false;
            }
        }

        SysJob patch = new SysJob();
        if (backToRunning) {
            patch.setStatus(JobStatus.RUNNING.name());
        }
        patch.setSchedulerRef(ref);
        if (nextFire != null) {
            patch.setNextFireTime(LocalDateTime.ofInstant(nextFire, ZONE));
            SqlWriters.updateById(dsl, SYS_JOB, job.getId(), patch);
        } else {
            SqlWriters.updateByIdWithNulls(dsl, SYS_JOB, job.getId(), patch,
                    Set.of("next_fire_time"));
        }
        log.info("已恢复 Quartz 任务调度 id={} name={} type={} ref={} nextFire={}",
                job.getId(), job.getJobName(), type, ref, nextFire);
        return true;
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZONE).toInstant();
    }
}
