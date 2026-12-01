package com.example.governance.assets.driver;

import com.example.governance.assets.DataSourceDefinition;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** SQL Server 2012 and later, using the Microsoft JDBC driver. */
@Component
public final class SqlServerProfile implements DatabaseProfile {
    public String id() { return "SQLSERVER:general"; }
    public String type() { return "SQLSERVER"; }
    public String displayName() { return "SQL Server 2012+"; }
    public int defaultPort() { return 1433; }
    public String driverClassName() { return "com.microsoft.sqlserver.jdbc.SQLServerDriver"; }
    public String defaultDriverKey() { return "builtin-sqlserver"; }
    public String jdbcUrl(DataSourceDefinition d) { return "jdbc:sqlserver://" + d.host() + ":" + d.port() + ";databaseName={" + d.database().replace("}", "}}") + "}"; }
    public Map<String, String> defaultProperties() { return Map.of("loginTimeout", "5", "encrypt", "true"); }
    public List<ExtraField> extraFields() { return List.of(); }
    public Map<String, ParamSpec> extraParams() { return Map.of(
        "loginTimeout", ParamSpec.seconds("loginTimeout", "连接超时(s)", "0..3600"),
        "encrypt", ParamSpec.bool("encrypt", "加密连接", "true/false"),
        "trustServerCertificate", ParamSpec.bool("trustServerCertificate", "信任服务器证书", "true/false")); }
}
