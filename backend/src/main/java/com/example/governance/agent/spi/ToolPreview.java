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
