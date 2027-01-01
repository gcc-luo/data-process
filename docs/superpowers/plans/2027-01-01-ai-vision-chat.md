# AI 助手图片识别与截图发送 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让 AI 助手支持图片上传/粘贴/拖拽/截图发送与多模态识别，并在模型管理中新增 VISION 模型类型。

**Architecture:** 模型管理新增 `VISION` 类型（复用 OpenAI 兼容 Chat 接口，测试连接发送测试图片）；助手附件新增图片类型及受保护读取接口；执行引擎检测图片附件后自动切换默认 VISION 模型，并把图片以 Spring AI `Media` 注入当前及最近带图消息；前端输入区新增图片与截图入口、缩略图预览与历史图片加载。

**Tech Stack:** Spring Boot 3.5 / Spring AI 1.1.2 / JdbcTemplate / Flyway / Vue 3 / Element Plus / Node test runner / Playwright。

**Spec:** `docs/superpowers/specs/2027-01-01-ai-vision-chat-design.md`

## Global Constraints

- 图片类型：`png` / `jpg` / `jpeg` / `webp`，单张 ≤ 10MB，单条消息 ≤ 4 张。
- 截图文件名：`屏幕截图_YYYYMMDD_HHmmss.png`。
- 模型类型：`CHAT` / `VISION` / `EMBEDDING` / `RERANK`；仅 `EMBEDDING` 切换默认需要重建索引提示。
- 无 VISION 模型时后端错误文案需包含「多模态模型」与「模型管理」。

## Review Focus

1. 图片文件伪装扩展名（如改名的 HTML/SVG）：上传必须按魔数校验，拒绝并清理文件。
2. 无文字仅图片消息：不得被空消息校验拦截，且自动命名不能失败或留空。
3. 其他用户附件 ID / 已过期附件：读取与发送均须拒绝，禁止越权。
4. 未配置 VISION 时直接带图调用：返回明确错误而非 500，纯文字对话不受影响。
5. 历史消息含图片刷新/切换会话：缩略图加载失败不得影响其他消息渲染，object URL 需释放。

---

### Task 1: 模型管理支持 VISION

**Files:** `backend/src/main/java/com/example/governance/askdata/model/AskDataModelStore.java`, `AskDataModelClient.java`, `frontend/src/askdata/AskDataModels.vue`, `backend/src/test/java/com/example/governance/askdata/AskDataModelStoreAndClientTest.java`

**Interfaces:** `VISION` 为合法 `modelType`；`AskDataModelClient.probe` 对 VISION 发送含测试图片的 chat 请求；前端 `MODEL_TYPE_OPTIONS` / `PROVIDER_PRESETS.samples` 增加 VISION。

- [ ] Store 测试：VISION 创建、默认切换（不触发 reindex）、非法类型报错文案含 VISION。
- [ ] Client 测试：probe(VISION) 请求体包含 `image_url` 且 data URL 为 `data:image/png;base64,`。
- [ ] 实现 Store `VALID_TYPES` + `normalizeType` 错误文案；Client 新增 `visionChatCompletion` / `probe` VISION 分支与 `buildChatPayload` 多模态支持（可新增 `ChatMessage` 的图片内容构造或专用 payload）。
- [ ] 前端 MODEL_TYPE_OPTIONS 增加 `{ value:'VISION', label:'多模态模型 (VISION)', shortLabel:'多模态模型', tagType:'primary', defaultLabel:'默认多模态' }`；样式 `.type-vision` 青绿色；预设样本（Qwen `qwen-vl-max`、OpenAI `gpt-4o-mini`、SiliconFlow `Qwen/Qwen2.5-VL-72B-Instruct`、Ollama `qwen2.5vl:7b`）；`formatCoreParams` VISION 按 CHAT 显示；表单 VISION 显示 Temperature/MaxTokens/超时 + 多模态说明；筛选自动包含新选项。
- [ ] 运行后端相关测试 + 前端构建。

### Task 2: 图片附件上传与读取接口

**Files:** `backend/src/main/java/com/example/governance/agent/file/AgentAttachmentController.java`, `backend/src/main/java/com/example/governance/agent/file/ImageInspectionService.java`（新建），`backend/src/test/java/com/example/governance/agent/AgentImageAttachmentTest.java`

**Interfaces:**
- `POST /api/agent/attachments`：图片分支校验魔数与 10MB，保存并写入 `parsedMetaJson = {"kind":"image","width":..,"height":..,"format":"png"}`，响应新增 `kind: "image"` 与 `width/height`。
- `GET /api/agent/attachments/{id}`：返回当前用户附件元数据 `{id,fileName,contentType,fileSize,kind,parsedMeta,expiresAt}`。
- `GET /api/agent/attachments/{id}/content`：返回图片字节与 `Content-Type`、`Cache-Control: private, max-age=3600`。
- 前端 `agent-api.js`：`getAttachment(id)`、`fetchAttachmentBlob(id)`（authorizedRequest 后返回 blob）。

- [ ] 测试：PNG/JPEG/WebP 魔数接受、伪装扩展名拒绝、超 10MB 拒绝、越权读取 404、过期拒绝、元数据宽高正确。
- [ ] 实现 `ImageInspectionService`（`SUPPORTED_IMAGE_EXTENSIONS`、`MAX_IMAGE_BYTES=10MB`、`inspect` 用 ImageIO 读尺寸并按魔数识别格式、`isImageAttachment` 依据 contentType/parsedMeta）。
- [ ] 改造 Controller upload 分支与读取接口；保留 Excel 原逻辑。

### Task 3: 执行引擎多模态消息与模型路由

**Files:** `AgentExecutionEngine.java`, `DynamicChatModelFactory.java`, `AgentSessionController.java`, `AgentConfiguration.java`, tests `AgentExecutionEngineTest.java`, `AgentSessionControllerTest.java`

**Interfaces:**
- `DynamicChatModelFactory.resolveChatModel(Long modelId, boolean visionRequired)`（保留现有单参重载 = false）；`visionAvailable()` 返回默认 VISION 是否存在且启用。
- `GET /api/agent/capabilities` → `{visionEnabled:boolean, visionModelName:string|null}`。
- `AgentExecutionEngine` 构造注入 `AgentAttachmentStore` 与上传目录（或 `AgentImageService`），`buildInitialMessages(..., List<Media> currentMedia, ...)`。
- `AgentSessionController` 空消息校验：仅当 `attachmentIds` 中存在图片时允许空 `message`。

- [ ] 测试：带图片附件 + 默认 VISION → `resolveChatModel(..., true)` 命中 VISION、模型收到 `UserMessage.getMedia()` 非空且数据为原图字节；纯文字仍 CHAT；无 VISION 直接带图发送抛出含「多模态模型」错误；空文本纯图片消息可创建 run；历史最近带图消息携带图片且总数 ≤4。
- [ ] 实现工厂 VISION 解析/错误文案；实现能力接口；实现图片 Media 构建（读取附件文件 → `Media.builder().mimeType(MimeType.valueOf(...)).data(new ByteArrayResource(bytes)).build()`；限制 4 张；历史取最近 2 条带图用户消息）；`AgentAttachmentStore.findById` 归属校验与过期校验。
- [ ] 自动命名：用户问题为空时回退 `图片识别`；`fallbackTitleFromQuestion` 保持空白安全。
- [ ] 运行后端测试。

### Task 4: 前端纯函数与单测

**Files:** `frontend/src/agent/agent-vision.js`（新建）, `frontend/tests/agent-vision.test.js`（新建）

**Interfaces:** `isImageFile(file)`, `validateAttachmentFile(file, { visionEnabled, imageCount })` 返回 `{ ok, kind, error }`，`canSendComposer(draft, attachments)`，`screenshotFileName(date)`，`attachmentKind(att)`，`MAX_IMAGES_PER_MESSAGE=4`。

- [ ] 测试：扩展名/大小/张数校验、无 VISION 禁止图片但允许 Excel/CSV、图片可无文字发送、Excel 仍需文字、截图文件名格式、历史附件 kind 判断。
- [ ] 实现并通过 `node --test tests/agent-vision.test.js`。

### Task 5: 对话面板图片/截图交互

**Files:** `frontend/src/agent/AgentChatPanel.vue`, `frontend/src/agent/agent-api.js`

- [ ] 启动时查询 capabilities；无 VISION 时禁用截图与图片上传并提示；有 VISION 时 📎 接受 `.xlsx,.xls,.csv,image/png,image/jpeg,image/webp`；新增截图按钮。
- [ ] 截图：`getDisplayMedia` → video → canvas → PNG File → 走统一上传流程；用户取消静默处理；不支持时提示；上传后缩略图 chip。
- [ ] 粘贴（`@paste` 读取 clipboard items 图片）与拖拽多文件（图片/Excel）；每条消息最多 4 张；上传中状态。
- [ ] 待发送附件：图片缩略图（本地 blob URL）、移除释放 URL；发送允许无文字（有图片）；payload message 可为空字符串。
- [ ] 用户消息气泡渲染图片缩略图网格；点击打开预览遮罩；历史消息按附件 ID 拉取元数据与图片 blob；加载失败降级为文件名 chip；退出释放所有 object URL。
- [ ] 拖拽遮罩文案更新为支持图片；输入区图标样式与 mockup 一致；构建与单测通过。

### Task 6: 文档与端到端验证

**Files:** `website/docs/manual/agent/index.md`, 模型管理相关手册

- [ ] 更新手册：截图/图片上传、限制、VISION 模型配置与测试、自动路由说明。
- [ ] Playwright mock 验证：无 VISION 按钮禁用；有 VISION 时粘贴/上传/截图缩略图、发送、图片消息渲染与预览；模型管理 VISION 类型表单与标签；截图无布局溢出。
- [ ] 后端全量相关测试、前端全部单测（已知 bi-dataset 既有失败除外）与构建通过。
