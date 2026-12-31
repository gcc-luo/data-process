---
layout: home

hero:
  name: 数据治理平台
  text: 在线用户手册
  tagline: 真正 100% 开源、无功能限制的企业级数据治理与集成平台：统一管理数据资产、编排数据处理任务、发布数据 API，并通过 BI 仪表板、数据大屏、智能问数与 AI 助手使用和操作数据。全部源码开放，Apache-2.0 免费商用。
  image:
    src: /logo.svg
    alt: 数据治理平台 Logo
  actions:
    - theme: brand
      text: 开始阅读手册
      link: /manual/guide/
    - theme: alt
      text: 核心业务流程
      link: /manual/guide/flows
    - theme: alt
      text: 部署指南
      link: /deploy/

features:
  - title: 数据资产
    details: 统一纳管数据源与 JDBC 驱动、数据字典、数据对象和主数据，支持多数据库类型登记与元数据发现。
    link: /manual/assets/
  - title: 数据处理
    details: 基于 Apache Camel 的 DAG 任务编排画布，支持 SQL 加工、字段映射、定时调度、重试、补跑与增量轮询。
    link: /manual/processing/
  - title: 数据服务
    details: 发布单对象或只读 SQL API，提供企业服务空间、密钥轮换、每分钟限流、草稿调试与调用统计。
    link: /manual/service/
  - title: BI 分析
    details: 覆盖单源与联邦 BI 数据集、18 类图表、仪表板、多页面数据大屏、发布快照及公开分享。
    link: /manual/bi/
  - title: 智能问数
    details: 多轮流式自然语言问数，内置混合 RAG 知识库、模型管理、只读 SQL 校验及问答日志沉淀。
    link: /manual/askdata/
  - title: 系统管理
    details: 完善的组织部门、用户、角色、菜单、细粒度 RBAC 权限、在线会话与操作审计体系。
    link: /manual/system/
---

<div class="home-showcase">
  <h2>AI 助手 · 对话即操作</h2>
  <p>自动调用平台工具完成查询、诊断与执行，工具轨迹全程可见，高风险操作先确认再执行</p>
  <img src="/images/26-ai-assistant.png" alt="AI 助手对话与工具轨迹" />
</div>

<div class="home-showcase">
  <h2>平台工作台预览</h2>
  <p>统一入口覆盖资产纳管、任务编排、服务发布、分析看板与智能问数全链路</p>
  <img src="/images/00-home.png" alt="数据治理平台首页工作台" />
</div>
