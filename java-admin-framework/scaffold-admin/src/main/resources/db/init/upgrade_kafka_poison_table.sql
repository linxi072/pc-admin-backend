-- 存量库升级：新增毒消息（死信）持久化表 sys_kafka_poison（有序消费死信重启不丢）。
-- 背景：R35 之前死信存储为进程内存态（重启清零），R36 起经 PoisonMessageStore 端口落库；
-- 本表承接 DslPoisonMessageStore 的读写。列结构与 db/init/ddl.sql 严格一致——
-- 平台级运维留痕（消费容器运行于无 TenantContext 的后台线程），无 tenant_id 列；
-- 无 deleted / version 列：补偿（重试/丢弃）即物理删行。
-- 执行约束：CREATE TABLE 带存在性守卫（information_schema + PREPARE/EXECUTE 动态 SQL，
-- 非存储过程），可安全重复执行；新库由 db/init/ddl.sql 直接初始化，无须执行本脚本。
USE `scaffold`;

-- 存在性守卫：表已存在则跳过建表（幂等）
SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE table_schema = DATABASE() AND table_name = 'sys_kafka_poison');
SET @ddl := IF(@tbl_exists = 0,
    'CREATE TABLE `sys_kafka_poison` ('
        || '`id`              BIGINT UNSIGNED NOT NULL, '
        || '`poison_id`       VARCHAR(36)   NOT NULL, '
        || '`topic`           VARCHAR(255)  NOT NULL, '
        || '`partition`       INT           NOT NULL, '
        || '`offset`          BIGINT        NOT NULL, '
        || '`msg_key`         VARCHAR(255)  NULL, '
        || '`payload_preview` VARCHAR(255)  NULL, '
        || '`attempts`        INT           NOT NULL, '
        || '`last_error`      VARCHAR(1024) NULL, '
        || '`detected_at`     BIGINT        NOT NULL, '
        || '`created_at`      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3), '
        || '`updated_at`      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)'
        || ') ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci',
    'SELECT ''sys_kafka_poison 表已存在，跳过创建'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 索引同样带存在性守卫（幂等）
SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'sys_kafka_poison'
      AND index_name = 'uk_kafka_poison_poison_id');
SET @ddl := IF(@idx_exists = 0,
    'CREATE UNIQUE INDEX `uk_kafka_poison_poison_id` ON `sys_kafka_poison` (`poison_id`)',
    'SELECT ''索引 uk_kafka_poison_poison_id 已存在，跳过'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @idx_exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'sys_kafka_poison'
      AND index_name = 'idx_kafka_poison_detected');
SET @ddl := IF(@idx_exists = 0,
    'CREATE INDEX `idx_kafka_poison_detected` ON `sys_kafka_poison` (`detected_at`)',
    'SELECT ''索引 idx_kafka_poison_detected 已存在，跳过'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
