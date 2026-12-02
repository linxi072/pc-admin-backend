package com.acme.scaffold.monitor.detection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.acme.scaffold.mybatis.dsl.ExecuteContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * N+1 检测链路回归（framework 检测层）：同构指纹归一化（字面量/数字折叠、空白压缩、
 * 等号紧缩）、跨阈值仅越限一次上报、阈值下限钳 2、请求级 reset 清理线程局部计数、
 * 监听器仅在越限点登记留存与 fail 模式抛阻断异常（登记失败静默吞掉）、
 * 请求过滤器先清理再放行、留存的环形淘汰与倒序检索、防御性登记（空指纹忽略 /
 * 计数下限 / 超长截断）、清空仅清列表而累计口径单调。全程零 Spring 依赖。
 */
class NPlusOneDetectionChainTest {

    // ------------------------------------------------------------------
    // NPlusOneProbe：归一化与计数
    // ------------------------------------------------------------------

    @Test
    void normalizeShouldFoldLiteralsNumbersWhitespaceAndEquals() {
        String a = NPlusOneProbe.normalize("SELECT * FROM sys_user WHERE id = 1");
        String b = NPlusOneProbe.normalize("select *  from sys_user where id=2");
        assertEquals(a, b);

        String lit1 = NPlusOneProbe.normalize("where name = 'alice'");
        String lit2 = NPlusOneProbe.normalize("WHERE name='bob'");
        assertEquals(lit1, lit2);
        assertTrue(a.contains("id=?"));
        assertEquals("", NPlusOneProbe.normalize(null));
    }

    @Test
    void recordShouldSignalTrueOnlyAtThresholdCrossing() {
        NPlusOneProbe probe = new NPlusOneProbe(3);
        String sql = "select * from t where id = 1";
        assertFalse(probe.record(sql));
        assertFalse(probe.record("select * from t where id = 2"));
        // 仅参数不同的同构 SQL 聚合：第 3 次恰好跨越阈值
        assertTrue(probe.record(sql));
        // 跨越后的后续执行不再重复上报（防刷屏）
        assertFalse(probe.record(sql));
        assertEquals(4, probe.count(sql));
    }

    @Test
    void probeConstructorShouldClampThresholdToTwo() {
        assertEquals(2, new NPlusOneProbe(0).threshold());
        assertEquals(2, new NPlusOneProbe(-5).threshold());
        assertEquals(10, new NPlusOneProbe().threshold());
        assertFalse(new NPlusOneProbe().isFailMode());
    }

    @Test
    void resetShouldClearThreadLocalCounts() {
        NPlusOneProbe probe = new NPlusOneProbe(2);
        probe.record("select 1");
        probe.reset();
        assertEquals(0, probe.count("select 1"));
        // 重置后重新计数（模拟线程池复用后的新请求）
        assertFalse(probe.record("select 1"));
    }

    // ------------------------------------------------------------------
    // NPlusOneListener：登记与 fail 模式
    // ------------------------------------------------------------------

    @Test
    void listenerShouldRegisterSuspectOnlyAtBreach() {
        NPlusOneProbe probe = new NPlusOneProbe(2);
        NPlusOneSuspectRegistry registry = new NPlusOneSuspectRegistry(10);
        NPlusOneListener listener = new NPlusOneListener(probe, registry);
        ExecuteContext ctx = new ExecuteContext("select * from t where id = 7");

        listener.executeEnd(ctx);
        listener.executeEnd(ctx);
        listener.executeEnd(ctx);

        // 仅在恰好跨越阈值的那一次登记留存
        assertEquals(1, registry.size());
        NPlusOneSuspect suspect = registry.recent(1).get(0);
        assertEquals(NPlusOneProbe.normalize("select * from t where id = 7"), suspect.fingerprint());
        assertEquals(2, suspect.count());
        assertEquals("select * from t where id = 7", suspect.sampleSql());
        assertEquals(Thread.currentThread().getName(), suspect.threadName());
        assertTrue(suspect.timestampMillis() > 0);
    }

    @Test
    void listenerFailModeShouldThrowAtThresholdCrossing() {
        NPlusOneProbe probe = new NPlusOneProbe(2, true);
        NPlusOneListener listener = new NPlusOneListener(probe, new NPlusOneSuspectRegistry());
        ExecuteContext ctx = new ExecuteContext("select 1");

        listener.executeEnd(ctx);
        NPlusOneThresholdExceededException ex = assertThrows(NPlusOneThresholdExceededException.class,
                () -> listener.executeEnd(ctx));
        assertTrue(ex.getMessage().contains("2 次"));
        assertTrue(ex.getMessage().contains(NPlusOneProbe.normalize("select 1")));
    }

    @Test
    void listenerShouldSwallowRegistryFailures() {
        NPlusOneProbe probe = new NPlusOneProbe(2);
        @SuppressWarnings("unchecked")
        NPlusOneSuspectRegistry registry = mock(NPlusOneSuspectRegistry.class);
        doThrow(new IllegalStateException("boom")).when(registry)
                .record(anyString(), anyString(), anyInt());
        NPlusOneListener listener = new NPlusOneListener(probe, registry);
        ExecuteContext ctx = new ExecuteContext("select 1");
        listener.executeEnd(ctx);

        // 登记失败不中断 jOOQ 执行链路（只增旁路）
        listener.executeEnd(ctx);
        verify(registry, times(1)).record(anyString(), anyString(), anyInt());
    }

    // ------------------------------------------------------------------
    // NPlusOneResetFilter：请求级清理
    // ------------------------------------------------------------------

    @Test
    void resetFilterShouldResetBeforeChainProceeds() throws Exception {
        NPlusOneProbe probe = new NPlusOneProbe(2);
        probe.record("select 1");
        NPlusOneResetFilter filter = new NPlusOneResetFilter(probe);
        FilterChain chain = Mockito.mock(FilterChain.class);
        Mockito.doAnswer(inv -> {
            // 放行时本请求的线程局部计数已被清零
            assertEquals(0, probe.count("select 1"));
            return null;
        }).when(chain).doFilter(Mockito.any(), Mockito.any());

        filter.doFilter(Mockito.mock(ServletRequest.class), Mockito.mock(ServletResponse.class), chain);
        verify(chain, Mockito.times(1)).doFilter(Mockito.any(), Mockito.any());
    }

    // ------------------------------------------------------------------
    // NPlusOneSuspectRegistry：留存语义
    // ------------------------------------------------------------------

    @Test
    void registryShouldEvictOldestAndReturnLatestFirst() {
        NPlusOneSuspectRegistry registry = new NPlusOneSuspectRegistry(2);
        registry.record("fp-a", "sql a", 3);
        registry.record("fp-b", "sql b", 3);
        registry.record("fp-c", "sql c", 3);

        assertEquals(2, registry.size());
        assertEquals(2, registry.capacity());
        // 容量 2 存 3 条：最旧（fp-a）被挤出，最新在前
        assertEquals(List.of("fp-c", "fp-b"),
                registry.recent(10).stream().map(NPlusOneSuspect::fingerprint).toList());
    }

    @Test
    void registryRecentShouldHandleLimitsAndImmutability() {
        NPlusOneSuspectRegistry registry = new NPlusOneSuspectRegistry(5);
        assertEquals(List.of(), registry.recent(0));
        assertEquals(List.of(), registry.recent(-1));
        registry.record("fp-a", "sql", 1);
        registry.record("fp-b", "sql", 1);
        assertEquals(2, registry.recent(50).size());
        List<NPlusOneSuspect> recent = registry.recent(1);
        assertEquals(List.of("fp-b"), recent.stream().map(NPlusOneSuspect::fingerprint).toList());
        assertThrows(UnsupportedOperationException.class, () -> recent.add(null));
    }

    @Test
    void registryShouldDefendInvalidInputsAndKeepTotalAcrossClear() {
        NPlusOneSuspectRegistry registry = new NPlusOneSuspectRegistry(5);
        registry.record(null, "sql", 3);
        registry.record("  ", "sql", 3);
        assertEquals(0, registry.size());

        registry.record("fp", "sql", 0);
        assertEquals(1, registry.recent(1).get(0).count());

        String longSql = "x".repeat(NPlusOneSuspectRegistry.MAX_SAMPLE_SQL_LENGTH + 100);
        registry.record("fp", longSql, 5);
        NPlusOneSuspect truncated = registry.recent(1).get(0);
        assertEquals(NPlusOneSuspectRegistry.MAX_SAMPLE_SQL_LENGTH + "...[truncated]".length(),
                truncated.sampleSql().length());

        long before = registry.total();
        registry.clear();
        assertEquals(0, registry.size());
        // 累计越限次数与最近登记时间在清空后保持（单调口径）
        assertEquals(before, registry.total());
        assertTrue(registry.lastBreachAt() > 0);
    }
}
