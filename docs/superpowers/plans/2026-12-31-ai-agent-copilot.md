# DataSphere 全局 AI Agent 助手实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 为 DataSphere 数据治理平台构建基于 Spring AI Alibaba `1.1.x` 的全局 AI Agent 小机器人（形态 D：右下角悬浮入口 + 顶栏/`Ctrl+K` + 宽抽屉/左右分屏切换），支持用户级严格隔离会话、Excel 智能整理批量导入字典、BI 仪表板/大屏草稿与图表操作、分级确认挂起续跑（HITL），并通过 Spring Bean SPI 注册中心让未来新增模块零改造接入。

**架构：** 后端新增独立包 `com.example.governance.agent`（与 `askdata`、`bi`、`assets`、`organization` 平级），由 Spring AI Alibaba `ReactAgent` + `HumanInTheLoopHook` + `MysqlCheckpointSaver` 驱动多步推理循环，`DynamicChatModelFactory` 运行时复用 `askdata_models` 表配置，`AgentToolRegistry` + `AgentDomainRouter` 实现 SPI 插件自动注册与 RBAC 两级路由；所有会话、消息、运行态、待确认动作、上传附件强绑定 `user_id` 存储在 MySQL 5 张新表（`V58`）。前端新增 `frontend/src/agent/` 组件群并挂载到 `App.vue` 根外壳，通过 `agent-bridge.js` 与各业务页面双向感知和无刷新联动。

**技术栈：** Java 17+, Spring Boot 3.5.8, Spring AI Alibaba `1.1.2.3`（`spring-ai-alibaba-agent-framework`, `spring-ai-alibaba-graph-core`, `spring-ai-starter-model-openai`）, Apache POI 5.4.1, MySQL 8.0 / H2 (测试), Flyway `V58`, Vue 3.5, Element Plus 2.14, Vite 7, Node `--test`。

**参考规格：** [2026-12-31-ai-agent-copilot-design.md](../specs/2026-12-31-ai-agent-copilot-design.md)

---

## 文件结构总览

### 后端新增与修改
- 修改：`backend/pom.xml`（引入 Spring AI Alibaba `1.1.2.3` BOM 及核心依赖）
- 创建：`backend/src/main/resources/db/mysql/V58__agent_copilot.sql`（5 张表 + `agent.copilot.use` 权限与管理员授权）
- 创建：`backend/src/main/resources/db/migration/V58__agent_copilot.sql`（H2 测试兼容迁移）
- 修改：`backend/src/main/java/com/example/governance/security/PermissionCatalog.java`（注册 `/api/agent/**` → `agent.copilot.use`）
- 创建：`backend/src/main/java/com/example/governance/agent/spi/RiskLevel.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/AgentRunContext.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/ToolPreview.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/ToolResult.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/PlatformAgentTool.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/AgentToolRegistry.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/AgentDomainRouter.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/ToolCallbackAdapter.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentSessionModels.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentSessionStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentMessageStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentRunStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentPendingActionStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentAttachmentStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/ContextWindowCompactor.java`
- 创建：`backend/src/main/java/com/example/governance/agent/file/ExcelInspectionService.java`
- 创建：`backend/src/main/java/com/example/governance/agent/file/AgentAttachmentController.java`
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/DynamicChatModelFactory.java`
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/MysqlCheckpointSaver.java`
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/AgentExecutionEngine.java`
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/AgentEventSink.java`
- 创建：`backend/src/main/java/com/example/governance/agent/AgentSessionController.java`
- 创建：`backend/src/main/java/com/example/governance/agent/AgentConfiguration.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/core/UiNavigationTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/file/ExcelTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/DatasourceTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/DictionaryTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/DataObjectTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/MasterDataTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/bi/BiDatasetTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/bi/BiDashboardTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/bi/BiScreenTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/system/SystemTools.java`

### 后端测试
- 创建：`backend/src/test/java/com/example/governance/agent/AgentToolRegistryTest.java`
- 创建：`backend/src/test/java/com/example/governance/agent/AgentIsolationAndPendingTest.java`
- 创建：`backend/src/test/java/com/example/governance/agent/ExcelInspectionServiceTest.java`
- 创建：`backend/src/test/java/com/example/governance/agent/AgentExecutionEngineTest.java`
- 创建：`backend/src/test/java/com/example/governance/agent/AgentSessionControllerTest.java`
- 创建：`backend/src/test/java/com/example/governance/agent/DictionaryToolsTest.java`
- 创建：`backend/src/test/java/com/example/governance/agent/BiScreenToolsTest.java`

### 前端新增与修改
- 创建：`frontend/src/agent/agent-api.js`
- 创建：`frontend/src/agent/agent-bridge.js`
- 创建：`frontend/src/agent/AgentSessionSidebar.vue`
- 创建：`frontend/src/agent/AgentChatPanel.vue`
- 创建：`frontend/src/agent/AgentCopilotHost.vue`
- 修改：`frontend/src/App.vue`（挂载 `AgentCopilotHost.vue`，增加顶栏 `✦ AI 助手` 按钮及分屏宽度收缩类）
- 修改：`frontend/src/DataDictionary.vue`（接入 `agent-bridge.js` 上下文上报与 `refresh: 'dictionary'` 监听）
- 修改：`frontend/src/bi/BiScreens.vue`（接入 `agent-bridge.js` 上下文上报与 `refresh: 'bi-screen'` 监听）
- 创建：`frontend/tests/agent-copilot.test.js`

---

### 任务 1：Maven 依赖与 Flyway `V58` 数据库迁移

**文件：**
- 修改：`backend/pom.xml`
- 创建：`backend/src/main/resources/db/mysql/V58__agent_copilot.sql`
- 创建：`backend/src/main/resources/db/migration/V58__agent_copilot.sql`

- [ ] **步骤 1：在 `backend/pom.xml` 引入 Spring AI Alibaba `1.1.2.3` BOM 与依赖**

在 `<properties>` 后添加 `<dependencyManagement>`，并在 `<dependencies>` 中添加 `spring-ai-alibaba-agent-framework`、`spring-ai-alibaba-graph-core`、`spring-ai-starter-model-openai`：

```xml
  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>com.alibaba.cloud.ai</groupId>
        <artifactId>spring-ai-alibaba-bom</artifactId>
        <version>1.1.2.3</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>
```

在 `<dependencies>` 中追加：

```xml
    <dependency>
      <groupId>com.alibaba.cloud.ai</groupId>
      <artifactId>spring-ai-alibaba-graph-core</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.ai</groupId>
      <artifactId>spring-ai-starter-model-openai</artifactId>
    </dependency>
```

> 说明：若本地 Maven 仓库拉取 `spring-ai-alibaba-bom:1.1.2.3` 存在 artifact 名差异，先执行 `mvn -f backend/pom.xml dependency:resolve` 核对并锁定到 Maven Central 可解析的最新 `1.1.x` 版本（Spring Boot `3.5.8` 兼容基线）。

- [ ] **步骤 2：创建 MySQL 版迁移 `backend/src/main/resources/db/mysql/V58__agent_copilot.sql`**

```sql
CREATE TABLE agent_sessions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    title VARCHAR(120) NOT NULL DEFAULT '新对话',
    pinned TINYINT(1) NOT NULL DEFAULT 0,
    model_id BIGINT NULL,
    context_json LONGTEXT NULL,
    summary_text LONGTEXT NULL,
    last_message_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_sessions_user FOREIGN KEY (user_id) REFERENCES users(id)
);
CREATE INDEX idx_agent_sessions_user_time ON agent_sessions(user_id, pinned, last_message_at);

CREATE TABLE agent_runs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    checkpoint_json LONGTEXT NULL,
    step_count INT NOT NULL DEFAULT 0,
    error_message VARCHAR(1000) NULL,
    started_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMP NULL,
    CONSTRAINT fk_agent_runs_session FOREIGN KEY (session_id) REFERENCES agent_sessions(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_runs_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT chk_agent_runs_status CHECK (status IN ('RUNNING','WAITING_CONFIRM','COMPLETED','CANCELLED','FAILED'))
);
CREATE INDEX idx_agent_runs_session_status ON agent_runs(session_id, status);

CREATE TABLE agent_messages (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    run_id BIGINT NULL,
    role VARCHAR(20) NOT NULL,
    content LONGTEXT NULL,
    tool_calls_json LONGTEXT NULL,
    attachments_json LONGTEXT NULL,
    cards_json LONGTEXT NULL,
    token_usage_json LONGTEXT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_messages_session FOREIGN KEY (session_id) REFERENCES agent_sessions(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_messages_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT chk_agent_messages_role CHECK (role IN ('USER','ASSISTANT','TOOL'))
);
CREATE INDEX idx_agent_messages_session ON agent_messages(session_id, id);

CREATE TABLE agent_pending_actions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    tool_name VARCHAR(120) NOT NULL,
    risk_level VARCHAR(20) NOT NULL DEFAULT 'HIGH_RISK',
    args_json LONGTEXT NOT NULL,
    preview_json LONGTEXT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    idempotency_key VARCHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMP NOT NULL,
    decided_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_pending_run FOREIGN KEY (run_id) REFERENCES agent_runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_pending_session FOREIGN KEY (session_id) REFERENCES agent_sessions(id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_pending_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT chk_agent_pending_status CHECK (status IN ('PENDING','APPROVED','REJECTED','EXPIRED','EXECUTED'))
);
CREATE INDEX idx_agent_pending_user_status ON agent_pending_actions(user_id, status, expires_at);

CREATE TABLE agent_attachments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NULL,
    user_id BIGINT NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(120) NOT NULL,
    file_size BIGINT NOT NULL,
    storage_path VARCHAR(512) NOT NULL,
    parsed_meta_json LONGTEXT NULL,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_attach_user FOREIGN KEY (user_id) REFERENCES users(id)
);
CREATE INDEX idx_agent_attach_user_expire ON agent_attachments(user_id, expires_at);

INSERT IGNORE INTO permission_catalog (permission, module_name, label, description, sort_order)
VALUES ('agent.copilot.use', 'AI 助手', '使用 AI 助手', '打开全局 AI 助手并进行对话、上传文件与调用本人有权限的工具', 900);

INSERT IGNORE INTO role_permissions (role_id, permission)
SELECT id, 'agent.copilot.use' FROM roles WHERE code = 'ADMIN' OR name = '管理员';
```

- [ ] **步骤 3：创建 H2 兼容版迁移 `backend/src/main/resources/db/migration/V58__agent_copilot.sql`**

先核对 `backend/src/main/resources/db/migration/V54__askdata_module.sql` 中 `permission_catalog` 与 `roles` 的列名，再写入相同 5 张表（将 `LONGTEXT` 改为 `CLOB`，`TINYINT(1)` 改为 `BOOLEAN`，`INSERT IGNORE` 改为 H2 兼容的 `MERGE INTO` / `INSERT ... WHERE NOT EXISTS`）。

- [ ] **步骤 4：运行依赖解析与编译验证**

运行：`mvn -f backend/pom.xml -DskipTests compile`
预期：BUILD SUCCESS，无依赖冲突。

- [ ] **步骤 5：Commit**

```bash
git add backend/pom.xml backend/src/main/resources/db/mysql/V58__agent_copilot.sql backend/src/main/resources/db/migration/V58__agent_copilot.sql
git commit -m "feat(agent): 引入 Spring AI Alibaba 依赖与 V58 隔离表迁移"
```

---

### 任务 2：可扩展 Tool SPI 契约、注册中心与两级域路由

**文件：**
- 创建：`backend/src/main/java/com/example/governance/agent/spi/RiskLevel.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/AgentRunContext.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/ToolPreview.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/ToolResult.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/PlatformAgentTool.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/AgentToolRegistry.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/AgentDomainRouter.java`
- 创建：`backend/src/main/java/com/example/governance/agent/spi/ToolCallbackAdapter.java`
- 测试：`backend/src/test/java/com/example/governance/agent/AgentToolRegistryTest.java`

- [ ] **步骤 1：编写失败测试 `AgentToolRegistryTest.java`**

```java
package com.example.governance.agent;

import com.example.governance.agent.spi.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class AgentToolRegistryTest {

    static PlatformAgentTool stubTool(String name, String domain, String desc, Set<String> perms, RiskLevel risk) {
        return new PlatformAgentTool() {
            @Override public String name() { return name; }
            @Override public String domain() { return domain; }
            @Override public String description() { return desc; }
            @Override public String inputSchemaJson() { return "{\"type\":\"object\",\"properties\":{}}"; }
            @Override public Set<String> requiredPermissions() { return perms; }
            @Override public RiskLevel riskLevel() { return risk; }
            @Override public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                return ToolResult.ok("done", Map.of("tool", name));
            }
        };
    }

    @Test
    void filtersToolsStrictlyByUserPermissions() {
        var registry = new AgentToolRegistry(List.of(
                stubTool("dict.search", "assets", "查询字典", Set.of("datasource.dictionary.read"), RiskLevel.READ),
                stubTool("dict.delete", "assets", "删除字典", Set.of("datasource.dictionary.delete"), RiskLevel.HIGH_RISK)
        ));
        var readOnly = registry.availableFor(Set.of("datasource.dictionary.read"));
        assertEquals(List.of("dict.search"), readOnly.stream().map(PlatformAgentTool::name).toList());
    }

    @Test
    void rejectsDuplicateToolNames() {
        assertThrows(IllegalStateException.class, () -> new AgentToolRegistry(List.of(
                stubTool("dup.tool", "assets", "a", Set.of(), RiskLevel.READ),
                stubTool("dup.tool", "bi", "b", Set.of(), RiskLevel.READ)
        )));
    }

    @Test
    void domainRouterAlwaysIncludesCoreAndFileAndMatchesIntent() {
        var registry = new AgentToolRegistry(List.of(
                stubTool("ui.navigate", "core", "跳转页面", Set.of(), RiskLevel.READ),
                stubTool("file.inspect_excel", "file", "解析 Excel", Set.of(), RiskLevel.READ),
                stubTool("dict.batch_import", "assets", "导入数据字典", Set.of(), RiskLevel.HIGH_RISK),
                stubTool("bi.screen.upsert_widget", "bi", "大屏加图表", Set.of(), RiskLevel.WRITE)
        ));
        var router = new AgentDomainRouter(registry);
        var routed = router.route("帮我整理 Excel 并导入字典", Set.of(), null);
        var names = routed.stream().map(PlatformAgentTool::name).toList();
        assertTrue(names.contains("ui.navigate"));
        assertTrue(names.contains("file.inspect_excel"));
        assertTrue(names.contains("dict.batch_import"));
        assertFalse(names.contains("bi.screen.upsert_widget"));
    }
}
```

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -f backend/pom.xml test -Dtest=AgentToolRegistryTest`
预期：FAIL，类不存在。

- [ ] **步骤 3：实现 SPI 模型、`AgentToolRegistry`、`AgentDomainRouter`、`ToolCallbackAdapter`**

`RiskLevel.java`:
```java
package com.example.governance.agent.spi;

public enum RiskLevel {
    READ,
    WRITE,
    HIGH_RISK
}
```

`AgentRunContext.java`:
```java
package com.example.governance.agent.spi;

import java.util.Map;
import java.util.Set;

public record AgentRunContext(
        long runId,
        long sessionId,
        long userId,
        String username,
        Set<String> permissions,
        Map<String, Object> pageContext
) {
    public boolean hasAllPermissions(Set<String> required) {
        return required == null || required.isEmpty() || permissions.containsAll(required);
    }
}
```

`ToolPreview.java`:
```java
package com.example.governance.agent.spi;

import java.util.List;
import java.util.Map;

public record ToolPreview(
        String title,
        String summary,
        List<String> columns,
        List<Map<String, Object>> rows,
        List<String> warnings
) {}
```

`ToolResult.java`:
```java
package com.example.governance.agent.spi;

import java.util.List;
import java.util.Map;

public record ToolResult(
        boolean ok,
        String summary,
        Object data,
        List<Map<String, Object>> uiActions
) {
    public static ToolResult ok(String summary, Object data) {
        return new ToolResult(true, summary, data, List.of());
    }
    public static ToolResult okWithUi(String summary, Object data, List<Map<String, Object>> uiActions) {
        return new ToolResult(true, summary, data, uiActions == null ? List.of() : uiActions);
    }
    public static ToolResult fail(String summary) {
        return new ToolResult(false, summary, Map.of(), List.of());
    }
}
```

`PlatformAgentTool.java`:
```java
package com.example.governance.agent.spi;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;

public interface PlatformAgentTool {
    String name();
    String domain();
    String description();
    String inputSchemaJson();
    Set<String> requiredPermissions();
    RiskLevel riskLevel();

    default ToolPreview preview(JsonNode args, AgentRunContext ctx) {
        return new ToolPreview(name(), description(), List.of(), List.of(), List.of());
    }

    ToolResult execute(JsonNode args, AgentRunContext ctx);
}
```

`AgentToolRegistry.java`:
```java
package com.example.governance.agent.spi;

import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class AgentToolRegistry {
    private final Map<String, PlatformAgentTool> byName;

    public AgentToolRegistry(List<PlatformAgentTool> tools) {
        Map<String, PlatformAgentTool> map = new LinkedHashMap<>();
        for (PlatformAgentTool tool : tools) {
            if (tool.name() == null || tool.name().isBlank()) {
                throw new IllegalStateException("AgentTool name must not be blank");
            }
            if (map.putIfAbsent(tool.name(), tool) != null) {
                throw new IllegalStateException("Duplicate AgentTool name: " + tool.name());
            }
        }
        this.byName = Collections.unmodifiableMap(map);
    }

    public Collection<PlatformAgentTool> all() { return byName.values(); }
    public Optional<PlatformAgentTool> find(String name) { return Optional.ofNullable(byName.get(name)); }

    public List<PlatformAgentTool> availableFor(Set<String> permissions) {
        return byName.values().stream()
                .filter(t -> permissions.containsAll(t.requiredPermissions()))
                .toList();
    }
}
```

`AgentDomainRouter.java`:
```java
package com.example.governance.agent.spi;

import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class AgentDomainRouter {
    private static final Set<String> ALWAYS_DOMAINS = Set.of("core", "file");
    private static final Map<String, List<String>> DOMAIN_KEYWORDS = Map.of(
            "assets", List.of("字典", "数据源", "驱动", "对象", "物理表", "主数据", "excel", "csv", "导入"),
            "bi", List.of("大屏", "仪表板", "看板", "图表", "数据集", "主题", "柱状图", "折线图", "饼图", "发布"),
            "system", List.of("用户", "角色", "部门", "权限", "菜单", "审计", "日志", "账号")
    );

    private final AgentToolRegistry registry;

    public AgentDomainRouter(AgentToolRegistry registry) { this.registry = registry; }

    public List<PlatformAgentTool> route(String userMessage, Set<String> permissions, String activePage) {
        String lower = (userMessage == null ? "" : userMessage).toLowerCase(Locale.ROOT);
        Set<String> selected = new LinkedHashSet<>(ALWAYS_DOMAINS);
        for (var entry : DOMAIN_KEYWORDS.entrySet()) {
            if (entry.getValue().stream().anyMatch(lower::contains)) {
                selected.add(entry.getKey());
            }
        }
        if (selected.size() == ALWAYS_DOMAINS.size() && activePage != null) {
            if (activePage.startsWith("bi")) selected.add("bi");
            else if (activePage.contains("dict") || activePage.contains("source") || activePage.contains("object") || activePage.contains("master")) selected.add("assets");
            else if (activePage.contains("system") || activePage.contains("org")) selected.add("system");
        }
        // Fallback: if no domain matched, expose all permitted domains so the agent stays general-purpose
        boolean unrestricted = selected.size() == ALWAYS_DOMAINS.size();
        return registry.availableFor(permissions).stream()
                .filter(t -> unrestricted || selected.contains(t.domain()))
                .toList();
    }
}
```

`ToolCallbackAdapter.java`: 封装将 `PlatformAgentTool` 转为 Spring AI `ToolCallback`（使用 `ToolDefinition.builder().name(...).description(...).inputSchema(...).build()`，在 `call(String toolInput)` 中反序列化 JSON、二次校验 `ctx.hasAllPermissions(tool.requiredPermissions())`、并调用 `tool.execute(args, ctx)`）。

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -f backend/pom.xml test -Dtest=AgentToolRegistryTest`
预期：Tests run: 3, Failures: 0, Errors: 0.

- [ ] **步骤 5：Commit**

```bash
git add backend/src/main/java/com/example/governance/agent/spi/ backend/src/test/java/com/example/governance/agent/AgentToolRegistryTest.java
git commit -m "feat(agent): 实现可扩展 Tool SPI 注册中心与两级域路由"
```

---

### 任务 3：用户级隔离持久化层（5 表 Store）与上下文压缩器

**文件：**
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentSessionModels.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentSessionStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentMessageStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentRunStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentPendingActionStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/AgentAttachmentStore.java`
- 创建：`backend/src/main/java/com/example/governance/agent/session/ContextWindowCompactor.java`
- 测试：`backend/src/test/java/com/example/governance/agent/AgentIsolationAndPendingTest.java`

- [ ] **步骤 1：编写失败测试 `AgentIsolationAndPendingTest.java`**

验证三件事：
1. 用户 A 创建的会话，用户 B 调用 `findById(sessionId, userB)` 必须返回 `Optional.empty()`；用户 B 删除返回 `false`。
2. `AgentPendingActionStore.claimForExecution(actionId, userId)` 仅在 `status='PENDING'` 且 `user_id` 匹配且未过期时返回 `true`；第二次调用必须返回 `false`（幂等防双击）。
3. `ContextWindowCompactor.needsCompaction(...)` 在估算 Token 超过阈值 70% 时返回 `true`。

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -f backend/pom.xml test -Dtest=AgentIsolationAndPendingTest`
预期：FAIL，类不存在。

- [ ] **步骤 3：实现全部 5 个 Store 与 `ContextWindowCompactor`**

关键约束（所有 Store 必遵守）：
- `AgentSessionStore`: `create(userId, title, modelId, contextJson)`, `list(userId, keyword, page, size)`, `findById(id, userId)`, `update(id, userId, title, pinned, modelId)`, `updateSummary(id, userId, summary)`, `touch(id, userId, contextJson)`, `delete(id, userId)`。每条 SQL 均强制带 `WHERE user_id = ?`。
- `AgentRunStore`: `create(sessionId, userId)`（创建前检查同会话无 `RUNNING` 状态，否则抛 `IllegalStateException`）、`markStatus(runId, userId, status, errorMsg)`、`saveCheckpoint(runId, userId, checkpointJson)`、`incrementStep(runId, userId)`。
- `AgentPendingActionStore`: `create(...)` 默认 `expires_at = now + 15min` 且 `idempotency_key = UUID`；`claimDecision(actionId, userId, nextStatus)` 执行原子条件更新 `UPDATE agent_pending_actions SET status=?, decided_at=CURRENT_TIMESTAMP WHERE id=? AND user_id=? AND status='PENDING' AND expires_at > CURRENT_TIMESTAMP`。
- `ContextWindowCompactor`: 按 `chars / 2.2` 保守估算中英文混合 Token，阈值 `maxTokens * 0.7`，保留最近 6 条原文消息，其余拼接为待摘要文本。

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -f backend/pom.xml test -Dtest=AgentIsolationAndPendingTest`
预期：PASS。

- [ ] **步骤 5：Commit**

```bash
git add backend/src/main/java/com/example/governance/agent/session/ backend/src/test/java/com/example/governance/agent/AgentIsolationAndPendingTest.java
git commit -m "feat(agent): 实现用户级隔离五表 Store 与上下文压缩器"
```

---

### 任务 4：Excel / CSV 附件上传、解析服务与文件工具

**文件：**
- 创建：`backend/src/main/java/com/example/governance/agent/file/ExcelInspectionService.java`
- 创建：`backend/src/main/java/com/example/governance/agent/file/AgentAttachmentController.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/file/ExcelTools.java`
- 测试：`backend/src/test/java/com/example/governance/agent/ExcelInspectionServiceTest.java`

- [ ] **步骤 1：编写失败测试 `ExcelInspectionServiceTest.java`**

使用 Apache POI `XSSFWorkbook` 在 `@TempDir` 内存生成包含 2 个 Sheet（表头：`标识/名称/长度/类型`）及 5 行数据的 `.xlsx` 文件，断言：
- `inspect(path)` 正确返回 Sheet 名、表头列表、总行数 `5`、前 3 行样本及推断字段类型（`长度` 推断为 `INTEGER`）。
- `readRows(path, sheetName, 0, 3)` 精确返回前 3 行映射 Map。
- 文件路径越界检测拒绝 `../` 相对逃逸路径。

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -f backend/pom.xml test -Dtest=ExcelInspectionServiceTest`
预期：FAIL。

- [ ] **步骤 3：实现 `ExcelInspectionService`、`AgentAttachmentController` 与 `ExcelTools`**

- `ExcelInspectionService`：支持 `.xlsx`/`.xls`（`WorkbookFactory.create`）与 `.csv`（UTF-8 BOM 自动剥离），上限 20MB / 5000 行；实现 `resolveSafePath(baseDir, storagePath)` 校验 `normalized.startsWith(baseDir.normalize())`。
- `AgentAttachmentController`：`POST /api/agent/attachments` 按 `{agentUploadDir}/{userId}/{uuid}.{ext}` 落盘、写入 `agent_attachments` 并返回 `{ id, fileName, parsedMeta, expiresAt }`；配置 `@Scheduled(fixedRate = 3600_000)` 定时清理过期磁盘文件与表记录。
- `ExcelTools`：注册 `file.inspect_excel` 与 `file.read_rows`（均为 `READ` 风险），内部通过 `attachmentStore.findById(attachmentId, ctx.userId())` 强校验归属权。

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -f backend/pom.xml test -Dtest=ExcelInspectionServiceTest`
预期：PASS。

- [ ] **步骤 5：Commit**

```bash
git add backend/src/main/java/com/example/governance/agent/file/ backend/src/main/java/com/example/governance/agent/tools/file/ backend/src/test/java/com/example/governance/agent/ExcelInspectionServiceTest.java
git commit -m "feat(agent): 实现用户隔离 Excel/CSV 上传解析服务与文件工具"
```

---

### 任务 5：动态模型工厂、MySQL 检查点与 Spring AI Alibaba 执行引擎

**文件：**
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/AgentEventSink.java`
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/DynamicChatModelFactory.java`
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/MysqlCheckpointSaver.java`
- 创建：`backend/src/main/java/com/example/governance/agent/runtime/AgentExecutionEngine.java`
- 创建：`backend/src/main/java/com/example/governance/agent/AgentConfiguration.java`
- 测试：`backend/src/test/java/com/example/governance/agent/AgentExecutionEngineTest.java`

- [ ] **步骤 1：编写失败测试 `AgentExecutionEngineTest.java`**

使用 Mock `ChatModel` 与桩工具验证：
1. `READ` 工具自动执行并向 `AgentEventSink` 推送 `tool_start` → `tool_result` → `content_delta` → `run_completed`。
2. `HIGH_RISK` 工具被拦截挂起：写入 `agent_pending_actions(status='PENDING')`、`agent_runs(status='WAITING_CONFIRM')` 并推送 `confirm_required` 事件；此时工具的 `execute()` 调用次数为 `0`。
3. 用户提交 `APPROVE` 后恢复执行：`execute()` 调用次数变为 `1`，`agent_pending_actions` 状态转为 `EXECUTED`，并写入审计日志。
4. 用户提交 `REJECT` 后 `execute()` 调用次数仍为 `0`，状态转为 `REJECTED`。
5. 取消运行（`cancel(runId, userId)`）能立即中断并标记 `CANCELLED`。

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -f backend/pom.xml test -Dtest=AgentExecutionEngineTest`
预期：FAIL。

- [ ] **步骤 3：实现动态模型工厂、`MysqlCheckpointSaver` 与 `AgentExecutionEngine`**

- `DynamicChatModelFactory`：从 `AskDataModelStore` 查找指定 `modelId` 或默认启用的 `CHAT` 模型，解密 API Key，构造 `OpenAiApi` + `OpenAiChatModel`（`baseUrl`、`modelName`、`temperature`、`maxTokens`），并按 `modelId + ":" + updatedAt` 缓存。若无可用模型，抛业务异常引导跳转「智能问数 → 模型管理」。
- `MysqlCheckpointSaver`：保存/恢复 Graph 挂起状态 JSON 到 `agent_runs.checkpoint_json`（带 `user_id` 校验）。
- `AgentExecutionEngine`：
  - 使用独立有界线程池（`Executors.newFixedThreadPool(16)`，线程名 `agent-run-*`）。
  - 维护 `ConcurrentHashMap<Long, AtomicBoolean> cancelFlags` 支持按 `runId` 取消。
  - 构建 Spring AI Alibaba `ReactAgent`（配置 `HumanInTheLoopHook` 拦截所有 `riskLevel == HIGH_RISK` 的工具，最大步数 `10`，整轮超时 `180s`），若遇到模型返回不支持 `tool_calls` 错误，自动切换结构化 JSON ReAct 提示模式解析工具调用并继续执行。
  - `WRITE` 与 `HIGH_RISK` 执行结束后调用 `AuditLog.success` / `AuditLog.failure`，动作名形如 `agent.tool.<toolName>`，附带脱敏参数摘要。

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -f backend/pom.xml test -Dtest=AgentExecutionEngineTest`
预期：PASS。

- [ ] **步骤 5：Commit**

```bash
git add backend/src/main/java/com/example/governance/agent/runtime/ backend/src/main/java/com/example/governance/agent/AgentConfiguration.java backend/src/test/java/com/example/governance/agent/AgentExecutionEngineTest.java
git commit -m "feat(agent): 实现动态模型工厂、HITL 确认恢复与隔离执行引擎"
```

---

### 任务 6：REST & SSE 控制器与 `PermissionCatalog` 权限注册

**文件：**
- 修改：`backend/src/main/java/com/example/governance/security/PermissionCatalog.java`
- 创建：`backend/src/main/java/com/example/governance/agent/AgentSessionController.java`
- 测试：`backend/src/test/java/com/example/governance/agent/AgentSessionControllerTest.java`

- [ ] **步骤 1：在 `PermissionCatalog.java` 中注册 `/api/agent/**` 映射到 `agent.copilot.use`**

检查 `PermissionCatalog.permissionFor(HttpMethod, String)` 现有路由写法，在末尾添加前缀匹配：`/api/agent/**`（`GET`/`POST`/`PATCH`/`DELETE`）→ `"agent.copilot.use"`。

- [ ] **步骤 2：编写失败测试 `AgentSessionControllerTest.java`**

使用 MockMvc 测试：
- 未认证访问 `/api/agent/sessions` 返回 `401`。
- 无 `agent.copilot.use` 权限访问返回 `403`。
- 拥有 `agent.copilot.use` 的用户可完成 `POST /api/agent/sessions` → `GET` → `PATCH` → `DELETE`。
- 另一用户尝试 `DELETE /api/agent/sessions/{otherId}` 返回 `404` / `403`。
- `GET /api/agent/tools` 仅返回当前用户有权限的工具。

- [ ] **步骤 3：运行测试验证失败**

运行：`mvn -f backend/pom.xml test -Dtest=AgentSessionControllerTest`
预期：FAIL。

- [ ] **步骤 4：实现 `AgentSessionController.java`**

实现全部 10 个 REST/SSE 端点（严格从 `Authentication` 解析 `AccountPrincipal principal`，取 `principal.id()`、`principal.getUsername()` 和 `principal.getAuthorities()` 构造 `AgentRunContext`）：
- `GET /api/agent/tools`
- `GET /api/agent/sessions`
- `POST /api/agent/sessions`
- `PATCH /api/agent/sessions/{id}`
- `DELETE /api/agent/sessions/{id}`
- `GET /api/agent/sessions/{id}/messages`
- `POST /api/agent/runs/{runId}/cancel`
- `POST /api/agent/sessions/{id}/chat/stream`（`SseEmitter(180_000L)`，推送 `run_started`、`thinking_delta`、`tool_start`、`tool_result`、`confirm_required`、`content_delta`、`ui_action`、`run_completed`、`run_error`）
- `POST /api/agent/pending-actions/{actionId}/decision`（原子认领并 SSE 流式续跑）

- [ ] **步骤 5：运行测试验证通过**

运行：`mvn -f backend/pom.xml test -Dtest=AgentSessionControllerTest`
预期：PASS。

- [ ] **步骤 6：Commit**

```bash
git add backend/src/main/java/com/example/governance/security/PermissionCatalog.java backend/src/main/java/com/example/governance/agent/AgentSessionController.java backend/src/test/java/com/example/governance/agent/AgentSessionControllerTest.java
git commit -m "feat(agent): 新增 /api/agent REST 与 SSE 接口及权限路由"
```

---

### 任务 7：业务工具插件（一）— 数据资产域与通用导航工具

**文件：**
- 创建：`backend/src/main/java/com/example/governance/agent/tools/core/UiNavigationTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/DatasourceTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/DictionaryTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/DataObjectTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/assets/MasterDataTools.java`
- 测试：`backend/src/test/java/com/example/governance/agent/DictionaryToolsTest.java`

- [ ] **步骤 1：编写失败测试 `DictionaryToolsTest.java`**

使用 Mock `DictionaryStore` 测试：
- `dict.batch_import` 的 `preview(...)` 正确识别已存在的字典标识并放入 `warnings` 与「已存在跳过」状态，将新条目列为「待新增」。
- `dict.batch_import` 的 `execute(...)` 只插入未重复条目并返回 `uiActions: [{ type: "refresh", target: "dictionary" }]`。
- `dict.delete` 的 `preview(...)` 列出将删除的字典标识与中文名，风险等级为 `HIGH_RISK`。

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -f backend/pom.xml test -Dtest=DictionaryToolsTest`
预期：FAIL。

- [ ] **步骤 3：实现 `UiNavigationTools`、`DatasourceTools`、`DictionaryTools`、`DataObjectTools`、`MasterDataTools`**

复用既有 Store/Service（不直接绕过校验写 SQL）：
- `DictionaryTools`：`dict.list_dirs` (`READ`)、`dict.search` (`READ`)、`dict.create` (`WRITE`)、`dict.update` (`WRITE`)、`dict.batch_import` (`HIGH_RISK`)、`dict.delete` (`HIGH_RISK`)。
- `DatasourceTools`：`datasource.list` (`READ`)、`datasource.test` (`READ`)。
- `DataObjectTools`：`object.list` (`READ`)、`object.preview` (`READ`)、`object.register` (`WRITE`)。
- `MasterDataTools`：`masterdata.query` (`READ`)、`masterdata.create` (`WRITE`)、`masterdata.update` (`WRITE`)。
- `UiNavigationTools`：`ui.navigate` (`READ`)、`ui.refresh` (`READ`)，均通过 `ToolResult.okWithUi(...)` 发出前端动作。

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -f backend/pom.xml test -Dtest=DictionaryToolsTest`
预期：PASS。

- [ ] **步骤 5：Commit**

```bash
git add backend/src/main/java/com/example/governance/agent/tools/core/ backend/src/main/java/com/example/governance/agent/tools/assets/ backend/src/test/java/com/example/governance/agent/DictionaryToolsTest.java
git commit -m "feat(agent): 接入数据资产域与导航工具（含 Excel 批量字典导入）"
```

---

### 任务 8：业务工具插件（二）— BI 分析域与系统管理域

**文件：**
- 创建：`backend/src/main/java/com/example/governance/agent/tools/bi/BiDatasetTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/bi/BiDashboardTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/bi/BiScreenTools.java`
- 创建：`backend/src/main/java/com/example/governance/agent/tools/system/SystemTools.java`
- 测试：`backend/src/test/java/com/example/governance/agent/BiScreenToolsTest.java`

- [ ] **步骤 1：编写失败测试 `BiScreenToolsTest.java`**

使用 Mock `BiScreenStore` 与 `BiDatasetStore` 测试：
- `bi.screen.upsert_widget` 能根据传入标题、图表类型、数据集 ID、维度/指标字段和坐标在指定大屏草稿页面新增组件并保存，返回 `uiActions: [{ type: "refresh", target: "bi-screen", id: screenId }]`。
- `bi.screen.set_theme` 校验合法主题 ID（`deep-space`, `tech-cyan`, `night-violet`, `graphite-gold`, `business-white`, `fresh-green`, `warm-orange`, `minimal-gray`），非法主题返回 `ToolResult.fail(...)`。
- `bi.screen.publish` 风险等级为 `HIGH_RISK`，且 `preview(...)` 展示大屏名称与组件总数。

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -f backend/pom.xml test -Dtest=BiScreenToolsTest`
预期：FAIL。

- [ ] **步骤 3：实现 `BiDatasetTools`、`BiDashboardTools`、`BiScreenTools`、`SystemTools`**

- `BiDatasetTools`：`bi.dataset.list` (`READ`)、`bi.dataset.get` (`READ`)、`bi.dataset.create` (`WRITE`)。
- `BiDashboardTools`：`bi.dashboard.list` (`READ`)、`bi.dashboard.get` (`READ`)、`bi.dashboard.create_draft` (`WRITE`)、`bi.dashboard.upsert_chart` (`WRITE`)、`bi.dashboard.publish` (`HIGH_RISK`)、`bi.dashboard.delete` (`HIGH_RISK`)。
- `BiScreenTools`：`bi.screen.list` (`READ`)、`bi.screen.get` (`READ`)、`bi.screen.create_draft` (`WRITE`)、`bi.screen.upsert_widget` (`WRITE`)、`bi.screen.set_theme` (`WRITE`)、`bi.screen.publish` (`HIGH_RISK`)、`bi.screen.delete` (`HIGH_RISK`)。
- `SystemTools`：`system.dept.list` (`READ`)、`system.role.list` (`READ`)、`system.user.list` (`READ`)、`system.audit.search` (`READ`)、`system.user.create` (`WRITE`)、`system.user.update` (`WRITE`)、`system.user.disable` (`HIGH_RISK`)、`system.user.delete` (`HIGH_RISK`)。

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -f backend/pom.xml test -Dtest=BiScreenToolsTest`
预期：PASS。

- [ ] **步骤 5：Commit**

```bash
git add backend/src/main/java/com/example/governance/agent/tools/bi/ backend/src/main/java/com/example/governance/agent/tools/system/ backend/src/test/java/com/example/governance/agent/BiScreenToolsTest.java
git commit -m "feat(agent): 接入 BI 大屏/仪表板/数据集与系统管理域工具"
```

---

### 任务 9：前端 API、SSE 流解析器与页面双向联动总线

**文件：**
- 创建：`frontend/src/agent/agent-api.js`
- 创建：`frontend/src/agent/agent-bridge.js`
- 测试：`frontend/tests/agent-copilot.test.js`

- [ ] **步骤 1：编写失败测试 `frontend/tests/agent-copilot.test.js`**

```js
import test from 'node:test'
import assert from 'node:assert/strict'
import { parseSseChunk } from '../src/agent/agent-api.js'
import { reportPageContext, getPageContext, onUiAction, emitUiAction } from '../src/agent/agent-bridge.js'

test('parseSseChunk parses event and json data accurately', () => {
  const { events, remainder } = parseSseChunk(
    'event: tool_start\ndata: {"toolName":"dict.search"}\n\nevent: content_delta\ndata: {"delta":"你'
  )
  assert.equal(events.length, 1)
  assert.equal(events[0].event, 'tool_start')
  assert.deepEqual(events[0].data, { toolName: 'dict.search' })
  assert.ok(remainder.startsWith('event: content_delta'))
})

test('agent-bridge reports page context and dispatches ui actions', () => {
  reportPageContext({ page: 'bi-screens', screenId: 4, label: '智慧工厂监测中心' })
  assert.equal(getPageContext().screenId, 4)
  const received = []
  const off = onUiAction(action => received.push(action))
  emitUiAction({ type: 'refresh', target: 'bi-screen', id: 4 })
  off()
  emitUiAction({ type: 'refresh', target: 'bi-screen', id: 5 })
  assert.equal(received.length, 1)
  assert.equal(received[0].id, 4)
})
```

- [ ] **步骤 2：运行测试验证失败**

运行：`node --test frontend/tests/agent-copilot.test.js`
预期：FAIL，模块不存在。

- [ ] **步骤 3：实现 `agent-api.js` 与 `agent-bridge.js`**

- `agent-api.js`：复用 `../auth.js` 的 `authorizedRequest`、`sessionExpired`；导出 `parseSseChunk(buffer)`、`streamSse(url, body, handlers, signal)` 及会话/附件/确认决策全部方法。
- `agent-bridge.js`：维护响应式 `pageContext` ref 与监听器集合，导出 `reportPageContext`、`getPageContext`、`usePageContext`、`onUiAction`、`emitUiAction`。

- [ ] **步骤 4：运行测试验证通过**

运行：`node --test frontend/tests/agent-copilot.test.js`
预期：PASS。

- [ ] **步骤 5：Commit**

```bash
git add frontend/src/agent/agent-api.js frontend/src/agent/agent-bridge.js frontend/tests/agent-copilot.test.js
git commit -m "feat(agent-ui): 新增 SSE 流客户端与页面双向联动总线"
```

---

### 任务 10：前端 D 形态交互组件、根外壳挂载与页面联动

**文件：**
- 创建：`frontend/src/agent/AgentSessionSidebar.vue`
- 创建：`frontend/src/agent/AgentChatPanel.vue`
- 创建：`frontend/src/agent/AgentCopilotHost.vue`
- 修改：`frontend/src/App.vue`
- 修改：`frontend/src/DataDictionary.vue`
- 修改：`frontend/src/bi/BiScreens.vue`

- [ ] **步骤 1：实现 `AgentSessionSidebar.vue`**

功能：关键词搜索个人会话、新建会话、置顶/取消置顶、行内重命名、删除（使用 `ElMessageBox.confirm` 警告弹框）、展示未处理确认卡角标。

- [ ] **步骤 2：实现 `AgentChatPanel.vue`**

功能：
- 顶部上下文胶囊（显示当前页面与资源名称）。
- 消息流渲染：用户消息 + 附件芯片、折叠式工具调用轨迹（状态图标、工具名、耗时）、Markdown 回复正文、预览表格（`.mini-table`）、风险确认卡片（`PENDING` 可点确认/取消，`APPROVED`/`REJECTED`/`EXPIRED`/`EXECUTED` 只读态徽标）、结果跳转卡片。
- 底部输入区：快捷指令推荐、📎 上传 Excel/CSV（支持拖拽）、`Enter` 发送 / `Shift+Enter` 换行、运行中切换为「停止生成」按钮。

- [ ] **步骤 3：实现 `AgentCopilotHost.vue` 并挂载至 `App.vue`**

- 管理 `closed / drawer / split` 三态，发出 `mode-change` 事件让 `App.vue` 在 `split` 模式下给 `.workspace` 留出右侧 390px 空间（完全不遮挡大屏画布）。
- 顶栏 `.header-actions` 新增 `✦ AI 助手` 按钮（仅在 `canPermission('agent.copilot.use')` 时显示），监听全局 `Ctrl+K` / `Cmd+K` 快捷键切换开关。
- 在 `App.vue` 监听 `onUiAction`，支持 `navigate` 类型切换左侧菜单。

- [ ] **步骤 4：在 `DataDictionary.vue` 与 `BiScreens.vue` 接入 `agent-bridge.js`**

- `DataDictionary.vue`：`onMounted` 调用 `reportPageContext({ page: 'dictionary', label: '数据字典' })`；订阅 `onUiAction` 收到 `target === 'dictionary'` 时刷新字典列表。
- `BiScreens.vue`：选中大屏时调用 `reportPageContext({ page: 'bi-screens', screenId, label })`；订阅 `onUiAction` 收到 `target === 'bi-screen'` 时刷新树与当前大屏详情。

- [ ] **步骤 5：运行前端全量单测与构建验证**

运行：`node --test frontend/tests/agent-copilot.test.js && npm --prefix frontend run build`
预期：单测 PASS，Vite 构建成功（exit code 0）。

- [ ] **步骤 6：运行后端 Agent 测试集验证**

运行：`mvn -f backend/pom.xml test -Dtest="Agent*Test,DictionaryToolsTest,BiScreenToolsTest,ExcelInspectionServiceTest"`
预期：全部 PASS。

- [ ] **步骤 7：Commit**

```bash
git add frontend/src/agent/ frontend/src/App.vue frontend/src/DataDictionary.vue frontend/src/bi/BiScreens.vue
git commit -m "feat(agent-ui): 完成形态 D 全局 AI 助手组件与页面双向联动"
```

---

## 自检核对记录

1. **规格覆盖度**：对照 `docs/superpowers/specs/2026-12-31-ai-agent-copilot-design.md` 第 1–9 章，全部内容（Spring AI Alibaba `1.1.x` + 动态模型工厂 + MySQL Checkpoint、SPI 工具注册与两级域路由、`V58` 5 表、10 个 `/api/agent/**` 接口与 9 种 SSE 事件、Excel/CSV 隔离解析与批量字典导入、BI 大屏/仪表板与系统工具、形态 D 三态交互与会话管理、`agent-bridge` 双向联动、RBAC 与确认幂等及测试）均已覆盖。
2. **占位符检查**：无 `TODO`、`待定`、`后续实现` 等占位符。
3. **一致性检查**：`AccountPrincipal` 方法名（`id()`、`getUsername()`、`getAuthorities()`）、`PermissionCatalog.permissionFor` 路由映射、权限点 `agent.copilot.use`、表名与接口路径在任务 1–10 之间完全一致。
