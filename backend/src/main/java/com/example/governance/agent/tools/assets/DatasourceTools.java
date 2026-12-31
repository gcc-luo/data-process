package com.example.governance.agent.tools.assets;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Data source inspection and connectivity tools. Credentials are never exposed. */
@Configuration
public class DatasourceTools {

    private static final String PERMISSION_READ = "datasource.source.read";
    private static final String PERMISSION_TEST = "datasource.source.test";

    private static final List<String> SENSITIVE_OPTION_TOKENS = List.of(
            "password", "passwd", "pwd", "secret", "token", "credential", "key");

    private static final String LIST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"keyword\":{\"type\":\"string\",\"description\":\"可选的关键字，按数据源名称、主机、库名或类型过滤\"}"
                    + "}}";

    private static final String TEST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"数据源 ID\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private final DataSourceStore dataSourceStore;
    private final DatabaseInspector databaseInspector;

    public DatasourceTools(DataSourceStore dataSourceStore, DatabaseInspector databaseInspector) {
        this.dataSourceStore = dataSourceStore;
        this.databaseInspector = databaseInspector;
    }

    @Bean
    public PlatformAgentTool datasourceListTool() {
        return new DatasourceListTool();
    }

    @Bean
    public PlatformAgentTool datasourceTestTool() {
        return new DatasourceTestTool();
    }

    private static Map<String, Object> toSafeView(long id, DataSourceDefinition d) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("name", d.name());
        item.put("type", d.type());
        item.put("profileId", d.profileId());
        item.put("host", d.host());
        item.put("port", d.port());
        item.put("database", d.database());
        item.put("username", d.username());
        item.put("driverId", d.driverId());
        item.put("options", sanitizeOptions(d.options()));
        return item;
    }

    private static Map<String, String> sanitizeOptions(Map<String, String> options) {
        if (options == null || options.isEmpty()) {
            return Map.of();
        }
        Map<String, String> safe = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : options.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            String lower = key.toLowerCase(Locale.ROOT);
            boolean sensitive = SENSITIVE_OPTION_TOKENS.stream().anyMatch(lower::contains);
            if (!sensitive) {
                safe.put(key, entry.getValue());
            }
        }
        return safe;
    }

    private static String maskSecret(String message, String secret) {
        if (message == null || message.isBlank()) {
            return null;
        }
        if (secret != null && !secret.isEmpty()) {
            return message.replace(secret, "******");
        }
        return message;
    }

    private final class DatasourceListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "datasource.list";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "查询平台已配置的数据源列表（已脱敏，不包含密码或密文凭据）";
        }

        @Override
        public String inputSchemaJson() {
            return LIST_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String keyword = "";
            if (args != null && args.hasNonNull("keyword") && args.get("keyword").isTextual()) {
                keyword = args.get("keyword").asText().trim().toLowerCase(Locale.ROOT);
            }
            String kw = keyword;
            List<Map<String, Object>> items = dataSourceStore.list().stream()
                    .filter(entry -> kw.isEmpty() || matches(entry.definition(), kw))
                    .map(entry -> toSafeView(entry.id(), entry.definition()))
                    .toList();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", items);
            data.put("total", items.size());
            return ToolResult.ok("共查询到 " + items.size() + " 个数据源", data);
        }

        private boolean matches(DataSourceDefinition d, String kw) {
            return contains(d.name(), kw)
                    || contains(d.type(), kw)
                    || contains(d.profileId(), kw)
                    || contains(d.host(), kw)
                    || contains(d.database(), kw);
        }

        private boolean contains(String value, String kw) {
            return value != null && value.toLowerCase(Locale.ROOT).contains(kw);
        }
    }

    private final class DatasourceTestTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "datasource.test";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "测试指定数据源的连通性，仅返回连接状态和脱敏后的错误原因，绝不返回密码或密文凭据";
        }

        @Override
        public String inputSchemaJson() {
            return TEST_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_TEST);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            if (args == null || !args.hasNonNull("id")
                    || !args.get("id").isIntegralNumber() || !args.get("id").canConvertToLong()) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            long id = args.get("id").asLong();
            if (id < 1) {
                return ToolResult.fail("数据源 ID 必须为正整数");
            }
            Optional<DataSourceDefinition> found = dataSourceStore.find(id);
            if (found.isEmpty()) {
                return ToolResult.fail("数据源不存在: " + id);
            }
            DataSourceDefinition definition = found.get();
            String password = null;
            try {
                password = dataSourceStore.passwordForExecution(id);
                DatabaseInspector.TestResult result = databaseInspector.probe(definition, password);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("name", definition.name());
                data.put("type", definition.type());
                data.put("profileId", definition.profileId());
                data.put("host", definition.host());
                data.put("port", definition.port());
                data.put("database", definition.database());
                data.put("connected", result.connected());
                if (result.error() != null) {
                    data.put("error", maskSecret(result.error(), password));
                }
                String summary = result.connected()
                        ? "数据源 " + definition.name() + " 连接正常"
                        : "数据源 " + definition.name() + " 连接失败: " + maskSecret(result.error(), password);
                return ToolResult.ok(summary, data);
            } catch (GeneralSecurityException ex) {
                return ToolResult.fail("读取数据源凭据失败");
            } catch (RuntimeException ex) {
                String safeMsg = maskSecret(ex.getMessage(), password);
                return ToolResult.fail("测试数据源连接失败" + (safeMsg == null ? "" : ": " + safeMsg));
            }
        }
    }
}
