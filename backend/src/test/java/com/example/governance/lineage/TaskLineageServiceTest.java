package com.example.governance.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.governance.dataobject.ObjectStore;
import com.example.governance.workflow.OrchFixtures;
import com.example.governance.workflow.TaskVersionStore;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class TaskLineageServiceTest {
    private JdbcTemplate jdbc;
    private ObjectStore objects;
    private TaskLineageStore lineageStore;
    private TaskLineageService lineageService;
    private TaskVersionStore tasks;
    private LineageController controller;

    @BeforeEach void setUp() {
        var db = OrchFixtures.h2();
        jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9101,'源库','MYSQL','MYSQL:8.x','localhost',3306,'test','u','c')");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9102,'目标库','MYSQL','MYSQL:8.x','localhost',3306,'test','u','c')");
        objects = new ObjectStore(jdbc);
        lineageStore = new TaskLineageStore(jdbc);
        lineageService = new TaskLineageService(jdbc, lineageStore);
        tasks = new TaskVersionStore(jdbc, new DataSourceTransactionManager(db), lineageService);
        controller = new LineageController(objects, lineageStore);
    }

    private String syncDefinition(String mappings) {
        return """
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":9101,"readMode":"TABLE","table":"t_order"}},
                  {"id":"n_map","component":"transform.field-map","name":"映射","enabled":true,"config":{"mappings":%s}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":9102,"table":"t_customer","writeMode":"APPEND"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_map"},{"id":"e2","from":"n_map","to":"n_sink"}]}""".formatted(mappings);
    }

    @Test
    void publishingTaskGeneratesLineageAndQueriesBothDirections() {
        long dir = objects.createDirectory("血缘测试", null);
        long orderId = objects.register(dir, new ObjectStore.Identity(9101, "", "", "t_order", "TABLE"), "订单表", "",
                List.of(new ObjectStore.Field(1, "order_id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "customer_phone", "VARCHAR", 32, null, "YES", "NO", null)));
        long customerId = objects.register(dir, new ObjectStore.Identity(9102, "", "", "t_customer", "TABLE"), "客户表", "",
                List.of(new ObjectStore.Field(1, "id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "phone", "VARCHAR", 32, null, "YES", "NO", null)));
        long taskId = OrchFixtures.published(tasks, "客户信息同步",
                syncDefinition("[{\"from\":\"order_id\",\"to\":\"id\",\"targetType\":\"INTEGER\"},{\"from\":\"customer_phone\",\"to\":\"phone\",\"targetType\":\"STRING\"}]"));

        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM task_field_lineage WHERE task_id=?", Integer.class, taskId));

        var customerView = controller.objectLineage(customerId);
        assertEquals("客户表", customerView.objectName());
        assertEquals(2, customerView.upstream().size());
        var phone = customerView.upstream().stream().filter(u -> "phone".equals(u.field())).findFirst().orElseThrow();
        assertEquals("customer_phone", phone.sourceField());
        assertEquals("t_order", phone.sourceTable());
        assertEquals(9101, phone.sourceSourceId());
        assertEquals("源库", phone.sourceSourceName());
        assertEquals(orderId, phone.sourceObjectId());
        assertEquals("订单表", phone.sourceObjectName());
        assertEquals(taskId, phone.taskId());
        assertEquals("客户信息同步", phone.taskName());
        assertEquals(1, phone.taskVersion());
        assertEquals("RENAME", phone.transformKind());
        assertTrue(phone.detail().contains("customer_phone → phone"), phone.detail());
        assertTrue(phone.resolved());

        var orderView = controller.objectLineage(orderId);
        assertTrue(orderView.upstream().isEmpty());
        assertEquals(2, orderView.downstream().size());
        var down = orderView.downstream().stream().filter(d -> "customer_phone".equals(d.field())).findFirst().orElseThrow();
        assertEquals("t_customer", down.targetTable());
        assertEquals("phone", down.targetField());
        assertEquals(customerId, down.targetObjectId());
        assertEquals("客户表", down.targetObjectName());
        assertEquals("客户信息同步", down.taskName());

        var taskView = controller.taskLineage(taskId);
        assertEquals("客户信息同步", taskView.taskName());
        assertEquals(1, taskView.version());
        assertEquals(2, taskView.edges().size());
        var edge = taskView.edges().stream().filter(e -> "phone".equals(e.targetField())).findFirst().orElseThrow();
        assertEquals("t_order", edge.sourceTable());
        assertEquals("customer_phone", edge.sourceField());
        assertEquals("源库", edge.sourceSourceName());
        assertEquals("目标库", edge.targetSourceName());
    }

    @Test
    void republishingReplacesLineageAndDeletingTaskClearsIt() {
        long dir = objects.createDirectory("血缘替换", null);
        long customerId = objects.register(dir, new ObjectStore.Identity(9102, "", "", "t_customer", "TABLE"), "客户表", "",
                List.of(new ObjectStore.Field(1, "id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "phone", "VARCHAR", 32, null, "YES", "NO", null)));
        long taskId = tasks.create("客户信息同步", "ORCH", syncDefinition("[{\"from\":\"order_id\",\"to\":\"id\",\"targetType\":\"INTEGER\"},{\"from\":\"customer_phone\",\"to\":\"phone\",\"targetType\":\"STRING\"}]"));
        tasks.addVersion(taskId, syncDefinition("[{\"from\":\"order_id\",\"to\":\"id\",\"targetType\":\"INTEGER\"},{\"from\":\"customer_phone\",\"to\":\"phone\",\"targetType\":\"STRING\"}]"), "v1", "tester");
        assertEquals(2, controller.objectLineage(customerId).upstream().size());
        tasks.addVersion(taskId, syncDefinition("[{\"from\":\"order_id\",\"to\":\"id\",\"targetType\":\"INTEGER\"}]"), "v2", "tester");
        var view = controller.objectLineage(customerId);
        assertEquals(1, view.upstream().size());
        assertEquals("id", view.upstream().get(0).field());
        assertEquals(2, view.upstream().get(0).taskVersion());
        assertEquals("RENAME", view.upstream().get(0).transformKind());
        assertTrue(view.upstream().get(0).detail().contains("order_id → id"), view.upstream().get(0).detail());
        tasks.delete(taskId);
        assertTrue(controller.objectLineage(customerId).upstream().isEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_field_lineage", Integer.class));
    }

    @Test
    void backfillRebuildsLineageForAlreadyPublishedTasks() {
        long dir = objects.createDirectory("血缘回填", null);
        long customerId = objects.register(dir, new ObjectStore.Identity(9102, "", "", "t_customer", "TABLE"), "客户表", "",
                List.of(new ObjectStore.Field(1, "id", "BIGINT", null, null, "NO", "YES", null)));
        var unlinked = new TaskVersionStore(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()));
        long taskId = OrchFixtures.published(unlinked, "客户信息同步", syncDefinition("[{\"from\":\"order_id\",\"to\":\"id\",\"targetType\":\"INTEGER\"}]"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_field_lineage", Integer.class));
        lineageService.backfill();
        var view = controller.objectLineage(customerId);
        assertEquals(1, view.upstream().size());
        assertEquals(taskId, view.upstream().get(0).taskId());
        assertEquals("id", view.upstream().get(0).field());
        assertNull(view.upstream().get(0).sourceObjectId());
    }
}
