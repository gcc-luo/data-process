package com.example.governance.agent.spi;

import org.springframework.stereotype.Component;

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
            "system", List.of("用户", "角色", "部门", "权限", "菜单", "审计", "日志", "账号")
    );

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
            if (activePage.startsWith("bi")) {
                selected.add("bi");
            } else if (activePage.contains("dict") || activePage.contains("source")
                    || activePage.contains("object") || activePage.contains("master")) {
                selected.add("assets");
            } else if (activePage.contains("system") || activePage.contains("org")) {
                selected.add("system");
            }
        }
        // Fallback: if no domain matched, expose all permitted domains so the agent stays general-purpose
        boolean unrestricted = selected.size() == ALWAYS_DOMAINS.size();
        return registry.availableFor(permissions).stream()
                .filter(t -> unrestricted || selected.contains(t.domain()))
                .toList();
    }
}
