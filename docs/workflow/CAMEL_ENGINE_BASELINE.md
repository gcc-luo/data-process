# Camel 执行引擎迁移基线

基线针对当前代码静态检查，最终支持范围须以实际任务及集成测试确认。

## 生产执行方式

生产路径只使用 Camel。校验、试运行和正式运行共用同一次引擎选择；Camel 不支持的定义会在校验、发布或启动时以 `EXECUTION_ENGINE_UNSUPPORTED` 明确拒绝，不再回退到兼容执行器。校验结果和运行日志会写出未支持的具体原因（节点禁用、节点重试、图结构不支持等）。界面已隐藏节点重试入口，SQL 脚本只保留 SELECT 模式；这些能力待 Camel 路径补齐后再开放。

无 `CamelContext` 的 `CamelTaskRunner` 构造仅保留给历史单元测试，不作为生产路径。

## 组件、配置及现有测试矩阵

“Camel 条件支持”表示整个定义须先通过 `CamelRouteExecutor.canExecute` 和图结构检查；生产路径不支持时直接拒绝。下列测试名代表已有覆盖，不代表本次已运行或对应真实生产数据库已验证。

| 组件或配置 | 注册状态与当前路径 | 对应现有测试及迁移关注 |
| --- | --- | --- |
| `source.mysql` / `source.postgresql` / `source.oracle` | 启用；满足约束时 `camel-sql` 的流式读取 | `CamelRouteExecutorTest.camelRouteExecutorSimpleSync`、`sourceBindsTypedNamedVariables`；验证各真实驱动游标 |
| `sink.mysql` / `sink.postgresql` / `sink.oracle` | 启用；Camel 路径使用 JDBC 批量写入或 UPSERT | `appendExecutesConfiguredBatchSizesAndFlushesRemainder`、`upsertInsertsAndUpdatesWithoutDuplicates`、`rollsBackAllTargetBatchesWhenLaterBatchFails` |
| `source.http` / `sink.http` | 启用；Camel 路由内使用受控 HTTP 客户端 | `CamelHttpTest`；保留 SSRF 与目标访问约束 |
| `transform.sql` | 启用；仅 SELECT 可作为链路起点，界面不再提供 DML | `CamelSqlTransformTest`；DML 待后续单独设计 |
| `transform.filter` / `transform.mask` / `transform.calc` / `transform.field-map` / `transform.clean` | 启用；满足约束时 Camel 自定义处理器 | `CamelRouteExecutorTest` 的 `filterUsesSharedExpressionSemantics`、`maskRejectsMissingFieldsLikeExistingEngine`、`calcUsesSharedExpressionSemantics`、`fieldMappingConvertsDefaultsAndSkipsInvalidRows`、`cleanTrimsDropsNullAndDeduplicates` |
| `control.branch` / `control.merge` | 启用；仅受限分支图由 Camel 支持 | `CamelRouteExecutorTest.branchPathsConvergeBeforeSingleTarget`、`branchPathFilterDoesNotLeakIntoOtherPaths`；其他结构须明确拒绝或补齐 |
| `source.sqlserver`、`source.kafka`、`source.ftp`、`source.minio`、`sink.kafka`、`sink.file`、`sink.minio` | 禁用 | 未实现及验证前保持禁用 |
| `transform.python`、`transform.procedure`、`transform.error-handler`、`job.flink` | 禁用 | 不因统一 Camel 而默认启用 |
| 节点禁用或节点重试 | Camel 不支持；校验/启动直接拒绝 | `ExecutionEngineSelectionTest`；界面已隐藏重试入口 |
| 相同数据源 ID 读写 | Camel 读取使用独立连接，写入走目标事务 | `CamelRouteExecutorTest.sameDatasourceReadsAndWritesWithSeparateConnections`；真实数据库驱动仍需验证连接池上限与锁行为 |
| 目标写入模式 | Camel 选择器仅接受 APPEND、UPSERT；受限分支汇聚后只接受 APPEND | `doesNotClaimUnsupportedWriteModes`、UPSERT 测试；事务与重放安全另行验证 |
| 增量水位、试运行、停止 | 受支持 Camel 图执行；水位在目标提交后另行持久化 | `incrementalWatermarkAdvancesOnlyAfterSuccessfulTargetCommit`、`watermarkStaysUnchangedOnDryRunAndTargetFailure`、取消相关测试；提交间崩溃仍待故障验证 |

## 图结构与执行入口矩阵

| 图或入口 | 当前实现 | 对应测试或尚待确认 |
| --- | --- | --- |
| 单来源 → 转换链 → 单目标，全部 DATA 边 | Camel 在其余配置均支持时执行 | `CamelRouteExecutorTest.followsEdgesRatherThanNodeArrayOrder`、`ExecutionEngineSelectionTest` |
| 单个分支及一个 UNION 汇聚 | 限单来源、单目标、各分支端口唯一且连接、输出结构签名一致；目标仅 APPEND，汇聚后清洗去重不支持 | `branchPathsConvergeBeforeSingleTarget`；不满足条件时拒绝 |
| 多来源、多目标、复杂分支或其他图 | Camel 当前不支持 | `ExecutionEngineSelectionTest`；校验/启动明确报错，待后续扩展 |
| 单任务手动、试运行、停止、重试 | `TaskController` / `TaskRunService` → `CamelTaskRunner` | `OrchTestRunApiTest`、`TaskStopApiTest`、`StandaloneTaskRetryTest` |
| 定时任务和工作流 | `TaskSchedulePoller`、`WorkflowSchedulePoller` / `WorkflowWorker` / `WorkflowRetryPoller` | `OrchScheduleTest`、`WorkflowRetryPollerTest`；统一安全重试判定 |
| 实时数据库增量轮询 | `RealtimeController` → `RealtimePoller` → `RealtimeJobStore` → `IncrementalSyncExecutor` | `RealtimeJobStoreTest`、`IncrementalSyncExecutorTest`；独立迁移，测试目标提交与游标之间的崩溃窗口 |

| 现有能力 | 当前执行路径 | 迁移要求 |
| --- | --- | --- |
| MySQL、PostgreSQL、Oracle 数据源 | 满足图及配置约束时 Camel SQL 流式读取 | 验证驱动游标、取消和资源释放 |
| 数据库目标 | Camel 路由中的 JDBC 批处理或 UPSERT | 验证事务、失败结果和安全重试 |
| 字段映射、过滤、脱敏、计算、清洗 | 受支持图中由 Camel 路由调用处理器 | 迁移至统一注册契约并验证语义 |
| 分支与汇聚 | 受限结构使用 Camel，其他结构拒绝 | 按图结构明确支持或拒绝，不静默回退 |
| HTTP 输入和输出 | Camel 路由内的受控 HTTP 客户端 | 保留目标访问控制与超时/取消语义 |
| SQL 加工 | SELECT 模式可走 Camel，DML 暂不支持 | 后续单独设计 DML 的位置、事务与重放语义 |
| 节点重试、禁用节点、部分写入模式 | Camel 能力检查拒绝并阻止运行 | 逐项实现并验证，未支持时明确拒绝 |
| Kafka、FTP、对象存储等 | 注册表中禁用 | 保持禁用直至实现和环境验证完成 |

现有 `ExecutionEngineSelectionTest` 覆盖严格模式下不支持定义返回 `UNSUPPORTED`；`OrchTestRunApiTest` 覆盖 DML 在试运行阶段被拒绝。

执行基线：在 `backend` 目录运行 `mvn -q '-Dtest=ExecutionEngineSelectionTest' test`，当前通过。该结果仅验证引擎选择，不证明插件热加载、实时处理或外部系统可靠性。

## 入口及可靠性核对

- 单任务：`TaskController` 和 `TaskRunService` 处理运行、停止、重试、试运行和重启恢复；`TaskSchedulePoller` 触发定时任务。
- 工作流：`WorkflowSchedulePoller`、`WorkflowWorker` 和 `WorkflowRetryPoller` 分别处理调度、执行和重试；须将现有 `safe` 配置与新的可验证重试安全判定衔接。
- 实时数据库轮询：`RealtimeController` → `RealtimePoller` → `RealtimeJobStore` → `IncrementalSyncExecutor`；目标提交和游标持久化的间隙需要单独故障验证，不可用消息队列测试代替。
- 相关现有测试包括 `ExecutionEngineSelectionTest`、`OrchTestRunApiTest`、`TaskStopApiTest`、`StandaloneTaskRetryTest`、`WorkflowRetryPollerTest`、`OrchScheduleTest`、`RealtimeJobStoreTest` 和 `IncrementalSyncExecutorTest`；它们不构成真实插件卸载或消息中间件恢复的证明。

新增原型测试覆盖代际专属的 Camel Component/Endpoint、显式移除、在途路由停止、宿主与插件同名私有类冲突，以及从两个外部 JAR 加载同名组件并独立执行；仍须覆盖并发切换、失败回退、线程和缓存清理及类加载器引用。不能将这些初步测试当作插件热卸载验收通过。

2026-11-30 隔离工作区验证：在沙箱内 Maven 测试编译无法发现已存在的项目类；相同命令在沙箱外运行通过。`mvn -o -q '-Dtest=GenerationSwitchPrototypeTest,DynamicRouteLifecycleTest,PluginClassLoaderIsolationTest,ExternalCamelComponentPrototypeTest' test` 共 22 项通过，覆盖动态路由、每代独立 ProducerTemplate 缓存、外部 JAR、候选初始化及处理失败、工作线程停止、清理失败可观察以及测试夹具内的并发代际切换。一次有界诊断观察到旧加载器回收，但不代表生产插件管理器或安全卸载能力已验证，仍需排查实际插件包组合和长时间重复更新等。
