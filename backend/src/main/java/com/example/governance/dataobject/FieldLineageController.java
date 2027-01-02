package com.example.governance.dataobject;

import com.example.governance.security.AuditLog;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** 字段级血缘：维护"本对象字段 ← 上游字段"的有向无环关系，并查看下游引用。仅覆盖已登记对象。 */
@RestController
public class FieldLineageController {
    public record SourceInput(Long objectId,String fieldName) {}
    public record UpdateRequest(String fieldName,List<SourceInput> sources) {}
    public record LineageView(List<FieldLineageStore.Upstream> upstream,List<FieldLineageStore.Downstream> downstream) {}
    private final ObjectStore store;private final FieldLineageStore lineage;private final AuditLog audit;
    public FieldLineageController(ObjectStore store,FieldLineageStore lineage,AuditLog audit){this.store=store;this.lineage=lineage;this.audit=audit;}
    private static void require(Authentication auth,String permission){if(auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals(permission)))throw new ResponseStatusException(HttpStatus.FORBIDDEN);}
    private static String node(long objectId,String field){return objectId+":"+field;}
    private static String label(ObjectStore.Item item){return item.name()==null||item.name().isBlank()?item.identity().table():item.name();}

    @GetMapping("/api/data-objects/{id}/lineage")
    public LineageView view(@PathVariable long id,Authentication auth){
        require(auth,"datasource.object.read");store.find(id);
        return new LineageView(lineage.upstream(id),lineage.downstream(id));
    }

    @PutMapping("/api/data-objects/{id}/lineage")
    public void update(@PathVariable long id,@RequestBody UpdateRequest input,Authentication auth){
        require(auth,"data.lineage.manage");
        try{
            store.find(id);
            if(input==null||input.fieldName()==null||input.fieldName().isBlank()||input.fieldName().length()>255)throw new IllegalArgumentException("字段名无效");
            String field=input.fieldName().trim();
            Set<String> targetFields=new HashSet<>();for(var f:store.fields(id))targetFields.add(f.name());
            if(!targetFields.contains(field))throw new IllegalArgumentException("字段不存在："+field);
            if(input.sources()==null)throw new IllegalArgumentException("来源字段列表无效");
            Map<Long,ObjectStore.Item> objects=new HashMap<>();objects.put(id,store.find(id));
            Map<Long,Set<String>> fieldCache=new HashMap<>();fieldCache.put(id,targetFields);
            List<FieldLineageStore.Edge> edges=new ArrayList<>();Set<String> seen=new LinkedHashSet<>();
            for(var source:input.sources()){
                if(source==null||source.objectId()==null||source.objectId()<1||source.fieldName()==null||source.fieldName().isBlank()||source.fieldName().length()>255)throw new IllegalArgumentException("来源字段无效");
                long sourceId=source.objectId();String sourceField=source.fieldName().trim();
                var sourceObject=objects.computeIfAbsent(sourceId,store::find);
                Set<String> names=fieldCache.computeIfAbsent(sourceId,k->{Set<String> s=new HashSet<>();for(var f:store.fields(k))s.add(f.name());return s;});
                if(!names.contains(sourceField))throw new IllegalArgumentException("来源字段不存在："+label(sourceObject)+"."+sourceField);
                if(sourceId==id&&sourceField.equals(field))throw new IllegalArgumentException("字段不能作为自己的上游");
                if(!seen.add(sourceId+":"+sourceField))throw new IllegalArgumentException("来源字段重复："+label(sourceObject)+"."+sourceField);
                edges.add(new FieldLineageStore.Edge(sourceId,sourceField,id,field));
            }
            ensureAcyclic(id,field,edges);
            var previous=lineage.upstream(id).stream().filter(u->u.targetField().equals(field)).toList();
            lineage.replaceUpstream(id,field,edges);
            audit.success(auth,"object.lineage.update","data_object",Long.toString(id),summary(previous,edges,objects));
        }catch(IllegalArgumentException e){audit.failure(auth,"object.lineage.update","data_object",Long.toString(id),e.getMessage());throw e;}
    }

    /** 新增 source→target 边之前校验：现有图不允许存在 target 到 source 的路径，否则形成循环。 */
    private void ensureAcyclic(long targetObjectId,String targetField,List<FieldLineageStore.Edge> additions){
        String target=node(targetObjectId,targetField);
        Map<String,Set<String>> forward=new HashMap<>();
        for(var edge:lineage.edges()){
            if(edge.targetObjectId()==targetObjectId&&edge.targetField().equals(targetField))continue;
            forward.computeIfAbsent(node(edge.sourceObjectId(),edge.sourceField()),k->new HashSet<>()).add(node(edge.targetObjectId(),edge.targetField()));
        }
        for(var edge:additions){
            String source=node(edge.sourceObjectId(),edge.sourceField());
            if(reaches(forward,target,source))throw new IllegalArgumentException("血缘关系形成循环，不能保存");
            forward.computeIfAbsent(source,k->new HashSet<>()).add(target);
        }
    }
    private static boolean reaches(Map<String,Set<String>> forward,String from,String to){
        Deque<String> stack=new ArrayDeque<>();Set<String> visited=new HashSet<>();stack.push(from);visited.add(from);
        while(!stack.isEmpty()){String current=stack.pop();if(current.equals(to))return true;for(String next:forward.getOrDefault(current,Set.of()))if(visited.add(next))stack.push(next);}
        return false;
    }
    private static String summary(List<FieldLineageStore.Upstream> previous,List<FieldLineageStore.Edge> next,Map<Long,ObjectStore.Item> objects){
        List<String> before=new ArrayList<>();for(var u:previous)before.add((u.sourceObjectName()==null||u.sourceObjectName().isBlank()?u.sourceTable():u.sourceObjectName())+"."+u.sourceField());
        List<String> after=new ArrayList<>();for(var e:next)after.add(label(objects.get(e.sourceObjectId()))+"."+e.sourceField());
        String from=before.isEmpty()?"无":String.join("、",before),to=after.isEmpty()?"无":String.join("、",after);
        return (next.isEmpty()?previous.stream().map(FieldLineageStore.Upstream::targetField).findFirst().orElse("字段"):next.get(0).targetField())+" 上游："+from+" → "+to;
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Map<String,String>> invalid(IllegalArgumentException e){return ResponseEntity.badRequest().body(Map.of("error",e.getMessage()));}
}
