package com.example.governance.dataobject;

import com.example.governance.security.AuditLog;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ClassificationController {
    public record FieldClassificationView(String fieldName,String level,String strategy) {}
    public record FieldClassificationUpdate(String fieldName,String level,String strategy) {}
    private static final Pattern SENSITIVE = Pattern.compile("(?i)(phone|mobile|id_card|idcard|card_no|bank|email|password|secret|ssn)");
    private final ObjectStore store;private final AuditLog audit;
    public ClassificationController(ObjectStore store,AuditLog audit){this.store=store;this.audit=audit;}
    private static void require(Authentication auth,String permission){if(auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals(permission)))throw new ResponseStatusException(HttpStatus.FORBIDDEN);}
    private static FieldClassificationUpdate normalized(FieldClassificationUpdate item){
        if(item==null||item.fieldName()==null||item.fieldName().isBlank()||item.fieldName().length()>255)throw new IllegalArgumentException("字段名无效");
        ClassificationLevel level=ClassificationLevel.from(item.level());
        if(level==null)throw new IllegalArgumentException("无效的敏感级别："+item.level());
        boolean follow="FOLLOW".equalsIgnoreCase(item.strategy());
        MaskingStrategy strategy=follow?null:MaskingStrategy.from(item.strategy());
        if(!follow&&strategy==null)throw new IllegalArgumentException("无效的脱敏策略："+item.strategy());
        return new FieldClassificationUpdate(item.fieldName().trim(),level.name(),follow?"FOLLOW":strategy.name());
    }
    @GetMapping("/api/data-objects/{id}/classifications") public List<FieldClassificationView> list(@PathVariable long id,Authentication auth){
        require(auth,"datasource.object.read");store.find(id);
        return store.findFieldClassifications(id).stream().map(f->new FieldClassificationView(f.fieldName(),f.level().name(),f.strategy().name())).toList();
    }
    @PutMapping("/api/data-objects/{id}/classifications") public void update(@PathVariable long id,@RequestBody List<FieldClassificationUpdate> input,Authentication auth){
        require(auth,"data.classification.manage");
        try{
            if(input==null||input.isEmpty())throw new IllegalArgumentException("请至少提交一个字段的分级配置");
            Set<String> names=new HashSet<>();for(var f:store.fields(id))names.add(f.name());
            Map<String,FieldClassification> previous=new HashMap<>();for(var f:store.findFieldClassifications(id))previous.put(f.fieldName(),f);
            List<FieldClassificationUpdate> items=input.stream().map(ClassificationController::normalized).toList();
            for(var item:items)if(!names.contains(item.fieldName()))throw new IllegalArgumentException("字段不存在："+item.fieldName());
            List<FieldClassification> updates=new ArrayList<>();StringBuilder changes=new StringBuilder();
            for(var item:items){
                ClassificationLevel level=ClassificationLevel.from(item.level());
                MaskingStrategy strategy="FOLLOW".equals(item.strategy())?MaskingStrategy.defaultFor(level):MaskingStrategy.from(item.strategy());
                updates.add(new FieldClassification(id,item.fieldName(),level,strategy));
                if(changes.length()>0)changes.append("；");
                var old=previous.get(item.fieldName());
                changes.append(item.fieldName()).append("：").append(old==null?"未分级":old.level().name()+"/"+old.strategy().name()).append(" → ").append(level.name()+"/"+strategy.name());
            }
            store.saveFieldClassifications(id,updates);
            audit.success(auth,"object.classification.update","data_object",Long.toString(id),changes.toString());
        }catch(IllegalArgumentException|IllegalStateException e){audit.failure(auth,"object.classification.update","data_object",Long.toString(id),e.getMessage());throw e;}
    }
    @PostMapping("/api/data-objects/{id}/classifications/auto-detect") public List<FieldClassificationView> autoDetect(@PathVariable long id,Authentication auth){
        require(auth,"data.classification.manage");
        return store.fields(id).stream().map(f->{
            ClassificationLevel level=SENSITIVE.matcher(f.name()).find()?ClassificationLevel.CONFIDENTIAL:ClassificationLevel.PUBLIC;
            return new FieldClassificationView(f.name(),level.name(),MaskingStrategy.defaultFor(level).name());
        }).toList();
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Map<String,String>> invalid(IllegalArgumentException e){return ResponseEntity.badRequest().body(Map.of("error",e.getMessage()));}
}
