package com.acme.scaffold.workflow.definition.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.workflow.definition.adapter.AssigneeResolver;
import com.acme.scaffold.workflow.definition.domain.model.WfWorkflowDesign;
import com.acme.scaffold.workflow.definition.dto.design.CreateDesignRequest;
import com.acme.scaffold.workflow.definition.dto.design.SaveDesignRequest;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowDesignView;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowEdgeView;
import com.acme.scaffold.workflow.definition.dto.design.WorkflowNodeView;
import com.acme.scaffold.workflow.engine.domain.repository.WorkflowEnginePort;
import com.acme.scaffold.workflow.support.WorkflowNodeType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/**
 * 自定义工作流设计服务主链路回归（E20 目标线预研）：草稿骨架默认值、幂等创建
 * （同 key 返回既有设计）、状态机守卫（仅草稿可编辑/仅已发布可取消）、删除的
 * 墓碑 key 改名（长度截断保证 ≤128）、发布链路（受让人配置预检 → BPMN 编译 →
 * 引擎部署 → 版本递增 + offline 元数据回写）、发起变量构建（受让人/会签阈值/
 * 驳回标记注入、表单字段合并、空受让人拦截）。
 *
 * <p>并发同 key 冲突路径已由 {@code WorkflowDesignServiceKeyConflictTest} 覆盖，本类不重复。</p>
 */
class WorkflowDesignServiceChainTest {

    private WorkflowEnginePort engine;
    private AssigneeResolver assigneeResolver;
    private SecurityContextFacade security;
    private WorkflowDesignService service;

    @BeforeEach
    void setUp() {
        engine = mock(WorkflowEnginePort.class);
        assigneeResolver = mock(AssigneeResolver.class);
        security = mock(SecurityContextFacade.class);
        when(security.getCurrentPrincipal()).thenReturn(Optional.of(principal(7L)));
        service = new WorkflowDesignService(engine, mock(DSLContext.class), assigneeResolver, security);
    }

    private static CurrentPrincipal principal(Long userId) {
        return new CurrentPrincipal(userId, "admin", "管理员", 1L, "pc", 1, Set.of(), Set.of());
    }

    private static WfWorkflowDesign design(Long id, String status, Integer version) {
        WfWorkflowDesign d = new WfWorkflowDesign();
        d.setId(id);
        d.setProcessKey("LEAVE_APPROVAL");
        d.setProcessName("请假审批");
        d.setStatus(status);
        d.setVersion(version);
        d.setNodesJson("[]");
        d.setEdgesJson("[]");
        return d;
    }

    private static WorkflowNodeView node(WorkflowNodeType type, String id) {
        return new WorkflowNodeView(id, type, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static WorkflowNodeView approval(String id, String name, String mode, BigDecimal ratio) {
        return new WorkflowNodeView(id, WorkflowNodeType.APPROVAL, name, mode, ratio,
                "USER", "1,2", null, null, null, null, null, null, null);
    }

    private static WorkflowEdgeView edge(String source, String target) {
        return new WorkflowEdgeView("e_" + source + "_" + target, source, target, null, null);
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ================================================================ 创建与查询

    @Test
    void create_initializesDraftSkeleton_andReturnsView() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any(SqlTables.TableRef.class)))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), any()))
                    .thenReturn(null);
            writers.when(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), any(WfWorkflowDesign.class)))
                    .thenAnswer(inv -> {
                        WfWorkflowDesign d = inv.getArgument(2);
                        d.setId(11L);
                        return null;
                    });
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(11L)))
                    .thenAnswer(inv -> design(11L, "DRAFT", 0));

            WorkflowDesignView view = service.create(new CreateDesignRequest("LEAVE_APPROVAL", "请假审批", "说明"));

            ArgumentCaptor<WfWorkflowDesign> captor = ArgumentCaptor.forClass(WfWorkflowDesign.class);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), captor.capture()));
            // 草稿骨架：初始 DRAFT、version 0、空节点/边 JSON
            assertThat(captor.getValue().getStatus()).isEqualTo("DRAFT");
            assertThat(captor.getValue().getVersion()).isEqualTo(0);
            assertThat(captor.getValue().getNodesJson()).isEqualTo("[]");
            assertThat(captor.getValue().getEdgesJson()).isEqualTo("[]");
            assertThat(captor.getValue().getProcessKey()).isEqualTo("LEAVE_APPROVAL");
            assertThat(captor.getValue().getProcessName()).isEqualTo("请假审批");
            assertThat(captor.getValue().getDescription()).isEqualTo("说明");
            assertThat(view.id()).isEqualTo(11L);
            assertThat(view.status()).isEqualTo("DRAFT");
            assertThat(view.nodes()).isEmpty();
            assertThat(view.edges()).isEmpty();
        }
    }

    @Test
    void create_existingNotDeletedDesign_returnsIdempotentlyWithoutInsert() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any(SqlTables.TableRef.class)))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), any()))
                    .thenReturn(design(42L, "DRAFT", 0));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(42L)))
                    .thenReturn(design(42L, "DRAFT", 0));

            WorkflowDesignView view = service.create(new CreateDesignRequest("LEAVE_APPROVAL", "请假审批", null));

            assertThat(view.id()).isEqualTo(42L);
            writers.verify(() -> SqlWriters.insert(any(DSLContext.class), any(), any()), never());
        }
    }

    @Test
    void get_missingDesign_throws404() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(9L)))
                    .thenReturn(null);

            assertThatThrownBy(() -> service.get(9L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("工作流设计不存在: 9");
        }
    }

    // ================================================================ 编辑与删除

    @Test
    void save_requiresDraftState() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(5L)))
                    .thenReturn(design(5L, "PUBLISHED", 1));

            assertThatThrownBy(() -> service.save(5L, new SaveDesignRequest("新名", null, null,
                    List.of(node(WorkflowNodeType.START, "n1")), List.of())))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("仅草稿态可编辑");
        }
    }

    @Test
    void save_persistsNodesAndEdgesAsJson() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            WfWorkflowDesign draft = design(5L, "DRAFT", 0);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(5L)))
                    .thenReturn(draft);

            WorkflowNodeView approvalNode = approval("a1", "主管审批", "ANY", null);
            WorkflowEdgeView edgeView = edge("n1", "a1");
            WorkflowDesignView view = service.save(5L, new SaveDesignRequest("请假审批V2", "改说明",
                    "{\"amount\":\"number\"}", List.of(node(WorkflowNodeType.START, "n1"), approvalNode,
                    node(WorkflowNodeType.END, "n2")),
                    List.of(edgeView)));

            ArgumentCaptor<WfWorkflowDesign> captor = ArgumentCaptor.forClass(WfWorkflowDesign.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(5L), captor.capture()));
            WfWorkflowDesign updated = captor.getValue();
            assertThat(updated.getProcessName()).isEqualTo("请假审批V2");
            assertThat(updated.getDescription()).isEqualTo("改说明");
            assertThat(updated.getFormSchema()).isEqualTo("{\"amount\":\"number\"}");
            assertThat(updated.getNodesJson()).contains("\"type\":\"APPROVAL\"").contains("\"id\":\"a1\"");
            assertThat(updated.getEdgesJson()).contains("\"sourceNodeId\":\"n1\"").contains("\"targetNodeId\":\"a1\"");
            // 返回视图回读解析后的节点/边
            assertThat(view.nodes()).hasSize(3);
            assertThat(view.edges()).hasSize(1);
        }
    }

    @Test
    void delete_tombstoneRenamesKeyBeforeLogicalDelete_withLengthClamp() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            WfWorkflowDesign normal = design(5L, "DRAFT", 0);
            normal.setProcessKey("LEAVE");
            String longKey = "K".repeat(130);
            WfWorkflowDesign overlong = design(6L, "DRAFT", 0);
            overlong.setProcessKey(longKey);
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), anyLong()))
                    .thenReturn(normal, overlong);

            service.delete(5L);
            service.delete(6L);

            ArgumentCaptor<WfWorkflowDesign> patchCaptor = ArgumentCaptor.forClass(WfWorkflowDesign.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), anyLong(), patchCaptor.capture()),
                    org.mockito.Mockito.times(2));
            // 普通长度：key 加墓碑后缀释放唯一键
            assertThat(patchCaptor.getAllValues().get(0).getProcessKey()).isEqualTo("LEAVE_del_5");
            // 超长 key：截断后拼接后缀，总长不超过 128（uk_tenant_key 列宽）
            String tombstone = patchCaptor.getAllValues().get(1).getProcessKey();
            assertThat(tombstone.length()).isLessThanOrEqualTo(128);
            assertThat(tombstone).endsWith("_del_6").startsWith("K");
            // 改名后逻辑删除
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(5L), eq(true)));
            writers.verify(() -> SqlWriters.delete(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(6L), eq(true)));
        }
    }

    // ================================================================ 发布 / 取消发布

    @Test
    void publish_missingDesign_throws404() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(9L)))
                    .thenReturn(null);

            assertThatThrownBy(() -> service.publish(9L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("工作流设计不存在: 9");
        }
    }

    @Test
    void publish_brokenNodesJson_throws400() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            WfWorkflowDesign draft = design(5L, "DRAFT", 0);
            draft.setNodesJson("{not-json");
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(5L)))
                    .thenReturn(draft);

            assertThatThrownBy(() -> service.publish(5L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("节点 JSON 解析失败");
            verify(engine, never()).deploy(any(), any(), any());
        }
    }

    @Test
    void publish_compilesBpmn_deploysAndBumpsVersion() throws Exception {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            WfWorkflowDesign draft = design(5L, "DRAFT", 0);
            WorkflowNodeView approvalNode = approval("a1", "主管审批", "ANY", null);
            draft.setNodesJson(MAPPER.writeValueAsString(List.of(
                    node(WorkflowNodeType.START, "n1"), approvalNode, node(WorkflowNodeType.END, "n2"))));
            draft.setEdgesJson(MAPPER.writeValueAsString(List.of(edge("n1", "a1"), edge("a1", "n2"))));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(5L)))
                    .thenReturn(draft);
            when(engine.deploy(eq("LEAVE_APPROVAL"), eq("请假审批"), any())).thenReturn("dep-1");
            when(engine.latestProcessDefinitionId("LEAVE_APPROVAL")).thenReturn("def-9");

            WorkflowDesignView view = service.publish(5L);

            // 发布前预检审批节点受让人配置（避免发布后发起时静默失效）
            verify(assigneeResolver).validateConfig(argThat(n -> n != null && "a1".equals(n.id())));
            verify(engine).deploy(eq("LEAVE_APPROVAL"), eq("请假审批"), any());

            ArgumentCaptor<WfWorkflowDesign> captor = ArgumentCaptor.forClass(WfWorkflowDesign.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(5L), captor.capture()));
            WfWorkflowDesign published = captor.getValue();
            assertThat(published.getStatus()).isEqualTo("PUBLISHED");
            assertThat(published.getVersion()).isEqualTo(1);
            assertThat(published.getDeploymentId()).isEqualTo("dep-1");
            assertThat(published.getProcessDefinitionId()).isEqualTo("def-9");
            assertThat(published.getPublishedBy()).isEqualTo(7L);
            assertThat(published.getPublishedAt()).isNotNull();
            // BPMN 经真实编译：包含流程 key 与审批节点 UserTask 定义
            assertThat(published.getBpmnXml()).contains("LEAVE_APPROVAL").contains("userTask").contains("a1");
            assertThat(view.status()).isEqualTo("PUBLISHED");
            assertThat(view.version()).isEqualTo(1);
            assertThat(view.deploymentId()).isEqualTo("dep-1");
            assertThat(view.processDefinitionId()).isEqualTo("def-9");
        }
    }

    @Test
    void publish_nullVersion_startsAt1() throws Exception {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            WfWorkflowDesign draft = design(5L, "DRAFT", null);
            draft.setNodesJson(MAPPER.writeValueAsString(List.of(
                    node(WorkflowNodeType.START, "n1"), node(WorkflowNodeType.END, "n2"))));
            draft.setEdgesJson(MAPPER.writeValueAsString(List.of(edge("n1", "n2"))));
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(5L)))
                    .thenReturn(draft);
            when(engine.deploy(any(), any(), any())).thenReturn("dep-2");
            when(engine.latestProcessDefinitionId(any())).thenReturn("def-10");

            WorkflowDesignView view = service.publish(5L);

            assertThat(view.version()).isEqualTo(1);
            assertThat(view.deploymentId()).isEqualTo("dep-2");
        }
    }

    @Test
    void unpublish_requiresPublished_thenBackToDraft() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.fetchById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), eq(5L)))
                    .thenReturn(design(5L, "DRAFT", 0), design(5L, "PUBLISHED", 1));

            assertThatThrownBy(() -> service.unpublish(5L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("该设计未发布");

            WorkflowDesignView view = service.unpublish(5L);
            assertThat(view.status()).isEqualTo("DRAFT");
            ArgumentCaptor<WfWorkflowDesign> captor = ArgumentCaptor.forClass(WfWorkflowDesign.class);
            writers.verify(() -> SqlWriters.updateById(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(5L), captor.capture()));
            assertThat(captor.getValue().getStatus()).isEqualTo("DRAFT");
        }
    }

    // ================================================================ 发起时变量构建

    @Test
    void getPublished_returnsNullWhenAbsent_orMappedView() {
        try (MockedStatic<SqlWriters> writers = mockStatic(SqlWriters.class)) {
            writers.when(() -> SqlWriters.notDeleted(any(SqlTables.TableRef.class)))
                    .thenReturn(com.acme.scaffold.mybatis.dsl.DSL.trueCondition());
            writers.when(() -> SqlWriters.fetchOne(any(DSLContext.class),
                    eq(SqlTables.WF_WORKFLOW_DESIGN), eq(WfWorkflowDesign.class), any()))
                    .thenReturn(null, design(5L, "PUBLISHED", 2));

            assertThat(service.getPublished("LEAVE_APPROVAL")).isNull();

            WorkflowDesignView view = service.getPublished("LEAVE_APPROVAL");
            assertThat(view).isNotNull();
            assertThat(view.id()).isEqualTo(5L);
            assertThat(view.status()).isEqualTo("PUBLISHED");
            assertThat(view.version()).isEqualTo(2);
        }
    }

    @Test
    void buildStartVariables_mergesFormFields_andInjectsAssigneesPerNode() {
        WorkflowNodeView startNode = node(WorkflowNodeType.START, "n1");
        WorkflowNodeView approvalNode = approval("a1", "主管审批", null, null);
        WorkflowNodeView ccNode = new WorkflowNodeView("c1", WorkflowNodeType.CC, "抄送", null, null,
                null, null, null, null, null, null, null, null, null);
        WorkflowNodeView gatewayNode = node(WorkflowNodeType.GATEWAY, "g1");
        WorkflowNodeView endNode = node(WorkflowNodeType.END, "n2");
        WorkflowDesignView designView = new WorkflowDesignView(5L, "LEAVE_APPROVAL", "请假审批", null,
                "PUBLISHED", 1, null, List.of(startNode, approvalNode, ccNode, gatewayNode, endNode),
                List.of(), null, null, null, null, null, null);
        when(assigneeResolver.resolve(argThat(n -> n != null && "a1".equals(n.id())), eq(100L), eq(20L)))
                .thenReturn(List.of(3L, 5L));
        when(assigneeResolver.resolve(argThat(n -> n != null && "c1".equals(n.id())), eq(100L), eq(20L)))
                .thenReturn(List.of(8L));

        Map<String, Object> vars = service.buildStartVariables(designView, 100L, 20L, Map.of("amount", 500));

        // 表单字段合并
        assertThat(vars.get("amount")).isEqualTo(500);
        // 审批节点：受让人列表（字符串化）、完成阈值（ANY 默认 1）、驳回标记
        assertThat(vars.get("node_a1_assignees")).isEqualTo(List.of("3", "5"));
        assertThat(vars.get("node_a1_threshold")).isEqualTo(1);
        assertThat(vars.get("rejected_a1")).isEqualTo(Boolean.FALSE);
        // CC 节点：仅注入受让人，无阈值/驳回标记
        assertThat(vars.get("node_c1_assignees")).isEqualTo(List.of("8"));
        assertThat(vars.containsKey("node_c1_threshold")).isFalse();
        // START/GATEWAY/END 不解析受让人
        verify(assigneeResolver, org.mockito.Mockito.times(2))
                .resolve(any(WorkflowNodeView.class), anyLong(), anyLong());
    }

    @Test
    void buildStartVariables_emptyApprovalAssignees_rejected400() {
        WorkflowNodeView approvalNode = approval("a1", "主管审批", "ANY", null);
        WorkflowDesignView designView = new WorkflowDesignView(5L, "LEAVE_APPROVAL", "请假审批", null,
                "PUBLISHED", 1, null, List.of(approvalNode), List.of(), null, null, null, null, null, null);
        when(assigneeResolver.resolve(any(WorkflowNodeView.class), anyLong(), anyLong()))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.buildStartVariables(designView, 100L, 20L, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未解析出任何有效审批人").hasMessageContaining("主管审批");
    }

    @Test
    void buildStartVariables_thresholdFollowsApprovalMode() {
        WorkflowNodeView allNode = approval("all1", "会签全签", "ALL", null);
        WorkflowNodeView ratioNode = approval("ratio1", "比例会签", "RATIO", new BigDecimal("0.5"));
        when(assigneeResolver.resolve(any(WorkflowNodeView.class), anyLong(), anyLong()))
                .thenReturn(List.of(1L, 2L, 3L));

        Map<String, Object> allVars = service.buildStartVariables(designOf(allNode), 100L, 20L, null);
        assertThat(allVars.get("node_all1_threshold")).isEqualTo(3);

        Map<String, Object> ratioVars = service.buildStartVariables(designOf(ratioNode), 100L, 20L, null);
        // ceil(3 × 0.5) = 2
        assertThat(ratioVars.get("node_ratio1_threshold")).isEqualTo(2);
    }

    private static WorkflowDesignView designOf(WorkflowNodeView node) {
        return new WorkflowDesignView(5L, "LEAVE_APPROVAL", "请假审批", null,
                "PUBLISHED", 1, null, List.of(node), List.of(), null, null, null, null, null, null);
    }
}
