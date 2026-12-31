package com.acme.scaffold.plugin;

import com.acme.scaffold.common.event.DomainEvent;
import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.plugin.ExtensionDescriptor;
import com.acme.scaffold.common.plugin.ExtensionPoint;
import com.acme.scaffold.common.plugin.ExtensionRegistry;
import com.acme.scaffold.plugin.event.PluginLifecycleEvent;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.context.ApplicationContext;

/**
 * 插件生命周期管理器：加载外部 jar，按清单实例化 {@link ExtensionPoint} 实现，
 * 经 {@link AutowireCapableBeanFactory#createBean(Class)} 完成依赖注入后注册到
 * {@link ExtensionRegistry}。
 *
 * <p>每个插件拥有独立的 {@link URLClassLoader}（父加载器为当前上下文类加载器，
 * 因此扩展类可访问 common 中的扩展点契约）。加载与卸载均为原子操作：
 * 加载失败时撤销本次已注册扩展、销毁已创建 Bean 并关闭类加载器；
 * 卸载时先撤销注册表条目，再销毁 Bean、释放类加载器，之后可重新加载同一插件。
 */
@Slf4j
public class PluginManager {

    /** 单个插件 jar 体积上限（64 MiB），防止超大归档拖垮宿主内存与启动耗时。 */
    private static final long MAX_JAR_BYTES = 64L * 1024 * 1024;

    private final AutowireCapableBeanFactory beanFactory;
    private final ExtensionRegistry registry;
    private final EventPublisher eventPublisher;
    private final Map<String, PluginHandle> loaded = new ConcurrentHashMap<>();

    public PluginManager(ApplicationContext applicationContext, ExtensionRegistry registry) {
        Objects.requireNonNull(applicationContext, "applicationContext");
        this.beanFactory = applicationContext.getAutowireCapableBeanFactory();
        this.registry = Objects.requireNonNull(registry, "registry");
        // 容器未提供事件总线时降级为 no-op，保证独立测试/轻量装配可用
        this.eventPublisher = applicationContext.getBeanProvider(EventPublisher.class)
                .getIfAvailable(PluginManager::noOpEventPublisher);
    }

    /**
     * 加载一个插件 jar 并注册其中声明的扩展。
     *
     * @param jar 插件 jar 路径（须为常规文件，内含 META-INF/scaffold-extensions/extensions.json）
     * @throws IOException 读取清单、实例化扩展或加载失败
     */
    public synchronized void loadPlugin(Path jar) throws IOException {
        loadPlugin(jar, null);
    }

    /**
     * 加载插件并可选校验 jar 的 SHA-256 摘要（小写十六进制，忽略大小写）。
     * 摘要不匹配时在创建类加载器之前拒绝，并发布 {@code LOAD_FAILED} 生命周期事件。
     *
     * @param jar             插件 jar 路径
     * @param expectedSha256  部署流水线下发的期望摘要；null/空白表示仅记录摘要不强制校验
     * @throws IOException 摘要校验失败、读取清单、实例化扩展或加载失败
     */
    public synchronized void loadPlugin(Path jar, String expectedSha256) throws IOException {
        if (!Files.isRegularFile(jar)) {
            throw new IllegalArgumentException("插件路径不是常规文件: " + jar);
        }
        if (Files.size(jar) > MAX_JAR_BYTES) {
            throw new IOException("插件 jar 超过大小上限: " + MAX_JAR_BYTES + " bytes, jar=" + jar);
        }
        String sha256 = sha256Of(jar);
        if (expectedSha256 != null && !expectedSha256.isBlank()
                && !MessageDigest.isEqual(sha256.getBytes(StandardCharsets.UTF_8),
                        expectedSha256.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8))) {
            String reason = "插件 SHA-256 校验失败: jar=" + jar;
            log.warn(reason);
            publish(new PluginLifecycleEvent(jar.getFileName().toString(),
                    PluginLifecycleEvent.Phase.LOAD_FAILED, 0, sha256, reason));
            throw new IOException(reason);
        }
        URL url = jar.toUri().toURL();
        URLClassLoader cl = new URLClassLoader(new URL[]{url}, Thread.currentThread().getContextClassLoader());
        List<Object> created = new ArrayList<>();
        List<ExtensionDescriptor> registered = new ArrayList<>();
        String pluginId = jar.getFileName().toString();
        try {
            ExtensionScanner.PluginManifest manifest = ExtensionScanner.scan(cl);
            if (manifest.id != null && !manifest.id.isBlank()) {
                pluginId = manifest.id.trim();
            }
            if (loaded.containsKey(pluginId)) {
                throw new IllegalStateException("插件已加载: " + pluginId);
            }
            List<ExtensionScanner.ExtensionEntry> entries = manifest.extensions == null
                    ? List.of() : manifest.extensions;
            Map<String, ExtensionDescriptor> descriptorsById = new LinkedHashMap<>();
            for (ExtensionScanner.ExtensionEntry e : entries) {
                if (e == null || e.className == null || e.className.isBlank()) {
                    continue;
                }
                // initialize=false：先做类型/可见性校验，避免任意非扩展类的静态初始化块在校验前执行
                Class<?> clazz = Class.forName(e.className.trim(), false, cl);
                if (!ExtensionPoint.class.isAssignableFrom(clazz)) {
                    throw new IllegalArgumentException("扩展类必须实现 ExtensionPoint: " + e.className);
                }
                if (clazz.isInterface() || Modifier.isAbstract(clazz.getModifiers())) {
                    throw new IllegalArgumentException("扩展类不可实例化: " + e.className);
                }
                Object instance = beanFactory.createBean(clazz);
                created.add(instance);
                String extensionName = e.name != null && !e.name.isBlank() ? e.name.trim() : clazz.getName();
                String id = pluginId + ":" + extensionName;
                if (descriptorsById.containsKey(id) || registry.getDescriptor(id) != null) {
                    throw new IllegalArgumentException("扩展 id 已存在或重复: " + id);
                }
                int order = e.order != null ? e.order : 0;
                descriptorsById.put(id, new ExtensionDescriptor(id,
                        e.name != null && !e.name.isBlank() ? e.name : clazz.getSimpleName(),
                        e.version != null ? e.version : "1.0.0",
                        e.description != null ? e.description : "",
                        order, clazz, instance));
            }
            List<ExtensionDescriptor> descriptors = List.copyOf(descriptorsById.values());
            for (ExtensionDescriptor d : descriptors) {
                registry.register(d);
                registered.add(d);
            }
            loaded.put(pluginId, new PluginHandle(pluginId, jar, cl, descriptors, sha256));
            publish(new PluginLifecycleEvent(pluginId, PluginLifecycleEvent.Phase.LOADED,
                    descriptors.size(), sha256, null));
            log.info("插件 {} 加载完成，注入扩展 {} 个", pluginId, descriptors.size());
        } catch (IOException | RuntimeException | ClassNotFoundException | LinkageError ex) {
            rollbackLoad(registered, created, cl, ex);
            publish(new PluginLifecycleEvent(pluginId, PluginLifecycleEvent.Phase.LOAD_FAILED,
                    registered.size(), sha256, reasonOf(ex)));
            throw new IOException("插件加载失败: " + jar, ex);
        }
    }

    /**
     * 卸载插件：撤销其全部扩展、销毁扩展 Bean 并关闭其类加载器。
     * 资源清理过程中的异常会聚合为 {@link IOException} 抛出，未找到插件时幂等返回。
     */
    public synchronized void unloadPlugin(String pluginId) throws IOException {
        PluginHandle handle = loaded.remove(pluginId);
        if (handle == null) {
            return;
        }
        IOException failure = null;
        for (ExtensionDescriptor descriptor : handle.descriptors()) {
            try {
                registry.unregister(descriptor.id());
            } catch (RuntimeException ex) {
                failure = collectCleanupFailure(failure, "撤销扩展失败: " + descriptor.id(), ex);
            }
        }
        for (ExtensionDescriptor descriptor : handle.descriptors()) {
            try {
                beanFactory.destroyBean(descriptor.instance());
            } catch (RuntimeException ex) {
                failure = collectCleanupFailure(failure, "销毁扩展 Bean 失败: " + descriptor.id(), ex);
            }
        }
        try {
            handle.classLoader().close();
        } catch (IOException ex) {
            failure = collectCleanupFailure(failure, "关闭插件类加载器失败: " + pluginId, ex);
        }
        publish(new PluginLifecycleEvent(pluginId, PluginLifecycleEvent.Phase.UNLOADED,
                handle.descriptors().size(), handle.sha256(), failure == null ? null : reasonOf(failure)));
        if (failure != null) {
            throw failure;
        }
        log.info("插件 {} 已卸载，撤销扩展 {} 个", pluginId, handle.descriptors().size());
    }

    /** 容器关闭时逐项卸载已加载插件，释放 URLClassLoader 与 Bean，避免热重启累积泄漏。 */
    @PreDestroy
    public synchronized void closeAll() {
        for (String pluginId : loadedPluginIds()) {
            try {
                unloadPlugin(pluginId);
            } catch (IOException | RuntimeException ex) {
                log.warn("容器关闭时卸载插件失败 pluginId={}", pluginId, ex);
            }
        }
    }

    /** 已加载插件 id（字典序，便于诊断输出稳定）。 */
    public List<String> loadedPluginIds() {
        return loaded.keySet().stream().sorted().toList();
    }

    public boolean isLoaded(String pluginId) {
        return pluginId != null && loaded.containsKey(pluginId);
    }

    /** 已加载插件 jar 的 SHA-256（小写十六进制）；未加载返回 null。 */
    public String loadedPluginSha256(String pluginId) {
        PluginHandle handle = pluginId == null ? null : loaded.get(pluginId);
        return handle == null ? null : handle.sha256();
    }

    private void rollbackLoad(List<ExtensionDescriptor> registered, List<Object> created,
                              URLClassLoader classLoader, Throwable failure) {
        for (int i = registered.size() - 1; i >= 0; i--) {
            try {
                registry.unregister(registered.get(i).id());
            } catch (RuntimeException ex) {
                failure.addSuppressed(ex);
            }
        }
        for (int i = created.size() - 1; i >= 0; i--) {
            try {
                beanFactory.destroyBean(created.get(i));
            } catch (RuntimeException ex) {
                failure.addSuppressed(ex);
            }
        }
        try {
            classLoader.close();
        } catch (IOException ex) {
            failure.addSuppressed(ex);
        }
    }

    private IOException collectCleanupFailure(IOException existing, String message, Exception cause) {
        IOException next = existing != null ? existing : new IOException(message, cause);
        if (existing != null) {
            existing.addSuppressed(cause);
        }
        log.warn("{}（已继续清理其余资源）", message, cause);
        return next;
    }

    private static String sha256Of(Path jar) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(jar)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, n);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IOException("SHA-256 算法不可用", ex);
        }
    }

    private static String reasonOf(Throwable ex) {
        String raw = ex.getClass().getSimpleName() + ": " + ex.getMessage();
        return raw.length() <= 500 ? raw : raw.substring(0, 500);
    }

    private void publish(DomainEvent event) {
        try {
            eventPublisher.publish(event);
        } catch (RuntimeException ex) {
            // 事件订阅故障不得影响插件生命周期一致性
            log.warn("插件生命周期事件发布失败", ex);
        }
    }

    private static EventPublisher noOpEventPublisher() {
        return new EventPublisher() {
            @Override
            public void publish(DomainEvent event) {
            }

            @Override
            public void publishAll(List<? extends DomainEvent> events) {
            }
        };
    }

    private record PluginHandle(String id, Path jar, URLClassLoader classLoader,
                                List<ExtensionDescriptor> descriptors, String sha256) {
        PluginHandle {
            descriptors = List.copyOf(descriptors);
        }
    }
}
