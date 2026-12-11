package com.example.governance.assets.driver;

import com.example.governance.assets.DataSourceDefinition;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** KingbaseES V8/V9 via kingbase8 JDBC driver. */
@Component
public final class KingbaseProfile implements DatabaseProfile {
    @Override public String id() { return "KINGBASE:general"; }
    @Override public String type() { return "KINGBASE"; }
    @Override public String displayName() { return "人大金仓 (KingbaseES)"; }
    @Override public int defaultPort() { return 54321; }
    @Override public String driverClassName() { return "com.kingbase8.Driver"; }
    @Override public String defaultDriverKey() { return "builtin-kingbase"; }
    @Override public String jdbcUrl(DataSourceDefinition d) { return "jdbc:kingbase8://" + d.host() + ":" + d.port() + "/" + d.database(); }
    @Override public Map<String, String> defaultProperties() { return Map.of("connectTimeout", "5", "socketTimeout", "10"); }
    @Override public List<ExtraField> extraFields() { return List.of(); }
    @Override public Map<String, ParamSpec> extraParams() {
        return Map.of(
            "connectTimeout", ParamSpec.seconds("connectTimeout", "连接超时(s)", "0..3600"),
            "socketTimeout", ParamSpec.seconds("socketTimeout", "读取超时(s)", "0..3600"),
            "ssl", ParamSpec.bool("ssl", "使用 SSL", "true/false"),
            "sslmode", ParamSpec.enumOf("sslmode", "SSL 模式", List.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full"), "kingbase sslmode"),
            "currentSchema", ParamSpec.identifier("currentSchema", "默认 Schema", "schema 名"),
            "ApplicationName", ParamSpec.text("ApplicationName", "应用名", "≤128 字符"));
    }
}
