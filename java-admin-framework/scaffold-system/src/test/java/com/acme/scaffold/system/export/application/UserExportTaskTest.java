package com.acme.scaffold.system.export.application;

import com.acme.scaffold.common.api.dto.KeysetPageResult;
import com.acme.scaffold.common.api.dto.PageResult;
import com.acme.scaffold.system.user.application.UserService;
import com.acme.scaffold.system.user.dto.UserQuery;
import com.acme.scaffold.system.user.dto.UserView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用户导出走游标分页、绕过 OFFSET 5000 行护栏并按上限截断的回归。 */
class UserExportTaskTest {

    @Test
    void exportUsesKeysetAndTruncatesAtMaxRowsWithoutHittingOffsetLimit() {
        FakeUserService service = new FakeUserService(12_000);
        UserExportTask task = new UserExportTask(service);

        List<List<String>> rows = task.rows(Map.of("username", "zh", "orgId", "not-a-number"));

        assertEquals(10_000, rows.size(), "超过单次导出上限时应截断为 10000 行，而不是触发 OFFSET 护栏异常");
        assertEquals("1", rows.get(0).get(0));
        assertEquals("zh", service.lastUsername);
        assertNull(service.lastOrgId, "非法 orgId 应视作不过滤");
        assertEquals(0, service.offsetCalls, "导出路径不得再走 OFFSET 深翻页接口");
    }

    @Test
    void exportBelowLimitReturnsAllRows() {
        FakeUserService service = new FakeUserService(350);
        UserExportTask task = new UserExportTask(service);

        assertEquals(350, task.rows(Map.of()).size());
        assertTrue(service.endedByHasNext);
    }

    private static final class FakeUserService extends UserService {

        private final int total;
        private int offsetCalls;
        private boolean endedByHasNext;
        private String lastUsername;
        private Long lastOrgId;

        FakeUserService(int total) {
            super(null, null, null, null, null, null, null, null, null);
            this.total = total;
        }

        @Override
        public PageResult<UserView> list(UserQuery query) {
            offsetCalls++;
            throw new AssertionError("用户导出不应调用带 OFFSET 护栏的 list()");
        }

        @Override
        public KeysetPageResult<UserView> listKeyset(int size, String cursor,
                String username, String status, Long orgId, Long roleId) {
            lastUsername = username;
            lastOrgId = orgId;
            int from = cursor == null || cursor.isEmpty() ? 0 : Integer.parseInt(cursor);
            int to = Math.min(from + size, total);
            List<UserView> records = new ArrayList<>();
            for (int i = from; i < to; i++) {
                records.add(new UserView((long) i + 1, "u" + (i + 1), "用户" + (i + 1),
                        null, null, null, List.of(), List.of(), null, List.of(),
                        null, List.of(), "ENABLED", null));
            }
            boolean hasNext = to < total;
            if (!hasNext) {
                endedByHasNext = true;
            }
            return KeysetPageResult.of(records.size(), records, hasNext ? String.valueOf(to) : null);
        }
    }
}
