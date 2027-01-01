<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import RefreshIcon from '../RefreshIcon.vue'
import { askdataKnowledgeApi, askdataModelApi } from './askdata-api.js'

const canPermission = inject('canPermission', () => false)

const MODEL_TYPE_OPTIONS = [
  { value: 'CHAT', label: '对话模型 (CHAT)', shortLabel: '对话模型', tagType: 'primary', defaultLabel: '默认对话' },
  { value: 'VISION', label: '多模态模型 (VISION)', shortLabel: '多模态模型', tagType: 'success', defaultLabel: '默认多模态' },
  { value: 'EMBEDDING', label: '向量模型 (EMBEDDING)', shortLabel: '向量模型', tagType: 'info', defaultLabel: '默认向量' },
  { value: 'RERANK', label: '精排模型 (RERANK)', shortLabel: '精排模型', tagType: 'warning', defaultLabel: '默认精排' },
]

const PROVIDER_PRESETS = [
  { value: 'DEEPSEEK', label: 'DeepSeek', defaultUrl: 'https://api.deepseek.com/v1', samples: { CHAT: 'deepseek-chat', VISION: '', EMBEDDING: '', RERANK: '' } },
  { value: 'QWEN', label: '通义千问 (Qwen)', defaultUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', samples: { CHAT: 'qwen-plus', VISION: 'qwen-vl-max', EMBEDDING: 'text-embedding-v3', RERANK: 'gte-rerank' } },
  { value: 'OPENAI', label: 'OpenAI', defaultUrl: 'https://api.openai.com/v1', samples: { CHAT: 'gpt-4o-mini', VISION: 'gpt-4o-mini', EMBEDDING: 'text-embedding-3-small', RERANK: '' } },
  { value: 'SILICONFLOW', label: '硅基流动 (SiliconFlow)', defaultUrl: 'https://api.siliconflow.cn/v1', samples: { CHAT: 'Qwen/Qwen2.5-72B-Instruct', VISION: 'Qwen/Qwen2.5-VL-72B-Instruct', EMBEDDING: 'BAAI/bge-m3', RERANK: 'BAAI/bge-reranker-v2-m3' } },
  { value: 'OLLAMA', label: 'Ollama (本地)', defaultUrl: 'http://localhost:11434/v1', samples: { CHAT: 'qwen2.5:14b', VISION: 'qwen2.5vl:7b', EMBEDDING: 'nomic-embed-text', RERANK: '' } },
  { value: 'VLLM', label: 'vLLM (本地)', defaultUrl: 'http://localhost:8000/v1', samples: { CHAT: '', VISION: '', EMBEDDING: '', RERANK: '' } },
  { value: 'XINFERENCE', label: 'Xinference (本地)', defaultUrl: 'http://localhost:9997/v1', samples: { CHAT: '', VISION: '', EMBEDDING: 'bge-m3', RERANK: 'bge-reranker-v2-m3' } },
  { value: 'CUSTOM', label: '自定义 OpenAI 兼容', defaultUrl: '', samples: { CHAT: '', VISION: '', EMBEDDING: '', RERANK: '' } },
]

const MODEL_TYPE_MAP = Object.fromEntries(MODEL_TYPE_OPTIONS.map(item => [item.value, item]))
const PRESET_MAP = Object.fromEntries(PROVIDER_PRESETS.map(item => [item.value, item]))

const loading = ref(false)
const error = ref('')
const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)

const filterKeyword = ref('')
const filterModelType = ref('')
const filterEnabled = ref('')
const appliedFilters = ref({ keyword: '', modelType: '', enabled: '' })

const dialogVisible = ref(false)
const editingId = ref(null)
const editingHasApiKey = ref(false)
const editingApiKeyMasked = ref('')
const lastAutoBaseUrl = ref('')
const saving = ref(false)
const testingDraft = ref(false)
const testedSignature = ref('')

const testingRowId = ref(null)
const togglingRowId = ref(null)
const defaultRowId = ref(null)

function createEmptyForm() {
  return {
    name: '',
    modelType: 'CHAT',
    providerPreset: 'DEEPSEEK',
    baseUrl: PRESET_MAP.DEEPSEEK.defaultUrl,
    modelName: '',
    apiKey: '',
    embeddingDim: null,
    temperature: 0.1,
    maxTokens: 4096,
    timeoutSeconds: 60,
    topN: 6,
    scoreThreshold: 0.35,
    enabled: true,
  }
}

const form = ref(createEmptyForm())

const apiKeyPlaceholder = computed(() => {
  if (editingId.value && editingHasApiKey.value) {
    return `已配置密钥（${editingApiKeyMasked.value || '****'}），留空则保持不变`
  }
  if (['OLLAMA', 'VLLM', 'XINFERENCE'].includes(form.value.providerPreset)) {
    return '本地服务可留空（如已启用鉴权请填写）'
  }
  return '请输入 API Key（如 sk-...）'
})

const modelIdPlaceholder = computed(() => {
  const preset = PRESET_MAP[form.value.providerPreset]
  const sample = preset?.samples?.[form.value.modelType]
  return sample ? `例如：${sample}` : '请输入模型标识 (Model ID)'
})

function modelTypeMeta(type) {
  return MODEL_TYPE_MAP[type] || { shortLabel: type || '未知', tagType: 'info', defaultLabel: '默认模型' }
}

function presetLabel(preset) {
  return PRESET_MAP[preset]?.label || preset || 'CUSTOM'
}

function testStatusMeta(status) {
  if (status === 'SUCCESS') return { label: '连通正常', type: 'success' }
  if (status === 'FAILED') return { label: '连接失败', type: 'danger' }
  return { label: '未测试', type: 'info' }
}

function formatCoreParams(row) {
  if (row.modelType === 'CHAT' || row.modelType === 'VISION') {
    return `Temp ${row.temperature ?? 0.1} · Max ${row.maxTokens ?? 4096}`
  }
  if (row.modelType === 'EMBEDDING') {
    return row.embeddingDim ? `维度 ${row.embeddingDim}` : '维度 自动识别'
  }
  if (row.modelType === 'RERANK') {
    return `Top ${row.topN ?? 6} · 阈值 ${row.scoreThreshold ?? 0.35}`
  }
  return '—'
}

let loadSequence = 0

async function loadModels() {
  const seq = ++loadSequence
  loading.value = true
  error.value = ''
  try {
    const res = await askdataModelApi.list({
      keyword: appliedFilters.value.keyword,
      modelType: appliedFilters.value.modelType,
      enabled: appliedFilters.value.enabled === '' ? '' : appliedFilters.value.enabled,
      page: page.value,
      size: pageSize.value,
    })
    if (seq !== loadSequence) return
    const rows = Array.isArray(res?.items) ? res.items : []
    const totalCount = Number(res?.total || 0)
    if (page.value > 1 && rows.length === 0 && totalCount > 0) {
      page.value = Math.ceil(totalCount / pageSize.value)
      return loadModels()
    }
    items.value = rows
    total.value = totalCount
  } catch (e) {
    if (seq === loadSequence) {
      error.value = e.message || '加载模型列表失败'
    }
  } finally {
    if (seq === loadSequence) {
      loading.value = false
    }
  }
}

function handleQuery() {
  appliedFilters.value = {
    keyword: filterKeyword.value.trim(),
    modelType: filterModelType.value || '',
    enabled: filterEnabled.value === true || filterEnabled.value === false ? filterEnabled.value : '',
  }
  page.value = 1
  void loadModels()
}

function handlePageSizeChange() {
  page.value = 1
  void loadModels()
}

function handlePresetChange(presetValue) {
  const preset = PRESET_MAP[presetValue]
  if (!preset) return
  const currentUrl = (form.value.baseUrl || '').trim()
  if (preset.defaultUrl && (!currentUrl || currentUrl === lastAutoBaseUrl.value)) {
    form.value.baseUrl = preset.defaultUrl
    lastAutoBaseUrl.value = preset.defaultUrl
  }
}

function openCreateDialog() {
  editingId.value = null
  editingHasApiKey.value = false
  editingApiKeyMasked.value = ''
  testedSignature.value = ''
  const fresh = createEmptyForm()
  form.value = fresh
  lastAutoBaseUrl.value = fresh.baseUrl
  dialogVisible.value = true
}

function openEditDialog(row) {
  editingId.value = row.id
  editingHasApiKey.value = Boolean(row.hasApiKey)
  editingApiKeyMasked.value = row.apiKeyMasked || ''
  testedSignature.value = ''
  form.value = {
    name: row.name || '',
    modelType: row.modelType || 'CHAT',
    providerPreset: row.providerPreset || 'CUSTOM',
    baseUrl: row.baseUrl || '',
    modelName: row.modelName || '',
    apiKey: '',
    embeddingDim: row.embeddingDim ?? null,
    temperature: row.temperature ?? 0.1,
    maxTokens: row.maxTokens ?? 4096,
    timeoutSeconds: row.timeoutSeconds ?? 60,
    topN: row.topN ?? 6,
    scoreThreshold: row.scoreThreshold ?? 0.35,
    enabled: Boolean(row.enabled),
  }
  lastAutoBaseUrl.value = PRESET_MAP[form.value.providerPreset]?.defaultUrl || ''
  dialogVisible.value = true
}

function buildPayloadFromForm(source = form.value) {
  return {
    name: (source.name || '').trim(),
    modelType: source.modelType,
    providerPreset: source.providerPreset || 'CUSTOM',
    baseUrl: (source.baseUrl || '').trim(),
    modelName: (source.modelName || '').trim(),
    apiKey: (source.apiKey || '').trim(),
    embeddingDim: source.modelType === 'EMBEDDING' && source.embeddingDim ? Number(source.embeddingDim) : null,
    temperature: Number(source.temperature ?? 0.1),
    maxTokens: Number(source.maxTokens ?? 4096),
    timeoutSeconds: Number(source.timeoutSeconds ?? 60),
    topN: Number(source.topN ?? 6),
    scoreThreshold: Number(source.scoreThreshold ?? 0.35),
    enabled: Boolean(source.enabled),
  }
}

function validateForm() {
  const payload = buildPayloadFromForm()
  if (!payload.name) {
    ElMessage.warning('请填写模型名称')
    return null
  }
  if (!payload.baseUrl || !/^https?:\/\/.+/i.test(payload.baseUrl)) {
    ElMessage.warning('请填写有效的 HTTP/HTTPS Base URL')
    return null
  }
  if (!payload.modelName) {
    ElMessage.warning('请填写模型标识 (Model ID)')
    return null
  }
  return payload
}

function draftConnectionSignature(payload) {
  return [payload.modelType, payload.baseUrl, payload.modelName, payload.apiKey].join('\n')
}

const draftTestPassed = computed(
  () => Boolean(testedSignature.value) && testedSignature.value === draftConnectionSignature(buildPayloadFromForm()),
)

async function handleTestDraft() {
  const payload = validateForm()
  if (!payload || testingDraft.value) return
  testingDraft.value = true
  testedSignature.value = ''
  try {
    const res = await askdataModelApi.testDraft(payload, editingId.value ?? undefined)
    if (res?.success) {
      testedSignature.value = draftConnectionSignature(payload)
      if (form.value.modelType === 'EMBEDDING' && res.embeddingDim) {
        form.value.embeddingDim = res.embeddingDim
      }
      const dimHint = res.embeddingDim ? `，向量维度 ${res.embeddingDim}` : ''
      ElMessage.success(`连接成功，可以保存（${res.latencyMs ?? 0} ms${dimHint}）`)
    } else {
      testedSignature.value = ''
      void ElMessageBox.alert(res?.message || '连接测试失败', '测试连接', { type: 'error', confirmButtonText: '知道了' })
    }
  } catch (e) {
    testedSignature.value = ''
    void ElMessageBox.alert(e.message || '测试连接请求失败', '测试连接', { type: 'error', confirmButtonText: '知道了' })
  } finally {
    testingDraft.value = false
  }
}

async function handleSave() {
  const payload = validateForm()
  if (!payload || saving.value) return
  saving.value = true
  try {
    if (editingId.value) {
      await askdataModelApi.update(editingId.value, payload)
      ElMessage.success('模型配置已更新')
    } else {
      await askdataModelApi.create(payload)
      ElMessage.success('模型配置已创建')
    }
    dialogVisible.value = false
    await loadModels()
  } catch (e) {
    ElMessage.error(e.message || '保存模型配置失败')
  } finally {
    saving.value = false
  }
}

async function handleTestSaved(row) {
  if (testingRowId.value) return
  testingRowId.value = row.id
  try {
    const res = await askdataModelApi.testSaved(row.id)
    if (res?.success) {
      const dimHint = res.embeddingDim ? `，向量维度 ${res.embeddingDim}` : ''
      ElMessage.success(`模型「${row.name}」连通正常（${res.latencyMs ?? 0} ms${dimHint}）`)
    } else {
      void ElMessageBox.alert(res?.message || '连接测试失败', '测试连接', { type: 'error', confirmButtonText: '知道了' })
    }
    await loadModels()
  } catch (e) {
    ElMessage.error(e.message || '测试连接失败')
  } finally {
    testingRowId.value = null
  }
}

async function handleSetDefault(row) {
  if (defaultRowId.value) return
  defaultRowId.value = row.id
  try {
    const res = await askdataModelApi.setDefault(row.id)
    ElMessage.success(`已将「${row.name}」设为${modelTypeMeta(row.modelType).defaultLabel}`)
    await loadModels()
    if (res?.reindexRecommended) {
      await notifyEmbeddingReindex()
    }
  } catch (e) {
    ElMessage.error(e.message || '设置默认模型失败')
  } finally {
    defaultRowId.value = null
  }
}

async function notifyEmbeddingReindex() {
  if (canPermission('askdata.knowledge.update')) {
    try {
      await ElMessageBox.confirm(
        '默认向量模型 (EMBEDDING) 已切换，原有知识库向量索引可能与新模型维度或语义空间不一致，建议立即重建知识库向量索引。是否立即执行全量重建？',
        '默认向量模型已切换',
        {
          type: 'warning',
          confirmButtonText: '立即重建索引',
          cancelButtonText: '稍后去知识库处理',
        },
      )
    } catch {
      return
    }
    try {
      const summary = await askdataKnowledgeApi.reindexAll()
      ElMessage.success(`知识库向量重建完成：共 ${summary?.total ?? 0} 条，成功 ${summary?.ready ?? 0} 条，失败 ${summary?.failed ?? 0} 条`)
    } catch (e) {
      ElMessage.error(e.message || '重建知识库索引失败')
    }
  } else {
    void ElMessageBox.alert(
      '默认向量模型 (EMBEDDING) 已切换，请前往「知识库」页面重建向量索引，以确保混合检索效果正常。',
      '提示重建向量索引',
      { type: 'warning', confirmButtonText: '确定' },
    )
  }
}

async function handleToggleEnabled(row, nextEnabled) {
  if (togglingRowId.value) return
  if (!nextEnabled) {
    const impact = row.isDefault
      ? `确定停用模型「${row.name}」？该模型当前为默认模型，停用后将取消其默认状态，可能影响智能问数或知识库向量化功能。`
      : `确定停用模型「${row.name}」？停用后该模型将不再参与推理或检索调度。`
    try {
      await ElMessageBox.confirm(impact, '停用模型', {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  togglingRowId.value = row.id
  try {
    await askdataModelApi.update(row.id, {
      name: row.name,
      modelType: row.modelType,
      providerPreset: row.providerPreset,
      baseUrl: row.baseUrl,
      modelName: row.modelName,
      apiKey: '',
      embeddingDim: row.embeddingDim ?? null,
      temperature: row.temperature,
      maxTokens: row.maxTokens,
      timeoutSeconds: row.timeoutSeconds,
      topN: row.topN,
      scoreThreshold: row.scoreThreshold,
      enabled: Boolean(nextEnabled),
    })
    ElMessage.success(nextEnabled ? `模型「${row.name}」已启用` : `模型「${row.name}」已停用`)
    await loadModels()
  } catch (e) {
    ElMessage.error(e.message || '更新模型状态失败')
  } finally {
    togglingRowId.value = null
  }
}

async function handleDelete(row) {
  const impact = row.isDefault
    ? `确定删除模型「${row.name}」？该模型当前为默认模型，删除后可能导致智能问数或向量检索不可用。`
    : `确定删除模型「${row.name}」？删除后无法恢复。`
  try {
    await ElMessageBox.confirm(impact, `删除模型`, {
      type: 'warning',
      confirmButtonText: '确定',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await askdataModelApi.remove(row.id)
    ElMessage.success(`模型「${row.name}」已删除`)
    await loadModels()
  } catch (e) {
    ElMessage.error(e.message || '删除模型失败')
  }
}

onMounted(loadModels)
</script>

<template>
  <section class="askdata-models-page">
    <el-alert
      v-if="error"
      :title="error"
      type="error"
      show-icon
      closable
      class="page-alert"
      @close="error = ''"
    />

    <div class="models-panel">
      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls">
          <el-input
            v-model="filterKeyword"
            placeholder="模型名称或 Model ID"
            clearable
            @keyup.enter="handleQuery"
          />
          <el-select
            v-model="filterModelType"
            placeholder="全部类型"
            clearable
            class="filter-select"
          >
            <el-option
              v-for="opt in MODEL_TYPE_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-select
            v-model="filterEnabled"
            placeholder="全部状态"
            clearable
            class="filter-select filter-status"
          >
            <el-option label="已启用" :value="true" />
            <el-option label="已停用" :value="false" />
          </el-select>
          <el-button type="primary" @click="handleQuery">查询</el-button>
        </div>
        <div class="list-query-actions">
          <el-button
            v-if="canPermission('askdata.model.create')"
            type="primary"
            @click="openCreateDialog"
          >
            新增
          </el-button>
          <el-button
            class="refresh-button"
            title="刷新"
            aria-label="刷新"
            @click="loadModels"
          >
            <RefreshIcon />
          </el-button>
        </div>
      </div>

      <div class="table-fill">
        <el-table
          v-loading="loading"
          :data="items"
          height="100%"
          empty-text="暂无模型配置"
        >
          <el-table-column prop="name" label="模型名称" min-width="150" show-overflow-tooltip />

          <el-table-column label="模型类型" width="120">
            <template #default="{ row }">
              <el-tag
                :type="modelTypeMeta(row.modelType).tagType"
                :class="['type-tag', `type-${(row.modelType || '').toLowerCase()}`]"
                size="small"
              >
                {{ modelTypeMeta(row.modelType).shortLabel }}
              </el-tag>
            </template>
          </el-table-column>

          <el-table-column label="厂商预设" width="135" show-overflow-tooltip>
            <template #default="{ row }">
              {{ presetLabel(row.providerPreset) }}
            </template>
          </el-table-column>

          <el-table-column label="Model ID &amp; Base URL" min-width="230">
            <template #default="{ row }">
              <div class="endpoint-cell">
                <div class="model-id-text">{{ row.modelName }}</div>
                <el-tooltip :content="row.baseUrl" placement="top" :disabled="!row.baseUrl">
                  <div class="base-url-text">{{ row.baseUrl }}</div>
                </el-tooltip>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="核心参数" min-width="165">
            <template #default="{ row }">
              <span class="params-text">{{ formatCoreParams(row) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="最近连通测试" min-width="175">
            <template #default="{ row }">
              <div class="test-status-cell">
                <el-tooltip
                  :content="row.lastTestMessage || '暂无测试详情'"
                  placement="top"
                  :disabled="!row.lastTestMessage"
                >
                  <el-tag :type="testStatusMeta(row.lastTestStatus).type" size="small">
                    {{ testStatusMeta(row.lastTestStatus).label }}
                  </el-tag>
                </el-tooltip>
                <span v-if="row.lastTestLatencyMs != null" class="latency-text">
                  {{ row.lastTestLatencyMs }} ms
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="默认模型" width="115">
            <template #default="{ row }">
              <el-tag v-if="row.isDefault" type="success" effect="dark" size="small">
                {{ modelTypeMeta(row.modelType).defaultLabel }}
              </el-tag>
              <el-button
                v-else-if="canPermission('askdata.model.update')"
                link
                type="primary"
                :loading="defaultRowId === row.id"
                @click="handleSetDefault(row)"
              >
                设为默认
              </el-button>
              <span v-else class="muted-dash">—</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-switch
                :model-value="row.enabled"
                :disabled="!canPermission('askdata.model.update') || togglingRowId === row.id"
                @change="val => handleToggleEnabled(row, val)"
              />
            </template>
          </el-table-column>

          <el-table-column label="操作" width="210" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="canPermission('askdata.model.test')"
                link
                type="primary"
                :loading="testingRowId === row.id"
                @click="handleTestSaved(row)"
              >
                测试连接
              </el-button>
              <el-button
                v-if="canPermission('askdata.model.update')"
                link
                type="primary"
                @click="openEditDialog(row)"
              >
                编辑
              </el-button>
              <el-button
                v-if="canPermission('askdata.model.delete')"
                link
                type="danger"
                @click="handleDelete(row)"
              >
                删除
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div class="panel-footer-pagination">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="loadModels"
          @size-change="handlePageSizeChange"
        />
      </div>
    </div>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑模型配置' : '新增模型配置'"
      width="min(720px, 95vw)"
      destroy-on-close
    >
      <el-form label-position="top" :model="form">
        <div class="form-grid">
          <el-form-item label="模型名称" required>
            <el-input v-model="form.name" maxlength="128" placeholder="例如：DeepSeek 生产对话" />
          </el-form-item>

          <el-form-item label="模型类型" required>
            <el-select v-model="form.modelType" class="full-width">
              <el-option
                v-for="opt in MODEL_TYPE_OPTIONS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="厂商预设" required>
            <el-select v-model="form.providerPreset" class="full-width" @change="handlePresetChange">
              <el-option
                v-for="preset in PROVIDER_PRESETS"
                :key="preset.value"
                :label="preset.label"
                :value="preset.value"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="模型标识 (Model ID)" required>
            <el-input v-model="form.modelName" maxlength="160" :placeholder="modelIdPlaceholder" />
          </el-form-item>
        </div>

        <el-form-item label="Base URL (OpenAI 兼容接口地址)" required>
          <el-input
            v-model="form.baseUrl"
            maxlength="512"
            placeholder="例如：https://api.deepseek.com/v1"
          />
        </el-form-item>

        <el-form-item label="API Key">
          <el-input
            v-model="form.apiKey"
            type="password"
            show-password
            autocomplete="new-password"
            :placeholder="apiKeyPlaceholder"
          />
        </el-form-item>

        <div v-if="form.modelType === 'VISION'" class="vision-helper">
          多模态模型用于 AI 助手的图片识别与截图问答，参数配置与对话模型一致；测试连接会发送一张测试图片，验证模型是否支持图片输入。
        </div>

        <div class="form-grid">
          <template v-if="form.modelType === 'CHAT' || form.modelType === 'VISION'">
            <el-form-item label="Temperature (0 - 2)">
              <el-input-number
                v-model="form.temperature"
                :min="0"
                :max="2"
                :step="0.1"
                :precision="2"
                class="full-width"
              />
            </el-form-item>
            <el-form-item label="Max Tokens">
              <el-input-number
                v-model="form.maxTokens"
                :min="1"
                :max="262144"
                :step="256"
                class="full-width"
              />
            </el-form-item>
          </template>

          <template v-else-if="form.modelType === 'EMBEDDING'">
            <el-form-item label="向量维度（可选，测试连接时自动识别）">
              <el-input-number
                v-model="form.embeddingDim"
                :min="1"
                :max="65536"
                placeholder="自动识别"
                class="full-width"
              />
            </el-form-item>
          </template>

          <template v-else-if="form.modelType === 'RERANK'">
            <el-form-item label="Top N (1 - 50)">
              <el-input-number
                v-model="form.topN"
                :min="1"
                :max="50"
                :step="1"
                class="full-width"
              />
            </el-form-item>
            <el-form-item label="分数阈值 (0 - 1)">
              <el-input-number
                v-model="form.scoreThreshold"
                :min="0"
                :max="1"
                :step="0.05"
                :precision="2"
                class="full-width"
              />
            </el-form-item>
          </template>

          <el-form-item label="请求超时（秒，5 - 300）">
            <el-input-number
              v-model="form.timeoutSeconds"
              :min="5"
              :max="300"
              :step="5"
              class="full-width"
            />
          </el-form-item>

          <el-form-item label="启用状态">
            <div class="switch-row">
              <el-switch v-model="form.enabled" />
              <span class="switch-label">{{ form.enabled ? '已启用' : '已停用' }}</span>
            </div>
          </el-form-item>
        </div>
      </el-form>

      <template #footer>
        <div class="dialog-footer-bar">
          <span v-if="draftTestPassed" class="test-hint ok">连接测试已通过</span>
          <div class="dialog-footer-right">
            <el-button
              v-if="canPermission('askdata.model.test')"
              :loading="testingDraft"
              @click="handleTestDraft"
            >
              测试连接
            </el-button>
            <el-button @click="dialogVisible = false">取消</el-button>
            <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.askdata-models-page {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
  gap: 10px;
}

.page-alert {
  flex: 0 0 auto;
}

.models-panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  box-shadow: var(--el-box-shadow-lighter);
}

.filter-select {
  width: 175px;
}

.filter-status {
  width: 130px;
}

.table-fill {
  flex: 1;
  min-height: 0;
}

.endpoint-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 0;
  line-height: 1.35;
}

.model-id-text {
  font-weight: 600;
  color: var(--el-text-color-primary);
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.base-url-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.params-text {
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.test-status-cell {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.latency-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.muted-dash {
  color: var(--el-text-color-placeholder);
}

.type-vision {
  color: #0b8b86;
  border-color: #bfe9e5;
  background-color: #e6f8f6;
}

.type-embedding {
  color: #6b4eff;
  border-color: #d8ceff;
  background-color: #f4f1ff;
}

.vision-helper {
  margin: 0 0 14px;
  padding: 8px 10px;
  border-radius: 5px;
  background: #f3fbfa;
  border: 1px solid #d4efec;
  color: #2c6f6b;
  font-size: 12px;
  line-height: 1.6;
}

.panel-footer-pagination {
  flex: 0 0 auto;
  display: flex;
  justify-content: flex-end;
  padding-top: 10px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.panel-footer-pagination :deep(.el-pagination) {
  margin: 0;
}

.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 18px;
}

.full-width {
  width: 100%;
}

.switch-row {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 32px;
}

.switch-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.test-hint {
  margin-right: auto;
  font-size: 12px;
  color: #8b98a8;
}

.test-hint.ok {
  color: #67c23a;
}

.dialog-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.dialog-footer-right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
}

@media (max-width: 700px) {
  .askdata-models-page {
    height: auto;
  }

  .filter-select,
  .filter-status {
    width: 100%;
  }

  .table-fill {
    min-height: 280px;
  }

  .panel-footer-pagination {
    justify-content: flex-start;
    overflow-x: auto;
  }

  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
