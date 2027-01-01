-- ============================================================
-- 存量库增量升级脚本（V1.1.0）：通知偏好 / 免打扰唯一键
--
-- 背景：NotificationPreferenceService.update 与 NotificationQuietHoursService.update
--       均采用「先查后插」，类注释声明唯一键兜底并发，但存量库 DDL 未建对应键；
--       并发自服务更新会插入重复行，导致订阅矩阵与免打扰时段判定不确定。
--       db/init/ddl.sql 对全新空库已内联两处约束，本脚本供已部署环境补齐。
--
-- 执行前提：
--   1) 停写窗口或低峰期执行，先备份两张表；
--   2) 库名须与 DB_PRIMARY_URL 一致（默认 scaffold），按需修改下方 USE；
--   3) 先执行「步骤 1 冲突预检」，存在重复行时按步骤 2 去重，再执行步骤 3；
--      重复执行本脚本安全（幂等）。
-- ============================================================

USE `scaffold`;

-- ---------- 步骤 1：冲突预检（只读；有返回行说明不能直接加唯一键） ----------
SELECT `tenant_id`, `user_id`, `channel`, `msg_type`, COUNT(*) AS `dup_count`
FROM `sys_notification_preference`
GROUP BY `tenant_id`, `user_id`, `channel`, `msg_type`
HAVING COUNT(*) > 1;

SELECT `tenant_id`, `user_id`, COUNT(*) AS `dup_count`
FROM `sys_notification_quiet_hours`
GROUP BY `tenant_id`, `user_id`
HAVING COUNT(*) > 1;

-- ---------- 步骤 2：保留最新一行去重（默认注释；确认后手工放开） ----------
-- DELETE p FROM `sys_notification_preference` p
-- JOIN (
--     SELECT `id` FROM (
--         SELECT `id`, ROW_NUMBER() OVER (
--             PARTITION BY `tenant_id`, `user_id`, `channel`, `msg_type`
--             ORDER BY `updated_at` DESC, `id` DESC
--         ) AS `rn`
--         FROM `sys_notification_preference`
--     ) ranked WHERE ranked.`rn` > 1
-- ) dup ON dup.`id` = p.`id`;
--
-- DELETE q FROM `sys_notification_quiet_hours` q
-- JOIN (
--     SELECT `id` FROM (
--         SELECT `id`, ROW_NUMBER() OVER (
--             PARTITION BY `tenant_id`, `user_id`
--             ORDER BY `updated_at` DESC, `id` DESC
--         ) AS `rn`
--         FROM `sys_notification_quiet_hours`
--     ) ranked WHERE ranked.`rn` > 1
-- ) dup ON dup.`id` = q.`id`;

-- ---------- 步骤 3：幂等补齐唯一键（information_schema 守卫，可重复执行） ----------
SET @pref_idx_exists := (
    SELECT COUNT(*)
    FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE()
      AND `TABLE_NAME` = 'sys_notification_preference'
      AND `INDEX_NAME` = 'uk_pref_tenant_user_channel_type'
);
SET @pref_ddl_sql := IF(
    @pref_idx_exists = 0,
    'ALTER TABLE `sys_notification_preference` ADD UNIQUE KEY `uk_pref_tenant_user_channel_type` (`tenant_id`, `user_id`, `channel`, `msg_type`)',
    'SELECT ''uk_pref_tenant_user_channel_type already exists'' AS `info`'
);
PREPARE pref_stmt FROM @pref_ddl_sql;
EXECUTE pref_stmt;
DEALLOCATE PREPARE pref_stmt;

SET @quiet_idx_exists := (
    SELECT COUNT(*)
    FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE()
      AND `TABLE_NAME` = 'sys_notification_quiet_hours'
      AND `INDEX_NAME` = 'uk_quiet_tenant_user'
);
SET @quiet_ddl_sql := IF(
    @quiet_idx_exists = 0,
    'ALTER TABLE `sys_notification_quiet_hours` ADD UNIQUE KEY `uk_quiet_tenant_user` (`tenant_id`, `user_id`)',
    'SELECT ''uk_quiet_tenant_user already exists'' AS `info`'
);
PREPARE quiet_stmt FROM @quiet_ddl_sql;
EXECUTE quiet_stmt;
DEALLOCATE PREPARE quiet_stmt;

-- ---------- 步骤 4：验证 ----------
SELECT `TABLE_NAME`, `INDEX_NAME`, `COLUMN_NAME`, `SEQ_IN_INDEX`
FROM `information_schema`.`STATISTICS`
WHERE `TABLE_SCHEMA` = DATABASE()
  AND `TABLE_NAME` IN ('sys_notification_preference', 'sys_notification_quiet_hours')
  AND `INDEX_NAME` IN ('uk_pref_tenant_user_channel_type', 'uk_quiet_tenant_user')
ORDER BY `TABLE_NAME`, `INDEX_NAME`, `SEQ_IN_INDEX`;
