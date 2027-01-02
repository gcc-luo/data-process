---
order: 1
title: 平台简介
---

# 平台简介

**数据治理平台（Data Governance Platform）** 是一套面向企业内部的一站式数据治理与集成平台。无需拼凑多套工具，即可在同一平台内完成业务数据源纳管、可视化加工同步、只读数据 API 发布、BI 仪表板与数据大屏展示、基于大模型的自然语言智能问数，以及可代你查询与操作平台的全局 AI 助手。

## 功能模块总览

| 模块 | 主要能力 | 入口文档 |
| --- | --- | --- |
| 首页工作台 | 按角色权限动态装配的运营看板：资产存量、运行趋势、待关注事项一屏尽览 | [首页工作台](/manual/home/) |
| 数据资产 | 数据源与驱动管理、数据字典、数据对象登记与主数据维护 | [数据资产](/manual/assets/) |
| 数据血缘 | 由已发布任务自动解析的表级/字段级链路，支持无向跳数展开、影响分析与 CSV 导出 | [数据血缘](/manual/assets/lineage) |
| 数据分级与脱敏 | 字段敏感级别与脱敏策略配置，在数据服务、BI、智能问数三条链路统一生效 | [数据分级与脱敏](/manual/assets/classification) |
| 数据处理 | 可视化 DAG 任务编排、SQL 加工、字段映射、定时调度、重试补跑与增量轮询 | [数据处理](/manual/processing/) |
| 数据服务 | 发布单对象或只读 SQL API，支持草稿调试、服务空间、密钥轮换、限流与调用统计 | [数据服务](/manual/service/) |
| BI 分析 | 单源/联邦数据集、18 类图表、仪表板、多页面数据大屏、公开分享与 Excel 导出 | [BI 分析](/manual/bi/) |
| 智能问数 | 多轮流式自然语言问数、知识库检索、模型管理与问答日志沉淀 | [智能问数](/manual/askdata/) |
| AI 助手 | 全局对话式智能体：感知页面上下文，自动调用平台工具查询、诊断与操作；工具轨迹可见，高风险操作需人工确认 | [AI 助手](/manual/agent/) |
| 系统管理 | 部门、用户、角色、菜单、细粒度权限、在线会话与操作审计 | [系统管理](/manual/system/) |

## 按角色阅读指南

不同岗位的用户可以按以下路径直达与自己最相关的章节（实际可见菜单以角色授权为准）：

| 角色 | 典型职责 | 推荐阅读路径 |
| --- | --- | --- |
| 系统管理员 | 维护组织架构、账号、角色权限与查看审计记录 | [组织与用户](/manual/system/org) → [权限与审计](/manual/system/security) |
| 所有人（首个入口） | 登录后先看平台家底、运行态势与待办事项 | [首页工作台](/manual/home/) |
| 数据资产管理员 | 接入数据源、管理驱动、字典、表对象与主数据 | [数据源与驱动](/manual/assets/datasources) → [数据对象](/manual/assets/data-objects) → [主数据](/manual/assets/master-data) |
| 数据治理专员 | 梳理字段敏感级别与脱敏策略，核查数据流转链路与改动影响面 | [数据分级与脱敏](/manual/assets/classification) → [数据血缘](/manual/assets/lineage) |
| 数据开发工程师 | 编排加工任务、冻结发布版本、配置调度与排查执行 | [处理任务与画布](/manual/processing/tasks) → [定时调度与监控](/manual/processing/schedule) |
| 数据服务管理员 | 发布受控 API、管理调用空间、密钥与限流规则 | [服务管理](/manual/service/services) → [服务空间与网关](/manual/service/spaces) |
| BI 分析师 | 建模数据集、搭建交互仪表板与多页面数据大屏 | [BI 数据集](/manual/bi/datasets) → [仪表板](/manual/bi/dashboards) → [数据大屏](/manual/bi/screens) |
| 智能问数运营 | 配置外部模型、维护知识库并复盘问答日志 | [知识库、模型与日志](/manual/askdata/knowledge) → [智能问数对话](/manual/askdata/chat) |
| 平台使用者 | 用自然语言查数据、检查大屏，或让助手代操作平台并确认高风险动作 | [AI 助手](/manual/agent/) |
| 外部调用方 | 使用空间密钥调用已发布的只读数据服务接口 | [服务空间与网关](/manual/service/spaces#_5-外部网关调用示例) |

## 界面预览

![数据治理平台首页工作台](/images/00-home.png)

![AI 助手对话与工具轨迹](/images/manual/ai-assistant-chat.png)

## 下一步

- 刚部署好平台，想 5 分钟跑通第一条数据链路？前往[快速上手](/manual/guide/quickstart)。
- 想了解跨模块如何协同联动？查看[核心业务流程总览](/manual/guide/flows)。
- 遇到使用疑问？先翻一翻[常见问题（FAQ）](/manual/faq/)。

::: info 版本说明
当前版本为 **v0.1.0-SNAPSHOT 开发版**，目标数据库兼容性、性能与安全验收须在实际部署环境中完成验证，建议先在测试环境评估后再用于正式业务。
:::
