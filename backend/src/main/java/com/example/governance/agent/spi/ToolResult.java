package com.example.governance.agent.spi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public record ToolResult(
        boolean ok,
        String summary,
        Object data,
        List<Map<String, Object>> uiActions
) {
    public ToolResult {
        uiActions = uiActions == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(uiActions));
    }

    public static ToolResult ok(String summary, Object data) {
        return new ToolResult(true, summary, data, List.of());
    }

    public static ToolResult okWithUi(String summary, Object data, List<Map<String, Object>> uiActions) {
        return new ToolResult(true, summary, data, uiActions);
    }

    public static ToolResult fail(String summary) {
        return new ToolResult(false, summary, Map.of(), List.of());
    }
}
