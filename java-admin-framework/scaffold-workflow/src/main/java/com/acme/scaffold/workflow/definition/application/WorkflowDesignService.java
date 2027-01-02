package com.acme.scaffold.workflow.definition.application;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.workflow.definition.adapter.AssigneeResolver;
import com.acme.scaffold.workflow.definition.adapter.BpmnWorkflowBuilder;
import com.acme.scaffold.workflow.definition.domain.model.WfWorkflowDesignDO;
import com.acme.scaffold.workflow.definition.dto.design.CreateDesignRequest;
import com.acme.scaffold.workflow.definition.dto.design.SaveDesignRequest;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowDesignView;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowEdgeDTO;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeDTO;
import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import com.acme.scaffold.workflow.support.WorkflowNodeType;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;

import java.util.Map;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 自定义工作流设计服务：管理「草稿 -> 发布 -> 取消发布 -> 再编辑」全生命周期。
 *
 * <p>发布时把节点/边图经 {@link BpmnWorkflowBuilder} 编译为 BPMN 2.0 XML，
 * 通过引擎端口部署为新版本流程定义（同一 processKey 多次发布形成版本链），
 * 并将节点/边/BPMN/部署信息写入 {@code wf_workflow_design}（单一可信源）。
 * 发起实例时按 processKey 找到已发布设计，用 {@link #buildStartVariables} 解析各审批节点受让人、
 * 计算会签阈值并注入业务表单字段，实现「改完发布即时对新发起实例生效，在途实例不受影响」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowDesignService {
    private static final SqlTables.TableRef WF_WORKFLOW_DESIGN = SqlTables.WF_WORKFLOW_DESIGN;

    private final WorkflowEnginePort engine;
    private final DSLContext dsl;
    private final AssigneeResolver assigneeResolver;
    private final SecurityContextFacade securityContextFacade;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---------- 草稿 CRUD ----------

    @Transactional
    public WorkflowDesignView create(CreateDesignRequest req) {
        // 仅认未删除行：逻辑删除的墓碑行不可见，否则会返回一条随即 404 的设计
        WfWorkflowDesignDO existing = SqlWriters.fetchOne(dsl, WF_WORKFLOW_DESIGN, WfWorkflowDesignDO.class,
                SqlWriters.notDeleted(WF_WORKFLOW_DESIGN)
                        .and(WF_WORKFLOW_DESIGN.field("process_key", String.class).eq(req.processKey())));
        if (existing != null) {
            return get(existing.getId());
        }
        WfWorkflowDesignDO e = new WfWorkflowDesignDO();
        e.setProcessKey(req.processKey());
        e.setProcessName(req.processName());
        e.setDescription(req.description());
        e.setStatus("DRAFT");
        e.setVersion(0);
        e.setNodesJson("[]");
        e.setEdgesJson("[]");
        try {
            SqlWriters.insert(dsl, WF_WORKFLOW_DESIGN, e);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            // 并发创建同 processKey 由 uk_tenant_key 仲裁：按已有幂等语义返回既有设计
            WfWorkflowDesignDO concurrent = SqlWriters.fetchOne(dsl, WF_WORKFLOW_DESIGN,
                    WfWorkflowDesignDO.class,
                    SqlWriters.notDeleted(WF_WORKFLOW_DESIGN)
                            .and(WF_WORKFLOW_DESIGN.field("process_key", String.class).eq(req.processKey())));
            if (concurrent == null) {
                throw ex;
            }
            return get(concurrent.getId());
        }
        return get(e.getId());
    }

    @Transactional
    public WorkflowDesignView save(Long id, SaveDesignRequest req) {
        requireDraft(id);
        int updated = dsl.update(WF_WORKFLOW_DESIGN.table())
                .set(WF_WORKFLOW_DESIGN.field("process_name", String.class), req.processName())
                .set(WF_WORKFLOW_DESIGN.field("description", String.class), req.description())
                .set(WF_WORKFLOW_DESIGN.field("form_schema", String.class), req.formSchema())
                .set(WF_WORKFLOW_DESIGN.field("nodes_json", String.class), toJson(req.nodes()))
                .set(WF_WORKFLOW_DESIGN.field("edges_json", String.class), toJson(req.edges()))
                .where(SqlWriters.withTenant(WF_WORKFLOW_DESIGN, DSL.and(
                        SqlWriters.notDeleted(WF_WORKFLOW_DESIGN),
                        WF_WORKFLOW_DESIGN.field("id", Long.class).eq(id),
                        WF_WORKFLOW_DESIGN.field("status", String.class).eq("DRAFT"))))
                .execute();
        if (updated == 0) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "草稿已被并发修改，请刷新后重试");
        }
        return get(id);
    }

    public WorkflowDesignView get(Long id) {
        WfWorkflowDesignDO e = SqlWriters.fetchById(dsl, WF_WORKFLOW_DESIGN, WfWorkflowDesignDO.class, id);
        if (e == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "工作流设计不存在: " + id);
        }
        return toView(e);
    }

    public List<WorkflowDesignView> list() {
        return SqlWriters.fetchList(dsl, WF_WORKFLOW_DESIGN, WfWorkflowDesignDO.class,
                        SqlWriters.notDeleted(WF_WORKFLOW_DESIGN),
                        WF_WORKFLOW_DESIGN.field("id", Long.class).desc())
                .stream().map(this::toView).toList();
    }

    @Transactional
    public void delete(Long id) {
        WfWorkflowDesignDO e = requireDraft(id);
        // 逻辑删除后墓碑行仍占用 uk_tenant_key(tenant_id, process_key)，
        // 先给 key 加墓碑后缀释放唯一键：保证同一 processKey 可重新创建，
        // 内置流程被用户删除后 seeder 也能在下次启动重建（依赖 create 幂等路径）。
        String suffix = "_del_" + id;
        String key = e.getProcessKey();
        String tombstoneKey = key.length() + suffix.length() > 128
                ? key.substring(0, 128 - suffix.length()) + suffix
                : key + suffix;
        WfWorkflowDesignDO patch = new WfWorkflowDesignDO();
        patch.setProcessKey(tombstoneKey);
        SqlWriters.updateById(dsl, WF_WORKFLOW_DESIGN, id, patch);
        SqlWriters.delete(dsl, WF_WORKFLOW_DESIGN, id, true);
    }

    // ---------- 发布 / 取消发布 ----------

    @Transactional
    public WorkflowDesignView publish(Long id) {
        WfWorkflowDesignDO e = SqlWriters.fetchById(dsl, WF_WORKFLOW_DESIGN, WfWorkflowDesignDO.class, id);
        if (e == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "工作流设计不存在: " + id);
        }
        List<WorkflowNodeDTO> nodes = parseNodes(e.getNodesJson());
        List<WorkflowEdgeDTO> edges = parseEdges(e.getEdgesJson());
        // 发布前校验审批节点受让人配置可解析（角色/部门存在性），避免发布后发起时静默失效
        for (WorkflowNodeDTO node : nodes) {
            if (node.type() == WorkflowNodeType.APPROVAL) {
                assigneeResolver.validateConfig(node);
            }
        }
        String bpmn = BpmnWorkflowBuilder.build(e.getProcessKey(), e.getProcessName(), nodes, edges);
        int expectedVersion = e.getVersion() == null ? 0 : e.getVersion();
        int nextVersion = expectedVersion + 1;
        // 先以 version 作乐观 CAS 抢占发布代次，再调用外部引擎部署：
        // 避免并发发布两次部署同一设计、或全实体回写覆盖草稿并发编辑
        int claimed = dsl.update(WF_WORKFLOW_DESIGN.table())
                .set(WF_WORKFLOW_DESIGN.field("version", Integer.class), nextVersion)
                .where(SqlWriters.withTenant(WF_WORKFLOW_DESIGN, DSL.and(
                        SqlWriters.notDeleted(WF_WORKFLOW_DESIGN),
                        WF_WORKFLOW_DESIGN.field("id", Long.class).eq(id),
                        WF_WORKFLOW_DESIGN.field("version", Integer.class).eq(expectedVersion))))
                .execute();
        if (claimed == 0) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "工作流设计已被其他请求更新，请刷新后重试发布");
        }
        String deploymentId = engine.deploy(e.getProcessKey(), e.getProcessName(), bpmn);
        String defId = engine.latestProcessDefinitionId(e.getProcessKey());
        CurrentPrincipal principal = securityContextFacade.getCurrentPrincipal().orElse(null);
        int updated = dsl.update(WF_WORKFLOW_DESIGN.table())
                .set(WF_WORKFLOW_DESIGN.field("status", String.class), "PUBLISHED")
                .set(WF_WORKFLOW_DESIGN.field("bpmn_xml", String.class), bpmn)
                .set(WF_WORKFLOW_DESIGN.field("deployment_id", String.class), deploymentId)
                .set(WF_WORKFLOW_DESIGN.field("process_definition_id", String.class), defId)
                .set(WF_WORKFLOW_DESIGN.field("published_by", Long.class), principal == null ? null : principal.userId())
                .set(WF_WORKFLOW_DESIGN.field("published_at", LocalDateTime.class), LocalDateTime.now())
                .where(SqlWriters.withTenant(WF_WORKFLOW_DESIGN, DSL.and(
                        SqlWriters.notDeleted(WF_WORKFLOW_DESIGN),
                        WF_WORKFLOW_DESIGN.field("id", Long.class).eq(id),
                        WF_WORKFLOW_DESIGN.field("version", Integer.class).eq(nextVersion))))
                .execute();
        if (updated == 0) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "工作流设计发布状态已被并发修改，请刷新后重试");
        }
        log.info("工作流发布成功 processKey={} version={} deploymentId={}", e.getProcessKey(), nextVersion, deploymentId);
        return get(id);
    }

    @Transactional
    public WorkflowDesignView unpublish(Long id) {
        requirePublished(id);
        int updated = dsl.update(WF_WORKFLOW_DESIGN.table())
                .set(WF_WORKFLOW_DESIGN.field("status", String.class), "DRAFT")
                .where(SqlWriters.withTenant(WF_WORKFLOW_DESIGN, DSL.and(
                        SqlWriters.notDeleted(WF_WORKFLOW_DESIGN),
                        WF_WORKFLOW_DESIGN.field("id", Long.class).eq(id),
                        WF_WORKFLOW_DESIGN.field("status", String.class).eq("PUBLISHED"))))
                .execute();
        if (updated == 0) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "工作流设计状态已被并发修改，请刷新后重试");
        }
        return get(id);
    }

    // ---------- 发起时变量构建 ----------

    public WorkflowDesignView getPublished(String processKey) {
        WfWorkflowDesignDO e = SqlWriters.fetchOne(dsl, WF_WORKFLOW_DESIGN, WfWorkflowDesignDO.class,
                SqlWriters.notDeleted(WF_WORKFLOW_DESIGN)
                        .and(WF_WORKFLOW_DESIGN.field("process_key", String.class).eq(processKey))
                        .and(WF_WORKFLOW_DESIGN.field("status", String.class).eq("PUBLISHED")));
        return e == null ? null : toView(e);
    }

    /**
     * 从已发布设计构建流程发起变量：按节点解析受让人、计算会签阈值，并合并业务表单字段。
     * 每个 APPROVAL 节点注入 {@code node_<id>_assignees}（受让人列表）、
     * {@code node_<id>_threshold}（完成阈值）、{@code rejected_<id>}（驳回标记，默认 false）。
     */
    public Map<String, Object> buildStartVariables(WorkflowDesignView design, Long starterUserId, Long starterOrgId,
                                                   Map<String, Object> formFields) {
        Map<String, Object> vars = new HashMap<>();
        if (formFields != null) {
            vars.putAll(formFields);
        }
        for (WorkflowNodeDTO node : design.nodes()) {
            WorkflowNodeType type = node.type();
            if (type != WorkflowNodeType.APPROVAL
                    && type != WorkflowNodeType.CC
                    && type != WorkflowNodeType.SERVICE) {
                continue;
            }
            List<Long> assignees = assigneeResolver.resolve(node, starterUserId, starterOrgId);
            String suffix = node.id();
            if (type == WorkflowNodeType.APPROVAL) {
                // 审批节点受让人为空属于配置错误，必须拦截（否则流程会跳过/卡死该节点）
                if (assignees.isEmpty()) {
                    String nodeName = node.name() != null ? node.name() : node.id();
                    throw new BusinessException(CommonErrorCode.VALIDATION_ERROR,
                            "审批节点「" + nodeName + "」未解析出任何有效审批人，请检查该节点的受让人配置"
                                    + "（发起人主管/角色/用户/部门），确保对应组织对应用户存在。");
                }
                int size = assignees.size();
                int threshold = computeThreshold(node, size);
                vars.put("node_" + suffix + "_assignees", assignees.stream().map(String::valueOf).toList());
                vars.put("node_" + suffix + "_threshold", threshold);
                vars.put("rejected_" + suffix, false);
            } else {
                // CC / SERVICE 节点：注入受让人供委托类读取（空则委托类告警跳过，不阻断流程）
                vars.put("node_" + suffix + "_assignees", assignees.stream().map(String::valueOf).toList());
            }
        }
        return vars;
    }

    // ---------- 私有辅助 ----------

    static int computeThreshold(WorkflowNodeDTO node, int size) {
        if (size <= 0) {
            return 0;
        }
        String mode = node.approvalMode() == null ? "ANY" : node.approvalMode().toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "ALL" -> size;
            case "RATIO" -> {
                BigDecimal ratio = node.approvalRatio() == null ? BigDecimal.ONE : node.approvalRatio();
                // BigDecimal 精确向上取整并钳制到 [1, size]，避免 double 二进制误差
                // 把本应整除的乘积抬高一格，或超大比例使阈值超过审批人数
                BigDecimal scaled = BigDecimal.valueOf(size).multiply(ratio)
                        .setScale(0, java.math.RoundingMode.CEILING);
                yield scaled.compareTo(BigDecimal.valueOf(size)) > 0
                        ? size : Math.max(1, scaled.intValue());
            }
            default -> 1; // ANY
        };
    }

    private WfWorkflowDesignDO requireDraft(Long id) {
        return requireState(id, "DRAFT", "仅草稿态可编辑（已发布请先取消发布）");
    }

    private WfWorkflowDesignDO requirePublished(Long id) {
        return requireState(id, "PUBLISHED", "该设计未发布");
    }

    private WfWorkflowDesignDO requireState(Long id, String expectedStatus, String errorMessage) {
        WfWorkflowDesignDO e = SqlWriters.fetchById(dsl, WF_WORKFLOW_DESIGN, WfWorkflowDesignDO.class, id);
        if (e == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "工作流设计不存在: " + id);
        }
        if (!expectedStatus.equals(e.getStatus())) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, errorMessage);
        }
        return e;
    }

    private WorkflowDesignView toView(WfWorkflowDesignDO e) {
        return toView(e, parseNodes(e.getNodesJson()), parseEdges(e.getEdgesJson()));
    }

    private WorkflowDesignView toView(WfWorkflowDesignDO e, List<WorkflowNodeDTO> nodes, List<WorkflowEdgeDTO> edges) {
        return new WorkflowDesignView(e.getId(), e.getProcessKey(), e.getProcessName(), e.getDescription(),
                e.getStatus(), e.getVersion(), e.getFormSchema(), nodes, edges, e.getBpmnXml(),
                e.getDeploymentId(), e.getProcessDefinitionId(), e.getPublishedAt(), e.getCreatedAt(), e.getUpdatedAt());
    }

    private List<WorkflowNodeDTO> parseNodes(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<List<WorkflowNodeDTO>>() {
            });
        } catch (Exception ex) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "节点 JSON 解析失败: " + ex.getMessage());
        }
    }

    private List<WorkflowEdgeDTO> parseEdges(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<List<WorkflowEdgeDTO>>() {
            });
        } catch (Exception ex) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "连线 JSON 解析失败: " + ex.getMessage());
        }
    }

    private String toJson(Object o) {
        try {
            return MAPPER.writeValueAsString(o);
        } catch (Exception ex) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "JSON 序列化失败: " + ex.getMessage());
        }
    }
}
