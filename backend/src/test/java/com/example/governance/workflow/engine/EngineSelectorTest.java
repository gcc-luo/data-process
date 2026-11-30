package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EngineSelectorTest {
    private static final ObjectMapper M = new ObjectMapper();

    private TaskExecutor lightweight;
    private TaskExecutor streaming;
    private TaskExecutor parallel;
    private TaskExecutor camelRoute;
    private EngineSelector selector;

    @BeforeEach
    void setUp() {
        lightweight = new TaskExecutor() {
            @Override public String engineId() { return "LIGHTWEIGHT"; }
            @Override public boolean canExecute(OrchDefinition d) { return true; }
            @Override public ExecutionResult execute(OrchDefinition d, ExecutionContext c) { return null; }
            @Override public long maxCapacity() { return 50000; }
            @Override public long recommendedThreshold() { return 25000; }
        };

        streaming = new TaskExecutor() {
            @Override public String engineId() { return "STREAMING"; }
            @Override public boolean canExecute(OrchDefinition d) { return true; }
            @Override public ExecutionResult execute(OrchDefinition d, ExecutionContext c) { return null; }
            @Override public long maxCapacity() { return Long.MAX_VALUE; }
            @Override public long recommendedThreshold() { return 50000; }
        };

        parallel = new TaskExecutor() {
            @Override public String engineId() { return "PARALLEL_STREAMING"; }
            @Override public boolean canExecute(OrchDefinition d) { return true; }
            @Override public ExecutionResult execute(OrchDefinition d, ExecutionContext c) { return null; }
            @Override public long maxCapacity() { return Long.MAX_VALUE; }
            @Override public long recommendedThreshold() { return 100000; }
        };

        camelRoute = new com.example.governance.workflow.engine.camel.CamelRouteExecutor(
            new org.apache.camel.impl.DefaultCamelContext(), id -> null);

        selector = new EngineSelector(List.of(lightweight, streaming, parallel, camelRoute), lightweight);
    }

    @Test
    void respectsCamelCapabilityCheckBeforeSelectingIt() throws Exception {
        TaskExecutor unsupportedCamel = new TaskExecutor() {
            @Override public String engineId() { return "CAMEL_ROUTE"; }
            @Override public boolean canExecute(OrchDefinition d) { return false; }
            @Override public ExecutionResult execute(OrchDefinition d, ExecutionContext c) { return null; }
            @Override public long maxCapacity() { return 1; }
            @Override public long recommendedThreshold() { return 1; }
        };
        var checked = new EngineSelector(List.of(lightweight, unsupportedCamel), lightweight);
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{}}],\"edges\":[]}";
        assertEquals("LIGHTWEIGHT", checked.select(OrchDefinition.parse(M.readTree(def))).engineId());
    }

    @Test
    void camelExecutorCapabilityIsTheSingleSourceOfTruth() throws Exception {
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"c\",\"component\":\"transform.clean\",\"config\":{\"operations\":[]}}],\"edges\":[]}";
        TaskExecutor expandedCamel = new TaskExecutor() {
            public String engineId() { return "CAMEL_ROUTE"; }
            public boolean canExecute(OrchDefinition d) { return true; }
            public ExecutionResult execute(OrchDefinition d, ExecutionContext c) { return null; }
            public long maxCapacity() { return 1; }
            public long recommendedThreshold() { return 1; }
        };
        var extendedSelector = new EngineSelector(List.of(lightweight, expandedCamel), lightweight);
        assertEquals("CAMEL_ROUTE", extendedSelector.select(OrchDefinition.parse(M.readTree(def))).engineId());
    }

    @Test
    void selectLightweightForControlBranch() throws Exception {
        // control.branch 仅支持轻量模式
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"b\",\"component\":\"control.branch\",\"name\":\"分支\",\"enabled\":true,\"config\":{\"rules\":[],\"defaultKey\":\"default\"}}],\"edges\":[]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("LIGHTWEIGHT", executor.engineId());
    }

    @Test
    void selectLightweightForControlMerge() throws Exception {
        // control.merge 仅支持轻量模式
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"m\",\"component\":\"control.merge\",\"name\":\"汇聚\",\"enabled\":true,\"config\":{\"strategy\":\"UNION\"}}],\"edges\":[]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("LIGHTWEIGHT", executor.engineId());
    }

    @Test
    void selectCamelRouteForSimpleSync() throws Exception {
        // source.mysql -> sink.mysql，所有组件都有 Camel 实现
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT * FROM t\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("CAMEL_ROUTE", executor.engineId());
    }

    @Test
    void selectCamelRouteForSqlSelectSource() throws Exception {
        // SELECT 模式的 SQL 脚本可直接作为链路起点
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id FROM t\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("CAMEL_ROUTE", executor.engineId());
    }

    @Test
    void selectCamelRouteForSupportedComponents() throws Exception {
        // source.mysql -> transform.filter -> sink.mysql，所有组件都有 Camel 实现
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT * FROM t\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"id > 0\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("CAMEL_ROUTE", executor.engineId());
    }

    @Test
    void selectCamelForCleanTransform() throws Exception {
        // source.mysql -> transform.clean -> sink.mysql，transform.clean 已支持 Camel
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT * FROM t\"}}," +
            "{\"id\":\"c\",\"component\":\"transform.clean\",\"name\":\"清洗\",\"enabled\":true,\"config\":{\"operations\":[]}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"c\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"c\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("CAMEL_ROUTE", executor.engineId());
    }

    @Test
    void selectCamelRouteForHttpSource() throws Exception {
        // source.http -> sink.mysql 现由 Camel 路由完整支持
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"h\",\"component\":\"source.http\",\"name\":\"API\",\"enabled\":true,\"config\":{\"method\":\"GET\",\"url\":\"http://example.com\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":1,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"h\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("CAMEL_ROUTE", executor.engineId());
    }

    @Test
    void selectParallelForSplitConfiguration() throws Exception {
        // source 配置了 splitPk，但所有组件都有 Camel 实现 → 优先 Camel
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"TABLE\",\"table\":\"src\",\"splitPk\":\"id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals("CAMEL_ROUTE", executor.engineId());
    }
}
