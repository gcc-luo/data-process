package com.example.governance.mysql;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.sql.DriverManager;
import static org.junit.jupiter.api.Assertions.*;
@EnabledIfSystemProperty(named="governance.mysql.test", matches="true")
class MySqlMigrationTest {
    @Test void migratesAndEnforcesReferentialIntegrity() throws Exception {
        String url = System.getProperty("governance.mysql.url"), user = System.getProperty("governance.mysql.user"), password = System.getProperty("governance.mysql.password", "");
        var flyway = Flyway.configure().dataSource(url,user,password).locations("classpath:db/mysql").load();
        flyway.migrate();
        try (var c = DriverManager.getConnection(url,user,password); var st = c.createStatement()) {
            try (var rs = st.executeQuery("SELECT COUNT(*) FROM flyway_schema_history WHERE success=TRUE")) { assertTrue(rs.next()); assertTrue(rs.getInt(1) >= 23); }
            assertThrows(java.sql.SQLException.class, () -> st.execute("INSERT INTO processing_task_versions(task_id,version,configuration) VALUES (999999,1,'{}')"));
            var db = new org.springframework.jdbc.datasource.DriverManagerDataSource(url, user, password);
            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(db);
            var tx = new org.springframework.jdbc.datasource.DataSourceTransactionManager(db);
            var tasks = new com.example.governance.workflow.TaskVersionStore(jdbc, tx);
            long task = tasks.create("mysql task", "ORCH", "{}");
            int version = tasks.addVersion(task, "{}");
            assertEquals(1, version);
            jdbc.update("INSERT INTO audit_events(actor_id,occurred_at,action,object_type,object_id,result) VALUES (NULL,CURRENT_TIMESTAMP,'test.event','test','1','SUCCESS')");
            assertEquals("test.event", new com.example.governance.security.AuditLog(jdbc).list("test.event", null, 10).get(0).action());

        }
    }
}
