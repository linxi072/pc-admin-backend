package com.acme.scaffold.system.config.application;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.event.EventPublishers;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.validation.RecordStatus;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.FetchSupport;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.system.config.domain.model.SysConfigDO;
import com.acme.scaffold.system.config.domain.rule.ConfigGroupRules;
import com.acme.scaffold.system.config.dto.ConfigGroupVO;
import com.acme.scaffold.system.config.dto.ConfigVO;
import com.acme.scaffold.system.config.dto.CreateConfigRequest;
import com.acme.scaffold.system.config.dto.UpdateConfigRequest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 系统配置（参数）服务。
 * <p>
 * 通过 {@code getByKey} 提供"动态读取"能力：以 configKey 为键的内存缓存，
 * 写操作（新增/更新/删除）时同步失效；并支持定时/主动刷新（M36 热更新），
 * 从而在直接改库或经由参数中心界面调整后无需重启即可生效。
 */
@Service
@RequiredArgsConstructor
public class ConfigService {

    private final DSLContext dsl;
    /** 整体引用替换实现原子重建，避免 forceRefresh 期间读线程命中空/半重建缓存。 */
    private volatile ConcurrentHashMap<String, ConfigVO> cache = new ConcurrentHashMap<>();
    /** 缓存失效代次：回源读回填时比对，防止旧读覆盖写后失效。 */
    private final AtomicLong cacheGeneration = new AtomicLong();

    /** 桥接自代码生成层 {@code Tables.SYS_CONFIG} 的类型安全表引用（B14）。 */
    private static final SqlTables.TableRef CONFIG = SqlTables.SYS_CONFIG;

    public List<ConfigVO> list() {
        List<SysConfigDO> all = SqlWriters.fetchList(dsl, CONFIG, SysConfigDO.class,
                SqlWriters.notDeleted(CONFIG),
                SqlTables.SYS_CONFIG.field("config_key", String.class).asc());
        return all.stream().map(this::toVO).collect(Collectors.toList());
    }

    /**
     * 按命名空间前缀分组（M36）：聚合为「分组 → 配置项列表」，便于前端分区展示与聚合返回。
     */
    public List<ConfigGroupVO> listGrouped() {
        List<ConfigVO> all = list();
        Map<String, List<ConfigVO>> byGroup = all.stream()
                .collect(Collectors.groupingBy(c -> ConfigGroupRules.deriveGroup(c.configKey())));
        List<ConfigGroupVO> groups = new ArrayList<>();
        byGroup.forEach((group, items) ->
                groups.add(new ConfigGroupVO(group, ConfigGroupRules.groupLabel(group), items)));
        groups.sort(Comparator.comparing(ConfigGroupVO::group));
        return groups;
    }

    /**
     * 主动刷新配置缓存（M36 热更新）：清空后从库重新全量加载，使直接改库或经参数中心界面
     * 的调整立即生效，无需重启。供 {@code POST /api/system/configs/refresh} 调用，亦由定时任务周期触发。
     */
    /** 刷新与写失效共用锁，避免整表替换与单键失效交错导致旧值覆盖新值。 */
    private final Object refreshLock = new Object();

    public void forceRefresh() {
        synchronized (refreshLock) {
            long before = cacheGeneration.get();
            List<ConfigVO> all = list();
            if (cacheGeneration.get() != before) {
                // 读库期间有写操作提交并失效缓存，重读一次避免将旧快照回填为新缓存
                all = list();
            }
            ConcurrentHashMap<String, ConfigVO> fresh = new ConcurrentHashMap<>();
            all.forEach(vo -> fresh.put(vo.configKey(), vo));
            cacheGeneration.incrementAndGet();
            cache = fresh;
        }
    }

    private void invalidateConfigs(String... keys) {
        synchronized (refreshLock) {
            cacheGeneration.incrementAndGet();
            for (String key : keys) {
                if (key != null) {
                    cache.remove(key);
                }
            }
        }
    }

    /**
     * 定时刷新（M36 热更新）：默认每 30s 重建缓存，覆盖「直连数据库变更未走应用写接口」的场景。
     * 仅重建内存视图，无外部副作用；与写接口的缓存失效互补，保证最终一致。
     */
    @Scheduled(fixedDelay = 30_000)
    public void scheduledRefresh() {
        forceRefresh();
    }

    /**
     * 按配置键动态读取：命中缓存直接返回；未命中则从库加载并回填缓存。
     */
    public ConfigVO getByKey(String key) {
        long generation;
        ConcurrentHashMap<String, ConfigVO> snapshot;
        // 代次与缓存引用须在同一锁内读取，否则整体刷新递增代次后、替换引用前，
        // 读线程可能以新代次命中旧缓存快照
        synchronized (refreshLock) {
            generation = cacheGeneration.get();
            snapshot = cache;
        }
        ConfigVO cached = snapshot.get(key);
        if (cached != null) {
            return cached;
        }
        SysConfigDO c = SqlWriters.fetchOne(dsl, CONFIG, SysConfigDO.class,
                DSL.and(SqlWriters.notDeleted(CONFIG),
                        SqlTables.SYS_CONFIG.field("config_key", String.class).eq(key)));
        if (c == null) {
            return null;
        }
        ConfigVO vo = toVO(c);
        // 期间若发生写失效或整体刷新，不得把旧值回填进任何代次的缓存
        if (cacheGeneration.get() == generation) {
            snapshot.putIfAbsent(key, vo);
            // putIfAbsent 与失效的 TOCTOU 窗口：写后复核代次并撤销过期回填
            if (cacheGeneration.get() != generation) {
                snapshot.remove(key, vo);
            }
        }
        return vo;
    }

    @Transactional
    public Long create(CreateConfigRequest req) {
        if (existsByKey(req.configKey())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "配置键已存在");
        }
        SysConfigDO c = new SysConfigDO();
        c.setConfigKey(req.configKey());
        c.setConfigName(req.configName());
        c.setConfigValue(req.configValue());
        c.setDefaultValue(req.defaultValue());
        c.setConfigType(req.configType() == null ? "STRING" : req.configType());
        c.setRemark(req.remark());
        c.setEditable(req.editable() == null ? 1 : req.editable());
        c.setStatus(RecordStatus.normalize(req.status()));
        SqlWriters.insert(dsl, CONFIG, c);
        EventPublishers.runAfterCommit(() -> invalidateConfigs(req.configKey()));
        return c.getId();
    }

    @Transactional
    public void update(Long id, UpdateConfigRequest req) {
        SysConfigDO existing = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, CONFIG, SysConfigDO.class, id), "配置不存在");
        if (!existing.getConfigKey().equals(req.configKey()) && existsByKey(req.configKey())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "配置键已存在");
        }
        String oldKey = existing.getConfigKey();
        SysConfigDO c = new SysConfigDO();
        c.setConfigKey(req.configKey());
        c.setConfigName(req.configName());
        c.setConfigValue(req.configValue());
        c.setDefaultValue(req.defaultValue() == null ? existing.getDefaultValue() : req.defaultValue());
        c.setConfigType(req.configType() == null ? existing.getConfigType() : req.configType());
        c.setRemark(req.remark());
        c.setEditable(req.editable() == null ? existing.getEditable() : req.editable());
        c.setStatus(RecordStatus.mergeOrKeep(req.status(), existing.getStatus()));
        SqlWriters.updateById(dsl, CONFIG, id, c);
        EventPublishers.runAfterCommit(() -> invalidateConfigs(oldKey, req.configKey()));
    }

    @Transactional
    public void delete(Long id) {
        SysConfigDO existing = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, CONFIG, SysConfigDO.class, id), "配置不存在");
        SqlWriters.delete(dsl, CONFIG, id, true);
        EventPublishers.runAfterCommit(() -> invalidateConfigs(existing.getConfigKey()));
    }

    private ConfigVO toVO(SysConfigDO c) {
        return new ConfigVO(c.getId(), c.getConfigKey(), c.getConfigName(), c.getConfigValue(),
                c.getDefaultValue(), c.getConfigType(), c.getRemark(), c.getEditable(), c.getStatus());
    }

    private boolean existsByKey(String key) {
        return SqlWriters.count(dsl, CONFIG,
                DSL.and(SqlWriters.notDeleted(CONFIG),
                        SqlTables.SYS_CONFIG.field("config_key", String.class).eq(key))) > 0;
    }
}
