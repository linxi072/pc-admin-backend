# 扩展开发指南（Extension Guide）

> 适用范围：`scaffold-extension`（插件运行时）与 `common.plugin`（扩展 SPI 契约）。
> 目标：在**不修改主工程源码**的前提下，通过进程内扩展点或外部插件 jar 增加菜单、路由、
> API 资源等贡献，并保证加载失败不污染运行时、卸载可回收。

## 1. 模块边界

| 位置 | 职责 | 依赖方向 |
|---|---|---|
| `scaffold-common` 的 `com.acme.scaffold.common.plugin` | SPI 契约：`ExtensionPoint`、`@Extension`、`ExtensionRegistry`、`DefaultExtensionRegistry`、`ExtensionContributionProvider` 及 `Menu/Route/ApiResource` 定义 | 零内部依赖 |
| `scaffold-extension` 的 `com.acme.scaffold.plugin` | 运行时：`PluginManager`、`ExtensionScanner`、`PluginAutoConfiguration` | 仅依赖 `common` |
| `scaffold-admin` | 聚合启动；扫描 `scaffold.plugin.dir` 下的外部 jar；默认关闭 | 依赖全部模块 |

业务模块只依赖 `common.plugin` 的契约；不要把业务依赖带进 `scaffold-extension`，也不要让扩展运行时反向依赖业务模块。

## 2. 已有扩展点

| 扩展点 | 贡献内容 | 收集入口 |
|---|---|---|
| `MenuContributor` | `List<MenuDefinition>` | `ExtensionContributionProvider.collectMenus()` |
| `RouteContributor` | `List<RouteDefinition>` | `ExtensionContributionProvider.collectRoutes()` |
| `ApiResourceContributor` | `List<ApiResourceDefinition>` | `ExtensionContributionProvider.collectApiResources()` |

> 说明：契约与收集器已经提供，但“收集后写入菜单表/下发给前端/同步到 API 资源表”的宿主消费逻辑
> 并未内置自动执行；接入外部贡献前，由对应业务模块显式消费收集结果并做权限、路由冲突校验。
> 收集器对单个扩展的异常做隔离并记录 WARN，不会拖垮宿主启动。

## 3. 方式一：进程内扩展（推荐，零外部分发成本）

在业务模块或独立的内部模块中实现扩展点，并使用 `@Extension`（它已元标注 `@Component`）：

```java
package example.demo;

import com.acme.scaffold.common.plugin.Extension;
import com.acme.scaffold.common.plugin.MenuContributor;
import com.acme.scaffold.common.plugin.MenuDefinition;
import java.util.List;

@Extension(name = "demo-menu", version = "1.0.0", order = 100)
public class DemoMenuContributor implements MenuContributor {
    @Override
    public List<MenuDefinition> contributeMenus() {
        return List.of(new MenuDefinition(
                "demo:order", "0", "演示订单", "/demo/order",
                "List", "demo:order:read", 100));
    }
}
```

启动时 `DefaultExtensionRegistry.afterSingletonsInstantiated()` 自动收集 `@Extension` Bean；
扩展 id 为 Spring Bean 名称，`order` 越小越靠前，同序按 id 稳定排序。
业务代码通过 `ExtensionRegistry#getExtensions(MenuContributor.class)` 或
`ExtensionContributionProvider` 读取。

## 4. 方式二：外部插件 jar

### 4.1 打包契约

1. 编译期依赖 `scaffold-common`（推荐 `provided` / `compileOnly`），**不要**把
   `scaffold-common`、Spring 或宿主业务 jar 打进插件包；扩展类由父类加载器共享宿主契约。
2. 实现至少一个 `ExtensionPoint` 子接口（如 `MenuContributor`），提供可访问的无参构造器，
   Spring 容器可注入的依赖由宿主 `AutowireCapableBeanFactory` 创建 Bean 时完成装配。
3. 在 jar 根放入 `META-INF/scaffold-extensions/extensions.json`：

```json
{
  "id": "demo-plugin",
  "name": "Demo 插件",
  "version": "1.0.0",
  "extensions": [
    {
      "name": "demo-menu",
      "version": "1.0.0",
      "order": 100,
      "description": "演示菜单贡献",
      "className": "example.demo.DemoMenuContributor"
    }
  ]
}
```

4. 可选字段可省略：`version` 默认 `1.0.0`，`order` 默认 `0`。`className` 为必填的有效类名；
   扩展类必须实现 `ExtensionPoint` 且不能是接口或抽象类。

### 4.2 启用配置

```yaml
scaffold:
  plugin:
    enabled: true          # 默认 false，普通部署完全不加载外部插件
    dir: plugins           # 默认相对工作目录的 plugins；只扫描 *.jar 并按文件名排序
```

启动后 `PluginAutoConfiguration.PluginLoaderRunner` 扫描目录并逐个加载。
单个插件加载失败只记录错误日志并跳过，不影响宿主启动；如需“启动失败即阻断”，请把校验放到部署流水线或健康检查中。

### 4.3 生命周期与一致性保证

- **加载**：每个插件独立 `URLClassLoader`（父加载器为当前线程上下文类加载器）；
  先完成清单校验、类型校验和全部扩展 Bean 创建，再逐个注册到 `ExtensionRegistry`。
- **重复拒绝**：插件 `id` 已加载、扩展 `id` 全局冲突、同名扩展重复，都直接拒绝，绝不静默覆盖。
  扩展 id 规则：`<pluginId>:<entry.name，或 className>`。
- **失败回滚**：任一扩展注册失败，撤销本次已注册扩展、销毁本次创建的 Bean、关闭类加载器后抛
  `IOException`；不会留下半加载状态，修复清单后可用同一插件 id 重新加载。
- **卸载**：`PluginManager.unloadPlugin(pluginId)` 先从注册表撤销，再销毁 Bean（触发 Spring 销毁回调），
  最后关闭类加载器；对未加载的 id 幂等返回；卸载后可重新加载同一插件。
- **空清单**：允许加载但不注册任何扩展；无扩展点的空插件没有业务效果。
- **线程安全**：`loadPlugin` / `unloadPlugin` 在管理器实例内同步；运行期新增/撤销与查询使用并发安全的注册表。
- **完整性与审计**：每次加载均计算 jar 的 SHA-256（`loadedPluginSha256(pluginId)` 可查）；
  调用 `loadPlugin(jar, expectedSha256)` 可在创建类加载器前按期望摘要校验（大小写不敏感、常量时间比较）。
  加载成功、加载失败与卸载会发布 `PluginLifecycleEvent`（经容器中的 `EventPublisher`，缺省 no-op），
  供审计/告警订阅方接入。

### 4.4 诊断与测试

- `PluginManager.loadedPluginIds()` 返回按字典序排序的已加载插件 id；`isLoaded(id)` 可判断状态。
- 单元测试覆盖清单扫描、类型拒绝、重复 id、原子回滚与卸载重载，命令：

```bash
mvn -f java-admin-framework/pom.xml -pl scaffold-extension -am test
```

## 5. 新增扩展点或新模块

新增一个扩展点契约时：
1. 在 `common.plugin`（跨模块通用）或对应业务模块契约包中定义接口，继承 `ExtensionPoint`；
   返回的数据定义放在契约包，不含持久化实现。
2. 在 `ExtensionContributionProvider` 增加收集方法，或在消费处调用
   `registry.getExtensions(YourExtensionPoint.class)`；消费逻辑必须做冲突校验与异常隔离。
3. 为 `@Extension` 实现和贡献收集器补单测；如需写入业务表，经 Port/事件访问，不直接引用其他模块实体。
4. 更新本文件与 `docs/MODULES.md`，并运行 `python3 java-admin-framework/scripts/check-all.py`。

新增 Maven 模块的完整步骤见 [MODULES.md](MODULES.md#新增模块步骤)；必须在
`scripts/gate_lib.py` 同步登记模块白名单与依赖 DAG，否则 D1/H5 门禁会阻断。

## 6. 可信边界（重要）

外部插件是**受信任代码**，不是安全沙箱：

- 插件与宿主共享 JVM、线程上下文与大部分类路径，可以调用宿主可访问的 API；
  只加载来自受信来源、经签名/哈希校验与评审的 jar。
- 不要把插件目录开放为网络上传目录，不要允许普通租户用户上传 jar；
  文件系统权限与部署流水线应限制为运维/管理员可写。
- 插件失败隔离仅保证注册表/类加载器/Bean 的一致性，不保证恶意代码隔离、CPU/内存配额或远程热更新。
- 多实例部署时每个节点各自加载其本地插件目录；需要灰度或一致启用时，应由部署配置或配置中心统一控制。

## 7. 当前边界与后续增强

- 已有扩展贡献的自动落库/下发与插件级 HTTP 管理端点尚未内置；摘要校验以
  `loadPlugin(jar, expectedSha256)` 编程式入口提供，非对称签名校验待后续立项；
  卸载后的路由/菜单清理需由宿主订阅 `PluginLifecycleEvent` 实现。
- 目前生命周期状态在单 JVM 内存中，重启后由配置和本地插件目录重建；不提供跨节点热加载同步。
- 设计演进记录见 [ARCHITECTURE.md](ARCHITECTURE.md)，优先事项见 [CODE-REVIEW-2026-12.md](CODE-REVIEW-2026-12.md)。
