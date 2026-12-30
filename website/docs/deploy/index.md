---
order: 1
title: 部署概览
---

# 部署概览

数据治理平台为**单实例部署架构**：浏览器通过同一端口访问 Vue 3 前端静态资源和 Spring Boot 后端 API。启动时通过 Flyway 自动执行 MySQL 元数据库迁移脚本（`backend/src/main/resources/db/mysql/`）。

## 技术架构

![数据治理平台技术架构图](/images/arch/tech.png)

## 系统上下文

平台元数据统一保存在 MySQL 元数据库中，业务数据读写直接面向已登记的源库与目标库执行，数据源与模型凭据加密存储。

![数据治理平台系统上下文图](/images/arch/context.png)

## 三种部署方式

| 方式 | 适用场景 | 推荐度 | 文档 |
| --- | --- | --- | --- |
| Docker Compose | 快速体验、测试环境、标准容器化部署 | 推荐 | [Docker Compose 部署](/deploy/docker) |
| 源码运行 | 本地二次开发与联调 | 开发推荐 | [源码与单机部署](/deploy/source) |
| Java 单机部署 | 无容器环境的物理机/虚拟机部署 | 按需选用 | [源码与单机部署](/deploy/source#java-单机部署) |

## 核心技术栈

| 分类 | 技术 | 说明 |
| --- | --- | --- |
| 前端框架 | Vue 3.5 / Element Plus 2.14 | 统一管理后台界面 |
| 画布与图表 | Vue Flow 1.48 / ECharts 6 | DAG 任务编排、仪表板与大屏 |
| 代码编辑 | Monaco Editor 0.52 | SQL 编辑（懒加载） |
| 前端构建 | Vite 7 | 开发环境将 `/api` 代理至后端 8080 |
| 后端框架 | Spring Boot 3.5.8（Java 17） | 模块化单体后端 |
| 集成路由 | Apache Camel 4.18 | 数据库读写、字段映射、SQL 加工 |
| 安全认证 | Spring Security | 会话认证、权限控制、凭据加密 |
| 元数据库 | MySQL 8.0 + Flyway | 启动时自动升级表结构 |
