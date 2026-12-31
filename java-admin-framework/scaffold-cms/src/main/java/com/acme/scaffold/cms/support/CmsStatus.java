package com.acme.scaffold.cms.support;

import com.acme.scaffold.common.exception.BusinessException;
import java.util.Locale;

/**
 * 内容发布态。以 VARCHAR 持久化，应用层负责校验与流转。
 *
 * <ul>
 *   <li>{@code DRAFT}：草稿，未对外可见；</li>
 *   <li>{@code PUBLISHED}：已发布，对外可见；</li>
 *   <li>{@code OFFLINE}：已下线，停止对外可见（保留历史）。</li>
 * </ul>
 */
public enum CmsStatus {
    DRAFT,
    PUBLISHED,
    OFFLINE;

    /** 栏目自身的启用态（ACTIVE / DISABLED），与文章发布态共用枚举语义、独立字段。 */
    public static final String CATEGORY_ACTIVE = "ACTIVE";
    public static final String CATEGORY_DISABLED = "DISABLED";

    public static boolean isPublishable(String status) {
        return PUBLISHED.name().equals(status);
    }

    /** 归一化并校验文章状态，拒绝任意非法字符串落库为脏发布态。 */
    public static String requireArticleStatus(String status) {
        if (status == null) {
            return DRAFT.name();
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        for (CmsStatus value : values()) {
            if (value.name().equals(normalized)) {
                return normalized;
            }
        }
        throw BusinessException.badRequest("文章状态非法: " + status);
    }

    /** 归一化并校验栏目启用态（ACTIVE / DISABLED）。 */
    public static String requireCategoryStatus(String status) {
        if (status == null) {
            return CATEGORY_ACTIVE;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (CATEGORY_ACTIVE.equals(normalized) || CATEGORY_DISABLED.equals(normalized)) {
            return normalized;
        }
        throw BusinessException.badRequest("栏目状态非法: " + status);
    }
}
