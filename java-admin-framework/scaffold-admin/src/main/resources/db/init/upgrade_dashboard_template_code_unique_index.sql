-- 存量库升级：为 sys_dashboard_template 补「未删除模板编码租户内唯一」约束。
-- 新库无需执行：db/init/ddl.sql 已内联生成列 template_code_active 与唯一索引
-- uk_dashboard_template_code_active(tenant_id, template_code_active)，并移除被其
-- 左前缀覆盖的普通索引 idx_dashboard_template_tenant_code。
-- 执行约束：先备份、建议停写窗口内执行；加列与建索引均带存在性守卫（information_schema + PREPARE/EXECUTE 动态 SQL，非存储过程），可安全重复执行；去重 DELETE 天然幂等。
-- 前置检查（应为 0 行）：
--   SELECT column_name FROM information_schema.COLUMNS
--   WHERE table_schema = DATABASE() AND table_name = 'sys_dashboard_template'
--     AND column_name = 'template_code_active';
USE `scaffold`;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'sys_dashboard_template' AND column_name = 'template_code_active');
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE `sys_dashboard_template`
    ADD COLUMN `template_code_active` VARCHAR(64)
    GENERATED ALWAYS AS (CASE WHEN `deleted` = 0 THEN `template_code` ELSE NULL END) STORED',
    'SELECT ''template_code_active 列已存在，跳过加列'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 去重：同一租户内同一未删除模板编码只保留一条，优先高版本、其次最新 id；
-- 逻辑删除行不会进入唯一键（生成列为 NULL），无需清理。
-- 注意：template_code 是前端取布局模板的绑定键，被去重模板若有外发引用
-- （菜单/看板配置指向其编码）须先归并到保留模板后再执行。
DELETE r FROM `sys_dashboard_template` r
JOIN (
    SELECT id FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY tenant_id, template_code_active
                   ORDER BY version DESC, id DESC
               ) AS rn
        FROM `sys_dashboard_template`
        WHERE template_code_active IS NOT NULL
    ) ranked
    WHERE rn > 1
) dup ON dup.id = r.id;

SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'sys_dashboard_template' AND index_name = 'uk_dashboard_template_code_active');
SET @ddl := IF(@idx_exists = 0,
    'CREATE UNIQUE INDEX `uk_dashboard_template_code_active`
    ON `sys_dashboard_template` (`tenant_id`, `template_code_active`)',
    'SELECT ''uk_dashboard_template_code_active 索引已存在，跳过建索引'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 可选清理：唯一索引建好后，原普通索引 idx_dashboard_template_tenant_code 的
-- (tenant_id, template_code) 查询已由唯一索引左前缀覆盖，可按需移除（存在性守卫）。
SET @old_idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'sys_dashboard_template' AND index_name = 'idx_dashboard_template_tenant_code');
SET @ddl := IF(@old_idx_exists > 0,
    'DROP INDEX `idx_dashboard_template_tenant_code` ON `sys_dashboard_template`',
    'SELECT ''idx_dashboard_template_tenant_code 已不存在，跳过移除'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
