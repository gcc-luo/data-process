package com.example.governance.agent.tools.guide;

import com.example.governance.agent.manual.ManualLibrary;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 平台使用手册工具：把 AI 助手从「只会查数据」扩展到「能带新人上手」。
 *
 * <p>刻意只做「按文件读整页」，不做分块检索。手册是带顺序的教程，切块会打散
 * 「第一步、第二步」的因果；让模型自己按标题挑文件、拿到整页，它才能给出可照做的步骤。
 */
@Configuration
public class ManualTools {

    private static final String PERMISSION_COPILOT_USE = "agent.copilot.use";

    private static final String READ_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"file\":{\"type\":\"string\",\"description\":\"手册文件名，如 guide/quickstart.md、"
                    + "assets/lineage.md。可省略 .md 后缀，也接受带 /manual 前缀的页面路径\"}"
                    + "},"
                    + "\"required\":[\"file\"]}";

    private static final String LIST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"module\":{\"type\":\"string\",\"description\":\"可选的模块目录名，如 guide、assets、bi；不填则返回全部模块的页面标题\"}"
                    + "},\"required\":[]}";

    @Bean
    public PlatformAgentTool manualReadTool(ManualLibrary library) {
        return new ManualReadTool(library);
    }

    @Bean
    public PlatformAgentTool manualListTool(ManualLibrary library) {
        return new ManualListTool(library);
    }

    private static String readText(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isTextual()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static final class ManualReadTool implements PlatformAgentTool {
        private final ManualLibrary library;

        private ManualReadTool(ManualLibrary library) {
            this.library = library;
        }

        @Override
        public String name() {
            return "manual.read";
        }

        @Override
        public String domain() {
            return "guide";
        }

        @Override
        public String description() {
            return "读取平台使用手册某一页的完整内容（含操作步骤、菜单路径、注意事项）。"
                    + "回答「怎么做」「在哪」「步骤是什么」这类平台使用问题时，先用它查手册再作答，"
                    + "并在回答末尾给出手册链接。不要凭记忆编造菜单名称或操作路径。";
        }

        @Override
        public String inputSchemaJson() {
            return READ_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_COPILOT_USE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String file = readText(args, "file");
            if (file == null) {
                return ToolResult.fail("缺少有效的 file 参数，例如 guide/quickstart.md");
            }
            Optional<ManualLibrary.ManualPage> page = library.read(file);
            if (page.isEmpty()) {
                return ToolResult.fail("未找到手册页面：" + file + "。可先用 manual.list 查看有哪些页面。");
            }
            ManualLibrary.ManualPage p = page.get();
            StringBuilder sb = new StringBuilder();
            sb.append("# ").append(p.title()).append('\n');
            sb.append("手册链接：").append(p.route()).append('\n');
            sb.append("文件名：").append(p.fileName()).append("\n\n");
            sb.append(p.body());
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("file", p.fileName());
            data.put("title", p.title());
            data.put("route", p.route());
            data.put("content", sb.toString());
            return ToolResult.ok("已读取手册《" + p.title() + "》", data);
        }
    }

    private static final class ManualListTool implements PlatformAgentTool {
        private final ManualLibrary library;

        private ManualListTool(ManualLibrary library) {
            this.library = library;
        }

        @Override
        public String name() {
            return "manual.list";
        }

        @Override
        public String domain() {
            return "guide";
        }

        @Override
        public String description() {
            return "列出手册有哪些页面（标题、文件名、在线链接），用于在不确定该读哪一页时先查目录。";
        }

        @Override
        public String inputSchemaJson() {
            return LIST_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_COPILOT_USE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String module = readText(args, "module");
            List<ManualLibrary.ManualPage> pages = library.pages().stream()
                    .filter(p -> module == null || module.isBlank() || p.module().equalsIgnoreCase(module.trim()))
                    .toList();
            if (pages.isEmpty()) {
                return ToolResult.fail(module == null
                        ? "手册库为空"
                        : "未找到模块 " + module + " 下的手册页面");
            }
            StringBuilder sb = new StringBuilder("手册页面清单：\n");
            List<Map<String, Object>> items = new java.util.ArrayList<>(pages.size());
            for (ManualLibrary.ManualPage p : pages) {
                sb.append("- ").append(p.title())
                        .append("（").append(p.fileName()).append("）")
                        .append(" 链接：").append(p.route()).append('\n');
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("title", p.title());
                item.put("file", p.fileName());
                item.put("route", p.route());
                items.add(item);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("count", pages.size());
            data.put("pages", items);
            data.put("catalog", sb.toString());
            return ToolResult.ok("共 " + pages.size() + " 个手册页面", data);
        }
    }
}
