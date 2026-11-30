-- 存量库升级：为 sys_menu 补「未删除菜单编码全局唯一」约束。
-- 新库无需执行：db/init/ddl.sql 已内联生成列 menu_code_active 与唯一索引 uk_menu_code_active。
-- 执行约束：先备份、建议停写窗口内执行；加列与建索引均带存在性守卫（information_schema + PREPARE/EXECUTE 动态 SQL，非存储过程），可安全重复执行；去重 DELETE 天然幂等。
-- 前置检查（应为 0 行）：
--   SELECT column_name FROM information_schema.COLUMNS
--   WHERE table_schema = DATABASE() AND table_name = 'sys_menu'
--     AND column_name = 'menu_code_active';
USE `scaffold`;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'sys_menu' AND column_name = 'menu_code_active');
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE `sys_menu`
    ADD COLUMN `menu_code_active` VARCHAR(64)
    GENERATED ALWAYS AS (CASE WHEN `deleted` = 0 THEN `menu_code` ELSE NULL END) STORED',
    'SELECT ''menu_code_active 列已存在，跳过加列'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 去重：同一未删除菜单编码只保留一条，保留最新 id（sys_menu 无 version 列）；
-- 逻辑删除行不会进入唯一键（生成列为 NULL），无需清理。
-- 注意：menu_code 是种子数据、功能门控与前端路由的绑定键，sys_role_menu 按菜单 id 绑定——
-- 被去重菜单的角色绑定须先归并到保留菜单（或确认无绑定）后再执行本脚本。
DELETE r FROM `sys_menu` r
JOIN (
    SELECT id FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY menu_code_active
                   ORDER BY id DESC
               ) AS rn
        FROM `sys_menu`
        WHERE menu_code_active IS NOT NULL
    ) ranked
    WHERE rn > 1
) dup ON dup.id = r.id;

SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'sys_menu' AND index_name = 'uk_menu_code_active');
SET @ddl := IF(@idx_exists = 0,
    'CREATE UNIQUE INDEX `uk_menu_code_active`
    ON `sys_menu` (`menu_code_active`)',
    'SELECT ''uk_menu_code_active 索引已存在，跳过建索引'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
