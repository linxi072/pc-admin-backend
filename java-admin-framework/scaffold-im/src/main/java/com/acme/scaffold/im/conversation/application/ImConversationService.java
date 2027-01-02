package com.acme.scaffold.im.conversation.application;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.im.conversation.domain.model.ImConversationDO;
import com.acme.scaffold.im.conversation.domain.model.ImConversationMemberDO;
import com.acme.scaffold.im.conversation.dto.ConversationCreateRequest;
import com.acme.scaffold.im.conversation.dto.ConversationView;
import com.acme.scaffold.im.message.domain.model.ImMessageDO;
import com.acme.scaffold.im.support.ImStatus;
import com.acme.scaffold.mybatis.dsl.CaseStep;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Record2;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会话服务：点对点/群组会话的创建、成员管理、退出/删除，以及我的会话列表（含未读计数与最近消息预览）。
 *
 * <p>持久化经 {@link SqlWriters}（动态 DSL），租户隔离由框架统一裁决；成员关系与已读游标
 * 承载于 {@code im_conversation_member.last_read_message_id}（见 {@link ImConversationMemberDO}）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImConversationService {

    private static final SqlTables.TableRef CONVERSATION = SqlTables.IM_CONVERSATION;
    private static final SqlTables.TableRef MEMBER = SqlTables.IM_CONVERSATION_MEMBER;
    private static final SqlTables.TableRef MESSAGE = SqlTables.IM_MESSAGE;
    /** 我的会话列表上限：避免大账号一次加载无界成员行与大批次 IN 查询。 */
    private static final int MAX_MY_CONVERSATIONS = 500;
    private static final int LIST_CHUNK = 200;
    /** 单次成员列表读取上限，防止活跃大群成员无界物化。 */
    private static final int MAX_MEMBER_ROWS = 2000;

    private final DSLContext dsl;
    private final SecurityContextFacade securityContextFacade;

    /** 创建会话：创建者自动作为 OWNER 入会；memberIds 仅填对方成员。 */
    @Transactional
    public Long createConversation(ConversationCreateRequest req) {
        String type = req.getConversationType();
        if (!ImStatus.TYPE_P2P.equals(type) && !ImStatus.TYPE_GROUP.equals(type)) {
            throw BusinessException.badRequest("会话类型必须为 P2P 或 GROUP");
        }
        List<Long> peers = req.getMemberIds();
        if (peers == null || peers.isEmpty()) {
            throw BusinessException.badRequest("会话成员不能为空");
        }
        if (ImStatus.TYPE_P2P.equals(type) && peers.size() != 1) {
            throw BusinessException.badRequest("点对点会话仅支持 1 名对方成员");
        }
        if (ImStatus.TYPE_GROUP.equals(type) && peers.size() < 1) {
            throw BusinessException.badRequest("群组会话至少需要 1 名成员");
        }
        if (peers.size() > ConversationCreateRequest.MAX_MEMBER_IDS) {
            throw BusinessException.badRequest("单次创建会话成员不能超过 "
                    + ConversationCreateRequest.MAX_MEMBER_IDS + " 人");
        }
        Long ownerId = currentUserId();
        if (peers.contains(ownerId)) {
            // 创建者会自动作为 OWNER 入会；若对端列表又包含自己，去重后会得到「单人 P2P」
            // 或人数少于预期的群，属于无意义的会话数据，前置拦截。
            throw BusinessException.badRequest("会话成员不能包含创建者本人");
        }
        Set<Long> userIds = new LinkedHashSet<>();
        userIds.add(ownerId);
        userIds.addAll(peers);

        ImConversationDO conv = new ImConversationDO();
        conv.setConversationType(type);
        conv.setTitle(ImStatus.TYPE_GROUP.equals(type) ? req.getTitle() : null);
        conv.setOwnerId(ownerId);
        conv.setStatus(ImStatus.STATUS_ACTIVE);
        conv.setCreatedBy(currentOperator());
        conv.setUpdatedBy(currentOperator());
        SqlWriters.insert(dsl, CONVERSATION, conv);
        Long convId = conv.getId();

        for (Long uid : userIds) {
            ImConversationMemberDO m = new ImConversationMemberDO();
            m.setConversationId(convId);
            m.setUserId(uid);
            m.setMemberRole(uid.equals(ownerId) ? ImStatus.ROLE_OWNER : ImStatus.ROLE_MEMBER);
            m.setStatus(ImStatus.STATUS_ACTIVE);
            SqlWriters.insert(dsl, MEMBER, m);
        }
        log.info("会话已创建 conversationId={} type={} ownerId={} memberCount={}",
                convId, type, ownerId, userIds.size());
        return convId;
    }

    /**
     * 当前用户的会话列表（含成员、未读计数、最近消息预览），按最近消息时间倒序。
     *
     * <p>成员行有界读取，并按 {@link #LIST_CHUNK} 分片批量加载会话、成员、未读计数与最新消息，
     * 避免「全量成员 + 每会话 4 次查询」的线性放大。</p>
     */
    @Transactional(readOnly = true)
    public List<ConversationView> listMyConversations() {
        Long userId = currentUserId();
        Condition memberCond = MEMBER.field("user_id", Long.class).eq(userId)
                .and(SqlWriters.notDeleted(MEMBER))
                .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE));
        List<ImConversationMemberDO> myMembers = SqlWriters.fetchListBounded(dsl, MEMBER,
                ImConversationMemberDO.class, memberCond, MAX_MY_CONVERSATIONS,
                MEMBER.field("id", Long.class).desc());
        if (myMembers.isEmpty()) {
            return List.of();
        }
        Map<Long, ImConversationMemberDO> myMemberByConv = new LinkedHashMap<>();
        List<Long> conversationIds = new ArrayList<>(myMembers.size());
        for (ImConversationMemberDO m : myMembers) {
            if (myMemberByConv.putIfAbsent(m.getConversationId(), m) == null) {
                conversationIds.add(m.getConversationId());
            }
        }
        Map<Long, ImConversationDO> convById = loadConversations(conversationIds);
        Map<Long, List<Long>> memberIdsByConv = loadMemberIds(conversationIds);
        Map<Long, Long> unreadByConv = loadUnreadCounts(userId, myMembers);
        Map<Long, ImMessageDO> lastMessageByConv = loadLastMessages(conversationIds);

        List<ConversationView> views = new ArrayList<>();
        for (Long convId : conversationIds) {
            ImConversationDO conv = convById.get(convId);
            if (conv == null || (conv.getDeleted() != null && conv.getDeleted() == 1)) {
                continue;
            }
            views.add(toView(conv, myMemberByConv.get(convId),
                    memberIdsByConv.getOrDefault(convId, List.of()),
                    unreadByConv.getOrDefault(convId, 0L),
                    lastMessageByConv.get(convId)));
        }
        views.sort((a, b) -> {
            LocalDateTime ta = a.getLastMessageAt();
            LocalDateTime tb = b.getLastMessageAt();
            if (ta == null && tb == null) {
                return 0;
            }
            if (ta == null) {
                return 1;
            }
            if (tb == null) {
                return -1;
            }
            return tb.compareTo(ta);
        });
        return views;
    }

    private Map<Long, ImConversationDO> loadConversations(List<Long> conversationIds) {
        Map<Long, ImConversationDO> out = new HashMap<>();
        for (int from = 0; from < conversationIds.size(); from += LIST_CHUNK) {
            List<Long> chunk = conversationIds.subList(from,
                    Math.min(from + LIST_CHUNK, conversationIds.size()));
            Condition cond = SqlWriters.notDeleted(CONVERSATION)
                    .and(CONVERSATION.field("id", Long.class).in(chunk));
            for (ImConversationDO conv : SqlWriters.fetchList(dsl, CONVERSATION,
                    ImConversationDO.class, cond)) {
                out.put(conv.getId(), conv);
            }
        }
        return out;
    }

    private Map<Long, List<Long>> loadMemberIds(List<Long> conversationIds) {
        Map<Long, List<Long>> out = new HashMap<>();
        for (int from = 0; from < conversationIds.size(); from += LIST_CHUNK) {
            List<Long> chunk = conversationIds.subList(from,
                    Math.min(from + LIST_CHUNK, conversationIds.size()));
            Condition cond = SqlWriters.notDeleted(MEMBER)
                    .and(MEMBER.field("conversation_id", Long.class).in(chunk));
            for (ImConversationMemberDO m : SqlWriters.fetchListBounded(dsl, MEMBER,
                    ImConversationMemberDO.class, cond, MAX_MEMBER_ROWS,
                    MEMBER.field("id", Long.class).asc())) {
                out.computeIfAbsent(m.getConversationId(), k -> new ArrayList<>()).add(m.getUserId());
            }
        }
        return out;
    }

    /** 与 {@link #computeUnread} 同口径，但用 CASE/SUM 分组下推一次查询取得各会话未读数。 */
    private Map<Long, Long> loadUnreadCounts(Long userId, List<ImConversationMemberDO> myMembers) {
        Map<Long, Long> out = new HashMap<>();
        for (int from = 0; from < myMembers.size(); from += LIST_CHUNK) {
            List<ImConversationMemberDO> chunk = myMembers.subList(from,
                    Math.min(from + LIST_CHUNK, myMembers.size()));
            CaseStep<Integer> counted = null;
            List<Long> conversationIds = new ArrayList<>(chunk.size());
            for (ImConversationMemberDO m : chunk) {
                Condition branch = MESSAGE.field("conversation_id", Long.class).eq(m.getConversationId());
                if (m.getLastReadMessageId() != null) {
                    branch = branch.and(MESSAGE.field("id", Long.class).gt(m.getLastReadMessageId()));
                }
                counted = counted == null ? DSL.when(branch, 1) : counted.when(branch, 1);
                conversationIds.add(m.getConversationId());
            }
            if (counted == null) {
                continue;
            }
            Condition cond = SqlWriters.notDeleted(MESSAGE)
                    .and(MESSAGE.field("sender_id", Long.class).ne(userId))
                    .and(MESSAGE.field("status", String.class).ne(ImStatus.MSG_STATUS_RECALLED))
                    .and(MESSAGE.field("conversation_id", Long.class).in(conversationIds));
            var rows = dsl.select(MESSAGE.field("conversation_id", Long.class),
                            DSL.sum(counted.otherwise(0)))
                    .from(MESSAGE.table())
                    .where(SqlWriters.withTenant(MESSAGE, cond))
                    .groupBy(MESSAGE.field("conversation_id", Long.class))
                    .fetch();
            for (Record2<Long, java.math.BigDecimal> row : rows) {
                java.math.BigDecimal sum = row.value2();
                out.put(row.value1(), sum == null ? 0L : sum.longValue());
            }
        }
        return out;
    }

    /** 分组取各会话最大消息 id，再按 id 批量回读预览内容，避免每会话一次 TOP 1 查询。 */
    private Map<Long, ImMessageDO> loadLastMessages(List<Long> conversationIds) {
        Map<Long, Long> lastIdByConv = new HashMap<>();
        for (int from = 0; from < conversationIds.size(); from += LIST_CHUNK) {
            List<Long> chunk = conversationIds.subList(from,
                    Math.min(from + LIST_CHUNK, conversationIds.size()));
            Condition cond = SqlWriters.notDeleted(MESSAGE)
                    .and(MESSAGE.field("conversation_id", Long.class).in(chunk));
            var rows = dsl.select(MESSAGE.field("conversation_id", Long.class),
                            DSL.max(MESSAGE.field("id", Long.class)))
                    .from(MESSAGE.table())
                    .where(SqlWriters.withTenant(MESSAGE, cond))
                    .groupBy(MESSAGE.field("conversation_id", Long.class))
                    .fetch();
            for (Record2<Long, Long> row : rows) {
                if (row.value2() != null) {
                    lastIdByConv.put(row.value1(), row.value2());
                }
            }
        }
        Map<Long, ImMessageDO> out = new HashMap<>();
        List<Long> lastIds = new ArrayList<>(lastIdByConv.values());
        for (int from = 0; from < lastIds.size(); from += LIST_CHUNK) {
            List<Long> chunk = lastIds.subList(from, Math.min(from + LIST_CHUNK, lastIds.size()));
            Condition cond = SqlWriters.notDeleted(MESSAGE)
                    .and(MESSAGE.field("id", Long.class).in(chunk));
            for (ImMessageDO msg : SqlWriters.fetchList(dsl, MESSAGE, ImMessageDO.class, cond)) {
                out.put(msg.getConversationId(), msg);
            }
        }
        return out;
    }

    /** 会话详情（须为成员）。 */
    @Transactional(readOnly = true)
    public ConversationView getConversation(Long id) {
        Long userId = currentUserId();
        ImConversationDO conv = requireConversation(id);
        requireMember(id, userId);
        return toView(conv, fetchMember(id, userId));
    }

    /**
     * 添加群成员（仅群主）。
     *
     * <p>唯一键 {@code (tenant_id, conversation_id, user_id)} 不区分逻辑删除：曾被移除/退群的
     * 用户会留下 deleted=1 的成员行，若直接 INSERT 会撞唯一键报错。故先按「含已删除」条件查找，
     * 命中则复活该行（恢复 ACTIVE / MEMBER / deleted=0），未命中才新建。</p>
     */
    @Transactional
    public void addMember(Long conversationId, Long userId) {
        Long operator = currentUserId();
        requireGroupConversation(conversationId);
        requireOwner(requireConversation(conversationId), operator);

        ImConversationMemberDO existing = fetchMemberRecord(conversationId, userId);
        if (existing != null) {
            reviveOrReject(existing, conversationId, userId);
            return;
        }

        ImConversationMemberDO m = new ImConversationMemberDO();
        m.setConversationId(conversationId);
        m.setUserId(userId);
        m.setMemberRole(ImStatus.ROLE_MEMBER);
        m.setStatus(ImStatus.STATUS_ACTIVE);
        try {
            SqlWriters.insert(dsl, MEMBER, m);
        } catch (DataIntegrityViolationException e) {
            // 并发加成员由 uk_im_member_conv_user 最终仲裁：回读胜者行，按「已是成员」或「复活」处理
            ImConversationMemberDO winner = fetchMemberRecord(conversationId, userId);
            if (winner == null) {
                throw e;
            }
            reviveOrReject(winner, conversationId, userId);
        }
    }

    private ImConversationMemberDO fetchMemberRecord(Long conversationId, Long userId) {
        return SqlWriters.fetchOne(dsl, MEMBER, ImConversationMemberDO.class,
                MEMBER.field("conversation_id", Long.class).eq(conversationId)
                        .and(MEMBER.field("user_id", Long.class).eq(userId)));
    }

    private void reviveOrReject(ImConversationMemberDO existing, Long conversationId, Long userId) {
        if (existing.getDeleted() == null || existing.getDeleted() == 0) {
            throw BusinessException.conflict("该用户已是会话成员");
        }
        // 窄列更新：保留既有 last_read_message_id 与 version，避免旧快照覆盖并发已读游标
        Map<String, Object> patch = new HashMap<>();
        patch.put("member_role", ImStatus.ROLE_MEMBER);
        patch.put("status", ImStatus.STATUS_ACTIVE);
        patch.put("deleted", 0);
        SqlWriters.updateColumns(dsl, MEMBER, existing.getId(), patch);
        log.info("会话成员已复活 conversationId={} userId={}", conversationId, userId);
    }

    /** 移除群成员：群主移除他人，或本人退群（不可移除群主 / 最后一名成员）。 */
    @Transactional
    public void removeMember(Long conversationId, Long userId) {
        Long operator = currentUserId();
        requireGroupConversation(conversationId);
        ImConversationMemberDO target = fetchMember(conversationId, userId);
        if (target == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "成员不存在");
        }
        if (ImStatus.ROLE_OWNER.equals(target.getMemberRole())) {
            throw BusinessException.badRequest("群主不可被移除");
        }
        if (!target.getUserId().equals(operator)) {
            requireOwner(requireConversation(conversationId), operator);
        }
        SqlWriters.delete(dsl, MEMBER, target.getId(), true);
    }

    /** 本人退出会话：群主退出时把群主转交最早剩余成员；若为最后一名成员则整体逻辑删除。 */
    @Transactional
    public void quitConversation(Long conversationId) {
        Long userId = currentUserId();
        ImConversationDO conv = requireConversation(conversationId);
        ImConversationMemberDO me = fetchMember(conversationId, userId);
        if (me == null) {
            throw BusinessException.of(CommonErrorCode.FORBIDDEN, "您不是会话成员");
        }
        long activeCount = SqlWriters.count(dsl, MEMBER,
                MEMBER.field("conversation_id", Long.class).eq(conversationId)
                        .and(SqlWriters.notDeleted(MEMBER))
                        .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE)));
        if (activeCount <= 1) {
            deleteConversationInternal(conversationId);
            return;
        }
        if (ImStatus.ROLE_OWNER.equals(me.getMemberRole())) {
            // 明确按成员行 id 升序取「最早剩余成员」，LIMIT 1 避免大群全量物化成员行
            List<ImConversationMemberDO> others = SqlWriters.fetchTop(dsl, MEMBER, ImConversationMemberDO.class,
                    MEMBER.field("conversation_id", Long.class).eq(conversationId)
                            .and(SqlWriters.notDeleted(MEMBER))
                            .and(MEMBER.field("user_id", Long.class).ne(userId))
                            .and(MEMBER.field("status", String.class).eq(ImStatus.STATUS_ACTIVE)),
                    1, MEMBER.field("id", Long.class).asc());
            if (!others.isEmpty()) {
                ImConversationMemberDO newOwner = others.get(0);
                // 窄列更新：不覆盖新群主的 last_read_message_id / version 及会话其他并发变更
                SqlWriters.updateColumns(dsl, MEMBER, newOwner.getId(),
                        Map.of("member_role", ImStatus.ROLE_OWNER));
                SqlWriters.updateColumns(dsl, CONVERSATION, conv.getId(),
                        Map.of("owner_id", newOwner.getUserId(), "updated_by", currentOperator()));
            }
        }
        SqlWriters.delete(dsl, MEMBER, me.getId(), true);
    }

    /** 删除会话（仅群主，逻辑删除会话、成员与消息）。 */
    @Transactional
    public void deleteConversation(Long conversationId) {
        Long operator = currentUserId();
        ImConversationDO conv = requireConversation(conversationId);
        requireOwner(conv, operator);
        deleteConversationInternal(conversationId);
    }

    // ---------------- 内部辅助 ----------------

    /**
     * 集合式逻辑删除会话、成员与消息：不先全量物化成员/消息正文再逐行更新，
     * 避免活跃群聊删除时堆占用与 N 次 UPDATE 造成长事务。
     */
    private void deleteConversationInternal(Long conversationId) {
        SqlWriters.delete(dsl, CONVERSATION, conversationId, true);
        LocalDateTime now = LocalDateTime.now();
        Condition memberCond = SqlWriters.withTenant(MEMBER, DSL.and(
                SqlWriters.notDeleted(MEMBER),
                MEMBER.field("conversation_id", Long.class).eq(conversationId)));
        dsl.update(MEMBER.table())
                .set(MEMBER.field("deleted", Integer.class), 1)
                .set(MEMBER.field("updated_at", LocalDateTime.class), now)
                .where(memberCond)
                .execute();
        Condition messageCond = SqlWriters.withTenant(MESSAGE, DSL.and(
                SqlWriters.notDeleted(MESSAGE),
                MESSAGE.field("conversation_id", Long.class).eq(conversationId)));
        dsl.update(MESSAGE.table())
                .set(MESSAGE.field("deleted", Integer.class), 1)
                .set(MESSAGE.field("updated_at", LocalDateTime.class), now)
                .where(messageCond)
                .execute();
    }

    private ConversationView toView(ImConversationDO conv, ImConversationMemberDO myMember) {
        List<ImConversationMemberDO> members = SqlWriters.fetchListBounded(dsl, MEMBER,
                ImConversationMemberDO.class,
                MEMBER.field("conversation_id", Long.class).eq(conv.getId()).and(SqlWriters.notDeleted(MEMBER)),
                MAX_MEMBER_ROWS, MEMBER.field("id", Long.class).asc());
        long unread = computeUnread(conv.getId(), currentUserId(), myMember.getLastReadMessageId());
        List<ImMessageDO> last = SqlWriters.fetchTop(dsl, MESSAGE, ImMessageDO.class,
                MESSAGE.field("conversation_id", Long.class).eq(conv.getId()).and(SqlWriters.notDeleted(MESSAGE)),
                1, MESSAGE.field("id", Long.class).desc());
        return toView(conv, myMember,
                members.stream().map(ImConversationMemberDO::getUserId).toList(),
                unread, last == null || last.isEmpty() ? null : last.get(0));
    }

    /** 视图映射（会话详情走单条查询，会话列表走批量查询，共用同一映射逻辑）。 */
    private ConversationView toView(ImConversationDO conv, ImConversationMemberDO myMember,
                                    List<Long> memberIds, long unreadCount, ImMessageDO lastMessage) {
        ConversationView v = new ConversationView();
        v.setId(conv.getId());
        v.setConversationType(conv.getConversationType());
        v.setTitle(conv.getTitle());
        v.setOwnerId(conv.getOwnerId());
        v.setCreatedAt(conv.getCreatedAt());
        v.setUpdatedAt(conv.getUpdatedAt());
        v.setMemberIds(memberIds);
        v.setMemberCount(memberIds.size());
        v.setUnreadCount(unreadCount);
        if (lastMessage != null) {
            v.setLastMessagePreview(lastMessage.getContent());
            v.setLastMessageAt(lastMessage.getCreatedAt());
        }
        return v;
    }

    long computeUnread(Long conversationId, Long userId, Long lastReadId) {
        Condition cond = MESSAGE.field("conversation_id", Long.class).eq(conversationId)
                .and(SqlWriters.notDeleted(MESSAGE))
                .and(MESSAGE.field("sender_id", Long.class).ne(userId))
                // 已撤回消息正文被清空且不应再打扰接收方，不得计入未读数
                .and(MESSAGE.field("status", String.class).ne(ImStatus.MSG_STATUS_RECALLED));
        if (lastReadId != null) {
            cond = cond.and(MESSAGE.field("id", Long.class).gt(lastReadId));
        }
        return SqlWriters.count(dsl, MESSAGE, cond);
    }

    private ImConversationDO requireConversation(Long conversationId) {
        ImConversationDO conv = SqlWriters.fetchById(dsl, CONVERSATION, ImConversationDO.class, conversationId);
        if (conv == null) {
            throw BusinessException.of(CommonErrorCode.NOT_FOUND, "会话不存在: " + conversationId);
        }
        return conv;
    }

    private ImConversationDO requireGroupConversation(Long conversationId) {
        ImConversationDO conv = requireConversation(conversationId);
        if (!ImStatus.TYPE_GROUP.equals(conv.getConversationType())) {
            throw BusinessException.badRequest("仅群组会话支持该操作");
        }
        return conv;
    }

    private void requireOwner(ImConversationDO conv, Long userId) {
        if (conv.getOwnerId() == null || !conv.getOwnerId().equals(userId)) {
            throw BusinessException.of(CommonErrorCode.FORBIDDEN, "仅群主可执行该操作");
        }
    }

    private void requireMember(Long conversationId, Long userId) {
        if (fetchMember(conversationId, userId) == null) {
            throw BusinessException.of(CommonErrorCode.FORBIDDEN, "您不是该会话成员");
        }
    }

    private ImConversationMemberDO fetchMember(Long conversationId, Long userId) {
        return SqlWriters.fetchOne(dsl, MEMBER, ImConversationMemberDO.class,
                MEMBER.field("conversation_id", Long.class).eq(conversationId)
                        .and(MEMBER.field("user_id", Long.class).eq(userId))
                        .and(SqlWriters.notDeleted(MEMBER)));
    }

    private Long currentUserId() {
        return securityContextFacade.getCurrentPrincipal()
                .map(CurrentPrincipal::userId)
                .orElse(0L);
    }

    private String currentOperator() {
        return securityContextFacade.getCurrentPrincipal()
                .map(p -> p.displayName() != null ? p.displayName() : p.username())
                .orElse("system");
    }
}
