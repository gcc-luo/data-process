package com.example.governance.bi;

import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.engine.BiDialect;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BiDialectAndModelTest {
    @Test void resolvesModeAndInfersFieldTypes() {
        var child = new BiDatasetModels.UnionNode("n_2", 2L, "DB", null, "public", "users", null, "t2", "LEFT",
                List.of(new BiDatasetModels.JoinField("user_id", "id")), List.of());
        var rootSame = new BiDatasetModels.UnionNode("n_1", 1L, "DB", null, "sales", "orders", null, "t1", null, List.of(),
                List.of(new BiDatasetModels.UnionNode("n_2", 1L, "DB", null, "sales", "users", null, "t2", "LEFT",
                        List.of(new BiDatasetModels.JoinField("user_id", "id")), List.of())));
        var rootDiff = new BiDatasetModels.UnionNode("n_1", 1L, "DB", null, "sales", "orders", null, "t1", null, List.of(), List.of(child));

        assertEquals("SINGLE_SOURCE", BiDatasetModels.resolveMode(rootSame));
        assertEquals("FEDERATED", BiDatasetModels.resolveMode(rootDiff));

        assertEquals("NUMBER", BiDatasetModels.inferDataType("DECIMAL(12,2)"));
        assertEquals("MEASURE", BiDatasetModels.inferFieldGroup("NUMBER"));
        assertEquals("TIME", BiDatasetModels.inferDataType("TIMESTAMP"));
        assertEquals("DIMENSION", BiDatasetModels.inferFieldGroup("TIME"));
        assertEquals("BOOLEAN", BiDatasetModels.inferDataType("BIT(1)"));
        assertEquals("TEXT", BiDatasetModels.inferDataType("VARCHAR(64)"));
    }

    @Test void wrapsSqlLimitsAcrossDialects() {
        assertEquals("SELECT * FROM (SELECT 1) _bi_lim LIMIT 100", BiDialect.MYSQL.wrapLimit("SELECT 1", 100));
        assertEquals("SELECT * FROM (SELECT 1) _bi_lim LIMIT 100", BiDialect.POSTGRESQL.wrapLimit("SELECT 1", 100));
        assertEquals("SELECT TOP 100 * FROM (SELECT 1) _bi_lim", BiDialect.SQLSERVER.wrapLimit("SELECT 1", 100));
        assertEquals("SELECT * FROM (SELECT 1) _bi_lim WHERE ROWNUM <= 100", BiDialect.ORACLE.wrapLimit("SELECT 1", 100));
        assertEquals("`DS_1`.`sales`.`orders`", BiDialect.CALCITE.qualifyTable("DS_1", "sales", "orders"));
        assertEquals("\"orders\"", BiDialect.POSTGRESQL.quote("orders"));
        assertEquals("`sparta1`.`ads_batch_ot_it_fusion`", BiDialect.MYSQL.qualifyDbTable("sparta1", "sparta1", "ads_batch_ot_it_fusion"));
        assertEquals("\"public\".\"orders\"", BiDialect.POSTGRESQL.qualifyDbTable("gov", "public", "orders"));
        assertEquals("[gov].[dbo].[orders]", BiDialect.SQLSERVER.qualifyDbTable("gov", "dbo", "orders"));
    }
}
