package com.acme.scaffold.plugin.event;

import com.acme.scaffold.common.event.DomainEvent;

/**
 * 插件生命周期领域事件：把加载成功、加载失败与卸载动作暴露给审计/告警订阅方，
 * 避免关键安全事件只停留在应用日志中（CODE-REVIEW §4.7）。
 *
 * <p>事件不含插件字节码或清单原文；{@code reason} 为截断后的失败摘要，
 * 敏感信息不应写入该字段。</p>
 */
public final class PluginLifecycleEvent extends DomainEvent {

    /** 生命周期阶段。 */
    public enum Phase {
        /** 加载并注册成功。 */
        LOADED,
        /** 清单校验、摘要校验、实例化或注册失败（已回滚）。 */
        LOAD_FAILED,
        /** 卸载完成（已撤销扩展、销毁 Bean、关闭类加载器）。 */
        UNLOADED
    }

    private final String pluginId;
    private final Phase phase;
    private final int extensionCount;
    private final String sha256;
    private final String reason;

    public PluginLifecycleEvent(String pluginId, Phase phase, int extensionCount,
                                String sha256, String reason) {
        super(null, "extension");
        this.pluginId = pluginId;
        this.phase = phase;
        this.extensionCount = extensionCount;
        this.sha256 = sha256;
        this.reason = reason;
    }

    public String getPluginId() {
        return pluginId;
    }

    public Phase getPhase() {
        return phase;
    }

    public int getExtensionCount() {
        return extensionCount;
    }

    /** 插件 jar 的 SHA-256（小写十六进制），读取失败时可为 null。 */
    public String getSha256() {
        return sha256;
    }

    /** 失败摘要（仅 LOAD_FAILED / 带清理异常的 UNLOADED 有意义）。 */
    public String getReason() {
        return reason;
    }
}
