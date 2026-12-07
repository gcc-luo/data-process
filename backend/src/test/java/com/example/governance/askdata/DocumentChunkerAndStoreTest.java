package com.example.governance.askdata;

import com.example.governance.askdata.knowledge.*;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DocumentChunkerAndStoreTest {

    private static JdbcTemplate initDb() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
        return jdbc;
    }

    @Test
    void chunksMarkdownWithOverlapAndPreservesContext() {
        String text = "# 第一章 区域划分\n\n" + "华东大区包含上海、江苏、浙江、安徽、福建。\n".repeat(20)
                + "\n## 第二章 口径说明\n\n" + "有效成交额需排除退款与测试订单。\n".repeat(15);
        var chunks = DocumentChunker.chunk(text, 220, 40);
        assertTrue(chunks.size() >= 3);
        assertTrue(chunks.stream().allMatch(c -> c.length() <= 260 && !c.isBlank()));
    }

    @Test
    void managesKnowledgeDirectoriesAndItemsWithCascadeChunks() {
        var jdbc = initDb();
        var tx = new DataSourceTransactionManager(jdbc.getDataSource());
        var dirs = new AskDataKnowledgeDirStore(jdbc, tx);
        var store = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());

        long rootChild = dirs.create("销售主题", null, 1L);
        long itemId = store.create(new SaveKnowledgeRequest(
                rootChild, "TERM", "GMV", "SUM(pay_amount)", List.of("销售额", "成交额"),
                null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);
        assertThrows(IllegalStateException.class, () -> dirs.delete(rootChild));

        store.replaceChunks(itemId, List.of(new ChunkDraft(0, "GMV 销售额 SUM(pay_amount)", 12, 2L, 3, List.of(0.1, 0.2, 0.3))), 2L, "READY", null);
        var detail = store.find(itemId).orElseThrow();
        assertEquals("READY", detail.indexStatus());
        assertEquals(1, detail.chunkCount());

        store.deleteBatch(List.of(itemId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM askdata_knowledge_chunks WHERE item_id=?", Integer.class, itemId));
        assertDoesNotThrow(() -> dirs.delete(rootChild));
    }

    @Test
    void enforcesDirectoryDuplicatePreventionRenameSortAndCycleDetection() {
        var jdbc = initDb();
        var tx = new DataSourceTransactionManager(jdbc.getDataSource());
        var dirs = new AskDataKnowledgeDirStore(jdbc, tx);

        long rootA = dirs.create("财务指标", null, 1L);
        long rootB = dirs.create("营销域", null, 1L);
        assertThrows(IllegalStateException.class, () -> dirs.create("财务指标", null, 1L));
        assertThrows(IllegalStateException.class, () -> dirs.create(" 财务指标 ", null, 1L));

        long childA1 = dirs.create("应收账款", rootA, 1L);
        assertThrows(IllegalStateException.class, () -> dirs.create("应收账款", rootA, 1L));
        // Same name under a different parent is allowed
        long childB1 = dirs.create("应收账款", rootB, 1L);
        long childB2 = dirs.create("线索管理", rootB, 1L);

        // Rename & duplicate check on rename
        assertThrows(IllegalStateException.class, () -> dirs.rename(rootB, "财务指标"));
        dirs.rename(rootB, "营销主题");
        assertTrue(dirs.list().stream().anyMatch(d -> d.id() == rootB && "营销主题".equals(d.name())));

        // Delete directory with child directory fails
        assertThrows(IllegalStateException.class, () -> dirs.delete(rootA));

        // Sort: cycle detection (rootA -> childA1)
        assertThrows(IllegalStateException.class, () -> dirs.sort(List.of(
                new DirSortItem(rootA, childA1, 0),
                new DirSortItem(childA1, rootA, 0),
                new DirSortItem(rootB, null, 1),
                new DirSortItem(childB1, rootB, 0),
                new DirSortItem(childB2, rootB, 1)
        )));

        // Sort: sibling duplicate across moved child is rejected
        assertThrows(IllegalStateException.class, () -> dirs.sort(List.of(
                new DirSortItem(rootB, null, 0),
                new DirSortItem(rootA, null, 1),
                new DirSortItem(childA1, rootA, 0),
                new DirSortItem(childB1, rootA, 1),
                new DirSortItem(childB2, rootB, 0)
        )));

        // Valid sort: move childB2 under rootA and reorder roots
        dirs.sort(List.of(
                new DirSortItem(rootB, null, 0),
                new DirSortItem(rootA, null, 1),
                new DirSortItem(childA1, rootA, 0),
                new DirSortItem(childB2, rootA, 1),
                new DirSortItem(childB1, rootB, 0)
        ));
        var subtree = dirs.collectSubtreeIds(rootA);
        assertTrue(subtree.containsAll(List.of(rootA, childA1, childB2)));
        assertFalse(subtree.contains(rootB));
    }

    @Test
    void buildsIndexableTextsForAllItemTypes() {
        var jdbc = initDb();
        var tx = new DataSourceTransactionManager(jdbc.getDataSource());
        var store = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());

        long termId = store.create(new SaveKnowledgeRequest(
                null, "TERM", "DAU", "每日活跃独立访客数", List.of("日活", "日活跃用户"),
                null, "GLOBAL", null, null, null, null, null, true), 1L);
        var termTexts = store.buildIndexableTexts(store.find(termId).orElseThrow());
        assertEquals(1, termTexts.size());
        assertTrue(termTexts.get(0).contains("DAU"));
        assertTrue(termTexts.get(0).contains("日活"));
        assertTrue(termTexts.get(0).contains("每日活跃独立访客数"));

        long sqlId = store.create(new SaveKnowledgeRequest(
                null, "SQL_EXAMPLE", "近7天GMV趋势", "统计最近7天每天支付成交总额", List.of("周GMV"),
                "SELECT dt, SUM(pay_amount) FROM dwd_orders GROUP BY dt", "BI_DATASET", 10L, "订单主题",
                null, null, "LOG_PROMOTED", true), 1L);
        var sqlTexts = store.buildIndexableTexts(store.find(sqlId).orElseThrow());
        assertEquals(1, sqlTexts.size());
        assertTrue(sqlTexts.get(0).contains("近7天GMV趋势"));
        assertTrue(sqlTexts.get(0).contains("SELECT dt, SUM(pay_amount)"));

        long ruleId = store.create(new SaveKnowledgeRequest(
                null, "RULE", "剔除测试账号", "所有订单指标统计默认过滤 is_test = 0", List.of(),
                "is_test = 0", "DATA_SOURCE", 20L, "生产数仓", null, null, "MANUAL", true), 1L);
        var ruleTexts = store.buildIndexableTexts(store.find(ruleId).orElseThrow());
        assertEquals(1, ruleTexts.size());
        assertTrue(ruleTexts.get(0).contains("剔除测试账号"));
        assertTrue(ruleTexts.get(0).contains("is_test = 0"));

        String docContent = "# 口径手册\n\n" + "有效订单口径需排除退款订单与测试账号订单。\n".repeat(25);
        long docId = store.create(new SaveKnowledgeRequest(
                null, "DOCUMENT", "订单口径规范", docContent, List.of(),
                null, "GLOBAL", null, null, 200, 40, "DOC_IMPORT", true), 1L);
        var docTexts = store.buildIndexableTexts(store.find(docId).orElseThrow());
        assertTrue(docTexts.size() >= 2);
    }

    @Test
    void filtersKnowledgeItemsBySubtreeTypeScopeStatusEnabledKeywordAndPaginates() {
        var jdbc = initDb();
        var tx = new DataSourceTransactionManager(jdbc.getDataSource());
        var dirs = new AskDataKnowledgeDirStore(jdbc, tx);
        var store = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());

        long rootDir = dirs.create("交易域", null, 1L);
        long childDir = dirs.create("支付指标", rootDir, 1L);
        long otherDir = dirs.create("用户域", null, 1L);

        long id1 = store.create(new SaveKnowledgeRequest(
                rootDir, "TERM", "支付金额", "实付金额汇总", List.of("GMV"),
                null, "GLOBAL", null, null, 500, 80, "MANUAL", true), 1L);
        long id2 = store.create(new SaveKnowledgeRequest(
                childDir, "SQL_EXAMPLE", "分渠道支付统计", "按渠道统计支付金额", List.of(),
                "SELECT channel, SUM(pay_amount) FROM orders GROUP BY channel",
                "BI_DATASET", 5L, "支付数据集", 500, 80, "MANUAL", true), 1L);
        long id3 = store.create(new SaveKnowledgeRequest(
                otherDir, "RULE", "新客定义", "首次下单时间在统计周期内", List.of(),
                null, "DATA_SOURCE", 8L, "CRM库", 500, 80, "MANUAL", false), 1L);

        store.replaceChunks(id2, List.of(
                new ChunkDraft(0, "分渠道支付统计 SELECT channel", 10, 1L, 2, List.of(0.5, 0.5))
        ), 1L, "READY", null);
        store.updateIndexStatus(id3, "FAILED", "模型超时");

        // Subtree filtering on rootDir returns id1 & id2 (not id3)
        var subtreePage = store.list(rootDir, null, null, null, null, null, 1, 10);
        assertEquals(2L, subtreePage.total());
        assertEquals(List.of(id2, id1), subtreePage.items().stream().map(KnowledgeItem::id).toList());

        // Filter by itemType & indexStatus & scopeType
        assertEquals(1L, store.list(rootDir, "SQL_EXAMPLE", "BI_DATASET", "READY", true, null, 1, 10).total());
        assertEquals(1L, store.list(null, null, "DATA_SOURCE", "FAILED", false, "新客", 1, 10).total());

        // Keyword matching synonyms / content / title
        assertEquals(1L, store.list(null, null, null, null, null, "GMV", 1, 10).total());

        // Pagination
        var page1 = store.list(null, null, null, null, null, null, 1, 2);
        assertEquals(3L, page1.total());
        assertEquals(2, page1.items().size());
        var page2 = store.list(null, null, null, null, null, null, 2, 2);
        assertEquals(3L, page2.total());
        assertEquals(1, page2.items().size());

        // Enabled toggle, stored chunks & enabled IDs
        assertEquals(List.of(id1, id2), store.listAllEnabledIds());
        store.setEnabled(id1, false);
        assertEquals(List.of(id2), store.listAllEnabledIds());
        var storedChunks = store.listAllStoredChunks();
        assertEquals(1, storedChunks.size());
        assertEquals(id2, storedChunks.get(0).itemId());
        assertTrue(storedChunks.get(0).itemEnabled());
    }
}
