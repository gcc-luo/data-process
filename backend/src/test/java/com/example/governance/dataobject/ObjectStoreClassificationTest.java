package com.example.governance.dataobject;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
@SpringBootTest
@Transactional
class ObjectStoreClassificationTest {
    @Autowired ObjectStore store;
    @Autowired JdbcTemplate jdbc;
    @Test void enumFromIsCaseInsensitiveAndNullForUnknown() {
        assertEquals(ClassificationLevel.PUBLIC, ClassificationLevel.from("public"));
        assertEquals(ClassificationLevel.CONFIDENTIAL, ClassificationLevel.from(" Confidential "));
        assertNull(ClassificationLevel.from("x"));
        assertNull(ClassificationLevel.from(null));
        assertEquals(MaskingStrategy.MASK, MaskingStrategy.from("mask"));
        assertEquals(MaskingStrategy.PARTIAL, MaskingStrategy.from("PARTIAL"));
        assertNull(MaskingStrategy.from("x"));
    }
    @Test void savesFindsAndOverwritesFieldClassification() {
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9899,'分级测试源','MYSQL','MYSQL:8.x','localhost',3306,'test','test','cipher')");
        long root=store.createDirectory("分级测试目录",null);
        var fields=java.util.List.of(new ObjectStore.Field(1,"id","INT",null,null,"NO","YES",null),new ObjectStore.Field(2,"phone","VARCHAR",null,null,"YES","NO",null));
        long objectId=store.register(root,new ObjectStore.Identity(9899,"test","schema_a","customers","TABLE"),"客户分级","",fields);
        assertTrue(store.findFieldClassifications(objectId).isEmpty());
        store.saveFieldClassification(objectId,"phone",ClassificationLevel.CONFIDENTIAL,MaskingStrategy.MASK);
        store.saveFieldClassification(objectId,"id",ClassificationLevel.INTERNAL,MaskingStrategy.HASH);
        var found=store.findFieldClassifications(objectId);
        assertEquals(2,found.size());
        assertEquals(new FieldClassification(objectId,"phone",ClassificationLevel.CONFIDENTIAL,MaskingStrategy.MASK),found.stream().filter(f->f.fieldName().equals("phone")).findFirst().orElseThrow());
        assertEquals(new FieldClassification(objectId,"id",ClassificationLevel.INTERNAL,MaskingStrategy.HASH),found.stream().filter(f->f.fieldName().equals("id")).findFirst().orElseThrow());
        store.saveFieldClassification(objectId,"phone",ClassificationLevel.INTERNAL,MaskingStrategy.PARTIAL);
        found=store.findFieldClassifications(objectId);
        assertEquals(2,found.size());
        assertEquals(new FieldClassification(objectId,"phone",ClassificationLevel.INTERNAL,MaskingStrategy.PARTIAL),found.stream().filter(f->f.fieldName().equals("phone")).findFirst().orElseThrow());
        store.saveFieldClassification(objectId,"ghost_field",ClassificationLevel.INTERNAL,MaskingStrategy.HASH);
        assertTrue(store.findFieldClassifications(objectId).stream().anyMatch(f->f.fieldName().equals("ghost_field")));
    }
    @Test void publicLevelFieldsAreNotReturned() {
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9900,'分级测试源2','MYSQL','MYSQL:8.x','localhost',3306,'test','test','cipher')");
        long root=store.createDirectory("分级测试目录2",null);
        var fields=java.util.List.of(new ObjectStore.Field(1,"id","INT",null,null,"NO","YES",null));
        long objectId=store.register(root,new ObjectStore.Identity(9900,"test","schema_a","customers","TABLE"),"客户分级2","",fields);
        store.saveFieldClassification(objectId,"id",ClassificationLevel.PUBLIC,MaskingStrategy.NONE);
        assertTrue(store.findFieldClassifications(objectId).isEmpty());
    }
}
