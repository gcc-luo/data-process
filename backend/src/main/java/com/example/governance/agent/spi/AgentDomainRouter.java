package com.example.governance.agent.spi;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class AgentDomainRouter {
    private static final Set<String> ALWAYS_DOMAINS = Set.of("core", "file");
    private static final Map<String, List<String>> DOMAIN_KEYWORDS = Map.of(
            "assets", List.of("字典", "数据源", "驱动", "对象", "物理表", "主数据", "excel", "csv", "导入"),
            "bi", List.of("大屏", "仪表板", "看板", "图表", "数据集", "主题", "柱状图", "折线图", "饼图", "发布"),
            "system", List.of("用户", "角色", "部门", "权限", "菜单", "审计", "日志", "账号"),
            // 手册域：面向不熟悉数据治理的新手，问「怎么用 / 在哪 / 什么步骤」时暴露 manual.read。
            "guide", List.of("怎么", "如何", "怎样", "步骤", "入门", "新手", "小白", "不会", "教我",
                    "介绍一下", "怎么操作", "在哪", "在哪里", "流程", "教程", "手册", "帮助", "上手")
    );
    private static final Set<String> KNOWN_DOMAINS;

    static {
        Set<String> known = new HashSet<>(ALWAYS_DOMAINS);
        known.addAll(DOMAIN_KEYWORDS.keySet());
        KNOWN_DOMAINS = Collections.unmodifiableSet(known);
    }

    private final AgentToolRegistry registry;

    public AgentDomainRouter(AgentToolRegistry registry) {
        this.registry = registry;
    }

    public List<PlatformAgentTool> route(String userMessage, Set<String> permissions, String activePage) {
        String lower = (userMessage == null ? "" : userMessage).toLowerCase(Locale.ROOT);
        Set<String> selected = new LinkedHashSet<>(ALWAYS_DOMAINS);
        for (var entry : DOMAIN_KEYWORDS.entrySet()) {
            if (entry.getValue().stream().anyMatch(lower::contains)) {
                selected.add(entry.getKey());
            }
        }
        if (selected.size() == ALWAYS_DOMAINS.size() && activePage != null) {
            String pageLower = activePage.toLowerCase(Locale.ROOT);
            if (pageLower.startsWith("bi")) {
                selected.add("bi");
            } else if (pageLower.contains("dict") || pageLower.contains("source")
                    || pageLower.contains("object") || pageLower.contains("master")) {
                selected.add("assets");
            } else if (pageLower.contains("system") || pageLower.contains("org")) {
                selected.add("system");
            }
        }
        // Fallback: if no domain matched, expose all permitted domains so the agent stays general-purpose.
        // Also keep unknown extension domains visible so future modules are not starved by legacy keywords.
        boolean unrestricted = selected.size() == ALWAYS_DOMAINS.size();
        return registry.availableFor(permissions).stream()
                .filter(t -> unrestricted || selected.contains(t.domain()) || !KNOWN_DOMAINS.contains(t.domain()))
                .toList();
    }
}
