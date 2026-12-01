package com.example.governance.serviceapi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.assets.driver.ConnectionFactory;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.query.QueryLimits;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ObjectServiceQueryTest {
    @Test void projectsOnlySelectedColumnsBindsValuesAndRejectsDriftAndUnverifiedSql() throws Exception {
        var metaDb = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(metaDb).load().migrate();
        var jdbc = new JdbcTemplate(metaDb);
        var tx = new DataSourceTransactionManager(metaDb);

        var bizDb = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var bizJdbc = new JdbcTemplate(bizDb);
        bizJdbc.execute("CREATE SCHEMA \"crm\"");
        bizJdbc.execute("CREATE TABLE \"crm\".\"customer\" (\"customer_id\" VARCHAR(64), \"customer_name\" VARCHAR(64), \"phone\" VARCHAR(64))");
        bizJdbc.update("INSERT INTO \"crm\".\"customer\" VALUES ('1001','张三','13800138000')");
        bizJdbc.update("INSERT INTO \"crm\".\"customer\" VALUES ('1002','李四','13900139000')");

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
        var execProvider = mock(ExecutionDataSourceProvider.class);
        var metadata = new ObjectMetadata(sources, execProvider);

        var identity = new ObjectStore.Identity(sourceId, catalog, "crm", "customer", "TABLE");
        List<ObjectStore.Field> fields;
        try (var conn = bizDb.getConnection()) {
            fields = metadata.columns(conn, identity).stream()
                    .map(c -> new ObjectStore.Field(c.ordinal(), c.name(), c.type(), c.length(), c.scale(), c.nullable(), c.primaryKey(), c.remarks()))
                    .toList();
        }
        long objectId = objects.register(dirId, identity, "客户表", "", fields);

        var credStore = new ServiceCredentialStore(jdbc, tx, cipher, sources, factory);
        credStore.put(sourceId, "ro_user", "ro_pass");
        credStore.attest(sourceId, 1L, 1L);

        var limits = new QueryLimits(4, 10, 500);
        var dialectSupport = new SqlDialectSupport();
        var validator = new ServiceDefinitionValidator(jdbc, sources, objects, metadata, credStore, dialectSupport, limits);
        var defStore = new ServiceDefinitionStore(jdbc, tx, new ObjectMapper(), validator::validateDraft, validator::validatePublish);
        var executor = new ServiceQueryExecutor(sources, objects, metadata, credStore, dialectSupport, limits);

        var draftInput = new ServiceDraftInput(
                "客户查询", "只查公开列", "GET", "crm/customer", "OBJECT", sourceId,
                List.of(objectId),
                List.of("customer_id", "customer_name"),
                List.of(new ServiceInput.Parameter("customerId", "STRING", true)),
                List.of(new ServiceDefinition.Condition("customer_id", "EQ", "customerId")),
                List.of(new ServiceDefinition.Sort("customer_id", "ASC")),
                null, 50);

        long serviceId = defStore.create(1L, validator.buildDefinition(draftInput, false));
        long version = defStore.publish(serviceId, 1L, 1L);
        ServiceDefinition published = defStore.version(serviceId, version);

        var ok = executor.execute(published, ServiceInput.parse(published.parameters(), Map.of("customerId", "1001"), published.maxPageSize()));
        assertEquals(1L, ok.total());
        assertEquals(1, ok.data().size());
        assertEquals("张三", ok.data().get(0).get("customer_name"));
        assertFalse(ok.data().get(0).containsKey("phone"));

        var attack = executor.execute(published, ServiceInput.parse(published.parameters(), Map.of("customerId", "x' OR 1=1 --"), published.maxPageSize()));
        assertEquals(0L, attack.total());
        assertTrue(attack.data().isEmpty());

        // SQL draft is editable when unverified, but publish fails with SQL_DIALECT_UNVERIFIED
        var sqlDraft = new ServiceDraftInput(
                "客户SQL", "", "POST", "crm/customer-sql", "SQL", sourceId,
                List.of(objectId), List.of(),
                List.of(new ServiceInput.Parameter("customerId", "STRING", true)),
                List.of(), List.of(),
                "SELECT c.customer_id, c.customer_name FROM crm.customer c WHERE c.customer_id = :customerId",
                50);
        long sqlSvc = defStore.create(1L, validator.buildDefinition(sqlDraft, false));
        assertThrows(SqlDialectSupport.SqlDialectUnverifiedException.class, () -> defStore.publish(sqlSvc, 1L, 1L));

        // Physical DDL drift after publish rejects execution
        bizJdbc.execute("ALTER TABLE \"crm\".\"customer\" ALTER COLUMN \"customer_name\" VARCHAR(120)");
        assertThrows(ServiceQueryExecutor.MetadataDriftException.class, () ->
                executor.execute(published, ServiceInput.parse(published.parameters(), Map.of("customerId", "1001"), published.maxPageSize())));
    }
}
