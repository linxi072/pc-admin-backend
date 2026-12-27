package com.acme.scaffold.plugin;

import com.acme.scaffold.common.plugin.DefaultExtensionRegistry;
import com.acme.scaffold.common.plugin.Extension;
import com.acme.scaffold.common.plugin.ExtensionDescriptor;
import com.acme.scaffold.common.plugin.ExtensionPoint;
import com.acme.scaffold.common.plugin.ExtensionRegistry;
import com.acme.scaffold.common.plugin.MenuContributor;
import com.acme.scaffold.common.plugin.MenuDefinition;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 扩展注册表回归：拒绝覆盖、确定性排序、进程内 @Extension Bean 自动收集。 */
class ExtensionRegistryTest {

    @Test
    void duplicateRegistrationIsRejectedAndUnregisterIsIdempotent() {
        DefaultExtensionRegistry registry = new DefaultExtensionRegistry();
        FakeExtension first = new FakeExtension();
        FakeExtension second = new FakeExtension();
        registry.register(descriptor("b", 1, first));
        registry.register(descriptor("a", 1, second));
        assertThrows(IllegalArgumentException.class, () -> registry.register(descriptor("a", 0, first)));
        assertThrows(IllegalArgumentException.class, () -> registry.register(null));

        // order 相同按 id 确定性排序；只接受接口类型的扩展点
        List<MenuContributor> extensions = registry.getExtensions(MenuContributor.class);
        assertEquals(2, extensions.size());
        assertTrue(registry.getExtensions(FakeExtension.class).isEmpty());
        assertTrue(registry.unregister("a"));
        assertFalse(registry.unregister("a"));
        assertFalse(registry.unregister(null));
        assertEquals(1, registry.getExtensions(MenuContributor.class).size());
    }

    @Test
    void refreshCollectsAnnotatedBeansAndSupportsUnregister() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean("annotatedExtension", AnnotatedExtension.class);
            context.refresh();
            DefaultExtensionRegistry registry = new DefaultExtensionRegistry();
            registry.setApplicationContext(context);
            registry.refresh();

            ExtensionDescriptor descriptor = registry.getDescriptor("annotatedExtension");
            assertNotNull(descriptor);
            assertEquals("annotated-menu", descriptor.name());
            assertEquals("3.0.0", descriptor.version());
            assertEquals(2, descriptor.order());
            assertEquals(1, registry.getExtensions(MenuContributor.class).size());
            assertTrue(registry.unregister("annotatedExtension"));
            assertTrue(registry.getExtensions(MenuContributor.class).isEmpty());
        }
    }

    @Test
    void descriptorValidatesAndSupportsOnlyInterfaces() {
        ExtensionDescriptor descriptor = descriptor("demo", 0, new FakeExtension());
        assertThrows(IllegalArgumentException.class, () -> descriptor("", 0, new FakeExtension()));
        assertTrue(descriptor.supports(MenuContributor.class));
        assertFalse(descriptor.supports(FakeExtension.class));
        assertTrue(descriptor.supports(ExtensionPoint.class));
    }

    private static ExtensionDescriptor descriptor(String id, int order, Object instance) {
        return new ExtensionDescriptor(id, id, "1.0.0", "", order, instance.getClass(), instance);
    }

    public static class FakeExtension implements MenuContributor {
        @Override
        public List<MenuDefinition> contributeMenus() {
            return List.of();
        }
    }

    @Extension(name = "annotated-menu", version = "3.0.0", description = "test", order = 2)
    public static class AnnotatedExtension implements MenuContributor {
        @Override
        public List<MenuDefinition> contributeMenus() {
            return List.of();
        }
    }
}
