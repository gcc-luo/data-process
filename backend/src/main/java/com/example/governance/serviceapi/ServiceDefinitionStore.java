package com.example.governance.serviceapi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Persists drafts and immutable releases; validation is supplied by the query boundary. */
public final class ServiceDefinitionStore {
    public record Validated(ServiceDefinition definition, long credentialRevision) {}
    public interface Validator { Validated validate(ServiceDefinition definition); }
    public record Draft(long id, long revision, String state, Long publishedVersion, ServiceDefinition definition) {}
    public record Summary(long id, String name, String description, String method, String path, String mode,
            long sourceId, String state, long draftRevision, Long publishedVersion, String updatedAt) {}
    public record Page(List<Summary> rows, long total) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final Validator draftValidator;
    private final Validator publishValidator;

    public ServiceDefinitionStore(JdbcTemplate jdbc, PlatformTransactionManager manager, ObjectMapper mapper, Validator validator) {
        this(jdbc, manager, mapper, validator, validator);
    }

    public ServiceDefinitionStore(JdbcTemplate jdbc, PlatformTransactionManager manager, ObjectMapper mapper,
            Validator draftValidator, Validator publishValidator) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.mapper = mapper;
        this.draftValidator = Objects.requireNonNull(draftValidator);
        this.publishValidator = Objects.requireNonNull(publishValidator);
    }

    public long create(long owner, ServiceDefinition input) {
        Long id = tx.execute(status -> {
            var valid = validated(input, false);
            var d = valid.definition();
            var key = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                var st = connection.prepareStatement("INSERT INTO object_services(name,description,owner_id,draft_json,draft_revision,state) VALUES (?,?,?,?,1,'DRAFT')", new String[]{"id"});
                st.setString(1, d.name()); st.setString(2, d.description()); st.setLong(3, owner); st.setString(4, json(d)); return st;
            }, key);
            if (key.getKey() == null) throw new IllegalStateException("Service ID unavailable");
            long created = key.getKey().longValue();
            writeDraftRefs(created, d.objects());
            return created;
        });
        return Objects.requireNonNull(id);
    }

    public long save(long id, long revision, ServiceDefinition input) {
        Long result = tx.execute(status -> {
            long actual = lockRevision(id);
            if (actual != revision) throw new IllegalStateException("Draft changed");
            var d = validated(input, false).definition();
            int changed = jdbc.update("UPDATE object_services SET name=?,description=?,draft_json=?,draft_revision=draft_revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND draft_revision=?",
                d.name(), d.description(), json(d), id, revision);
            if (changed != 1) throw new IllegalStateException("Draft changed");
            jdbc.update("DELETE FROM object_service_draft_refs WHERE service_id=?", id);
            writeDraftRefs(id, d.objects());
            return revision + 1;
        });
        return Objects.requireNonNull(result);
    }

    public long publish(long id, long revision, long actor) {
        try {
            Long result = tx.execute(status -> {
                long actual = lockRevision(id);
                if (actual != revision) throw new IllegalStateException("Draft changed");
                String raw = jdbc.queryForObject("SELECT draft_json FROM object_services WHERE id=? FOR UPDATE", String.class, id);
                ServiceDefinition stored = parse(raw);
                Validated valid = validated(stored, true);
                if (!valid.definition().equals(stored)) throw new IllegalStateException("Object metadata changed");
                Long next = jdbc.queryForObject("SELECT COALESCE(MAX(version),0)+1 FROM object_service_versions WHERE service_id=?", Long.class, id);
                long version = Objects.requireNonNull(next);
                jdbc.update("INSERT INTO object_service_versions(service_id,version,method,path,definition_json,credential_revision,created_by) VALUES (?,?,?,?,?,?,?)",
                    id, version, stored.method(), stored.path(), json(stored), valid.credentialRevision(), actor);
                for (var ref : stored.objects()) jdbc.update("INSERT INTO object_service_refs(service_id,version,object_id,source_id,identity_hash,object_version,metadata_hash) VALUES (?,?,?,?,?,?,?)",
                    id, version, ref.id(), ref.sourceId(), ref.identityHash(), ref.version(), ref.metadataHash());
                jdbc.update("DELETE FROM object_service_routes WHERE service_id=?", id);
                jdbc.update("INSERT INTO object_service_routes(method,path,service_id,version) VALUES (?,?,?,?)", stored.method(), stored.path(), id, version);
                jdbc.update("UPDATE object_services SET state='PUBLISHED',published_version=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", version, id);
                return version;
            });
            return Objects.requireNonNull(result);
        } catch (DataIntegrityViolationException conflict) {
            throw new IllegalStateException("Service route or reference conflicts", conflict);
        }
    }

    public void offline(long id) {
        tx.executeWithoutResult(status -> {
            lockRevision(id);
            if (jdbc.update("UPDATE object_services SET state='OFFLINE',updated_at=CURRENT_TIMESTAMP WHERE id=? AND state='PUBLISHED'", id) != 1)
                throw new IllegalStateException("Service is not published");
            jdbc.update("DELETE FROM object_service_routes WHERE service_id=?", id);
        });
    }

    public void delete(long id) {
        tx.executeWithoutResult(status -> {
            lockRevision(id);
            String state = jdbc.queryForObject("SELECT state FROM object_services WHERE id=?", String.class, id);
            if ("PUBLISHED".equals(state)) throw new IllegalStateException("请先下线服务再删除");
            jdbc.update("DELETE FROM service_space_grants WHERE service_id=?", id);
            jdbc.update("DELETE FROM service_space_quota_windows WHERE service_id=?", id);
            jdbc.update("DELETE FROM object_service_draft_refs WHERE service_id=?", id);
            jdbc.update("UPDATE object_services SET deleted=TRUE,updated_at=CURRENT_TIMESTAMP WHERE id=?", id);
        });
    }

    public Draft find(long id) {
        return jdbc.query("SELECT id,draft_revision,state,published_version,draft_json FROM object_services WHERE id=? AND deleted=FALSE", (rs, row) ->
            new Draft(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getObject(4, Long.class), parse(rs.getString(5))), id)
            .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown service"));
    }

    public ServiceDefinition published(long id) {
        var drafts = jdbc.query("SELECT published_version,state FROM object_services WHERE id=? AND deleted=FALSE", (rs, row) ->
            new Object[]{rs.getObject(1, Long.class), rs.getString(2)}, id);
        if (drafts.isEmpty() || !"PUBLISHED".equals(drafts.get(0)[1]) || drafts.get(0)[0] == null)
            throw new IllegalStateException("Service is not published");
        return jdbc.query("SELECT definition_json FROM object_service_versions WHERE service_id=? AND version=?",
            (rs, row) -> parse(rs.getString(1)), id, drafts.get(0)[0]).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Published version missing"));
    }

    public Page list(String keyword, String state, int page, int size) {
        if (page < 1 || page > 100000 || size < 1 || size > 100) {
            throw new IllegalArgumentException("分页参数无效");
        }
        String cleanKeyword = keyword == null ? "" : keyword.trim();
        String cleanState = state == null ? "" : state.trim().toUpperCase(Locale.ROOT);
        if (cleanKeyword.length() > 200) throw new IllegalArgumentException("查询条件过长");
        if (!cleanState.isEmpty() && !List.of("DRAFT", "PUBLISHED", "OFFLINE").contains(cleanState)) {
            throw new IllegalArgumentException("服务状态筛选无效");
        }
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE deleted=FALSE");
        if (!cleanKeyword.isEmpty()) {
            String like = "%" + cleanKeyword.toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where.append(" AND LOWER(name) LIKE ? ESCAPE '!'");
            args.add(like);
        }
        if (!cleanState.isEmpty()) {
            where.append(" AND state=?");
            args.add(cleanState);
        }
        long total = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT COUNT(*) FROM object_services" + where, Long.class, args.toArray()));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        var rows = jdbc.query(
                "SELECT id,name,description,state,draft_revision,published_version,draft_json,updated_at FROM object_services"
                        + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, row) -> {
                    ServiceDefinition def = parse(rs.getString(7));
                    return new Summary(
                            rs.getLong(1),
                            rs.getString(2),
                            rs.getString(3),
                            def.method(),
                            def.path(),
                            def.mode(),
                            def.sourceId(),
                            rs.getString(4),
                            rs.getLong(5),
                            rs.getObject(6, Long.class),
                            rs.getString(8));
                }, pageArgs.toArray());
        return new Page(rows, total);
    }

    /** Load exactly the immutable version returned by SpaceAccess.Admission. */
    public ServiceDefinition version(long id, long version) {
        return jdbc.query("SELECT definition_json FROM object_service_versions WHERE service_id=? AND version=?",
            (rs, row) -> parse(rs.getString(1)), id, version).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Service version missing"));
    }

    private Validated validated(ServiceDefinition d, boolean forPublish) {
        if (d == null || d.name() == null || d.name().isBlank() || d.description() == null || d.objects() == null || d.objects().isEmpty())
            throw new IllegalArgumentException("Invalid service definition");
        ServicePath.require(d.path());
        if (d.method() == null || !List.of("GET", "POST").contains(d.method())) throw new IllegalArgumentException("Invalid method");
        Validated valid = (forPublish ? publishValidator : draftValidator).validate(d);
        if (valid == null || valid.definition() == null || valid.credentialRevision() < 0)
            throw new IllegalStateException("Definition validation unavailable");
        return valid;
    }

    private long lockRevision(long id) {
        return jdbc.queryForList("SELECT draft_revision FROM object_services WHERE id=? AND deleted=FALSE FOR UPDATE", Long.class, id)
            .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown service"));
    }

    private void writeDraftRefs(long id, List<ServiceDefinition.ObjectRef> refs) {
        for (var ref : refs) jdbc.update("INSERT INTO object_service_draft_refs(service_id,object_id,source_id,identity_hash,object_version,metadata_hash) VALUES (?,?,?,?,?,?)",
            id, ref.id(), ref.sourceId(), ref.identityHash(), ref.version(), ref.metadataHash());
    }

    private String json(ServiceDefinition definition) {
        try { return mapper.writeValueAsString(definition); }
        catch (JsonProcessingException ex) { throw new IllegalArgumentException("Invalid service definition", ex); }
    }
    private ServiceDefinition parse(String raw) {
        try { return mapper.readValue(raw, ServiceDefinition.class); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Stored service definition is invalid", ex); }
    }
}
