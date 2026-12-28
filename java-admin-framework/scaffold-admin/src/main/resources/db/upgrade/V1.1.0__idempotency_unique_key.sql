-- ============================================================
-- 存量库增量升级脚本（V1.1.0）：sys_idempotency_record 幂等唯一键
--
-- 背景：写接口幂等并发抢占依赖 (tenant_id, idempotency_key, api_scope)
--       唯一约束；db/init/ddl.sql 对全新空库已内联该约束，本脚本供
--       V1.0.9 及更早版本已部署的存量库补齐，避免并发重复执行业务。
--
-- 执行前提：
--   1) 停写窗口或低峰期执行，先全量备份 sys_idempotency_record；
--   2) 库名须与 DB_PRIMARY_URL 一致（默认 scaffold），按需修改下方 USE；
--   3) 必须使用 MySQL 8.0+ 客户端（含窗口函数与 information_schema 守卫）；
--   4) 先执行「步骤 1 冲突预检」，存在重复行时按步骤 2 人工确认并去重，
--      再执行步骤 3 加唯一键；重复执行本脚本安全（幂等）。
-- ============================================================

USE `scaffold`;

-- ---------- 步骤 1：冲突预检（只读；有返回行说明不能直接加唯一键） ----------
SELECT `tenant_id`, `idempotency_key`, `api_scope`, COUNT(*) AS `dup_count`
FROM `sys_idempotency_record`
GROUP BY `tenant_id`, `idempotency_key`, `api_scope`
HAVING COUNT(*) > 1;

-- ---------- 步骤 2：可选去重（默认注释；确认冲突仅在同键同作用域内后手工放开） ----------
-- 保留每组最新一条（created_at、id 降序），删除历史重复行：
-- DELETE r FROM `sys_idempotency_record` r
-- JOIN (
--     SELECT `id` FROM (
--         SELECT `id`,
--                ROW_NUMBER() OVER (
--                    PARTITION BY `tenant_id`, `idempotency_key`, `api_scope`
--                    ORDER BY `created_at` DESC, `id` DESC
--                ) AS `rn`
--         FROM `sys_idempotency_record`
--     ) ranked
--     WHERE ranked.`rn` > 1
-- ) dup ON dup.`id` = r.`id`;

-- ---------- 步骤 3：幂等补齐唯一键（information_schema 守卫，可重复执行） ----------
SET @idx_exists := (
    SELECT COUNT(*)
    FROM `information_schema`.`STATISTICS`
    WHERE `TABLE_SCHEMA` = DATABASE()
      AND `TABLE_NAME` = 'sys_idempotency_record'
      AND `INDEX_NAME` = 'uk_idempotency_tenant_key_scope'
);
SET @ddl_sql := IF(
    @idx_exists = 0,
    'ALTER TABLE `sys_idempotency_record` ADD UNIQUE KEY `uk_idempotency_tenant_key_scope` (`tenant_id`, `idempotency_key`, `api_scope`)',
    'SELECT ''uk_idempotency_tenant_key_scope already exists'' AS `info`'
);
PREPARE stmt FROM @ddl_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 步骤 4：验证 ----------
SELECT `INDEX_NAME`, `COLUMN_NAME`, `SEQ_IN_INDEX`
FROM `information_schema`.`STATISTICS`
WHERE `TABLE_SCHEMA` = DATABASE()
  AND `TABLE_NAME` = 'sys_idempotency_record'
  AND `INDEX_NAME` = 'uk_idempotency_tenant_key_scope'
ORDER BY `SEQ_IN_INDEX`;
