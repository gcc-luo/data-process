package com.example.governance.dataobject;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.driver.SqlServerProfile;
import com.example.governance.workflow.OrchComponents;
import java.sql.*;
import java.util.List;
import org.junit.jupiter.api.Test;
class SqlServerSupportTest {
 @Test void profileAndComponents() {
  var p=new SqlServerProfile(); var d=new DataSourceDefinition("db",p.id(),"localhost",1433,"example","user");
  assertEquals("jdbc:sqlserver://localhost:1433;databaseName={example}",p.jdbcUrl(d));
  assertEquals("builtin-sqlserver",p.defaultDriverKey());
  assertTrue(OrchComponents.find("source.sqlserver").isPresent()); assertTrue(OrchComponents.find("sink.sqlserver").isPresent());
 }
 @Test void ddlAndPagination() throws Exception {
  var d=ObjectDialect.forProfile("SQLSERVER:general");
  var id=new ObjectDialect.Field("id","INT",null,null,false,true); var name=new ObjectDialect.Field("name","VARCHAR",100,null,true,false);
  var before=new ObjectDialect.Table("dbo","items",List.of(id)); var after=new ObjectDialect.Table("dbo","items",List.of(id,name));
  assertTrue(d.createTable(after).contains("\"name\" VARCHAR(100)")); assertTrue(d.planChanges(before,after).get(0).sql().contains(" ADD \"name\""));
  assertThrows(IllegalArgumentException.class,()->d.createTable(new ObjectDialect.Table("dbo","items",List.of(new ObjectDialect.Field("c","DECIMAL",39,0,true,false)))));
  var md=mock(DatabaseMetaData.class); when(md.getDatabaseProductName()).thenReturn("Microsoft SQL Server"); var p=PreviewPagination.forDatabase(md);
  assertEquals("SELECT id FROM items ORDER BY (SELECT NULL) OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",p.sql("SELECT id FROM items",List.of("id")));
  var st=mock(PreparedStatement.class); p.bind(st,2,30,10); verify(st).setLong(2,30); verify(st).setInt(3,10);
 }
}
