package com.acme.scaffold.job.service;

import com.acme.scaffold.common.api.dto.PageQuery;
import com.acme.scaffold.common.api.dto.PageResult;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.job.domain.JobDagRules;
import com.acme.scaffold.job.domain.JobHandler;
import com.acme.scaffold.job.domain.JobIntervalUnit;
import com.acme.scaffold.job.domain.JobNextFire;
import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.domain.JobTriggerType;
import com.acme.scaffold.job.domain.JobValidator;
import com.acme.scaffold.job.dto.JobCreateDTO;
import com.acme.scaffold.job.dto.JobHandlerOptionVO;
import com.acme.scaffold.job.dto.JobLogVO;
import com.acme.scaffold.job.dto.JobQuery;
import com.acme.scaffold.job.dto.JobUpdateDTO;
import com.acme.scaffold.job.dto.JobVO;
import com.acme.scaffold.job.entity.SysJobDO;
import com.acme.scaffold.job.entity.SysJobLogDO;
import com.acme.scaffold.job.port.JobSchedulerPort;
import com.acme.scaffold.job.service.JobDagService;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 定时任务管理服务：任务配置、启动、暂停、列表与实时状态、执行日志。
 *
 * <p><b>双层架构</b>：任务定义与执行日志自管于 {@code sys_job / sys_job_log}；
 * 调度交由 {@link JobSchedulerPort}（Quartz 实现）。二者通过 {@code scheduler_ref} 关联。
 *
 * <p><b>即时生效</b>：
 * <ul>
 *   <li>新建默认 {@code PAUSED} 且不调度，避免误触发；</li>
 *   <li>启动 → 立即向调度器注册（CRON/SIMPLE/ONE_TIME），任务即刻按规则参与调度；</li>
 *   <li>暂停 → 立即取消调度；</li>
 *   <li>编辑 → 运行中任务先取消调度，写入新配置后按新配置重启，变换即时生效。</li>
 * </ul>
 *
 * <p><b>事务说明</b>：本类每个写操作均为单条 DB 语句（原子），故不声明 {@code @Transactional}——
 * 若包在事务内，调度器（Quartz RAMJobStore 不参与数据库事务）的注册/取消会先于业务事务提交生效，
 * 一旦回滚将残留「孤儿调度」。以「先取消旧调度 → 落库 → 再注册新调度」的顺序执行更安全。
 *
 * <p><b>并发说明</b>：调度器注册与 DB 中的 {@code scheduler_ref} 无法原子提交，
 * 故 {@code update/start/pause/delete} 在同一实例内串行化——避免并发启动生成两个
 * ONE_TIME 随机引用而其中一个成为不会再被取消的孤儿触发器。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobService {
    private static final SqlTables.TableRef SYS_JOB = SqlTables.SYS_JOB;
    private static final SqlTables.TableRef SYS_JOB_LOG = SqlTables.SYS_JOB_LOG;

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final String DEFAULT_GROUP = "DEFAULT";

    private final DSLContext dsl;
    private final JobSchedulerPort schedulerPort;
    private final JobHandlerRegistry handlerRegistry;
    private final JobDagService dagService;

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /** 分页查询任务列表，{@code nextFireTime} 为实时计算值；依赖/下游关系批量加载避免 N+1。 */
    public PageResult<JobVO> page(JobQuery query) {
        Condition cond = buildCondition(query);
        PageQuery pq = PageQuery.of(query.page(), query.size());
        PageResult<SysJobDO> raw = SqlWriters.page(dsl, SYS_JOB, SysJobDO.class, cond, pq,
                SYS_JOB.field("id", Long.class).desc());
        Set<Long> ids = raw.records().stream().map(SysJobDO::getId).collect(Collectors.toSet());
        Map<Long, List<Long>> dependentsMap = dagService.dependentsMap(ids);
        List<JobVO> records = raw.records().stream().map(j -> toVO(j, dependentsMap)).toList();
        return PageResult.of(raw.page(), raw.size(), raw.total(), records);
    }

    /** 任务详情。 */
    public JobVO detail(Long id) {
        return toVO(require(id), null);
    }

    /** 任务执行日志（按触发时间倒序）。 */
    public PageResult<JobLogVO> logs(Long jobId, int page, int size) {
        require(jobId);
        // 租户过滤统一由 SqlWriters.page 的 withTenant 注入，不硬编码 tenant_id=0
        Condition cond = SYS_JOB_LOG.field("job_id", Long.class).eq(jobId);
        PageResult<SysJobLogDO> raw = SqlWriters.page(dsl, SYS_JOB_LOG, SysJobLogDO.class, cond,
                PageQuery.of(page, size),
                SYS_JOB_LOG.field("fire_time", LocalDateTime.class).desc(),
                SYS_JOB_LOG.field("id", Long.class).desc());
        List<JobLogVO> records = raw.records().stream()
                .map(r -> new JobLogVO(r.getId(), r.getJobId(), r.getFireTime(), r.getFinishedTime(),
                        r.getDurationMs(), r.getStatus(), r.getErrorMessage(), r.getTraceId()))
                .toList();
        return PageResult.of(raw.page(), raw.size(), raw.total(), records);
    }

    /** 可选处理器列表（前端下拉）。 */
    public List<JobHandlerOptionVO> handlerOptions() {
        return handlerRegistry.all().values().stream()
                .map(h -> new JobHandlerOptionVO(h.key(), h.name()))
                .toList();
    }

    /** 调度引擎是否可用（前端据此提示）。 */
    public boolean schedulerAvailable() {
        return schedulerPort.available();
    }

    // ------------------------------------------------------------------
    // 写入
    // ------------------------------------------------------------------

    /** 新建任务（默认暂停、不调度），返回主键。 */
    public Long create(JobCreateDTO dto) {
        JobTriggerType type = requireTriggerType(dto.triggerType());
        JobIntervalUnit unit = intervalUnitOrNull(dto.intervalUnit());
        Instant now = Instant.now();
        Instant oneTime = toInstant(dto.oneTimeAt());
        JobValidator.validate(dto.jobName(), dto.taskKey(), type, dto.cronExpression(),
                dto.intervalValue(), unit, oneTime, dto.jobParams(), now);
        requireHandler(dto.taskKey());
        // 依赖编排：存在性 + 环检测（自依赖由 JobDagRules 内部拦截）
        dagService.validateDependencyEdit(null, JobDagRules.dedupe(dto.dependsOn()));

        SysJobDO job = new SysJobDO();
        applyEditableFields(job, dto.jobName(), dto.jobGroup(), dto.taskKey(), type,
                dto.cronExpression(), dto.intervalValue(), unit, dto.oneTimeAt(),
                dto.jobParams(), dto.remark());
        job.setDependsOn(JobDagRules.serializeDependsOn(JobDagRules.dedupe(dto.dependsOn())));
        job.setStatus(JobStatus.PAUSED.name());
        job.setTotalRuns(0L);
        job.setSuccessRuns(0L);
        job.setFailureRuns(0L);
        SqlWriters.insert(dsl, SYS_JOB, job);
        log.info("新建定时任务 id={} name={} type={}（默认暂停，未调度；依赖={}）",
                job.getId(), job.getJobName(), type, job.getDependsOn());
        return job.getId();
    }

    /** 编辑任务：运行中先取消调度，写入新配置后按新配置重启（即时生效）。 */
    public synchronized void update(Long id, JobUpdateDTO dto) {
        SysJobDO existing = require(id);
        JobTriggerType type = requireTriggerType(dto.triggerType());
        JobIntervalUnit unit = intervalUnitOrNull(dto.intervalUnit());
        Instant now = Instant.now();
        Instant oneTime = toInstant(dto.oneTimeAt());
        JobValidator.validate(dto.jobName(), dto.taskKey(), type, dto.cronExpression(),
                dto.intervalValue(), unit, oneTime, dto.jobParams(), now);
        requireHandler(dto.taskKey());
        // 依赖编排：存在性 + 环检测（自依赖由 JobDagRules 内部拦截）
        List<Long> deps = JobDagRules.dedupe(dto.dependsOn());
        dagService.validateDependencyEdit(id, deps);

        // WAITING（依赖编排挂起）与 RUNNING 一样需要按新配置恢复调度态：
        // 若编辑后直接置 PAUSED，上游成功事件只会驱动 WAITING 下游，DAG 将永久卡死。
        boolean wasScheduled = JobStatus.RUNNING.name().equals(existing.getStatus())
                || JobStatus.WAITING.name().equals(existing.getStatus());

        Map<String, Object> patch = new HashMap<>();
        applyEditableFields(patch, dto.jobName(), dto.jobGroup(), dto.taskKey(), type,
                dto.cronExpression(), dto.intervalValue(), unit, dto.oneTimeAt(),
                dto.jobParams(), dto.remark());
        patch.put("status", JobStatus.PAUSED.name());

        // 需显式置空的列：未使用的触发字段 + 调度引用 + 下次执行时间快照 + 被清空的文本字段
        Set<String> nullColumns = new HashSet<>(unusedTriggerColumns(type));
        nullColumns.add("scheduler_ref");
        nullColumns.add("next_fire_time");
        if (blankToNull(dto.jobParams()) == null) {
            nullColumns.add("job_params");
        }
        if (blankToNull(dto.remark()) == null) {
            nullColumns.add("remark");
        }
        // 依赖列：空依赖 → 显式置空；非空 → 写入 JSON 数组
        if (deps.isEmpty()) {
            nullColumns.add("depends_on");
        } else {
            patch.put("depends_on", JobDagRules.serializeDependsOn(deps));
        }
        for (String column : nullColumns) {
            patch.put(column, null);
        }
        // 先落库中间态（PAUSED + 清空 scheduler_ref），再取消旧调度并按新配置重启：
        // 避免 DB 写失败时 Quartz 已取消而库内仍为 RUNNING 的「假运行中」；
        // 仅写配置列，不覆盖执行器原子累加的 total_runs/success_runs/failure_runs。
        SqlWriters.updateColumns(dsl, SYS_JOB, id, patch);
        log.info("更新定时任务 id={} name={} type={}（原已调度={}；依赖={}）",
                id, dto.jobName(), type, wasScheduled, patch.get("depends_on"));

        if (wasScheduled) {
            cancelSchedule(existing);
            // 按新配置重启：依赖仍不满足时 start 会重新置为 WAITING，满足则注册调度，
            // 保证 DAG 依赖链在编辑后仍可继续推进；失败时库内为 PAUSED，不会残留假运行态
            start(id);
        }
    }

    /** 启动任务：立即向调度器注册并按类型计算下次执行时间。幂等（重复启动会先取消旧调度再注册）。 */
    public synchronized void start(Long id) {
        SysJobDO job = require(id);
        JobTriggerType type = requireTriggerType(job.getTriggerType());
        requireHandler(job.getTaskKey());

        // 依赖编排：存在未满足的前置依赖时，进入 WAITING 挂起态（不注册调度），
        // 待上游成功事件由 JobDagService 即时触发。已满足依赖则按常规路径注册。
        List<Long> deps = JobDagRules.parseDependsOn(job.getDependsOn());
        if (!deps.isEmpty() && !dagService.isReady(id)) {
            dagService.setWaiting(id);
            log.info("任务存在未满足依赖，置为 WAITING 挂起 id={} name={} deps={}", id, job.getJobName(), deps);
            return;
        }

        if (!schedulerPort.available()) {
            throw new BusinessException(CommonErrorCode.BUSINESS_ERROR, "调度引擎不可用，暂无法启动任务");
        }

        Instant now = Instant.now();
        // 参数与时效性校验必须早于 cancelSchedule：否则校验失败时旧触发器已被删除，
        // 数据库仍为 RUNNING，任务将永久卡在「运行中」且不会被调度执行
        JobIntervalUnit unit = type == JobTriggerType.SIMPLE ? intervalUnitOrNull(job.getIntervalUnit()) : null;
        Instant fireAt = type == JobTriggerType.ONE_TIME ? toInstant(job.getOneTimeAt()) : null;
        if (type == JobTriggerType.SIMPLE
                && (unit == null || job.getIntervalValue() == null || job.getIntervalValue() <= 0)) {
            throw BusinessException.badRequest("任务间隔配置不完整，无法启动");
        }
        if (type == JobTriggerType.ONE_TIME && (fireAt == null || !fireAt.isAfter(now))) {
            throw BusinessException.badRequest("单次执行时间已过，请修改执行时间后再启动");
        }

        // 幂等：先取消可能存在的旧调度，避免一次性任务重复注册
        cancelSchedule(job);
        String oldRef = job.getSchedulerRef();
        String ref = null;
        try {
            Instant nextFire;
            switch (type) {
                case CRON -> {
                    ref = schedulerPort.scheduleCron(id, job.getCronExpression());
                    nextFire = JobNextFire.compute(type, job.getCronExpression(), null, null,
                            null, null, now, ZONE);
                }
                case SIMPLE -> {
                    ref = schedulerPort.scheduleInterval(id, unit.toDuration(job.getIntervalValue()));
                    nextFire = JobNextFire.compute(type, null, job.getIntervalValue(), unit,
                            null, toInstant(job.getLastFireTime()), now, ZONE);
                }
                case ONE_TIME -> {
                    ref = schedulerPort.scheduleOneTime(id, fireAt);
                    nextFire = fireAt;
                }
                default -> throw BusinessException.badRequest("不支持的触发类型");
            }

            Map<String, Object> patch = new HashMap<>();
            patch.put("status", JobStatus.RUNNING.name());
            patch.put("scheduler_ref", ref);
            patch.put("next_fire_time",
                    nextFire == null ? null : LocalDateTime.ofInstant(nextFire, ZONE));
            SqlWriters.updateColumns(dsl, SYS_JOB, id, patch);
            log.info("启动定时任务 id={} name={} type={} ref={} nextFire={}",
                    id, job.getJobName(), type, ref, nextFire);
        } catch (RuntimeException ex) {
            // 撤销本次已注册但随后失败的调度，避免残留仍会触发的孤儿调度
            if (ref != null && !ref.isBlank()) {
                try {
                    cancelRegisteredRef(type, ref);
                } catch (RuntimeException cleanup) {
                    ex.addSuppressed(cleanup);
                }
            }
            // 旧调度已取消且新调度未生效：将数据库回落到 PAUSED，避免「假运行中」
            if (oldRef != null && !oldRef.isBlank()) {
                try {
                    Map<String, Object> paused = new HashMap<>();
                    paused.put("status", JobStatus.PAUSED.name());
                    paused.put("scheduler_ref", null);
                    paused.put("next_fire_time", null);
                    SqlWriters.updateColumns(dsl, SYS_JOB, id, paused);
                } catch (RuntimeException cleanup) {
                    ex.addSuppressed(cleanup);
                }
            }
            throw ex;
        }
    }

    /** 暂停任务：立即取消调度并清空调度引用与下次执行时间。 */
    public synchronized void pause(Long id) {
        SysJobDO job = require(id);
        cancelSchedule(job);
        Map<String, Object> patch = new HashMap<>();
        patch.put("status", JobStatus.PAUSED.name());
        patch.put("scheduler_ref", null);
        patch.put("next_fire_time", null);
        SqlWriters.updateColumns(dsl, SYS_JOB, id, patch);
        log.info("暂停定时任务 id={} name={}", id, job.getJobName());
    }

    /** 删除任务（逻辑删除）：运行中先取消调度。执行日志保留以便追溯。被其他任务依赖时拒绝删除。 */
    public synchronized void delete(Long id) {
        SysJobDO job = require(id);
        // 依赖编排删除守卫：存在下游依赖时拒绝，避免悬空依赖边
        dagService.assertNoDependents(id);
        cancelSchedule(job);
        SqlWriters.delete(dsl, SYS_JOB, id, true);
        log.info("删除定时任务 id={} name={}", id, job.getJobName());
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    private SysJobDO require(Long id) {
        SysJobDO job = SqlWriters.fetchById(dsl, SYS_JOB, SysJobDO.class, id);
        if (job == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "定时任务不存在");
        }
        return job;
    }

    private void requireHandler(String taskKey) {
        if (!handlerRegistry.contains(taskKey)) {
            throw BusinessException.badRequest("未注册的任务处理器：" + taskKey);
        }
    }

    /** 按触发类型取消调度（幂等）。 */
    private void cancelSchedule(SysJobDO job) {
        String ref = job.getSchedulerRef();
        if (ref == null || ref.isBlank()) {
            return;
        }
        cancelRegisteredRef(triggerTypeOrNull(job.getTriggerType()), ref);
    }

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

    /** 窄列补丁版本：仅将可编辑配置写入列映射，避免回写执行计数与 tenant_id / version。 */
    private void applyEditableFields(Map<String, Object> target, String jobName, String jobGroup,
                                     String taskKey, JobTriggerType type, String cron,
                                     Integer intervalValue, JobIntervalUnit unit,
                                     LocalDateTime oneTimeAt, String params, String remark) {
        target.put("job_name", jobName.trim());
        target.put("job_group", normalizeGroup(jobGroup));
        target.put("task_key", taskKey.trim());
        target.put("trigger_type", type.name());
        switch (type) {
            case CRON -> target.put("cron_expression", cron.trim());
            case SIMPLE -> {
                target.put("interval_value", intervalValue);
                target.put("interval_unit", unit.name());
            }
            case ONE_TIME -> target.put("one_time_at", oneTimeAt);
        }
        target.put("job_params", blankToNull(params));
        target.put("remark", blankToNull(remark));
    }

    private void applyEditableFields(SysJobDO target, String jobName, String jobGroup, String taskKey,
                                     JobTriggerType type, String cron, Integer intervalValue,
                                     JobIntervalUnit unit, LocalDateTime oneTimeAt,
                                     String params, String remark) {
        target.setJobName(jobName.trim());
        target.setJobGroup(normalizeGroup(jobGroup));
        target.setTaskKey(taskKey.trim());
        target.setTriggerType(type.name());
        switch (type) {
            case CRON -> target.setCronExpression(cron.trim());
            case SIMPLE -> {
                target.setIntervalValue(intervalValue);
                target.setIntervalUnit(unit.name());
            }
            case ONE_TIME -> target.setOneTimeAt(oneTimeAt);
        }
        target.setJobParams(blankToNull(params));
        target.setRemark(blankToNull(remark));
    }

    /** 当前触发类型未使用的列（编辑时显式置空，保持数据整洁）。 */
    private static Set<String> unusedTriggerColumns(JobTriggerType type) {
        return switch (type) {
            case CRON -> Set.of("interval_value", "interval_unit", "one_time_at");
            case SIMPLE -> Set.of("cron_expression", "one_time_at");
            case ONE_TIME -> Set.of("cron_expression", "interval_value", "interval_unit");
        };
    }

    private JobVO toVO(SysJobDO job, Map<Long, List<Long>> dependentsMap) {
        JobTriggerType type = triggerTypeOrNull(job.getTriggerType());
        JobStatus status = JobStatus.parse(job.getStatus());
        JobIntervalUnit unit = intervalUnitOrNull(job.getIntervalUnit());
        String handlerName = handlerRegistry.find(job.getTaskKey())
                .map(JobHandler::name)
                .orElse(job.getTaskKey());
        // 下游依赖：批量预加载（page）传入 dependentsMap；详情（null）退化为单条查询
        List<Long> dependents = dependentsMap != null
                ? dependentsMap.getOrDefault(job.getId(), List.of())
                : dagService.dependentsOf(job.getId());
        // 等待依赖：当前处于 WAITING 即表示正在等待前置依赖满足
        boolean waitForDeps = JobStatus.WAITING.name().equals(job.getStatus());
        return new JobVO(
                job.getId(), job.getJobName(), job.getJobGroup(), job.getTaskKey(), handlerName,
                job.getTriggerType(), type == null ? null : type.getLabel(),
                job.getCronExpression(), job.getIntervalValue(), job.getIntervalUnit(),
                intervalLabel(job.getIntervalValue(), unit),
                job.getOneTimeAt(), job.getJobParams(),
                job.getStatus(), status == null ? job.getStatus() : status.getLabel(),
                job.getLastFireTime(), liveNextFire(job),
                nz(job.getTotalRuns()), nz(job.getSuccessRuns()), nz(job.getFailureRuns()),
                job.getLastStatus(), job.getLastError(), job.getLastDurationMs(),
                job.getRemark(),
                JobDagRules.parseDependsOn(job.getDependsOn()),
                dependents,
                waitForDeps,
                job.getCreatedAt(), job.getUpdatedAt());
    }

    /** 实时计算下次执行时间（仅运行中任务展示；暂停/完成返回 null）。 */
    private LocalDateTime liveNextFire(SysJobDO job) {
        if (!JobStatus.RUNNING.name().equals(job.getStatus())) {
            return null;
        }
        JobTriggerType type = triggerTypeOrNull(job.getTriggerType());
        if (type == null) {
            return null;
        }
        Instant next = JobNextFire.compute(type, job.getCronExpression(), job.getIntervalValue(),
                intervalUnitOrNull(job.getIntervalUnit()), toInstant(job.getOneTimeAt()),
                toInstant(job.getLastFireTime()), Instant.now(), ZONE);
        return next == null ? null : LocalDateTime.ofInstant(next, ZONE);
    }

    private Condition buildCondition(JobQuery query) {
        var t = SYS_JOB;
        // 租户过滤统一由 SqlWriters.page 的 withTenant 注入，不硬编码 tenant_id=0
        Condition cond = SqlWriters.notDeleted(t);
        if (notBlank(query.jobName())) {
            cond = DSL.and(cond, t.field("job_name", String.class)
                    .containsIgnoreCase(query.jobName()));
        }
        if (notBlank(query.jobGroup())) {
            cond = DSL.and(cond, t.field("job_group", String.class).eq(query.jobGroup().trim()));
        }
        if (notBlank(query.status())) {
            cond = DSL.and(cond, t.field("status", String.class).eq(query.status().trim().toUpperCase(Locale.ROOT)));
        }
        if (notBlank(query.triggerType())) {
            cond = DSL.and(cond, t.field("trigger_type", String.class)
                    .eq(query.triggerType().trim().toUpperCase(Locale.ROOT)));
        }
        if (notBlank(query.taskKey())) {
            cond = DSL.and(cond, t.field("task_key", String.class).eq(query.taskKey().trim()));
        }
        return cond;
    }

    // ------------------------------------------------------------------
    // 静态工具（供 JobExecutor 复用）
    // ------------------------------------------------------------------

    /** 宽松解析触发类型：非法/空返回 null（用于读取存量数据，不抛异常）。 */
    public static JobTriggerType triggerTypeOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return JobTriggerType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 宽松解析间隔单位：非法/空返回 null。 */
    public static JobIntervalUnit intervalUnitOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return JobIntervalUnit.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 严格解析触发类型：非法/空抛 400（用于请求参数）。 */
    private static JobTriggerType requireTriggerType(String value) {
        JobTriggerType type = triggerTypeOrNull(value);
        if (type == null) {
            throw BusinessException.badRequest("触发类型非法：" + value);
        }
        return type;
    }

    private static String intervalLabel(Integer value, JobIntervalUnit unit) {
        if (value == null || unit == null) {
            return null;
        }
        return value + " " + unit.getLabel();
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZONE).toInstant();
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    private static String normalizeGroup(String group) {
        return blankToNull(group) == null ? DEFAULT_GROUP : group.trim();
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
