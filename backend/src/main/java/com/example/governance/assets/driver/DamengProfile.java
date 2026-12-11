package com.example.governance.assets.driver;

import com.example.governance.assets.DataSourceDefinition;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Dameng DM8 via DmJdbcDriver18. */
@Component
public final class DamengProfile implements DatabaseProfile {
    @Override public String id() { return "DAMENG:general"; }
    @Override public String type() { return "DAMENG"; }
    @Override public String displayName() { return "达梦 DM8"; }
    @Override public int defaultPort() { return 5236; }
    @Override public String driverClassName() { return "dm.jdbc.driver.DmDriver"; }
    @Override public String defaultDriverKey() { return "builtin-dameng"; }
    @Override public String jdbcUrl(DataSourceDefinition d) { return "jdbc:dm://" + d.host() + ":" + d.port() + "?schema=" + d.database(); }
    @Override public Map<String, String> defaultProperties() { return Map.of("connectTimeout", "5000", "socketTimeout", "10000"); }
    @Override public List<ExtraField> extraFields() { return List.of(); }
    @Override public Map<String, ParamSpec> extraParams() {
        return Map.of(
            "connectTimeout", ParamSpec.millis("connectTimeout", "连接超时(ms)", "0..3600000"),
            "socketTimeout", ParamSpec.millis("socketTimeout", "读取超时(ms)", "0..3600000"));
    }
}
