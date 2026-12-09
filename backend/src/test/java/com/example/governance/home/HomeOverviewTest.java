package com.example.governance.home;

import static org.junit.jupiter.api.Assertions.*;

import com.example.governance.organization.OrganizationService;
import com.example.governance.security.PermissionCatalog;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class HomeOverviewTest {
    private record Fixture(JdbcTemplate jdbc, OrganizationService org, HomeOverviewService home) {}

    private Fixture fixture() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'默认部门')");
        var org = new OrganizationService(jdbc, new DataSourceTransactionManager(db), new BCryptPasswordEncoder());
        var home = new HomeOverviewService(jdbc);
        return new Fixture(jdbc, org, home);
    }

    private void grantUser(Fixture f, long userId, String username, long roleId, Set<String> permissions) {
        f.jdbc.update(
                "INSERT INTO users(id,username,nickname,password_hash,department_id,enabled,deleted,security_version) "
                        + "VALUES (?,?,?,?,1,TRUE,FALSE,?)",
                userId, username, username + "昵称", "hash", UUID.randomUUID().toString());
        f.jdbc.update(
                "INSERT INTO roles(id,name,role_key,enabled) VALUES (?,?,?,TRUE)",
                roleId, username + "-role", "role_" + roleId);
        f.jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (?,?)", userId, roleId);
        for (String p : permissions) {
            f.jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES (?,?)", roleId, p);
        }
    }

    @Test
    void homeMenuIsFirstForPermittedUsersAndRespectsVisibility() {
        var f = fixture();
        Integer count = f.jdbc.queryForObject(
                "SELECT COUNT(*) FROM menus WHERE component='home' AND parent_id IS NULL AND sort_order=1",
                Integer.class);
        assertEquals(1, count);

        grantUser(f, 10, "admin_user", 10, PermissionCatalog.codes());
        List<OrganizationService.Menu> nav = f.org.navigation("admin_user");
        assertFalse(nav.isEmpty());
        assertEquals("home", nav.get(0).component());
        assertEquals("首页", nav.get(0).name());

        f.jdbc.update("UPDATE menus SET visible=FALSE WHERE component='home'");
        List<OrganizationService.Menu> hiddenNav = f.org.navigation("admin_user");
        assertTrue(hiddenNav.stream().noneMatch(m -> "home".equals(m.component())));
    }

    @Test
    void emptyDatabaseReturnsZeroCountsAndFullTrendBuckets() {
        var f = fixture();
        grantUser(f, 10, "admin_user", 10, PermissionCatalog.codes());

        var res7 = f.home.overview("admin_user", 7);
        assertEquals(7, res7.days());
        assertEquals("admin_user", res7.user().username());
        assertEquals(List.of("assets", "processing", "realtime", "services", "bi", "askdata", "system"), res7.allowedModules());
        assertEquals(0L, res7.assets().dataSources());
        assertEquals(7, res7.processing().trend().size());
        assertNull(res7.processing().successRate());
        assertEquals(7, res7.services().trend().size());
        assertEquals(7, res7.askdata().trend().size());
        assertTrue(res7.attentionItems().isEmpty());

        var res30 = f.home.overview("admin_user", 30);
        assertEquals(30, res30.days());
        assertEquals(30, res30.processing().trend().size());
        assertEquals(30, res30.services().trend().size());
        assertEquals(30, res30.askdata().trend().size());
    }

    @Test
    void aggregatesPopulatedModuleMetricsAndEnforcesPermissionTrimming() {
        var f = fixture();
        grantUser(f, 10, "admin_user", 10, PermissionCatalog.codes());
        grantUser(f, 11, "bi_analyst", 11, Set.of("bi.dashboard.read"));
        grantUser(f, 12, "sys_no_audit", 12, Set.of("system.user.read"));

        // Seed data sources & drivers & dictionary & objects
        f.jdbc.update(
                "INSERT INTO data_sources(id,name,source_type,host,port,database_name,username,password_cipher,version_profile,extra_options) "
                        + "VALUES (1,'ds-mysql','MYSQL','127.0.0.1',3306,'db1','root','enc','MYSQL:8.x','{}'),"
                        + "(2,'ds-pg','POSTGRESQL','127.0.0.1',5432,'db2','pg','enc','POSTGRESQL:general','{}')");
        f.jdbc.update("INSERT INTO dictionary_directories(id,parent_id,name,sort_order) VALUES (1,NULL,'默认',1)");
        f.jdbc.update("INSERT INTO dictionary_entries(id,directory_id,code,name,meaning,data_type) VALUES (1,1,'status','状态','业务状态','VARCHAR')");
        f.jdbc.update("INSERT INTO object_directories(id,parent_id,name,sort_order) VALUES (1,NULL,'默认',1)");
        f.jdbc.update(
                "INSERT INTO data_objects(id,directory_id,source_id,table_name,object_type,identity_hash,display_name) "
                        + "VALUES (1,1,1,'orders','TABLE','h1','订单表')");

        // Seed processing task & runs (1 success, 1 failed)
        f.jdbc.update("INSERT INTO task_directories(id,parent_id,name,sort_order) VALUES (1,NULL,'订单域',1)");
        f.jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version,directory_id) VALUES (1,'订单同步','ORCH',1,1)");
        f.jdbc.update("INSERT INTO processing_task_versions(task_id,version,configuration) VALUES (1,1,'{}')");
        Timestamp now = Timestamp.from(Instant.now());
        f.jdbc.update(
                "INSERT INTO task_runs(id,task_id,task_version,business_date,state,created_at,started_at,finished_at,error_message) "
                        + "VALUES (1,1,1,?,'SUCCEEDED',?,?,?,NULL),(2,1,1,?,'FAILED',?,?,?,'主键冲突')",
                java.sql.Date.valueOf(LocalDate.now()), now, now, now,
                java.sql.Date.valueOf(LocalDate.now()), now, now, now);

        // Seed realtime job with error
        f.jdbc.update(
                "INSERT INTO realtime_jobs(id,name,source_id,target_id,config,interval_seconds,state,next_poll_epoch,processed,last_error) "
                        + "VALUES (1,'会员同步',1,2,'{}',10,'ERROR',0,120,'连接超时')");

        // Seed object service & invocation
        f.jdbc.update(
                "INSERT INTO object_services(id,name,owner_id,draft_json,draft_revision,published_version,state) "
                        + "VALUES (1,'客户查询',10,'{}',1,1,'PUBLISHED'),(2,'草稿服务',10,'{}',1,NULL,'DRAFT')");
        f.jdbc.update(
                "INSERT INTO object_service_versions(service_id,version,method,path,definition_json,credential_revision,created_by) "
                        + "VALUES (1,1,'GET','/api/data-service/customer','{}',1,10)");
        f.jdbc.update("INSERT INTO service_spaces(id,name) VALUES (1,'默认空间')");
        f.jdbc.update(
                "INSERT INTO service_space_keys(id,space_id,name,token_hash) VALUES (1,1,'k1','hash1')");
        f.jdbc.update(
                "INSERT INTO object_service_invocations(id,service_id,version,space_id,key_id,request_id,started_at,duration_ms,outcome) "
                        + "VALUES (1,1,1,1,1,'req-1',?,25,'SUCCESS')",
                now);

        // Seed BI dataset & draft dashboard
        f.jdbc.update("INSERT INTO bi_dataset_groups(id,parent_id,name,node_type,owner_id) VALUES (1,NULL,'ds','DATASET',10)");
        f.jdbc.update("INSERT INTO bi_datasets(id,group_id,name,mode,union_json,sql_params_json,created_by) VALUES (1,1,'订单数据集','SINGLE_SOURCE','{}','[]',10)");
        f.jdbc.update("INSERT INTO bi_dashboard_groups(id,parent_id,name,node_type,owner_id) VALUES (1,NULL,'dash','DASHBOARD',10)");
        f.jdbc.update("INSERT INTO bi_dashboards(id,group_id,name,status,canvas_style_json,layout_json,created_by) VALUES (1,1,'经营看板','DRAFT','{}','[]',10)");

        // Seed AskData session & message & pending knowledge
        f.jdbc.update("INSERT INTO askdata_models(id,name,model_type,provider_preset,base_url,model_name,enabled) VALUES (1,'qwen','CHAT','OPENAI','http://localhost','qwen',TRUE)");
        f.jdbc.update("INSERT INTO askdata_knowledge_items(id,item_type,title,content,index_status,enabled) VALUES (1,'TERM','GMV','成交额','PENDING',TRUE)");
        f.jdbc.update("INSERT INTO askdata_sessions(id,title,target_type,target_id,user_id) VALUES (1,'测试会话','BI_DATASET',1,10)");
        f.jdbc.update("INSERT INTO askdata_messages(id,session_id,user_id,username,target_type,target_id,target_name,question,status) VALUES (1,1,10,'admin_user','BI_DATASET',1,'订单数据集','昨日订单数','SUCCESS')");

        // Seed audit event
        f.jdbc.update("INSERT INTO audit_events(id,actor_id,occurred_at,action,object_type,object_id,result) VALUES (1,10,?,'service.publish','service','1','SUCCESS')", now);

        var adminView = f.home.overview("admin_user", 7);
        assertEquals(2L, adminView.assets().dataSources());
        assertEquals(1L, adminView.assets().dictionaries());
        assertEquals(1L, adminView.assets().dataObjects());
        assertEquals(2L, adminView.processing().runsInRange());
        assertEquals(50.0, adminView.processing().successRate());
        assertEquals(1L, adminView.realtime().errorJobs());
        assertEquals(2L, adminView.services().totalServices());
        assertEquals(1L, adminView.services().callsInRange());
        assertEquals(25L, adminView.services().avgLatencyMs());
        assertEquals(1L, adminView.bi().dashboards());
        assertEquals(1L, adminView.askdata().queriesInRange());
        assertEquals(1L, adminView.askdata().pendingKnowledgeItems());
        assertTrue(adminView.system().canReadAudit());
        assertEquals(1, adminView.system().recentAudits().size());
        assertEquals("发布数据服务", adminView.system().recentAudits().get(0).actionLabel());
        assertEquals("数据服务", adminView.system().recentAudits().get(0).objectTypeLabel());
        assertEquals("成功", adminView.system().recentAudits().get(0).resultLabel());
        assertTrue(adminView.attentionItems().size() >= 4);

        // Restricted BI user sees only BI module
        var biView = f.home.overview("bi_analyst", 7);
        assertEquals(List.of("bi"), biView.allowedModules());
        assertNotNull(biView.bi());
        assertNull(biView.assets());
        assertNull(biView.processing());
        assertNull(biView.realtime());
        assertNull(biView.services());
        assertNull(biView.askdata());
        assertNull(biView.system());
        assertTrue(biView.attentionItems().stream().allMatch(item -> "bi".equals(item.module())));

        // System user without audit.read cannot see audit events
        var sysNoAuditView = f.home.overview("sys_no_audit", 7);
        assertEquals(List.of("system"), sysNoAuditView.allowedModules());
        assertNotNull(sysNoAuditView.system());
        assertFalse(sysNoAuditView.system().canReadAudit());
        assertTrue(sysNoAuditView.system().recentAudits().isEmpty());
    }
}
