package com.example.governance.serviceapi;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Dialect verification matrix for SQL mode; all dialects default to UNVERIFIED. */
public final class SqlDialectSupport {
    public static final class SqlDialectUnverifiedException extends IllegalStateException {
        private final ServiceQueryCompiler.Engine engine;
        public SqlDialectUnverifiedException(ServiceQueryCompiler.Engine engine) {
            super("SQL dialect is unverified: " + engine);
            this.engine = engine;
        }
        public ServiceQueryCompiler.Engine engine() { return engine; }
    }

    private final Map<ServiceQueryCompiler.Engine, Boolean> matrix;

    public SqlDialectSupport() {
        this(List.of());
    }

    public SqlDialectSupport(List<String> verifiedDialects) {
        var map = new EnumMap<ServiceQueryCompiler.Engine, Boolean>(ServiceQueryCompiler.Engine.class);
        for (var engine : ServiceQueryCompiler.Engine.values()) map.put(engine, Boolean.FALSE);
        if (verifiedDialects != null) {
            for (String item : verifiedDialects) {
                if (item == null || item.isBlank()) continue;
                var engine = ServiceQueryCompiler.Engine.valueOf(item.trim().toUpperCase(Locale.ROOT));
                map.put(engine, Boolean.TRUE);
            }
        }
        this.matrix = Map.copyOf(map);
    }

    public boolean isVerified(ServiceQueryCompiler.Engine engine) {
        return engine != null && Boolean.TRUE.equals(matrix.get(engine));
    }

    public void requireVerified(ServiceQueryCompiler.Engine engine) {
        if (!isVerified(engine)) throw new SqlDialectUnverifiedException(engine);
    }

    public Map<ServiceQueryCompiler.Engine, String> matrix() {
        var result = new EnumMap<ServiceQueryCompiler.Engine, String>(ServiceQueryCompiler.Engine.class);
        for (var entry : matrix.entrySet()) {
            result.put(entry.getKey(), Boolean.TRUE.equals(entry.getValue()) ? "VERIFIED" : "UNVERIFIED");
        }
        return Map.copyOf(result);
    }
}
