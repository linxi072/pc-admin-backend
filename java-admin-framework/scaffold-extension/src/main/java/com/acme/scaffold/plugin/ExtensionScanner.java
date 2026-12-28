package com.acme.scaffold.plugin;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 扫描外部 jar 的插件清单 {@code META-INF/scaffold-extensions/extensions.json}，
 * 产出轻量 {@link PluginManifest}（仅含元数据，不含实例）。
 */
public final class ExtensionScanner {

    public static final String MANIFEST_RESOURCE = "META-INF/scaffold-extensions/extensions.json";

    /** 清单体积上限（1 MiB），防止恶意/异常大清单造成解析阶段内存膨胀。 */
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;

    /** 单插件声明扩展条目上限，防止清单驱动的无界 Bean 创建与注册。 */
    private static final int MAX_EXTENSIONS = 200;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ExtensionScanner() {
    }

    public static PluginManifest scan(ClassLoader classLoader) throws IOException {
        byte[] content;
        try (InputStream in = classLoader.getResourceAsStream(MANIFEST_RESOURCE)) {
            if (in == null) {
                throw new IllegalArgumentException("插件 jar 缺失清单资源: " + MANIFEST_RESOURCE);
            }
            content = in.readNBytes(MAX_MANIFEST_BYTES + 1);
        }
        if (content.length > MAX_MANIFEST_BYTES) {
            throw new IOException("插件清单超过大小上限: " + MAX_MANIFEST_BYTES + " bytes");
        }
        PluginManifest manifest = MAPPER.readValue(content, PluginManifest.class);
        if (manifest == null) {
            throw new IllegalArgumentException("插件清单为空: " + MANIFEST_RESOURCE);
        }
        if (manifest.extensions != null && manifest.extensions.size() > MAX_EXTENSIONS) {
            throw new IOException("插件扩展条目超过上限: " + MAX_EXTENSIONS);
        }
        return manifest;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PluginManifest {
        public String id;
        public String name;
        public String version;
        public String contributor;
        public List<ExtensionEntry> extensions = new ArrayList<>();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ExtensionEntry {
        public String name;
        public String version;
        public String description;
        public Integer order;
        public String className;
    }
}
