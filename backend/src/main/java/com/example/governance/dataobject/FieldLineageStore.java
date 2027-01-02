package com.example.governance.dataobject;

import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 字段级血缘：只记录已登记数据对象之间的字段来源关系（source → target）。 */
@Service
public class FieldLineageStore {
    public record Edge(long sourceObjectId,String sourceField,long targetObjectId,String targetField) {}
    public record Upstream(long targetObjectId,String targetField,long sourceObjectId,String sourceObjectName,String sourceTable,String sourceField) {}
    public record Downstream(long sourceObjectId,String sourceField,long targetObjectId,String targetObjectName,String targetTable,String targetField) {}
    private final JdbcTemplate jdbc;
    public FieldLineageStore(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public List<Upstream> upstream(long objectId){
        return jdbc.query("SELECT l.target_object_id,l.target_field_name,l.source_object_id,o.display_name,o.table_name,l.source_field_name FROM data_object_field_lineage l JOIN data_objects o ON o.id=l.source_object_id WHERE l.target_object_id=? ORDER BY l.target_field_name,l.source_object_id,l.source_field_name",
                (r,n)->new Upstream(r.getLong(1),r.getString(2),r.getLong(3),r.getString(4),r.getString(5),r.getString(6)),objectId);
    }
    public List<Downstream> downstream(long objectId){
        return jdbc.query("SELECT l.source_object_id,l.source_field_name,l.target_object_id,o.display_name,o.table_name,l.target_field_name FROM data_object_field_lineage l JOIN data_objects o ON o.id=l.target_object_id WHERE l.source_object_id=? ORDER BY l.source_field_name,l.target_object_id,l.target_field_name",
                (r,n)->new Downstream(r.getLong(1),r.getString(2),r.getLong(3),r.getString(4),r.getString(5),r.getString(6)),objectId);
    }
    public List<Edge> edges(){
        return jdbc.query("SELECT source_object_id,source_field_name,target_object_id,target_field_name FROM data_object_field_lineage",
                (r,n)->new Edge(r.getLong(1),r.getString(2),r.getLong(3),r.getString(4)));
    }
    @Transactional public void replaceUpstream(long targetObjectId,String targetField,List<Edge> sources){
        jdbc.update("DELETE FROM data_object_field_lineage WHERE target_object_id=? AND target_field_name=?",targetObjectId,targetField);
        for(var edge:sources)jdbc.update("INSERT INTO data_object_field_lineage(source_object_id,source_field_name,target_object_id,target_field_name) VALUES (?,?,?,?)",edge.sourceObjectId(),edge.sourceField(),targetObjectId,targetField);
    }
    /** 结构发布或核对重建字段后，清理已不存在的字段所关联的血缘边。 */
    public void pruneFields(long objectId,Set<String> existingFields){
        var targets=jdbc.query("SELECT DISTINCT target_field_name FROM data_object_field_lineage WHERE target_object_id=?",(r,n)->r.getString(1),objectId);
        for(var field:targets)if(!existingFields.contains(field))jdbc.update("DELETE FROM data_object_field_lineage WHERE target_object_id=? AND target_field_name=?",objectId,field);
        var sources=jdbc.query("SELECT DISTINCT source_field_name FROM data_object_field_lineage WHERE source_object_id=?",(r,n)->r.getString(1),objectId);
        for(var field:sources)if(!existingFields.contains(field))jdbc.update("DELETE FROM data_object_field_lineage WHERE source_object_id=? AND source_field_name=?",objectId,field);
    }
}
