package com.example.governance.askdata;

import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataSchemaResolver;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.dataobject.ClassificationLevel;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.FieldClassification;
import com.example.governance.dataobject.MaskingStrategy;
import com.example.governance.dataobject.ObjectStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 智能问数链路结果层脱敏：无 view_plaintext 权限默认脱敏，持权放行明文，未命中别名/聚合列原样。 */
class AskDataMaskingTest {

    private static final String PHONE = "13812341234";

    private ObjectStore objectStore;
    private DataMaskingService masking;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        objectStore = mock(ObjectStore.class);
        masking = new DataMaskingService();
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private DataSourceStore dataSourceStoreMock() {
        var dsStore = mock(DataSourceStore.class);
        when(dsStore.find(1L)).thenReturn(Optional.of(
                new DataSourceDefinition("demo-mysql", "MYSQL:8.x", "127.0.0.1", 3306, "demo", "sa")));
        return dsStore;
    }

    private ObjectStore.Item itemOnSource1() {
        return new ObjectStore.Item(
                100L, 1L, new ObjectStore.Identity(1L, null, "crm", "customers", "TABLE"), "客户表", "", 1, "2027-01-01");
    }

    private AskDataQueryExecutor dataSourceExecutor(AskDataQueryExecutor.SqlRunner runner) {
        var resolver = new AskDataSchemaResolver(null, null, dataSourceStoreMock(), null);
        return new AskDataQueryExecutor(resolver, runner, null, null, objectStore, masking);
    }

    private AskDataQueryExecutor datasetExecutor(AskDataQueryExecutor.SqlRunner runner) {
        var dsStore = dataSourceStoreMock();
        var biStore = mock(BiDatasetStore.class);
        var rootNode = new UnionNode("n1", 1L, "DB", null, "crm", "customers", null, "customers", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(1L, "n1", "phone", "手机号", "TEXT", "DIMENSION", false, null, true, 0),
                new DatasetField(2L, "n1", "name", "name", "TEXT", "DIMENSION", false, null, true, 1));
        when(biStore.find(9L)).thenReturn(Optional.of(new DatasetDetail(
                9L, 10L, null, "客户数据集", "客户宽表", "SINGLE_SOURCE",
                rootNode, List.of(), fields, Instant.now(), Instant.now())));
        var biQueryEngine = new BiQueryEngine(dsStore, id -> {
            throw new IllegalStateException("unused");
        }, null, null);
        var resolver = new AskDataSchemaResolver(biStore, biQueryEngine, dsStore, null);
        return new AskDataQueryExecutor(resolver, runner, biStore, biQueryEngine, objectStore, masking);
    }

    private void stubCustomerClassification(long objectId) {
        when(objectStore.all()).thenReturn(List.of(itemOnSource1()));
        when(objectStore.findFieldClassifications(objectId)).thenReturn(List.of(
                new FieldClassification(objectId, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK)));
        when(objectStore.findIdByIdentity(any())).thenReturn(Optional.of(objectId));
    }

    @Test
    void dataSourcePathMasksWithoutViewPlaintextPermission() {
        stubCustomerClassification(100L);
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) ->
                List.of(new LinkedHashMap<>(Map.of("phone", PHONE, "name", "张三")));
        var executor = dataSourceExecutor(runner);

        var result = executor.execute("DATA_SOURCE", 1L, "SELECT phone, name FROM customers", 100);

        assertEquals(1, result.rowCount());
        assertEquals("1****4", result.rows().get(0).get("phone"));
        assertEquals("张三", result.rows().get(0).get("name"));
    }

    @Test
    void dataSourcePathReturnsPlaintextWithViewPlaintextPermission() {
        stubCustomerClassification(100L);
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("analyst", "pw", "data.mask.view_plaintext"));
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) ->
                List.of(new LinkedHashMap<>(Map.of("phone", PHONE, "name", "张三")));
        var executor = dataSourceExecutor(runner);

        var result = executor.execute("DATA_SOURCE", 1L, "SELECT phone, name FROM customers", 100);

        assertEquals(PHONE, result.rows().get(0).get("phone"));
        assertEquals("张三", result.rows().get(0).get("name"));
    }

    @Test
    void dataSourcePathLeavesUnmatchedAliasUntouched() {
        stubCustomerClassification(100L);
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) ->
                List.of(new LinkedHashMap<>(Map.of("手机号", PHONE, "total", 500)));
        var executor = dataSourceExecutor(runner);

        var result = executor.execute("DATA_SOURCE", 1L, "SELECT phone AS 手机号, SUM(amount) AS total FROM customers GROUP BY phone", 100);

        assertEquals(PHONE, result.rows().get(0).get("手机号"));
        assertEquals(500, result.rows().get(0).get("total"));
    }

    @Test
    void biDatasetPathMasksByPhysicalFieldAndDisplayName() {
        stubCustomerClassification(200L);
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) ->
                List.of(new LinkedHashMap<>(Map.of("phone", PHONE, "手机号", PHONE, "name", "张三")));
        var executor = datasetExecutor(runner);

        var result = executor.execute("BI_DATASET", 9L, "SELECT phone, phone AS 手机号, name FROM dataset_view", 100);

        assertEquals("1****4", result.rows().get(0).get("phone"));
        assertEquals("1****4", result.rows().get(0).get("手机号"));
        assertEquals("张三", result.rows().get(0).get("name"));
    }

    @Test
    void biDatasetPathReturnsPlaintextWithViewPlaintextPermission() {
        stubCustomerClassification(200L);
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("analyst", "pw", "data.mask.view_plaintext"));
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) ->
                List.of(new LinkedHashMap<>(Map.of("phone", PHONE, "手机号", PHONE)));
        var executor = datasetExecutor(runner);

        var result = executor.execute("BI_DATASET", 9L, "SELECT phone, phone AS 手机号 FROM dataset_view", 100);

        assertEquals(PHONE, result.rows().get(0).get("phone"));
        assertEquals(PHONE, result.rows().get(0).get("手机号"));
    }

    @Test
    void unregisteredTablesContributeNoClassification() {
        when(objectStore.all()).thenReturn(List.of());
        when(objectStore.findIdByIdentity(any())).thenReturn(Optional.empty());
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) ->
                List.of(new LinkedHashMap<>(Map.of("phone", PHONE)));
        var executor = datasetExecutor(runner);

        var result = executor.execute("BI_DATASET", 9L, "SELECT phone FROM dataset_view", 100);

        assertEquals(PHONE, result.rows().get(0).get("phone"));
    }
}
