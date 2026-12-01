# 数据服务与企业服务空间实现计划

> **面向 AI 代理的工作者：** 执行时遵守项目 AGENTS.md；调用任何 Superpowers 技能前，必须获得用户在该请求中的明确指定。步骤使用复选框跟踪进度。

**目标：** 清理基于数据集的旧 API 服务，并交付以数据对象、企业服务空间和只读查询为核心的数据服务。

**架构：** 服务定义以草稿和不可变版本分离；企业空间、密钥、服务授权及调用统计构成独立授权边界。请求经专用无状态网关认证、授权、限流后，由只读查询执行器使用明确受限的数据库凭据执行；SQL 模式必须经过保守的方言解析与对象解析，不能证明安全时拒绝。

**技术栈：** Java 17、Spring Boot 3.5、Spring Security、JDBC、Flyway、MySQL 平台元库、H2 测试库、Vue 3、Element Plus、Vite、Node 测试。

**SQL 解析依赖：** `com.github.jsqlparser:jsqlparser:4.9`，选用 Apache-2.0 许可。项目本机 Maven 仓库已存在该版本；项目上游声明 4.9 兼容 Java 8，因此可运行在当前 Java 17。解析器只是语法前端，不是数据库方言安全证明；对于未实现正向白名单的 AST 类型一律拒绝。参考 [JSqlParser 项目说明](https://github.com/JSQLParser/JSqlParser)。

---

## 文件结构和职责

| 路径 | 作用 |
| --- | --- |
| `backend/src/main/resources/db/mysql/V43__object_data_services.sql` | 生产库新模型、旧服务清理、菜单权限迁移 |
| `backend/src/main/resources/db/migration/V43__object_data_services.sql` | H2 测试库对应迁移 |
| `backend/src/main/java/com/example/governance/serviceapi/ServiceDefinitionStore.java` | 草稿、版本、发布、对象引用及状态 |
| `backend/src/main/java/com/example/governance/serviceapi/SpaceStore.java` | 空间、密钥摘要、授权及并发限流 |
| `backend/src/main/java/com/example/governance/serviceapi/ServiceQueryCompiler.java` | 单对象查询编译与声明的输入参数校验 |
| `backend/src/main/java/com/example/governance/serviceapi/SqlReadOnlyValidator.java` | 方言 AST 白名单、对象身份解析与拒绝未知语法 |
| `backend/src/main/java/com/example/governance/serviceapi/ServiceQueryExecutor.java` | 只读连接、绑定、分页、超时、资源释放 |
| `backend/src/main/java/com/example/governance/serviceapi/ServiceManagementController.java` | 服务草稿、发布、下线和调试管理 API |
| `backend/src/main/java/com/example/governance/serviceapi/SpaceManagementController.java` | 空间、密钥、授权与统计管理 API |
| `backend/src/main/java/com/example/governance/serviceapi/ExternalServiceController.java` | GET/POST 无状态调用网关 |
| `backend/src/main/java/com/example/governance/security/SecurityConfiguration.java` | 管理会话和外部密钥调用的过滤链 |
| `backend/src/main/java/com/example/governance/security/PermissionCatalog.java` | 新管理接口权限映射 |
| `frontend/src/Services.vue` | 二级菜单下服务管理和空间管理入口 |
| `frontend/src/components/service/ServiceWizard.vue` | 服务基本信息、查询配置、调试、发布确认 |
| `frontend/src/components/service/SpaceManagement.vue` | 空间、密钥、服务授权和调用统计 |
| `frontend/src/service-form.js` | 请求方式、参数、条件及表单校验的纯函数 |
| `frontend/tests/service-form.test.js` | 表单状态和请求载荷测试 |
| `backend/src/test/java/com/example/governance/serviceapi/` | 生命周期、SQL 安全、权限、迁移、限流与网关测试 |
| `docs/verification/database-matrix.md` | 记录各目标数据库实际验证版本和结果 |

现有 `ServiceCatalogStore.java`、旧数据服务控制器的旧接口以及只为旧模型存在的测试须在新链路替代后删除；`DatasetQueryEngine` 等被报表、数据查询使用的共享实现不得删除。服务与空间共同组成首个可运行闭环，不把清理旧接口、空壳页面或没有授权的查询单独标记为可交付产品。

## 固定对外契约

- 路径统一限定在 `/api/data-service/{path}`，路径只允许小写字母、数字、中划线及分隔 `/`，禁止空段、`.`、`..`、编码分隔符和与管理接口重叠。发布时基于规范化后的完整路径建立唯一约束。
- 服务定义中的请求方式为 `GET` 或 `POST`，查询模式为 `OBJECT` 或 `SQL`。GET 值从 query string 读取，POST 值从 JSON 对象读取；外部调用时必须携带 `Authorization: Bearer <secret>`。
- 查询参数类型首版为 `STRING`、`INTEGER`、`DECIMAL`、`BOOLEAN`、`DATE`、`DATETIME`；`page`、`size` 为保留分页参数，不得作为自定义参数。缺失必填、重复 GET 参数、未知参数或类型转换失败返回 400。
- 统一成功响应结构：`{"data":[{"customer_id":"1001"}],"page":{"number":1,"size":20,"total":1},"requestId":"..."}`。如果 SQL 模式无法可靠计算总数，不得伪造总数：`total` 为 `null`，并且必须在接口文档中明确说明。
- 外部错误体为 `{"code":"...","message":"...","requestId":"..."}`；密钥无效为 401、授权被拒为 403、服务未发布或路径不存在为 404、方法不匹配为 405、超限为 429、查询超时为 504、其他执行错误为 502；不返回原始 SQL、驱动堆栈或凭据。
- 密钥从安全随机字节生成，数据库仅存摘要；创建接口设置 `Cache-Control: no-store`。限流以 `(space_id, service_id, minute)` 作为事务锁定的计数键；停用空间、停用密钥、撤销授权和下线服务后，后续请求必须实时拒绝。

## 后端数据模型与请求契约

平台现有 `data_sources` 可被任务写入使用。新建 `service_source_credentials`：`source_id` 主键和外键、`username VARCHAR(128) NOT NULL`、`password_cipher TEXT NOT NULL`、`revision BIGINT NOT NULL`、`attested_revision BIGINT`、`attested_definition_hash CHAR(64)`、`attested_by BIGINT`、`attested_at TIMESTAMP`、`updated_at TIMESTAMP NOT NULL`。只读身份由拥有 `service.credential.manage` 的管理员设置，密码经已有 `CredentialCipher.encrypt` 加密，读取连接时才解密；管理 API 返回用户名、revision、配置和人工确认状态，永不返回密码。管理员完成真实数据库权限检查后，对指定 revision 和连接配置显式提交只读确认；未经确认、确认版本过期、连接配置变更或确认被撤销时，服务发布和执行必须失败关闭。确认是有审计记录的管理员声明，不是平台自动证明权限，数据库授权仍是最终边界。不要为相同数据源复制存储原始密码，也不要用 `ExecutionDataSourceProvider.get(sourceId)` 作为外部执行连接。将服务专用用户名填入新的 `DataSourceDefinition` 并交给已有 `ConnectionFactory.open`。凭据变更时 revision 递增并清除确认，发布版本引用的 `source_id` 不变，执行时只取最新且已确认的只读身份；撤销凭据后调用应立即失败关闭。

新模型的持久化字段和约束如下，所有数值标识采用 `BIGINT`，时间采用 `TIMESTAMP`：

| 表 | 关键字段和约束 |
| --- | --- |
| `object_services` | `id` 主键；`name`、`description`；`owner_id` 指向 `users.id`；`draft_json` 存当前完整草稿；`draft_revision` 初始为 1；`published_version` 可空；`state` 为 `DRAFT`、`PUBLISHED` 或 `OFFLINE`；创建和更新时间。 |
| `object_service_versions` | `(service_id, version)` 联合主键；`method`、`path`、`definition_json`、`credential_revision`、`created_by`、`created_at`。发布后版本行不可更新；重新发布只插入新行。 |
| `object_service_routes` | `path` 主键，`service_id` 唯一，`version` 非空；只包含当前线上路由；发布时在同一事务中替换该服务的路由，下线时删除路由，不删除版本。使用独立路由表解决多个旧版本复用同一路径的唯一性问题。 |
| `object_service_refs` | `(service_id, version, object_id)` 联合主键；`source_id`、`identity_hash`、`object_version`、`metadata_hash`；引用版本和 `data_objects`。删除被引用对象或数据源前必须检查所有未删除的服务草稿与版本引用并返回冲突，不能静默级联。草稿引用独立记录在 `object_service_draft_refs`，以 `(service_id, object_id)` 为主键。 |
| `service_spaces` | `id` 主键；`name` 唯一；`contact_name`、`contact_info`；`enabled`；`created_at`、`updated_at`。 |
| `service_space_keys` | `id` 主键；`space_id` 外键；`name`、`token_hash CHAR(64)` 唯一、`enabled`、`created_at`、`disabled_at`；不保存 token 明文。 |
| `service_space_grants` | `(space_id, service_id)` 联合主键；`limit_per_minute` 为 1–10000；删除授权即撤销；服务下线保留授权但不放行。 |
| `service_space_quota_windows` | `(space_id, service_id, minute_epoch)` 联合主键；`used` 非负。认证、状态检查、配额累加和 `PENDING` 调用记录在同一事务中完成。必须同时锁定授权行，授权撤销等待该事务结束；撤销提交后的新请求必须拒绝。 |
| `object_service_invocations` | `id` 主键；`service_id`、`version`、`space_id`、`key_id`；`request_id` 唯一；`started_at`、`duration_ms`、`outcome`；不保存 SQL、凭据、参数值或响应内容。 |

`draft_json` 与 `definition_json` 使用同一 Java 类型 `ServiceDefinition`，字段如下：

```java
record Parameter(String name, String type, boolean required) {}
record Condition(String field, String operator, String parameter) {}
record Sort(String field, String direction) {}
record ObjectRef(long id, long sourceId, String identityHash, long version, String metadataHash) {}
record ServiceDefinition(String name, String description, String method, String path,
        String mode, long sourceId, List<ObjectRef> objects, List<String> outputFields,
        List<ServiceInput.Parameter> parameters, List<Condition> conditions, List<Sort> sort,
        String sql, int maxPageSize) {}
```

`mode=OBJECT` 要求恰好一个对象且 `sql=null`；`mode=SQL` 要求至少一个同源对象，`conditions` 和 `sort` 为空，`sql` 非空。排序方向仅 `ASC`、`DESC`；条件运算符首版仅 `EQ`、`NE`、`GT`、`GTE`、`LT`、`LTE`、`CONTAINS`、`STARTS_WITH`。每个非空条件必须绑定一个已声明参数，参数不得命名为 `page`、`size`。`maxPageSize` 不能超过 `QueryLimits.maxRows()`。时间类型的解析和 JDBC 绑定使用明确的 ISO 8601 格式，不使用字符串拼 SQL。

客户端请求使用 `ServiceDraftInput`，字段与 `ServiceDefinition` 相同，唯独用 `List<Long> objectIds` 代替 `List<ObjectRef> objects`；禁止客户端提交 `identityHash`、`version` 或 `credentialRevision`。服务端根据 `ObjectStore.find` 和 `ObjectStore.identityHash` 重建 `sourceId`、`identityHash`、`version`；客户端提交的同名快照字段不得视为可信。保存和发布时锁定服务以及按 ID 升序锁定的 `data_objects` 行，读取登记字段并生成快照；数据对象删除、结构发布及服务保存必须共享一致的对象锁顺序。已发布版本快照另保存输出、条件和排序所需字段的物理元数据摘要（字段名、JDBC 类型、长度、精度、可空性、主键及顺序），具体以数据库 JDBC 元数据中可稳定获得的字段为准。`ServiceDefinitionStore` 接受的仅是经过请求转换和对象快照重建的内部 `ServiceDefinition`；即便如此，注入的验证器仍必须重新校验，不得信任 controller 单独执行的检查。

运行前检查已登记对象 `identityHash`、`version` 与快照一致，并使用**服务专用只读身份**读取当前物理元数据，比较该字段摘要；检查失败或元数据权限不足时失败关闭。对象重命名或外部 DDL 发生在检查与执行之间仍存在跨数据库时序窗口；执行 SQL 只能使用已编译的显式字段、固定对象与参数绑定，数据库权限仍是最终约束。不能在未经各目标数据库验证的情况下宣称彻底消除该窗口。

管理 API 约定如下；所有写操作走现有会话认证、CSRF 和 `PermissionCatalog`，服务秘密只在外部验证请求内瞬时使用：

| 方法和路径 | 请求 / 结果 | 权限 |
| --- | --- | --- |
| `GET /api/data-service-admin/services` | 按名称、状态分页 | `service.definition.read` |
| `POST /api/data-service-admin/services` | `ServiceDraftInput` → `{id,revision}` | `service.definition.create` + 数据源及对象访问 |
| `GET /api/data-service-admin/services/{id}` | 草稿、revision、发布版本、状态 | `service.definition.read` |
| `PUT /api/data-service-admin/services/{id}/draft` | `{revision,definition: ServiceDraftInput}`；revision 不匹配 409 | `service.definition.update` + 数据源及对象访问 |
| `POST /api/data-service-admin/services/{id}/debug` | `{revision,params,page,size}`；仅使用草稿 | `service.definition.debug` + 数据源及对象访问 |
| `POST /api/data-service-admin/services/{id}/publish` | `{revision}`；返回已发布版本 | `service.definition.publish` + 数据源及对象访问 |
| `POST /api/data-service-admin/services/{id}/offline` | 下线当前路由 | `service.definition.offline` |
| `GET /api/data-service-admin/spaces`、`POST /api/data-service-admin/spaces` | 分页列表 / `{name,contactName,contactInfo}` | `service.space.read` / `service.space.create` |
| `PUT /api/data-service-admin/spaces/{id}`、`POST /api/data-service-admin/spaces/{id}/disable` | 更新联系人 / 停用空间 | `service.space.update` / `service.space.disable` |
| `POST /api/data-service-admin/spaces/{id}/keys`、`POST /api/data-service-admin/spaces/{id}/keys/{keyId}/disable` | `{name}` → 一次性 `{id,token}` / 停用 | `service.space.manage_key` |
| `PUT /api/data-service-admin/spaces/{id}/services/{serviceId}`、`DELETE` 同路径 | `{limitPerMinute}` 授权或修改上限 / 撤销 | `service.space.manage_grant` |
| `GET /api/data-service-admin/spaces/{id}/usage` | 不含明文密钥、参数值的数据汇总 | `service.space.read_usage` |
| `PUT /api/data-service-admin/sources/{sourceId}/credential` | `{username,password}`；加密保存，返回 204 | `service.credential.manage` + 数据源访问 |
| `POST /api/data-service-admin/sources/{sourceId}/credential/attest` | `{revision}`；管理员确认已核验该版本数据库账号的只读权限 | `service.credential.manage` + 数据源访问 |

平台人员的“外部调用验证”不另设服务端代理接口：前端直接向当前域的已发布 `/api/data-service/{path}` 发 GET/POST，并由浏览器临时附上用户输入的 `Authorization`；仅具备 `service.definition.debug` 的页面可显示该工具。后端仍必须按普通外部调用鉴权和限流。前端不得存入 localStorage、sessionStorage、URL、控制台或应用日志，关闭弹窗清空内存。GET 查询参数可能被浏览器、服务器和代理记录，界面必须提示避免将敏感信息放在 GET；平台请求日志和反向代理日志须配置不记录该服务的 query string。POST 正文也不可记录。

现有 `datasource.object.read`、`datasource.object.preview` 属于模块级权限，不包含逐对象行列授权。首版草稿创建、调试和发布同时要求 `datasource.source.read`、`datasource.object.read`、`datasource.object.preview` 和对应服务管理权限；不把这些权限描述为逐对象授权。外部访问只按服务与空间授权，服务返回范围由管理员在发布前确保可向获授权企业共享；不同企业有不同行范围时分别发布受限服务。

## SQL 子集与失败关闭规则

固定使用 JSqlParser 4.9，添加下面的 Maven 依赖；使用其原始 `Select`、`PlainSelect`、`Table`、`Column`、`JdbcNamedParameter` 和表达式节点，不使用升级版 visitor 的 API。

```xml
<dependency>
  <groupId>com.github.jsqlparser</groupId>
  <artifactId>jsqlparser</artifactId>
  <version>4.9</version>
</dependency>
```

首个支持范围为一个 `PlainSelect`，一个已选物理 `Table` 和零个或多个以显式 `ON` 条件连接的已选物理 `Table`；输出项为经过字段解析的明确列引用，不允许 `*`。允许 `WHERE` 中的括号、`AND`、`OR`、`NOT`、`=`、`<>`、`>`、`>=`、`<`、`<=`、`LIKE`、`IS NULL`、列、字面量和命名参数。限制 SQL 长度 64 KiB、节点数 2000、连接数 8、参数数 100；只允许普通 INNER / LEFT JOIN。SQL 模式的排序由列引用和 ASC/DESC 构成；禁止在 SQL 中自行设置分页，由服务执行器统一分页。

为保持可审核的正向子集，首版显式拒绝以下任何节点或语法，而非只跳过：`WITH`/CTE、所有子查询、UNION 等集合操作、函数调用（含聚合和用户函数）、GROUP BY、HAVING、窗口函数、PIVOT、APPLY、表值函数、临时表、远程服务器名、`SELECT INTO`、`FOR UPDATE`、SQL hint、`LIMIT`、`OFFSET`、`FETCH`、`TOP`、多语句和未认识的语法。4.9 的 `PlainSelect` 除输出项和 WHERE 外还包含 `getIntoTables()`、`getForMode()`、`getTop()`、`getOracleHint()` 等可能改变行为的属性，校验器必须逐项白名单检查，不得只检查类名或遍历表名；其父类 `Select` 的 `getWithItemsList()`、`getForClause()`、`getLimit()`、`getOffset()`、`getFetch()` 也必须检查。AST 节点出现不在白名单的字段或子节点时拒绝。4.9 升级版本前，必须审核全部语义属性及测试矩阵。

解析名字时，JSqlParser 的 `Table.getName()` 及 schema/catalog 须按照数据库元数据的标识符大小写规则与 **本次选定对象** 的 catalog、schema、table 精确匹配；未带 schema 的引用仅当该数据源所选对象中恰有一个同名对象且连接默认 schema 明确相同才允许。别名必须唯一。字段必须能在所属对象的登记字段中唯一解析；无限定名称在多个所选对象存在同名字段时拒绝。SQL 所用每个对象都必须出现在 `objects` 中，且所有对象 `sourceId` 一致。表引用中出现数据库链接、server/catalog 与源数据库不符时拒绝。对于视图、计算列、触发函数以及数据库提供的隐式副作用，SQL 分析无法证明其安全；服务专用数据库账号、对象授权及管理员发布审核仍是必要边界。

对每种目标数据库，能被解析不等于已验证。将支持矩阵初始设为四种均 `UNVERIFIED`，仅在通过针对该数据库版本和驱动的自动化安全测试及真实数据库权限测试后配置为 `VERIFIED`。未验证的 SQL 模式在保存草稿时可编辑，发布与执行返回 `SQL_DIALECT_UNVERIFIED`；不能绕过检查。该矩阵只约束 SQL 模式，不禁止经过验证的单对象查询。管理员不能通过请求参数覆盖这一状态。

### 解析安全测试用例

测试类 `backend/src/test/java/com/example/governance/serviceapi/SqlReadOnlyValidatorTest.java` 对如下输入逐个断言 `accept` 或 `reject`；参数集固定为 `customerId`，允许对象为 `crm.customer(customer_id, customer_name)` 和 `crm.orders(customer_id, amount)`，同源且 schema 确定。

| SQL | 期望 |
| --- | --- |
| `SELECT c.customer_id FROM crm.customer c WHERE c.customer_id = :customerId` | 接受 |
| `SELECT c.customer_name, o.amount FROM crm.customer c LEFT JOIN crm.orders o ON c.customer_id = o.customer_id WHERE c.customer_id = :customerId` | 接受 |
| `SELECT * FROM crm.customer` | 拒绝：不能证明字段范围 |
| `SELECT customer_id FROM crm.customer c JOIN crm.orders o ON c.customer_id=o.customer_id` | 拒绝：字段归属不明确 |
| `SELECT nextval('s') FROM crm.customer` | 拒绝：函数调用 |
| `WITH x AS (DELETE FROM crm.customer RETURNING customer_id) SELECT customer_id FROM x` | 拒绝：CTE、修改 |
| `SELECT customer_id INTO copied FROM crm.customer` | 拒绝：写入 |
| `SELECT customer_id FROM crm.customer FOR UPDATE` | 拒绝：锁 |
| `SELECT customer_id FROM crm.customer; DELETE FROM crm.customer` | 拒绝：多语句 |
| `SELECT customer_id FROM crm.not_registered` | 拒绝：未授权对象 |
| `SELECT customer_id FROM other_db.crm.customer` | 拒绝：跨数据库 |
| `SELECT customer_id FROM crm.customer WHERE customer_id = :unknown` | 拒绝：参数未声明 |

除了静态测试，使用 4.9 解析器实际构建 AST 后，对已允许节点逐字段断言；对所有不认识的表达式和来源节点采用默认拒绝。以上限制是首版清晰、可测的 SQL 子集，产品页面须在编辑器旁展示；不能将其包装为支持任意 SQL。

## 路由规范化：完整可复制代码和测试

### 任务 0：路径语义

**创建：** `backend/src/main/java/com/example/governance/serviceapi/ServicePath.java`；**创建测试：** `backend/src/test/java/com/example/governance/serviceapi/ServicePathTest.java`。

- [ ] 先创建下面的测试：

```java
package com.example.governance.serviceapi;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServicePathTest {
    @Test void acceptsOnlyCanonicalRelativePaths() {
        assertEquals("customer/orders", ServicePath.require("customer/orders"));
        for (String path : new String[]{"", "/customer", "customer/", "a//b", "a/../b",
                "a/%2f/b", "Customer", "a_b", "a?b", "a#b", "a\\b"}) {
            assertThrows(IllegalArgumentException.class, () -> ServicePath.require(path), path);
        }
        assertThrows(IllegalArgumentException.class, () -> ServicePath.require(null));
    }
}
```

- [ ] 在仓库根运行 `cd backend; mvn -q '-Dtest=ServicePathTest' test`；预期编译失败，因为 `ServicePath` 尚不存在。
- [ ] 创建完整实现：

```java
package com.example.governance.serviceapi;

/** Canonical relative path; the external prefix is owned by the server. */
public final class ServicePath {
    private ServicePath() {}

    public static String require(String path) {
        if (path == null || path.length() > 180 ||
                !path.matches("[a-z0-9]+(?:-[a-z0-9]+)*(?:/[a-z0-9]+(?:-[a-z0-9]+)*)*")) {
            throw new IllegalArgumentException("Invalid service path");
        }
        return path;
    }
}
```

- [ ] 再次运行 `cd backend; mvn -q '-Dtest=ServicePathTest' test`；预期通过。定义 JSON 中保存相对路径 `customer/orders`，展示和请求时拼上 `/api/data-service/`，避免前端和后端各自重复前缀。
- [ ] 仅在测试通过后提交该任务：

```powershell
git add backend/src/main/java/com/example/governance/serviceapi/ServicePath.java backend/src/test/java/com/example/governance/serviceapi/ServicePathTest.java
git commit -m 'feat(service): 校验服务访问路径'
```

### 任务 0.1：专用查询凭据的存取和连接

**创建：** `backend/src/main/java/com/example/governance/serviceapi/ServiceCredentialStore.java`；**创建测试：** `backend/src/test/java/com/example/governance/serviceapi/ServiceCredentialStoreTest.java`。本类只负责密文和连接，不声称能自动证明数据库账户只读；DBA 权限审验与真实库测试是部署前提。

- [ ] 先创建完整测试：

```java
package com.example.governance.serviceapi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.driver.ConnectionFactory;
import java.sql.Connection;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ServiceCredentialStoreTest {
    @Test void storesEncryptedSecretAndUsesDedicatedIdentity() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE data_sources(id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE service_source_credentials(source_id BIGINT PRIMARY KEY REFERENCES data_sources(id),username VARCHAR(128) NOT NULL,password_cipher TEXT NOT NULL,revision BIGINT NOT NULL,attested_revision BIGINT,attested_definition_hash CHAR(64),attested_by BIGINT,attested_at TIMESTAMP,updated_at TIMESTAMP NOT NULL)");
        jdbc.update("INSERT INTO data_sources(id) VALUES (1)");
        var sources = mock(DataSourceStore.class);
        var factory = mock(ConnectionFactory.class);
        var connection = mock(Connection.class);
        var source = new DataSourceDefinition("orders", "MYSQL:8.x", "localhost", 3306, "orders", "writer");
        when(sources.find(1)).thenReturn(Optional.of(source));
        when(factory.open(any(), anyString())).thenReturn(connection);
        var cipher = new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var store = new ServiceCredentialStore(jdbc, new DataSourceTransactionManager(db), cipher, sources, factory);

        store.put(1, "reader", "sensitive-value");
        assertNotEquals("sensitive-value", jdbc.queryForObject("SELECT password_cipher FROM service_source_credentials WHERE source_id=1", String.class));
        assertEquals(1, store.view(1).orElseThrow().revision());
        assertFalse(store.view(1).orElseThrow().attested());
        assertThrows(IllegalStateException.class, () -> store.open(1));
        store.attest(1, 1, 42);
        assertSame(connection, store.open(1));
        verify(factory).open(argThat(d -> d.username().equals("reader") && d.database().equals("orders")), eq("sensitive-value"));

        store.put(1, "reader2", "new-value");
        assertEquals(2, store.view(1).orElseThrow().revision());
        assertThrows(IllegalStateException.class, () -> store.open(1));
        assertThrows(IllegalStateException.class, () -> store.attest(1, 1, 42));
        store.attest(1, 2, 42);
        var changed = new DataSourceDefinition("orders", "MYSQL:8.x", "other-host", 3306, "orders", "writer");
        when(sources.find(1)).thenReturn(Optional.of(changed));
        assertThrows(IllegalStateException.class, () -> store.open(1));
        when(sources.find(1)).thenReturn(Optional.of(source));
        store.delete(1);
        assertTrue(store.view(1).isEmpty());
        assertThrows(IllegalStateException.class, () -> store.open(1));
        assertThrows(IllegalArgumentException.class, () -> store.put(2, "reader", "password"));
    }
}
```

- [ ] 运行 `cd backend; mvn -q '-Dtest=ServiceCredentialStoreTest' test`，预期因为 `ServiceCredentialStore` 不存在而编译失败。
- [ ] 创建下面的完整实现。数据源行锁与 `DataSourceStore.deleteUnused` 的锁一致，避免并发删除与凭据写入竞态。`put`、`delete` 均在事务中锁定该数据源；更新使用 revision 自增。

```java
package com.example.governance.serviceapi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.driver.ConnectionFactory;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class ServiceCredentialStore {
    public record View(long sourceId, String username, long revision, boolean attested) {}
    private record Secret(String username, String cipher, String attestedDefinitionHash) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final CredentialCipher cipher;
    private final DataSourceStore sources;
    private final ConnectionFactory factory;

    public ServiceCredentialStore(JdbcTemplate jdbc, PlatformTransactionManager manager,
            CredentialCipher cipher, DataSourceStore sources, ConnectionFactory factory) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.cipher = cipher;
        this.sources = sources;
        this.factory = factory;
    }

    private void lockSource(long sourceId) {
        if (sourceId < 1 || jdbc.queryForList("SELECT id FROM data_sources WHERE id=? FOR UPDATE", Long.class, sourceId).isEmpty())
            throw new IllegalArgumentException("Unknown data source");
    }

    public void put(long sourceId, String username, String password) throws GeneralSecurityException {
        if (username == null || username.isBlank() || username.length() > 128 || password == null || password.isEmpty())
            throw new IllegalArgumentException("Invalid service credential");
        String encrypted = cipher.encrypt(password);
        tx.executeWithoutResult(status -> {
            lockSource(sourceId);
            int changed = jdbc.update("UPDATE service_source_credentials SET username=?,password_cipher=?,revision=revision+1,attested_revision=NULL,attested_definition_hash=NULL,attested_by=NULL,attested_at=NULL,updated_at=CURRENT_TIMESTAMP WHERE source_id=?", username, encrypted, sourceId);
            if (changed == 0) jdbc.update("INSERT INTO service_source_credentials(source_id,username,password_cipher,revision,updated_at) VALUES (?,?,?,1,CURRENT_TIMESTAMP)", sourceId, username, encrypted);
        });
    }

    public void delete(long sourceId) {
        tx.executeWithoutResult(status -> {
            lockSource(sourceId);
            jdbc.update("DELETE FROM service_source_credentials WHERE source_id=?", sourceId);
        });
    }

    public Optional<View> view(long sourceId) {
        var definition = sources.find(sourceId);
        return jdbc.query("SELECT source_id,username,revision,attested_revision,attested_definition_hash FROM service_source_credentials WHERE source_id=?",
            (rs, row) -> {
                Long attestedRevision = rs.getObject(4, Long.class);
                long revision = rs.getLong(3);
                boolean attested = attestedRevision != null && attestedRevision == revision && definition.isPresent()
                    && definitionHash(definition.get()).equals(rs.getString(5));
                return new View(rs.getLong(1), rs.getString(2), revision, attested);
            }, sourceId).stream().findFirst();
    }

    public void attest(long sourceId, long expectedRevision, long actorId) {
        if (actorId < 1 || expectedRevision < 1) throw new IllegalArgumentException("Invalid attestation");
        tx.executeWithoutResult(status -> {
            lockSource(sourceId);
            var original = sources.find(sourceId).orElseThrow(() -> new IllegalArgumentException("Unknown data source"));
            int changed = jdbc.update("UPDATE service_source_credentials SET attested_revision=revision,attested_definition_hash=?,attested_by=?,attested_at=CURRENT_TIMESTAMP WHERE source_id=? AND revision=?",
                definitionHash(original), actorId, sourceId, expectedRevision);
            if (changed != 1) throw new IllegalStateException("Credential configuration changed");
        });
    }

    private static String definitionHash(DataSourceDefinition definition) {
        try {
            var canonical = List.of(definition.profileId(), definition.host(), definition.port(), definition.database(),
                definition.driverId() == null ? "" : definition.driverId().toString(), new TreeMap<>(definition.options()));
            byte[] bytes = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(canonical);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception impossible) { throw new IllegalStateException("Cannot fingerprint data source configuration", impossible); }
    }

    public Connection open(long sourceId) throws SQLException, GeneralSecurityException {
        var original = sources.find(sourceId).orElseThrow(() -> new IllegalArgumentException("Unknown data source"));
        Secret secret = jdbc.query("SELECT username,password_cipher,attested_definition_hash FROM service_source_credentials WHERE source_id=? AND attested_revision=revision",
            (rs, row) -> new Secret(rs.getString(1), rs.getString(2), rs.getString(3)), sourceId).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Service credential is not configured or attested"));
        if (!definitionHash(original).equals(secret.attestedDefinitionHash())) throw new IllegalStateException("Data source configuration changed");
        var readonly = new DataSourceDefinition(original.name(), original.profileId(), original.host(), original.port(),
            original.database(), secret.username(), original.driverId(), original.options());
        return factory.open(readonly, cipher.decrypt(secret.cipher()));
    }
}
```

- [ ] 运行 `cd backend; mvn -q '-Dtest=ServiceCredentialStoreTest' test`，预期通过。使用 `ServiceConfiguration` 注册此 bean；设置、删除凭据的控制器和页面必须分别验证 `service.credential.manage`、数据源访问权限、CSRF 和审计。不得将密码、密文或完整 JDBC URL写入日志。
- [ ] 为凭据管理添加 `DELETE /api/data-service-admin/sources/{sourceId}/credential`，对应 `service.credential.manage`；响应 204 且之后 `open` 失败。凭据轮换后新请求使用新凭据；已获取连接的在途查询允许完成，不声称可以远程撤销已建立连接。
- [ ] 提交时只加入本任务两个代码文件、bean 注册及其测试，禁止使用 `git add .`：

```powershell
git add backend/src/main/java/com/example/governance/serviceapi/ServiceCredentialStore.java backend/src/test/java/com/example/governance/serviceapi/ServiceCredentialStoreTest.java backend/src/main/java/com/example/governance/serviceapi/ServiceConfiguration.java
git commit -m 'feat(service): 独立管理查询凭据'
```

### 任务 0.2：密钥生成和摘要

**创建：** `backend/src/main/java/com/example/governance/serviceapi/ServiceToken.java`；**创建测试：** `backend/src/test/java/com/example/governance/serviceapi/ServiceTokenTest.java`。数据库只允许保存生成结果中的 `digest`；controller 仅在创建密钥的响应中读取 `token`。

- [ ] 先写入以下测试：

```java
package com.example.governance.serviceapi;

import java.util.HashSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceTokenTest {
    @Test void generatesDistinctCanonicalSecretsAndStableDigests() {
        var digests = new HashSet<String>();
        for (int i = 0; i < 100; i++) {
            var issued = ServiceToken.issue();
            assertTrue(issued.token().matches("[A-Za-z0-9_-]{43}"));
            assertEquals(64, issued.digest().length());
            assertEquals(issued.digest(), ServiceToken.digest(issued.token()));
            assertTrue(digests.add(issued.digest()));
            assertFalse(issued.toString().contains(issued.token()));
        }
    }

    @Test void rejectsMalformedAndNonCanonicalValues() {
        for (String value : new String[]{"", "Bearer x", "a".repeat(42), "a".repeat(44),
                "a".repeat(42) + "!", "a".repeat(42) + "B"}) {
            assertThrows(IllegalArgumentException.class, () -> ServiceToken.digest(value));
        }
        assertThrows(IllegalArgumentException.class, () -> ServiceToken.digest(null));
    }
}
```

- [ ] 运行 `cd backend; mvn -q '-Dtest=ServiceTokenTest' test`；预期编译失败，因为实现尚不存在。
- [ ] 创建完整实现。拒绝非规范 Base64URL 编码，避免同一字节序列存在多个文本形式；`Issued.toString()` 不输出秘密。

```java
package com.example.governance.serviceapi;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

public final class ServiceToken {
    private static final SecureRandom RANDOM = new SecureRandom();
    private ServiceToken() {}

    public record Issued(String token, String digest) {
        @Override public String toString() { return "Issued[token=[redacted], digest=[redacted]]"; }
    }

    public static Issued issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        try {
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            return new Issued(token, digest(token));
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    public static String digest(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}"))
            throw new IllegalArgumentException("Invalid token");
        byte[] decoded;
        try { decoded = Base64.getUrlDecoder().decode(token); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid token"); }
        try {
            if (decoded.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(token))
                throw new IllegalArgumentException("Invalid token");
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 unavailable", impossible);
            }
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }
}
```

- [ ] 再运行 `cd backend; mvn -q '-Dtest=ServiceTokenTest' test`；预期通过。`Issued` 对象本身不要作为 controller 响应返回：使用仅含 `{id,token}` 的独立 DTO，避免将摘要返回给浏览器。
- [ ] 提交：

```powershell
git add backend/src/main/java/com/example/governance/serviceapi/ServiceToken.java backend/src/test/java/com/example/governance/serviceapi/ServiceTokenTest.java
git commit -m 'feat(service): 生成并校验空间访问密钥'
```

### 任务 0.3：统一参数解析

参数必须在**网关鉴权、授权和限流成功之后**解析，避免通过参数错误响应探测受限服务。`page`、`size` 默认 1、20；以服务 `maxPageSize` 和全局 `QueryLimits.maxRows()` 的较小值为上限；非正数、整数溢出和大于上限均返回 400，不静默截断。GET 拒绝重复键，POST 要求 `Content-Type: application/json` 且顶层是对象；`page`、`size` 与业务参数均放入同一个 JSON 对象。POST 的数组、嵌套对象和显式重复 JSON 键也返回 400；必须启用 Jackson 的严格重复键检测，默认 `ObjectMapper` 可能会覆盖重复键。

数值、日期转换失败不应回显原始值。`INTEGER` 接受有符号 64 位整数；`DECIMAL` 使用 `BigDecimal` 且最大精度 38；`BOOLEAN` 仅接受 `true`/`false`；`DATE` 使用 ISO `yyyy-MM-dd`；`DATETIME` 使用 ISO 本地时间 `yyyy-MM-dd'T'HH:mm:ss[.fraction]`；`STRING` 最大长度 4096，不自动 trim；显式 null 对必填和可选参数的处理相同：必填拒绝，可选代表未传。`CONTAINS` 与 `STARTS_WITH` 的 `%`、`_` 和转义符先转义，再使用 JDBC 参数构造 `LIKE ? ESCAPE`；不能把调用方值插入 SQL 字符串。

`ServiceQueryCompiler` 的确定性测试必须断言：`{"customerId":"x' OR 1=1 --"}` 被作为单个参数绑定，不改变查询文本；`{"page":0}`、`{"size":1001}`、`{"unexpected":"x"}`、重复 GET 键、重复 JSON 键全部被拒绝。执行时将列、表、schema 和 catalog 当作独立标识符处理并使用数据库元数据提供的引用符转义；不得将 `schema.table` 作为一个整体引用。Oracle 的 `ROWNUM` 和 SQL Server 的 `OFFSET … FETCH` 分页需结合 `dataobject/PreviewPagination.java` 的经验分别实现，不能简单使用 MySQL 的 LIMIT。

#### 参数解析代码和测试

**创建测试：** `backend/src/test/java/com/example/governance/serviceapi/ServiceInputTest.java`。

```java
package com.example.governance.serviceapi;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceInputTest {
    private final List<ServiceInput.Parameter> specs = List.of(
        new ServiceInput.Parameter("customerId", "STRING", true),
        new ServiceInput.Parameter("amount", "DECIMAL", false));

    @Test void preservesUntrustedTextAsValueAndDefaultsPaging() {
        String injection = "x' OR 1=1 --";
        var result = ServiceInput.parse(specs, Map.of("customerId", injection), 100);
        assertEquals(injection, result.values().get("customerId"));
        assertEquals(1, result.page());
        assertEquals(20, result.size());
    }

    @Test void validatesTypesLimitsAndUnknownParameters() {
        var result = ServiceInput.parse(specs, Map.of("customerId", "001", "amount", "12.30", "page", "2", "size", "25"), 100);
        assertEquals("001", result.values().get("customerId"));
        assertEquals(new BigDecimal("12.30"), result.values().get("amount"));
        assertEquals(2, result.page());
        assertEquals(25, result.size());
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of(), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "page", "0"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "size", "101"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "extra", "x"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "amount", "1e9999"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", List.of("a", "b")), 100));
    }
}
```

运行 `cd backend; mvn -q '-Dtest=ServiceInputTest' test`，预期因类不存在而失败。然后创建 `backend/src/main/java/com/example/governance/serviceapi/ServiceInput.java`：

```java
package com.example.governance.serviceapi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Normalizes scalar values only; never embeds them into a SQL string. */
public final class ServiceInput {
    public record Parameter(String name, String type, boolean required) {}
    public record Parsed(int page, int size, Map<String, Object> values) {}
    private static final Set<String> TYPES = Set.of("STRING", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "DATETIME");
    private ServiceInput() {}

    public static Parsed parse(List<Parameter> specs, Map<String, ?> raw, int maxSize) {
        if (specs == null || raw == null || maxSize < 1 || maxSize > 1000 || specs.size() > 100)
            throw invalid();
        Map<String, Parameter> declarations = new HashMap<>();
        for (Parameter p : specs) {
            if (p == null || p.name() == null || !p.name().matches("[A-Za-z][A-Za-z0-9_]{0,63}") ||
                    p.type() == null || !TYPES.contains(p.type()) || Set.of("page", "size").contains(p.name()) ||
                    declarations.putIfAbsent(p.name(), p) != null) throw invalid();
        }
        Set<String> allowed = new HashSet<>(declarations.keySet());
        allowed.add("page"); allowed.add("size");
        if (!allowed.containsAll(raw.keySet())) throw invalid();
        int page = positiveInt(raw.containsKey("page") ? raw.get("page") : 1);
        int size = positiveInt(raw.containsKey("size") ? raw.get("size") : Math.min(20, maxSize));
        if (size > maxSize) throw invalid();
        Map<String, Object> converted = new HashMap<>();
        for (Parameter p : specs) {
            Object value = raw.get(p.name());
            if (value == null) {
                if (p.required()) throw invalid();
                continue;
            }
            converted.put(p.name(), convert(p.type(), value));
        }
        return new Parsed(page, size, Map.copyOf(converted));
    }

    private static int positiveInt(Object value) {
        if (!(value instanceof String || value instanceof Number)) throw invalid();
        try {
            int result = Integer.parseInt(value.toString());
            if (result < 1) throw invalid();
            return result;
        } catch (NumberFormatException e) { throw invalid(); }
    }

    private static Object convert(String type, Object value) {
        if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) throw invalid();
        String text = value.toString();
        if (text.length() > 4096) throw invalid();
        try {
            return switch (type) {
                case "STRING" -> {
                    if (!(value instanceof String)) throw invalid();
                    yield text;
                }
                case "INTEGER" -> Long.valueOf(text);
                case "DECIMAL" -> {
                    BigDecimal decimal = new BigDecimal(text);
                    if (decimal.precision() > 38 || decimal.scale() < -38 || decimal.scale() > 38) throw invalid();
                    yield decimal;
                }
                case "BOOLEAN" -> {
                    if (!"true".equals(text) && !"false".equals(text)) throw invalid();
                    yield Boolean.valueOf(text);
                }
                case "DATE" -> LocalDate.parse(text);
                case "DATETIME" -> LocalDateTime.parse(text);
                default -> throw invalid();
            };
        } catch (java.time.DateTimeException | NumberFormatException e) { throw invalid(); }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid service request parameters");
    }
}
```

再次执行 `cd backend; mvn -q '-Dtest=ServiceInputTest' test`，预期通过。GET 在构造 `Map` 前检查 Servlet `getParameterMap()` 每项数组长度必须为 1；JSON 在反序列化前启用严格重复键检测，否则转换成 `Map` 后已无法判断是否重复。`page` 和 `size` 只能由网关使用，不可作为 JDBC 业务参数。分页偏移使用 `Math.multiplyExact((long) page - 1, size)`；加设最大偏移量并测试，避免深分页耗尽资源。

将设计 DTO 的 `Parameter` 移为 `ServiceInput.Parameter`；所有 `ServiceDefinition.parameters`、测试构造及 JSON 反序列化都引用同一类型，避免重复声明。

### 任务 0.4：认证、授权及并发限流的事务协议

**文件：** `backend/src/main/java/com/example/governance/serviceapi/SpaceAccess.java`、`backend/src/test/java/com/example/governance/serviceapi/SpaceAccessTest.java`；依赖任务 A 的 V43 和任务 0.2 的 `ServiceToken`。

这一任务的关键是授权状态与计数更新的并发语义。调用事务必须按 `space → key → service → route → grant → quota` 的顺序读取或锁定；停用密钥使用 `space → key`，停用空间使用 `space`，下线和发布使用 `service → route`，授权和撤销使用 `space → service → grant`。严格保持这个顺序可降低死锁风险，事务遇到数据库死锁时必须以错误结束，不能自动执行第二次业务查询。

验证的身份是 bearer 密钥，而不是 `AccountPrincipal`。认证成功后、返回结果前提交授权事务；事务提交后若管理员撤销授权，已经取得许可的在途查询可以结束，之后开始的请求必须失败。不要承诺中断已经发送到数据库的查询。限流每分钟以 UTC epoch 秒整除 60，调用完成与否都消耗该次额度；创建调用记录和配额更新同一个事务，任一失败即不执行查询。

**先写完整测试：**

```java
package com.example.governance.serviceapi;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class SpaceAccessTest {
    @Test void spacesAreIsolatedAndRevocationTakesEffect() {
        var f = fixture();
        assertThrows(SpaceAccess.Unauthenticated.class, () -> f.access.begin("bad", "GET", "customer", "r-invalid", f.now));
        assertThrows(SpaceAccess.Forbidden.class, () -> f.access.begin(f.b.token(), "GET", "customer", "r-b", f.now));
        var accepted = f.access.begin(f.a.token(), "GET", "customer", "r-a", f.now);
        assertEquals(1, accepted.serviceId());
        assertEquals(1, accepted.version());
        assertEquals(1, accepted.spaceId());
        assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_invocations", Integer.class));
        f.jdbc.update("DELETE FROM service_space_grants WHERE space_id=1 AND service_id=1");
        assertThrows(SpaceAccess.Forbidden.class, () -> f.access.begin(f.a.token(), "GET", "customer", "r-revoked", f.now));
    }

    @Test void concurrentRequestsCannotExceedLimit() throws Exception {
        var f = fixture();
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            Callable<Boolean> request = () -> {
                start.await();
                try {
                    f.access.begin(f.a.token(), "GET", "customer", UUID.randomUUID().toString(), f.now);
                    return true;
                } catch (SpaceAccess.RateLimited e) { return false; }
            };
            var first = pool.submit(request);
            var second = pool.submit(request);
            start.countDown();
            assertNotEquals(first.get(), second.get());
            assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_invocations", Integer.class));
            assertEquals(1, f.jdbc.queryForObject("SELECT used FROM service_space_quota_windows", Integer.class));
        } finally { pool.shutdownNow(); }
    }

    private static Fixture fixture() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'owner','hash',1,TRUE,'v')");
        jdbc.update("INSERT INTO object_services(id,name,owner_id,draft_json,draft_revision,published_version,state) VALUES (1,'customer',1,'{}',1,1,'PUBLISHED')");
        jdbc.update("INSERT INTO object_service_versions(service_id,version,method,path,definition_json,credential_revision,created_by) VALUES (1,1,'GET','customer','{}',1,1)");
        jdbc.update("INSERT INTO object_service_routes(method,path,service_id,version) VALUES ('GET','customer',1,1)");
        jdbc.update("INSERT INTO service_spaces(id,name,enabled) VALUES (1,'A',TRUE),(2,'B',TRUE)");
        var a = ServiceToken.issue(); var b = ServiceToken.issue();
        jdbc.update("INSERT INTO service_space_keys(id,space_id,name,token_hash,enabled) VALUES (1,1,'A key',?,TRUE),(2,2,'B key',?,TRUE)", a.digest(), b.digest());
        jdbc.update("INSERT INTO service_space_grants(space_id,service_id,limit_per_minute) VALUES (1,1,1)");
        return new Fixture(jdbc, new SpaceAccess(jdbc, new DataSourceTransactionManager(db)), a, b, Instant.parse("2026-12-01T00:00:00Z"));
    }
    private record Fixture(JdbcTemplate jdbc, SpaceAccess access, ServiceToken.Issued a,
            ServiceToken.Issued b, Instant now) {}
}
```

执行 `cd backend; mvn -q '-Dtest=SpaceAccessTest' test`，预计先因类不存在失败。然后创建下面的 `SpaceAccess.java`；注意初始普通读取仅用于定位 ID，真正授权必须基于后续 `FOR UPDATE` 的当前读。尤其 MySQL `REPEATABLE READ` 下不能拿普通读取的旧快照作为授权结果。

```java
package com.example.governance.serviceapi;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class SpaceAccess {
    public static final class Unauthenticated extends RuntimeException {}
    public static final class Forbidden extends RuntimeException {}
    public static final class NotFound extends RuntimeException {}
    public static final class MethodNotAllowed extends RuntimeException {}
    public static final class RateLimited extends RuntimeException {}
    public record Admission(long invocationId, long serviceId, long version, long spaceId, long keyId) {}
    private record Key(long id, long spaceId) {}
    private record Service(long version, String state) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SpaceAccess(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
    }

    public Admission begin(String token, String method, String path, String requestId, Instant now) {
        String digest;
        try { digest = ServiceToken.digest(token); }
        catch (IllegalArgumentException invalid) { throw new Unauthenticated(); }
        ServicePath.require(path);
        if (method == null || !List.of("GET", "POST").contains(method) || now == null || requestId == null || requestId.isBlank() || requestId.length() > 36)
            throw new IllegalArgumentException("Invalid request metadata");
        Admission result = tx.execute(status -> {
            var candidates = jdbc.query("SELECT id,space_id FROM service_space_keys WHERE token_hash=?",
                (rs, row) -> new Key(rs.getLong(1), rs.getLong(2)), digest);
            if (candidates.isEmpty()) throw new Unauthenticated();
            Key key = candidates.get(0);
            var spaces = jdbc.query("SELECT enabled FROM service_spaces WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getBoolean(1), key.spaceId());
            if (spaces.isEmpty() || !spaces.get(0)) throw new Unauthenticated();
            var keys = jdbc.query("SELECT enabled FROM service_space_keys WHERE id=? AND space_id=? AND token_hash=? FOR UPDATE",
                (rs, row) -> rs.getBoolean(1), key.id(), key.spaceId(), digest);
            if (keys.isEmpty() || !keys.get(0)) throw new Unauthenticated();

            var ids = jdbc.queryForList("SELECT service_id FROM object_service_routes WHERE method=? AND path=?",
                Long.class, method, path);
            if (ids.isEmpty()) {
                if (!jdbc.queryForList("SELECT service_id FROM object_service_routes WHERE path=?", Long.class, path).isEmpty())
                    throw new MethodNotAllowed();
                throw new NotFound();
            }
            long serviceId = ids.get(0);
            var services = jdbc.query("SELECT published_version,state FROM object_services WHERE id=? FOR UPDATE",
                (rs, row) -> new Service(rs.getLong(1), rs.getString(2)), serviceId);
            if (services.isEmpty() || !"PUBLISHED".equals(services.get(0).state())) throw new NotFound();
            long version = services.get(0).version();
            var routes = jdbc.queryForList("SELECT version FROM object_service_routes WHERE method=? AND path=? AND service_id=? FOR UPDATE",
                Long.class, method, path, serviceId);
            if (routes.size() != 1 || routes.get(0) != version) throw new NotFound();

            var grants = jdbc.queryForList("SELECT limit_per_minute FROM service_space_grants WHERE space_id=? AND service_id=? FOR UPDATE",
                Integer.class, key.spaceId(), serviceId);
            if (grants.size() != 1) throw new Forbidden();
            int limit = grants.get(0);
            long minute = Math.floorDiv(now.getEpochSecond(), 60);
            var windows = jdbc.queryForList("SELECT used FROM service_space_quota_windows WHERE space_id=? AND service_id=? AND minute_epoch=? FOR UPDATE",
                Integer.class, key.spaceId(), serviceId, minute);
            int used = windows.isEmpty() ? 0 : windows.get(0);
            if (used >= limit) throw new RateLimited();
            if (windows.isEmpty()) {
                jdbc.update("INSERT INTO service_space_quota_windows(space_id,service_id,minute_epoch,used) VALUES (?,?,?,1)", key.spaceId(), serviceId, minute);
            } else {
                jdbc.update("UPDATE service_space_quota_windows SET used=used+1 WHERE space_id=? AND service_id=? AND minute_epoch=?", key.spaceId(), serviceId, minute);
            }
            var generated = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                var st = connection.prepareStatement("INSERT INTO object_service_invocations(service_id,version,space_id,key_id,request_id,started_at,outcome) VALUES (?,?,?,?,?,?,'PENDING')", new String[]{"id"});
                st.setLong(1, serviceId); st.setLong(2, version); st.setLong(3, key.spaceId()); st.setLong(4, key.id());
                st.setString(5, requestId); st.setTimestamp(6, Timestamp.from(now)); return st;
            }, generated);
            if (generated.getKey() == null) throw new IllegalStateException("Invocation ID unavailable");
            return new Admission(generated.getKey().longValue(), serviceId, version, key.spaceId(), key.id());
        });
        if (result == null) throw new IllegalStateException("Admission transaction unavailable");
        return result;
    }
}
```

重新运行 `cd backend; mvn -q '-Dtest=SpaceAccessTest' test`，预期通过。再补充测试：停用 key、停用 space、下线服务、POST 调用 GET 路由、窗口翻分钟，以及限额变更和撤销与并发调用的锁顺序。通过后只提交 `SpaceAccess.java` 和 `SpaceAccessTest.java`。

此实现的初始路由定位可能在发布事务同时切换路由时读到旧值；最终通过 `FOR UPDATE` 重读路由和版本，若不一致则失败关闭，不得把旧版本当作新版本运行。若产品需要消除该短暂失败，之后可以针对无执行副作用的**认证阶段**增加有限次重读，不得对实际数据库查询自动重放。

### 任务 0.5：服务草稿与版本持久化

**创建：** `backend/src/main/java/com/example/governance/serviceapi/ServiceDefinition.java`、`ServiceDefinitionStore.java`；**创建测试：** `backend/src/test/java/com/example/governance/serviceapi/ServiceDefinitionStoreTest.java`。依赖 V43、`ServiceInput` 和 `ServicePath`。

#### 定义和持久化代码

先保存类型文件：

```java
package com.example.governance.serviceapi;

import java.util.List;

public record ServiceDefinition(String name, String description, String method, String path,
        String mode, long sourceId, List<ObjectRef> objects, List<String> outputFields,
        List<ServiceInput.Parameter> parameters, List<Condition> conditions, List<Sort> sort,
        String sql, int maxPageSize) {
    public record ObjectRef(long id, long sourceId, String identityHash, long version, String metadataHash) {}
    public record Condition(String field, String operator, String parameter) {}
    public record Sort(String field, String direction) {}
}
```

**先写完整测试：**

```java
package com.example.governance.serviceapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class ServiceDefinitionStoreTest {
    @Test void publishedSnapshotRemainsStableUntilRepublished() {
        var f = fixture();
        long id = f.store.create(1, definition("original", "customer"));
        assertEquals(1, f.store.find(id).revision());
        assertEquals(1, f.store.publish(id, 1, 1));
        assertEquals("original", f.store.published(id).name());
        assertEquals(2, f.store.save(id, 1, definition("changed", "customer")));
        assertEquals("original", f.store.published(id).name());
        assertThrows(IllegalStateException.class, () -> f.store.save(id, 1, definition("stale", "customer")));
        assertEquals(2, f.store.publish(id, 2, 1));
        assertEquals("changed", f.store.published(id).name());
        assertEquals("original", f.store.version(id, 1).name());
        assertEquals(2, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_versions WHERE service_id=?", Integer.class, id));
        f.store.offline(id);
        assertThrows(IllegalStateException.class, () -> f.store.published(id));
        assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_routes WHERE service_id=?", Integer.class, id));
    }

    @Test void routeConflictRollsBackAndPreservesOriginalRoute() {
        var f = fixture();
        long first = f.store.create(1, definition("first", "first"));
        long second = f.store.create(1, definition("second", "second"));
        f.store.publish(first, 1, 1); f.store.publish(second, 1, 1);
        f.store.save(second, 1, definition("second", "first"));
        assertThrows(IllegalStateException.class, () -> f.store.publish(second, 2, 1));
        assertEquals("second", f.store.published(second).path());
        assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_routes WHERE service_id=? AND path='second'", Integer.class, second));
    }

    private static ServiceDefinition definition(String name, String path) {
        return new ServiceDefinition(name, "", "GET", path, "OBJECT", 1,
            List.of(new ServiceDefinition.ObjectRef(1, 1, "a".repeat(64), 1, "b".repeat(64))),
            List.of("customer_id"), List.of(), List.of(), List.of(), null, 100);
    }

    private static Fixture fixture() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'owner','hash',1,TRUE,'v')");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (1,'source','MYSQL','MYSQL:8.x','localhost',3306,'db','u','cipher')");
        jdbc.update("INSERT INTO object_directories(id,name) VALUES (1,'directory')");
        jdbc.update("INSERT INTO data_objects(id,directory_id,source_id,catalog_name,schema_name,table_name,object_type,identity_hash,display_name) VALUES (1,1,1,'db','','customer','TABLE',?,'customer')", "a".repeat(64));
        var validator = (ServiceDefinitionStore.Validator) definition -> new ServiceDefinitionStore.Validated(definition, 1);
        return new Fixture(jdbc, new ServiceDefinitionStore(jdbc, new DataSourceTransactionManager(db), new ObjectMapper(), validator));
    }
    private record Fixture(JdbcTemplate jdbc, ServiceDefinitionStore store) {}
}
```

执行 `cd backend; mvn -q '-Dtest=ServiceDefinitionStoreTest' test`，预期因为存储类不存在而失败。

接着创建 `ServiceDefinitionStore.java`：

```java
package com.example.governance.serviceapi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Persists drafts and immutable releases; validation is supplied by the query boundary. */
public final class ServiceDefinitionStore {
    public record Validated(ServiceDefinition definition, long credentialRevision) {}
    public interface Validator { Validated validate(ServiceDefinition definition); }
    public record Draft(long id, long revision, String state, Long publishedVersion, ServiceDefinition definition) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final Validator validator;

    public ServiceDefinitionStore(JdbcTemplate jdbc, PlatformTransactionManager manager, ObjectMapper mapper, Validator validator) {
        this.jdbc = jdbc; this.tx = new TransactionTemplate(manager); this.mapper = mapper; this.validator = validator;
    }

    public long create(long owner, ServiceDefinition input) {
        Long id = tx.execute(status -> {
            var valid = validated(input);
            var d = valid.definition();
            var key = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                var st = connection.prepareStatement("INSERT INTO object_services(name,description,owner_id,draft_json,draft_revision,state) VALUES (?,?,?,?,1,'DRAFT')", new String[]{"id"});
                st.setString(1, d.name()); st.setString(2, d.description()); st.setLong(3, owner); st.setString(4, json(d)); return st;
            }, key);
            if (key.getKey() == null) throw new IllegalStateException("Service ID unavailable");
            long created = key.getKey().longValue();
            writeDraftRefs(created, d.objects());
            return created;
        });
        return Objects.requireNonNull(id);
    }

    public long save(long id, long revision, ServiceDefinition input) {
        Long result = tx.execute(status -> {
            long actual = lockRevision(id);
            if (actual != revision) throw new IllegalStateException("Draft changed");
            var d = validated(input).definition();
            int changed = jdbc.update("UPDATE object_services SET name=?,description=?,draft_json=?,draft_revision=draft_revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND draft_revision=?",
                d.name(), d.description(), json(d), id, revision);
            if (changed != 1) throw new IllegalStateException("Draft changed");
            jdbc.update("DELETE FROM object_service_draft_refs WHERE service_id=?", id);
            writeDraftRefs(id, d.objects());
            return revision + 1;
        });
        return Objects.requireNonNull(result);
    }

    public long publish(long id, long revision, long actor) {
        try {
            Long result = tx.execute(status -> {
                long actual = lockRevision(id);
                if (actual != revision) throw new IllegalStateException("Draft changed");
                String raw = jdbc.queryForObject("SELECT draft_json FROM object_services WHERE id=? FOR UPDATE", String.class, id);
                ServiceDefinition stored = parse(raw);
                Validated valid = validated(stored);
                if (!valid.definition().equals(stored)) throw new IllegalStateException("Object metadata changed");
                Long next = jdbc.queryForObject("SELECT COALESCE(MAX(version),0)+1 FROM object_service_versions WHERE service_id=?", Long.class, id);
                long version = Objects.requireNonNull(next);
                jdbc.update("INSERT INTO object_service_versions(service_id,version,method,path,definition_json,credential_revision,created_by) VALUES (?,?,?,?,?,?,?)",
                    id, version, stored.method(), stored.path(), json(stored), valid.credentialRevision(), actor);
                for (var ref : stored.objects()) jdbc.update("INSERT INTO object_service_refs(service_id,version,object_id,source_id,identity_hash,object_version,metadata_hash) VALUES (?,?,?,?,?,?,?)",
                    id, version, ref.id(), ref.sourceId(), ref.identityHash(), ref.version(), ref.metadataHash());
                jdbc.update("DELETE FROM object_service_routes WHERE service_id=?", id);
                jdbc.update("INSERT INTO object_service_routes(method,path,service_id,version) VALUES (?,?,?,?)", stored.method(), stored.path(), id, version);
                jdbc.update("UPDATE object_services SET state='PUBLISHED',published_version=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", version, id);
                return version;
            });
            return Objects.requireNonNull(result);
        } catch (DataIntegrityViolationException conflict) {
            throw new IllegalStateException("Service route or reference conflicts", conflict);
        }
    }

    public void offline(long id) {
        tx.executeWithoutResult(status -> {
            lockRevision(id);
            if (jdbc.update("UPDATE object_services SET state='OFFLINE',updated_at=CURRENT_TIMESTAMP WHERE id=? AND state='PUBLISHED'", id) != 1)
                throw new IllegalStateException("Service is not published");
            jdbc.update("DELETE FROM object_service_routes WHERE service_id=?", id);
        });
    }

    public Draft find(long id) {
        return jdbc.query("SELECT id,draft_revision,state,published_version,draft_json FROM object_services WHERE id=?", (rs, row) ->
            new Draft(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getObject(4, Long.class), parse(rs.getString(5))), id)
            .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown service"));
    }

    public ServiceDefinition published(long id) {
        var drafts = jdbc.query("SELECT published_version,state FROM object_services WHERE id=?", (rs, row) ->
            new Object[]{rs.getObject(1, Long.class), rs.getString(2)}, id);
        if (drafts.isEmpty() || !"PUBLISHED".equals(drafts.get(0)[1]) || drafts.get(0)[0] == null)
            throw new IllegalStateException("Service is not published");
        return jdbc.query("SELECT definition_json FROM object_service_versions WHERE service_id=? AND version=?",
            (rs, row) -> parse(rs.getString(1)), id, drafts.get(0)[0]).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Published version missing"));
    }

    /** Load exactly the immutable version returned by SpaceAccess.Admission. */
    public ServiceDefinition version(long id, long version) {
        return jdbc.query("SELECT definition_json FROM object_service_versions WHERE service_id=? AND version=?",
            (rs, row) -> parse(rs.getString(1)), id, version).stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Service version missing"));
    }

    private Validated validated(ServiceDefinition d) {
        if (d == null || d.name() == null || d.name().isBlank() || d.description() == null || d.objects() == null || d.objects().isEmpty())
            throw new IllegalArgumentException("Invalid service definition");
        ServicePath.require(d.path());
        if (d.method() == null || !List.of("GET", "POST").contains(d.method())) throw new IllegalArgumentException("Invalid method");
        Validated valid = validator.validate(d);
        if (valid == null || valid.definition() == null || valid.credentialRevision() < 1) throw new IllegalStateException("Definition validation unavailable");
        return valid;
    }

    private long lockRevision(long id) {
        return jdbc.queryForList("SELECT draft_revision FROM object_services WHERE id=? FOR UPDATE", Long.class, id)
            .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown service"));
    }

    private void writeDraftRefs(long id, List<ServiceDefinition.ObjectRef> refs) {
        for (var ref : refs) jdbc.update("INSERT INTO object_service_draft_refs(service_id,object_id,source_id,identity_hash,object_version,metadata_hash) VALUES (?,?,?,?,?,?)",
            id, ref.id(), ref.sourceId(), ref.identityHash(), ref.version(), ref.metadataHash());
    }

    private String json(ServiceDefinition definition) {
        try { return mapper.writeValueAsString(definition); }
        catch (JsonProcessingException ex) { throw new IllegalArgumentException("Invalid service definition", ex); }
    }
    private ServiceDefinition parse(String raw) {
        try { return mapper.readValue(raw, ServiceDefinition.class); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Stored service definition is invalid", ex); }
    }
}
```

- [ ] `Validator` 是安全边界，不允许在生产配置中使用测试里的恒通过 lambda。管理控制器须先按当前 Authentication 检查操作权限及数据源、对象访问权限。Validator 接口没有用户参数，负责核对同源对象、可信元数据快照、字段、SQL 方言白名单、服务专用凭据及人工确认；生成的 `Validated` 中 `credentialRevision` 从 `ServiceCredentialStore.view` 读取。外部调用通过 SpaceAccess 取得发布版本，不依赖平台登录态。只有这些检查实现并通过负向测试后，才允许暴露发布或调试接口。
- [ ] 外部调用获得 `SpaceAccess.Admission` 后，只能使用 `version(admission.serviceId(), admission.version())` 加载该次授权的不可变快照，禁止调用会再次读取当前发布版本的 `published(id)`；否则并发重新发布可能导致“按旧授权检查、执行新 SQL”。新版本在授予调用方空间访问同一服务后生效，仍必须满足发布校验。
- [ ] 重跑 `cd backend; mvn -q '-Dtest=ServiceDefinitionStoreTest' test`。检查异常必须触发整个事务回滚，确保路由冲突不会删除原路由；增加不同事务并发保存、发布和对象删除的数据库集成测试。通过后只提交本任务三个文件。

### 任务 0.6：单对象查询编译器

**创建：** `backend/src/main/java/com/example/governance/serviceapi/ServiceQueryCompiler.java`；**创建测试：** `backend/src/test/java/com/example/governance/serviceapi/ServiceQueryCompilerTest.java`。依赖 `ServiceDefinition` 和 `ServiceInput`。

单对象模式生成两条 SQL：一条 COUNT、一条分页查询。筛选值从已验证的 `ServiceInput.Parsed.values` 获取，查询字段必须属于服务端重读的对象元数据；调用方不能改变列、表或运算符。COUNT 和查询在同一只读连接上执行，外部数据库并发变化时二者可能略有差异；不能声称跨数据库强一致快照。offset 超过 100000 一律拒绝。

**先写测试：**

```java
package com.example.governance.serviceapi;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class ServiceQueryCompilerTest {
    @Test void injectionIsBoundAsValueAndOnlySelectedColumnsAreReturned() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        String attack = "x' OR 1=1 --";
        try (var connection = db.getConnection(); var st = connection.createStatement()) {
            st.execute("CREATE SCHEMA \"crm\"");
            st.execute("CREATE TABLE \"crm\".\"customer\" (\"id\" VARCHAR(80), \"name\" VARCHAR(80), \"phone\" VARCHAR(80))");
            try (var insert = connection.prepareStatement("INSERT INTO \"crm\".\"customer\" VALUES (?,?,?)")) {
                insert.setString(1, attack); insert.setString(2, "A"); insert.setString(3, "secret"); insert.executeUpdate();
                insert.setString(1, "other"); insert.setString(2, "B"); insert.setString(3, "secret2"); insert.executeUpdate();
            }
            var table = new ServiceQueryCompiler.Table(ServiceQueryCompiler.Engine.POSTGRESQL, "db", "crm", "customer", Set.of("id", "name", "phone"));
            var parsed = new ServiceInput.Parsed(1, 20, Map.of("customerId", attack));
            var query = ServiceQueryCompiler.compile(table, List.of("id", "name"),
                List.of(new ServiceDefinition.Condition("id", "EQ", "customerId")),
                List.of(new ServiceDefinition.Sort("id", "ASC")), parsed);
            assertFalse(query.pageSql().contains(attack));
            try (var ps = connection.prepareStatement(query.pageSql())) {
                for (int i = 0; i < query.pageValues().size(); i++) ps.setObject(i + 1, query.pageValues().get(i));
                try (var rows = ps.executeQuery()) {
                    assertEquals(2, rows.getMetaData().getColumnCount());
                    assertTrue(rows.next()); assertEquals(attack, rows.getString(1)); assertEquals("A", rows.getString(2));
                    assertFalse(rows.next());
                }
            }
        }
    }

    @Test void rejectsUnregisteredIdentifiersAndUnboundedOffsets() {
        var table = new ServiceQueryCompiler.Table(ServiceQueryCompiler.Engine.MYSQL, "db", "", "customer", Set.of("id"));
        assertThrows(IllegalArgumentException.class, () -> ServiceQueryCompiler.compile(table, List.of("id; DROP TABLE customer"), List.of(), List.of(), new ServiceInput.Parsed(1, 20, Map.of())));
        assertThrows(IllegalArgumentException.class, () -> ServiceQueryCompiler.compile(table, List.of("id"), List.of(), List.of(), new ServiceInput.Parsed(10002, 20, Map.of())));
    }

    @Test void emitsDatabaseSpecificPagination() {
        for (var engine : ServiceQueryCompiler.Engine.values()) {
            var table = new ServiceQueryCompiler.Table(engine, "db", "crm", "customer", Set.of("id"));
            var q = ServiceQueryCompiler.compile(table, List.of("id"), List.of(), List.of(), new ServiceInput.Parsed(2, 10, Map.of()));
            switch (engine) {
                case MYSQL, POSTGRESQL -> { assertTrue(q.pageSql().endsWith("LIMIT ? OFFSET ?")); assertEquals(List.of(10, 10L), q.pageValues()); }
                case ORACLE -> { assertTrue(q.pageSql().contains("ROWNUM <= ?")); assertEquals(List.of(20L, 10L), q.pageValues()); }
                case SQLSERVER -> { assertTrue(q.pageSql().endsWith("OFFSET ? ROWS FETCH NEXT ? ROWS ONLY")); assertEquals(List.of(10L, 10), q.pageValues()); }
            }
        }
    }
}
```

运行 `cd backend; mvn -q '-Dtest=ServiceQueryCompilerTest' test`；预期编译失败。创建完整编译器：

```java
package com.example.governance.serviceapi;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class ServiceQueryCompiler {
    public enum Engine { MYSQL, POSTGRESQL, ORACLE, SQLSERVER }
    public record Table(Engine engine, String catalog, String schema, String table, Set<String> fields) {}
    public record Query(String countSql, List<Object> countValues, String pageSql, List<Object> pageValues, List<String> columns) {}
    private ServiceQueryCompiler() {}

    public static Query compile(Table table, List<String> output, List<ServiceDefinition.Condition> conditions,
            List<ServiceDefinition.Sort> sort, ServiceInput.Parsed request) {
        if (table == null || table.engine() == null || table.fields() == null || output == null || output.isEmpty() || output.size() > 100 ||
                conditions == null || conditions.size() > 100 || sort == null || sort.size() > 100 || request == null ||
                request.values() == null || request.page() < 1 || request.size() < 1 || request.size() > 1000) throw invalid();
        long offset = Math.multiplyExact((long) request.page() - 1, request.size());
        if (offset > 100000) throw invalid();
        if (new HashSet<>(output).size() != output.size() || !table.fields().containsAll(output)) throw invalid();
        String namespace = table.engine() == Engine.MYSQL ? table.catalog() : table.schema();
        String qualified = quote(table.engine(), namespace) + "." + quote(table.engine(), table.table());
        String projection = output.stream().map(field -> quote(table.engine(), field)).collect(Collectors.joining(","));
        var clauses = new ArrayList<String>();
        var values = new ArrayList<Object>();
        Map<String, String> operators = Map.of("EQ", "=", "NE", "<>", "GT", ">", "GTE", ">=", "LT", "<", "LTE", "<=");
        for (var condition : conditions) {
            if (condition == null || condition.field() == null || condition.operator() == null || condition.parameter() == null ||
                    !table.fields().contains(condition.field())) throw invalid();
            String operator = condition.operator();
            if (!operators.containsKey(operator) && !Set.of("CONTAINS", "STARTS_WITH").contains(operator)) throw invalid();
            if (!request.values().containsKey(condition.parameter())) continue;
            Object value = request.values().get(condition.parameter());
            String column = quote(table.engine(), condition.field());
            if (Set.of("CONTAINS", "STARTS_WITH").contains(operator)) {
                if (!(value instanceof String text)) throw invalid();
                String escaped = text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
                if (table.engine() == Engine.SQLSERVER) escaped = escaped.replace("[", "![");
                values.add(operator.equals("CONTAINS") ? "%" + escaped + "%" : escaped + "%");
                clauses.add(column + " LIKE ? ESCAPE '!'");
            } else {
                values.add(value); clauses.add(column + " " + operators.get(operator) + " ?");
            }
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        var ordering = new ArrayList<String>();
        for (var item : sort) {
            if (item == null || item.field() == null || !table.fields().contains(item.field()) ||
                    item.direction() == null || !Set.of("ASC", "DESC").contains(item.direction())) throw invalid();
            ordering.add(quote(table.engine(), item.field()) + " " + item.direction());
        }
        String order = ordering.isEmpty() ? "" : " ORDER BY " + String.join(",", ordering);
        String base = "SELECT " + projection + " FROM " + qualified + where + order;
        String count = "SELECT COUNT(*) FROM " + qualified + where;
        var pagedValues = new ArrayList<>(values);
        String paged;
        switch (table.engine()) {
            case MYSQL, POSTGRESQL -> {
                paged = base + " LIMIT ? OFFSET ?"; pagedValues.add(request.size()); pagedValues.add(offset);
            }
            case SQLSERVER -> {
                paged = base + (order.isEmpty() ? " ORDER BY (SELECT NULL)" : "") + " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
                pagedValues.add(offset); pagedValues.add(request.size());
            }
            case ORACLE -> {
                int suffix = 0; String alias;
                do { alias = "__svc_page_" + suffix++; } while (containsIgnoreCase(output, alias));
                String quotedAlias = quote(Engine.ORACLE, alias);
                paged = "SELECT * FROM (SELECT service_inner_.*, ROWNUM " + quotedAlias + " FROM (" + base +
                    ") service_inner_ WHERE ROWNUM <= ?) WHERE " + quotedAlias + " > ?";
                pagedValues.add(Math.addExact(offset, request.size())); pagedValues.add(offset);
            }
            default -> throw invalid();
        }
        return new Query(count, List.copyOf(values), paged, List.copyOf(pagedValues), List.copyOf(output));
    }

    private static boolean containsIgnoreCase(List<String> fields, String value) {
        return fields.stream().anyMatch(value::equalsIgnoreCase);
    }
    private static String quote(Engine engine, String name) {
        if (name == null || name.isBlank() || name.length() > 255 || name.chars().anyMatch(c -> c < 32)) throw invalid();
        if (engine == Engine.MYSQL) return "`" + name.replace("`", "``") + "`";
        if (engine == Engine.SQLSERVER) return "[" + name.replace("]", "]]") + "]";
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid object query"); }
}
```

再运行 `cd backend; mvn -q '-Dtest=ServiceQueryCompilerTest' test`，预期通过。执行器必须只读取 `Query.columns().size()` 个字段，Oracle 分页额外添加的行号不可返回；两个 statement 分别绑定 `countValues` 与 `pageValues`、设置超时、及时关闭并限制执行并发。后续追加 SQL Server `[`、所有数据库 `%` / `_` / `!`、Oracle 辅助别名冲突和可选条件缺省的测试。

如果未配置排序，SQL Server 使用 `ORDER BY (SELECT NULL)` 以满足语法；此时分页顺序不保证稳定。界面应提示配置包含唯一键的排序；分页过程中源表变化也可能影响记录顺序。对于真实数据库上不能排序或不能比较的字段，发布校验必须拒绝相应配置。

### 任务 0.7：前端条件编辑和调用请求构造

**创建：** `frontend/src/service-form.js`；**创建测试：** `frontend/tests/service-form.test.js`。此模块只管理编辑器临时状态和构造同源请求，不访问存储或发送网络请求；真实密钥由调用弹窗保管在局部变量中，关闭时清空。

- [ ] 先保存下列完整测试：

```javascript
import test from 'node:test'
import assert from 'node:assert/strict'
import { newDraft, addCondition, changeCondition, removeCondition, buildExternalRequest } from '../src/service-form.js'

test('editing query conditions preserves other draft fields', () => {
  let draft = newDraft()
  draft.name = '客户查询'
  draft = addCondition(draft)
  draft = changeCondition(draft, 0, { field: 'customer_id', operator: 'EQ', parameter: 'customerId' })
  draft = addCondition(draft)
  assert.equal(draft.conditions.length, 2)
  assert.equal(draft.conditions[0].parameter, 'customerId')
  assert.equal(removeCondition(draft, 0).conditions.length, 1)
  assert.equal(draft.name, '客户查询')
  assert.throws(() => changeCondition(draft, 4, { field: 'x' }))
})

test('GET and POST carry equivalent values in query and JSON', () => {
  const params = { customerId: '001', page: 2, size: 20 }
  const get = buildExternalRequest('GET', 'customer/orders', params, 'secret')
  assert.equal(get.url, '/api/data-service/customer/orders?customerId=001&page=2&size=20')
  assert.equal(get.headers.Authorization, 'Bearer secret')
  assert.equal(get.credentials, 'omit')
  assert.equal(get.body, undefined)
  const post = buildExternalRequest('POST', 'customer/orders', params, 'secret')
  assert.equal(post.url, '/api/data-service/customer/orders')
  assert.deepEqual(JSON.parse(post.body), params)
  assert.equal(post.headers['Content-Type'], 'application/json')
})

test('rejects external path injection and non-scalar values', () => {
  for (const path of ['../admin', '/customer', 'a//b', 'https://evil.test']) {
    assert.throws(() => buildExternalRequest('GET', path, {}, 'secret'))
  }
  assert.throws(() => buildExternalRequest('DELETE', 'customer', {}, 'secret'))
  assert.throws(() => buildExternalRequest('POST', 'customer', { x: ['a', 'b'] }, 'secret'))
  assert.throws(() => buildExternalRequest('GET', 'customer', {}, ''))
})
```

- [ ] 在仓库根运行 `node --test frontend/tests/service-form.test.js`；预期因模块不存在失败。
- [ ] 保存完整实现到 `frontend/src/service-form.js`：

```javascript
const pathPattern = /^[a-z0-9]+(?:-[a-z0-9]+)*(?:\/[a-z0-9]+(?:-[a-z0-9]+)*)*$/
const parameterPattern = /^[A-Za-z][A-Za-z0-9_]{0,63}$/

export function newDraft() {
  return { name: '', description: '', method: 'GET', path: '', mode: 'OBJECT', sourceId: null,
    objectIds: [], outputFields: [], parameters: [], conditions: [], sort: [], sql: '', maxPageSize: 100 }
}

export function addCondition(draft) {
  return { ...draft, conditions: [...draft.conditions, { field: '', operator: 'EQ', parameter: '' }] }
}

export function changeCondition(draft, index, patch) {
  if (!Number.isInteger(index) || index < 0 || index >= draft.conditions.length) throw new RangeError('查询条件不存在')
  const conditions = draft.conditions.map((condition, i) => i === index ? { ...condition, ...patch } : condition)
  return { ...draft, conditions }
}

export function removeCondition(draft, index) {
  if (!Number.isInteger(index) || index < 0 || index >= draft.conditions.length) throw new RangeError('查询条件不存在')
  return { ...draft, conditions: draft.conditions.filter((_, i) => i !== index) }
}

export function buildExternalRequest(method, path, params, token) {
  if (!['GET', 'POST'].includes(method) || typeof path !== 'string' || path.length > 180 || !pathPattern.test(path))
    throw new TypeError('服务路径或请求方式无效')
  if (typeof token !== 'string' || !token || !params || typeof params !== 'object' || Array.isArray(params))
    throw new TypeError('调用凭据或参数无效')
  const clean = {}
  for (const [key, value] of Object.entries(params)) {
    if (!parameterPattern.test(key)) throw new TypeError('参数名称无效')
    if (value === null || value === undefined) continue
    if (!['string', 'number', 'boolean'].includes(typeof value) || (typeof value === 'number' && !Number.isFinite(value)))
      throw new TypeError('参数值无效')
    clean[key] = value
  }
  const headers = { Accept: 'application/json', Authorization: `Bearer ${token}` }
  const prefix = `/api/data-service/${path}`
  if (method === 'GET') {
    const query = new URLSearchParams()
    for (const [key, value] of Object.entries(clean)) query.set(key, String(value))
    return { method, url: query.size ? `${prefix}?${query}` : prefix, headers, credentials: 'omit' }
  }
  headers['Content-Type'] = 'application/json'
  return { method, url: prefix, headers, body: JSON.stringify(clean), credentials: 'omit' }
}
```

- [ ] 重跑 `node --test frontend/tests/service-form.test.js`；预期全部通过。已声明的 `customerId` 类型、字段和运算符仍需服务端验证；浏览器输入验证不是安全边界。
- [ ] 外部验证使用 `fetch(request.url, request)`，且不得使用 `frontend/src/auth.js` 的 `authorizedRequest`：后者会附加平台会话和 CSRF，并把外部密钥 401 误判为平台登录过期。`credentials: 'omit'` 防止携带平台 Cookie；对 401 在调试面板展示密钥错误，不触发平台退出。网络调用失败时只显示脱敏错误。
- [ ] `ServiceWizard.vue` 接入纯函数时，响应结构类型要与后端 `ServiceInput.Parameter` 和 `ServiceDefinition` 对齐：`objectIds` 是前端表单选择，保存草稿的后端在验证对象存在及同源后生成 `ObjectRef`，前端不能伪造元数据快照。SQL 模式切换不清空用户尚未保存的对象模式状态，反之亦然；提交时仅提交当前模式有效字段。
- [ ] 提交：

```powershell
git add frontend/src/service-form.js frontend/tests/service-form.test.js
git commit -m 'feat(service): 添加查询配置与调用请求构造'
```

## 计划的安全前提与验证

JDBC 的 `Connection.setReadOnly(true)` 仅是驱动提示，不能证明账号无写权限。实现必须引入与普通数据源凭据明确区分的、由管理员配置的服务专用只读凭据；如果缺少凭据或无法验证部署所需限制，发布和执行均失败关闭。平台无法仅凭 JDBC 跨四种数据库证明一个账号的所有有效授权：上线验收必须针对各数据库真实账户测试拒绝 INSERT、UPDATE、DELETE、DDL、过程及提权，并将其作为部署前提，而不是声称平台能自动完全验证。

SQL 解析器的 `SELECT` AST 或表名列表本身不能证明 SQL 无副作用；对允许的 AST 节点、函数、表表达式、CTE、子查询和名称解析建立正向白名单，并对数据库特定函数、视图和权限开展真实环境核验。参考 [JSqlParser 用法](https://jsqlparser.github.io/JSqlParser/usage.html) 和 [Java 17 Connection 文档](https://docs.oracle.com/en/java/javase/17/docs/api/java.sql/java/sql/Connection.html)。不支持证明的方言或语法必须返回可理解的拒绝结果。

## 执行前基线

- [ ] 在 `D:/ai-agent/data-process` 检查工作区，保护已有未跟踪的 `backend/drivers/builtin/builtin-sqlserver.jar`；不把该运行时文件纳入提交。

  ```powershell
  git status --short --branch
  git log -3 --oneline
  ```

- [ ] 记录已有数据服务相关外键，并核对测试环境和生产目标：

  ```powershell
  rg --no-ignore -n 'data_services|service_callers|service_grants|service_invocations|service-call' backend/src/main backend/src/test frontend/src
  ```

  预期：能识别旧四表、旧 GET 外部安全链、管理端和 `ServiceCatalogStoreTest`；不能删掉报表、数据集查询等共享依赖。

- [ ] 记录数据库验证环境，不要把生产数据库连接配置写入计划或测试输出。四类真实业务库的任何一类不可用时，该类型端到端验收标记为“未验证”。

## 细化任务和检查点

### 迁移设计：可直接复制的 H2 表结构

任务 A 的 `backend/src/main/resources/db/migration/V43__object_data_services.sql` 先按依赖顺序删除旧服务，再执行以下完整业务表 DDL。MySQL 对应文件只将每个 `BIGINT GENERATED BY DEFAULT AS IDENTITY` 换为 `BIGINT AUTO_INCREMENT`，并将 `TEXT` 替换为 `LONGTEXT`；约束名称必须保持一致。由 Flyway 分别按配置加载 `db/migration` 和 `db/mysql`。不要将该脚本用于清理其他数据集表。

```sql
DROP TABLE service_invocations;
DROP TABLE service_grants;
DROP TABLE service_callers;
DROP TABLE data_services;

CREATE TABLE service_source_credentials (
    source_id BIGINT PRIMARY KEY REFERENCES data_sources(id),
    username VARCHAR(128) NOT NULL, password_cipher TEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1, attested_revision BIGINT, attested_definition_hash CHAR(64),
    attested_by BIGINT REFERENCES users(id), attested_at TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE object_services (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    name VARCHAR(160) NOT NULL, description VARCHAR(1000) NOT NULL DEFAULT '',
    owner_id BIGINT NOT NULL REFERENCES users(id), draft_json TEXT NOT NULL,
    draft_revision BIGINT NOT NULL DEFAULT 1, published_version BIGINT,
    state VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT object_service_state CHECK (state IN ('DRAFT','PUBLISHED','OFFLINE'))
);
CREATE TABLE object_service_versions (
    service_id BIGINT NOT NULL REFERENCES object_services(id), version BIGINT NOT NULL,
    method VARCHAR(4) NOT NULL, path VARCHAR(180) NOT NULL, definition_json TEXT NOT NULL,
    credential_revision BIGINT NOT NULL, created_by BIGINT NOT NULL REFERENCES users(id),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(service_id,version), CONSTRAINT object_service_method CHECK (method IN ('GET','POST'))
);
CREATE TABLE object_service_routes (
    method VARCHAR(4) NOT NULL, path VARCHAR(180) NOT NULL,
    service_id BIGINT NOT NULL UNIQUE, version BIGINT NOT NULL,
    PRIMARY KEY(path),
    FOREIGN KEY(service_id,version) REFERENCES object_service_versions(service_id,version)
);
CREATE TABLE object_service_refs (
    service_id BIGINT NOT NULL, version BIGINT NOT NULL,
    object_id BIGINT NOT NULL REFERENCES data_objects(id),
    source_id BIGINT NOT NULL REFERENCES data_sources(id),
    identity_hash CHAR(64) NOT NULL, object_version BIGINT NOT NULL, metadata_hash CHAR(64) NOT NULL,
    PRIMARY KEY(service_id,version,object_id),
    FOREIGN KEY(service_id,version) REFERENCES object_service_versions(service_id,version)
);
CREATE TABLE object_service_draft_refs (
    service_id BIGINT NOT NULL REFERENCES object_services(id),
    object_id BIGINT NOT NULL REFERENCES data_objects(id),
    source_id BIGINT NOT NULL REFERENCES data_sources(id),
    identity_hash CHAR(64) NOT NULL, object_version BIGINT NOT NULL, metadata_hash CHAR(64) NOT NULL,
    PRIMARY KEY(service_id,object_id)
);
CREATE TABLE service_spaces (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    name VARCHAR(160) NOT NULL UNIQUE, contact_name VARCHAR(128) NOT NULL DEFAULT '',
    contact_info VARCHAR(255) NOT NULL DEFAULT '', enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE service_space_keys (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    space_id BIGINT NOT NULL REFERENCES service_spaces(id), name VARCHAR(160) NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE, enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, disabled_at TIMESTAMP
);
CREATE TABLE service_space_grants (
    space_id BIGINT NOT NULL REFERENCES service_spaces(id),
    service_id BIGINT NOT NULL REFERENCES object_services(id), limit_per_minute INTEGER NOT NULL,
    PRIMARY KEY(space_id,service_id),
    CONSTRAINT service_grant_limit CHECK (limit_per_minute BETWEEN 1 AND 10000)
);
CREATE TABLE service_space_quota_windows (
    space_id BIGINT NOT NULL, service_id BIGINT NOT NULL, minute_epoch BIGINT NOT NULL,
    used INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(space_id,service_id,minute_epoch),
    CONSTRAINT service_quota_used CHECK (used >= 0)
);
CREATE TABLE object_service_invocations (
    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    service_id BIGINT NOT NULL, version BIGINT NOT NULL,
    space_id BIGINT NOT NULL REFERENCES service_spaces(id),
    key_id BIGINT NOT NULL REFERENCES service_space_keys(id), request_id VARCHAR(36) NOT NULL UNIQUE,
    started_at TIMESTAMP NOT NULL, duration_ms BIGINT, outcome VARCHAR(16) NOT NULL,
    FOREIGN KEY(service_id,version) REFERENCES object_service_versions(service_id,version),
    CONSTRAINT service_invocation_outcome CHECK (outcome IN ('PENDING','SUCCESS','FAILED'))
);
```

配额窗口刻意不引用 `service_space_grants`：授权撤销需立即删除授权行，历史配额记录不可阻止撤销。配额窗口仍只允许通过授权服务写入，并需设置可配置的过期清理作业（默认保留 24 小时），其清理事务不得删除当前分钟的窗口。历史调用保留对空间、密钥及版本的外键；首版空间、密钥和已使用服务仅停用或下线，不支持物理删除。

**MySQL DDL 迁移的可恢复性：** MySQL 的 `DROP TABLE` 和 `CREATE TABLE` 不能假定整体事务回滚。V43 必须在维护窗口执行，迁移前将元库备份并核实备份可恢复，停写服务后再迁移；迁移失败不得直接重复执行损坏的 Flyway 记录或对生产数据库执行 `repair`，应按已验证的备份恢复流程处理。此要求只针对实施运行，不要求在开发计划阶段访问或修改当前真实数据库。

菜单不能假定 `id=6` 存在：`V24__keep_system_management_menus.sql` 已删除该菜单，且 `menus.id` 不是自增列。停写维护窗口中，迁移按 `component='services' AND parent_id IS NULL` 查找现有目录；缺失时使用当前 `MAX(id)+1` 显式插入一级目录，存在旧一级菜单时升级为 `menu_type='D'`；再按 `component='services/manage'` 和 `services/spaces` 各依次分配当前 `MAX(id)+1` 并插入子菜单。迁移期间必须确保没有其他实例启动或写入菜单；这也是前述单实例停写前提的一部分。通过 component 查询新插入的 ID 用于子菜单、`role_menus` 授权；发现同一 component 多条或用户自定义记录与预期冲突时停止迁移并人工核对，不覆盖其配置。设置对应权限后仅授予管理员角色已存在的权限，不能恢复旧调用方权限或赋予所有用户新权限。分别更新 `PermissionCatalog.moduleForComponent`、`modulesForComponent`、`App.vue` 的导航路由，防止菜单记录存在但页面不可见。

### 迁移回归：完整测试代码

任务 A 先将以下代码保存到 `backend/src/test/java/com/example/governance/serviceapi/ServiceMigrationTest.java`。测试使用独立 H2 数据库，不连接真实元库。

```java
package com.example.governance.serviceapi;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class ServiceMigrationTest {
    private DriverManagerDataSource database() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    @Test void upgradesOldServiceAndKeepsDatasetAndObject() {
        var db = database();
        Flyway.configure().dataSource(db).target("41").load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1701,'migration-dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1701,'migration-user','hash',1701,TRUE,'v')");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (1701,'migration-source','MYSQL','MYSQL:8.x','localhost',3306,'db','u','cipher')");
        jdbc.update("INSERT INTO datasets(id,source_id,name,table_name) VALUES (1701,1701,'migration-dataset','customer')");
        jdbc.update("INSERT INTO object_directories(id,name) VALUES (1701,'migration-directory')");
        jdbc.update("INSERT INTO data_objects(id,directory_id,source_id,catalog_name,schema_name,table_name,object_type,identity_hash,display_name) VALUES (1701,1701,1701,'db','','customer','TABLE',?,'migration-object')", "a".repeat(64));
        jdbc.update("INSERT INTO data_services(id,creator_id,dataset_id,name,fields_json,row_limit,state,created_at) VALUES (1701,1701,1701,'legacy','[]',10,'PUBLISHED',CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO service_callers(id,name,user_id,token_hash,enabled,limit_per_minute,window_epoch,window_count,user_security_version) VALUES (1701,'legacy-caller',1701,?,TRUE,60,0,0,'v')", "b".repeat(64));
        jdbc.update("INSERT INTO service_grants(service_id,caller_id) VALUES (1701,1701)");
        jdbc.update("INSERT INTO service_invocations(id,service_id,caller_id,started_at,outcome) VALUES (1701,1701,1701,CURRENT_TIMESTAMP,'SUCCESS')");

        Flyway.configure().dataSource(db).load().migrate();

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM datasets WHERE id=1701", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM data_objects WHERE id=1701", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM object_services", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM service_space_keys", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM data_services", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM service_callers", Integer.class));
    }

    @Test void migratesEmptyInstallation() {
        var db = database();
        Flyway.configure().dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM object_services", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM service_spaces", Integer.class));
    }
}
```

运行 `cd backend; mvn -q '-Dtest=ServiceMigrationTest' test`，在添加 V43 前预期测试失败。写入上方表结构、菜单和权限迁移后重新运行，预期两个测试通过。当前 `db/migration` 的最后版本是 V41，而 `db/mysql` 的最后版本是 V42；因此 H2 从 V41 升级到 V43，MySQL 从 V42 升级到 V43，不能把两者混为一谈。再运行 MySQL 条件集成测试验证真实外键与 DDL 行为，H2 通过不能代替该验证。

### 任务 A：旧数据清理与新表迁移

**文件：**创建 `backend/src/main/resources/db/mysql/V43__object_data_services.sql`、`backend/src/main/resources/db/migration/V43__object_data_services.sql`、`backend/src/test/java/com/example/governance/serviceapi/ServiceMigrationTest.java`；修改 `frontend/src/App.vue`、`backend/src/main/java/com/example/governance/security/PermissionCatalog.java`。

- [ ] 编写迁移回归：H2 先迁移到 V41、MySQL 先迁移到 V42，插入一条旧服务、一个旧调用方、授权和调用记录，同时插入无关数据集及数据对象；执行 V43，断言旧记录及密钥不可用，新表可访问且无关记录仍存在。另建空库验证 V1→V43。
- [ ] 运行 `cd backend; mvn -q '-Dtest=ServiceMigrationTest' test`，应因 V43 或测试契约缺失失败。
- [ ] 实施迁移时，按 `service_invocations → service_grants → service_callers → data_services` 的外键依赖顺序删除旧表；用新表名 `object_services`、`object_service_versions`、`object_service_refs`、`service_spaces`、`service_space_keys`、`service_space_grants`、`service_space_quota_windows`、`object_service_invocations`，防止旧模型与新语义混用。MySQL 和 H2 脚本分别适配自增键与 JSON 字符串类型，不能直接复制已运行的旧迁移。
- [ ] 执行该测试并要求通过；对 MySQL 使用 `backend/src/test/java/com/example/governance/mysql/` 现有的条件集成测试风格，再验证 V42→V43 与空库迁移。

### 任务 B：草稿、发布快照与对象引用

**文件：**创建 `ServiceDefinitionStore.java`、`ServiceDefinitionStoreTest.java`；修改 `ServiceManagementController.java`、`PermissionCatalog.java`。

- [ ] 先构造测试：创建草稿 A，发布为版本 1；将草稿改为 B，调用发布版本仍得到 A；发布版本 2 后得到 B；使用旧 revision 更新返回冲突；相同方法和规范化路径的第二个发布返回冲突。覆盖下线后发布版本不可被外部调用及并发发布。
- [ ] 运行 `cd backend; mvn -q '-Dtest=ServiceDefinitionStoreTest' test`，确认测试先失败。
- [ ] 草稿中的参数、返回字段、源对象身份和对象结构版本必须写入版本快照，引用记录保存 `source_id`、`object_id` 和注册时的 `identity_hash`、`version`；事务内以 revision 做条件更新并原子切换发布版本。对象不存在或版本不一致拒绝发布与执行。
- [ ] 运行 `cd backend; mvn -q '-Dtest=ServiceDefinitionStoreTest' test`，确认通过。使用管理端点分别覆盖创建、草稿保存、读取、调试、发布和下线的权限拒绝。

### 任务 C：空间密钥与授权

**文件：**创建 `SpaceStore.java`、`SpaceManagementController.java`、`SpaceStoreTest.java`、`SpaceManagementApiTest.java`；修改 `AuditCatalog.java` 与 `PermissionCatalog.java`。

- [ ] 首先编写跨空间回归：空间 A 的密钥不能访问只授权给 B 的服务；A 的有效密钥访问已授权服务成功；先新建第二把密钥，再停用第一把，断言第一把失败而第二把仍成功；撤销授权和停用空间后请求立即失败。
- [ ] 运行 `cd backend; mvn -q '-Dtest=SpaceStoreTest,SpaceManagementApiTest' test`，确认测试先失败。
- [ ] 使用 `SecureRandom` 生成不少于 32 字节的随机密钥，数据库只保存摘要；创建响应使用 `Cache-Control: no-store`。密钥查询不返回明文或摘要。并发限流测试使用两个线程、同一空间与服务、每分钟上限为 1，断言恰好一次成功。
- [ ] 运行同一组测试至通过，并检查操作审计中只有空间、服务、密钥标识和结果，不含 bearer 明文或用户请求值。

### 任务 D：单对象查询与 HTTP 契约

**文件：**创建 `ServiceQueryCompiler.java`、`ServiceQueryExecutor.java`、`ObjectServiceQueryTest.java`、`ExternalObjectServiceApiTest.java`；修改 `ExternalServiceController.java` 和 `SecurityConfiguration.java`。

- [ ] 针对客户表设计行为测试：只选 `customer_id` 和 `customer_name`；调用方提供 `customerId=1001` 得到匹配行，不得看到 `phone`；将 `customerId` 设为注入文本时只能作为参数值；缺失必填、重复参数、字段名注入、未知参数返回 400。
- [ ] 在 Spring Security 单独的无状态过滤链中精确匹配 `/api/data-service/**` 的 GET 和 POST，禁止其他方法；链路允许请求到达网关不等于匿名授权成功，网关必须首先校验 bearer。
- [ ] 对输入 SQL 之外的对象查询构造器，字段名和运算符必须由已发布配置与元数据共同决定；值只经 `PreparedStatement` 绑定。统一页码、大小和最大行数，并与 `QueryLimits` 共用并发及超时。
- [ ] 执行 `cd backend; mvn -q '-Dtest=ObjectServiceQueryTest,ExternalObjectServiceApiTest' test`；再运行 SQL Server、Oracle、MySQL、PostgreSQL 实库场景中的分页及字段引用检查。

### 任务 E：SQL 校验与绑定

**文件：**创建 `SqlReadOnlyValidator.java`、`SqlReadOnlyValidatorTest.java`，修改 `backend/pom.xml`、`ServiceQueryExecutor.java`。

- [ ] 用已选定的 JSqlParser 4.9 建立四类数据库的语法样例与恶意样例：同源两表 JOIN、带引号标识符、CTE 和子查询；`DELETE`、多语句、数据修改 CTE、存储过程、动态 SQL、系统表、未登记对象、不同 schema 同名表、外部表函数及具有副作用的函数均须拒绝。首版也拒绝 CTE 和子查询。
- [ ] 解析器能力研究必须以固定版本和 Java 17 兼容性为准，记录 AST 节点、方言差异、失败关闭规则及依赖许可证。不要将 `TablesNamesFinder` 或 `startsWith("SELECT")` 当成完整的只读校验。
- [ ] 编写 `SqlReadOnlyValidatorTest` 覆盖上述正反例；加入数据库账户实际权限测试：只读身份不得执行数据修改、DDL、存储过程及权限提升。若解析能力不足，SQL 模式对该方言保持拒绝，并明确报告，不得让校验降级通过。
- [ ] 执行 `cd backend; mvn -q '-Dtest=SqlReadOnlyValidatorTest' test`，并对每个支持的真实数据库运行集成测试。

### 任务 F：界面与调试

**文件：**创建 `frontend/src/components/service/ServiceWizard.vue`、`SpaceManagement.vue`、`frontend/src/service-form.js`、`frontend/tests/service-form.test.js`；修改 `frontend/src/Services.vue`、`frontend/src/App.vue`。

- [ ] 测试条件增删改、必填参数、上下步状态保留、对象与 SQL 模式切换、GET/POST 切换、请求载荷差异及密钥只显示一次。纯函数测试使用 `node --test frontend/tests/service-form.test.js`；页面联调用浏览器检查真实按钮和窄屏。
- [ ] 创建向导使用已确认的基本信息、查询配置、在线调试、发布确认四步；返回字段和查询条件可编辑；SQL 对象选择仅列同一数据源且有权访问的对象；外部调用验证只针对发布版本。
- [ ] 服务管理和服务空间使用项目规范的左右工具栏及分页布局，新增按钮文案为“新增”；读取无权限、空记录、请求失败及密钥创建后离开页面均有明确反馈。
- [ ] 执行 `cd frontend; node --test tests/service-form.test.js; npm run build`；浏览器在桌面及窄屏检查列表、向导和密钥授权。

### 任务 G：删除旧实现与最终验证

**文件：**删除仅旧服务使用的 `ServiceCatalogStore.java` 与旧测试；修改 `README.md`、`docs/verification/database-matrix.md`。

- [ ] 查找 `datasetId`、`DatasetPolicyStore`、`DatasetQueryEngine` 在 `serviceapi` 中的旧引用及 `/api/service-call/` 的运行入口，断言服务模块不再依赖数据集；不删除其他模块依赖的数据集查询能力。
- [ ] 运行 `cd backend; mvn test`，记录现有测试失败与环境权限限制；运行 `cd frontend; node --test tests/*.test.js; npm run build`。验证构建和测试结果后再作完成声明。
- [ ] 检查所有真实数据库测试结果、服务空间授权、GET/POST、旧记录清理与升级说明；运行 `git diff --check` 和 `git status --short`，确认只包含本任务文件。按完成的边界逐步提交，禁止把运行时驱动文件加入提交。

设计依据：[数据服务与企业服务空间设计](../specs/2026-12-01-data-service-design.md)。实施顺序先建立可验证的安全边界，再接入业务和界面；迁移会按已确认的范围清理旧服务数据。

### 任务 H：固定物理列摘要的兼容契约（在任务 B 接入发布前完成）

**文件**

- 创建 `backend/src/main/java/com/example/governance/serviceapi/ServiceColumnFingerprint.java`，计算查询依赖的物理列摘要。
- 创建 `backend/src/test/java/com/example/governance/serviceapi/ServiceColumnFingerprintTest.java`，锁定顺序、类型变化及不确定元数据的行为。
- 接入点为发布、草稿调试和外部执行的对象核对步骤。读取类型以 JDBC 返回的 `ObjectMetadata.Column` 为准。`ObjectStore.Field` 没有 JDBC 类型码，不能据此重建物理摘要。服务读连接应复用现有精确 catalog/schema/table 匹配和 JDBC pattern 转义逻辑。把接受已打开 Connection 的元数据读取方法抽出供两条入口调用；服务入口不得在内部调用会重新打开普通数据源连接的 `ObjectMetadata.tables` 或 `columns(identity)`。描述性字段不参与摘要；对象身份和注册版本另外逐项比对。

- [ ] 编写回归测试。

```java
package com.example.governance.serviceapi;

import com.example.governance.dataobject.ObjectMetadata.Column;
import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceColumnFingerprintTest {
    private Column col(int ordinal, String name, int jdbc, String nullable, String remarks) {
        return new Column(ordinal, name, "VARCHAR", jdbc, 32, null, nullable, "NO",
                "NO", "NO", null, remarks);
    }

    @Test void orderAndRemarksDoNotChangeTheFingerprint() {
        var id = col(1, "编号", Types.VARCHAR, "NO", null);
        var label = col(2, "名称", Types.VARCHAR, "YES", "旧注释");
        String original = ServiceColumnFingerprint.of(List.of(id, label));
        assertTrue(original.matches("[0-9a-f]{64}"));
        assertEquals(original, ServiceColumnFingerprint.of(List.of(
                col(2, "名称", Types.VARCHAR, "YES", "新注释"), id)));
        assertNotEquals(original, ServiceColumnFingerprint.of(List.of(id,
                col(2, "名称", Types.NVARCHAR, "YES", "旧注释"))));
    }

    @Test void ambiguousShapeCannotBePublished() {
        var id = col(1, "id", Types.INTEGER, "NO", null);
        assertThrows(IllegalArgumentException.class, () -> ServiceColumnFingerprint.of(List.of()));
        assertThrows(IllegalArgumentException.class, () -> ServiceColumnFingerprint.of(List.of(id, id)));
        assertThrows(IllegalArgumentException.class, () -> ServiceColumnFingerprint.of(List.of(
                col(1, "id", Types.INTEGER, "UNKNOWN", null))));
    }
}
```

- [ ] 在 backend 下运行 `mvn "-Dtest=ServiceColumnFingerprintTest" test`。首次应在编译测试时报告找不到 ServiceColumnFingerprint。
- [ ] 实现下列编码。格式内写入版本号、列数、长度明确的字符串及可空数值标记，驱动枚举顺序不影响结果。

```java
package com.example.governance.serviceapi;

import com.example.governance.dataobject.ObjectMetadata.Column;
import java.io.*;
import java.security.*;
import java.util.*;

public final class ServiceColumnFingerprint {
    private ServiceColumnFingerprint() {}

    public static String of(List<Column> columns) {
        if (columns == null || columns.isEmpty() || columns.size() > 1000)
            throw new IllegalArgumentException("物理列数量无效");
        var names = new HashSet<String>();
        var positions = new HashSet<Integer>();
        for (Column c : columns) {
            if (c == null || c.ordinal() < 1 || c.name() == null || c.name().isBlank()
                    || c.type() == null || c.type().isBlank() || !names.add(c.name())
                    || !positions.add(c.ordinal()) || !known(c.nullable()) || !known(c.primaryKey()))
                throw new IllegalArgumentException("物理列身份或属性无法确认");
        }
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(1);
            out.writeInt(columns.size());
            for (Column c : columns.stream().sorted(Comparator.comparingInt(Column::ordinal)).toList()) {
                out.writeInt(c.ordinal());
                out.writeUTF(c.name());
                out.writeUTF(c.type());
                out.writeInt(c.jdbcType());
                number(out, c.length());
                number(out, c.scale());
                out.writeBoolean("YES".equals(c.nullable()));
                out.writeBoolean("YES".equals(c.primaryKey()));
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法生成物理列摘要", e);
        }
    }

    private static boolean known(String flag) {
        return "YES".equals(flag) || "NO".equals(flag);
    }

    private static void number(DataOutputStream out, Integer value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) out.writeInt(value);
    }
}
```

- [ ] 再运行 `mvn "-Dtest=ServiceColumnFingerprintTest" test`，预期两项通过。对真实数据库增加一次发布后修改物理字段类型的调用检查，确认拒绝查询；仅改备注且注册版本未变化时摘要保持有效。
- [ ] 提交 `git add backend/src/main/java/com/example/governance/serviceapi/ServiceColumnFingerprint.java backend/src/test/java/com/example/governance/serviceapi/ServiceColumnFingerprintTest.java`，然后运行 `git commit -m "feat: 固定数据服务物理列摘要格式"`。

## 交付顺序与验收证据

| 交付检查点 | 实施依赖 | 验收时实际操作与预期 |
| --- | --- | --- |
| 升级安装 | A、G 中旧服务清理；同一发布包交付新入口 | 分别从空库和含旧调用记录的数据库升级，核对旧表、菜单、权限、无关对象及报表样本；升级前备份并验证可恢复。 |
| 企业首次调用 | B、H、C、D、F | 配置专用读账号，发布客户对象 GET 服务，创建企业空间及密钥。授权前调用被拒，授权后按客户编号仅返回勾选列。另一空间的有效密钥仍被拒。 |
| 调试与再发布 | B、D、E、F | 保存同源关联 SQL 的 POST 服务并调试。修改返回字段后同时调用草稿和已发布路径，分别得到新、旧结构。重新发布后线上返回新结构。 |
| 撤权与限流 | C、D | 对同一服务给两个企业不同限额。一个空间用尽额度后另一个仍可调用。创建第二把密钥、停用第一把，再撤销授权、停用空间，每次提交后以新请求重验。 |
| 界面验收 | F | 用键盘编辑两个查询条件，删除一个，前进、后退核对剩余项；切换 GET/POST 查看请求预览。桌面与窄屏均检查工具栏顺序、分页位置、错误提示与密钥弹窗关闭后的清理。 |
| 方言验证 | D、E、H | MySQL、PostgreSQL、Oracle、SQL Server 分别记录服务端版本、驱动版本、只读身份、带引号对象、关联查询、分页、结构变化与超时结果。每个组合独立判定。 |

发布验收时分别保存迁移测试报告、管理及外部 API 回归结果、页面操作记录和真实数据库矩阵。计划中的示例测试只验证各自契约。
