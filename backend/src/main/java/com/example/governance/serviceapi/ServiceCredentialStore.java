package com.example.governance.serviceapi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.driver.ConnectionFactory;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class ServiceCredentialStore {
    public record View(long sourceId, String username, long revision, boolean attested) {}
    private record Secret(String username, String cipher, String attestedDefinitionHash) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final CredentialCipher cipher;
    private final DataSourceStore sources;
    private final ConnectionFactory factory;

    public ServiceCredentialStore(JdbcTemplate jdbc, PlatformTransactionManager manager,
            CredentialCipher cipher, DataSourceStore sources, ConnectionFactory factory) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.cipher = cipher;
        this.sources = sources;
        this.factory = factory;
    }

    private void lockSource(long sourceId) {
        if (sourceId < 1 || jdbc.queryForList("SELECT id FROM data_sources WHERE id=? FOR UPDATE", Long.class, sourceId).isEmpty())
            throw new IllegalArgumentException("Unknown data source");
    }

    public void put(long sourceId, String username, String password) throws GeneralSecurityException {
        if (username == null || username.isBlank() || username.length() > 128 || password == null || password.isEmpty())
            throw new IllegalArgumentException("Invalid service credential");
        String encrypted = cipher.encrypt(password);
        tx.executeWithoutResult(status -> {
            lockSource(sourceId);
            int changed = jdbc.update("UPDATE service_source_credentials SET username=?,password_cipher=?,revision=revision+1,attested_revision=NULL,attested_definition_hash=NULL,attested_by=NULL,attested_at=NULL,updated_at=CURRENT_TIMESTAMP WHERE source_id=?", username, encrypted, sourceId);
            if (changed == 0) jdbc.update("INSERT INTO service_source_credentials(source_id,username,password_cipher,revision,updated_at) VALUES (?,?,?,1,CURRENT_TIMESTAMP)", sourceId, username, encrypted);
        });
    }

    public void delete(long sourceId) {
        tx.executeWithoutResult(status -> {
            lockSource(sourceId);
            jdbc.update("DELETE FROM service_source_credentials WHERE source_id=?", sourceId);
        });
    }

    public Optional<View> view(long sourceId) {
        var definition = sources.find(sourceId);
        return jdbc.query("SELECT source_id,username,revision,attested_revision,attested_definition_hash FROM service_source_credentials WHERE source_id=?",
            (rs, row) -> {
                Long attestedRevision = rs.getObject(4, Long.class);
                long revision = rs.getLong(3);
                boolean attested = attestedRevision != null && attestedRevision == revision && definition.isPresent()
                    && definitionHash(definition.get()).equals(rs.getString(5));
                return new View(rs.getLong(1), rs.getString(2), revision, attested);
            }, sourceId).stream().findFirst();
    }

    public void attest(long sourceId, long expectedRevision, long actorId) {
        if (actorId < 1 || expectedRevision < 1) throw new IllegalArgumentException("Invalid attestation");
        tx.executeWithoutResult(status -> {
            lockSource(sourceId);
            var original = sources.find(sourceId).orElseThrow(() -> new IllegalArgumentException("Unknown data source"));
            int changed = jdbc.update("UPDATE service_source_credentials SET attested_revision=revision,attested_definition_hash=?,attested_by=?,attested_at=CURRENT_TIMESTAMP WHERE source_id=? AND revision=?",
                definitionHash(original), actorId, sourceId, expectedRevision);
            if (changed != 1) throw new IllegalStateException("Credential configuration changed");
        });
    }

    private static String definitionHash(DataSourceDefinition definition) {
        try {
            var canonical = List.of(definition.profileId(), definition.host(), definition.port(), definition.database(),
                definition.driverId() == null ? "" : definition.driverId().toString(), new TreeMap<>(definition.options()));
            byte[] bytes = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(canonical);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception impossible) { throw new IllegalStateException("Cannot fingerprint data source configuration", impossible); }
    }

    public Connection open(long sourceId) throws SQLException, GeneralSecurityException {
        var original = sources.find(sourceId).orElseThrow(() -> new IllegalArgumentException("Unknown data source"));
        Secret secret = jdbc.query("SELECT username,password_cipher,attested_definition_hash FROM service_source_credentials WHERE source_id=? AND attested_revision=revision",
            (rs, row) -> new Secret(rs.getString(1), rs.getString(2), rs.getString(3)), sourceId).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Service credential is not configured or attested"));
        if (!definitionHash(original).equals(secret.attestedDefinitionHash())) throw new IllegalStateException("Data source configuration changed");
        var readonly = new DataSourceDefinition(original.name(), original.profileId(), original.host(), original.port(),
            original.database(), secret.username(), original.driverId(), original.options());
        return factory.open(readonly, cipher.decrypt(secret.cipher()));
    }
}
