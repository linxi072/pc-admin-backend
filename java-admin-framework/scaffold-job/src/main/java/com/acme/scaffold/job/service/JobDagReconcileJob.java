package com.acme.scaffold.job.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * DAG 下游就绪兜底扫描（周期执行）：自愈「上游已成功但下游仍 WAITING」的悬挂依赖。
 *
 * <p>正常路径由 {@link JobExecutor} 在结果提交后经 {@code afterCommit} 驱动下游；
 * 若事件回调丢失或瞬时故障超出有限重试，本任务通过 {@code WAITING → RUNNING} CAS
 * 抢占触发权补驱动，不会重复调度已运行的下游。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JobDagReconcileJob {

    private final JobDagService jobDagService;

    @Scheduled(fixedDelayString = "${app.job.dag-reconcile-interval-ms:60000}",
            initialDelayString = "${app.job.dag-reconcile-initial-delay-ms:60000}")
    public void reconcile() {
        try {
            int triggered = jobDagService.reconcileReadyWaiting();
            if (triggered > 0) {
                log.info("DAG 周期兜底已驱动就绪下游任务数量={}", triggered);
            }
        } catch (Exception e) {
            log.warn("DAG 周期兜底扫描失败，下轮重试", e);
        }
    }
}
