package com.example.governance.dataobject;
import com.example.governance.assets.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
class ObjectSchemaServiceTest {
 @Autowired ObjectSchemaService schema; @Autowired ObjectStore store; @Autowired JdbcTemplate jdbc;
 @MockitoBean ObjectMetadata metadata; @MockitoBean DataSourceStore sources; @MockitoBean ExecutionDataSourceProvider connections;
 @Test void stalePreviewDoesNotExecuteAndReleasesIdentity() throws Exception {
  jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9896,'结构测试源','POSTGRESQL','POSTGRESQL:general','localhost',5432,'db','test','cipher')");
  long dir=store.createDirectory("结构测试",null);var identity=new ObjectStore.Identity(9896,"db","public","customers","TABLE");
  var old=List.of(new ObjectStore.Field(1,"code","VARCHAR",20,null,"NO","YES",null));
  long object=store.register(dir,identity,"客户","",old);when(sources.find(9896)).thenReturn(Optional.of(new DataSourceDefinition("test","POSTGRESQL:general","localhost",5432,"db","test",null,Map.of())));
  when(metadata.fields(identity)).thenReturn(old,List.of(new ObjectStore.Field(1,"code","VARCHAR",25,null,"NO","YES",null)));
  var target=List.of(new ObjectDialect.Field("code","VARCHAR",20,null,false,true),new ObjectDialect.Field("note","VARCHAR",100,null,true,false));
  var preview=schema.preview(object,new ObjectSchemaService.Request(target));assertEquals("PREPARED",preview.status());
  var pending=schema.pending().stream().filter(item->item.operationId().equals(preview.operationId())).findFirst().orElseThrow();assertEquals(identity,pending.identity());assertEquals("客户",pending.name());assertEquals("PREPARED",pending.status());assertNotNull(pending.createdAt());
  assertThrows(IllegalStateException.class,()->schema.execute(preview.operationId()));assertEquals("STALE",jdbc.queryForObject("SELECT status FROM data_object_operations WHERE id=?",String.class,preview.operationId()));verifyNoInteractions(connections);
 }
 @Test void mysqlModificationDoesNotDiscardColumnProperties() throws Exception {
  jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9895,'MySQL 结构测试源','MYSQL','MYSQL:8.x','localhost',3306,'db','test','cipher')");
  long dir=store.createDirectory("MySQL结构测试",null);var identity=new ObjectStore.Identity(9895,"db","","customers","TABLE");var old=List.of(new ObjectStore.Field(1,"name","VARCHAR",20,null,"YES","NO","original comment"));long object=store.register(dir,identity,"客户","",old);
  when(sources.find(9895)).thenReturn(Optional.of(new DataSourceDefinition("test","MYSQL:8.x","localhost",3306,"db","test",null,Map.of())));when(metadata.fields(identity)).thenReturn(old);
  var dataSource=mock(javax.sql.DataSource.class);var connection=mock(java.sql.Connection.class);var statement=mock(java.sql.PreparedStatement.class);var result=mock(java.sql.ResultSet.class);when(connections.get(9895)).thenReturn(dataSource);when(dataSource.getConnection()).thenReturn(connection);when(connection.prepareStatement(anyString())).thenReturn(statement);when(statement.executeQuery()).thenReturn(result);when(result.next()).thenReturn(true,false,true,false);when(result.getString(1)).thenReturn("name");when(result.getString(2)).thenReturn("O'Reilly");when(result.getString(3)).thenReturn("", "auto_increment");when(result.getString(4)).thenReturn("original comment");when(result.getString(5)).thenReturn("utf8mb4");when(result.getString(6)).thenReturn("utf8mb4_bin");
  var target=List.of(new ObjectDialect.Field("name","VARCHAR",10,null,true,false));var plan=schema.preview(object,new ObjectSchemaService.Request(target));String sql=plan.changes().get(0).sql();assertTrue(sql.contains("CHARACTER SET utf8mb4 COLLATE utf8mb4_bin"));assertTrue(sql.contains("DEFAULT 'O''Reilly'"));assertTrue(sql.contains("COMMENT 'original comment'"));schema.cancel(plan.operationId());assertThrows(IllegalArgumentException.class,()->schema.preview(object,new ObjectSchemaService.Request(target)));
 }
 @Test void executesAndPersistsVerifiedSchema() throws Exception {
  jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9894,'发布测试源','POSTGRESQL','POSTGRESQL:general','localhost',5432,'db','test','cipher')");
  long dir=store.createDirectory("发布结构",null);var identity=new ObjectStore.Identity(9894,"db","PUBLIC","schema_test","TABLE");
  var old=List.of(new ObjectStore.Field(1,"code","VARCHAR",20,null,"NO","YES",null));var updated=List.of(old.get(0),new ObjectStore.Field(2,"note","VARCHAR",100,null,"YES","NO","备注"));
  long object=store.register(dir,identity,"客户","",old);when(sources.find(9894)).thenReturn(Optional.of(new DataSourceDefinition("test","POSTGRESQL:general","localhost",5432,"db","test",null,Map.of())));
  var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:schema_execution;DB_CLOSE_DELAY=-1","sa","");new JdbcTemplate(ds).execute("CREATE TABLE PUBLIC.\"schema_test\" (\"code\" VARCHAR(20) PRIMARY KEY)");when(connections.get(9894)).thenReturn(ds);when(metadata.fields(identity)).thenReturn(old,old,updated);
  var target=List.of(new ObjectDialect.Field("code","VARCHAR",20,null,false,true),new ObjectDialect.Field("note","VARCHAR",100,null,true,false,"备注"));var plan=schema.preview(object,new ObjectSchemaService.Request(target));assertEquals(2,plan.changes().size());assertEquals("SUCCEEDED",schema.execute(plan.operationId()).status());assertEquals(2,store.fields(object).size());
  store.delete(object);assertEquals("SUCCEEDED",jdbc.queryForObject("SELECT status FROM data_object_operations WHERE id=?",String.class,plan.operationId()));
 }
 @Test void schemaRebuildKeepsConfiguredClassifications() throws Exception {
  jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9890,'分级保留源','POSTGRESQL','POSTGRESQL:general','localhost',5432,'db','test','cipher')");
  long dir=store.createDirectory("分级保留",null);var identity=new ObjectStore.Identity(9890,"db","PUBLIC","classif_keep","TABLE");
  var fields=List.of(new ObjectStore.Field(1,"phone","VARCHAR",20,null,"YES","NO",null),new ObjectStore.Field(2,"note","VARCHAR",50,null,"YES","NO",null));
  var updated=List.of(new ObjectStore.Field(1,"phone","VARCHAR",25,null,"YES","NO",null),new ObjectStore.Field(2,"note","VARCHAR",50,null,"YES","NO",null));
  long object=store.register(dir,identity,"分级保留","",fields);
  store.saveFieldClassification(object,"phone",ClassificationLevel.CONFIDENTIAL,MaskingStrategy.MASK);
  when(sources.find(9890)).thenReturn(Optional.of(new DataSourceDefinition("test","POSTGRESQL:general","localhost",5432,"db","test",null,Map.of())));
  when(metadata.fields(identity)).thenReturn(fields,fields,updated,updated,updated);
  var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:schema_classif;DB_CLOSE_DELAY=-1","sa","");new JdbcTemplate(ds).execute("CREATE TABLE PUBLIC.\"classif_keep\" (\"phone\" VARCHAR(20), \"note\" VARCHAR(50))");when(connections.get(9890)).thenReturn(ds);
  // 发布路径（execute 重建 data_object_fields）：已配置分级必须按 field_name 保留
  var target=List.of(new ObjectDialect.Field("phone","VARCHAR",25,null,true,false),new ObjectDialect.Field("note","VARCHAR",50,null,true,false));
  var plan=schema.preview(object,new ObjectSchemaService.Request(target));
  assertEquals("SUCCEEDED",schema.execute(plan.operationId()).status());
  var expected=new FieldClassification(object,"phone",ClassificationLevel.CONFIDENTIAL,MaskingStrategy.MASK);
  assertEquals(List.of(expected),store.findFieldClassifications(object));
  // 核对路径（acknowledge 同样 DELETE 后重插）：分级同样保留（模拟中断现场）
  jdbc.update("UPDATE data_object_operations SET status='EXECUTING',active_identity=(SELECT identity_hash FROM data_objects WHERE id=?) WHERE id=?",object,plan.operationId());
  assertEquals(updated,schema.inspect(plan.operationId()));
  schema.acknowledge(plan.operationId());
  assertEquals(List.of(expected),store.findFieldClassifications(object));
  assertEquals("RECONCILED",jdbc.queryForObject("SELECT status FROM data_object_operations WHERE id=?",String.class,plan.operationId()));
 }
 @Test void schemaRebuildPrunesLineageOfRemovedFields() throws Exception {
  jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9889,'血缘清理源','POSTGRESQL','POSTGRESQL:general','localhost',5432,'db','test','cipher')");
  long dir=store.createDirectory("血缘清理",null);var identity=new ObjectStore.Identity(9889,"db","PUBLIC","lineage_keep","TABLE");
  var fields=List.of(new ObjectStore.Field(1,"phone","VARCHAR",20,null,"YES","NO",null),new ObjectStore.Field(2,"note","VARCHAR",50,null,"YES","NO",null));
  var updated=List.of(new ObjectStore.Field(1,"phone","VARCHAR",25,null,"YES","NO",null));
  long object=store.register(dir,identity,"血缘清理","",fields);
  long upstream=store.register(dir,new ObjectStore.Identity(9889,"db","PUBLIC","src_table","TABLE"),"来源表","",List.of(new ObjectStore.Field(1,"ref","VARCHAR",20,null,"YES","NO",null)));
  long downstream=store.register(dir,new ObjectStore.Identity(9889,"db","PUBLIC","dst_table","TABLE"),"下游表","",List.of(new ObjectStore.Field(1,"copy","VARCHAR",20,null,"YES","NO",null)));
  jdbc.update("INSERT INTO data_object_field_lineage(source_object_id,source_field_name,target_object_id,target_field_name) VALUES (?,?,?,?),(?,?,?,?),(?,?,?,?)",upstream,"ref",object,"phone",upstream,"ref",object,"note",object,"note",downstream,"copy");
  when(sources.find(9889)).thenReturn(Optional.of(new DataSourceDefinition("test","POSTGRESQL:general","localhost",5432,"db","test",null,Map.of())));
  when(metadata.fields(identity)).thenReturn(fields,fields,updated,updated,updated);
  var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:schema_lineage;DB_CLOSE_DELAY=-1","sa","");new JdbcTemplate(ds).execute("CREATE TABLE PUBLIC.\"lineage_keep\" (\"phone\" VARCHAR(20), \"note\" VARCHAR(50))");when(connections.get(9889)).thenReturn(ds);
  var target=List.of(new ObjectDialect.Field("phone","VARCHAR",25,null,true,false));
  var plan=schema.preview(object,new ObjectSchemaService.Request(target));
  assertEquals("SUCCEEDED",schema.execute(plan.operationId()).status());
  // 保留字段 phone 的血缘仍在；被删字段 note 的上游与下游边都已清理
  assertEquals(List.of("phone"),jdbc.queryForList("SELECT target_field_name FROM data_object_field_lineage WHERE target_object_id=?",String.class,object));
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM data_object_field_lineage WHERE source_object_id=? AND source_field_name='note'",Integer.class,object));
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM data_object_field_lineage",Integer.class));
  // 核对路径（acknowledge）同样清理：模拟再次出现已删字段 note 的中断现场
  jdbc.update("INSERT INTO data_object_field_lineage(source_object_id,source_field_name,target_object_id,target_field_name) VALUES (?,?,?,?)",upstream,"ref",object,"note");
  jdbc.update("UPDATE data_object_operations SET status='EXECUTING',active_identity=(SELECT identity_hash FROM data_objects WHERE id=?) WHERE id=?",object,plan.operationId());
  assertEquals(updated,schema.inspect(plan.operationId()));
  schema.acknowledge(plan.operationId());
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM data_object_field_lineage WHERE target_object_id=? AND target_field_name='note'",Integer.class,object));
 }
 @Test void interruptedSchemaCanBeInspectedWithoutReexecution() throws Exception {
  jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9891,'中断结构源','POSTGRESQL','POSTGRESQL:general','localhost',5432,'db','test','cipher')");
  long dir=store.createDirectory("中断结构",null);var identity=new ObjectStore.Identity(9891,"db","public","recover_test","TABLE");var fields=List.of(new ObjectStore.Field(1,"name","VARCHAR",20,null,"YES","NO",null));long object=store.register(dir,identity,"客户","",fields);
  when(sources.find(9891)).thenReturn(Optional.of(new DataSourceDefinition("test","POSTGRESQL:general","localhost",5432,"db","test",null,Map.of())));when(metadata.fields(identity)).thenReturn(fields);
  var target=List.of(new ObjectDialect.Field("name","VARCHAR",20,null,true,false),new ObjectDialect.Field("note","VARCHAR",50,null,true,false));var plan=schema.preview(object,new ObjectSchemaService.Request(target));jdbc.update("UPDATE data_object_operations SET status='EXECUTING' WHERE id=?",plan.operationId());
  assertEquals(fields,schema.inspect(plan.operationId()));assertEquals("UNKNOWN",jdbc.queryForObject("SELECT status FROM data_object_operations WHERE id=?",String.class,plan.operationId()));schema.acknowledge(plan.operationId());assertEquals("RECONCILED",jdbc.queryForObject("SELECT status FROM data_object_operations WHERE id=?",String.class,plan.operationId()));verifyNoInteractions(connections);
 }
}
