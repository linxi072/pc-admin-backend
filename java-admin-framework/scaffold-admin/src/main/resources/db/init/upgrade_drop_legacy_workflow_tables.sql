-- 存量库升级：清理遗留死表 wf_definition_ext / wf_node_config。
-- 背景：两表为「设计器单行 + 节点配置子表」旧方案的遗留结构，已被 wf_workflow_design
-- （nodes_json / edges_json 单一可信源，第 11 轮流程编码唯一约束同批确认）完全取代，
-- 全仓无任何读写路径（SqlTables 常量已同步移除）。
-- 执行约束：先备份、建议停写窗口内执行；DROP 带存在性守卫（information_schema +
-- PREPARE/EXECUTE 动态 SQL，非存储过程），可安全重复执行。
-- 注意：若存量库中两表仍有数据且需留存审计，请先自行导出归档后再执行本脚本。
USE `scaffold`;

SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE table_schema = DATABASE() AND table_name = 'wf_definition_ext');
SET @ddl := IF(@tbl_exists = 0,
    'SELECT ''wf_definition_ext 表不存在，跳过清理'' AS note',
    'DROP TABLE `wf_definition_ext`');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @tbl_exists := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE table_schema = DATABASE() AND table_name = 'wf_node_config');
SET @ddl := IF(@tbl_exists = 0,
    'SELECT ''wf_node_config 表不存在，跳过清理'' AS note',
    'DROP TABLE `wf_node_config`');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
