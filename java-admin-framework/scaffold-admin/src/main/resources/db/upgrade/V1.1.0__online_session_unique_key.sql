-- ============================================================
-- 存量库增量升级脚本（V1.1.0）：sys_online_session 业务唯一键
--
-- 背景：OnlineUserService.registerSession 以 (tenant_id, user_id, device_id)
--       为业务键做「先查后插」upsert，但存量库未建唯一约束；同设备并发登录会
--       插入重复在线会话行，导致强制下线、心跳与挤占判定口径不确定。
--       db/init/ddl.sql 对全新空库已内联该约束，本脚本供已部署环境补齐。
--
-- 执行前提：
--   1) 停写窗口或低峰期执行，先全量备份 sys_online_session；
--   2) 库名须与 DB_PRIMARY_URL 一致（默认 scaffold），按需修改下方 USE；
--   3) 必须先执行「步骤 1 冲突预检」，存在重复行时按步骤 2 人工确认并去重，
--      再执行步骤 3 加唯一键；重复执行本脚本安全（幂等）。
--
-- 说明：MySQL 唯一索引允许 device_id 为 NULL 的多行并存；本约束覆盖携带
--       X-Device-Id 的浏览器/客户端会话（业务键同源）。无设备标识的机器客户端
--       按 OnlineSessionFilter 约定跳过会话校验与心跳。
-- ============================================================

USE `scaffold`;

-- ---------- 步骤 1：冲突预检（只读；有返回行说明不能直接加唯一键） ----------
SELECT `tenant_id`, `user_id`, `device_id`, COUNT(*) AS `dup_count`
FROM `sys_online_session`
WHERE `device_id` IS NOT NULL
GROUP BY `tenant_id`, `user_id`, `device_id`
HAVING COUNT(*) > 1;

-- ---------- 步骤 2：可选去重（默认注释；确认同键重复行后手工放开） ----------
-- 保留每组最近活跃、最后更新的一行，删除其余重复行：
-- DELETE s FROM `sys_online_session` s
-- JOIN (
--     SELECT `id` FROM (
--         SELECT `id`, ROW_NUMBER() OVER (
--             PARTITION BY `tenant_id`, `user_id`, `device_id`
--             ORDER BY `last_active_at` DESC, `login_at` DESC, `id` DESC
--         ) AS `rn`
--         FROM `sys_online_session`
--         WHERE `device_id` IS NOT NULL
--     ) ranked WHERE ranked.`rn` > 1
-- ) dup ON dup.`id` = s.`id`;

-- ---------- 步骤 3：幂等补齐唯一键（information_schema 守卫，可重复执行） ----------
SET @idx_exists := (
    SELECT COUNT(*)
    FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE()
      AND `TABLE_NAME` = 'sys_online_session'
      AND `INDEX_NAME` = 'uk_online_session_tenant_user_device'
);
SET @ddl_sql := IF(
    @idx_exists = 0,
    'ALTER TABLE `sys_online_session` ADD UNIQUE KEY `uk_online_session_tenant_user_device` (`tenant_id`, `user_id`, `device_id`)',
    'SELECT ''uk_online_session_tenant_user_device already exists'' AS `info`'
);
PREPARE stmt FROM @ddl_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 步骤 4：验证 ----------
SELECT `INDEX_NAME`, `COLUMN_NAME`, `SEQ_IN_INDEX`
FROM `information_schema`.`STATISTICS`
WHERE `TABLE_SCHEMA` = DATABASE()
  AND `TABLE_NAME` = 'sys_online_session'
  AND `INDEX_NAME` = 'uk_online_session_tenant_user_device'
ORDER BY `SEQ_IN_INDEX`;
