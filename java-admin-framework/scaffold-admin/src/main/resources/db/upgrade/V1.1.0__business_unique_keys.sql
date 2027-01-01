-- ============================================================
-- 存量库增量升级脚本（V1.1.0）：数据权限 / 工作流设计 / 脱敏策略唯一键
--
-- 背景：RoleDataScopeService、WorkflowDesignService、MaskStrategyService 均声明
--       依赖唯一键兜底并发，但存量库 DDL 未建对应键；并发写入会产生重复规则、
--       重复流程设计或重复脱敏策略。db/init/ddl.sql 对全新空库已内联三处约束，
--       本脚本供已部署环境补齐。
--
-- 执行前提：
--   1) 停写窗口或低峰期执行，先备份三张表；
--   2) 库名须与 DB_PRIMARY_URL 一致（默认 scaffold），按需修改下方 USE；
--   3) 先执行「步骤 1 冲突预检」，存在重复行时按步骤 2 处理，再执行步骤 3；
--      重复执行本脚本安全（幂等）。
-- ============================================================

USE `scaffold`;

-- ---------- 步骤 1：冲突预检（只读；有返回行说明不能直接加唯一键） ----------
SELECT `tenant_id`, `role_id`, `resource_code`, COUNT(*) AS `dup_count`
FROM `sys_role_data_scope`
GROUP BY `tenant_id`, `role_id`, `resource_code`
HAVING COUNT(*) > 1;

-- 含逻辑删除墓碑行，因为 uk_tenant_key 覆盖全表
SELECT `tenant_id`, `process_key`, COUNT(*) AS `dup_count`
FROM `wf_workflow_design`
GROUP BY `tenant_id`, `process_key`
HAVING COUNT(*) > 1;

-- 含逻辑删除墓碑行，因为 uk_tenant_code 覆盖全表
SELECT `tenant_id`, `strategy_code`, COUNT(*) AS `dup_count`
FROM `sys_mask_strategy`
GROUP BY `tenant_id`, `strategy_code`
HAVING COUNT(*) > 1;

-- ---------- 步骤 2：冲突处理（默认注释；确认后手工放开） ----------
-- 数据权限规则：保留每组最新一行，删除其余重复行。
-- DELETE r FROM `sys_role_data_scope` r
-- JOIN (
--     SELECT `id` FROM (
--         SELECT `id`, ROW_NUMBER() OVER (
--             PARTITION BY `tenant_id`, `role_id`, `resource_code`
--             ORDER BY `updated_at` DESC, `id` DESC
--         ) AS `rn`
--         FROM `sys_role_data_scope`
--     ) ranked WHERE ranked.`rn` > 1
-- ) dup ON dup.`id` = r.`id`;
--
-- 工作流设计 / 脱敏策略：逻辑删除墓碑行先加墓碑后缀释放唯一键，
-- 未删除重复行须人工确认保留哪一条后再删多余行。
-- UPDATE `wf_workflow_design` SET `process_key` = CONCAT(LEFT(`process_key`, 100), '_del_', `id`)
-- WHERE `deleted` = 1 AND `process_key` NOT LIKE '%\_del\_%' ESCAPE '\';
-- UPDATE `sys_mask_strategy` SET `strategy_code` = CONCAT(LEFT(`strategy_code`, 36), '_del_', `id`)
-- WHERE `deleted` = 1 AND `strategy_code` NOT LIKE '%\_del\_%' ESCAPE '\';

-- ---------- 步骤 3：幂等补齐唯一键（information_schema 守卫，可重复执行） ----------
SET @idx_exists := (
    SELECT COUNT(*) FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE() AND `TABLE_NAME` = 'sys_role_data_scope'
      AND `INDEX_NAME` = 'uk_role_resource'
);
SET @ddl_sql := IF(
    @idx_exists = 0,
    'ALTER TABLE `sys_role_data_scope` ADD UNIQUE KEY `uk_role_resource` (`tenant_id`, `role_id`, `resource_code`)',
    'SELECT ''uk_role_resource already exists'' AS `info`'
);
PREPARE stmt FROM @ddl_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx_exists := (
    SELECT COUNT(*) FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE() AND `TABLE_NAME` = 'wf_workflow_design'
      AND `INDEX_NAME` = 'uk_tenant_key'
);
SET @ddl_sql := IF(
    @idx_exists = 0,
    'ALTER TABLE `wf_workflow_design` ADD UNIQUE KEY `uk_tenant_key` (`tenant_id`, `process_key`)',
    'SELECT ''uk_tenant_key already exists'' AS `info`'
);
PREPARE stmt FROM @ddl_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx_exists := (
    SELECT COUNT(*) FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE() AND `TABLE_NAME` = 'sys_mask_strategy'
      AND `INDEX_NAME` = 'uk_tenant_code'
);
SET @ddl_sql := IF(
    @idx_exists = 0,
    'ALTER TABLE `sys_mask_strategy` ADD UNIQUE KEY `uk_tenant_code` (`tenant_id`, `strategy_code`)',
    'SELECT ''uk_tenant_code already exists'' AS `info`'
);
PREPARE stmt FROM @ddl_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- 步骤 4：验证 ----------
SELECT `TABLE_NAME`, `INDEX_NAME`, `COLUMN_NAME`, `SEQ_IN_INDEX`
FROM `information_schema`.`STATISTICS`
WHERE `TABLE_SCHEMA` = DATABASE()
  AND `INDEX_NAME` IN ('uk_role_resource', 'uk_tenant_key', 'uk_tenant_code')
ORDER BY `TABLE_NAME`, `INDEX_NAME`, `SEQ_IN_INDEX`;
