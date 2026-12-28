package com.acme.scaffold.plugin;

import com.acme.scaffold.common.event.DomainEvent;
import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.plugin.ExtensionDescriptor;
import com.acme.scaffold.common.plugin.ExtensionPoint;
import com.acme.scaffold.common.plugin.ExtensionRegistry;
import com.acme.scaffold.common.plugin.MenuContributor;
import com.acme.scaffold.common.plugin.MenuDefinition;
import com.acme.scaffold.plugin.event.PluginLifecycleEvent;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.support.GenericApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 插件运行时生命周期回归：加载、重复拒绝、失败回滚、卸载后可重新加载。 */
class PluginManagerTest {

    @TempDir
    Path tempDir;

    private GenericApplicationContext context;
    private ExtensionRegistry registry;
    private PluginManager manager;
    private final List<DomainEvent> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        context = new GenericApplicationContext();
        context.registerBean(EventPublisher.class, () -> new EventPublisher() {
            @Override
            public void publish(DomainEvent event) {
                events.add(event);
            }

            @Override
            public void publishAll(List<? extends DomainEvent> batch) {
                events.addAll(batch);
            }
        });
        context.refresh();
        registry = new com.acme.scaffold.common.plugin.DefaultExtensionRegistry();
        manager = new PluginManager(context, registry);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void loadRegistersExtensionAndUnloadRemovesIt() throws IOException {
        Path jar = writeJar("demo.jar", manifest("demo", entry("demo-menu", "2.0.0", 5)));

        manager.loadPlugin(jar);
        assertEquals(List.of("demo"), manager.loadedPluginIds());
        ExtensionDescriptor descriptor = registry.getDescriptor("demo:demo-menu");
        assertNotNull(descriptor);
        assertEquals("2.0.0", descriptor.version());
        assertEquals(5, descriptor.order());
        assertEquals(1, registry.getExtensions(MenuContributor.class).size());

        assertThrows(IOException.class, () -> manager.loadPlugin(jar), "重复加载插件必须拒绝");
        assertEquals(1, registry.getExtensions(MenuContributor.class).size());

        manager.unloadPlugin("demo");
        assertFalse(manager.isLoaded("demo"));
        assertTrue(manager.loadedPluginIds().isEmpty());
        assertNull(registry.getDescriptor("demo:demo-menu"));
        assertTrue(registry.getExtensions(MenuContributor.class).isEmpty());
        // 未加载/重复卸载幂等
        manager.unloadPlugin("demo");

        manager.loadPlugin(jar);
        assertEquals(1, registry.getExtensions(MenuContributor.class).size());
        manager.unloadPlugin("demo");
        assertTrue(registry.getExtensions(MenuContributor.class).isEmpty());
    }

    @Test
    void failedLoadRollsBackRegisteredExtensionsAndAllowsRetry() throws IOException {
        String duplicateId = "{\"id\":\"rollback\",\"extensions\":["
                + entry("same", "1.0.0", 0) + "," + entry("same", "1.0.0", 0) + "]}";
        Path jar = writeJar("rollback.jar", duplicateId);
        assertThrows(IOException.class, () -> manager.loadPlugin(jar));
        assertTrue(manager.loadedPluginIds().isEmpty());
        assertTrue(registry.all().isEmpty());

        // 修正清单后同一插件 id 可重新加载，说明失败加载未留下占位或扩展
        Files.delete(jar);
        writeJar("rollback.jar", manifest("rollback", entry("fixed", "1.0.0", 0)));
        manager.loadPlugin(jar);
        assertNotNull(registry.getDescriptor("rollback:fixed"));
        manager.unloadPlugin("rollback");
        assertTrue(registry.all().isEmpty());
    }

    @Test
    void invalidManifestOrClassIsRejectedWithoutLeakingExtensions() throws IOException {
        Path wrongType = writeJar("wrong.jar", manifest("wrong",
                "{\"name\":\"not-extension\",\"className\":\"java.lang.String\"}"));
        assertThrows(IOException.class, () -> manager.loadPlugin(wrongType));
        assertTrue(registry.all().isEmpty());
        assertTrue(manager.loadedPluginIds().isEmpty());

        Path noManifest = tempDir.resolve("empty.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(noManifest))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertThrows(IOException.class, () -> manager.loadPlugin(noManifest));
        assertThrows(IllegalArgumentException.class, () -> manager.loadPlugin(tempDir.resolve("missing.jar")));

        Path malformed = writeJar("malformed.jar", "{not-json");
        assertThrows(IOException.class, () -> manager.loadPlugin(malformed));
        assertTrue(registry.all().isEmpty());
        assertTrue(manager.loadedPluginIds().isEmpty());
    }

    @Test
    void sha256MismatchRejectsLoadAndPublishesLifecycleEvents() throws Exception {
        Path jar = writeJar("verified.jar", manifest("verified", entry("demo-menu", "1.0.0", 0)));
        assertThrows(IOException.class, () -> manager.loadPlugin(jar, "0000"));
        assertTrue(manager.loadedPluginIds().isEmpty());
        assertTrue(registry.all().isEmpty());

        String digest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        // 摘要校验忽略大小写
        manager.loadPlugin(jar, digest.toUpperCase(Locale.ROOT));
        assertEquals(digest, manager.loadedPluginSha256("verified"));
        manager.unloadPlugin("verified");
        assertNull(manager.loadedPluginSha256("verified"));

        assertEquals(List.of(PluginLifecycleEvent.Phase.LOAD_FAILED,
                        PluginLifecycleEvent.Phase.LOADED,
                        PluginLifecycleEvent.Phase.UNLOADED),
                events.stream().map(e -> ((PluginLifecycleEvent) e).getPhase()).toList());
    }

    @Test
    void existingExtensionIdIsNotOverwritten() throws IOException {
        ExtensionDescriptor existing = new ExtensionDescriptor("demo:demo-menu", "demo-menu",
                "9.9.9", "", 0, FakeExtension.class, new FakeExtension());
        registry.register(existing);
        Path jar = writeJar("demo.jar", manifest("demo", entry("demo-menu", "1.0.0", 0)));

        assertThrows(IOException.class, () -> manager.loadPlugin(jar));
        assertEquals("9.9.9", registry.getDescriptor("demo:demo-menu").version());
        assertTrue(manager.loadedPluginIds().isEmpty());
    }

    @Test
    void oversizedManifestOrTooManyExtensionsAreRejected() throws IOException {
        String huge = "{\"id\":\"big\",\"description\":\"" + "x".repeat(1024 * 1024 + 1)
                + "\",\"extensions\":[]}";
        Path bigJar = writeJar("big.jar", huge);
        assertThrows(IOException.class, () -> manager.loadPlugin(bigJar));
        assertTrue(manager.loadedPluginIds().isEmpty());
        assertTrue(registry.all().isEmpty());

        String[] entries = new String[201];
        for (int i = 0; i < entries.length; i++) {
            entries[i] = entry("ext-" + i, "1.0.0", i);
        }
        Path manyJar = writeJar("many.jar", manifest("many", entries));
        assertThrows(IOException.class, () -> manager.loadPlugin(manyJar));
        assertTrue(manager.loadedPluginIds().isEmpty());
        assertTrue(registry.all().isEmpty());
    }

    public static class FakeExtension implements MenuContributor, ExtensionPoint {
        @Override
        public List<MenuDefinition> contributeMenus() {
            return List.of();
        }
    }

    private static String entry(String name, String version, int order) {
        return "{\"name\":\"" + name + "\",\"version\":\"" + version + "\",\"order\":" + order
                + ",\"className\":\"" + FakeExtension.class.getName() + "\"}";
    }

    private static String manifest(String id, String... entries) {
        return "{\"id\":\"" + id + "\",\"extensions\":[" + String.join(",", entries) + "]}";
    }

    private Path writeJar(String name, String manifestJson) throws IOException {
        Path jar = tempDir.resolve(name);
        try (OutputStream out = Files.newOutputStream(jar);
             ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(ExtensionScanner.MANIFEST_RESOURCE));
            zip.write(manifestJson.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return jar;
    }
}
