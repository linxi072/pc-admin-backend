package com.acme.scaffold.system.announcement.application;
import com.acme.scaffold.common.api.dto.PageResult;
import com.acme.scaffold.common.context.SecurityContextFacade;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.util.MergeFields;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.FetchSupport;
import com.acme.scaffold.mybatis.dsl.SqlSorts;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.mybatis.dsl.SqlLike;
import com.acme.scaffold.system.announcement.domain.model.SysAnnouncementDO;
import com.acme.scaffold.system.announcement.dto.AnnouncementQuery;
import com.acme.scaffold.system.announcement.dto.AnnouncementView;
import com.acme.scaffold.system.announcement.dto.CreateAnnouncementRequest;
import com.acme.scaffold.system.announcement.dto.UpdateAnnouncementRequest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 系统公告服务：发布 / 编辑 / 定时生效 / 下线 / 置顶 / 关键词检索。
 *
 * <p><b>状态机</b>：DRAFT(草稿) → PUBLISHED(已发布) → OFFLINE(已下线)。
 * <ul>
 *   <li>发布(publish)：DRAFT 或 OFFLINE 可发布；publishAt 为空表示立即生效，否则到点后由
 *       {@link #publishDueAnnouncements()} 或列表读取时自动可见。</li>
 *   <li>下线(offline)：PUBLISHED → OFFLINE，记录 offlineAt。</li>
 *   <li>编辑(update)：仅 DRAFT / OFFLINE 允许，避免线上公告被静默篡改。</li>
 *   <li>过期：expireAt < now 的 PUBLISHED 公告由定时任务自动置为 OFFLINE。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AnnouncementService {
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    private static final String DRAFT = "DRAFT";
    private static final String PUBLISHED = "PUBLISHED";
    private static final String OFFLINE = "OFFLINE";

    /** 公告列表可排序字段白名单：客户端字段名 → 数据库列名（白名单外一律忽略）。 */
    private static final Map<String, String> ANNOUNCEMENT_SORT_FIELDS = SqlSorts.whitelist(
            "id", "id",
            "title", "title",
            "status", "status",
            "isTop", "is_top",
            "publishAt", "publish_at",
            "expireAt", "expire_at",
            "createdAt", "created_at");

    private static final SqlTables.TableRef ANNOUNCEMENT = SqlTables.SYS_ANNOUNCEMENT;

    private final DSLContext dsl;
    private final SecurityContextFacade securityContextFacade;

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /**
     * 分页查询公告。排序：置顶优先，其次发布时间倒序。
     * onlyValid=true 时附加「已发布且在有效期内」条件。
     */
    public PageResult<AnnouncementView> list(AnnouncementQuery query) {
        LocalDateTime now = LocalDateTime.now();
        List<Condition> conds = new ArrayList<>();
        conds.add(SqlWriters.notDeleted(ANNOUNCEMENT));

        if (StringUtils.hasText(query.keyword())) {
            String kw = SqlLike.contains(query.keyword().trim());
            conds.add(DSL.or(
                    ANNOUNCEMENT.field("title", String.class).like(kw, SqlLike.ESCAPE),
                    ANNOUNCEMENT.field("content", String.class).like(kw, SqlLike.ESCAPE)));
        }
        if (StringUtils.hasText(query.status())) {
            conds.add(ANNOUNCEMENT.field("status", String.class).eq(query.status()));
        }
        if (Boolean.TRUE.equals(query.onlyValid())) {
            conds.add(ANNOUNCEMENT.field("status", String.class).eq(PUBLISHED));
            conds.add(DSL.or(ANNOUNCEMENT.field("publish_at", LocalDateTime.class).isNull(),
                    ANNOUNCEMENT.field("publish_at", LocalDateTime.class).le(now)));
            conds.add(DSL.or(ANNOUNCEMENT.field("expire_at", LocalDateTime.class).isNull(),
                    ANNOUNCEMENT.field("expire_at", LocalDateTime.class).gt(now)));
        }

        var pageQuery = query.toPageQuery();
        PageResult<SysAnnouncementDO> page = SqlWriters.page(dsl, ANNOUNCEMENT,
                SysAnnouncementDO.class, DSL.and(conds), pageQuery,
                SqlSorts.resolve(ANNOUNCEMENT, pageQuery, ANNOUNCEMENT_SORT_FIELDS,
                        // 默认：置顶优先(is_top 倒序)，其次发布时间倒序
                        ANNOUNCEMENT.field("is_top", Integer.class).desc(),
                        ANNOUNCEMENT.field("publish_at", LocalDateTime.class).desc().nullsLast(),
                        ANNOUNCEMENT.field("id", Long.class).desc()));

        List<AnnouncementView> views = page.records().stream()
                .map(a -> AnnouncementView.from(a, AnnouncementView.isEffective(a, now)))
                .toList();
        return new PageResult<>(page.page(), page.size(), page.total(), views);
    }

    /** 公告详情；查看时累加浏览次数。 */
    @Transactional
    public AnnouncementView get(Long id) {
        SysAnnouncementDO a = getDO(id);
        // 浏览计数（不影响业务语义，失败不阻断）
        try {
            dsl.update(ANNOUNCEMENT.table())
                    .set(ANNOUNCEMENT.field("view_count", Integer.class),
                            ANNOUNCEMENT.field("view_count", Integer.class).plus(1))
                    .where(SqlWriters.withTenant(ANNOUNCEMENT,
                            SqlWriters.notDeleted(ANNOUNCEMENT).and(ANNOUNCEMENT.field("id", Long.class).eq(id))))
                    .execute();
            a.setViewCount((a.getViewCount() == null ? 0 : a.getViewCount()) + 1);
        } catch (Exception e) {
            log.warn("公告浏览计数累加失败 id={}", id, e);
        }
        return AnnouncementView.from(a, AnnouncementView.isEffective(a, LocalDateTime.now()));
    }

    // ------------------------------------------------------------------
    // 写操作
    // ------------------------------------------------------------------

    /** 新建公告，初始为草稿。 */
    @Transactional
    public Long create(CreateAnnouncementRequest request) {
        validatePeriod(request.publishAt(), request.expireAt());
        SysAnnouncementDO a = new SysAnnouncementDO();
        a.setTitle(request.title().trim());
        a.setContent(request.content());
        a.setStatus(DRAFT);
        a.setIsTop(request.isTop() != null && request.isTop() == 1 ? 1 : 0);
        a.setPublishAt(request.publishAt());
        a.setExpireAt(request.expireAt());
        a.setPublisherId(currentUserId());
        SqlWriters.insert(dsl, ANNOUNCEMENT, a);
        return a.getId();
    }

    /** 编辑公告；仅草稿/已下线可编辑。 */
    @Transactional
    public void update(Long id, UpdateAnnouncementRequest request) {
        SysAnnouncementDO exist = getDO(id);
        if (PUBLISHED.equals(exist.getStatus())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "公告已发布，请先下线后再编辑");
        }
        validatePeriod(request.publishAt(), request.expireAt());

        // 窄列更新：仅写本次可编辑字段，不覆盖 view_count / read_count / audience_count / status 等并发值
        Map<String, Object> patch = new HashMap<>();
        if (request.title() != null) {
            patch.put("title", request.title().trim());
        }
        if (request.content() != null) {
            patch.put("content", request.content());
        }
        if (request.isTop() != null) {
            patch.put("is_top", request.isTop());
        }
        patch.put("publish_at", request.publishAt());
        patch.put("expire_at", request.expireAt());
        SqlWriters.updateColumns(dsl, ANNOUNCEMENT, id, patch);
    }

    /**
     * 发布公告：草稿/已下线 → 已发布。
     * publishAt 为空表示立即生效；否则等待到点由定时任务或读取时自动可见。
     */
    @Transactional
    public void publish(Long id, LocalDateTime publishAt, LocalDateTime expireAt) {
        SysAnnouncementDO exist = getDO(id);
        if (PUBLISHED.equals(exist.getStatus())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "公告已是已发布状态");
        }
        LocalDateTime effectiveAt = MergeFields.orKeep(() -> publishAt, exist::getPublishAt);
        LocalDateTime expire = MergeFields.orKeep(() -> expireAt, exist::getExpireAt);
        validatePeriod(effectiveAt, expire);

        // 窄列更新：保留 is_top / view_count / read_count 等既有列；
        // offline_at 显式置 null 清空下线时间（updateById 的 NOT_NULL 策略会跳过 null 字段）
        Map<String, Object> patch = new HashMap<>();
        patch.put("status", PUBLISHED);
        patch.put("publish_at", effectiveAt);
        patch.put("expire_at", expire);
        patch.put("published_at", LocalDateTime.now());
        patch.put("offline_at", null);
        patch.put("publisher_id", currentUserId());
        // V40 已读率分母快照：懒插入回执模型下回执表只含已读行，分母（受众数）
        // 必须在发布时落列；重新发布按当前活跃用户刷新快照
        patch.put("audience_count", countActiveUsers());
        SqlWriters.updateColumns(dsl, ANNOUNCEMENT, id, patch);
    }

    /** 下线公告：已发布 → 已下线。 */
    @Transactional
    public void offline(Long id) {
        SysAnnouncementDO exist = getDO(id);
        if (!PUBLISHED.equals(exist.getStatus())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "仅已发布的公告可以下线");
        }
        SqlWriters.updateColumns(dsl, ANNOUNCEMENT, id,
                Map.of("status", OFFLINE, "offline_at", LocalDateTime.now()));
    }

    /** 切换置顶。 */
    @Transactional
    public void toggleTop(Long id) {
        SysAnnouncementDO exist = getDO(id);
        // 仅更新置顶列，避免默认 status="DRAFT" 把已发布公告静默改回草稿并清零计数
        SqlWriters.updateColumns(dsl, ANNOUNCEMENT, id,
                Map.of("is_top", exist.getIsTop() != null && exist.getIsTop() == 1 ? 0 : 1));
    }

    /** 删除公告（逻辑删除）。 */
    @Transactional
    public void delete(Long id) {
        getDO(id);
        SqlWriters.delete(dsl, ANNOUNCEMENT, id, true);
    }

    // ------------------------------------------------------------------
    // 定时任务支持
    // ------------------------------------------------------------------

    /**
     * 扫描到期公告并自动下线（由 Quartz 周期调用）。
     * 条件：status=PUBLISHED 且 expire_at < now。
     *
     * @return 本次自动下线的条数
     */
    @Transactional
    public int offlineExpired() {
        LocalDateTime now = LocalDateTime.now();
        return dsl.update(ANNOUNCEMENT.table())
                .set(ANNOUNCEMENT.field("status", String.class), OFFLINE)
                .set(ANNOUNCEMENT.field("offline_at", LocalDateTime.class), now)
                .where(ANNOUNCEMENT.field("status", String.class).eq(PUBLISHED))
                .and(ANNOUNCEMENT.field("expire_at", LocalDateTime.class).lt(now))
                .execute();
    }

    // ------------------------------------------------------------------
    // 内部方法
    // ------------------------------------------------------------------

    /** 有效期校验：截止必须晚于生效。 */
    private void validatePeriod(LocalDateTime publishAt, LocalDateTime expireAt) {
        if (publishAt != null && expireAt != null && !expireAt.isAfter(publishAt)) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "有效期截止时间必须晚于生效时间");
        }
    }

    private SysAnnouncementDO getDO(Long id) {
        SysAnnouncementDO a = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, ANNOUNCEMENT, SysAnnouncementDO.class, id), "公告不存在");
        return a;
    }

    private Long currentUserId() {
        return securityContextFacade.getCurrentPrincipal().map(p -> p.userId()).orElse(null);
    }

    /** 活跃用户数：公告发布时的受众快照（V40 已读率分母）。 */
    private int countActiveUsers() {
        return (int) SqlWriters.count(dsl, USER,
                DSL.and(SqlWriters.notDeleted(USER),
                        USER.field("status", String.class).eq("ACTIVE")));
    }
}
