-- ============================================================
-- 存量库增量升级脚本（V1.1.0）：sys_notification_digest 唯一键
--
-- 背景：通知摘要 enqueue 以 (user_id, channel, msg_type) 为键做「先查后插」合并，
--       类注释声明唯一键 uk_user_channel_type 兜底并发，但存量库 DDL 未建该键；
--       并发通知会插入多条聚合行，导致重复摘要投递。本脚本供已部署环境补齐，
--       db/init/ddl.sql 对全新空库已内联该约束，无需执行。
--
-- 执行前提：
--   1) 停写窗口或低峰期执行，先全量备份 sys_notification_digest；
--   2) 库名须与 DB_PRIMARY_URL 一致（默认 scaffold），按需修改下方 USE；
--   3) 必须使用 MySQL 8.0+ 客户端（含窗口函数与 information_schema 守卫）；
--   4) 先执行「步骤 1 冲突预检」，存在重复行时按步骤 2 合并去重，
--      再执行步骤 3 加唯一键；重复执行本脚本安全（幂等）。
-- ============================================================

USE `scaffold`;

-- ---------- 步骤 1：冲突预检（只读；有返回行说明不能直接加唯一键） ----------
SELECT `user_id`, `channel`, `msg_type`, COUNT(*) AS `dup_count`
FROM `sys_notification_digest`
GROUP BY `user_id`, `channel`, `msg_type`
HAVING COUNT(*) > 1;

-- ---------- 步骤 2：可选合并去重（默认注释；确认后手工放开） ----------
-- 将同键重复行的 item_count / items_json 合并至每组最早一行（first_at、id 升序），
-- 再删除其余重复行，避免历史聚合条目丢失：
-- UPDATE `sys_notification_digest` keep
-- JOIN (
--     SELECT `user_id`, `channel`, `msg_type`,
--            SUM(`item_count`) AS `total_count`,
--            MIN(`first_at`) AS `earliest_first`,
--            MAX(`last_at`) AS `latest_last`
--     FROM `sys_notification_digest`
--     GROUP BY `user_id`, `channel`, `msg_type`
--     HAVING COUNT(*) > 1
-- ) agg ON agg.`user_id` = keep.`user_id`
--       AND agg.`channel` = keep.`channel`
--       AND agg.`msg_type` = keep.`msg_type`
--       AND keep.`id` = (
--           SELECT MIN(d2.`id`) FROM `sys_notification_digest` d2
--           WHERE d2.`user_id` = agg.`user_id`
--             AND d2.`channel` = agg.`channel`
--             AND d2.`msg_type` = agg.`msg_type`
--       )
-- SET keep.`item_count` = agg.`total_count`,
--     keep.`first_at` = agg.`earliest_first`,
--     keep.`last_at` = agg.`latest_last`;
--
-- DELETE r FROM `sys_notification_digest` r
-- JOIN (
--     SELECT `id` FROM (
--         SELECT `id`,
--                ROW_NUMBER() OVER (
--                    PARTITION BY `user_id`, `channel`, `msg_type`
--                    ORDER BY `id` ASC
--                ) AS `rn`
--         FROM `sys_notification_digest`
--     ) ranked
--     WHERE ranked.`rn` > 1
-- ) dup ON dup.`id` = r.`id`;

-- ---------- 步骤 3：幂等补齐唯一键（information_schema 守卫，可重复执行） ----------
SET @idx_exists := (
    SELECT COUNT(*)
    FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE()
      AND `TABLE_NAME` = 'sys_notification_digest'
      AND `INDEX_NAME` = 'uk_user_channel_type'
);
SET @ddl_sql := IF(
    @idx_exists = 0,
    'ALTER TABLE `sys_notification_digest` ADD UNIQUE KEY `uk_user_channel_type` (`user_id`, `channel`, `msg_type`)',
    'SELECT ''uk_user_channel_type already exists'' AS `info`'
);
PREPARE stmt FROM @ddl_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 步骤 4：验证 ----------
SELECT `INDEX_NAME`, `COLUMN_NAME`, `SEQ_IN_INDEX`
FROM `information_schema`.`STATISTICS`
WHERE `TABLE_SCHEMA` = DATABASE()
  AND `TABLE_NAME` = 'sys_notification_digest'
  AND `INDEX_NAME` = 'uk_user_channel_type'
ORDER BY `SEQ_IN_INDEX`;
