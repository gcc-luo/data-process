<script setup>
import { computed, ref, watch } from 'vue'
import SqlMonaco from '../SqlMonaco.vue'
import { biDatasetApi } from './bi-dataset-api.js'
import { extractSqlParams } from './bi-dataset-model.js'

const PARAM_TYPES = ['TEXT', 'NUMBER', 'TIME', 'BOOLEAN']

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  sources: { type: Array, default: () => [] },
  initialNode: { type: Object, default: null },
  initialParams: { type: Array, default: () => [] },
})

const emit = defineEmits(['update:modelValue', 'confirm'])

const visible = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value),
})

const nodeKey = ref(null)
const sourceId = ref(null)
const alias = ref('')
const sqlText = ref('')
const sqlParams = ref([])
const parsedFields = ref([])
const parsing = ref(false)
const confirming = ref(false)
const errorMessage = ref('')
const lastParsedSignature = ref('')

function syncParamsFromSql(text, seedParams = []) {
  const extractedNames = extractSqlParams(text)
  const existingMap = new Map()
  for (const p of seedParams || []) {
    if (p?.name) existingMap.set(p.name, p)
  }
  for (const p of sqlParams.value || []) {
    if (p?.name) existingMap.set(p.name, p)
  }
  sqlParams.value = extractedNames.map(name => {
    const prev = existingMap.get(name)
    return {
      name,
      type: PARAM_TYPES.includes(prev?.type) ? prev.type : 'TEXT',
      defaultValue: prev?.defaultValue != null ? String(prev.defaultValue) : '',
      description: prev?.description != null ? String(prev.description) : '',
    }
  })
}

function initDialogState() {
  errorMessage.value = ''
  parsedFields.value = []
  lastParsedSignature.value = ''
  const node = props.initialNode
  nodeKey.value = node?.nodeKey || null
  sourceId.value = node?.sourceId ?? props.sources?.[0]?.id ?? null
  alias.value = node?.alias || ''
  sqlText.value = node?.sqlText || ''
  sqlParams.value = []
  syncParamsFromSql(sqlText.value, props.initialParams)
}

watch(
  () => props.modelValue,
  open => {
    if (open) {
      initDialogState()
    }
  },
  { immediate: true },
)

watch(sqlText, value => {
  syncParamsFromSql(value)
})

function buildSignature() {
  return JSON.stringify({
    sourceId: sourceId.value,
    sqlText: sqlText.value.trim(),
    sqlParams: sqlParams.value.map(p => ({ name: p.name, type: p.type, defaultValue: p.defaultValue })),
  })
}

function buildParamValues() {
  const values = {}
  for (const p of sqlParams.value) {
    values[p.name] = p.defaultValue ?? ''
  }
  return values
}

async function parseFields() {
  errorMessage.value = ''
  if (!sourceId.value) {
    errorMessage.value = '请选择数据源'
    return false
  }
  if (!sqlText.value.trim()) {
    errorMessage.value = '请输入只读 SELECT 查询语句'
    return false
  }

  parsing.value = true
  try {
    const payload = {
      sourceId: sourceId.value,
      sqlText: sqlText.value.trim(),
      sqlParams: sqlParams.value.map(p => ({
        name: p.name,
        type: p.type,
        defaultValue: p.defaultValue ?? '',
        description: p.description ?? '',
      })),
      paramValues: buildParamValues(),
    }
    const cols = await biDatasetApi.parseSqlFields(payload)
    parsedFields.value = Array.isArray(cols) ? cols : []
    lastParsedSignature.value = buildSignature()
    if (!parsedFields.value.length) {
      errorMessage.value = '未解析到输出列，请检查 SELECT 查询语句'
      return false
    }
    return true
  } catch (err) {
    parsedFields.value = []
    errorMessage.value = err?.message || '解析 SQL 字段失败'
    return false
  } finally {
    parsing.value = false
  }
}

async function handleConfirm() {
  errorMessage.value = ''
  if (!sourceId.value) {
    errorMessage.value = '请选择数据源'
    return
  }
  if (!sqlText.value.trim()) {
    errorMessage.value = '请输入只读 SELECT 查询语句'
    return
  }

  confirming.value = true
  try {
    const currentSignature = buildSignature()
    if (!parsedFields.value.length || lastParsedSignature.value !== currentSignature) {
      const ok = await parseFields()
      if (!ok) return
    }

    emit('confirm', {
      nodeKey: nodeKey.value,
      sourceId: sourceId.value,
      alias: alias.value.trim(),
      sqlText: sqlText.value.trim(),
      sqlParams: sqlParams.value.map(p => ({
        name: p.name,
        type: p.type,
        defaultValue: p.defaultValue ?? '',
        description: p.description ?? '',
      })),
      fields: parsedFields.value.map(f => ({ ...f })),
    })
    visible.value = false
  } finally {
    confirming.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="nodeKey ? '编辑自定义 SQL 节点' : '新增自定义 SQL 节点'"
    width="min(940px, 95vw)"
    :close-on-click-modal="!parsing && !confirming"
    append-to-body
  >
    <div class="sql-dialog-body">
      <el-alert
        v-if="errorMessage"
        :title="errorMessage"
        type="error"
        show-icon
        closable
        @close="errorMessage = ''"
      />

      <div class="sql-meta-row">
        <div class="meta-item">
          <label class="meta-label">数据源</label>
          <el-select v-model="sourceId" placeholder="选择数据源" filterable class="meta-control">
            <el-option
              v-for="src in sources"
              :key="src.id"
              :label="`${src.name} (${src.type})`"
              :value="src.id"
            />
          </el-select>
        </div>
        <div class="meta-item">
          <label class="meta-label">节点别名</label>
          <el-input
            v-model="alias"
            placeholder="可选，如 orders_summary"
            maxlength="64"
            class="meta-control"
          />
        </div>
      </div>

      <div class="sql-editor-block">
        <SqlMonaco
          v-model="sqlText"
          :show-run="true"
          badge="只读 SELECT"
          height="220px"
          placeholder="SELECT id, order_date, amount FROM orders WHERE order_date >= ${start_date}"
          @run="parseFields"
        />
        <div class="sql-hint-row">
          <span class="sql-hint">支持 <code>${param}</code> 命名参数占位符；点击编辑器右上角「运行查询」或下方按钮解析输出列。</span>
          <el-button size="small" type="primary" plain :loading="parsing" @click="parseFields">
            解析字段
          </el-button>
        </div>
      </div>

      <div v-if="sqlParams.length" class="section-block">
        <div class="section-title">SQL 参数配置（已自动提取 {{ sqlParams.length }} 个）</div>
        <el-table :data="sqlParams" size="small" border>
          <el-table-column prop="name" label="参数名" min-width="130">
            <template #default="{ row }">
              <code>{{ row.name }}</code>
            </template>
          </el-table-column>
          <el-table-column label="参数类型" width="150">
            <template #default="{ row }">
              <el-select v-model="row.type" size="small">
                <el-option v-for="t in PARAM_TYPES" :key="t" :label="t" :value="t" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="默认值" min-width="180">
            <template #default="{ row }">
              <el-input v-model="row.defaultValue" size="small" placeholder="用于解析及默认预览" />
            </template>
          </el-table-column>
          <el-table-column label="说明" min-width="160">
            <template #default="{ row }">
              <el-input v-model="row.description" size="small" placeholder="可选说明" />
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div class="section-block">
        <div class="section-title">
          解析输出字段
          <span v-if="parsedFields.length" class="count-badge">（{{ parsedFields.length }} 列）</span>
        </div>
        <el-table
          v-if="parsedFields.length"
          :data="parsedFields"
          size="small"
          border
          max-height="220"
        >
          <el-table-column prop="originName" label="原始列名" min-width="150" />
          <el-table-column prop="displayName" label="默认展示名" min-width="150" />
          <el-table-column prop="dataType" label="数据类型" width="110" />
          <el-table-column prop="fieldGroup" label="维度/指标" width="110">
            <template #default="{ row }">
              {{ row.fieldGroup === 'MEASURE' ? '指标' : '维度' }}
            </template>
          </el-table-column>
        </el-table>
        <div v-else class="parsed-empty">
          尚未解析字段，请点击「运行查询」或「解析字段」。
        </div>
      </div>
    </div>

    <template #footer>
      <el-button :disabled="parsing || confirming" @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="parsing || confirming" @click="handleConfirm">
        确定
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.sql-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.sql-meta-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.meta-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.meta-control {
  width: 100%;
}

.sql-editor-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sql-hint-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.sql-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.section-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.count-badge {
  font-weight: 400;
  color: var(--el-text-color-secondary);
}

.parsed-empty {
  padding: 16px;
  text-align: center;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  background: #f8fafc;
  border: 1px dashed var(--el-border-color);
  border-radius: 6px;
}

@media (max-width: 640px) {
  .sql-meta-row {
    grid-template-columns: 1fr;
  }
}
</style>
