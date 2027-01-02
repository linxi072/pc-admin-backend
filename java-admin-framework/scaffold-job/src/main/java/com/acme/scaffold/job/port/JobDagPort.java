package com.acme.scaffold.job.port;

import com.acme.scaffold.job.entity.SysJobDO;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 任务依赖编排（DAG）持久化端口：隔离 {@code sys_job} 的读取与「完成驱动」所需的写回，
 * 业务编排逻辑（{@link com.acme.scaffold.job.service.JobDagService}）只依赖本接口，不触碰 jOOQ DSL。
 *
 * <p>依赖边以 {@code sys_job.depends_on}（JSON 数组文本）存储；本端口负责：
 * <ul>
 *   <li>构建「被依赖者 → 依赖者」的反向索引（{@link #findDependents} / {@link #dependentIds} / {@link #dependentsMap}）；</li>
 *   <li>提供任务读取与存在性集合（{@link #findById} / {@link #allIds}）；</li>
 *   <li>提供完成驱动所需的精确状态写回（{@link #setRunning} / {@link #setStatus}）。</li>
 * </ul>
 */
public interface JobDagPort {

    /** 所有未删除任务的主键集合（用于依赖存在性校验）。 */
    Set<Long> allIds();

    /** 按 ID 加载任务（已删除或不存在返回 empty）。 */
    Optional<SysJobDO> findById(Long id);

    /**
     * 有界读取处于 WAITING 挂起态的任务，供周期兜底扫描补齐事件驱动偶发丢失的下游触发。
     * 默认空实现，避免历史测试桩被迫跟随接口变更。
     */
    default List<SysJobDO> findWaiting() {
        return List.of();
    }

    /** 返回依赖指定任务的所有任务（被依赖者 → 依赖者 的反向索引）。 */
    List<SysJobDO> findDependents(Long id);

    /** 依赖指定任务的任务 ID 列表（与 {@link #findDependents} 等价，仅返回 ID）。 */
    List<Long> dependentIds(Long id);

    /** 批量返回「任务ID → 依赖它的任务ID列表」映射，用于列表/详情批量填充。 */
    Map<Long, List<Long>> dependentsMap(Set<Long> ids);

    /**
     * 原子占位：仅当任务当前仍为 WAITING 时翻为 RUNNING 并登记调度引用与下次执行时间。
     *
     * @return 是否由本调用方赢得竞争（受影响行数 = 1）
     */
    boolean claimRunning(Long id, String schedulerRef, LocalDateTime nextFireTime);

    /** 将任务状态置为 RUNNING 并记录调度引用与下次执行时间（完成驱动即时触发时调用）。 */
    void setRunning(Long id, String schedulerRef, LocalDateTime nextFireTime);

    /** 仅更新任务调度状态（精确写，不触碰其他列）。 */
    void setStatus(Long id, String status);

    /**
     * 条件回滚 DAG 占位：仅当状态仍为 RUNNING 且调度引用仍是本次 CAS 写入的临时占位时，
     * 才恢复 WAITING 并清空 scheduler_ref / next_fire_time。
     *
     * <p>避免管理员在 CAS 之后执行 pause/delete 时被无条件回滚复活，
     * 也避免 {@code dag-pending-*} 伪引用遗留到后续 cancelSchedule。</p>
     *
     * @return 是否由本调用方完成回滚（false 表示记录已被管理员接管或删除）
     */
    boolean rollbackToWaiting(Long id, String expectedSchedulerRef);
}
