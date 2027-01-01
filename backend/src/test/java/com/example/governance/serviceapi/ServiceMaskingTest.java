package com.example.governance.serviceapi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.assets.driver.ConnectionFactory;
import com.example.governance.dataobject.ClassificationLevel;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.MaskingStrategy;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.query.QueryLimits;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** 数据服务链路结果层脱敏：无明文权限默认脱敏，含 data.mask.view_plaintext 放行明文，未匹配列原样。 */
class ServiceMaskingTest {
    @AfterEach void clearSecurity() { SecurityContextHolder.clearContext(); }

    private record Ctx(
            ServiceQueryExecutor executor,
            ServiceDefinitionStore defStore,
            ServiceDefinitionValidator validator,
            ObjectStore objects,
            long sourceId,
            long objectId) {}

    private Ctx harness(SqlDialectSupport dialectSupport) throws Exception {
        var metaDb = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(metaDb).load().migrate();
        var jdbc = new JdbcTemplate(metaDb);
        var tx = new DataSourceTransactionManager(metaDb);

        var bizDb = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var bizJdbc = new JdbcTemplate(bizDb);
        bizJdbc.execute("CREATE SCHEMA \"crm\"");
        bizJdbc.execute("CREATE TABLE \"crm\".\"customer\" (\"customer_id\" VARCHAR(64), \"customer_name\" VARCHAR(64), \"phone\" VARCHAR(64))");
        bizJdbc.update("INSERT INTO \"crm\".\"customer\" VALUES ('1001','张三','13800138000')");

        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'owner','hash',1,TRUE,'v')");
        var cipher = new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var sources = new DataSourceStore(jdbc, cipher);
        String catalog;
        try (var conn = bizDb.getConnection()) { catalog = conn.getCatalog(); }
        long sourceId = sources.create(new DataSourceDefinition("pg", "POSTGRESQL:16", "localhost", 5432, catalog, "writer"), "pw");
        var objects = new ObjectStore(jdbc);
        long dirId = objects.createDirectory("客户域", null);

        var factory = mock(ConnectionFactory.class);
        when(factory.open(any(), anyString())).thenAnswer(inv -> bizDb.getConnection());
        var execProvider = new ExecutionDataSourceProvider(sources, factory);
        var metadata = new ObjectMetadata(sources, execProvider);

        var identity = new ObjectStore.Identity(sourceId, catalog, "crm", "customer", "TABLE");
        List<ObjectStore.Field> fields;
        try (var conn = bizDb.getConnection()) {
            fields = metadata.columns(conn, identity).stream()
                    .map(c -> new ObjectStore.Field(c.ordinal(), c.name(), c.type(), c.length(), c.scale(), c.nullable(), c.primaryKey(), c.remarks()))
                    .toList();
        }
        long objectId = objects.register(dirId, identity, "客户表", "", fields);
        objects.saveFieldClassification(objectId, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK);

        var limits = new QueryLimits(4, 10, 500);
        var validator = new ServiceDefinitionValidator(jdbc, sources, objects, metadata, execProvider, dialectSupport, limits);
        var defStore = new ServiceDefinitionStore(jdbc, tx, new ObjectMapper(), validator::validateDraft, validator::validatePublish);
        var executor = new ServiceQueryExecutor(sources, objects, metadata, execProvider, dialectSupport, limits, new DataMaskingService());
        return new Ctx(executor, defStore, validator, objects, sourceId, objectId);
    }

    private void loginAs(String... permissions) {
        var authorities = java.util.Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken("tester", "n/a", authorities));
    }

    @Test void masksPhoneWithoutPlaintextPermissionOnObjectMode() throws Exception {
        var ctx = harness(new SqlDialectSupport());
        var draftInput = new ServiceDraftInput(
                "客户查询", "含手机号", "GET", "crm/customer", "OBJECT", ctx.sourceId(),
                List.of(ctx.objectId()),
                List.of("customer_id", "customer_name", "phone"),
                List.of(new ServiceInput.Parameter("customerId", "STRING", true)),
                List.of(new ServiceDefinition.Condition("customer_id", "EQ", "customerId")),
                List.of(new ServiceDefinition.Sort("customer_id", "ASC")),
                null, 50);
        long serviceId = ctx.defStore().create(1L, ctx.validator().buildDefinition(draftInput, false));
        ctx.defStore().publish(serviceId, 1L, 1L);
        ServiceDefinition published = ctx.defStore().version(serviceId, 1L);

        loginAs("datasource.object.read");
        var result = ctx.executor().execute(published, ServiceInput.parse(published.parameters(), Map.of("customerId", "1001"), published.maxPageSize()));
        assertEquals(1, result.data().size());
        assertEquals("1****0", result.data().get(0).get("phone"));
        assertEquals("张三", result.data().get(0).get("customer_name"));
    }

    @Test void returnsPlaintextWithViewPlaintextPermissionOnObjectMode() throws Exception {
        var ctx = harness(new SqlDialectSupport());
        var draftInput = new ServiceDraftInput(
                "客户查询", "含手机号", "GET", "crm/customer", "OBJECT", ctx.sourceId(),
                List.of(ctx.objectId()),
                List.of("customer_id", "customer_name", "phone"),
                List.of(new ServiceInput.Parameter("customerId", "STRING", true)),
                List.of(new ServiceDefinition.Condition("customer_id", "EQ", "customerId")),
                List.of(new ServiceDefinition.Sort("customer_id", "ASC")),
                null, 50);
        long serviceId = ctx.defStore().create(1L, ctx.validator().buildDefinition(draftInput, false));
        ctx.defStore().publish(serviceId, 1L, 1L);
        ServiceDefinition published = ctx.defStore().version(serviceId, 1L);

        loginAs("data.mask.view_plaintext");
        var result = ctx.executor().execute(published, ServiceInput.parse(published.parameters(), Map.of("customerId", "1001"), published.maxPageSize()));
        assertEquals("13800138000", result.data().get(0).get("phone"));
    }

    @Test void masksSqlModeByCaseInsensitiveOutputColumnAndLeavesUnmatchedAliasUntouched() throws Exception {
        var ctx = harness(new SqlDialectSupport(List.of("POSTGRESQL")));
        var draftInput = new ServiceDraftInput(
                "客户SQL", "", "POST", "crm/customer-sql", "SQL", ctx.sourceId(),
                List.of(ctx.objectId()), List.of(),
                List.of(new ServiceInput.Parameter("customerId", "STRING", true)),
                List.of(), List.of(),
                "SELECT c.\"customer_id\" AS CID, c.\"customer_name\" AS NAME_, c.\"phone\" AS PHONE "
                        + "FROM \"crm\".\"customer\" c WHERE c.\"customer_id\" = :customerId",
                50);
        long serviceId = ctx.defStore().create(1L, ctx.validator().buildDefinition(draftInput, false));
        ctx.defStore().publish(serviceId, 1L, 1L);
        ServiceDefinition published = ctx.defStore().version(serviceId, 1L);

        loginAs("datasource.object.read");
        var result = ctx.executor().execute(published, ServiceInput.parse(published.parameters(), Map.of("customerId", "1001"), published.maxPageSize()));
        assertEquals(1, result.data().size());
        assertEquals("1****0", result.data().get(0).get("PHONE"));
        assertEquals("1001", result.data().get(0).get("CID"));
        assertEquals("张三", result.data().get(0).get("NAME_"));
    }
}
