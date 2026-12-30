---
order: 4
title: 环境变量与已知限制
---

# 环境变量与已知限制

## 核心环境变量

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `GOVERNANCE_DB_URL` | 无（必填） | 元数据库 JDBC 连接地址 |
| `GOVERNANCE_DB_USER` | 无（必填） | 元数据库用户名 |
| `GOVERNANCE_DB_PASSWORD` | 无（必填） | 元数据库密码 |
| `GOVERNANCE_CREDENTIAL_KEY` | 无（必填） | 32 字节随机密钥的 Base64 编码，用于加密数据源/模型凭据，需跨重启保持一致 |
| `GOVERNANCE_DRIVER_DIR` | `./drivers` | JDBC 驱动目录，内置驱动启动时自动释放，上传驱动持久保存 |
| `GOVERNANCE_SESSION_TIMEOUT` | `30m` | 用户会话超时时间 |
| `GOVERNANCE_QUERY_MAX_CONCURRENCY` | `8` | 受控查询、BI 及数据服务共用的并发上限，超出时请求立即失败 |
| `GOVERNANCE_QUERY_TIMEOUT_SECONDS` | `30` | 查询超时（秒），实际取消效果依赖数据库和驱动 |
| `GOVERNANCE_QUERY_MAX_ROWS` | `1000` | 单次查询返回行数上限 |
| `GOVERNANCE_EXECUTION_MAX_CONCURRENT` | `8` | 批处理任务及工作流节点共用的执行并发上限（1–64），不含持续增量同步 |

## 已知限制与注意事项

- **未完成组件**：任务编排中 Kafka、Python Worker、存储过程、Flink、MinIO/S3、FTP、异常处理/DLQ、JOIN/WAIT_ALL 汇聚均标「即将支持」并禁用；节点间大数据对象存储交接、SSE 实时推送（任务执行）、数据预览持久化尚未实现。
- **重放风险**：数据库处理和工作流的重试与补跑可能重放数据，使用前请确认写入幂等性和业务日期条件。
- **增量同步边界**：轮询同步不能捕获物理删除和迟到数据，不等同于日志 CDC。
- **权限快照**：数据权限在查询开始时按一致性快照解析；授权撤销后新查询生效，已开始的查询可能继续完成。
- **数据服务 SQL 模式**：默认 fail-closed，须在完成真实数据库只读权限与方言核验并通过 `governance.data-service.verified-sql-dialects` 显式放行后方可启用。
- **部署安全**：生产或准生产环境应通过 HTTPS 保护用户会话、公开分享链接及数据服务 Bearer 密钥。
