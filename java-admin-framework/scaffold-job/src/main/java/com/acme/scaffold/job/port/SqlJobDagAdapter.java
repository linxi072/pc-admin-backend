package com.acme.scaffold.job.port;

import com.acme.scaffold.job.domain.JobDagRules;
import com.acme.scaffold.job.domain.JobStatus;
import com.acme.scaffold.job.entity.SysJobDO;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.ArrayList;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 基于手写 jOOQ DSL 的 {@link JobDagPort} 实现：从 {@code sys_job} 全量加载并构建反向依赖索引。
 *
 * <p>由于任务依赖图规模很小（平台级定时任务通常数十到数百条），每次调用全量加载并内存构建索引，
 * 避免为依赖查询引入额外索引或复杂递归 SQL，逻辑清晰且易于单测。
 *
 * <p>状态写回（{@link #setRunning} / {@link #setStatus}）使用精确列更新，
 * 仅写目标列、不触碰统计数据等其他字段（规避 {@code new SysJobDO()} 默认值污染的问题）。
 */
@Component
@RequiredArgsConstructor
public class SqlJobDagAdapter implements JobDagPort {
    private static final SqlTables.TableRef SYS_JOB = SqlTables.SYS_JOB;

    private final DSLContext dsl;

    private Map<Long, SysJobDO> loadAll() {
        List<SysJobDO> all = SqlWriters.fetchList(dsl, SYS_JOB, SysJobDO.class,
                SqlWriters.notDeleted(SYS_JOB));
        Map<Long, SysJobDO> map = new HashMap<>();
        for (SysJobDO j : all) {
            map.put(j.getId(), j);
        }
        return map;
    }

    @Override
    public Set<Long> allIds() {
        return loadAll().keySet();
    }

    @Override
    public Optional<SysJobDO> findById(Long id) {
        return Optional.ofNullable(SqlWriters.fetchById(dsl, SYS_JOB, SysJobDO.class, id));
    }

    @Override
    public List<SysJobDO> findWaiting() {
        return SqlWriters.fetchListBounded(dsl, SYS_JOB, SysJobDO.class,
                SqlWriters.notDeleted(SYS_JOB)
                        .and(SYS_JOB.field("status", String.class).eq(JobStatus.WAITING.name())),
                500, SYS_JOB.field("id", Long.class).asc());
    }

    @Override
    public List<SysJobDO> findDependents(Long id) {
        List<Long> ids = dependentIds(id);
        Map<Long, SysJobDO> all = loadAll();
        List<SysJobDO> result = new ArrayList<>();
        for (Long did : ids) {
            SysJobDO j = all.get(did);
            if (j != null) {
                result.add(j);
            }
        }
        return result;
    }

    @Override
    public List<Long> dependentIds(Long id) {
        Map<Long, SysJobDO> all = loadAll();
        List<Long> result = new ArrayList<>();
        for (SysJobDO j : all.values()) {
            if (JobDagRules.parseDependsOn(j.getDependsOn()).contains(id)) {
                result.add(j.getId());
            }
        }
        return result;
    }

    @Override
    public Map<Long, List<Long>> dependentsMap(Set<Long> ids) {
        Map<Long, SysJobDO> all = loadAll();
        Map<Long, List<Long>> map = new HashMap<>();
        for (Long id : ids) {
            map.put(id, new ArrayList<>());
        }
        for (SysJobDO j : all.values()) {
            for (Long dep : JobDagRules.parseDependsOn(j.getDependsOn())) {
                if (map.containsKey(dep)) {
                    map.get(dep).add(j.getId());
                }
            }
        }
        return map;
    }

    @Override
    public boolean claimRunning(Long id, String schedulerRef, LocalDateTime nextFireTime) {
        var t = SYS_JOB;
        return dsl.update(t.table())
                .set(t.field("status", String.class), JobStatus.RUNNING.name())
                .set(t.field("scheduler_ref", String.class), schedulerRef)
                .set(t.field("next_fire_time", LocalDateTime.class), nextFireTime)
                .where(SqlWriters.withTenant(t, t.field("id", Long.class).eq(id)
                        .and(t.field("status", String.class).eq(JobStatus.WAITING.name()))))
                .execute() > 0;
    }

    @Override
    public void setRunning(Long id, String schedulerRef, LocalDateTime nextFireTime) {
        var t = SYS_JOB;
        dsl.update(t.table())
                .set(t.field("status", String.class), JobStatus.RUNNING.name())
                .set(t.field("scheduler_ref", String.class), schedulerRef)
                .set(t.field("next_fire_time", LocalDateTime.class), nextFireTime)
                .where(SqlWriters.withTenant(t, t.field("id", Long.class).eq(id)))
                .execute();
    }

    @Override
    public void setStatus(Long id, String status) {
        var t = SYS_JOB;
        dsl.update(t.table())
                .set(t.field("status", String.class), status)
                .where(SqlWriters.withTenant(t, t.field("id", Long.class).eq(id)))
                .execute();
    }

    @Override
    public boolean rollbackToWaiting(Long id, String expectedSchedulerRef) {
        var t = SYS_JOB;
        return dsl.update(t.table())
                .set(t.field("status", String.class), JobStatus.WAITING.name())
                .set(t.field("scheduler_ref", String.class), (String) null)
                .set(t.field("next_fire_time", LocalDateTime.class), (LocalDateTime) null)
                .where(SqlWriters.withTenant(t, SqlWriters.notDeleted(t)
                        .and(t.field("id", Long.class).eq(id))
                        .and(t.field("status", String.class).eq(JobStatus.RUNNING.name()))
                        .and(t.field("scheduler_ref", String.class).eq(expectedSchedulerRef))))
                .execute() > 0;
    }
}
