package com.example.governance.agent.spi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public record ToolPreview(
        String title,
        String summary,
        List<String> columns,
        List<Map<String, Object>> rows,
        List<String> warnings
) {
    public ToolPreview {
        columns = columns == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(columns));
        rows = rows == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(rows));
        warnings = warnings == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(warnings));
    }
}
