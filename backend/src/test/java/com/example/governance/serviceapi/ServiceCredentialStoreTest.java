package com.example.governance.serviceapi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.driver.ConnectionFactory;
import java.sql.Connection;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ServiceCredentialStoreTest {
    @Test void storesEncryptedSecretAndUsesDedicatedIdentity() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE data_sources(id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE service_source_credentials(source_id BIGINT PRIMARY KEY REFERENCES data_sources(id),username VARCHAR(128) NOT NULL,password_cipher TEXT NOT NULL,revision BIGINT NOT NULL,attested_revision BIGINT,attested_definition_hash CHAR(64),attested_by BIGINT,attested_at TIMESTAMP,updated_at TIMESTAMP NOT NULL)");
        jdbc.update("INSERT INTO data_sources(id) VALUES (1)");
        var sources = mock(DataSourceStore.class);
        var factory = mock(ConnectionFactory.class);
        var connection = mock(Connection.class);
        var source = new DataSourceDefinition("orders", "MYSQL:8.x", "localhost", 3306, "orders", "writer");
        when(sources.find(1)).thenReturn(Optional.of(source));
        when(factory.open(any(), anyString())).thenReturn(connection);
        var cipher = new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var store = new ServiceCredentialStore(jdbc, new DataSourceTransactionManager(db), cipher, sources, factory);

        store.put(1, "reader", "sensitive-value");
        assertNotEquals("sensitive-value", jdbc.queryForObject("SELECT password_cipher FROM service_source_credentials WHERE source_id=1", String.class));
        assertEquals(1, store.view(1).orElseThrow().revision());
        assertFalse(store.view(1).orElseThrow().attested());
        assertThrows(IllegalStateException.class, () -> store.open(1));
        store.attest(1, 1, 42);
        assertSame(connection, store.open(1));
        verify(factory).open(argThat(d -> d.username().equals("reader") && d.database().equals("orders")), eq("sensitive-value"));

        store.put(1, "reader2", "new-value");
        assertEquals(2, store.view(1).orElseThrow().revision());
        assertThrows(IllegalStateException.class, () -> store.open(1));
        assertThrows(IllegalStateException.class, () -> store.attest(1, 1, 42));
        store.attest(1, 2, 42);
        var changed = new DataSourceDefinition("orders", "MYSQL:8.x", "other-host", 3306, "orders", "writer");
        when(sources.find(1)).thenReturn(Optional.of(changed));
        assertThrows(IllegalStateException.class, () -> store.open(1));
        when(sources.find(1)).thenReturn(Optional.of(source));
        store.delete(1);
        assertTrue(store.view(1).isEmpty());
        assertThrows(IllegalStateException.class, () -> store.open(1));
        assertThrows(IllegalArgumentException.class, () -> store.put(2, "reader", "password"));
    }
}
