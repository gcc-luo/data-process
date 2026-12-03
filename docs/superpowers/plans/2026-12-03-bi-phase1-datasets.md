# 「BI报表」阶段一：BI 基础设施与数据集（Dataset）Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在数据治理平台新增一级菜单「BI报表 → 数据集」，实现文件夹/数据集目录树、复用现有数据源的单表/同源多表/跨源多表可视化 Join、自定义 SQL 数据集、维度/指标与计算字段、基于 Apache Calcite 联邦与单源直推的双路径查询引擎及实时预览界面。

**Architecture:** 后端新增独立包 `com.example.governance.bi`（`dataset` 负责目录与元数据持久化、REST API 与数据源引用保护；`engine` 负责 JSqlParser + Calcite 双重只读安全校验、关联树 SQL 编译、单源直推与 Apache Calcite `JdbcSchema` 跨源联邦路由执行），100% 复用 `DataSourceStore`、`ExecutionDataSourceProvider` 与 `DatabaseInspector`。前端新增 `frontend/src/bi/` 模块化组件并接入 `App.vue`，所有列表工具栏、左侧目录树、分页与 `ElMessageBox.confirm` 警告弹框严格遵循 `AGENTS.md`。

**Tech Stack:** Java 17, Spring Boot 3.5.8, Spring JDBC, Flyway (PostgreSQL/H2 & MySQL 8), Apache Calcite `calcite-core` 1.42.0 (Apache-2.0), JSqlParser 4.9 (Apache-2.0), Vue 3.5, Element Plus 2.14.8, Monaco Editor 0.52.2.

---

## File Structure

### 后端文件清单
- **Modify:** `backend/pom.xml` — 引入 `org.apache.calcite:calcite-core:1.42.0`
- **Create:** `backend/src/main/resources/db/migration/V47__bi_datasets.sql` — H2/PostgreSQL 迁移脚本
- **Create:** `backend/src/main/resources/db/mysql/V47__bi_datasets.sql` — MySQL 8 迁移脚本
- **Modify:** `backend/src/main/java/com/example/governance/security/PermissionCatalog.java` — 注册 `bi.dataset.*` 权限、组件映射与 `/api/bi/datasets/**` 路由
- **Modify:** `backend/src/main/java/com/example/governance/security/AuditCatalog.java` — 注册 BI 数据集与目录审计动作和对象类型
- **Modify:** `backend/src/main/java/com/example/governance/assets/DataSourceStore.java` — `deleteUnused` 增加 `bi_dataset_tables` 引用校验
- **Create:** `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetModels.java` — 领域模型、模式判定、JDBC 类型与维度/指标推断
- **Create:** `backend/src/main/java/com/example/governance/bi/engine/BiDialect.java` — 跨数据库标识符转义、限定表名与行数上限包装
- **Create:** `backend/src/main/java/com/example/governance/bi/engine/BiSqlGuard.java` — JSqlParser + Calcite 只读校验、参数校验替换与计算字段校验
- **Create:** `backend/src/main/java/com/example/governance/bi/engine/BiDatasetSqlBuilder.java` — 关联树 `UnionNode` SQL 编译与字段投影
- **Create:** `backend/src/main/java/com/example/governance/bi/engine/BiQueryEngine.java` — 单源直推与 Calcite `JdbcSchema` 联邦执行引擎、`parseFields` 与错误信息脱敏
- **Create:** `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetGroupStore.java` — 目录与数据集树节点存储
- **Create:** `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetStore.java` — 数据集、表节点、字段存储与增量同步
- **Create:** `backend/src/main/java/com/example/governance/bi/BiConfiguration.java` — Spring Bean 装配
- **Create:** `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetController.java` — `/api/bi/datasets/**` 15 个 REST API 端点

### 后端测试清单
- **Create:** `backend/src/test/java/com/example/governance/bi/BiInfrastructureTest.java` — 验证权限路由映射、数据源删除保护与 `BiDialect`
- **Create:** `backend/src/test/java/com/example/governance/bi/engine/BiSqlGuardTest.java` — 验证 SQL/计算字段/参数安全校验
- **Create:** `backend/src/test/java/com/example/governance/bi/engine/BiQueryEngineTest.java` — 双 H2 内存库验证单源直推、Calcite 跨源 Join、SQL 节点、计算字段与限行脱敏
- **Create:** `backend/src/test/java/com/example/governance/bi/dataset/BiDatasetStoreTest.java` — 验证目录防环/重名/非空删除、数据集保存与 `syncFields`
- **Create:** `backend/src/test/java/com/example/governance/bi/dataset/BiDatasetControllerTest.java` — MockMvc 集成测试 CRUD、403/409/400、预览与审计

### 前端文件清单
- **Modify:** `frontend/src/menu-icons.js` — 注册 `bi` 与 `biDataset` 图标
- **Create:** `frontend/src/bi/bi-dataset-model.js` — 关联树操作、模式推导、维度/指标推断、`${param}` 提取纯函数
- **Create:** `frontend/src/bi/bi-dataset-api.js` — `/api/bi/datasets/**` 接口封装
- **Create:** `frontend/tests/bi-dataset.test.js` — 前端模型单元测试
- **Create:** `frontend/src/bi/BiJoinCanvas.vue` — 可视化 Join 画布与连线配置弹框
- **Create:** `frontend/src/bi/BiSqlEditorDialog.vue` — 自定义 SQL 编辑与字段解析弹框
- **Create:** `frontend/src/bi/BiFieldManager.vue` — 维度/指标字段管理与计算字段编辑弹框
- **Create:** `frontend/src/bi/BiDatasetEditor.vue` — 全屏建模工作台
- **Create:** `frontend/src/bi/BiDatasets.vue` — 数据集双栏主工作台（严格遵循 `AGENTS.md`）
- **Modify:** `frontend/src/App.vue` — 挂载 `section === 'bi'` 到 `BiDatasets`

---

### Task 1: 引入 Apache Calcite 依赖与 Flyway V47 双库迁移

**Files:**
- Modify: `backend/pom.xml:31-40`
- Create: `backend/src/main/resources/db/migration/V47__bi_datasets.sql`
- Create: `backend/src/main/resources/db/mysql/V47__bi_datasets.sql`

- [ ] **Step 1: 在 `backend/pom.xml` 添加 `calcite-core` 1.42.0 依赖并排除冲突日志桥接**

在 `backend/pom.xml` 的 `jsqlparser` 依赖下方加入：

```xml
    <dependency>
      <groupId>org.apache.calcite</groupId>
      <artifactId>calcite-core</artifactId>
      <version>1.42.0</version>
      <exclusions>
        <exclusion><groupId>org.slf4j</groupId><artifactId>slf4j-log4j12</artifactId></exclusion>
        <exclusion><groupId>log4j</groupId><artifactId>log4j</artifactId></exclusion>
      </exclusions>
    </dependency>
```

- [ ] **Step 2: 验证 Maven 依赖解析与编译无冲突**

Run: `mvn -f backend/pom.xml test-compile`
Expected: `BUILD SUCCESS`（无类冲突或解析错误）。

- [ ] **Step 3: 创建 PostgreSQL/H2 迁移脚本 `backend/src/main/resources/db/migration/V47__bi_datasets.sql`**

```sql
CREATE TABLE bi_dataset_groups (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    parent_id BIGINT REFERENCES bi_dataset_groups(id),
    name VARCHAR(128) NOT NULL,
    node_type VARCHAR(16) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    owner_id BIGINT NOT NULL REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT bi_dataset_group_type CHECK (node_type IN ('FOLDER', 'DATASET'))
);

CREATE INDEX idx_bi_dataset_groups_parent ON bi_dataset_groups(parent_id, sort_order);

CREATE TABLE bi_datasets (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    group_id BIGINT NOT NULL UNIQUE REFERENCES bi_dataset_groups(id) ON DELETE CASCADE,
    name VARCHAR(160) NOT NULL,
    description VARCHAR(1000) NOT NULL DEFAULT '',
    mode VARCHAR(24) NOT NULL,
    union_json TEXT NOT NULL,
    sql_params_json TEXT NOT NULL,
    created_by BIGINT NOT NULL REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT bi_dataset_mode CHECK (mode IN ('SINGLE_SOURCE', 'FEDERATED'))
);

CREATE TABLE bi_dataset_tables (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    dataset_id BIGINT NOT NULL REFERENCES bi_datasets(id) ON DELETE CASCADE,
    node_key VARCHAR(64) NOT NULL,
    source_id BIGINT NOT NULL REFERENCES data_sources(id),
    table_type VARCHAR(16) NOT NULL,
    catalog_name VARCHAR(255),
    schema_name VARCHAR(255),
    table_name VARCHAR(255),
    sql_text TEXT,
    alias VARCHAR(64) NOT NULL,
    UNIQUE (dataset_id, node_key),
    CONSTRAINT bi_dataset_table_type CHECK (table_type IN ('DB', 'SQL'))
);

CREATE INDEX idx_bi_dataset_tables_source ON bi_dataset_tables(source_id);

CREATE TABLE bi_dataset_fields (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    dataset_id BIGINT NOT NULL REFERENCES bi_datasets(id) ON DELETE CASCADE,
    table_node_key VARCHAR(64),
    origin_name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    data_type VARCHAR(16) NOT NULL,
    field_group VARCHAR(16) NOT NULL,
    is_calculated BOOLEAN NOT NULL DEFAULT FALSE,
    expression TEXT,
    checked BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT bi_dataset_field_type CHECK (data_type IN ('TEXT', 'NUMBER', 'TIME', 'BOOLEAN')),
    CONSTRAINT bi_dataset_field_group CHECK (field_group IN ('DIMENSION', 'MEASURE'))
);

CREATE INDEX idx_bi_dataset_fields_dataset ON bi_dataset_fields(dataset_id, sort_order);

INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order) VALUES
('bi.dataset.read','bi.dataset','BI数据集','read','查看','读取数据集目录树、数据集定义与数据源列表',601),
('bi.dataset.create','bi.dataset','BI数据集','create','新增','创建数据集目录与数据集',602),
('bi.dataset.update','bi.dataset','BI数据集','update','修改','修改数据集目录、定义与字段配置',603),
('bi.dataset.delete','bi.dataset','BI数据集','delete','删除','删除数据集目录与数据集',604),
('bi.dataset.preview','bi.dataset','BI数据集','preview','预览','预览数据集、解析SQL列及校验计算字段',605);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,pc.permission_code
FROM permission_catalog pc
WHERE pc.module_code = 'bi.dataset'
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id=1 AND rp.permission=pc.permission_code);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,NULL,'BI报表','D','/bi','bi','','bi',55,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi' AND parent_id IS NULL);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'数据集','M','/bi/datasets','bi/datasets','','biDataset',10,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='bi' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi/datasets');

INSERT INTO role_menus(role_id,menu_id)
SELECT r.id,m.id
FROM roles r
JOIN menus m ON m.component IN ('bi','bi/datasets')
WHERE r.id=1
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
```

- [ ] **Step 4: 创建 MySQL 8 迁移脚本 `backend/src/main/resources/db/mysql/V47__bi_datasets.sql`**

```sql
CREATE TABLE bi_dataset_groups (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT NULL,
    name VARCHAR(128) NOT NULL,
    node_type VARCHAR(16) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    owner_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(parent_id) REFERENCES bi_dataset_groups(id),
    FOREIGN KEY(owner_id) REFERENCES users(id),
    CONSTRAINT bi_dataset_group_type CHECK (node_type IN ('FOLDER', 'DATASET'))
);

CREATE INDEX idx_bi_dataset_groups_parent ON bi_dataset_groups(parent_id, sort_order);

CREATE TABLE bi_datasets (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL UNIQUE,
    name VARCHAR(160) NOT NULL,
    description VARCHAR(1000) NOT NULL DEFAULT '',
    mode VARCHAR(24) NOT NULL,
    union_json LONGTEXT NOT NULL,
    sql_params_json LONGTEXT NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(group_id) REFERENCES bi_dataset_groups(id) ON DELETE CASCADE,
    FOREIGN KEY(created_by) REFERENCES users(id),
    CONSTRAINT bi_dataset_mode CHECK (mode IN ('SINGLE_SOURCE', 'FEDERATED'))
);

CREATE TABLE bi_dataset_tables (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    dataset_id BIGINT NOT NULL,
    node_key VARCHAR(64) NOT NULL,
    source_id BIGINT NOT NULL,
    table_type VARCHAR(16) NOT NULL,
    catalog_name VARCHAR(255) NULL,
    schema_name VARCHAR(255) NULL,
    table_name VARCHAR(255) NULL,
    sql_text LONGTEXT NULL,
    alias VARCHAR(64) NOT NULL,
    UNIQUE (dataset_id, node_key),
    FOREIGN KEY(dataset_id) REFERENCES bi_datasets(id) ON DELETE CASCADE,
    FOREIGN KEY(source_id) REFERENCES data_sources(id),
    CONSTRAINT bi_dataset_table_type CHECK (table_type IN ('DB', 'SQL'))
);

CREATE INDEX idx_bi_dataset_tables_source ON bi_dataset_tables(source_id);

CREATE TABLE bi_dataset_fields (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    dataset_id BIGINT NOT NULL,
    table_node_key VARCHAR(64) NULL,
    origin_name VARCHAR(255) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    data_type VARCHAR(16) NOT NULL,
    field_group VARCHAR(16) NOT NULL,
    is_calculated BOOLEAN NOT NULL DEFAULT FALSE,
    expression LONGTEXT NULL,
    checked BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY(dataset_id) REFERENCES bi_datasets(id) ON DELETE CASCADE,
    CONSTRAINT bi_dataset_field_type CHECK (data_type IN ('TEXT', 'NUMBER', 'TIME', 'BOOLEAN')),
    CONSTRAINT bi_dataset_field_group CHECK (field_group IN ('DIMENSION', 'MEASURE'))
);

CREATE INDEX idx_bi_dataset_fields_dataset ON bi_dataset_fields(dataset_id, sort_order);

INSERT INTO permission_catalog(permission_code,module_code,module_name,action_code,action_name,description,sort_order) VALUES
('bi.dataset.read','bi.dataset','BI数据集','read','查看','读取数据集目录树、数据集定义与数据源列表',601),
('bi.dataset.create','bi.dataset','BI数据集','create','新增','创建数据集目录与数据集',602),
('bi.dataset.update','bi.dataset','BI数据集','update','修改','修改数据集目录、定义与字段配置',603),
('bi.dataset.delete','bi.dataset','BI数据集','delete','删除','删除数据集目录与数据集',604),
('bi.dataset.preview','bi.dataset','BI数据集','preview','预览','预览数据集、解析SQL列及校验计算字段',605);

INSERT INTO role_permissions(role_id,permission)
SELECT 1,pc.permission_code
FROM permission_catalog pc
WHERE pc.module_code = 'bi.dataset'
  AND EXISTS (SELECT 1 FROM roles WHERE id=1)
  AND NOT EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id=1 AND rp.permission=pc.permission_code);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,NULL,'BI报表','D','/bi','bi','','bi',55,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi' AND parent_id IS NULL);

INSERT INTO menus(id,parent_id,name,menu_type,route_path,component,permission,icon,sort_order,visible,enabled)
SELECT next_id,parent_menu.pid,'数据集','M','/bi/datasets','bi/datasets','','biDataset',10,TRUE,TRUE
FROM (SELECT COALESCE(MAX(id),0)+1 AS next_id FROM menus) menu_ids
JOIN (SELECT MIN(id) AS pid FROM menus WHERE component='bi' AND parent_id IS NULL) parent_menu ON parent_menu.pid IS NOT NULL
WHERE NOT EXISTS (SELECT 1 FROM menus WHERE component='bi/datasets');

INSERT INTO role_menus(role_id,menu_id)
SELECT r.id,m.id
FROM roles r
JOIN menus m ON m.component IN ('bi','bi/datasets')
WHERE r.id=1
  AND NOT EXISTS (SELECT 1 FROM role_menus rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
```

- [ ] **Step 5: 提交 Task 1**

```bash
git add backend/pom.xml backend/src/main/resources/db/migration/V47__bi_datasets.sql backend/src/main/resources/db/mysql/V47__bi_datasets.sql
git commit -m "feat(bi): add calcite dependency and V47 BI dataset migrations"
```

---

### Task 2: 注册权限目录、审计目录与数据源删除保护

**Files:**
- Modify: `backend/src/main/java/com/example/governance/security/PermissionCatalog.java:44-63,171-181,375-381`
- Modify: `backend/src/main/java/com/example/governance/security/AuditCatalog.java:32-40`
- Modify: `backend/src/main/java/com/example/governance/assets/DataSourceStore.java:83-88`
- Test: `backend/src/test/java/com/example/governance/bi/BiInfrastructureTest.java`

- [ ] **Step 1: 编写失败测试 `BiInfrastructureTest.java`**

```java
package com.example.governance.bi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.security.AuditCatalog;
import com.example.governance.security.PermissionCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiInfrastructureTest {
    @Test void permissionAndAuditCatalogIncludeBiDatasetEntries() {
        assertEquals("bi.dataset", PermissionCatalog.moduleForComponent("bi/datasets"));
        assertEquals(Set.of("bi.dataset"), PermissionCatalog.modulesForComponent("bi"));
        assertEquals("bi.dataset.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/datasets/tree"));
        assertEquals("bi.dataset.create", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/folders"));
        assertEquals("bi.dataset.update", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/datasets/12"));
        assertEquals("bi.dataset.delete", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/datasets/12"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/preview"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/sql/parse-fields"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/calc-field/validate"));
        assertEquals("新增BI数据集", AuditCatalog.actionLabel("bi.dataset.create"));
        assertEquals("BI数据集", AuditCatalog.objectTypeLabel("bi_dataset"));
    }

    @Test void dataSourceDeleteRejectsSourceReferencedByBiDataset() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:bi_ref_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE data_sources (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(120), source_type VARCHAR(32), version_profile VARCHAR(64), host VARCHAR(255), port INT, database_name VARCHAR(128), username VARCHAR(128), driver_id BIGINT, extra_options TEXT, password_cipher TEXT)");
        jdbc.execute("CREATE TABLE processing_tasks (id BIGINT PRIMARY KEY, task_type VARCHAR(16))");
        jdbc.execute("CREATE TABLE processing_task_versions (task_id BIGINT, version INT, configuration TEXT)");
        jdbc.execute("CREATE TABLE object_service_draft_refs (source_id BIGINT)");
        jdbc.execute("CREATE TABLE object_service_refs (source_id BIGINT)");
        jdbc.execute("CREATE TABLE bi_dataset_tables (id BIGINT AUTO_INCREMENT PRIMARY KEY, dataset_id BIGINT, node_key VARCHAR(64), source_id BIGINT)");

        var store = new DataSourceStore(jdbc, new CredentialCipher("0123456789abcdef0123456789abcdef"));
        long id = store.create(new DataSourceDefinition("demo", "MYSQL:8.x", "127.0.0.1", 3306, "demo", "root"), "secret");
        jdbc.update("INSERT INTO bi_dataset_tables(dataset_id, node_key, source_id) VALUES (1, 'n_1', ?)", id);

        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        assertThrows(IllegalStateException.class, () -> tx.execute(status -> store.deleteUnused(id)));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -f backend/pom.xml test -Dtest=BiInfrastructureTest`
Expected: FAIL（`PermissionCatalog` 返回 null，`AuditCatalog` 未注册，`DataSourceStore` 未校验 `bi_dataset_tables`）。

- [ ] **Step 3: 更新 `PermissionCatalog.java`**

1. 在 `moduleForComponent`（约 line 44）新增：
```java
            case "bi", "bi/datasets" -> "bi.dataset";
```
2. 在 `modulesForComponent`（约 line 58）新增：
```java
            case "bi" -> Set.of("bi.dataset");
```
3. 在 `buildEntries()` 末尾 `return List.copyOf(values);` 之前新增：
```java
        add(values, "bi.dataset", "BI数据集", "查看", "读取数据集目录树、数据集定义与数据源列表");
        add(values, "bi.dataset", "BI数据集", "新增", "创建数据集目录与数据集");
        add(values, "bi.dataset", "BI数据集", "修改", "修改数据集目录、定义与字段配置");
        add(values, "bi.dataset", "BI数据集", "删除", "删除数据集目录与数据集");
        add(values, "bi.dataset", "BI数据集", "预览", "预览数据集、解析SQL列及校验计算字段");
```
4. 在 `buildRoutes()` 末尾 `return List.copyOf(routes);` 之前新增（注意精确路径放在通配符 `*` 之前）：
```java
        route(routes, "GET", "/api/bi/datasets/tree", "bi.dataset.read");
        route(routes, "POST", "/api/bi/datasets/folders", "bi.dataset.create");
        route(routes, "PUT", "/api/bi/datasets/folders/*", "bi.dataset.update");
        route(routes, "DELETE", "/api/bi/datasets/folders/*", "bi.dataset.delete");
        route(routes, "GET", "/api/bi/datasets/sources", "bi.dataset.read");
        route(routes, "GET", "/api/bi/datasets/sources/*/tables", "bi.dataset.read");
        route(routes, "GET", "/api/bi/datasets/sources/*/columns", "bi.dataset.read");
        route(routes, "POST", "/api/bi/datasets/preview", "bi.dataset.preview");
        route(routes, "POST", "/api/bi/datasets/sql/parse-fields", "bi.dataset.preview");
        route(routes, "POST", "/api/bi/datasets/calc-field/validate", "bi.dataset.preview");
        route(routes, "GET", "/api/bi/datasets/*", "bi.dataset.read");
        route(routes, "POST", "/api/bi/datasets", "bi.dataset.create");
        route(routes, "PUT", "/api/bi/datasets/*", "bi.dataset.update");
        route(routes, "DELETE", "/api/bi/datasets/*", "bi.dataset.delete");
        route(routes, "POST", "/api/bi/datasets/*/sync-fields", "bi.dataset.update");
```

- [ ] **Step 4: 更新 `AuditCatalog.java` 与 `DataSourceStore.java`**

在 `AuditCatalog.java` 的 `ACTIONS` 中补充：
```java
            Map.entry("bi.dataset.folder.create", "新增BI数据集目录"),
            Map.entry("bi.dataset.folder.update", "修改BI数据集目录"),
            Map.entry("bi.dataset.folder.delete", "删除BI数据集目录"),
            Map.entry("bi.dataset.create", "新增BI数据集"),
            Map.entry("bi.dataset.update", "修改BI数据集"),
            Map.entry("bi.dataset.delete", "删除BI数据集"),
            Map.entry("bi.dataset.sync", "同步BI数据集字段"),
```
在 `OBJECT_TYPES` 中补充：
```java
            Map.entry("bi_dataset_folder", "BI数据集目录"),
            Map.entry("bi_dataset", "BI数据集"),
```
在 `DataSourceStore.java` 第 86 行之后、`return jdbc.update("DELETE FROM data_sources WHERE id=?", id) == 1;` 之前插入：
```java
        if (jdbc.queryForObject("SELECT COUNT(*) FROM bi_dataset_tables WHERE source_id=?", Integer.class, id) > 0)
            throw new IllegalStateException("Data source is referenced by a BI dataset");
```

- [ ] **Step 5: 运行测试确认通过**

Run: `mvn -f backend/pom.xml test -Dtest=BiInfrastructureTest,DataSourceDeletionApiTest`
Expected: PASS（全部通过）。

- [ ] **Step 6: 提交 Task 2**

```bash
git add backend/src/main/java/com/example/governance/security/PermissionCatalog.java backend/src/main/java/com/example/governance/security/AuditCatalog.java backend/src/main/java/com/example/governance/assets/DataSourceStore.java backend/src/test/java/com/example/governance/bi/BiInfrastructureTest.java
git commit -m "feat(bi): register permissions, audit entries, and datasource delete guard"
```

---

### Task 3: BI 数据集领域模型与方言工具（`BiDatasetModels`, `BiDialect`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetModels.java`
- Create: `backend/src/main/java/com/example/governance/bi/engine/BiDialect.java`
- Test: `backend/src/test/java/com/example/governance/bi/BiDialectAndModelTest.java`

- [ ] **Step 1: 编写失败测试 `BiDialectAndModelTest.java`**

```java
package com.example.governance.bi;

import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.engine.BiDialect;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BiDialectAndModelTest {
    @Test void resolvesModeAndInfersFieldTypes() {
        var child = new BiDatasetModels.UnionNode("n_2", 2L, "DB", null, "public", "users", null, "t2", "LEFT",
                List.of(new BiDatasetModels.JoinField("user_id", "id")), List.of());
        var rootSame = new BiDatasetModels.UnionNode("n_1", 1L, "DB", null, "sales", "orders", null, "t1", null, List.of(),
                List.of(new BiDatasetModels.UnionNode("n_2", 1L, "DB", null, "sales", "users", null, "t2", "LEFT",
                        List.of(new BiDatasetModels.JoinField("user_id", "id")), List.of())));
        var rootDiff = new BiDatasetModels.UnionNode("n_1", 1L, "DB", null, "sales", "orders", null, "t1", null, List.of(), List.of(child));

        assertEquals("SINGLE_SOURCE", BiDatasetModels.resolveMode(rootSame));
        assertEquals("FEDERATED", BiDatasetModels.resolveMode(rootDiff));

        assertEquals("NUMBER", BiDatasetModels.inferDataType("DECIMAL(12,2)"));
        assertEquals("MEASURE", BiDatasetModels.inferFieldGroup("NUMBER"));
        assertEquals("TIME", BiDatasetModels.inferDataType("TIMESTAMP"));
        assertEquals("DIMENSION", BiDatasetModels.inferFieldGroup("TIME"));
        assertEquals("BOOLEAN", BiDatasetModels.inferDataType("BIT(1)"));
        assertEquals("TEXT", BiDatasetModels.inferDataType("VARCHAR(64)"));
    }

    @Test void wrapsSqlLimitsAcrossDialects() {
        assertEquals("SELECT * FROM (SELECT 1) _bi_lim LIMIT 100", BiDialect.MYSQL.wrapLimit("SELECT 1", 100));
        assertEquals("SELECT * FROM (SELECT 1) _bi_lim LIMIT 100", BiDialect.POSTGRESQL.wrapLimit("SELECT 1", 100));
        assertEquals("SELECT TOP 100 * FROM (SELECT 1) _bi_lim", BiDialect.SQLSERVER.wrapLimit("SELECT 1", 100));
        assertEquals("SELECT * FROM (SELECT 1) _bi_lim WHERE ROWNUM <= 100", BiDialect.ORACLE.wrapLimit("SELECT 1", 100));
        assertEquals("`DS_1`.`sales`.`orders`", BiDialect.CALCITE.qualifyTable("DS_1", "sales", "orders"));
        assertEquals("\"orders\"", BiDialect.POSTGRESQL.quote("orders"));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -f backend/pom.xml test -Dtest=BiDialectAndModelTest`
Expected: FAIL（类不存在）。

- [ ] **Step 3: 创建 `BiDatasetModels.java`**

```java
package com.example.governance.bi.dataset;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Domain records and type-inference helpers for BI datasets. */
public final class BiDatasetModels {
    private BiDatasetModels() {}

    public static final int MAX_NODES = 16;
    public static final Set<String> JOIN_TYPES = Set.of("INNER", "LEFT", "RIGHT");
    public static final Set<String> DATA_TYPES = Set.of("TEXT", "NUMBER", "TIME", "BOOLEAN");
    public static final Set<String> FIELD_GROUPS = Set.of("DIMENSION", "MEASURE");
    public static final Set<String> PARAM_TYPES = Set.of("TEXT", "NUMBER", "TIME", "BOOLEAN");

    public record JoinField(String leftField, String rightField) {}

    public record UnionNode(
            String nodeKey,
            Long sourceId,
            String tableType,
            String catalogName,
            String schemaName,
            String tableName,
            String sqlText,
            String alias,
            String joinType,
            List<JoinField> joinFields,
            List<UnionNode> children) {}

    public record SqlParam(String name, String type, String defaultValue, String description) {}

    public record DatasetField(
            Long id,
            String tableNodeKey,
            String originName,
            String displayName,
            String dataType,
            String fieldGroup,
            boolean isCalculated,
            String expression,
            boolean checked,
            int sortOrder) {}

    public record TreeNode(
            long id,
            Long parentId,
            String name,
            String nodeType,
            int sortOrder,
            Long datasetId,
            String mode,
            Instant updatedAt) {}

    public record DatasetDetail(
            long id,
            long groupId,
            Long parentId,
            String name,
            String description,
            String mode,
            UnionNode union,
            List<SqlParam> sqlParams,
            List<DatasetField> fields,
            Instant createdAt,
            Instant updatedAt) {}

    public record SaveDatasetRequest(
            Long parentId,
            String name,
            String description,
            UnionNode union,
            List<SqlParam> sqlParams,
            List<DatasetField> fields) {}

    public record PreviewRequest(
            UnionNode union,
            List<SqlParam> sqlParams,
            List<DatasetField> fields,
            Map<String, String> paramValues,
            Integer limit) {}

    public record PreviewColumn(String name, String displayName, String dataType, String fieldGroup) {}

    public record PreviewResult(
            List<PreviewColumn> columns,
            List<Map<String, Object>> rows,
            long totalElapsedMs,
            String executedMode) {}

    public static List<UnionNode> flattenNodes(UnionNode root) {
        if (root == null) throw new IllegalArgumentException("数据集必须至少包含一个数据节点");
        var list = new ArrayList<UnionNode>();
        collectNodes(root, list);
        if (list.size() > MAX_NODES) throw new IllegalArgumentException("关联节点数量不能超过 " + MAX_NODES + " 个");
        return List.copyOf(list);
    }

    private static void collectNodes(UnionNode node, List<UnionNode> out) {
        out.add(node);
        if (node.children() != null) {
            for (UnionNode child : node.children()) {
                if (child == null) throw new IllegalArgumentException("关联子节点不能为空");
                collectNodes(child, out);
            }
        }
    }

    public static String resolveMode(UnionNode root) {
        var sourceIds = new LinkedHashSet<Long>();
        for (UnionNode node : flattenNodes(root)) {
            if (node.sourceId() == null || node.sourceId() < 1) throw new IllegalArgumentException("节点缺少有效数据源");
            sourceIds.add(node.sourceId());
        }
        return sourceIds.size() <= 1 ? "SINGLE_SOURCE" : "FEDERATED";
    }

    public static String inferDataType(String rawSqlType) {
        if (rawSqlType == null || rawSqlType.isBlank()) return "TEXT";
        String upper = rawSqlType.toUpperCase(Locale.ROOT);
        if (upper.contains("BOOL") || upper.startsWith("BIT")) return "BOOLEAN";
        if (upper.contains("DATE") || upper.contains("TIME") || upper.contains("YEAR")) return "TIME";
        if (upper.contains("INT") || upper.contains("DECIMAL") || upper.contains("NUMERIC")
                || upper.contains("FLOAT") || upper.contains("DOUBLE") || upper.contains("REAL")
                || upper.contains("NUMBER") || upper.contains("MONEY")) return "NUMBER";
        return "TEXT";
    }

    public static String inferFieldGroup(String dataType) {
        return "NUMBER".equals(dataType) ? "MEASURE" : "DIMENSION";
    }
}
```

- [ ] **Step 4: 创建 `BiDialect.java`**

```java
package com.example.governance.bi.engine;

import org.apache.calcite.avatica.util.Quoting;
import org.apache.calcite.sql.parser.SqlParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Dialect-specific identifier quoting, table qualification, and row limiting. */
public enum BiDialect {
    MYSQL("`", "`", Quoting.BACK_TICK),
    POSTGRESQL("\"", "\"", Quoting.DOUBLE_QUOTE),
    ORACLE("\"", "\"", Quoting.DOUBLE_QUOTE),
    SQLSERVER("[", "]", Quoting.BRACKET),
    H2("\"", "\"", Quoting.DOUBLE_QUOTE),
    CALCITE("`", "`", Quoting.BACK_TICK);

    private final String openQuote;
    private final String closeQuote;
    private final Quoting calciteQuoting;

    BiDialect(String openQuote, String closeQuote, Quoting calciteQuoting) {
        this.openQuote = openQuote;
        this.closeQuote = closeQuote;
        this.calciteQuoting = calciteQuoting;
    }

    public static BiDialect fromSourceType(String sourceType) {
        if (sourceType == null) return POSTGRESQL;
        return switch (sourceType.toUpperCase(Locale.ROOT)) {
            case "MYSQL", "MARIADB", "DORIS", "STARROCKS" -> MYSQL;
            case "POSTGRESQL", "PG", "KINGBASE", "DM" -> POSTGRESQL;
            case "ORACLE" -> ORACLE;
            case "SQLSERVER", "MSSQL" -> SQLSERVER;
            case "H2" -> H2;
            default -> POSTGRESQL;
        };
    }

    public SqlParser.Config calciteParserConfig() {
        return SqlParser.config().withQuoting(calciteQuoting).withCaseSensitive(false);
    }

    public String quote(String identifier) {
        if (identifier == null || identifier.isBlank()) throw new IllegalArgumentException("SQL identifier cannot be blank");
        String escaped = closeQuote.equals("\"")
                ? identifier.replace("\"", "\"\"")
                : closeQuote.equals("`") ? identifier.replace("`", "``")
                : identifier.replace("]", "]]");
        return openQuote + escaped + closeQuote;
    }

    public String qualifyTable(String... parts) {
        List<String> quoted = new ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) quoted.add(quote(part.trim()));
        }
        if (quoted.isEmpty()) throw new IllegalArgumentException("Table name is required");
        return String.join(".", quoted);
    }

    public String wrapLimit(String selectSql, int limit) {
        int safeLimit = Math.max(1, Math.min(1000, limit));
        return switch (this) {
            case SQLSERVER -> "SELECT TOP " + safeLimit + " * FROM (" + selectSql + ") _bi_lim";
            case ORACLE -> "SELECT * FROM (" + selectSql + ") _bi_lim WHERE ROWNUM <= " + safeLimit;
            default -> "SELECT * FROM (" + selectSql + ") _bi_lim LIMIT " + safeLimit;
        };
    }
}
```

- [ ] **Step 5: 运行测试确认通过**

Run: `mvn -f backend/pom.xml test -Dtest=BiDialectAndModelTest`
Expected: PASS。

- [ ] **Step 6: 提交 Task 3**

```bash
git add backend/src/main/java/com/example/governance/bi/dataset/BiDatasetModels.java backend/src/main/java/com/example/governance/bi/engine/BiDialect.java backend/src/test/java/com/example/governance/bi/BiDialectAndModelTest.java
git commit -m "feat(bi): add dataset domain models and SQL dialect helpers"
```

---

### Task 4: 只读 SQL 与计算字段安全校验器（`BiSqlGuard`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/engine/BiSqlGuard.java`
- Test: `backend/src/test/java/com/example/governance/bi/engine/BiSqlGuardTest.java`

- [ ] **Step 1: 编写失败测试 `BiSqlGuardTest.java`**

```java
package com.example.governance.bi.engine;

import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class BiSqlGuardTest {
    @Test void allowsReadOnlySelectWithCteAndUnionAndSubstitutesDeclaredParams() {
        var params = List.of(
                new SqlParam("start_date", "TEXT", "2026-01-01", "开始"),
                new SqlParam("min_amt", "NUMBER", "100", "最小金额"));
        String sql = "WITH base AS (SELECT id, amount FROM orders WHERE order_date >= ${start_date}) "
                + "SELECT id, amount FROM base WHERE amount >= ${min_amt} UNION ALL SELECT 0, 0";
        String compiled = BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, params, Map.of("start_date", "2026-02-01"));
        assertTrue(compiled.contains("'2026-02-01'"));
        assertTrue(compiled.contains("100"));
        assertFalse(compiled.contains("${"));
    }

    @Test void rejectsDmlDdlMultiStatementAndDangerousFunctions() {
        List<String> unsafe = List.of(
                "INSERT INTO t VALUES (1)",
                "UPDATE t SET a = 1",
                "DELETE FROM t",
                "DROP TABLE t",
                "SELECT 1; DELETE FROM t",
                "SELECT SLEEP(5)",
                "SELECT PG_SLEEP(5)",
                "SELECT LOAD_FILE('/etc/passwd')",
                "SELECT * FROM orders INTO OUTFILE '/tmp/a.txt'",
                "SELECT * FROM orders WHERE id = ${undeclared}"
        );
        for (String sql : unsafe) {
            assertThrows(IllegalArgumentException.class,
                    () -> BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, List.of(), Map.of()),
                    "Should reject: " + sql);
        }
    }

    @Test void validatesAndCompilesCalculatedFieldExpressions() {
        var refs = Map.of("amount", "t1.`amount`", "cost", "t1.`cost`");
        String compiled = BiSqlGuard.compileCalcExpression("ROUND(([amount] - [cost]) / NULLIF([amount], 0), 2)", refs, BiDialect.MYSQL);
        assertEquals("ROUND((t1.`amount` - t1.`cost`) / NULLIF(t1.`amount`, 0), 2)", compiled);

        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("[unknown_col] + 1", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("SLEEP(5)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("(SELECT MAX(id) FROM users)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("[amount]; DROP TABLE x", refs, BiDialect.MYSQL));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -f backend/pom.xml test -Dtest=BiSqlGuardTest`
Expected: FAIL（`BiSqlGuard` 未定义）。

- [ ] **Step 3: 创建 `BiSqlGuard.java`**

```java
package com.example.governance.bi.engine;

import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SubSelect;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.parser.SqlParser;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dual JSqlParser + Apache Calcite read-only SQL guard and calculated-field compiler. */
public final class BiSqlGuard {
    private BiSqlGuard() {}

    private static final Pattern PARAM_PATTERN = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final Pattern FIELD_REF_PATTERN = Pattern.compile("\\[([^\\]\\r\\n]+)]");
    private static final Pattern TIME_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}([ T]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,6})?)?)?$");
    private static final Set<String> DANGEROUS_FUNCTIONS = Set.of(
            "SLEEP", "BENCHMARK", "LOAD_FILE", "PG_SLEEP", "XP_CMDSHELL", "UTL_HTTP",
            "DBMS_PIPE", "SYSTEM", "EXEC", "EVAL", "WAITFOR");
    private static final Set<String> CALC_ALLOWED_FUNCTIONS = Set.of(
            "COALESCE", "NULLIF", "IFNULL", "ROUND", "ABS", "CEIL", "CEILING", "FLOOR", "MOD", "POWER",
            "UPPER", "LOWER", "SUBSTRING", "SUBSTR", "TRIM", "LTRIM", "RTRIM", "CONCAT", "LENGTH", "CHAR_LENGTH",
            "CAST", "SUM", "AVG", "COUNT", "MIN", "MAX");

    public static String validateAndBindSql(String rawSql, BiDialect dialect, List<SqlParam> declaredParams, Map<String, String> paramValues) {
        if (rawSql == null || rawSql.isBlank()) throw new IllegalArgumentException("SQL 语句不能为空");
        String trimmed = rawSql.trim();
        while (trimmed.endsWith(";")) trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("SQL 语句不能为空");

        String bound = bindParameters(trimmed, declaredParams, paramValues);
        assertReadOnlyByJsqlParser(bound);
        assertReadOnlyByCalcite(bound, dialect);
        return bound;
    }

    private static String bindParameters(String sql, List<SqlParam> declaredParams, Map<String, String> paramValues) {
        Map<String, SqlParam> catalog = new HashMap<>();
        if (declaredParams != null) {
            for (SqlParam p : declaredParams) {
                if (p == null || p.name() == null || !p.name().matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    throw new IllegalArgumentException("SQL 参数名不合法");
                }
                catalog.put(p.name(), p);
            }
        }
        Matcher matcher = PARAM_PATTERN.matcher(sql);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            SqlParam def = catalog.get(name);
            if (def == null) throw new IllegalArgumentException("SQL 引用了未声明的参数: " + name);
            String val = paramValues != null && paramValues.containsKey(name) ? paramValues.get(name) : def.defaultValue();
            String literal = toSqlLiteral(def.type(), val, name);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(literal));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String toSqlLiteral(String type, String value, String paramName) {
        if (value == null) return "NULL";
        String normalizedType = type == null ? "TEXT" : type.toUpperCase(Locale.ROOT);
        return switch (normalizedType) {
            case "NUMBER" -> {
                String v = value.trim();
                if (!v.matches("-?\\d+(\\.\\d+)?")) throw new IllegalArgumentException("数值参数格式错误: " + paramName);
                yield v;
            }
            case "BOOLEAN" -> {
                String v = value.trim().toLowerCase(Locale.ROOT);
                if (!"true".equals(v) && !"false".equals(v)) throw new IllegalArgumentException("布尔参数仅支持 true/false: " + paramName);
                yield v.toUpperCase(Locale.ROOT);
            }
            case "TIME" -> {
                String v = value.trim();
                if (!TIME_PATTERN.matcher(v).matches()) throw new IllegalArgumentException("时间参数格式不合法: " + paramName);
                yield "'" + v + "'";
            }
            default -> "'" + value.replace("'", "''") + "'";
        };
    }

    private static void assertReadOnlyByJsqlParser(String sql) {
        try {
            var statements = CCJSqlParserUtil.parseStatements(sql);
            if (statements.getStatements().size() != 1) {
                throw new IllegalArgumentException("仅允许执行单条只读 SELECT 查询");
            }
            Statement stmt = statements.getStatements().get(0);
            if (!(stmt instanceof Select select)) {
                throw new IllegalArgumentException("仅允许 SELECT / WITH 只读查询");
            }
            if (select.getSelectBody() == null) throw new IllegalArgumentException("无效的 SELECT 语句");
            String bodyText = select.toString().toUpperCase(Locale.ROOT);
            if (bodyText.contains(" INTO OUTFILE ") || bodyText.contains(" INTO DUMPFILE ")) {
                throw new IllegalArgumentException("禁止文件导出类 SQL 语法");
            }
            // Walk AST functions to block dangerous calls
            new TablesNamesFinder() {
                @Override public void visit(Function function) {
                    String fn = function.getName() == null ? "" : function.getName().toUpperCase(Locale.ROOT);
                    if (DANGEROUS_FUNCTIONS.contains(fn)) {
                        throw new IllegalArgumentException("禁止调用危险函数: " + fn);
                    }
                    super.visit(function);
                }
            }.getTableList(select);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("SQL 语法校验未通过: " + ex.getMessage());
        }
    }

    private static void assertReadOnlyByCalcite(String sql, BiDialect dialect) {
        try {
            SqlParser parser = SqlParser.create(sql, dialect.calciteParserConfig());
            SqlNode node = parser.parseQuery();
            SqlKind kind = node.getKind();
            if (kind != SqlKind.SELECT && kind != SqlKind.UNION && kind != SqlKind.INTERSECT
                    && kind != SqlKind.EXCEPT && kind != SqlKind.ORDER_BY && kind != SqlKind.WITH) {
                throw new IllegalArgumentException("Calcite 仅允许只读查询语句");
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            // Allow valid native dialect queries that JSqlParser already verified as read-only SELECT,
            // except reject obvious multi-statement or DDL/DML markers.
            String upper = sql.toUpperCase(Locale.ROOT);
            if (upper.contains(";")) throw new IllegalArgumentException("禁止多语句 SQL");
        }
    }

    public static String compileCalcExpression(String rawExpression, Map<String, String> fieldSqlRefs, BiDialect dialect) {
        if (rawExpression == null || rawExpression.isBlank()) {
            throw new IllegalArgumentException("计算字段表达式不能为空");
        }
        String trimmed = rawExpression.trim();
        if (trimmed.contains(";")) throw new IllegalArgumentException("计算字段表达式不能包含分号");

        Matcher matcher = FIELD_REF_PATTERN.matcher(trimmed);
        StringBuilder compiled = new StringBuilder();
        while (matcher.find()) {
            String fieldName = matcher.group(1);
            String sqlRef = fieldSqlRefs.get(fieldName);
            if (sqlRef == null) throw new IllegalArgumentException("计算字段引用了不存在的字段: [" + fieldName + "]");
            matcher.appendReplacement(compiled, Matcher.quoteReplacement(sqlRef));
        }
        matcher.appendTail(compiled);
        String result = compiled.toString();

        try {
            Expression expr = CCJSqlParserUtil.parseExpression(result);
            expr.accept(new net.sf.jsqlparser.expression.ExpressionVisitorAdapter() {
                @Override public void visit(SubSelect subSelect) {
                    throw new IllegalArgumentException("计算字段表达式禁止包含子查询");
                }
                @Override public void visit(Function function) {
                    String fn = function.getName() == null ? "" : function.getName().toUpperCase(Locale.ROOT);
                    if (DANGEROUS_FUNCTIONS.contains(fn) || !CALC_ALLOWED_FUNCTIONS.contains(fn)) {
                        throw new IllegalArgumentException("计算字段不支持该函数: " + fn);
                    }
                    super.visit(function);
                }
            });
            // Also ensure wrapping in SELECT parses cleanly in JSqlParser
            CCJSqlParserUtil.parse("SELECT " + result + " AS __calc_check FROM _bi_dummy");
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("计算字段表达式语法错误: " + ex.getMessage());
        }
        return result;
    }
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -f backend/pom.xml test -Dtest=BiSqlGuardTest`
Expected: PASS。

- [ ] **Step 5: 提交 Task 4**

```bash
git add backend/src/main/java/com/example/governance/bi/engine/BiSqlGuard.java backend/src/test/java/com/example/governance/bi/engine/BiSqlGuardTest.java
git commit -m "feat(bi): add BiSqlGuard read-only SQL and calculated field validator"
```

---

### Task 5: 关联树 SQL 编译器与 Calcite 联邦/单源执行引擎

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/engine/BiDatasetSqlBuilder.java`
- Create: `backend/src/main/java/com/example/governance/bi/engine/BiQueryEngine.java`
- Test: `backend/src/test/java/com/example/governance/bi/engine/BiQueryEngineTest.java`

- [ ] **Step 1: 编写失败测试 `BiQueryEngineTest.java`**

```java
package com.example.governance.bi.engine;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiQueryEngineTest {
    @Test void executesSingleSourceAndFederatedCalciteJoinWithCalculatedFields() throws Exception {
        String dbA = "jdbc:h2:mem:bi_a_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        String dbB = "jdbc:h2:mem:bi_b_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection ca = DriverManager.getConnection(dbA, "sa", ""); Statement sa = ca.createStatement()) {
            sa.execute("CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT, amount DECIMAL(10,2), cost DECIMAL(10,2))");
            sa.execute("INSERT INTO orders VALUES (1, 101, 200.00, 120.00), (2, 102, 80.00, 50.00)");
        }
        try (Connection cb = DriverManager.getConnection(dbB, "sa", ""); Statement sb = cb.createStatement()) {
            sb.execute("CREATE TABLE customers (id INT PRIMARY KEY, name VARCHAR(64), region VARCHAR(32))");
            sb.execute("INSERT INTO customers VALUES (101, 'Alice', 'East'), (102, 'Bob', 'West')");
        }

        var appDs = new DriverManagerDataSource("jdbc:h2:mem:bi_app_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(appDs);
        jdbc.execute("CREATE TABLE data_sources (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(120), source_type VARCHAR(32), version_profile VARCHAR(64), host VARCHAR(255), port INT, database_name VARCHAR(128), username VARCHAR(128), driver_id BIGINT, extra_options TEXT, password_cipher TEXT)");
        var store = new DataSourceStore(jdbc, new CredentialCipher("0123456789abcdef0123456789abcdef"));
        long idA = store.create(new DataSourceDefinition("dsA", "H2:2.x", "localhost", 9092, "dbA", "sa"), "pwA");
        long idB = store.create(new DataSourceDefinition("dsB", "H2:2.x", "localhost", 9092, "dbB", "sa"), "pwB");

        BiQueryEngine.DataSourceLookup provider = id -> new DriverManagerDataSource(id == idA ? dbA : dbB, "sa", "");
        var engine = new BiQueryEngine(store, provider);

        // 1. Single source SQL + calculated field
        var singleUnion = new UnionNode("n_1", idA, "SQL", null, null, null,
                "SELECT id, amount, cost FROM orders WHERE amount >= ${min_amt}", "t1", null, List.of(), List.of());
        var singleFields = List.of(
                new DatasetField(null, "n_1", "id", "订单ID", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "amount", "金额", "NUMBER", "MEASURE", false, null, true, 1),
                new DatasetField(null, "n_1", "cost", "成本", "NUMBER", "MEASURE", false, null, false, 2),
                new DatasetField(null, null, "calc_profit", "毛利", "NUMBER", "MEASURE", true, "[amount] - [cost]", true, 3)
        );
        var singleRes = engine.preview(new PreviewRequest(
                singleUnion,
                List.of(new SqlParam("min_amt", "NUMBER", "100", "")),
                singleFields,
                Map.of("min_amt", "100"),
                50));
        assertEquals("SINGLE_SOURCE", singleRes.executedMode());
        assertEquals(1, singleRes.rows().size());
        assertEquals(3, singleRes.columns().size());
        assertEquals(0, new java.math.BigDecimal("80.00").compareTo(new java.math.BigDecimal(String.valueOf(singleRes.rows().get(0).get("毛利")))));

        // 2. Federated Calcite cross-DB LEFT JOIN
        var childNode = new UnionNode("n_2", idB, "DB", null, null, "CUSTOMERS", null, "t2", "LEFT",
                List.of(new JoinField("CUSTOMER_ID", "ID")), List.of());
        var fedRoot = new UnionNode("n_1", idA, "DB", null, null, "ORDERS", null, "t1", null, List.of(), List.of(childNode));
        var fedFields = List.of(
                new DatasetField(null, "n_1", "ID", "订单ID", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_2", "NAME", "客户名称", "TEXT", "DIMENSION", false, null, true, 1),
                new DatasetField(null, "n_1", "AMOUNT", "金额", "NUMBER", "MEASURE", false, null, true, 2)
        );
        var fedRes = engine.preview(new PreviewRequest(fedRoot, List.of(), fedFields, Map.of(), 10));
        assertEquals("FEDERATED", fedRes.executedMode());
        assertEquals(2, fedRes.rows().size());
        assertTrue(fedRes.rows().stream().anyMatch(r -> "Alice".equals(r.get("客户名称"))));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -f backend/pom.xml test -Dtest=BiQueryEngineTest`
Expected: FAIL（`BiDatasetSqlBuilder` 和 `BiQueryEngine` 未定义）。

- [ ] **Step 3: 创建 `BiDatasetSqlBuilder.java`**

```java
package com.example.governance.bi.engine;

import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.*;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Compiles structured UnionNode trees and dataset fields into executable SQL. */
public final class BiDatasetSqlBuilder {
    private BiDatasetSqlBuilder() {}

    public record CompiledQuery(String sql, List<PreviewColumn> columns, Set<Long> sourceIds, String mode) {}

    public static CompiledQuery build(
            UnionNode root,
            List<SqlParam> sqlParams,
            List<DatasetField> fields,
            Map<String, String> paramValues,
            Map<Long, BiDialect> sourceDialects,
            boolean federated) {
        List<UnionNode> nodes = BiDatasetModels.flattenNodes(root);
        Map<String, String> aliasByKey = new HashMap<>();
        Set<Long> sourceIds = new HashSet<>();
        int index = 1;
        for (UnionNode n : nodes) {
            if (n.nodeKey() == null || n.nodeKey().isBlank()) throw new IllegalArgumentException("节点缺少 nodeKey");
            if (aliasByKey.containsKey(n.nodeKey())) throw new IllegalArgumentException("重复的节点标识: " + n.nodeKey());
            aliasByKey.put(n.nodeKey(), "t" + index++);
            sourceIds.add(n.sourceId());
        }

        BiDialect dialect = federated ? BiDialect.CALCITE : sourceDialects.getOrDefault(root.sourceId(), BiDialect.POSTGRESQL);
        StringBuilder fromClause = new StringBuilder();
        fromClause.append(renderNodeSource(root, aliasByKey.get(root.nodeKey()), dialect, sqlParams, paramValues, federated));
        appendChildJoins(root, aliasByKey, dialect, sqlParams, paramValues, federated, fromClause);

        Map<String, String> calcRefMap = new HashMap<>();
        if (fields != null) {
            for (DatasetField f : fields) {
                if (!f.isCalculated() && f.tableNodeKey() != null) {
                    String nodeAlias = aliasByKey.get(f.tableNodeKey());
                    if (nodeAlias != null) {
                        String qualified = nodeAlias + "." + dialect.quote(f.originName());
                        calcRefMap.putIfAbsent(f.originName(), qualified);
                        if (f.displayName() != null && !f.displayName().isBlank()) {
                            calcRefMap.putIfAbsent(f.displayName(), qualified);
                        }
                    }
                }
            }
        }

        StringBuilder selectList = new StringBuilder();
        List<PreviewColumn> columns = new java.util.ArrayList<>();
        Set<String> usedDisplay = new HashSet<>();
        if (fields != null) {
            for (DatasetField f : fields) {
                if (!f.checked()) continue;
                String display = (f.displayName() == null || f.displayName().isBlank()) ? f.originName() : f.displayName().trim();
                if (!usedDisplay.add(display)) throw new IllegalArgumentException("输出字段展示名称重复: " + display);
                String expr;
                if (f.isCalculated()) {
                    expr = BiSqlGuard.compileCalcExpression(f.expression(), calcRefMap, dialect);
                } else {
                    String nodeAlias = aliasByKey.get(f.tableNodeKey());
                    if (nodeAlias == null) throw new IllegalArgumentException("字段所属节点不存在: " + f.tableNodeKey());
                    expr = nodeAlias + "." + dialect.quote(f.originName());
                }
                if (selectList.length() > 0) selectList.append(", ");
                selectList.append(expr).append(" AS ").append(dialect.quote(display));
                columns.add(new PreviewColumn(f.originName(), display, f.dataType(), f.fieldGroup()));
            }
        }
        if (columns.isEmpty()) throw new IllegalArgumentException("数据集至少需要勾选一个输出字段");

        String rawSelect = "SELECT " + selectList + " FROM " + fromClause;
        return new CompiledQuery(rawSelect, List.copyOf(columns), Set.copyOf(sourceIds), federated ? "FEDERATED" : "SINGLE_SOURCE");
    }

    private static String renderNodeSource(
            UnionNode node,
            String alias,
            BiDialect dialect,
            List<SqlParam> sqlParams,
            Map<String, String> paramValues,
            boolean federated) {
        if ("SQL".equalsIgnoreCase(node.tableType())) {
            String boundSql = BiSqlGuard.validateAndBindSql(node.sqlText(), dialect, sqlParams, paramValues);
            return "(" + boundSql + ") AS " + alias;
        }
        if ("DB".equalsIgnoreCase(node.tableType())) {
            String qualified = federated
                    ? dialect.qualifyTable("DS_" + node.sourceId(), node.tableName())
                    : dialect.qualifyTable(node.catalogName(), node.schemaName(), node.tableName());
            return qualified + " AS " + alias;
        }
        throw new IllegalArgumentException("不支持的数据节点类型: " + node.tableType());
    }

    private static void appendChildJoins(
            UnionNode parent,
            Map<String, String> aliasByKey,
            BiDialect dialect,
            List<SqlParam> sqlParams,
            Map<String, String> paramValues,
            boolean federated,
            StringBuilder out) {
        if (parent.children() == null) return;
        String parentAlias = aliasByKey.get(parent.nodeKey());
        for (UnionNode child : parent.children()) {
            String joinType = child.joinType() == null ? "" : child.joinType().toUpperCase(java.util.Locale.ROOT);
            if (!BiDatasetModels.JOIN_TYPES.contains(joinType)) throw new IllegalArgumentException("不支持的 Join 类型: " + child.joinType());
            if (child.joinFields() == null || child.joinFields().isEmpty()) {
                throw new IllegalArgumentException("关联节点必须配置至少一组关联字段");
            }
            String childAlias = aliasByKey.get(child.nodeKey());
            out.append(" ").append(joinType).append(" JOIN ")
               .append(renderNodeSource(child, childAlias, dialect, sqlParams, paramValues, federated))
               .append(" ON ");
            for (int i = 0; i < child.joinFields().size(); i++) {
                JoinField jf = child.joinFields().get(i);
                if (jf.leftField() == null || jf.leftField().isBlank() || jf.rightField() == null || jf.rightField().isBlank()) {
                    throw new IllegalArgumentException("关联字段名不能为空");
                }
                if (i > 0) out.append(" AND ");
                out.append(parentAlias).append(".").append(dialect.quote(jf.leftField().trim()))
                   .append(" = ")
                   .append(childAlias).append(".").append(dialect.quote(jf.rightField().trim()));
            }
            appendChildJoins(child, aliasByKey, dialect, sqlParams, paramValues, federated, out);
        }
    }
}
```

- [ ] **Step 4: 创建 `BiQueryEngine.java`**

```java
package com.example.governance.bi.engine;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.*;
import org.apache.calcite.adapter.jdbc.JdbcSchema;
import org.apache.calcite.jdbc.CalciteConnection;
import org.apache.calcite.schema.SchemaPlus;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Dual-path query engine: single-source pushdown and Apache Calcite federated execution. */
public class BiQueryEngine {
    @FunctionalInterface
    public interface DataSourceLookup {
        DataSource get(long sourceId) throws java.security.GeneralSecurityException;
    }

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;
    private static final int QUERY_TIMEOUT_SECONDS = 30;

    private final DataSourceStore dataSourceStore;
    private final DataSourceLookup dataSourceProvider;

    public BiQueryEngine(DataSourceStore dataSourceStore, ExecutionDataSourceProvider dataSourceProvider) {
        this(dataSourceStore, dataSourceProvider::get);
    }

    public BiQueryEngine(DataSourceStore dataSourceStore, DataSourceLookup dataSourceProvider) {
        this.dataSourceStore = dataSourceStore;
        this.dataSourceProvider = dataSourceProvider;
    }

    public PreviewResult preview(PreviewRequest request) {
        if (request == null || request.union() == null) throw new IllegalArgumentException("预览请求缺少数据集关联定义");
        int limit = request.limit() == null ? DEFAULT_LIMIT : Math.max(1, Math.min(MAX_LIMIT, request.limit()));
        String mode = BiDatasetModels.resolveMode(request.union());
        boolean federated = "FEDERATED".equals(mode);

        List<UnionNode> nodes = BiDatasetModels.flattenNodes(request.union());
        Map<Long, BiDialect> dialects = new HashMap<>();
        List<DataSourceDefinition> definitions = new ArrayList<>();
        for (UnionNode node : nodes) {
            DataSourceDefinition def = dataSourceStore.find(node.sourceId())
                    .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + node.sourceId()));
            definitions.add(def);
            dialects.put(node.sourceId(), BiDialect.fromSourceType(def.type()));
        }

        BiDatasetSqlBuilder.CompiledQuery compiled = BiDatasetSqlBuilder.build(
                request.union(),
                request.sqlParams(),
                request.fields(),
                request.paramValues(),
                dialects,
                federated);

        long start = System.currentTimeMillis();
        try {
            List<Map<String, Object>> rows = federated
                    ? executeFederated(compiled, limit)
                    : executeSingleSource(request.union().sourceId(), dialects.get(request.union().sourceId()), compiled, limit);
            return new PreviewResult(compiled.columns(), rows, System.currentTimeMillis() - start, mode);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(sanitizeMessage(ex.getMessage(), definitions), ex);
        }
    }

    public List<DatasetField> parseSqlFields(long sourceId, String sqlText, List<SqlParam> sqlParams, Map<String, String> paramValues) {
        DataSourceDefinition def = dataSourceStore.find(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + sourceId));
        BiDialect dialect = BiDialect.fromSourceType(def.type());
        String bound = BiSqlGuard.validateAndBindSql(sqlText, dialect, sqlParams, paramValues);
        String limitedSql = dialect.wrapLimit(bound, 1);

        try (Connection conn = dataSourceProvider.get(sourceId).getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(1);
            try (ResultSet rs = stmt.executeQuery(limitedSql)) {
                ResultSetMetaData meta = rs.getMetaData();
                List<DatasetField> fields = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    String colName = meta.getColumnLabel(i);
                    if (colName == null || colName.isBlank()) colName = meta.getColumnName(i);
                    String type = BiDatasetModels.inferDataType(meta.getColumnTypeName(i));
                    String group = BiDatasetModels.inferFieldGroup(type);
                    fields.add(new DatasetField(null, null, colName, colName, type, group, false, null, true, i - 1));
                }
                return List.copyOf(fields);
            }
        } catch (Exception ex) {
            throw new IllegalArgumentException("解析 SQL 字段失败: " + sanitizeMessage(ex.getMessage(), List.of(def)));
        }
    }

    private List<Map<String, Object>> executeSingleSource(long sourceId, BiDialect dialect, BiDatasetSqlBuilder.CompiledQuery compiled, int limit) throws Exception {
        String finalSql = dialect.wrapLimit(compiled.sql(), limit);
        try (Connection conn = dataSourceProvider.get(sourceId).getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(limit);
            try (ResultSet rs = stmt.executeQuery(finalSql)) {
                return readRows(rs, compiled.columns(), limit);
            }
        }
    }

    private List<Map<String, Object>> executeFederated(BiDatasetSqlBuilder.CompiledQuery compiled, int limit) throws Exception {
        Properties props = new Properties();
        props.setProperty("caseSensitive", "false");
        props.setProperty("unquotedCasing", "TO_LOWER");
        try (Connection raw = DriverManager.getConnection("jdbc:calcite:", props);
             CalciteConnection calcite = raw.unwrap(CalciteConnection.class)) {
            SchemaPlus root = calcite.getRootSchema();
            for (Long sourceId : compiled.sourceIds()) {
                DataSource ds = dataSourceProvider.get(sourceId);
                String schemaName = "DS_" + sourceId;
                root.add(schemaName, JdbcSchema.create(root, schemaName, ds, null, null));
            }
            String finalSql = BiDialect.CALCITE.wrapLimit(compiled.sql(), limit);
            try (Statement stmt = calcite.createStatement()) {
                stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                stmt.setMaxRows(limit);
                try (ResultSet rs = stmt.executeQuery(finalSql)) {
                    return readRows(rs, compiled.columns(), limit);
                }
            }
        }
    }

    private static List<Map<String, Object>> readRows(ResultSet rs, List<PreviewColumn> columns, int limit) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next() && rows.size() < limit) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < columns.size(); i++) {
                row.put(columns.get(i).displayName(), rs.getObject(i + 1));
            }
            rows.add(row);
        }
        return List.copyOf(rows);
    }

    static String sanitizeMessage(String message, List<DataSourceDefinition> defs) {
        if (message == null || message.isBlank()) return "查询执行失败，请检查数据集配置或数据源连接";
        String out = message.replaceAll("(?i)(password|passwd|pwd)=[^;&\\s]+", "$1=******");
        for (DataSourceDefinition d : defs) {
            if (d.host() != null && !d.host().isBlank()) out = out.replace(d.host(), "[host]");
        }
        return out;
    }
}
```

- [ ] **Step 5: 运行测试确认通过**

Run: `mvn -f backend/pom.xml test -Dtest=BiQueryEngineTest`
Expected: PASS（`SINGLE_SOURCE` 与 `FEDERATED` Calcite 跨库 Join 测试均通过）。

- [ ] **Step 6: 提交 Task 5**

```bash
git add backend/src/main/java/com/example/governance/bi/engine/BiDatasetSqlBuilder.java backend/src/main/java/com/example/governance/bi/engine/BiQueryEngine.java backend/src/test/java/com/example/governance/bi/engine/BiQueryEngineTest.java
git commit -m "feat(bi): implement BiDatasetSqlBuilder and Calcite federated BiQueryEngine"
```

---

### Task 6: 持久化层与 Spring 配置（`BiDatasetGroupStore`, `BiDatasetStore`, `BiConfiguration`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetGroupStore.java`
- Create: `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetStore.java`
- Create: `backend/src/main/java/com/example/governance/bi/BiConfiguration.java`
- Test: `backend/src/test/java/com/example/governance/bi/dataset/BiDatasetStoreTest.java`

- [ ] **Step 1: 编写失败测试 `BiDatasetStoreTest.java`**

```java
package com.example.governance.bi.dataset;

import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiDatasetStoreTest {
    @Test void managesFoldersDatasetsAndSyncFields() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:bi_store_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE users (id BIGINT PRIMARY KEY)");
        jdbc.execute("INSERT INTO users VALUES (1)");
        jdbc.execute("CREATE TABLE data_sources (id BIGINT PRIMARY KEY)");
        jdbc.execute("INSERT INTO data_sources VALUES (1)");
        jdbc.execute("CREATE TABLE bi_dataset_groups (id BIGINT AUTO_INCREMENT PRIMARY KEY, parent_id BIGINT REFERENCES bi_dataset_groups(id), name VARCHAR(128) NOT NULL, node_type VARCHAR(16) NOT NULL, sort_order INT NOT NULL DEFAULT 0, owner_id BIGINT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE bi_datasets (id BIGINT AUTO_INCREMENT PRIMARY KEY, group_id BIGINT NOT NULL UNIQUE REFERENCES bi_dataset_groups(id) ON DELETE CASCADE, name VARCHAR(160) NOT NULL, description VARCHAR(1000) NOT NULL DEFAULT '', mode VARCHAR(24) NOT NULL, union_json TEXT NOT NULL, sql_params_json TEXT NOT NULL, created_by BIGINT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE bi_dataset_tables (id BIGINT AUTO_INCREMENT PRIMARY KEY, dataset_id BIGINT NOT NULL REFERENCES bi_datasets(id) ON DELETE CASCADE, node_key VARCHAR(64) NOT NULL, source_id BIGINT NOT NULL, table_type VARCHAR(16) NOT NULL, catalog_name VARCHAR(255), schema_name VARCHAR(255), table_name VARCHAR(255), sql_text TEXT, alias VARCHAR(64) NOT NULL)");
        jdbc.execute("CREATE TABLE bi_dataset_fields (id BIGINT AUTO_INCREMENT PRIMARY KEY, dataset_id BIGINT NOT NULL REFERENCES bi_datasets(id) ON DELETE CASCADE, table_node_key VARCHAR(64), origin_name VARCHAR(255) NOT NULL, display_name VARCHAR(255) NOT NULL, data_type VARCHAR(16) NOT NULL, field_group VARCHAR(16) NOT NULL, is_calculated BOOLEAN NOT NULL DEFAULT FALSE, expression TEXT, checked BOOLEAN NOT NULL DEFAULT TRUE, sort_order INT NOT NULL DEFAULT 0)");

        var tx = new DataSourceTransactionManager(ds);
        var groupStore = new BiDatasetGroupStore(jdbc, tx);
        var datasetStore = new BiDatasetStore(jdbc, tx, new ObjectMapper());

        long folderId = groupStore.createFolder(null, "销售分析", 1L);
        assertThrows(IllegalStateException.class, () -> groupStore.createFolder(null, "销售分析", 1L));

        var req = new SaveDatasetRequest(
                folderId, "订单明细", "说明",
                new UnionNode("n_1", 1L, "DB", null, "PUBLIC", "ORDERS", null, "t1", null, List.of(), List.of()),
                List.of(),
                List.of(new DatasetField(null, "n_1", "ID", "订单ID", "NUMBER", "MEASURE", false, null, true, 0)));
        long datasetId = datasetStore.create(req, 1L);

        // Non-empty folder cannot be deleted
        assertThrows(IllegalStateException.class, () -> groupStore.deleteFolder(folderId));

        // Sync adds new field while preserving existing displayName
        int added = datasetStore.syncNodeFields(datasetId, "n_1", List.of(
                new DatasetField(null, "n_1", "ID", "ID", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "CITY", "CITY", "TEXT", "DIMENSION", false, null, true, 1)));
        assertEquals(1, added);
        var detail = datasetStore.find(datasetId).orElseThrow();
        assertEquals(2, detail.fields().size());
        assertEquals("订单ID", detail.fields().get(0).displayName());

        assertTrue(datasetStore.delete(datasetId));
        assertTrue(groupStore.deleteFolder(folderId));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -f backend/pom.xml test -Dtest=BiDatasetStoreTest`
Expected: FAIL（类不存在）。

- [ ] **Step 3: 创建 `BiDatasetGroupStore.java`**

```java
package com.example.governance.bi.dataset;

import com.example.governance.bi.dataset.BiDatasetModels.TreeNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;

/** Stores folder and dataset tree nodes with sibling uniqueness and cycle checks. */
public class BiDatasetGroupStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public BiDatasetGroupStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    public List<TreeNode> listTree(String keyword) {
        String sql = """
            SELECT g.id, g.parent_id, g.name, g.node_type, g.sort_order, d.id AS dataset_id, d.mode, g.updated_at
            FROM bi_dataset_groups g
            LEFT JOIN bi_datasets d ON d.group_id = g.id
            ORDER BY g.sort_order ASC, g.id ASC
            """;
        List<TreeNode> all = jdbc.query(sql, (rs, row) -> new TreeNode(
                rs.getLong("id"),
                rs.getObject("parent_id") == null ? null : rs.getLong("parent_id"),
                rs.getString("name"),
                rs.getString("node_type"),
                rs.getInt("sort_order"),
                rs.getObject("dataset_id") == null ? null : rs.getLong("dataset_id"),
                rs.getString("mode"),
                toInstant(rs.getTimestamp("updated_at"))));
        if (keyword == null || keyword.isBlank()) return all;
        String lower = keyword.trim().toLowerCase(java.util.Locale.ROOT);
        return all.stream().filter(n -> n.name().toLowerCase(java.util.Locale.ROOT).contains(lower) || "FOLDER".equals(n.nodeType())).toList();
    }

    public long createFolder(Long parentId, String name, long ownerId) {
        String cleanName = requireName(name);
        return tx.execute(status -> {
            if (parentId != null) assertFolderExists(parentId);
            assertSiblingUnique(parentId, cleanName, "FOLDER", null);
            var key = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bi_dataset_groups(parent_id, name, node_type, sort_order, owner_id) VALUES (?, ?, 'FOLDER', 0, ?)",
                        new String[]{"id"});
                if (parentId == null) ps.setNull(1, java.sql.Types.BIGINT); else ps.setLong(1, parentId);
                ps.setString(2, cleanName);
                ps.setLong(3, ownerId);
                return ps;
            }, key);
            return Objects.requireNonNull(key.getKey()).longValue();
        });
    }

    public boolean updateFolder(long id, Long parentId, String name) {
        String cleanName = requireName(name);
        return Boolean.TRUE.equals(tx.execute(status -> {
            var existing = jdbc.queryForList("SELECT id, node_type FROM bi_dataset_groups WHERE id=?", id);
            if (existing.isEmpty() || !"FOLDER".equals(existing.get(0).get("node_type"))) return false;
            if (parentId != null) {
                if (parentId == id) throw new IllegalArgumentException("目录不能移动到自身下");
                assertFolderExists(parentId);
                if (isDescendant(id, parentId)) throw new IllegalArgumentException("不能将目录移动到其子目录下");
            }
            assertSiblingUnique(parentId, cleanName, "FOLDER", id);
            return jdbc.update("UPDATE bi_dataset_groups SET parent_id=?, name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?", parentId, cleanName, id) == 1;
        }));
    }

    public boolean deleteFolder(long id) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            var existing = jdbc.queryForList("SELECT id, node_type FROM bi_dataset_groups WHERE id=?", id);
            if (existing.isEmpty() || !"FOLDER".equals(existing.get(0).get("node_type"))) return false;
            int children = jdbc.queryForObject("SELECT COUNT(*) FROM bi_dataset_groups WHERE parent_id=?", Integer.class, id);
            if (children > 0) throw new IllegalStateException("目录非空，请先移除子目录或数据集");
            return jdbc.update("DELETE FROM bi_dataset_groups WHERE id=?", id) == 1;
        }));
    }

    void assertFolderExists(long folderId) {
        Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM bi_dataset_groups WHERE id=? AND node_type='FOLDER'", Integer.class, folderId);
        if (cnt == null || cnt == 0) throw new IllegalArgumentException("父目录不存在");
    }

    void assertSiblingUnique(Long parentId, String name, String nodeType, Long excludeGroupId) {
        String sql = parentId == null
                ? "SELECT COUNT(*) FROM bi_dataset_groups WHERE parent_id IS NULL AND name=? AND node_type=? AND (? IS NULL OR id<>?)"
                : "SELECT COUNT(*) FROM bi_dataset_groups WHERE parent_id=? AND name=? AND node_type=? AND (? IS NULL OR id<>?)";
        Integer cnt = parentId == null
                ? jdbc.queryForObject(sql, Integer.class, name, nodeType, excludeGroupId, excludeGroupId)
                : jdbc.queryForObject(sql, Integer.class, parentId, name, nodeType, excludeGroupId, excludeGroupId);
        if (cnt != null && cnt > 0) throw new IllegalStateException("同级下已存在同名节点: " + name);
    }

    private boolean isDescendant(long rootId, long targetId) {
        Long cur = targetId;
        while (cur != null) {
            if (cur == rootId) return true;
            var rows = jdbc.queryForList("SELECT parent_id FROM bi_dataset_groups WHERE id=?", Long.class, cur);
            cur = rows.isEmpty() ? null : rows.get(0);
        }
        return false;
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 128) throw new IllegalArgumentException("名称不能为空且不超过128字符");
        return name.trim();
    }

    private static java.time.Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
```

- [ ] **Step 4: 创建 `BiDatasetStore.java` 与 `BiConfiguration.java`**

```java
package com.example.governance.bi.dataset;

import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Transactional persistence for BI datasets, table/SQL nodes, and field definitions. */
public class BiDatasetStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;

    public BiDatasetStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.mapper = mapper;
    }

    public long create(SaveDatasetRequest req, long ownerId) {
        validateRequest(req);
        String mode = BiDatasetModels.resolveMode(req.union());
        String unionJson = writeJson(req.union());
        String paramsJson = writeJson(req.sqlParams() == null ? List.of() : req.sqlParams());

        return tx.execute(status -> {
            var groupStore = new BiDatasetGroupStore(jdbc, tx.getTransactionManager());
            if (req.parentId() != null) groupStore.assertFolderExists(req.parentId());
            groupStore.assertSiblingUnique(req.parentId(), req.name().trim(), "DATASET", null);

            var groupKey = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bi_dataset_groups(parent_id, name, node_type, sort_order, owner_id) VALUES (?, ?, 'DATASET', 0, ?)",
                        new String[]{"id"});
                if (req.parentId() == null) ps.setNull(1, java.sql.Types.BIGINT); else ps.setLong(1, req.parentId());
                ps.setString(2, req.name().trim());
                ps.setLong(3, ownerId);
                return ps;
            }, groupKey);
            long groupId = Objects.requireNonNull(groupKey.getKey()).longValue();

            var dsKey = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO bi_datasets(group_id, name, description, mode, union_json, sql_params_json, created_by) VALUES (?, ?, ?, ?, ?, ?, ?)",
                        new String[]{"id"});
                ps.setLong(1, groupId);
                ps.setString(2, req.name().trim());
                ps.setString(3, req.description() == null ? "" : req.description().trim());
                ps.setString(4, mode);
                ps.setString(5, unionJson);
                ps.setString(6, paramsJson);
                ps.setLong(7, ownerId);
                return ps;
            }, dsKey);
            long datasetId = Objects.requireNonNull(dsKey.getKey()).longValue();

            replaceTablesAndFields(datasetId, req.union(), req.fields());
            return datasetId;
        });
    }

    public boolean update(long datasetId, SaveDatasetRequest req) {
        validateRequest(req);
        String mode = BiDatasetModels.resolveMode(req.union());
        String unionJson = writeJson(req.union());
        String paramsJson = writeJson(req.sqlParams() == null ? List.of() : req.sqlParams());

        return Boolean.TRUE.equals(tx.execute(status -> {
            var rows = jdbc.queryForList("SELECT group_id FROM bi_datasets WHERE id=?", Long.class, datasetId);
            if (rows.isEmpty()) return false;
            long groupId = rows.get(0);
            var groupStore = new BiDatasetGroupStore(jdbc, tx.getTransactionManager());
            if (req.parentId() != null) groupStore.assertFolderExists(req.parentId());
            groupStore.assertSiblingUnique(req.parentId(), req.name().trim(), "DATASET", groupId);

            jdbc.update("UPDATE bi_dataset_groups SET parent_id=?, name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    req.parentId(), req.name().trim(), groupId);
            jdbc.update("UPDATE bi_datasets SET name=?, description=?, mode=?, union_json=?, sql_params_json=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    req.name().trim(), req.description() == null ? "" : req.description().trim(), mode, unionJson, paramsJson, datasetId);

            replaceTablesAndFields(datasetId, req.union(), req.fields());
            return true;
        }));
    }

    public boolean delete(long datasetId) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            var rows = jdbc.queryForList("SELECT group_id FROM bi_datasets WHERE id=?", Long.class, datasetId);
            if (rows.isEmpty()) return false;
            long groupId = rows.get(0);
            jdbc.update("DELETE FROM bi_datasets WHERE id=?", datasetId);
            jdbc.update("DELETE FROM bi_dataset_groups WHERE id=?", groupId);
            return true;
        }));
    }

    public Optional<DatasetDetail> find(long datasetId) {
        var rows = jdbc.query("""
            SELECT d.id, d.group_id, g.parent_id, d.name, d.description, d.mode, d.union_json, d.sql_params_json, d.created_at, d.updated_at
            FROM bi_datasets d
            JOIN bi_dataset_groups g ON g.id = d.group_id
            WHERE d.id = ?
            """, (rs, row) -> new DatasetDetail(
                rs.getLong("id"),
                rs.getLong("group_id"),
                rs.getObject("parent_id") == null ? null : rs.getLong("parent_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("mode"),
                readJson(rs.getString("union_json"), new TypeReference<UnionNode>() {}),
                readJson(rs.getString("sql_params_json"), new TypeReference<List<SqlParam>>() {}),
                fields(datasetId),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at"))), datasetId);
        return rows.stream().findFirst();
    }

    public int syncNodeFields(long datasetId, String nodeKey, List<DatasetField> discovered) {
        return tx.execute(status -> {
            List<DatasetField> existing = fields(datasetId);
            Set<String> knownOrigins = new HashSet<>();
            Set<String> usedDisplays = new HashSet<>();
            int maxSort = -1;
            for (DatasetField f : existing) {
                usedDisplays.add(f.displayName());
                if (Objects.equals(nodeKey, f.tableNodeKey()) && !f.isCalculated()) {
                    knownOrigins.add(f.originName());
                }
                maxSort = Math.max(maxSort, f.sortOrder());
            }
            int added = 0;
            for (DatasetField cand : discovered) {
                if (!knownOrigins.contains(cand.originName())) {
                    String display = cand.displayName();
                    while (usedDisplays.contains(display)) display = display + "_" + cand.tableNodeKey();
                    usedDisplays.add(display);
                    jdbc.update("""
                        INSERT INTO bi_dataset_fields(dataset_id, table_node_key, origin_name, display_name, data_type, field_group, is_calculated, expression, checked, sort_order)
                        VALUES (?, ?, ?, ?, ?, ?, FALSE, NULL, TRUE, ?)
                        """, datasetId, nodeKey, cand.originName(), display, cand.dataType(), cand.fieldGroup(), ++maxSort);
                    added++;
                }
            }
            jdbc.update("UPDATE bi_datasets SET updated_at=CURRENT_TIMESTAMP WHERE id=?", datasetId);
            return added;
        });
    }

    public List<DatasetField> fields(long datasetId) {
        return jdbc.query("""
            SELECT id, table_node_key, origin_name, display_name, data_type, field_group, is_calculated, expression, checked, sort_order
            FROM bi_dataset_fields WHERE dataset_id=? ORDER BY sort_order ASC, id ASC
            """, (rs, row) -> new DatasetField(
                rs.getLong("id"),
                rs.getString("table_node_key"),
                rs.getString("origin_name"),
                rs.getString("display_name"),
                rs.getString("data_type"),
                rs.getString("field_group"),
                rs.getBoolean("is_calculated"),
                rs.getString("expression"),
                rs.getBoolean("checked"),
                rs.getInt("sort_order")), datasetId);
    }

    private void replaceTablesAndFields(long datasetId, UnionNode root, List<DatasetField> fields) {
        jdbc.update("DELETE FROM bi_dataset_tables WHERE dataset_id=?", datasetId);
        jdbc.update("DELETE FROM bi_dataset_fields WHERE dataset_id=?", datasetId);

        List<UnionNode> nodes = BiDatasetModels.flattenNodes(root);
        int idx = 1;
        for (UnionNode n : nodes) {
            jdbc.update("""
                INSERT INTO bi_dataset_tables(dataset_id, node_key, source_id, table_type, catalog_name, schema_name, table_name, sql_text, alias)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, datasetId, n.nodeKey(), n.sourceId(), n.tableType(), n.catalogName(), n.schemaName(), n.tableName(), n.sqlText(),
                    n.alias() != null && !n.alias().isBlank() ? n.alias() : "t" + idx);
            idx++;
        }

        Set<String> displays = new HashSet<>();
        for (int i = 0; i < fields.size(); i++) {
            DatasetField f = fields.get(i);
            String display = f.displayName().trim();
            if (!displays.add(display)) throw new IllegalArgumentException("字段展示名称重复: " + display);
            jdbc.update("""
                INSERT INTO bi_dataset_fields(dataset_id, table_node_key, origin_name, display_name, data_type, field_group, is_calculated, expression, checked, sort_order)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, datasetId, f.isCalculated() ? null : f.tableNodeKey(), f.originName(), display,
                    f.dataType(), f.fieldGroup(), f.isCalculated(), f.expression(), f.checked(), i);
        }
    }

    private void validateRequest(SaveDatasetRequest req) {
        if (req == null || req.name() == null || req.name().isBlank() || req.name().trim().length() > 160) {
            throw new IllegalArgumentException("数据集名称不能为空且不超过160字符");
        }
        if (req.union() == null) throw new IllegalArgumentException("数据集必须配置至少一个表或SQL节点");
        if (req.fields() == null || req.fields().isEmpty()) throw new IllegalArgumentException("数据集必须包含至少一个字段");
    }

    private String writeJson(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception ex) { throw new IllegalArgumentException("JSON 序列化失败", ex); }
    }

    private <T> T readJson(String json, TypeReference<T> ref) {
        try { return mapper.readValue(json, ref); }
        catch (Exception ex) { throw new IllegalStateException("存储的数据集配置损坏", ex); }
    }

    private static java.time.Instant toInstant(Timestamp ts) { return ts == null ? null : ts.toInstant(); }
}
```

```java
package com.example.governance.bi;

import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
public class BiConfiguration {
    @Bean BiDatasetGroupStore biDatasetGroupStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        return new BiDatasetGroupStore(jdbc, txManager);
    }

    @Bean BiDatasetStore biDatasetStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        return new BiDatasetStore(jdbc, txManager, mapper);
    }

    @Bean BiQueryEngine biQueryEngine(DataSourceStore dataSourceStore, ExecutionDataSourceProvider executionDataSourceProvider) {
        return new BiQueryEngine(dataSourceStore, executionDataSourceProvider);
    }
}
```

- [ ] **Step 5: 运行测试确认通过**

Run: `mvn -f backend/pom.xml test -Dtest=BiDatasetStoreTest`
Expected: PASS。

- [ ] **Step 6: 提交 Task 6**

```bash
git add backend/src/main/java/com/example/governance/bi/dataset/BiDatasetGroupStore.java backend/src/main/java/com/example/governance/bi/dataset/BiDatasetStore.java backend/src/main/java/com/example/governance/bi/BiConfiguration.java backend/src/test/java/com/example/governance/bi/dataset/BiDatasetStoreTest.java
git commit -m "feat(bi): add dataset group/definition persistence stores and configuration"
```

---

### Task 7: REST 控制器与集成测试（`BiDatasetController`, `BiDatasetControllerTest`）

**Files:**
- Create: `backend/src/main/java/com/example/governance/bi/dataset/BiDatasetController.java`
- Test: `backend/src/test/java/com/example/governance/bi/dataset/BiDatasetControllerTest.java`

- [ ] **Step 1: 创建 `BiDatasetController.java`**

```java
package com.example.governance.bi.dataset;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.*;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.bi.engine.BiSqlGuard;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/bi/datasets")
public class BiDatasetController {
    private final BiDatasetGroupStore groups;
    private final BiDatasetStore datasets;
    private final BiQueryEngine engine;
    private final DataSourceStore dataSources;
    private final DatabaseInspector inspector;
    private final AuditLog audit;

    public BiDatasetController(
            BiDatasetGroupStore groups,
            BiDatasetStore datasets,
            BiQueryEngine engine,
            DataSourceStore dataSources,
            DatabaseInspector inspector,
            AuditLog audit) {
        this.groups = groups;
        this.datasets = datasets;
        this.engine = engine;
        this.dataSources = dataSources;
        this.inspector = inspector;
        this.audit = audit;
    }

    public record FolderRequest(Long parentId, String name) {}
    public record SourceSummary(long id, String name, String type, String database) {}
    public record ParseSqlRequest(long sourceId, String sqlText, List<SqlParam> sqlParams, Map<String, String> paramValues) {}
    public record ValidateCalcRequest(List<DatasetField> fields, String expression) {}

    private static long userId(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof AccountPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return principal.id();
    }

    @GetMapping("/tree")
    public List<TreeNode> tree(@RequestParam(required = false) String keyword) {
        return groups.listTree(keyword);
    }

    @PostMapping("/folders")
    public ResponseEntity<Map<String, Long>> createFolder(@RequestBody FolderRequest req, Authentication auth) {
        try {
            long id = groups.createFolder(req.parentId(), req.name(), userId(auth));
            audit.success(auth, "bi.dataset.folder.create", "bi_dataset_folder", id);
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
        } catch (IllegalStateException ex) { throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage()); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage()); }
    }

    @PutMapping("/folders/{id}")
    public ResponseEntity<Void> updateFolder(@PathVariable long id, @RequestBody FolderRequest req, Authentication auth) {
        try {
            if (!groups.updateFolder(id, req.parentId(), req.name())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            audit.success(auth, "bi.dataset.folder.update", "bi_dataset_folder", id);
            return ResponseEntity.noContent().build();
        } catch (IllegalStateException ex) { throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage()); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage()); }
    }

    @DeleteMapping("/folders/{id}")
    public ResponseEntity<Void> deleteFolder(@PathVariable long id, Authentication auth) {
        try {
            if (!groups.deleteFolder(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            audit.success(auth, "bi.dataset.folder.delete", "bi_dataset_folder", id);
            return ResponseEntity.noContent().build();
        } catch (IllegalStateException ex) { throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage()); }
    }

    @GetMapping("/sources")
    public List<SourceSummary> sources() {
        return dataSources.list().stream()
                .map(e -> new SourceSummary(e.id(), e.definition().name(), e.definition().type(), e.definition().database()))
                .toList();
    }

    @GetMapping("/sources/{sourceId}/tables")
    public List<DatabaseInspector.Table> tables(
            @PathVariable long sourceId,
            @RequestParam(required = false) String catalog,
            @RequestParam(required = false) String schema) {
        DataSourceDefinition def = dataSources.find(sourceId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据源不存在"));
        try {
            return inspector.tables(def, dataSourcesPassword(sourceId), catalog, schema);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "获取数据表失败");
        }
    }

    @GetMapping("/sources/{sourceId}/columns")
    public List<DatasetField> columns(
            @PathVariable long sourceId,
            @RequestParam(required = false) String catalog,
            @RequestParam(required = false) String schema,
            @RequestParam String table) {
        DataSourceDefinition def = dataSources.find(sourceId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据源不存在"));
        try {
            var cols = inspector.columns(def, dataSourcesPassword(sourceId), catalog, schema, table);
            List<DatasetField> result = new java.util.ArrayList<>();
            for (int i = 0; i < cols.size(); i++) {
                var c = cols.get(i);
                String dataType = BiDatasetModels.inferDataType(c.type());
                result.add(new DatasetField(null, null, c.name(), c.name(), dataType, BiDatasetModels.inferFieldGroup(dataType), false, null, true, i));
            }
            return List.copyOf(result);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "获取字段元数据失败");
        }
    }

    @GetMapping("/{id}")
    public DatasetDetail get(@PathVariable long id) {
        return datasets.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));
    }

    @PostMapping
    public ResponseEntity<Map<String, Long>> create(@RequestBody SaveDatasetRequest req, Authentication auth) {
        try {
            long id = datasets.create(req, userId(auth));
            audit.success(auth, "bi.dataset.create", "bi_dataset", id);
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
        } catch (IllegalStateException ex) { throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage()); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage()); }
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> update(@PathVariable long id, @RequestBody SaveDatasetRequest req, Authentication auth) {
        try {
            if (!datasets.update(id, req)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            audit.success(auth, "bi.dataset.update", "bi_dataset", id);
            return ResponseEntity.noContent().build();
        } catch (IllegalStateException ex) { throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage()); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage()); }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        if (!datasets.delete(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        audit.success(auth, "bi.dataset.delete", "bi_dataset", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/sync-fields")
    public Map<String, Integer> syncFields(@PathVariable long id, Authentication auth) {
        DatasetDetail detail = datasets.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));
        int added = 0;
        for (UnionNode node : BiDatasetModels.flattenNodes(detail.union())) {
            List<DatasetField> discovered;
            if ("SQL".equalsIgnoreCase(node.tableType())) {
                discovered = engine.parseSqlFields(node.sourceId(), node.sqlText(), detail.sqlParams(), Map.of())
                        .stream().map(f -> new DatasetField(null, node.nodeKey(), f.originName(), f.displayName(), f.dataType(), f.fieldGroup(), false, null, true, f.sortOrder())).toList();
            } else {
                discovered = columns(node.sourceId(), node.catalogName(), node.schemaName(), node.tableName())
                        .stream().map(f -> new DatasetField(null, node.nodeKey(), f.originName(), f.displayName(), f.dataType(), f.fieldGroup(), false, null, true, f.sortOrder())).toList();
            }
            added += datasets.syncNodeFields(id, node.nodeKey(), discovered);
        }
        audit.success(auth, "bi.dataset.sync", "bi_dataset", id);
        return Map.of("added", added);
    }

    @PostMapping("/preview")
    public PreviewResult preview(@RequestBody PreviewRequest req) {
        try { return engine.preview(req); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage()); }
        catch (IllegalStateException ex) { throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, ex.getMessage()); }
    }

    @PostMapping("/sql/parse-fields")
    public List<DatasetField> parseSqlFields(@RequestBody ParseSqlRequest req) {
        try { return engine.parseSqlFields(req.sourceId(), req.sqlText(), req.sqlParams(), req.paramValues()); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage()); }
    }

    @PostMapping("/calc-field/validate")
    public Map<String, Object> validateCalc(@RequestBody ValidateCalcRequest req) {
        try {
            Map<String, String> refs = new HashMap<>();
            if (req.fields() != null) {
                for (DatasetField f : req.fields()) {
                    if (!f.isCalculated()) {
                        refs.putIfAbsent(f.originName(), "t1." + BiDialect.CALCITE.quote(f.originName()));
                        if (f.displayName() != null) refs.putIfAbsent(f.displayName(), "t1." + BiDialect.CALCITE.quote(f.originName()));
                    }
                }
            }
            BiSqlGuard.compileCalcExpression(req.expression(), refs, BiDialect.CALCITE);
            return Map.of("valid", true, "dataType", "NUMBER");
        } catch (IllegalArgumentException ex) {
            return Map.of("valid", false, "error", ex.getMessage());
        }
    }

    private String dataSourcesPassword(long sourceId) throws GeneralSecurityException {
        return dataSources.passwordForExecution(sourceId);
    }
}
```

注意：`DataSourceStore.passwordForExecution` 默认为包级私有，需将其修改为 `public String passwordForExecution(long id) throws GeneralSecurityException`（或注入 `ExecutionDataSourceProvider` 并直接复用 `DatabaseInspector`；将 `DataSourceStore.passwordForExecution` 保持受控且仅限服务端内部服务调用最简洁，注意保持 Javadoc 警示不通过 API 暴露）。请在 Task 7 同步修改 `DataSourceStore.java` 第 108 行增加 `public` 修饰符。

- [ ] **Step 2: 编写集成测试 `BiDatasetControllerTest.java`**

```java
package com.example.governance.bi.dataset;

import com.example.governance.GovernanceApplication;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:bi_ctrl_api;DB_CLOSE_DELAY=-1",
        "governance.realtime-poll-ms=3600000",
        "governance.schedule-poll-ms=3600000"
})
class BiDatasetControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM bi_dataset_fields");
        jdbc.update("DELETE FROM bi_dataset_tables");
        jdbc.update("DELETE FROM bi_datasets");
        jdbc.update("DELETE FROM bi_dataset_groups");
        jdbc.update("DELETE FROM data_sources");
        jdbc.update("DELETE FROM user_roles");
        jdbc.update("DELETE FROM role_permissions");
        jdbc.update("DELETE FROM users");
        jdbc.update("DELETE FROM roles");
        jdbc.update("DELETE FROM departments");

        jdbc.update("INSERT INTO departments(id,name) VALUES (10,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (10,'biuser',?,10,TRUE,'v')", encoder.encode("password"));
        jdbc.update("INSERT INTO roles(id,name) VALUES (10,'birole')");
        jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (10,10)");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (20,'src1','MYSQL','MYSQL:8.x','127.0.0.1',3306,'demo','root','cipher')");
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login").with(csrf()).param("username", "biuser").param("password", "password"))
                .andExpect(status().isNoContent()).andReturn().getRequest().getSession(false);
    }

    @Test void enforcesRbacAndCoversFolderDatasetLifecycle() throws Exception {
        var session = login();
        mvc.perform(get("/api/bi/datasets/tree").session(session)).andExpect(status().isForbidden());

        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES (10,'bi.dataset.read'),(10,'bi.dataset.create'),(10,'bi.dataset.update'),(10,'bi.dataset.delete'),(10,'bi.dataset.preview'),(10,'datasource.source.delete')");

        String folderRes = mvc.perform(post("/api/bi/datasets/folders").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parentId\":null,\"name\":\"财务目录\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long folderId = mapper.readTree(folderRes).get("id").asLong();

        // Duplicate sibling folder returns 409
        mvc.perform(post("/api/bi/datasets/folders").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"parentId\":null,\"name\":\"财务目录\"}"))
                .andExpect(status().isConflict());

        String datasetBody = """
                {
                  "parentId": %d,
                  "name": "发票数据集",
                  "description": "测试",
                  "union": {
                    "nodeKey": "n_1", "sourceId": 20, "tableType": "DB", "schemaName": "demo", "tableName": "invoices", "alias": "t1", "children": []
                  },
                  "sqlParams": [],
                  "fields": [
                    { "tableNodeKey": "n_1", "originName": "id", "displayName": "ID", "dataType": "NUMBER", "fieldGroup": "MEASURE", "isCalculated": false, "checked": true, "sortOrder": 0 }
                  ]
                }
                """.formatted(folderId);
        String dsRes = mvc.perform(post("/api/bi/datasets").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(datasetBody))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long datasetId = mapper.readTree(dsRes).get("id").asLong();

        // Referenced datasource cannot be deleted (409)
        mvc.perform(delete("/api/data-sources/20").session(session).with(csrf())).andExpect(status().isConflict());

        // Non-empty folder cannot be deleted (409)
        mvc.perform(delete("/api/bi/datasets/folders/" + folderId).session(session).with(csrf())).andExpect(status().isConflict());

        // Validate calc field endpoint
        mvc.perform(post("/api/bi/datasets/calc-field/validate").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fields\":[{\"originName\":\"id\",\"displayName\":\"ID\",\"isCalculated\":false}],\"expression\":\"[id] * 2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));

        // Cleanup dataset then folder
        mvc.perform(delete("/api/bi/datasets/" + datasetId).session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/bi/datasets/folders/" + folderId).session(session).with(csrf())).andExpect(status().isNoContent());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.create'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.delete'", Integer.class));
    }
}
```

- [ ] **Step 3: 运行测试确认通过**

Run: `mvn -f backend/pom.xml test -Dtest=BiDatasetControllerTest`
Expected: PASS。

- [ ] **Step 4: 提交 Task 7**

```bash
git add backend/src/main/java/com/example/governance/assets/DataSourceStore.java backend/src/main/java/com/example/governance/bi/dataset/BiDatasetController.java backend/src/test/java/com/example/governance/bi/dataset/BiDatasetControllerTest.java
git commit -m "feat(bi): add BiDatasetController REST APIs and integration tests"
```

---

### Task 8: 前端数据模型、API 封装与菜单图标挂载

**Files:**
- Modify: `frontend/src/menu-icons.js:24-54`
- Create: `frontend/src/bi/bi-dataset-model.js`
- Create: `frontend/src/bi/bi-dataset-api.js`
- Create: `frontend/tests/bi-dataset.test.js`

- [ ] **Step 1: 编写失败单元测试 `frontend/tests/bi-dataset.test.js`**

```javascript
import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import {
  extractSqlParams,
  flattenUnionNodes,
  removeUnionNode,
  resolveDatasetMode,
  nextNodeKey,
  mergeDiscoveredFields
} from '../src/bi/bi-dataset-model.js'

test('extracts unique SQL parameter names in appearance order', () => {
  assert.deepEqual(
    extractSqlParams('SELECT * FROM t WHERE d >= ${start_date} AND d <= ${end_date} AND x = ${start_date}'),
    ['start_date', 'end_date']
  )
})

test('resolves single-source vs federated mode from union tree', () => {
  const tree = {
    nodeKey: 'n_1', sourceId: 1, tableType: 'DB', tableName: 'orders', alias: 't1',
    children: [{ nodeKey: 'n_2', sourceId: 2, tableType: 'DB', tableName: 'users', alias: 't2', joinType: 'LEFT', joinFields: [], children: [] }]
  }
  assert.equal(resolveDatasetMode(tree), 'FEDERATED')
  assert.equal(flattenUnionNodes(tree).length, 2)
  assert.equal(nextNodeKey(tree), 'n_3')

  const trimmed = removeUnionNode(tree, 'n_2')
  assert.equal(resolveDatasetMode(trimmed), 'SINGLE_SOURCE')
  assert.equal(flattenUnionNodes(trimmed).length, 1)
})

test('merges discovered columns without duplicating existing node fields', () => {
  const existing = [{ tableNodeKey: 'n_1', originName: 'id', displayName: '编号', dataType: 'NUMBER', fieldGroup: 'MEASURE', isCalculated: false, checked: true }]
  const incoming = [
    { originName: 'id', displayName: 'id', dataType: 'NUMBER', fieldGroup: 'MEASURE' },
    { originName: 'name', displayName: 'name', dataType: 'TEXT', fieldGroup: 'DIMENSION' }
  ]
  const merged = mergeDiscoveredFields(existing, 'n_1', incoming)
  assert.equal(merged.length, 2)
  assert.equal(merged[0].displayName, '编号')
  assert.equal(merged[1].originName, 'name')
})
```

- [ ] **Step 2: 运行测试确认失败**

Run: `node --test frontend/tests/bi-dataset.test.js`
Expected: FAIL（模块未找到）。

- [ ] **Step 3: 更新 `frontend/src/menu-icons.js` 并创建 `bi-dataset-model.js` 与 `bi-dataset-api.js`**

在 `frontend/src/menu-icons.js` 的 `menuIconPaths` 和 `labels` 中分别添加：
```javascript
  bi: 'M3 4h18v14H3zM7 14v-3m5 3V8m5 6v-5M8 21h8',
  biDataset: 'M4 5h7v6H4zM13 5h7v6h-7zM4 13h7v6H4zM13 16h7M16.5 13v6',
```
与：
```javascript
  bi: 'BI报表',
  biDataset: '数据集',
```

创建 `frontend/src/bi/bi-dataset-model.js`：
```javascript
export function extractSqlParams(sql) {
  if (!sql) return []
  const seen = new Set()
  const out = []
  const re = /\$\{([A-Za-z_][A-Za-z0-9_]*)\}/g
  let m
  while ((m = re.exec(sql)) !== null) {
    if (!seen.has(m[1])) {
      seen.add(m[1])
      out.push(m[1])
    }
  }
  return out
}

export function flattenUnionNodes(root) {
  if (!root) return []
  const list = []
  const walk = node => {
    list.push(node)
    for (const child of node.children || []) walk(child)
  }
  walk(root)
  return list
}

export function resolveDatasetMode(root) {
  const ids = new Set(flattenUnionNodes(root).map(n => n.sourceId).filter(Boolean))
  return ids.size > 1 ? 'FEDERATED' : 'SINGLE_SOURCE'
}

export function nextNodeKey(root) {
  let max = 0
  for (const n of flattenUnionNodes(root)) {
    const m = /^n_(\d+)$/.exec(n.nodeKey || '')
    if (m) max = Math.max(max, Number(m[1]))
  }
  return `n_${max + 1}`
}

export function findUnionNode(root, nodeKey) {
  if (!root) return null
  if (root.nodeKey === nodeKey) return root
  for (const child of root.children || []) {
    const found = findUnionNode(child, nodeKey)
    if (found) return found
  }
  return null
}

export function removeUnionNode(root, targetKey) {
  if (!root || root.nodeKey === targetKey) return null
  return {
    ...root,
    children: (root.children || []).filter(c => c.nodeKey !== targetKey).map(c => removeUnionNode(c, targetKey))
  }
}

export function mergeDiscoveredFields(existingFields, nodeKey, discoveredColumns) {
  const current = Array.isArray(existingFields) ? [...existingFields] : []
  const existingKeys = new Set(current.filter(f => !f.isCalculated && f.tableNodeKey === nodeKey).map(f => f.originName))
  const usedDisplays = new Set(current.map(f => f.displayName))
  for (const col of discoveredColumns || []) {
    if (existingKeys.has(col.originName)) continue
    let display = col.displayName || col.originName
    let suffix = 2
    while (usedDisplays.has(display)) {
      display = `${col.originName}_${suffix++}`
    }
    usedDisplays.add(display)
    current.push({
      tableNodeKey: nodeKey,
      originName: col.originName,
      displayName: display,
      dataType: col.dataType || 'TEXT',
      fieldGroup: col.fieldGroup || 'DIMENSION',
      isCalculated: false,
      expression: null,
      checked: true,
      sortOrder: current.length
    })
  }
  return current
}
```

创建 `frontend/src/bi/bi-dataset-api.js`：
```javascript
import { authorizedRequest } from '../auth.js'

async function jsonRequest(url, options = {}) {
  const response = await authorizedRequest(url, options)
  if (!response.ok) {
    const payload = await response.json().catch(() => null)
    throw new Error(payload?.message || payload?.error || `请求失败 (${response.status})`)
  }
  if (response.status === 204) return null
  return response.json()
}

export const biDatasetApi = {
  tree: (keyword = '') => jsonRequest(`/api/bi/datasets/tree${keyword ? `?keyword=${encodeURIComponent(keyword)}` : ''}`),
  createFolder: body => jsonRequest('/api/bi/datasets/folders', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  updateFolder: (id, body) => jsonRequest(`/api/bi/datasets/folders/${id}`, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  deleteFolder: id => jsonRequest(`/api/bi/datasets/folders/${id}`, { method: 'DELETE' }),
  sources: () => jsonRequest('/api/bi/datasets/sources'),
  tables: (sourceId, catalog = '', schema = '') => jsonRequest(`/api/bi/datasets/sources/${sourceId}/tables?catalog=${encodeURIComponent(catalog || '')}&schema=${encodeURIComponent(schema || '')}`),
  columns: (sourceId, catalog = '', schema = '', table) => jsonRequest(`/api/bi/datasets/sources/${sourceId}/columns?catalog=${encodeURIComponent(catalog || '')}&schema=${encodeURIComponent(schema || '')}&table=${encodeURIComponent(table)}`),
  get: id => jsonRequest(`/api/bi/datasets/${id}`),
  create: body => jsonRequest('/api/bi/datasets', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  update: (id, body) => jsonRequest(`/api/bi/datasets/${id}`, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  remove: id => jsonRequest(`/api/bi/datasets/${id}`, { method: 'DELETE' }),
  syncFields: id => jsonRequest(`/api/bi/datasets/${id}/sync-fields`, { method: 'POST' }),
  preview: body => jsonRequest('/api/bi/datasets/preview', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  parseSqlFields: body => jsonRequest('/api/bi/datasets/sql/parse-fields', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  validateCalcField: body => jsonRequest('/api/bi/datasets/calc-field/validate', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `node --test frontend/tests/bi-dataset.test.js`
Expected: PASS（3 个测试全部通过）。

- [ ] **Step 5: 提交 Task 8**

```bash
git add frontend/src/menu-icons.js frontend/src/bi/bi-dataset-model.js frontend/src/bi/bi-dataset-api.js frontend/tests/bi-dataset.test.js
git commit -m "feat(bi): add frontend dataset model, API client, and menu icons"
```

---

### Task 9: 前端数据集建模子组件（`BiJoinCanvas.vue`, `BiSqlEditorDialog.vue`, `BiFieldManager.vue`）

**Files:**
- Create: `frontend/src/bi/BiJoinCanvas.vue`
- Create: `frontend/src/bi/BiSqlEditorDialog.vue`
- Create: `frontend/src/bi/BiFieldManager.vue`

- [ ] **Step 1: 创建 `frontend/src/bi/BiJoinCanvas.vue`**

实现可视化关联树渲染：
- 递归展示根节点与子节点卡片（显示数据源名称/ID、表名或 SQL 标识、`alias`、操作按钮：配置关联/编辑 SQL/移除节点）。
- 连线 badge 显示 `LEFT` / `INNER` / `RIGHT` 及关联字段数；点击打开 `el-dialog` 配置 `joinType` 和一对或多对 `{ leftField, rightField }`（下拉选项来源于父节点和当前节点各自已拉取的列）。
- 移除节点时使用 `ElMessageBox.confirm(..., { type: 'warning' })` 警告确认（提示将同步移除该节点下的子关联及字段）。

```vue
<script setup>
import { computed, ref } from 'vue'
import { ElMessageBox } from 'element-plus'

const props = defineProps({
  union: { type: Object, default: null },
  fields: { type: Array, default: () => [] },
  sources: { type: Array, default: () => [] },
  readonly: Boolean
})
const emit = defineEmits(['remove-node', 'edit-sql', 'update-join', 'select-parent'])

const joinDialog = ref(false)
const joinTarget = ref(null)
const joinParent = ref(null)
const joinForm = ref({ joinType: 'LEFT', joinFields: [{ leftField: '', rightField: '' }] })

function sourceLabel(sourceId) {
  return props.sources.find(s => s.id === sourceId)?.name || `数据源#${sourceId}`
}

function nodeColumns(nodeKey) {
  return props.fields.filter(f => !f.isCalculated && f.tableNodeKey === nodeKey).map(f => f.originName)
}

const rows = computed(() => {
  if (!props.union) return []
  const out = []
  const walk = (node, parent, depth) => {
    out.push({ node, parent, depth })
    for (const child of node.children || []) walk(child, node, depth + 1)
  }
  walk(props.union, null, 0)
  return out
})

function openJoinConfig(parent, node) {
  if (props.readonly || !parent) return
  joinParent.value = parent
  joinTarget.value = node
  joinForm.value = {
    joinType: node.joinType || 'LEFT',
    joinFields: (node.joinFields && node.joinFields.length)
      ? node.joinFields.map(j => ({ ...j }))
      : [{ leftField: '', rightField: '' }]
  }
  joinDialog.value = true
}

function saveJoin() {
  const valid = joinForm.value.joinFields.filter(j => j.leftField && j.rightField)
  if (!valid.length) return
  emit('update-join', { nodeKey: joinTarget.value.nodeKey, joinType: joinForm.value.joinType, joinFields: valid })
  joinDialog.value = false
}

async function confirmRemove(node) {
  try {
    await ElMessageBox.confirm(
      `确定移除节点「${node.tableType === 'SQL' ? '自定义SQL' : node.tableName}」及其下属关联节点与字段吗？`,
      '移除数据节点',
      { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
    )
  } catch { return }
  emit('remove-node', node.nodeKey)
}
</script>

<template>
  <div class="join-canvas">
    <div v-if="!union" class="join-empty">请从左侧选择数据表或添加自定义 SQL 节点</div>
    <div v-else class="join-tree-list">
      <div v-for="item in rows" :key="item.node.nodeKey" class="join-row" :style="{ paddingLeft: `${item.depth * 28}px` }">
        <button v-if="item.parent" type="button" class="join-badge" :disabled="readonly" @click="openJoinConfig(item.parent, item.node)">
          {{ item.node.joinType || 'LEFT' }} ({{ (item.node.joinFields || []).length }})
        </button>
        <div class="node-card" :class="{ 'is-sql': item.node.tableType === 'SQL' }">
          <div class="node-meta">
            <span class="node-source">{{ sourceLabel(item.node.sourceId) }}</span>
            <strong class="node-title">{{ item.node.tableType === 'SQL' ? `SQL (${item.node.alias || item.node.nodeKey})` : item.node.tableName }}</strong>
          </div>
          <div v-if="!readonly" class="node-actions">
            <el-button link size="small" @click="emit('select-parent', item.node.nodeKey)">+ 关联子表</el-button>
            <el-button v-if="item.node.tableType === 'SQL'" link size="small" @click="emit('edit-sql', item.node)">编辑SQL</el-button>
            <el-button link type="danger" size="small" @click="confirmRemove(item.node)">移除</el-button>
          </div>
        </div>
      </div>
    </div>

    <el-dialog v-model="joinDialog" title="配置关联条件" width="560px">
      <el-form label-width="84px">
        <el-form-item label="关联方式">
          <el-radio-group v-model="joinForm.joinType">
            <el-radio-button value="LEFT">左连接 (LEFT)</el-radio-button>
            <el-radio-button value="INNER">内连接 (INNER)</el-radio-button>
            <el-radio-button value="RIGHT">右连接 (RIGHT)</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="关联字段">
          <div class="join-pairs">
            <div v-for="(pair, idx) in joinForm.joinFields" :key="idx" class="join-pair-row">
              <el-select v-model="pair.leftField" placeholder="左表字段" filterable>
                <el-option v-for="c in nodeColumns(joinParent?.nodeKey)" :key="c" :label="c" :value="c" />
              </el-select>
              <span>=</span>
              <el-select v-model="pair.rightField" placeholder="右表字段" filterable>
                <el-option v-for="c in nodeColumns(joinTarget?.nodeKey)" :key="c" :label="c" :value="c" />
              </el-select>
              <el-button link type="danger" :disabled="joinForm.joinFields.length <= 1" @click="joinForm.joinFields.splice(idx, 1)">删除</el-button>
            </div>
            <el-button link @click="joinForm.joinFields.push({ leftField: '', rightField: '' })">+ 添加关联字段</el-button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="joinDialog = false">取消</el-button>
        <el-button type="primary" @click="saveJoin">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.join-canvas { padding: 14px; min-height: 150px; background: #f8fafd; border: 1px dashed #cfdbe8; border-radius: 6px; overflow: auto; }
.join-empty { color: #8395a7; text-align: center; padding: 42px 0; font-size: 13px; }
.join-tree-list { display: flex; flex-direction: column; gap: 10px; }
.join-row { display: flex; align-items: center; gap: 10px; }
.join-badge { padding: 4px 10px; border: 1px solid #8eb8e5; border-radius: 14px; background: #eaf3fc; color: #1d5fa3; font-size: 12px; font-weight: 600; cursor: pointer; }
.node-card { display: flex; align-items: center; justify-content: space-between; gap: 16px; min-width: 320px; padding: 8px 12px; background: #fff; border: 1px solid #d7e2ee; border-radius: 6px; }
.node-card.is-sql { border-left: 3px solid #2b7bd6; }
.node-meta { display: flex; flex-direction: column; gap: 2px; }
.node-source { font-size: 11px; color: #7a8fa6; }
.node-title { font-size: 13px; color: #20374f; }
.join-pairs { display: flex; flex-direction: column; gap: 8px; width: 100%; }
.join-pair-row { display: flex; align-items: center; gap: 8px; }
</style>
```

- [ ] **Step 2: 创建 `frontend/src/bi/BiSqlEditorDialog.vue`**

复用 `../SqlMonaco.vue`、自动提取 `${param}`、支持参数类型与默认值配置，并调用 `biDatasetApi.parseSqlFields` 解析字段后回传 `{ sourceId, sqlText, sqlParams, fields }`。

```vue
<script setup>
import { ref, watch } from 'vue'
import SqlMonaco from '../SqlMonaco.vue'
import { biDatasetApi } from './bi-dataset-api.js'
import { extractSqlParams } from './bi-dataset-model.js'

const props = defineProps({
  modelValue: Boolean,
  sources: { type: Array, default: () => [] },
  initialNode: { type: Object, default: null },
  initialParams: { type: Array, default: () => [] }
})
const emit = defineEmits(['update:modelValue', 'confirm'])

const sourceId = ref(null)
const sqlText = ref('')
const sqlParams = ref([])
const parsedFields = ref([])
const parsing = ref(false)
const error = ref('')

watch(() => props.modelValue, open => {
  if (!open) return
  error.value = ''
  parsedFields.value = []
  sourceId.value = props.initialNode?.sourceId || props.sources[0]?.id || null
  sqlText.value = props.initialNode?.sqlText || 'SELECT '
  syncParams(sqlText.value)
})

function syncParams(text) {
  const names = extractSqlParams(text)
  const prev = new Map((sqlParams.value.length ? sqlParams.value : props.initialParams).map(p => [p.name, p]))
  sqlParams.value = names.map(name => prev.get(name) || { name, type: 'TEXT', defaultValue: '', description: '' })
}

watch(sqlText, val => syncParams(val))

async function parseFields() {
  if (!sourceId.value || !sqlText.value.trim()) { error.value = '请选择数据源并输入 SQL'; return }
  parsing.value = true; error.value = ''
  try {
    const paramValues = Object.fromEntries(sqlParams.value.map(p => [p.name, p.defaultValue ?? '']))
    parsedFields.value = await biDatasetApi.parseSqlFields({
      sourceId: sourceId.value,
      sqlText: sqlText.value,
      sqlParams: sqlParams.value,
      paramValues
    })
  } catch (e) { error.value = e.message }
  finally { parsing.value = false }
}

async function submit() {
  if (!parsedFields.value.length) await parseFields()
  if (error.value || !parsedFields.value.length) return
  emit('confirm', {
    nodeKey: props.initialNode?.nodeKey || null,
    sourceId: sourceId.value,
    sqlText: sqlText.value,
    sqlParams: sqlParams.value,
    fields: parsedFields.value
  })
  emit('update:modelValue', false)
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="自定义 SQL 数据集" width="820px" @update:model-value="emit('update:modelValue', $event)">
    <el-form label-width="76px">
      <el-form-item label="数据源">
        <el-select v-model="sourceId" style="width: 300px" filterable>
          <el-option v-for="s in sources" :key="s.id" :label="`${s.name} (${s.type})`" :value="s.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="SQL 脚本">
        <div style="width: 100%; height: 220px">
          <SqlMonaco v-model="sqlText" :show-run="true" badge="只读 SELECT" @run="parseFields" />
        </div>
      </el-form-item>
      <el-form-item v-if="sqlParams.length" label="SQL 参数">
        <el-table :data="sqlParams" size="small" border>
          <el-table-column prop="name" label="参数名" width="140" />
          <el-table-column label="类型" width="130">
            <template #default="{ row }">
              <el-select v-model="row.type" size="small">
                <el-option label="文本 TEXT" value="TEXT" />
                <el-option label="数值 NUMBER" value="NUMBER" />
                <el-option label="时间 TIME" value="TIME" />
                <el-option label="布尔 BOOLEAN" value="BOOLEAN" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="默认值">
            <template #default="{ row }"><el-input v-model="row.defaultValue" size="small" /></template>
          </el-table-column>
        </el-table>
      </el-form-item>
    </el-form>
    <el-alert v-if="error" :title="error" type="error" :closable="false" style="margin-bottom: 10px" />
    <div v-if="parsedFields.length" style="font-size: 12px; color: #3a546d">
      已解析输出字段（{{ parsedFields.length }}）：{{ parsedFields.map(f => f.originName).join('、') }}
    </div>
    <template #footer>
      <el-button :loading="parsing" @click="parseFields">解析字段</el-button>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" @click="submit">确认使用</el-button>
    </template>
  </el-dialog>
</template>
```

- [ ] **Step 3: 创建 `frontend/src/bi/BiFieldManager.vue`**

严格遵循 `AGENTS.md` 工具栏与删除确认规范：左筛选（支持回车查询）右操作（新增计算字段按钮用「新增」），支持修改展示名、切换维度/指标、切换类型、显隐开关，删除计算字段使用 `ElMessageBox.confirm` warning 弹框。

```vue
<script setup>
import { computed, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { biDatasetApi } from './bi-dataset-api.js'

const props = defineProps({
  fields: { type: Array, default: () => [] },
  readonly: Boolean
})
const emit = defineEmits(['update:fields'])

const searchText = ref('')
const appliedFilter = ref('')
const calcDialog = ref(false)
const editingCalcIndex = ref(-1)
const calcForm = ref({ displayName: '', dataType: 'NUMBER', fieldGroup: 'MEASURE', expression: '' })
const calcError = ref('')

const filtered = computed(() => {
  const q = appliedFilter.value.toLowerCase()
  return props.fields.filter(f => !q || f.displayName.toLowerCase().includes(q) || f.originName.toLowerCase().includes(q))
})

function applyQuery() { appliedFilter.value = searchText.value.trim() }

function openNewCalc() {
  editingCalcIndex.value = -1
  calcForm.value = { displayName: '', dataType: 'NUMBER', fieldGroup: 'MEASURE', expression: '' }
  calcError.value = ''
  calcDialog.value = true
}

function editCalc(row) {
  editingCalcIndex.value = props.fields.indexOf(row)
  calcForm.value = { displayName: row.displayName, dataType: row.dataType, fieldGroup: row.fieldGroup, expression: row.expression || '' }
  calcError.value = ''
  calcDialog.value = true
}

function insertFieldToken(name) {
  calcForm.value.expression = `${calcForm.value.expression || ''}[${name}]`
}

async function saveCalc() {
  calcError.value = ''
  if (!calcForm.value.displayName.trim() || !calcForm.value.expression.trim()) {
    calcError.value = '请填写字段名称和表达式'
    return
  }
  try {
    const res = await biDatasetApi.validateCalcField({ fields: props.fields, expression: calcForm.value.expression })
    if (!res.valid) { calcError.value = res.error || '表达式校验失败'; return }
    const next = [...props.fields]
    if (editingCalcIndex.value >= 0) {
      next[editingCalcIndex.value] = { ...next[editingCalcIndex.value], ...calcForm.value, displayName: calcForm.value.displayName.trim() }
    } else {
      next.push({
        tableNodeKey: null,
        originName: `calc_${Date.now()}`,
        displayName: calcForm.value.displayName.trim(),
        dataType: calcForm.value.dataType,
        fieldGroup: calcForm.value.fieldGroup,
        isCalculated: true,
        expression: calcForm.value.expression,
        checked: true,
        sortOrder: next.length
      })
    }
    emit('update:fields', next)
    calcDialog.value = false
  } catch (e) { calcError.value = e.message }
}

async function removeCalc(row) {
  try {
    await ElMessageBox.confirm(`确定删除计算字段「${row.displayName}」？`, '删除计算字段', { type: 'warning' })
  } catch { return }
  emit('update:fields', props.fields.filter(f => f !== row))
}
</script>

<template>
  <div class="field-manager">
    <div class="list-toolbar">
      <div class="toolbar-left">
        <el-input v-model="searchText" placeholder="搜索字段名/展示名" clearable style="width: 220px" @keyup.enter="applyQuery" @clear="applyQuery" />
        <el-button @click="applyQuery">查询</el-button>
      </div>
      <div v-if="!readonly" class="toolbar-right">
        <el-button type="primary" @click="openNewCalc">新增</el-button>
      </div>
    </div>

    <el-table :data="filtered" size="small" border height="100%">
      <el-table-column label="启用" width="60" align="center">
        <template #default="{ row }"><el-checkbox v-model="row.checked" :disabled="readonly" /></template>
      </el-table-column>
      <el-table-column prop="originName" label="物理/内部名" min-width="140" />
      <el-table-column label="展示名称" min-width="160">
        <template #default="{ row }">
          <el-input v-if="!readonly" v-model="row.displayName" size="small" />
          <span v-else>{{ row.displayName }}</span>
        </template>
      </el-table-column>
      <el-table-column label="维度/指标" width="130">
        <template #default="{ row }">
          <el-select v-if="!readonly" v-model="row.fieldGroup" size="small">
            <el-option label="维度" value="DIMENSION" />
            <el-option label="指标" value="MEASURE" />
          </el-select>
          <el-tag v-else size="small" :type="row.fieldGroup === 'MEASURE' ? 'success' : 'info'">{{ row.fieldGroup === 'MEASURE' ? '指标' : '维度' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="120">
        <template #default="{ row }">
          <el-select v-if="!readonly" v-model="row.dataType" size="small">
            <el-option label="文本" value="TEXT" />
            <el-option label="数值" value="NUMBER" />
            <el-option label="时间" value="TIME" />
            <el-option label="布尔" value="BOOLEAN" />
          </el-select>
          <span v-else>{{ row.dataType }}</span>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="row.isCalculated ? 'warning' : 'info'">{{ row.isCalculated ? '计算字段' : '物理列' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="!readonly" label="操作" width="120">
        <template #default="{ row }">
          <template v-if="row.isCalculated">
            <el-button link size="small" @click="editCalc(row)">编辑</el-button>
            <el-button link type="danger" size="small" @click="removeCalc(row)">删除</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="calcDialog" :title="editingCalcIndex >= 0 ? '编辑计算字段' : '新增计算字段'" width="620px">
      <el-form label-width="84px">
        <el-form-item label="字段名称"><el-input v-model="calcForm.displayName" placeholder="如：毛利率" /></el-form-item>
        <el-form-item label="类型/分组">
          <div style="display:flex;gap:10px">
            <el-select v-model="calcForm.fieldGroup" style="width: 140px"><el-option label="指标" value="MEASURE" /><el-option label="维度" value="DIMENSION" /></el-select>
            <el-select v-model="calcForm.dataType" style="width: 140px"><el-option label="数值" value="NUMBER" /><el-option label="文本" value="TEXT" /><el-option label="时间" value="TIME" /></el-select>
          </div>
        </el-form-item>
        <el-form-item label="引用字段">
          <div class="token-list">
            <el-tag v-for="f in fields.filter(x => !x.isCalculated)" :key="f.originName" size="small" class="token-tag" @click="insertFieldToken(f.displayName)">{{ f.displayName }}</el-tag>
          </div>
        </el-form-item>
        <el-form-item label="表达式">
          <el-input v-model="calcForm.expression" type="textarea" :rows="4" placeholder="支持四则运算与 SQL 函数，例如：ROUND(([金额] - [成本]) / NULLIF([金额], 0), 2)" />
        </el-form-item>
      </el-form>
      <el-alert v-if="calcError" :title="calcError" type="error" :closable="false" />
      <template #footer>
        <el-button @click="calcDialog = false">取消</el-button>
        <el-button type="primary" @click="saveCalc">校验并保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.field-manager { display: flex; flex-direction: column; gap: 10px; height: 100%; min-height: 0; }
.list-toolbar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; }
.toolbar-left { display: flex; align-items: center; gap: 8px; }
.toolbar-right { display: flex; align-items: center; gap: 8px; margin-left: auto; }
.token-list { display: flex; flex-wrap: wrap; gap: 6px; max-height: 90px; overflow: auto; }
.token-tag { cursor: pointer; }
</style>
```

- [ ] **Step 4: 提交 Task 9**

```bash
git add frontend/src/bi/BiJoinCanvas.vue frontend/src/bi/BiSqlEditorDialog.vue frontend/src/bi/BiFieldManager.vue
git commit -m "feat(bi): add BiJoinCanvas, BiSqlEditorDialog, and BiFieldManager components"
```

---

### Task 10: 数据集编辑工作台、主工作台与 `App.vue` 挂载及全栈验收

**Files:**
- Create: `frontend/src/bi/BiDatasetEditor.vue`
- Create: `frontend/src/bi/BiDatasets.vue`
- Modify: `frontend/src/App.vue:12-17,255-263`

- [ ] **Step 1: 创建 `frontend/src/bi/BiDatasetEditor.vue`**

全屏建模工作台：左栏切换任意数据源拉取表列表（可多次从不同数据源添加表节点或点击「+ 自定义 SQL」），中上展示 `BiJoinCanvas`，中下切换「预览数据」与「字段管理」，顶部输入名称/描述、展示 `SINGLE_SOURCE` / `FEDERATED` 模式标签并保存。

```vue
<script setup>
import { computed, onMounted, ref } from 'vue'
import { biDatasetApi } from './bi-dataset-api.js'
import { findUnionNode, mergeDiscoveredFields, nextNodeKey, removeUnionNode, resolveDatasetMode } from './bi-dataset-model.js'
import BiJoinCanvas from './BiJoinCanvas.vue'
import BiSqlEditorDialog from './BiSqlEditorDialog.vue'
import BiFieldManager from './BiFieldManager.vue'

const props = defineProps({
  datasetId: { type: Number, default: null },
  parentId: { type: Number, default: null }
})
const emit = defineEmits(['saved', 'cancel'])

const sources = ref([])
const selectedSourceId = ref(null)
const tables = ref([])
const tableSearch = ref('')
const name = ref('')
const description = ref('')
const union = ref(null)
const sqlParams = ref([])
const fields = ref([])
const activeParentKey = ref(null)
const activeTab = ref('preview')
const previewData = ref({ columns: [], rows: [], totalElapsedMs: 0, executedMode: '' })
const previewLimit = ref(100)
const previewLoading = ref(false)
const saving = ref(false)
const error = ref('')
const sqlDialog = ref(false)
const editingSqlNode = ref(null)

const mode = computed(() => union.value ? resolveDatasetMode(union.value) : 'SINGLE_SOURCE')
const filteredTables = computed(() => {
  const q = tableSearch.value.trim().toLowerCase()
  return tables.value.filter(t => !q || t.name.toLowerCase().includes(q))
})

async function loadTables() {
  if (!selectedSourceId.value) return
  tables.value = await biDatasetApi.tables(selectedSourceId.value)
}

onMounted(async () => {
  sources.value = await biDatasetApi.sources()
  if (props.datasetId) {
    const detail = await biDatasetApi.get(props.datasetId)
    name.value = detail.name
    description.value = detail.description || ''
    union.value = detail.union
    sqlParams.value = detail.sqlParams || []
    fields.value = detail.fields || []
    selectedSourceId.value = detail.union?.sourceId || sources.value[0]?.id || null
  } else {
    selectedSourceId.value = sources.value[0]?.id || null
  }
  await loadTables()
})

function attachNode(newNode, discoveredFields) {
  if (!union.value) {
    union.value = newNode
  } else {
    const parent = findUnionNode(union.value, activeParentKey.value || union.value.nodeKey) || union.value
    const cols = fields.value.filter(f => !f.isCalculated && f.tableNodeKey === parent.nodeKey)
    const defaultLeft = cols[0]?.originName || ''
    const defaultRight = discoveredFields[0]?.originName || ''
    newNode.joinType = 'LEFT'
    newNode.joinFields = defaultLeft && defaultRight ? [{ leftField: defaultLeft, rightField: defaultRight }] : []
    parent.children = [...(parent.children || []), newNode]
  }
  fields.value = mergeDiscoveredFields(fields.value, newNode.nodeKey, discoveredFields)
  activeParentKey.value = null
}

async function addDbTable(table) {
  error.value = ''
  try {
    const cols = await biDatasetApi.columns(selectedSourceId.value, table.catalog || '', table.schema || '', table.name)
    const key = nextNodeKey(union.value)
    attachNode({
      nodeKey: key, sourceId: selectedSourceId.value, tableType: 'DB',
      catalogName: table.catalog || null, schemaName: table.schema || null, tableName: table.name,
      sqlText: null, alias: `t_${key}`, children: []
    }, cols)
  } catch (e) { error.value = e.message }
}

function openNewSql() { editingSqlNode.value = null; sqlDialog.value = true }
function openEditSql(node) { editingSqlNode.value = node; sqlDialog.value = true }

function onSqlConfirm(payload) {
  sqlParams.value = payload.sqlParams || []
  if (payload.nodeKey) {
    const node = findUnionNode(union.value, payload.nodeKey)
    if (node) {
      node.sourceId = payload.sourceId
      node.sqlText = payload.sqlText
      fields.value = mergeDiscoveredFields(fields.value.filter(f => f.tableNodeKey !== node.nodeKey), node.nodeKey, payload.fields)
    }
  } else {
    const key = nextNodeKey(union.value)
    attachNode({ nodeKey: key, sourceId: payload.sourceId, tableType: 'SQL', catalogName: null, schemaName: null, tableName: null, sqlText: payload.sqlText, alias: `t_${key}`, children: [] }, payload.fields)
  }
}

function onRemoveNode(nodeKey) {
  const nextUnion = removeUnionNode(union.value, nodeKey)
  union.value = nextUnion
  const alive = new Set()
  const walk = n => { if (!n) return; alive.add(n.nodeKey); (n.children || []).forEach(walk) }
  walk(nextUnion)
  fields.value = fields.value.filter(f => f.isCalculated || alive.has(f.tableNodeKey))
}

function onUpdateJoin({ nodeKey, joinType, joinFields }) {
  const node = findUnionNode(union.value, nodeKey)
  if (node) { node.joinType = joinType; node.joinFields = joinFields }
}

async function runPreview() {
  if (!union.value) return
  previewLoading.value = true; error.value = ''
  try {
    const paramValues = Object.fromEntries(sqlParams.value.map(p => [p.name, p.defaultValue ?? '']))
    previewData.value = await biDatasetApi.preview({
      union: union.value, sqlParams: sqlParams.value, fields: fields.value, paramValues, limit: previewLimit.value
    })
    activeTab.value = 'preview'
  } catch (e) { error.value = e.message }
  finally { previewLoading.value = false }
}

async function saveDataset() {
  error.value = ''
  if (!name.value.trim()) { error.value = '请输入数据集名称'; return }
  if (!union.value) { error.value = '请至少添加一个数据表或 SQL 节点'; return }
  saving.value = true
  try {
    const body = { parentId: props.parentId, name: name.value.trim(), description: description.value, union: union.value, sqlParams: sqlParams.value, fields: fields.value }
    if (props.datasetId) await biDatasetApi.update(props.datasetId, body)
    else await biDatasetApi.create(body)
    emit('saved')
  } catch (e) { error.value = e.message }
  finally { saving.value = false }
}
</script>

<template>
  <div class="editor-shell">
    <div class="editor-topbar">
      <div class="topbar-left">
        <el-button @click="emit('cancel')">返回</el-button>
        <el-input v-model="name" placeholder="输入数据集名称" style="width: 240px" />
        <el-tag :type="mode === 'FEDERATED' ? 'warning' : 'success'">{{ mode === 'FEDERATED' ? 'Calcite 跨源联邦' : '单源直推' }}</el-tag>
      </div>
      <div class="topbar-right">
        <el-button :loading="previewLoading" @click="runPreview">运行预览</el-button>
        <el-button type="primary" :loading="saving" @click="saveDataset">保存</el-button>
      </div>
    </div>

    <el-alert v-if="error" :title="error" type="error" show-icon closable @close="error = ''" />

    <div class="editor-body">
      <aside class="source-sidebar">
        <el-select v-model="selectedSourceId" placeholder="选择数据源" filterable @change="loadTables">
          <el-option v-for="s in sources" :key="s.id" :label="`${s.name} (${s.type})`" :value="s.id" />
        </el-select>
        <el-input v-model="tableSearch" placeholder="搜索数据表" clearable />
        <el-button type="primary" plain @click="openNewSql">+ 自定义 SQL</el-button>
        <div class="table-list">
          <button v-for="t in filteredTables" :key="`${t.schema}.${t.name}`" type="button" class="table-item" @click="addDbTable(t)">
            <span>{{ t.name }}</span>
            <small>{{ t.type }}</small>
          </button>
        </div>
      </aside>

      <section class="editor-main">
        <BiJoinCanvas :union="union" :fields="fields" :sources="sources" @remove-node="onRemoveNode" @edit-sql="openEditSql" @update-join="onUpdateJoin" @select-parent="activeParentKey = $event" />
        <el-tabs v-model="activeTab" class="bottom-tabs">
          <el-tab-pane label="数据预览" name="preview">
            <div class="preview-meta">
              <span>行数上限：</span>
              <el-select v-model="previewLimit" size="small" style="width: 90px" @change="runPreview">
                <el-option :value="100" label="100" /><el-option :value="500" label="500" /><el-option :value="1000" label="1000" />
              </el-select>
              <span v-if="previewData.executedMode">执行模式：{{ previewData.executedMode }} · 耗时 {{ previewData.totalElapsedMs }} ms · 共 {{ previewData.rows.length }} 行</span>
            </div>
            <el-table :data="previewData.rows" size="small" border height="100%">
              <el-table-column v-for="col in previewData.columns" :key="col.displayName" :prop="col.displayName" :label="col.displayName" min-width="130" show-overflow-tooltip />
            </el-table>
          </el-tab-pane>
          <el-tab-pane label="字段管理" name="fields">
            <BiFieldManager v-model:fields="fields" />
          </el-tab-pane>
        </el-tabs>
      </section>
    </div>

    <BiSqlEditorDialog v-model="sqlDialog" :sources="sources" :initial-node="editingSqlNode" :initial-params="sqlParams" @confirm="onSqlConfirm" />
  </div>
</template>

<style scoped>
.editor-shell { display: flex; flex-direction: column; gap: 10px; height: 100%; min-height: 0; }
.editor-topbar { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
.topbar-left, .topbar-right { display: flex; align-items: center; gap: 10px; }
.editor-body { display: flex; gap: 12px; flex: 1; min-height: 0; }
.source-sidebar { flex: 0 0 250px; display: flex; flex-direction: column; gap: 8px; padding: 10px; background: #fff; border: 1px solid #dce5ef; border-radius: 6px; min-height: 0; }
.table-list { flex: 1; min-height: 0; overflow: auto; display: flex; flex-direction: column; gap: 4px; }
.table-item { display: flex; justify-content: space-between; align-items: center; padding: 7px 9px; border: 1px solid #edf2f7; border-radius: 4px; background: #fff; text-align: left; cursor: pointer; font-size: 12px; }
.table-item:hover { background: #eef5fc; border-color: #b7d3ef; }
.editor-main { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; gap: 10px; }
.bottom-tabs { flex: 1; min-height: 0; display: flex; flex-direction: column; background: #fff; border: 1px solid #dce5ef; border-radius: 6px; padding: 8px 12px; }
.bottom-tabs :deep(.el-tabs__content) { flex: 1; min-height: 0; }
.bottom-tabs :deep(.el-tab-pane) { height: 100%; display: flex; flex-direction: column; gap: 8px; }
.preview-meta { display: flex; align-items: center; gap: 10px; font-size: 12px; color: #5b7289; }
</style>
```

- [ ] **Step 2: 创建 `frontend/src/bi/BiDatasets.vue`**

严格对齐 `AGENTS.md`：
- 左侧目录树 `260px`，全高填满工作区（`min-height: 0` 内部滚动），窄屏有界高度。
- 工具栏左查询（回车触发）+ 右操作，主新增按钮统一「新增」。
- 文件夹、数据集删除统一用 `ElMessageBox.confirm(..., { type: 'warning' })`。
- 数据预览表格填充剩余空间，分页条作为底部页脚贴合工作区下沿。

```vue
<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { biDatasetApi } from './bi-dataset-api.js'
import BiDatasetEditor from './BiDatasetEditor.vue'
import BiFieldManager from './BiFieldManager.vue'
import BiJoinCanvas from './BiJoinCanvas.vue'

const can = inject('canPermission', () => false)
const treeRows = ref([])
const sources = ref([])
const treeFilter = ref('')
const selectedNode = ref(null)
const selectedDetail = ref(null)
const previewData = ref({ columns: [], rows: [], totalElapsedMs: 0, executedMode: '' })
const previewSearch = ref('')
const appliedPreviewFilter = ref('')
const page = ref(1)
const pageSize = ref(20)
const activeTab = ref('preview')
const editing = ref(false)
const editingDatasetId = ref(null)
const editingParentId = ref(null)
const error = ref('')

const treeData = computed(() => {
  const q = treeFilter.value.trim().toLowerCase()
  const build = parentId => treeRows.value
    .filter(n => n.parentId === parentId)
    .map(n => ({ ...n, children: build(n.id) }))
    .filter(n => !q || n.name.toLowerCase().includes(q) || n.children.length > 0)
  return build(null)
})

const filteredPreviewRows = computed(() => {
  const q = appliedPreviewFilter.value.toLowerCase()
  if (!q) return previewData.value.rows
  return previewData.value.rows.filter(r => Object.values(r).some(v => String(v ?? '').toLowerCase().includes(q)))
})

const pagedRows = computed(() => {
  const start = (page.value - 1) * pageSize.value
  return filteredPreviewRows.value.slice(start, start + pageSize.value)
})

async function loadTree() {
  try {
    const [rows, src] = await Promise.all([biDatasetApi.tree(), biDatasetApi.sources()])
    treeRows.value = rows
    sources.value = src
  } catch (e) { error.value = e.message }
}

onMounted(loadTree)

async function onSelectNode(node) {
  selectedNode.value = node
  if (node.nodeType !== 'DATASET' || !node.datasetId) {
    selectedDetail.value = null
    previewData.value = { columns: [], rows: [], totalElapsedMs: 0, executedMode: '' }
    return
  }
  try {
    selectedDetail.value = await biDatasetApi.get(node.datasetId)
    if (can('bi.dataset.preview')) await runDetailPreview()
  } catch (e) { error.value = e.message }
}

async function runDetailPreview() {
  if (!selectedDetail.value) return
  const paramValues = Object.fromEntries((selectedDetail.value.sqlParams || []).map(p => [p.name, p.defaultValue ?? '']))
  previewData.value = await biDatasetApi.preview({
    union: selectedDetail.value.union,
    sqlParams: selectedDetail.value.sqlParams,
    fields: selectedDetail.value.fields,
    paramValues,
    limit: 500
  })
  page.value = 1
}

function applyPreviewQuery() { appliedPreviewFilter.value = previewSearch.value.trim(); page.value = 1 }

async function createFolder(parentId = null) {
  try {
    const { value } = await ElMessageBox.prompt('请输入目录名称', '新建目录', { inputPattern: /\S+/, inputErrorMessage: '目录名称不能为空' })
    await biDatasetApi.createFolder({ parentId, name: value.trim() })
    await loadTree()
  } catch (e) { if (e !== 'cancel' && e !== 'close') error.value = e.message }
}

async function renameFolder(node) {
  try {
    const { value } = await ElMessageBox.prompt('请输入新目录名称', '重命名目录', { inputValue: node.name, inputPattern: /\S+/, inputErrorMessage: '目录名称不能为空' })
    await biDatasetApi.updateFolder(node.id, { parentId: node.parentId, name: value.trim() })
    await loadTree()
  } catch (e) { if (e !== 'cancel' && e !== 'close') error.value = e.message }
}

async function removeFolder(node) {
  try {
    await ElMessageBox.confirm(`确定删除目录「${node.name}」？`, '删除目录', { type: 'warning' })
  } catch { return }
  try {
    await biDatasetApi.deleteFolder(node.id)
    await loadTree()
  } catch (e) { error.value = e.message }
}

async function removeDataset(detail) {
  try {
    await ElMessageBox.confirm(`确定删除数据集「${detail.name}」？删除后关联配置与计算字段将一并清除。`, '删除数据集', { type: 'warning' })
  } catch { return }
  try {
    await biDatasetApi.remove(detail.id)
    selectedDetail.value = null
    selectedNode.value = null
    await loadTree()
  } catch (e) { error.value = e.message }
}

async function syncFields() {
  if (!selectedDetail.value) return
  try {
    await biDatasetApi.syncFields(selectedDetail.value.id)
    selectedDetail.value = await biDatasetApi.get(selectedDetail.value.id)
  } catch (e) { error.value = e.message }
}

function openCreateDataset(parentId = null) {
  editingDatasetId.value = null
  editingParentId.value = parentId ?? (selectedNode.value?.nodeType === 'FOLDER' ? selectedNode.value.id : selectedNode.value?.parentId ?? null)
  editing.value = true
}

function openEditDataset() {
  if (!selectedDetail.value) return
  editingDatasetId.value = selectedDetail.value.id
  editingParentId.value = selectedDetail.value.parentId
  editing.value = true
}

async function onEditorSaved() {
  editing.value = false
  await loadTree()
  if (editingDatasetId.value) {
    selectedDetail.value = await biDatasetApi.get(editingDatasetId.value)
    if (can('bi.dataset.preview')) await runDetailPreview()
  }
}
</script>

<template>
  <BiDatasetEditor v-if="editing" :dataset-id="editingDatasetId" :parent-id="editingParentId" @saved="onEditorSaved" @cancel="editing = false" />

  <div v-else class="bi-datasets-layout">
    <aside class="bi-tree-panel">
      <div class="tree-header">
        <strong>BI 数据集</strong>
        <div v-if="can('bi.dataset.create')" class="tree-header-actions">
          <el-button link size="small" @click="createFolder(null)">新建目录</el-button>
          <el-button type="primary" size="small" @click="openCreateDataset(null)">新增</el-button>
        </div>
      </div>
      <div class="tree-search">
        <el-input v-model="treeFilter" placeholder="搜索目录或数据集" clearable size="small" />
      </div>
      <el-tree class="tree-scroll" :data="treeData" node-key="id" :props="{ label: 'name', children: 'children' }" default-expand-all highlight-current @node-click="onSelectNode">
        <template #default="{ data }">
          <span class="tree-row">
            <span class="tree-name">{{ data.name }}</span>
            <span v-if="data.nodeType === 'FOLDER'" class="tree-ops" @click.stop>
              <el-button v-if="can('bi.dataset.create')" link size="small" @click="openCreateDataset(data.id)">+</el-button>
              <el-button v-if="can('bi.dataset.update')" link size="small" @click="renameFolder(data)">改</el-button>
              <el-button v-if="can('bi.dataset.delete')" link type="danger" size="small" @click="removeFolder(data)">删</el-button>
            </span>
          </span>
        </template>
      </el-tree>
    </aside>

    <section class="bi-main-panel">
      <el-alert v-if="error" :title="error" type="error" show-icon closable @close="error = ''" />

      <div v-if="!selectedDetail" class="empty-detail">
        <p>请从左侧选择数据集，或点击「新增」创建单表、多表联邦及 SQL 数据集。</p>
      </div>

      <template v-else>
        <div class="detail-header">
          <div>
            <h3>{{ selectedDetail.name }}</h3>
            <el-tag size="small" :type="selectedDetail.mode === 'FEDERATED' ? 'warning' : 'success'">
              {{ selectedDetail.mode === 'FEDERATED' ? 'Calcite 跨源联邦' : '单源直推' }}
            </el-tag>
          </div>
          <div class="detail-actions">
            <el-button v-if="can('bi.dataset.update')" @click="syncFields">同步字段</el-button>
            <el-button v-if="can('bi.dataset.update')" type="primary" @click="openEditDataset">编辑</el-button>
            <el-button v-if="can('bi.dataset.delete')" type="danger" plain @click="removeDataset(selectedDetail)">删除</el-button>
          </div>
        </div>

        <el-tabs v-model="activeTab" class="detail-tabs">
          <el-tab-pane label="数据预览" name="preview">
            <div class="list-toolbar">
              <div class="toolbar-left">
                <el-input v-model="previewSearch" placeholder="过滤预览结果" clearable style="width: 220px" @keyup.enter="applyPreviewQuery" @clear="applyPreviewQuery" />
                <el-button @click="applyPreviewQuery">查询</el-button>
              </div>
              <div class="toolbar-right">
                <el-button @click="runDetailPreview">刷新</el-button>
              </div>
            </div>
            <div class="table-fill">
              <el-table :data="pagedRows" border size="small" height="100%">
                <el-table-column v-for="col in previewData.columns" :key="col.displayName" :prop="col.displayName" :label="col.displayName" min-width="130" show-overflow-tooltip />
              </el-table>
            </div>
            <div class="panel-footer-pagination">
              <el-pagination v-model:current-page="page" v-model:page-size="pageSize" :total="filteredPreviewRows.length" :page-sizes="[20, 50, 100]" layout="total, sizes, prev, pager, next" />
            </div>
          </el-tab-pane>

          <el-tab-pane label="字段管理" name="fields">
            <BiFieldManager :fields="selectedDetail.fields" readonly />
          </el-tab-pane>

          <el-tab-pane label="关联关系" name="lineage">
            <BiJoinCanvas :union="selectedDetail.union" :fields="selectedDetail.fields" :sources="sources" readonly />
          </el-tab-pane>
        </el-tabs>
      </template>
    </section>
  </div>
</template>

<style scoped>
.bi-datasets-layout { display: flex; gap: 14px; height: 100%; min-height: 0; }
.bi-tree-panel { flex: 0 0 260px; display: flex; flex-direction: column; min-height: 0; background: #fff; border: 1px solid #e0e8f1; border-radius: 6px; overflow: hidden; }
.tree-header { display: flex; align-items: center; justify-content: space-between; padding: 12px 14px; border-bottom: 1px solid #edf1f6; }
.tree-header-actions { display: flex; align-items: center; gap: 6px; }
.tree-search { padding: 10px 12px 6px; }
.tree-scroll { flex: 1; min-height: 0; overflow: auto; padding: 6px 8px; }
.tree-row { display: flex; align-items: center; justify-content: space-between; width: 100%; min-width: 0; gap: 6px; }
.tree-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tree-ops { display: none; flex: none; }
.tree-scroll :deep(.el-tree-node__content:hover) .tree-ops { display: inline-flex; }
.bi-main-panel { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; gap: 10px; background: #fff; border: 1px solid #e0e8f1; border-radius: 6px; padding: 14px; }
.empty-detail { flex: 1; display: flex; align-items: center; justify-content: center; color: #7a8fa6; }
.detail-header { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
.detail-header h3 { margin: 0 10px 0 0; display: inline-block; }
.detail-tabs { flex: 1; min-height: 0; display: flex; flex-direction: column; }
.detail-tabs :deep(.el-tabs__content) { flex: 1; min-height: 0; }
.detail-tabs :deep(.el-tab-pane) { height: 100%; display: flex; flex-direction: column; gap: 10px; }
.list-toolbar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; }
.toolbar-left, .toolbar-right { display: flex; align-items: center; gap: 8px; }
.toolbar-right { margin-left: auto; }
.table-fill { flex: 1; min-height: 0; }
.panel-footer-pagination { display: flex; justify-content: flex-end; padding-top: 8px; border-top: 1px solid #edf1f6; }
@media (max-width: 700px) {
  .bi-datasets-layout { flex-direction: column; }
  .bi-tree-panel { flex: none; max-height: 240px; }
}
</style>
```

- [ ] **Step 3: 在 `frontend/src/App.vue` 挂载 `BiDatasets`**

在 `frontend/src/App.vue` 第 16 行引入：
```javascript
import BiDatasets from './bi/BiDatasets.vue'
```
在第 261 行（`section === 'realtime'` 之后）加入：
```html
      <div v-else-if="section === 'bi'" class="content"><BiDatasets /></div>
```

- [ ] **Step 4: 全栈构建与测试验证**

Run:
1. `node --test frontend/tests/bi-dataset.test.js`
2. `npm --prefix frontend run build`
3. `mvn -f backend/pom.xml test`
Expected: 全部测试通过，`vite build` 成功生成 `frontend/dist`。

- [ ] **Step 5: 提交 Task 10**

```bash
git add frontend/src/bi/BiDatasetEditor.vue frontend/src/bi/BiDatasets.vue frontend/src/App.vue
git commit -m "feat(bi): add BiDatasetEditor, BiDatasets main view, and mount BI menu"
```

---

## Plan Self-Review Checklist
1. **Spec 覆盖率核对**：
   - 合规策略与依赖：Task 1（Apache Calcite 1.42.0 Apache-2.0，无 DataEase 源码复制）
   - V47 双库迁移 + 菜单 + RBAC + 审计 + 数据源删除保护：Task 1, Task 2
   - 领域模型、双路径引擎（单源直推 + Calcite 联邦）、SQL/计算字段安全守卫：Task 3, Task 4, Task 5
   - 持久层与 15 个 REST API：Task 6, Task 7
   - 前端双栏目录树、全屏编辑器、SQL 编辑器、字段管理、Join 画布、`AGENTS.md` 规范：Task 8, Task 9, Task 10
2. **占位符检查**：全部 Task 含完整可运行代码、精确路径和验证命令，无 `TBD`/`TODO`。
3. **一致性检查**：权限码（`bi.dataset.*`）、路由前缀（`/api/bi/datasets`）、组件名与数据库列名跨 Task 完全一致。
